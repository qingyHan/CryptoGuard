package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.dq.DqReasonCode;
import com.crypto.common.dq.DqScorePolicy;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.DqRejectedTradeClickHouseSink;
import com.crypto.flink.sink.DwdTradeClickHouseSink;
import com.crypto.flink.sink.KafkaTopicMonitorRedisSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.serialization.SerializationSchema;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.kafka.clients.producer.ProducerRecord;

import org.apache.flink.metrics.Counter;
import org.apache.flink.metrics.MetricGroup;
import org.apache.flink.metrics.SimpleCounter;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.streaming.api.functions.ProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.OutputTag;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * DWD 明细数仓层 ETL 作业
 *
 * 数据流向: Kafka(crypto-trades) → 数据质量过滤 → 去重(tradeId) → ClickHouse(dwd_trade_norm) + Kafka(crypto-trades-dwd)
 *
 * 与 TradeIngestJob 的区别:
 * - TradeIngestJob: 原封不动落盘 ODS（含 raw_json），不做任何过滤
 * - DwdEtlJob: 剥离 raw_json、过滤低质量数据（dqScore < 0.5）、
 * 按 tradeId 去重（防止 Kafka 重投/多交易所同ID）
 *
 * 独立 consumer group 保证 ODS 和 DWD 两条链路互不影响。
 */
@Slf4j
public class DwdEtlJob {

    /** 补算 DQ 分数（缺少采集侧分数时）的最低阈值；采集侧已打分的只在分数为 0 时隔离（审查 R-05） */
    private static final BigDecimal DQ_SCORE_THRESHOLD = new BigDecimal("0.5000");
    private static final String DQ_STAGE_NAME = "DWD_ETL";
    private static final BigDecimal MAX_PRICE_OR_QUANTITY = new BigDecimal("9999999999.99999999");
    private static final BigDecimal MAX_QUOTE_QUANTITY = new BigDecimal("999999999999.99999999");
    private static final long MAX_UINT32 = 0xFFFF_FFFFL;
    private static final int MAX_TRADE_DECIMAL_SCALE = 8;
    static final String DQ_METRIC_GROUP = "dwd_quality_gate";
    static final String DQ_METRIC_INPUT_TOTAL = "input_total";
    static final String DQ_METRIC_PASSED_TOTAL = "passed_total";
    static final String DQ_METRIC_QUARANTINED_TOTAL = "quarantined_total";
    static final String DQ_METRIC_NULL_DROPPED_TOTAL = "null_dropped_total";
    static final String DQ_METRIC_LATE_EVENT_TOTAL = "late_event_total";
    static final String DQ_METRIC_REASON_GROUP = "quarantine_reason";
    static final String DEDUP_METRIC_GROUP = "dwd_deduplicator";
    static final String DEDUP_METRIC_INPUT_TOTAL = "input_total";
    static final String DEDUP_METRIC_PASSED_TOTAL = "passed_total";
    static final String DEDUP_METRIC_DUPLICATE_DROPPED_TOTAL = "duplicate_dropped_total";

    public static void main(String[] args) throws Exception {
        // ========== 参数 ==========
        final var params = org.apache.flink.util.ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String tradeSourceTopic = FlinkJobParameterUtils.resolveString(
                params,
                "trade.source.topic",
                "trade.source.topic",
                "RAW_TRADE_TOPIC",
                KafkaTopics.CRYPTO_TRADES);
        String tradeOutputTopic = FlinkJobParameterUtils.resolveString(
                params,
                "trade.output.topic",
                "trade.output.topic",
                "DWD_TRADE_TOPIC",
                KafkaTopics.CRYPTO_TRADES_DWD);
        String quarantineTopic = FlinkJobParameterUtils.resolveString(
                params,
                "trade.quarantine.topic",
                "trade.quarantine.topic",
                "DQ_QUARANTINE_TOPIC",
                KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE);
        String clickhouseUrl = params.get("clickhouse.url",
                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC"));
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);
        String redisHost = FlinkJobParameterUtils.resolveString(
                params,
                "redis.host",
                "redis.host",
                "REDIS_HOST",
                "redis");
        int redisPort = params.getInt("redis.port",
                Integer.parseInt(System.getProperty("redis.port",
                        System.getenv().getOrDefault("REDIS_PORT", "6379"))));
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-dwd-etl"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));

        if (tradeSourceTopic.equals(tradeOutputTopic)) {
            throw new IllegalArgumentException("trade.source.topic and trade.output.topic must be different to avoid Kafka feedback loops");
        }

        // ========== 环境 ==========
        // 默认 parallelism 与下游 KlineAggregationJob 对齐为 4，避免单 task 成为
        // 整个 DWD 链路瓶颈；可通过 --parallelism 覆盖。
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 4));
        FlinkCheckpointUtils.configure(env, params);

        // ========== Kafka Source ==========
        KafkaSource<DecodedKafkaRecord<TradeEvent>> source = KafkaSource.<DecodedKafkaRecord<TradeEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(tradeSourceTopic)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID))
                .build();

        KafkaSink<TradeEvent> dwdKafkaSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<TradeEvent>builder()
                                .setBootstrapServers(kafkaServers),
                        "dwd-etl-trade-output")
                .setRecordSerializer(new TradeEventKafkaSerializationSchema(tradeOutputTopic))
                .build();
        KafkaSink<DqRejectedTradeEvent> quarantineKafkaSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<DqRejectedTradeEvent>builder()
                                .setBootstrapServers(kafkaServers),
                        "dwd-etl-dq-quarantine")
                .setRecordSerializer(new DqRejectedTradeKafkaSerializationSchema(quarantineTopic))
                .build();

        log.info("DwdEtlJob starting: sourceTopic={}, outputTopic={}, quarantineTopic={}",
                tradeSourceTopic, tradeOutputTopic, quarantineTopic);

        DataStream<TradeEvent> rawStream = KafkaDecodedSource.read(env,
                source,
                WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((event, ts) ->
                                event == null || event.getEventTime() == null ? 0L : event.getEventTime())
                        .withIdleness(Duration.ofMinutes(1)),
                "Kafka Trade Source (DWD)",
                kafkaServers, "dwd-etl-job-malformed", TradeEvent.class);

        OutputTag<DqRejectedTradeEvent> quarantineTag = new OutputTag<>("dq-quarantine-events", Types.POJO(DqRejectedTradeEvent.class));

        // ========== ETL Pipeline ==========
        SingleOutputStreamOperator<TradeEvent> routedStream = rawStream
                .process(new TradeQualityGate(quarantineTag))
                .name("Trade Quality Gate");

        DataStream<DqRejectedTradeEvent> quarantineStream = routedStream.getSideOutput(quarantineTag);

        DataStream<TradeEvent> dwdStream = routedStream
                // Step 2: 按交易所 + symbol + tradeId 去重（tradeId 仅在单个交易所内唯一）
                // tradeId 缺失时合成键改用 BigDecimal.stripTrailingZeros().toPlainString()，
                // 避免 1.0 与 1.00 的 hashCode 不同导致同一笔被认为不重复。
                .keyBy(DwdEtlJob::deduplicationKey)
                .process(new TradeDeduplicator(Duration.ofHours(
                        Math.max(1, Math.min(24 * 30, params.getInt("dedup.ttl.hours", 48))))))
                .name("Trade Deduplicator");

        // ========== Sink to DWD ==========
        dwdStream
                .sinkTo(new DwdTradeClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("DWD ClickHouse Sink (dwd_trade_norm)");
        dwdStream
                .sinkTo(dwdKafkaSink)
                .name("DWD Kafka Sink (" + tradeOutputTopic + ")");
        dwdStream
                .sinkTo(new KafkaTopicMonitorRedisSink<>(
                        tradeOutputTopic,
                        "DwdEtlJob",
                        redisHost,
                        redisPort))
                .name("DWD Topic Monitor Sink (" + tradeOutputTopic + ")");
        quarantineStream
                .sinkTo(new DqRejectedTradeClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("DQ Quarantine ClickHouse Sink (ads_dq_event_quarantine)");
        quarantineStream
                .sinkTo(quarantineKafkaSink)
                .name("DQ Quarantine Kafka Sink (" + quarantineTopic + ")");
        quarantineStream
                .sinkTo(new KafkaTopicMonitorRedisSink<>(
                        quarantineTopic,
                        "DwdEtlJob",
                        redisHost,
                        redisPort))
                .name("DQ Quarantine Topic Monitor Sink (" + quarantineTopic + ")");

        env.execute("DWD ETL Job — ODS→DWD Trade Normalization");
    }

    static DqRejectedTradeEvent classifyForQuarantine(TradeEvent event) {
        if (event == null) {
            return null;
        }
        String invalidReasonCode = determineInvalidReasonCode(event);
        if (invalidReasonCode != null) {
            return buildRejectedEvent(event, invalidReasonCode, determineInvalidReasonDetail(invalidReasonCode));
        }
        if (event.getDqScore() == null) {
            // 缺少采集侧分数（旁路、历史事件）：按补算分数与阈值判定，补算本身已更保守
            event.setDqScore(computeFallbackDqScore(event));
            if (event.getDqScore().compareTo(DQ_SCORE_THRESHOLD) < 0) {
                return buildRejectedEvent(
                        event,
                        DqReasonCode.LOW_DQ_SCORE.wireCode(),
                        "fallback dqScore=" + event.getDqScore() + " below threshold=" + DQ_SCORE_THRESHOLD);
            }
            return null;
        }
        // 采集侧已打分（审查 R-05，用户决定）：分数随延迟连续下降，只用于融合价降权；DWD 只隔离分数为 0 的成交
        // （数据无效，或延迟达到 120 秒、已不能当作实时成交）。迟到但仍有效的成交照常进 K 线，成交量不缺。
        if (event.getDqScore().signum() <= 0) {
            return buildRejectedEvent(
                    event,
                    DqReasonCode.LOW_DQ_SCORE.wireCode(),
                    "dqScore=" + event.getDqScore() + " (stale or invalid at the collector)");
        }
        return null;
    }

    private static BigDecimal computeFallbackDqScore(TradeEvent event) {
        return DqScorePolicy.fallbackScore(event.getPrice(), event.getQuantity(), event.getLatencyMs());
    }

    /**
     * 构建交易去重键。交易所成交编号只保证来源内唯一，因此来源必须是键的一部分。
     * 无成交编号时使用稳定业务字段合成键，数值统一去除无意义尾零。
     */
    static String deduplicationKey(TradeEvent event) {
        String exchange = normalizeKeyPart(event.getSourceExchange(), "UNKNOWN_EXCHANGE");
        String symbol = normalizeKeyPart(event.getSymbol(), "UNKNOWN_SYMBOL");
        if (event.getTradeId() != null) {
            return exchange + "|" + symbol + "|id:" + event.getTradeId();
        }
        // 非数字成交编号（如 Bybit）同样是来源内唯一标识，优先于内容合成键（C-02）。
        if (event.getSourceTradeId() != null && !event.getSourceTradeId().isBlank()) {
            return exchange + "|" + symbol + "|sid:" + event.getSourceTradeId().trim();
        }
        return String.join(
                "|",
                exchange,
                symbol,
                "synthetic",
                String.valueOf(event.getEventTime()),
                String.valueOf(event.getTradeTime()),
                decimalKey(event.getPrice()),
                decimalKey(event.getQuantity()),
                String.valueOf(event.getIsBuyerMaker()));
    }

    private static String normalizeKeyPart(String value, String fallback) {
        return value == null || value.isBlank()
                ? fallback
                : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String decimalKey(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    private static DqRejectedTradeEvent buildRejectedEvent(TradeEvent event, String reasonCode, String reasonDetail) {
        BigDecimal price = event.getPrice() == null ? BigDecimal.ZERO : event.getPrice();
        BigDecimal quantity = event.getQuantity() == null ? BigDecimal.ZERO : event.getQuantity();
        return DqRejectedTradeEvent.builder()
                .eventTime(event.getEventTime())
                .quarantinedAt(System.currentTimeMillis())
                .stdSymbol(event.getSymbol())
                .sourceExchange(event.getSourceExchange())
                .sourceSymbol(event.getSourceSymbol())
                .tradeId(event.getTradeId() == null ? "" : String.valueOf(event.getTradeId()))
                .side(Boolean.TRUE.equals(event.getIsBuyerMaker()) ? "SELL" : "BUY")
                .price(event.getPrice())
                .quantity(event.getQuantity())
                .quoteQty(safeQuoteQuantity(price, quantity))
                .latencyMs(event.getLatencyMs())
                .dqScore(event.getDqScore())
                .reasonCode(reasonCode)
                .reasonDetail(reasonDetail)
                .stage(DQ_STAGE_NAME)
                .rawEventJson(JsonUtil.toJson(event))
                .build();
    }

    private static String determineInvalidReasonCode(TradeEvent event) {
        if (event.getSourceExchange() == null || event.getSourceExchange().isBlank()
                || event.getSourceSymbol() == null || event.getSourceSymbol().isBlank()) {
            return DqReasonCode.INVALID_SOURCE_IDENTITY.wireCode();
        }
        if (event.getSymbol() == null || event.getSymbol().isBlank()) {
            return DqReasonCode.INVALID_SYMBOL.wireCode();
        }
        if (event.getPrice() == null || event.getPrice().compareTo(BigDecimal.ZERO) <= 0) {
            return DqReasonCode.INVALID_PRICE.wireCode();
        }
        if (event.getQuantity() == null || event.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            return DqReasonCode.INVALID_QUANTITY.wireCode();
        }
        if (event.getEventTime() == null || event.getEventTime() <= 0) {
            return DqReasonCode.INVALID_EVENT_TIME.wireCode();
        }
        if (event.getTradeTime() == null || event.getTradeTime() <= 0) {
            return DqReasonCode.INVALID_TRADE_TIME.wireCode();
        }
        if (event.getLatencyMs() != null
                && (event.getLatencyMs() < 0 || event.getLatencyMs() > MAX_UINT32)) {
            return DqReasonCode.INVALID_LATENCY.wireCode();
        }
        if (event.getDqScore() != null
                && (event.getDqScore().compareTo(BigDecimal.ZERO) < 0
                || event.getDqScore().compareTo(BigDecimal.ONE) > 0)) {
            return DqReasonCode.INVALID_DQ_SCORE.wireCode();
        }
        if (event.getPrice().compareTo(MAX_PRICE_OR_QUANTITY) > 0
                || event.getQuantity().compareTo(MAX_PRICE_OR_QUANTITY) > 0) {
            return DqReasonCode.INVALID_DECIMAL_RANGE.wireCode();
        }
        BigDecimal quoteQty = event.getPrice().multiply(event.getQuantity());
        if (quoteQty.compareTo(MAX_QUOTE_QUANTITY) > 0) {
            return DqReasonCode.INVALID_DECIMAL_RANGE.wireCode();
        }
        return null;
    }

    private static BigDecimal safeQuoteQuantity(BigDecimal price, BigDecimal quantity) {
        if (price.signum() <= 0 || quantity.signum() <= 0
                || price.compareTo(MAX_PRICE_OR_QUANTITY) > 0
                || quantity.compareTo(MAX_PRICE_OR_QUANTITY) > 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal quote = price.multiply(quantity).setScale(MAX_TRADE_DECIMAL_SCALE, RoundingMode.HALF_UP);
        return quote.compareTo(MAX_QUOTE_QUANTITY) > 0 ? BigDecimal.ZERO : quote;
    }

    private static String determineInvalidReasonDetail(String reasonCode) {
        return switch (reasonCode) {
            case "INVALID_SOURCE_IDENTITY" -> "source exchange and source symbol are required and must be consistent";
            case "INVALID_SYMBOL" -> "symbol is blank";
            case "INVALID_PRICE" -> "price is null or <= 0";
            case "INVALID_QUANTITY" -> "quantity is null or <= 0";
            case "INVALID_EVENT_TIME" -> "eventTime is null or <= 0";
            case "INVALID_TRADE_TIME" -> "tradeTime is null or <= 0";
            case "INVALID_LATENCY" -> "latencyMs is negative or exceeds UInt32 range";
            case "INVALID_DQ_SCORE" -> "dqScore must be within [0,1]";
            case "INVALID_DECIMAL_RANGE" -> "price, quantity or quote quantity exceeds ClickHouse Decimal range";
            case "INVALID_DECIMAL_SCALE" -> "value exceeds the configured storage precision";
            default -> "trade event failed the DWD quality contract";
        };
    }

    static class DqQualityGateMetrics {
        private final Counter inputTotal;
        private final Counter passedTotal;
        private final Counter quarantinedTotal;
        private final Counter nullDroppedTotal;
        private final Counter lateEventTotal;
        private final Function<String, Counter> reasonCounterFactory;
        private final Map<String, Counter> quarantineReasonCounters = new LinkedHashMap<>();

        DqQualityGateMetrics(Counter inputTotal,
                             Counter passedTotal,
                             Counter quarantinedTotal,
                             Counter nullDroppedTotal,
                             Counter lateEventTotal,
                             Function<String, Counter> reasonCounterFactory) {
            this.inputTotal = Objects.requireNonNull(inputTotal, "inputTotal");
            this.passedTotal = Objects.requireNonNull(passedTotal, "passedTotal");
            this.quarantinedTotal = Objects.requireNonNull(quarantinedTotal, "quarantinedTotal");
            this.nullDroppedTotal = Objects.requireNonNull(nullDroppedTotal, "nullDroppedTotal");
            this.lateEventTotal = Objects.requireNonNull(lateEventTotal, "lateEventTotal");
            this.reasonCounterFactory = Objects.requireNonNull(reasonCounterFactory, "reasonCounterFactory");
        }

        static DqQualityGateMetrics from(MetricGroup metricGroup) {
            MetricGroup group = metricGroup.addGroup(DQ_METRIC_GROUP);
            MetricGroup reasonGroup = group.addGroup(DQ_METRIC_REASON_GROUP);
            return new DqQualityGateMetrics(
                    group.counter(DQ_METRIC_INPUT_TOTAL),
                    group.counter(DQ_METRIC_PASSED_TOTAL),
                    group.counter(DQ_METRIC_QUARANTINED_TOTAL),
                    group.counter(DQ_METRIC_NULL_DROPPED_TOTAL),
                    group.counter(DQ_METRIC_LATE_EVENT_TOTAL),
                    reason -> reasonGroup.counter(reason));
        }

        static DqQualityGateMetrics local() {
            return new DqQualityGateMetrics(
                    new SimpleCounter(),
                    new SimpleCounter(),
                    new SimpleCounter(),
                    new SimpleCounter(),
                    new SimpleCounter(),
                    ignored -> new SimpleCounter());
        }

        void recordInput() {
            inputTotal.inc();
        }

        void recordAccepted() {
            passedTotal.inc();
        }

        void recordQuarantined(DqRejectedTradeEvent event) {
            quarantinedTotal.inc();
            quarantineReasonCounters
                    .computeIfAbsent(normalizeReasonCode(event == null ? null : event.getReasonCode()), reasonCounterFactory)
                    .inc();
        }

        void recordNullDropped() {
            nullDroppedTotal.inc();
        }

        void recordLateEvent() {
            lateEventTotal.inc();
        }

        Snapshot snapshot() {
            Map<String, Long> reasonCounts = new LinkedHashMap<>();
            quarantineReasonCounters.forEach((reason, counter) -> reasonCounts.put(reason, counter.getCount()));
            return new Snapshot(
                    inputTotal.getCount(),
                    passedTotal.getCount(),
                    quarantinedTotal.getCount(),
                    nullDroppedTotal.getCount(),
                    lateEventTotal.getCount(),
                    Map.copyOf(reasonCounts));
        }

        private String normalizeReasonCode(String reasonCode) {
            if (reasonCode == null || reasonCode.isBlank()) {
                return "UNKNOWN";
            }
            return reasonCode.trim().toUpperCase().replaceAll("[^A-Z0-9_]", "_");
        }

        record Snapshot(
                long inputTotal,
                long passedTotal,
                long quarantinedTotal,
                long nullDroppedTotal,
                long lateEventTotal,
                Map<String, Long> quarantineReasonCounts
        ) {
        }
    }

    static class DeduplicationMetrics {
        private final Counter inputTotal;
        private final Counter passedTotal;
        private final Counter duplicateDroppedTotal;

        DeduplicationMetrics(Counter inputTotal,
                             Counter passedTotal,
                             Counter duplicateDroppedTotal) {
            this.inputTotal = Objects.requireNonNull(inputTotal, "inputTotal");
            this.passedTotal = Objects.requireNonNull(passedTotal, "passedTotal");
            this.duplicateDroppedTotal = Objects.requireNonNull(duplicateDroppedTotal, "duplicateDroppedTotal");
        }

        static DeduplicationMetrics from(MetricGroup metricGroup) {
            MetricGroup group = metricGroup.addGroup(DEDUP_METRIC_GROUP);
            return new DeduplicationMetrics(
                    group.counter(DEDUP_METRIC_INPUT_TOTAL),
                    group.counter(DEDUP_METRIC_PASSED_TOTAL),
                    group.counter(DEDUP_METRIC_DUPLICATE_DROPPED_TOTAL));
        }

        static DeduplicationMetrics local() {
            return new DeduplicationMetrics(
                    new SimpleCounter(),
                    new SimpleCounter(),
                    new SimpleCounter());
        }

        void recordInput() {
            inputTotal.inc();
        }

        void recordPassed() {
            passedTotal.inc();
        }

        void recordDuplicateDropped() {
            duplicateDroppedTotal.inc();
        }

        Snapshot snapshot() {
            return new Snapshot(
                    inputTotal.getCount(),
                    passedTotal.getCount(),
                    duplicateDroppedTotal.getCount());
        }

        record Snapshot(
                long inputTotal,
                long passedTotal,
                long duplicateDroppedTotal
        ) {
        }
    }

    /**
     * 基于 Flink Keyed State 的精确去重
     *
     * 以 symbol|tradeId 为 key，首条写入后标记 seen=true，
     * TTL 默认 48 小时，可通过 {@code --dedup.ttl.hours} 调整（最长 30 天）。
     */
    static class TradeDeduplicator extends KeyedProcessFunction<String, TradeEvent, TradeEvent> {
        private transient ValueState<Boolean> seenState;
        private transient DeduplicationMetrics metrics;
        private final Duration stateTtl;

        private TradeDeduplicator() {
            this(Duration.ofHours(48));
        }

        TradeDeduplicator(DeduplicationMetrics metrics) {
            this(Duration.ofHours(48), metrics);
        }

        TradeDeduplicator(Duration stateTtl) {
            this(stateTtl, null);
        }

        private TradeDeduplicator(Duration stateTtl, DeduplicationMetrics metrics) {
            this.stateTtl = stateTtl == null || stateTtl.isNegative() || stateTtl.isZero()
                    ? Duration.ofHours(48) : stateTtl;
            this.metrics = metrics;
        }

        @Override
        public void open(OpenContext openContext) throws Exception {
            ValueStateDescriptor<Boolean> desc =
                    new ValueStateDescriptor<>("trade-seen", Types.BOOLEAN);
            // TTL 覆盖交易所重连/回补窗口，防止短 TTL 让历史重复穿透 DWD。
            var ttlConfig = org.apache.flink.api.common.state.StateTtlConfig.newBuilder(
                            stateTtl)
                    .setUpdateType(org.apache.flink.api.common.state.StateTtlConfig.UpdateType.OnCreateAndWrite)
                    .setStateVisibility(org.apache.flink.api.common.state.StateTtlConfig.StateVisibility.NeverReturnExpired)
                    .build();
            desc.enableTimeToLive(ttlConfig);
            seenState = getRuntimeContext().getState(desc);
            if (metrics == null) {
                metrics = DeduplicationMetrics.from(getRuntimeContext().getMetricGroup());
            }
        }

        @Override
        public void processElement(TradeEvent event, Context ctx, Collector<TradeEvent> out) throws Exception {
            if (event == null) {
                return;
            }
            metrics.recordInput();
            Boolean seen = seenState.value();
            if (seen == null || !seen) {
                seenState.update(true);
                metrics.recordPassed();
                out.collect(event);
            } else {
                metrics.recordDuplicateDropped();
            }
        }
    }

    static class TradeQualityGate extends ProcessFunction<TradeEvent, TradeEvent> {
        private final OutputTag<DqRejectedTradeEvent> quarantineTag;
        private transient DqQualityGateMetrics metrics;

        TradeQualityGate(OutputTag<DqRejectedTradeEvent> quarantineTag) {
            this(quarantineTag, null);
        }

        TradeQualityGate(OutputTag<DqRejectedTradeEvent> quarantineTag, DqQualityGateMetrics metrics) {
            this.quarantineTag = quarantineTag;
            this.metrics = metrics;
        }

        @Override
        public void open(OpenContext openContext) {
            if (metrics == null) {
                metrics = DqQualityGateMetrics.from(getRuntimeContext().getMetricGroup());
            }
        }

        @Override
        public void processElement(TradeEvent event, Context ctx, Collector<TradeEvent> out) {
            if (event == null) {
                metrics.recordNullDropped();
                return;
            }
            metrics.recordInput();
            if (isLateEvent(event, ctx)) {
                metrics.recordLateEvent();
            }
            DqRejectedTradeEvent rejected = classifyForQuarantine(event);
            if (rejected != null) {
                metrics.recordQuarantined(rejected);
                ctx.output(quarantineTag, rejected);
                return;
            }
            metrics.recordAccepted();
            out.collect(event);
        }

        private boolean isLateEvent(TradeEvent event, Context ctx) {
            if (event.getEventTime() == null) {
                return false;
            }
            long currentWatermark = ctx.timerService().currentWatermark();
            return currentWatermark != Long.MIN_VALUE && event.getEventTime() < currentWatermark;
        }
    }

    private static class TradeEventKafkaSerializationSchema implements KafkaRecordSerializationSchema<TradeEvent> {
        private static final long serialVersionUID = 1L;

        private final String topic;
        private final SerializationSchema<String> stringSchema = new SerializationSchema<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public byte[] serialize(String element) {
                return element == null ? null : element.getBytes(StandardCharsets.UTF_8);
            }
        };

        private TradeEventKafkaSerializationSchema(String topic) {
            this.topic = topic;
        }

        @Override
        public ProducerRecord<byte[], byte[]> serialize(
                TradeEvent event,
                KafkaRecordSerializationSchema.KafkaSinkContext context,
                Long timestamp) {
            byte[] key = stringSchema.serialize(event == null ? null : event.getSymbol());
            byte[] value = stringSchema.serialize(JsonUtil.toJson(event));
            return new ProducerRecord<>(topic, null, timestamp, key, value);
        }
    }

    private static class DqRejectedTradeKafkaSerializationSchema implements KafkaRecordSerializationSchema<DqRejectedTradeEvent> {
        private static final long serialVersionUID = 1L;

        private final String topic;
        private final SerializationSchema<String> stringSchema = new SerializationSchema<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public byte[] serialize(String element) {
                return element == null ? null : element.getBytes(StandardCharsets.UTF_8);
            }
        };

        private DqRejectedTradeKafkaSerializationSchema(String topic) {
            this.topic = topic;
        }

        @Override
        public ProducerRecord<byte[], byte[]> serialize(
                DqRejectedTradeEvent event,
                KafkaRecordSerializationSchema.KafkaSinkContext context,
                Long timestamp) {
            byte[] key = stringSchema.serialize(event == null ? null : event.getStdSymbol());
            byte[] value = stringSchema.serialize(JsonUtil.toJson(event));
            return new ProducerRecord<>(topic, null, timestamp, key, value);
        }
    }

}
