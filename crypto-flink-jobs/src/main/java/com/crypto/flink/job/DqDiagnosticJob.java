package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.dq.DqReasonCode;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.model.DqAggregateResult;
import com.crypto.flink.model.DqDiagnosisRecord;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.DqDiagnosisClickHouseSink;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.AggregateFunction;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.AsyncDataStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.async.ResultFuture;
import org.apache.flink.streaming.api.functions.async.RichAsyncFunction;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;
import org.apache.kafka.clients.consumer.ConsumerConfig;

import java.io.Serializable;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 数据质量诊断与自愈计算作业 (3.1)
 * <p>
 * 从 Kafka 的 `crypto-trades-dq-quarantine` 主题实时消费被隔离的低质量交易数据，
 * 按交易对与数据源进行 5秒 Tumbling 窗口聚合统计。
 * 随后，通过高并发异步 I/O (Async I/O) 调用 API 服务的智能因果自愈内部诊断接口 (/api/internal/dq/diagnose) 进行归因。
 * Python 持有诊断规则；调用失败或超时时保存明确的 FAILED 记录，不伪造诊断与处置建议。
 * 最终，将智能诊断数据批量存入 ClickHouse ads_dq_diagnosis 表。
 * </p>
 *
 */
@Slf4j
public class DqDiagnosticJob {

    public static void main(String[] args) throws Exception {
        // 解析命令行参数
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String kafkaGroupId = params.get("kafka.group.id", "flink-dq-diagnostic-job");
        String kafkaStartingOffsets = params.get("kafka.starting.offsets", "latest");
        String clickhouseUrl = params.get("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC");
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);
        String diagnoseApiUrl = params.get(
                "diagnose.api.url",
                "http://crypto-api:8080/api/internal/dq/diagnose");
        // 令牌经环境变量传入，不出现在程序参数与作业配置页
        String diagnoseApiToken = FlinkJobParameterUtils.resolveString(
                params, "diagnose.api.token", null, "DQ_DIAGNOSE_API_TOKEN", "");
        boolean debugPrintEnabled = params.getBoolean("debug.print.enabled", false);

        log.info("DqDiagnosticJob 正在启动: kafkaServers={}, diagnoseApiUrl={}", kafkaServers, diagnoseApiUrl);

        // 创建流处理执行环境
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        // ── 1. 创建 Kafka 隔离事件数据源 ──
        KafkaSource<DecodedKafkaRecord<DqRejectedTradeEvent>> source = KafkaSource.<DecodedKafkaRecord<DqRejectedTradeEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(params.get("trade.quarantine.topic", KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE))
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(DqRejectedTradeEvent.class, "v1.dq-rejected-trade"))
                .build();

        DataStream<DqRejectedTradeEvent> rawStream = KafkaDecodedSource.read(env, source, WatermarkStrategy
                .<DqRejectedTradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                .withTimestampAssigner((event, timestamp) ->
                        event == null || event.getEventTime() == null ? 0L : event.getEventTime())
                .withIdleness(Duration.ofSeconds(30)), "Kafka Quarantine Source",
                kafkaServers, "dq-diagnostic-job-malformed", DqRejectedTradeEvent.class);

        // ── 2. 5秒 Tumbling 窗口预聚合 ──
        org.apache.flink.util.OutputTag<DqRejectedTradeEvent> lateTag = new org.apache.flink.util.OutputTag<>(
                "late-dq-events", org.apache.flink.api.common.typeinfo.TypeInformation.of(DqRejectedTradeEvent.class));
        org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator<DqAggregateResult> aggregatedStream = rawStream
                .filter(Objects::nonNull)
                .keyBy(event -> safe(event.getStdSymbol()) + ":" + safe(event.getSourceExchange()))
                .window(TumblingEventTimeWindows.of(Duration.ofSeconds(5)))
                .allowedLateness(Duration.ZERO)
                .sideOutputLateData(lateTag)
                .aggregate(new DqMetricsAggregator(), new DqProcessWindowFunction())
                .name("5s Tumbling Aggregation");
        // 将 watermark 之后到达的事件写入可重放主题；静默丢弃隔离证据会破坏 DQ 链路。
        DataStream<DqRejectedTradeEvent> lateStream = aggregatedStream.getSideOutput(lateTag);

        KafkaSink<String> lateSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<String>builder().setBootstrapServers(kafkaServers),
                        "dq-diagnostic-late-events")
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(KafkaTopics.CRYPTO_TRADES_DQ_LATE)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();
        lateStream.map(JsonUtil::toJson).returns(Types.STRING).sinkTo(lateSink).name("DQ Late Replay Sink");

        // ── 3. 异步智能诊断归因 (Async I/O) ──
        DataStream<DqDiagnosisRecord> diagnosisStream = AsyncDataStream.unorderedWait(
                aggregatedStream,
                new DqDiagnoseAsyncFunction(diagnoseApiUrl, diagnoseApiToken),
                15, TimeUnit.SECONDS, // 异步等待上限，超时产生明确失败记录
                100 // 允许的最大并发 outstanding 请求数
        ).name("Async Causality Diagnosis");

        if (debugPrintEnabled) {
            diagnosisStream.print("DqDiagnosis");
        }

        // ── 4. 持久化存储至 ClickHouse ──
        diagnosisStream
                .sinkTo(new DqDiagnosisClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("ClickHouse ads_dq_diagnosis Sink");

        env.execute("Dq Diagnostic & Self-Healing Job");
    }

    private static String safe(String val) {
        return val == null ? "" : val;
    }

    /**
     * Flink 窗口期内指标汇总的中间累加器结构。
     */
    public static class DqAggregateAccumulator implements Serializable {
        private static final long serialVersionUID = 1L;

        String symbol;
        String source;
        int totalCount = 0;
        int clockSkewCount = 0;
        int latencySpikeCount = 0;
        int seqGapCount = 0;
        int lowDqScoreCount = 0;
        int invalidPayloadCount = 0;
        int unknownReasonCount = 0;
        double sumDqScore = 0.0;
        Set<String> reasonCodes = new HashSet<>();
        Set<String> reasonDetails = new HashSet<>();
    }

    /**
     * 指标汇总 AggregateFunction。
     */
    public static class DqMetricsAggregator implements AggregateFunction<DqRejectedTradeEvent, DqAggregateAccumulator, DqAggregateResult> {
        private static final long serialVersionUID = 1L;

        @Override
        public DqAggregateAccumulator createAccumulator() {
            return new DqAggregateAccumulator();
        }

        @Override
        public DqAggregateAccumulator add(DqRejectedTradeEvent value, DqAggregateAccumulator accum) {
            if (accum.symbol == null) {
                accum.symbol = value.getStdSymbol();
                accum.source = value.getSourceExchange();
            }
            accum.totalCount++;
            accum.sumDqScore += value.getDqScore() != null ? value.getDqScore().doubleValue() : 0.0;

            String code = value.getReasonCode();
            if (code != null && !code.isBlank()) {
                accum.reasonCodes.add(code);
                DqReasonCode.fromWireCode(code).ifPresentOrElse(
                        reason -> incrementReasonCategory(accum, reason.category()),
                        () -> accum.unknownReasonCount++);
            } else {
                accum.unknownReasonCount++;
            }

            if (value.getReasonDetail() != null) {
                accum.reasonDetails.add(value.getReasonDetail());
            }
            return accum;
        }

        @Override
        public DqAggregateResult getResult(DqAggregateAccumulator accum) {
            double avgScore = accum.totalCount > 0 ? accum.sumDqScore / accum.totalCount : 1.0;
            return DqAggregateResult.builder()
                    .symbol(accum.symbol)
                    .source(accum.source)
                    .totalCount(accum.totalCount)
                    .clockSkewCount(accum.clockSkewCount)
                    .latencySpikeCount(accum.latencySpikeCount)
                    .seqGapCount(accum.seqGapCount)
                    .lowDqScoreCount(accum.lowDqScoreCount)
                    .invalidPayloadCount(accum.invalidPayloadCount)
                    .unknownReasonCount(accum.unknownReasonCount)
                    .avgDqScore(avgScore)
                    .reasonCodes(new ArrayList<>(accum.reasonCodes))
                    .reasonDetails(new ArrayList<>(accum.reasonDetails))
                    .build();
        }

        @Override
        public DqAggregateAccumulator merge(DqAggregateAccumulator a, DqAggregateAccumulator b) {
            if (a.symbol == null) return b;
            if (b.symbol == null) return a;
            a.totalCount += b.totalCount;
            a.clockSkewCount += b.clockSkewCount;
            a.latencySpikeCount += b.latencySpikeCount;
            a.seqGapCount += b.seqGapCount;
            a.lowDqScoreCount += b.lowDqScoreCount;
            a.invalidPayloadCount += b.invalidPayloadCount;
            a.unknownReasonCount += b.unknownReasonCount;
            a.sumDqScore += b.sumDqScore;
            a.reasonCodes.addAll(b.reasonCodes);
            a.reasonDetails.addAll(b.reasonDetails);
            return a;
        }

        private static void incrementReasonCategory(
                DqAggregateAccumulator accum,
                DqReasonCode.Category category) {
            switch (category) {
                case CLOCK_SKEW -> accum.clockSkewCount++;
                case LATENCY_SPIKE -> accum.latencySpikeCount++;
                case SEQ_GAP -> accum.seqGapCount++;
                case LOW_DQ_SCORE -> accum.lowDqScoreCount++;
                case INVALID_PAYLOAD -> accum.invalidPayloadCount++;
            }
        }
    }

    /**
     * 将聚合窗口的结束时间戳绑定至结果的 ProcessWindowFunction。
     */
    public static class DqProcessWindowFunction extends ProcessWindowFunction<DqAggregateResult, DqAggregateResult, String, TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public void process(String key, Context context, Iterable<DqAggregateResult> elements, Collector<DqAggregateResult> out) {
            DqAggregateResult result = elements.iterator().next();
            result.setWindowEnd(context.window().getEnd());
            out.collect(result);
        }
    }

    /**
     * 通过 Async I/O 调用 Python 所有的诊断能力，区分业务未知与调用失败。
     */
    public static final class DqDiagnoseAsyncFunction extends RichAsyncFunction<DqAggregateResult, DqDiagnosisRecord> {
        private static final long serialVersionUID = 1L;

        private final String diagnoseApiUrl;
        private final String diagnoseApiToken;
        private transient HttpClient httpClient;

        public DqDiagnoseAsyncFunction(String diagnoseApiUrl, String diagnoseApiToken) {
            URI endpoint = URI.create(diagnoseApiUrl == null ? "" : diagnoseApiUrl.trim());
            String token = diagnoseApiToken == null ? "" : diagnoseApiToken.trim();
            if (!("http".equalsIgnoreCase(endpoint.getScheme())
                    || "https".equalsIgnoreCase(endpoint.getScheme()))
                    || !"/api/internal/dq/diagnose".equals(endpoint.getPath())) {
                throw new IllegalArgumentException(
                        "diagnose.api.url must target /api/internal/dq/diagnose over HTTP(S)");
            }
            if (token.isBlank()) {
                throw new IllegalArgumentException("diagnose.api.token must be configured");
            }
            this.diagnoseApiUrl = endpoint.toString();
            this.diagnoseApiToken = token;
        }

        @Override
        public void open(OpenContext context) throws Exception {
            super.open(context);
            // 采用 Java 21 高性能 HTTP Client，设置 10s 请求超时控制
            this.httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
        }

        @Override
        public void asyncInvoke(DqAggregateResult input, ResultFuture<DqDiagnosisRecord> resultFuture) {
            if (input == null) {
                resultFuture.complete(Collections.emptyList());
                return;
            }

            // 构建符合 DqDiagnoseRequest 契约的请求 JSON
            Map<String, Object> requestMap = new HashMap<>();
            requestMap.put("symbol", input.getSymbol());
            requestMap.put("source", input.getSource());
            requestMap.put("eventTime", input.getWindowEnd());
            requestMap.put("totalCount", input.getTotalCount());
            requestMap.put("clockSkewCount", input.getClockSkewCount());
            requestMap.put("latencySpikeCount", input.getLatencySpikeCount());
            requestMap.put("seqGapCount", input.getSeqGapCount());
            requestMap.put("lowDqScoreCount", input.getLowDqScoreCount());
            requestMap.put("invalidPayloadCount", input.getInvalidPayloadCount());
            requestMap.put("unknownReasonCount", input.getUnknownReasonCount());
            requestMap.put("avgDqScore", input.getAvgDqScore());
            requestMap.put("reasonCodes", input.getReasonCodes());
            requestMap.put("reasonDetails", input.getReasonDetails());

            String jsonPayload = JsonUtil.toJson(requestMap);

            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(diagnoseApiUrl))
                    .header("Content-Type", "application/json");
            requestBuilder.header("X-Internal-Token", diagnoseApiToken);
            HttpRequest request = requestBuilder
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .timeout(Duration.ofSeconds(10))
                    .build();

            try {
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete((response, failure) -> {
                    DqDiagnosisRecord record;
                    if (failure != null || response == null) {
                        record = failed(input, DqDiagnosisRecord.FailureReason.TRANSPORT_FAILURE);
                    } else if (response.statusCode() != 200) {
                        record = failed(input, DqDiagnosisRecord.FailureReason.HTTP_ERROR);
                    } else {
                        try {
                            // 内部接口返回原始 DTO；公共接口的 ApiResponse 包装不适用于此路由。
                            DiagnosisResponse diagnosis = JsonUtil.fromJsonOrThrow(response.body(), DiagnosisResponse.class);
                            if (!diagnosis.valid()) throw new IllegalArgumentException("invalid diagnosis response");
                            record = record(input).cause(diagnosis.cause()).confidence(diagnosis.confidence())
                                    .suggestedAction(diagnosis.suggestedAction()).executionPath(diagnosis.executionPath())
                                    .degradedReason(diagnosis.degradedReason()).build();
                        } catch (RuntimeException invalid) {
                            record = failed(input, DqDiagnosisRecord.FailureReason.INVALID_RESPONSE);
                        }
                    }
                    resultFuture.complete(Collections.singletonList(record));
                });
            } catch (RuntimeException failure) {
                resultFuture.complete(Collections.singletonList(failed(input, DqDiagnosisRecord.FailureReason.TRANSPORT_FAILURE)));
            }
        }

        @Override
        public void timeout(DqAggregateResult input, ResultFuture<DqDiagnosisRecord> resultFuture) {
            resultFuture.complete(Collections.singletonList(failed(input, DqDiagnosisRecord.FailureReason.TIMEOUT)));
        }

        @Override
        public void close() throws Exception {
            if (httpClient != null) httpClient.shutdownNow();
            super.close();
        }

        private static DqDiagnosisRecord.DqDiagnosisRecordBuilder record(DqAggregateResult input) {
            return DqDiagnosisRecord.builder().eventTime(input.getWindowEnd()).symbol(input.getSymbol())
                    .source(input.getSource()).evidenceRefs(input.getReasonCodes()).autoExecuted(false)
                    .createdAt(System.currentTimeMillis());
        }

        private static DqDiagnosisRecord failed(DqAggregateResult input, DqDiagnosisRecord.FailureReason reason) {
            log.warn("DQ 诊断不可用: reason={}", reason);
            return record(input).executionPath(DqDiagnosisRecord.ExecutionPath.FAILED).degradedReason(reason.name()).build();
        }

        private record DiagnosisResponse(String cause, Float confidence, String suggestedAction, String reason,
                DqDiagnosisRecord.ExecutionPath executionPath, String degradedReason) {
            private static final Set<String> CAUSES = Set.of("clock_skew", "latency_spike", "seq_gap",
                    "low_dq_score", "invalid_payload", "unknown");
            private static final Set<String> ACTIONS = Set.of("quarantine", "throttle", "warn", "ignore");

            boolean valid() {
                return cause != null && CAUSES.contains(cause)
                        && confidence != null && confidence >= 0 && confidence <= 1
                        && suggestedAction != null && ACTIONS.contains(suggestedAction)
                        && reason != null && !reason.isBlank() && reason.length() <= 1000
                        && (executionPath == DqDiagnosisRecord.ExecutionPath.SIDECAR
                                || (executionPath == DqDiagnosisRecord.ExecutionPath.DETERMINISTIC_FALLBACK
                                        && degradedReason != null && !degradedReason.isBlank() && degradedReason.length() <= 256));
            }
        }
    }
}
