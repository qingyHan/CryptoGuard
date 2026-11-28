package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.cep.CepMetricObservation;
import com.crypto.common.cep.CepMetricSeries;
import com.crypto.common.cep.CepConditionEvidence;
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
import org.apache.flink.metrics.Counter;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 真实 Flink CEP 事件时间运行作业。
 *
 * <p>作业在启动时加载一份不可变、带版本的 CEP JSON IR，将一至两个有序步骤转换为
 * Flink NFA Pattern。同一定义可从 checkpoint 恢复，规则升级以新状态受控重提交，不支持运行中
 * 热修改 Pattern。超过 watermark 的事件写入 {@code crypto-kline-late}，可观测且可回放。</p>
 */
@Slf4j
public final class CepRuleRuntimeJob {

    private static final int MAX_RULE_BYTES = CepRuleDefinition.MAX_RULE_BYTES;

    private CepRuleRuntimeJob() {
    }

    public static void main(String[] args) throws Exception {
        ParameterTool params = ParameterTool.fromArgs(args);
        LoadedRule loaded = loadRule(params);
        CepRuleDefinition rule = loaded.definition();
        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String sourceTopic = params.get("kline.source.topic", KafkaTopics.CRYPTO_KLINE);
        String groupId = params.get("kafka.group.id", "flink-cep-" + rule.ruleId() + "-" + rule.definitionHash());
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
                        WatermarkStrategy.noWatermarks(),
                        "CEP Kline Kafka Source",
                kafkaServers, "cep-rule-runtime-job-malformed", KlineData.class)
                .filter(Objects::nonNull)
                .filter(KlineData::isValid)
                .filter(kline -> matchesRuleScope(kline, rule))
                .assignTimestampsAndWatermarks(WatermarkStrategy.<KlineData>forBoundedOutOfOrderness(Duration.ofSeconds(
                                params.getInt("cep.out.of.orderness.seconds", 10)))
                        .withTimestampAssigner((event, timestamp) -> eventTimeMillis(event))
                        .withIdleness(Duration.ofSeconds(30)))
                .name("CEP Rule Symbol Filter");

        SingleOutputStreamOperator<CepKlineEvent> enriched = klines
                .keyBy(kline -> SymbolUtils.normalizeSymbol(kline.getSymbol()))
                .process(new ObservationEnricher(rule))
                .returns(TypeInformation.of(CepKlineEvent.class))
                .name("CEP Closed Window Observations")
                .uid("cep-observations-v2-" + rule.ruleId() + "-" + rule.definitionHash());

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
                // 状态必须绑定语义定义；不同定义不能复用旧观察或部分序列。
                .uid("cep-nfa-v2-" + rule.ruleId() + "-" + rule.definitionHash());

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

        log.info("Starting real Flink CEP runtime: ruleId={}, version={}, definitionHash={}, symbol={}, interval={}, steps={}, sequenceWindowMinutes={}",
                rule.ruleId(), rule.ruleVersion(), rule.definitionHash(), rule.symbol(), rule.interval(),
                rule.steps().size(), rule.sequenceWindowMinutes());
        env.execute(deploymentName(loaded.fileHash()) + rule.ruleId() + "@" + rule.ruleVersion());
    }

    static LoadedRule loadRule(ParameterTool params) throws Exception {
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
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(inline.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String expectedHash = params.get("cep.rule.sha256", hash);
        if (!hash.equals(expectedHash)) {
            throw new IllegalArgumentException("CEP rule content changed after submission was prepared");
        }
        return new LoadedRule(CepRuleDefinition.parse(inline), hash);
    }

    static String deploymentName(String fileHash) {
        return "CEP Rule Runtime v" + CepRuleDefinition.SCHEMA_VERSION + " " + fileHash.substring(0, 16) + " ";
    }

    record LoadedRule(CepRuleDefinition definition, String fileHash) { }

    static Pattern<CepKlineEvent, ?> buildPattern(CepRuleDefinition rule) {
        rule.validate();
        CepRuleDefinition.Step first = rule.steps().getFirst();
        Pattern<CepKlineEvent, CepKlineEvent> pattern = Pattern
                .<CepKlineEvent>begin(first.patternName(), AfterMatchSkipStrategy.skipPastLastEvent())
                .where(new CepRuleCondition(first, 0));
        Pattern<CepKlineEvent, ?> tail = pattern;
        if (rule.steps().size() == 2) {
            CepRuleDefinition.Step second = rule.steps().get(1);
            tail = pattern.followedBy(second.patternName())
                    .where(new CepRuleCondition(second, first.conditions().size()))
                    .within(Duration.ofMinutes(rule.sequenceWindowMinutes()));
        }
        return tail;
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

    static long eventTimeMillis(KlineData event) {
        if (event == null || event.getOpenTime() == null) {
            throw new IllegalArgumentException("CEP kline open time is required");
        }
        long minutes = switch (event.getInterval().toLowerCase(Locale.ROOT)) {
            case "1m" -> 1;
            case "5m" -> 5;
            case "15m" -> 15;
            case "1h" -> 60;
            default -> throw new IllegalArgumentException("unsupported CEP kline interval");
        };
        return DateTimeUtil.utcDateTimeToInstant(event.getOpenTime().plusMinutes(minutes)).toEpochMilli();
    }

    static final class ObservationEnricher
            extends KeyedProcessFunction<String, KlineData, CepKlineEvent> {
        private static final long serialVersionUID = 1L;

        private final CepRuleDefinition rule;
        private final List<CepRuleDefinition.Condition> conditions;
        private transient MapState<Long, CepKlineEvent> pendingByEventTime;
        private transient MapState<Long, CepKlineEvent> historyByEventTime;
        private transient Map<CepMetricObservation.Status, Counter> unknownCounters;

        ObservationEnricher(CepRuleDefinition rule) {
            rule.validate();
            this.rule = rule;
            this.conditions = rule.steps().stream().flatMap(step -> step.conditions().stream()).toList();
        }

        @Override
        public void open(org.apache.flink.api.common.functions.OpenContext openContext) {
            pendingByEventTime = getRuntimeContext().getMapState(
                    new MapStateDescriptor<>("pending-kline-v2", Long.class, CepKlineEvent.class));
            historyByEventTime = getRuntimeContext().getMapState(
                    new MapStateDescriptor<>("closed-kline-history-v2", Long.class, CepKlineEvent.class));
            unknownCounters = new EnumMap<>(CepMetricObservation.Status.class);
            for (CepMetricObservation.Status status : CepMetricObservation.Status.values()) {
                if (status != CepMetricObservation.Status.AVAILABLE) {
                    unknownCounters.put(status, getRuntimeContext().getMetricGroup().addGroup("cep")
                            .counter("observations_unknown_" + status.name().toLowerCase(Locale.ROOT)));
                }
            }
        }

        @Override
        public void processElement(KlineData value, Context context, Collector<CepKlineEvent> out)
                throws Exception {
            long timestamp = eventTimeMillis(value);
            CepKlineEvent flattened = new CepKlineEvent(value);
            if (timestamp <= context.timerService().currentWatermark()) {
                // 下游按原事件时间写 late side output；不改写已经发出的历史观察。
                out.collect(flattened);
                return;
            }
            // 同一业务时间的重复/修正只保留 watermark 前最后一个版本。
            CepKlineEvent previous = pendingByEventTime.get(timestamp);
            if (shouldReplaceSnapshot(previous, flattened)) {
                pendingByEventTime.put(timestamp, flattened);
            }
            context.timerService().registerEventTimeTimer(timestamp);
        }

        private static boolean shouldReplaceSnapshot(CepKlineEvent existing, CepKlineEvent candidate) {
            if (existing == null) {
                return true;
            }
            // insertTimeMs=-1 表示旧数据没有版本：两个无版本快照保持首次到达，
            // 但不能让无版本迟到值覆盖已经确认的有版本修正。
            if (candidate.getInsertTimeMs() < 0L) {
                return false;
            }
            return existing.getInsertTimeMs() < 0L
                    // 同秒版本以同分区后到快照为准；严格更旧版本仍不能覆盖。
                    || candidate.getInsertTimeMs() >= existing.getInsertTimeMs();
        }

        @Override
        public void onTimer(long timestamp, OnTimerContext context, Collector<CepKlineEvent> out)
                throws Exception {
            CepKlineEvent value = pendingByEventTime.get(timestamp);
            if (value == null) {
                return;
            }
            historyByEventTime.put(timestamp, value);
            long oldest = timestamp - rule.requiredHistoryMinutes() * 60_000L + rule.intervalMinutes() * 60_000L;
            List<Long> expired = new ArrayList<>();
            List<CepKlineEvent> history = new ArrayList<>();
            Long boundaryPredecessorTime = null;
            CepKlineEvent boundaryPredecessor = null;
            for (Map.Entry<Long, CepKlineEvent> entry : historyByEventTime.entries()) {
                if (entry.getKey() < oldest) {
                    expired.add(entry.getKey());
                    if (boundaryPredecessorTime == null || entry.getKey() > boundaryPredecessorTime) {
                        boundaryPredecessorTime = entry.getKey();
                        boundaryPredecessor = entry.getValue();
                    }
                } else history.add(entry.getValue());
            }
            // 保留一根窗前事实，才能把断档与从未取得足够历史区分开；状态仍有固定上界。
            for (Long key : expired) {
                if (!key.equals(boundaryPredecessorTime)) historyByEventTime.remove(key);
            }
            if (boundaryPredecessor != null) history.add(boundaryPredecessor);
            history.sort(Comparator.comparingLong(CepKlineEvent::getOpenTimeMs));
            CepMetricSeries series = new CepMetricSeries(history.stream().map(CepKlineEvent::bar).toList(), rule.intervalMinutes());
            CepMetricObservation[] observations = new CepMetricObservation[conditions.size()];
            for (int i = 0; i < conditions.size(); i++) {
                observations[i] = series.observe(series.size() - 1, conditions.get(i));
                Counter counter = unknownCounters.get(observations[i].getStatus());
                if (counter != null) counter.inc();
            }
            // 状态只持有原始事实，派生观察归当前输出所有；避免 heap 与 RocksDB 的引用语义不同。
            CepKlineEvent evaluated = new CepKlineEvent(value.kline());
            evaluated.setObservations(observations);
            out.collect(evaluated);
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
            LocalDateTime triggerTime = DateTimeUtil.timestampToUtcDateTime(eventTimeMillis(kline));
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
            metadata.put("schemaVersion", CepRuleDefinition.SCHEMA_VERSION);
            metadata.put("sequenceWindowMinutes", rule.sequenceWindowMinutes());
            metadata.put("matchedPatternNames", rule.steps().stream()
                    .map(CepRuleDefinition.Step::patternName).toList());
            List<CepConditionEvidence> evidence = new ArrayList<>();
            int observationOffset = 0;
            for (int stepIndex = 0; stepIndex < rule.steps().size(); stepIndex++) {
                CepRuleDefinition.Step step = rule.steps().get(stepIndex);
                CepKlineEvent event = match.get(step.patternName()).getLast();
                CepMetricObservation[] observations = event.getObservations();
                if (observations == null || observations.length < observationOffset + step.conditions().size()) {
                    throw new IllegalArgumentException("CEP match is missing condition observations");
                }
                for (int index = 0; index < step.conditions().size(); index++) {
                    evidence.add(CepConditionEvidence.matched(stepIndex, step.patternName(),
                            eventTimeMillis(event.kline()), step.conditions().get(index),
                            observations[observationOffset + index]));
                }
                observationOffset += step.conditions().size();
            }
            metadata.put("matchedConditions", List.copyOf(evidence));
            metadata.put("matchSummary", evidence.stream().map(CepConditionEvidence::description)
                    .collect(java.util.stream.Collectors.joining("；")));
            return AlertRecord.builder()
                    .alertId(alertId)
                    .alertType(AlertType.CEP_RULE_MATCH)
                    .symbol(symbol)
                    .sourceExchange("composite")
                    .severity(AlertSeverity.HIGH)
                    .triggerTime(triggerTime)
                    .currentPrice(kline.getClose())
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

    }
}
