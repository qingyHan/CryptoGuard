package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.utils.SymbolUtils;
import com.crypto.flink.cep.CepKlineEvent;
import com.crypto.flink.cep.CepRuleCondition;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.KafkaTopicMonitorRedisSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.cep.CEP;
import org.apache.flink.cep.PatternSelectFunction;
import org.apache.flink.cep.PatternStream;
import org.apache.flink.cep.nfa.aftermatch.AfterMatchSkipStrategy;
import org.apache.flink.cep.pattern.Pattern;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.OutputTag;
import org.apache.flink.util.ParameterTool;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 真实 Flink CEP 事件时间运行作业。
 *
 * <p>作业在启动时加载一份不可变、带版本的 CEP JSON IR，将一至两个有序步骤转换为
 * Flink NFA Pattern。规则升级通过 savepoint + 受控重提交流程完成，不宣称支持运行中
 * 热修改 Pattern。超过 watermark 的事件写入 {@code crypto-kline-late}，可观测且可回放。</p>
 */
@Slf4j
public final class CepRuleRuntimeJob {

    private static final int MAX_RULE_BYTES = 64 * 1024;

    private CepRuleRuntimeJob() {
    }

    public static void main(String[] args) throws Exception {
        ParameterTool params = ParameterTool.fromArgs(args);
        CepRuleDefinition rule = loadRule(params);
        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String sourceTopic = params.get("kline.source.topic", KafkaTopics.CRYPTO_KLINE);
        String groupId = params.get("kafka.group.id", "flink-cep-" + rule.ruleId());
        String redisHost = params.get("redis.host", "redis");
        int redisPort = params.getInt("redis.port", 6379);

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        KafkaSource<DecodedKafkaRecord<KlineData>> source = KafkaSource.<DecodedKafkaRecord<KlineData>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(sourceTopic)
                .setGroupId(groupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(
                        params.get("kafka.starting.offsets", "latest")))
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(KlineData.class, "v1.kline-data"))
                .build();

        SingleOutputStreamOperator<KlineData> klines = KafkaDecodedSource.read(env,
                        source,
                        WatermarkStrategy.<KlineData>forBoundedOutOfOrderness(Duration.ofSeconds(
                                        params.getInt("cep.out.of.orderness.seconds", 10)))
                                .withTimestampAssigner((event, timestamp) -> eventTimeMillis(event))
                                .withIdleness(Duration.ofSeconds(30)),
                        "CEP Kline Kafka Source",
                kafkaServers, "cep-rule-runtime-job-malformed", KlineData.class)
                .filter(Objects::nonNull)
                .filter(KlineData::isValid)
                .filter(kline -> matchesRuleScope(kline, rule))
                .name("CEP Rule Symbol Filter");

        SingleOutputStreamOperator<CepKlineEvent> enriched = klines
                .keyBy(kline -> SymbolUtils.normalizeSymbol(kline.getSymbol()))
                .process(new PreviousVolumeEnricher())
                .returns(TypeInformation.of(CepKlineEvent.class))
                .name("CEP Previous Volume Enricher")
                .uid("cep-previous-volume-" + rule.ruleId());

        Pattern<CepKlineEvent, ?> flinkPattern = buildPattern(rule);
        OutputTag<CepKlineEvent> lateTag = new OutputTag<>(
                "cep-late-klines", TypeInformation.of(CepKlineEvent.class));
        PatternStream<CepKlineEvent> patternStream = CEP.pattern(
                        enriched.keyBy(event -> SymbolUtils.normalizeSymbol(event.kline().getSymbol())),
                        flinkPattern)
                .inEventTime()
                .sideOutputLateData(lateTag);

        SingleOutputStreamOperator<AlertRecord> alerts = patternStream
                .select(new CepAlertSelector(rule), TypeInformation.of(AlertRecord.class))
                .name("Flink CEP NFA Matcher")
                // UID 使用持久化规则标识；规则变更必须通过版本和 savepoint 流程执行，不能静默丢弃状态。
                .uid("cep-nfa-" + rule.ruleId());

        alerts.map(JsonUtil::toJson)
                .returns(Types.STRING)
                .sinkTo(jsonSink(kafkaServers, KafkaTopics.CRYPTO_ALERTS,
                        "cep-alert-" + rule.ruleId()))
                .name("CEP Alert Kafka Sink")
                .uid("cep-alert-sink-" + rule.ruleId());

        DataStream<CepKlineEvent> lateEvents = alerts.getSideOutput(lateTag);
        lateEvents.map(event -> JsonUtil.toJson(event.kline()))
                .returns(Types.STRING)
                .sinkTo(jsonSink(kafkaServers, KafkaTopics.CRYPTO_KLINE_LATE,
                        "cep-late-" + rule.ruleId()))
                .name("CEP Late Kline Replay Sink")
                .uid("cep-late-sink-" + rule.ruleId());
        lateEvents.sinkTo(new KafkaTopicMonitorRedisSink<>(
                        KafkaTopics.CRYPTO_KLINE_LATE,
                        "CepRuleRuntimeJob-" + rule.ruleId(),
                        redisHost,
                        redisPort))
                .name("CEP Late Kline Topic Monitor")
                .uid("cep-late-monitor-" + rule.ruleId());

        log.info("Starting real Flink CEP runtime: ruleId={}, version={}, definitionHash={}, symbol={}, interval={}, steps={}, window={}m",
                rule.ruleId(), rule.ruleVersion(), rule.definitionHash(), rule.symbol(), rule.interval(),
                rule.steps().size(), rule.windowSizeMinutes());
        env.execute("CEP Rule Runtime " + rule.ruleId() + "@" + rule.ruleVersion());
    }

    static CepRuleDefinition loadRule(ParameterTool params) throws Exception {
        String inline = params.get("cep.rule.json", System.getenv("CEP_RULE_JSON"));
        String file = params.get("cep.rule.file", "");
        if (inline != null && !inline.isBlank() && !file.isBlank()) {
            throw new IllegalArgumentException("configure exactly one of cep.rule.json or cep.rule.file");
        }
        if (inline == null || inline.isBlank()) {
            if (file.isBlank()) {
                throw new IllegalArgumentException("cep.rule.json or cep.rule.file is required");
            }
            Path path = Path.of(file).toAbsolutePath().normalize();
            if (!Files.isRegularFile(path) || Files.size(path) > MAX_RULE_BYTES) {
                throw new IllegalArgumentException("CEP rule file must be a regular file no larger than 64 KiB");
            }
            inline = Files.readString(path);
        }
        if (inline.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_RULE_BYTES) {
            throw new IllegalArgumentException("CEP rule JSON exceeds 64 KiB");
        }
        return CepRuleDefinition.parse(inline);
    }

    static Pattern<CepKlineEvent, ?> buildPattern(CepRuleDefinition rule) {
        CepRuleDefinition.Step first = rule.steps().getFirst();
        Pattern<CepKlineEvent, CepKlineEvent> pattern = Pattern
                .<CepKlineEvent>begin(first.patternName(), AfterMatchSkipStrategy.skipPastLastEvent())
                .where(new CepRuleCondition(first));
        Pattern<CepKlineEvent, ?> tail = pattern;
        if (rule.steps().size() == 2) {
            CepRuleDefinition.Step second = rule.steps().get(1);
            tail = pattern.followedBy(second.patternName()).where(new CepRuleCondition(second));
        }
        return tail.within(Duration.ofMinutes(rule.windowSizeMinutes()));
    }

    static boolean matchesRuleScope(KlineData kline, CepRuleDefinition rule) {
        return kline != null
                && rule != null
                && rule.symbol().equals(SymbolUtils.normalizeSymbol(kline.getSymbol()))
                && rule.interval().equalsIgnoreCase(kline.getInterval());
    }

    private static KafkaSink<String> jsonSink(String servers, String topic, String transactionPrefix) {
        return KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<String>builder().setBootstrapServers(servers), transactionPrefix)
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(topic)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();
    }

    private static long eventTimeMillis(KlineData event) {
        LocalDateTime time = event == null ? null
                : (event.getCloseTime() == null ? event.getOpenTime() : event.getCloseTime());
        return time == null ? 0L : DateTimeUtil.utcDateTimeToInstant(time).toEpochMilli();
    }

    static final class PreviousVolumeEnricher
            extends KeyedProcessFunction<String, KlineData, CepKlineEvent> {

        private transient ValueState<BigDecimal> previousVolume;
        private transient MapState<Long, CepKlineEvent> pendingByEventTime;

        @Override
        public void open(org.apache.flink.api.common.functions.OpenContext openContext) {
            previousVolume = getRuntimeContext().getState(
                    new ValueStateDescriptor<>("previous-volume", BigDecimal.class));
            pendingByEventTime = getRuntimeContext().getMapState(
                    new MapStateDescriptor<>("pending-kline-by-event-time", Long.class, CepKlineEvent.class));
        }

        @Override
        public void processElement(KlineData value, Context context, Collector<CepKlineEvent> out)
                throws Exception {
            long timestamp = eventTimeMillis(value);
            CepKlineEvent flattened = new CepKlineEvent(value, null);
            if (timestamp <= context.timerService().currentWatermark()) {
                // 仍交给下游 CEP late side output，但不能反向污染在线“上一根”基线。
                out.collect(flattened.withPreviousVolume(previousVolume.value()));
                return;
            }
            // 同一业务时间的重复/修正只保留 watermark 前最后一个版本。
            CepKlineEvent previous = pendingByEventTime.get(timestamp);
            if (isNewerSnapshot(previous, flattened)) {
                pendingByEventTime.put(timestamp, flattened);
            }
            context.timerService().registerEventTimeTimer(timestamp);
        }

        private static boolean isNewerSnapshot(CepKlineEvent existing, CepKlineEvent candidate) {
            if (candidate == null) {
                return false;
            }
            if (existing == null) {
                return true;
            }
            // insertTimeMs=-1 表示旧数据没有版本：两个无版本快照保持首次到达，
            // 但不能让无版本迟到值覆盖已经确认的有版本修正。
            if (candidate.getInsertTimeMs() < 0L) {
                return false;
            }
            return existing.getInsertTimeMs() < 0L
                    || candidate.getInsertTimeMs() > existing.getInsertTimeMs();
        }

        @Override
        public void onTimer(long timestamp, OnTimerContext context, Collector<CepKlineEvent> out)
                throws Exception {
            CepKlineEvent value = pendingByEventTime.get(timestamp);
            if (value == null) {
                return;
            }
            out.collect(value.withPreviousVolume(previousVolume.value()));
            if (value.getVolume() != null) {
                previousVolume.update(value.getVolume());
            }
            pendingByEventTime.remove(timestamp);
        }
    }

    static final class CepAlertSelector
            implements PatternSelectFunction<CepKlineEvent, AlertRecord> {

        private final CepRuleDefinition rule;

        CepAlertSelector(CepRuleDefinition rule) {
            this.rule = rule;
        }

        @Override
        public AlertRecord select(Map<String, List<CepKlineEvent>> match) throws Exception {
            CepKlineEvent last = match.get(rule.steps().getLast().patternName()).getLast();
            KlineData kline = last.kline();
            LocalDateTime triggerTime = kline.getCloseTime() == null
                    ? kline.getOpenTime() : kline.getCloseTime();
            String symbol = SymbolUtils.normalizeSymbol(kline.getSymbol());
            String identity = rule.ruleId() + "|" + rule.ruleVersion() + "|" + rule.definitionHash()
                    + "|" + symbol + "|" + triggerTime;
            String alertId = "cep-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8))).substring(0, 24);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("runtime", "flink-cep-2.0");
            metadata.put("ruleId", rule.ruleId());
            metadata.put("ruleVersion", rule.ruleVersion());
            metadata.put("definitionHash", rule.definitionHash());
            metadata.put("ruleName", rule.ruleName());
            metadata.put("interval", rule.interval());
            metadata.put("windowSizeMinutes", rule.windowSizeMinutes());
            metadata.put("matchedPatternNames", rule.steps().stream()
                    .map(CepRuleDefinition.Step::patternName).toList());
            return AlertRecord.builder()
                    .alertId(alertId)
                    .alertType(alertType(rule.steps().getLast().conditionType()))
                    .symbol(symbol)
                    .sourceExchange("composite")
                    .severity(AlertSeverity.HIGH)
                    .triggerTime(triggerTime)
                    .currentPrice(kline.getClose())
                    .changePercent(kline.calculateChangePercent())
                    .message("CEP rule matched: " + rule.ruleName())
                    .metadata(metadata)
                    .lifecycleStatus(AlertLifecycleStatus.OPEN)
                    .fingerprint("cep:" + rule.ruleId() + ":" + rule.definitionHash() + ":" + symbol)
                    .dedupCount(1)
                    .firstSeenAt(triggerTime)
                    .lastSeenAt(triggerTime)
                    .routingChannel("realtime")
                    .isRead(false)
                    .createdAt(triggerTime)
                    .updatedAt(triggerTime)
                    .build();
        }

        private AlertType alertType(String conditionType) {
            return switch (conditionType) {
                case "PRICE_DROP", "PRICE_BELOW" -> AlertType.PRICE_DROP;
                case "VOLUME_ANOMALY" -> AlertType.VOLUME_ANOMALY;
                case "VOLATILITY_ANOMALY" -> AlertType.VOLATILITY_ANOMALY;
                default -> AlertType.PRICE_SPIKE;
            };
        }
    }
}
