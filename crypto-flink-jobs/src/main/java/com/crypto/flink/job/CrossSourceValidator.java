package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.DqSuspectEvent;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.DqSuspectEventClickHouseSink;
import com.crypto.flink.sink.KafkaTopicMonitorRedisSink;
import com.crypto.flink.sink.TrustDeviationRedisSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SerializationSchema;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;
import org.apache.flink.util.OutputTag;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 交叉数据源验证作业 (3.3)
 * <p>
 * 跨交易所价格交叉证伪：在同一交易对的 5 秒翻滚窗口中，
 * 对比来自不同交易所（binance、okx、bybit 等）的中位价格，
 * 检测单一来源偏离共识中位价 ≥ 3σ 的异常行情，并将可疑事件发布到 Kafka。
 * </p>
 *
 * <h3>数据流向：</h3>
 * <p>
 * Kafka(crypto-trades-dwd) → keyBy(symbol) → 5s TumblingWindow
 * → CrossSourceWindowFunction → Kafka / ClickHouse / Redis 短期偏离信号
 * </p>
 *
 * <h3>检测逻辑：</h3>
 * <ol>
 *   <li>收集窗口内所有 TradeEvent，按 sourceExchange 分组</li>
 *   <li>计算每个来源的中位价格</li>
 *   <li>对每个来源计算“其余来源”的 peer 中位共识与离散尺度</li>
 *   <li>尺度使用 peer 标准差和相对价格噪声底线的较大者</li>
 *   <li>某来源相对 peer 共识的标准化偏离达到阈值时发射 DqSuspectEvent</li>
 * </ol>
 */
@Slf4j
public class CrossSourceValidator {

    public static void main(String[] args) throws Exception {
        // ========== 参数 ==========
        final ParameterTool params = ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-cross-source-validator"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));
        String dwdTradeTopic = params.get("trade.source.topic", KafkaTopics.CRYPTO_TRADES_DWD);
        double sigmaThreshold = params.getDouble("deviation.sigma.threshold", 3.0);
        int minSourcesRequired = params.getInt("min.sources.required", 3);
        double minRelativeScale = params.getDouble("deviation.min.relative.scale", 0.005);
        String redisHost = params.get("redis.host", "redis");
        int redisPort = params.getInt("redis.port", 6379);
        int deviationSignalTtlSeconds = params.getInt("deviation.signal.ttl.seconds", 180);
        String clickhouseUrl = params.get("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC");
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);

        // ========== 环境 ==========
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        // ========== Kafka Source ==========
        KafkaSource<DecodedKafkaRecord<TradeEvent>> source = KafkaSource.<DecodedKafkaRecord<TradeEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(dwdTradeTopic)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID))
                .build();

        DataStream<TradeEvent> tradeStream = KafkaDecodedSource.read(env,
                source,
                WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((event, ts) ->
                                event == null || event.getEventTime() == null ? 0L : event.getEventTime())
                        .withIdleness(Duration.ofMinutes(1)),
                "Kafka Trade Source (CrossSourceValidator)",
                kafkaServers, "cross-source-validator-malformed", TradeEvent.class);

        // ========== 交叉验证管线 ==========
        OutputTag<TradeEvent> lateTradeTag = new OutputTag<>(
                "late-cross-source-trades", TypeInformation.of(TradeEvent.class));
        SingleOutputStreamOperator<DqSuspectEvent> suspectStream = tradeStream
                .filter(event -> event != null
                        && event.getSymbol() != null
                        && event.getSourceExchange() != null
                        && event.getPrice() != null)
                .keyBy(TradeEvent::getSymbol)
                .window(TumblingEventTimeWindows.of(Duration.ofSeconds(5)))
                // 只在窗口首次关闭时发射一次；迟到数据进入专用回放流，
                // 避免同一 symbol/window/source 在 Kafka 和告警表中重复发射。
                .allowedLateness(Duration.ZERO)
                .sideOutputLateData(lateTradeTag)
                .process(new CrossSourceWindowFunction(sigmaThreshold, minSourcesRequired, minRelativeScale))
                .name("Cross Source Window Validator");
        DataStream<TradeEvent> lateTrades = suspectStream.getSideOutput(lateTradeTag);

        log.info("CrossSourceValidator starting: sigmaThreshold={}, minSourcesRequired={}, "
                        + "minRelativeScale={}, deviationSignalTtlSeconds={}",
                sigmaThreshold, minSourcesRequired, minRelativeScale, deviationSignalTtlSeconds);

        // ========== Kafka Sink ==========
        KafkaSink<DqSuspectEvent> suspectSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<DqSuspectEvent>builder()
                                .setBootstrapServers(kafkaServers),
                        "cross-source-validator-suspect-sink")
                .setRecordSerializer(new SuspectEventKafkaSerializationSchema(
                        KafkaTopics.CRYPTO_TRADES_SUSPECT))
                .build();

        suspectStream.sinkTo(suspectSink).name("Suspect Event Kafka Sink");
        suspectStream
                .sinkTo(new DqSuspectEventClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("ClickHouse ads_dq_suspect_events Sink");
        suspectStream
                .sinkTo(new TrustDeviationRedisSink(redisHost, redisPort, deviationSignalTtlSeconds))
                .name("Redis cross-source deviation signal Sink");
        KafkaSink<String> lateTradeSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<String>builder().setBootstrapServers(kafkaServers),
                        "cross-source-late-trades")
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(KafkaTopics.CRYPTO_TRADES_LATE)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();
        lateTrades.map(JsonUtil::toJson)
                .returns(Types.STRING)
                .sinkTo(lateTradeSink)
                .name("Cross Source Late Trade Replay Sink");
        lateTrades.sinkTo(new KafkaTopicMonitorRedisSink<>(
                        KafkaTopics.CRYPTO_TRADES_LATE,
                        "CrossSourceValidator",
                        redisHost,
                        redisPort))
                .name("Cross Source Late Trade Topic Monitor");

        env.execute("Cross Source Validator — Multi-Exchange Price Verification");
    }

    // ==================== 窗口函数 ====================

    /**
     * 交叉来源验证窗口函数
     * <p>
     * 在每个 5 秒窗口内，收集所有 TradeEvent 并按来源交易所分组，
     * 计算各来源中位价及相对 peer 共识的标准化偏离。
     * </p>
     */
    static class CrossSourceWindowFunction
            extends ProcessWindowFunction<TradeEvent, DqSuspectEvent, String, TimeWindow> {

        private static final long serialVersionUID = 1L;

        private final double sigmaThreshold;
        private final int minSourcesRequired;
        private final double minRelativeScale;

        CrossSourceWindowFunction(double sigmaThreshold, int minSourcesRequired, double minRelativeScale) {
            this.sigmaThreshold = sigmaThreshold;
            this.minSourcesRequired = minSourcesRequired;
            this.minRelativeScale = minRelativeScale;
        }

        @Override
        public void process(String symbol,
                            ProcessWindowFunction<TradeEvent, DqSuspectEvent, String, TimeWindow>.Context context,
                            Iterable<TradeEvent> elements,
                            Collector<DqSuspectEvent> out) {

            // 按来源交易所分组收集价格
            Map<String, List<Double>> pricesBySource = new HashMap<>();

            for (TradeEvent event : elements) {
                double price = event.getPrice().doubleValue();
                pricesBySource
                        .computeIfAbsent(event.getSourceExchange(), k -> new ArrayList<>())
                        .add(price);
            }

            long windowEnd = context.window().getEnd();
            detectSuspects(symbol, windowEnd, pricesBySource, sigmaThreshold,
                    minSourcesRequired, minRelativeScale).forEach(out::collect);
        }
    }

    // ==================== 统计工具方法 ====================

    static String stableEventId(String symbol, long windowEnd, String source) {
        String raw = symbol + "|" + windowEnd + "|" + source;
        return UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * 逐来源对比其余来源的中位共识，返回能够明确归因的偏离事件。
     *
     * @param symbol 归一化交易对
     * @param windowEnd 窗口结束时间，Unix 毫秒
     * @param pricesBySource 按来源分组的有效价格
     * @param sigmaThreshold 偏离倍数阈值
     * @param minSourcesRequired 最低来源数；生产环境应不少于三源
     * @param minRelativeScale 相对价格噪声底线，避免 peer 完全一致时除零
     * @return 不可变的可疑事件列表
     */
    static List<DqSuspectEvent> detectSuspects(
            String symbol,
            long windowEnd,
            Map<String, List<Double>> pricesBySource,
            double sigmaThreshold,
            int minSourcesRequired,
            double minRelativeScale) {
        if (pricesBySource == null || pricesBySource.size() < Math.max(2, minSourcesRequired)) {
            return List.of();
        }
        Map<String, Double> sourceMedians = new HashMap<>();
        pricesBySource.forEach((source, prices) -> {
            double median = computeMedian(prices);
            if (source != null && !source.isBlank() && Double.isFinite(median) && median > 0.0) {
                sourceMedians.put(source, median);
            }
        });
        if (sourceMedians.size() < Math.max(2, minSourcesRequired)) {
            return List.of();
        }

        double safeSigmaThreshold = Math.max(0.0, sigmaThreshold);
        double safeRelativeScale = Math.max(0.000001, minRelativeScale);
        List<DqSuspectEvent> suspects = new ArrayList<>();
        for (Map.Entry<String, Double> entry : sourceMedians.entrySet()) {
            List<Double> peerMedians = sourceMedians.entrySet().stream()
                    .filter(peer -> !peer.getKey().equals(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .toList();
            double peerConsensus = computeMedian(peerMedians);
            double peerStddev = computeStddev(peerMedians);
            double deviationScale = Math.max(peerStddev, Math.abs(peerConsensus) * safeRelativeScale);
            if (deviationScale <= 0.0) {
                continue;
            }
            double sourceMedian = entry.getValue();
            double deviation = Math.abs(sourceMedian - peerConsensus);
            double deviationSigma = deviation / deviationScale;
            if (deviationSigma < safeSigmaThreshold) {
                continue;
            }
            DqSuspectEvent suspect = DqSuspectEvent.builder()
                    .eventId(stableEventId(symbol, windowEnd, entry.getKey()))
                    .timestamp(windowEnd)
                    .symbol(symbol)
                    .suspectSource(entry.getKey())
                    .sourceMedian(sourceMedian)
                    .consensusMedian(peerConsensus)
                    // 兼容既有存储列名 stddev；此处保存实际用于标准化的 peer scale，保证 sigma 可复算。
                    .stddev(deviationScale)
                    .deviation(deviation)
                    .deviationSigma(deviationSigma)
                    .build();
            suspects.add(suspect);
            log.warn("跨源偏离告警: symbol={}, source={}, deviationSigma={}, sourceMedian={}, "
                            + "peerConsensus={}, deviationScale={}",
                    symbol, entry.getKey(), String.format("%.2f", deviationSigma),
                    sourceMedian, peerConsensus, deviationScale);
        }
        return List.copyOf(suspects);
    }

    /**
     * 计算中位数
     * <p>
     * 对价格列表排序后取中间值；偶数个元素取中间两个的平均值。
     * </p>
     *
     * @param values 价格列表（非空）
     * @return 中位数
     */
    static double computeMedian(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0.0;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int size = sorted.size();
        if (size % 2 == 1) {
            return sorted.get(size / 2);
        } else {
            return (sorted.get(size / 2 - 1) + sorted.get(size / 2)) / 2.0;
        }
    }

    /**
     * 计算总体标准差
     * <p>
     * 使用总体标准差公式 σ = sqrt(Σ(xi - μ)² / N)。
     * 当列表不足 2 个元素时返回 0.0。
     * </p>
     *
     * @param values 价格列表
     * @return 标准差
     */
    static double computeStddev(List<Double> values) {
        if (values == null || values.size() < 2) {
            return 0.0;
        }
        double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double sumSquaredDiff = values.stream()
                .mapToDouble(v -> (v - mean) * (v - mean))
                .sum();
        return Math.sqrt(sumSquaredDiff / values.size());
    }

    // ==================== Kafka 序列化 ====================

    /**
     * DqSuspectEvent Kafka 序列化器
     * <p>
     * 使用 {@link JsonUtil#toJson(Object)} 将 DqSuspectEvent 序列化为 JSON 字符串，
     * 以 symbol 作为 Kafka 分区键。
     * </p>
     */
    private static class SuspectEventKafkaSerializationSchema
            implements KafkaRecordSerializationSchema<DqSuspectEvent> {

        private static final long serialVersionUID = 1L;

        private final String topic;
        private final SerializationSchema<String> stringSchema = new SerializationSchema<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public byte[] serialize(String element) {
                return element == null ? null : element.getBytes(StandardCharsets.UTF_8);
            }
        };

        private SuspectEventKafkaSerializationSchema(String topic) {
            this.topic = topic;
        }

        @Override
        public ProducerRecord<byte[], byte[]> serialize(
                DqSuspectEvent event,
                KafkaRecordSerializationSchema.KafkaSinkContext context,
                Long timestamp) {
            byte[] key = stringSchema.serialize(event == null ? null : event.getSymbol());
            byte[] value = stringSchema.serialize(JsonUtil.toJson(event));
            return new ProducerRecord<>(topic, null, timestamp, key, value);
        }
    }
}
