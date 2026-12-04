package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.lineage.CanonicalKlineContract;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.sink.KeyedJsonRecordSerializer;
import com.crypto.flink.analytics.EnhancedAlertEngine;
import com.crypto.flink.analytics.RealTimeAnalyzer;
import com.crypto.flink.analytics.RealTimeAnalyzer.AnalysisResult;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.CanonicalSourceBinding;
import com.crypto.flink.config.ClickHouseJdbcUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.function.KlineWindowBoundaryFunction;
import com.crypto.flink.function.CanonicalTradeAggregateFunction;
import com.crypto.flink.function.CanonicalTradeSourceGuard;
import com.crypto.flink.function.CompleteWindowBootstrapGuard;
import com.crypto.flink.function.KlineToKlineAggregateFunction;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.ClickHouseSink;
import com.crypto.flink.sink.DwsKlineClickHouseSink;
import com.crypto.flink.sink.KafkaTopicMonitorRedisSink;
import com.crypto.flink.sink.RedisSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.util.Collector;
import org.apache.flink.util.OutputTag;
import org.apache.flink.util.ParameterTool;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * K线聚合与实时分析作业（Flink 2.0）
 *
 * <h3>数据流</h3>
 * <pre>
 * crypto-trades-dwd (default，可通过 --trade.source.topic 回退到原始 topic)
 * → 输入校验
 * → TumblingEventTimeWindows(1m) → TradeToKlineAggregateFunction → KlineData
 * → RealTimeAnalyzer（技术指标：趋势/RSI/支撑压力）→ AnalysisResult
 * → EnhancedAlertEngine（多维度预警生成）→ AlertRecord
 * → crypto-alerts（Kafka）
 * → ClickHouse 迁移期旧表 / DWS / Redis（多周期）
 * </pre> (重构于 2.1.0：Alert 统一替换为 AlertRecord，消除 EnhancedAlertEngine 内部类型泄漏)
 */
@Slf4j
public class KlineAggregationJob {

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers          = params.get("kafka.bootstrap.servers", "kafka:29092");
        String kafkaGroupId          = params.get("kafka.group.id",  "flink-kline-aggregation");
        String kafkaStartingOffsets  = params.get("kafka.starting.offsets", "latest");
        String tradeSourceTopic      = FlinkJobParameterUtils.resolveString(
                params,
                "trade.source.topic",
                "trade.source.topic",
                "KLINE_SOURCE_TOPIC",
                KafkaTopics.CRYPTO_TRADES_DWD);
        String clickhouseUrl         = params.get("clickhouse.url",  "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC");
        String clickhousePassword    = FlinkJobParameterUtils.resolveClickHousePassword(params);
        String redisHost             = params.get("redis.host",  "redis");
        int    redisPort             = params.getInt("redis.port", 6379);
        boolean debugPrintEnabled    = params.getBoolean("debug.print.enabled", false);
        boolean legacyKlineSinkEnabled = params.getBoolean("legacy.kline.sink.enabled", true);
        int sourceBindingTimeout = params.getInt("source.binding.timeout.seconds", 30);

        CanonicalSourceBinding binding = CanonicalSourceBinding.inspect(kafkaServers, tradeSourceTopic, sourceBindingTimeout);
        try (java.sql.Connection connection = ClickHouseJdbcUtils.openConnection(clickhouseUrl,
                ClickHouseJdbcUtils.connectionProperties(clickhousePassword))) {
            binding.register(connection, sourceBindingTimeout);
        }

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 4));
        FlinkCheckpointUtils.configure(env, params);

        // ── Kafka Source ──────────────────────────────────────────────────────
        KafkaSource<DecodedKafkaRecord<TradeEvent>> source = KafkaSource.<DecodedKafkaRecord<TradeEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(tradeSourceTopic)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID))
                .build();

        log.info("KlineAggregationJob starting: sourceTopic={}", tradeSourceTopic);

        DataStream<TradeEvent> rawTradeStream = KafkaDecodedSource.read(env, source, WatermarkStrategy
                .<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                .withTimestampAssigner((event, timestamp) ->
                        event == null || event.getEventTime() == null ? 0L : event.getEventTime())
                .withIdleness(Duration.ofSeconds(30)), "Kafka Source",
                kafkaServers, "kline-aggregation-job-malformed", TradeEvent.class);

        // ── 1. 原始流过滤 ────────────────────────────────────────────────────
        OutputTag<TradeEvent> bootstrapTradeTag = new OutputTag<>(
                "canonical-bootstrap-trades", TypeInformation.of(TradeEvent.class));
        SingleOutputStreamOperator<TradeEvent> processedStream = rawTradeStream
                .filter(Objects::nonNull)
                .filter(TradeEvent::isValid)
                .process(new CanonicalTradeSourceGuard(binding, kafkaServers, clickhouseUrl,
                        clickhousePassword, sourceBindingTimeout))
                .name("Validated canonical source")
                .keyBy(TradeEvent::getSymbol)
                .process(new CompleteWindowBootstrapGuard<>(Duration.ofMinutes(1),
                        TradeEvent::getEventTime, bootstrapTradeTag))
                .returns(TypeInformation.of(TradeEvent.class))
                .name("Complete canonical minute bootstrap window");

        // ── 2. 基础 1m K线生成 ────────────────────────────────────────────────
        OutputTag<TradeEvent> lateTradeTag = new OutputTag<>(
                "late-trades-after-kline-watermark", TypeInformation.of(TradeEvent.class));
        SingleOutputStreamOperator<KlineData> klineStream = processedStream
                .keyBy(TradeEvent::getSymbol)
                .window(TumblingEventTimeWindows.of(Duration.ofMinutes(1)))
                .allowedLateness(Duration.ofSeconds(30))
                .sideOutputLateData(lateTradeTag)
                .aggregate(new CanonicalTradeAggregateFunction(), new KlineWindowBoundaryFunction())
                .returns(TypeInformation.of(KlineData.class))
                .name("1m Aggregate");
        DataStream<TradeEvent> lateTrades = klineStream.getSideOutput(lateTradeTag)
                .union(processedStream.getSideOutput(bootstrapTradeTag));

        SingleOutputStreamOperator<KlineData> enrichedKlineStream = klineStream
                .map(kline -> {
                    kline.setInterval("1m");
                    kline.setInsertTime(DateTimeUtil.nowUtc());
                    return CanonicalKlineContract.normalizeMeasurements(kline);
                })
                .returns(TypeInformation.of(KlineData.class));

        // ── 3. 实时技术指标分析（ADS层）────────────────────────────────────────
        DataStream<AnalysisResult> analysisStream = enrichedKlineStream
                .keyBy(KlineData::getSymbol)
                .process(new KeyedProcessFunction<String, KlineData, AnalysisResult>() {
                    private transient ValueState<RealTimeAnalyzer> state;

                    @Override
                    public void open(OpenContext ctx) {
                        ValueStateDescriptor<RealTimeAnalyzer> desc =
                                new ValueStateDescriptor<>("analyzer", RealTimeAnalyzer.class);
                        // 7 天 TTL，避免下线 symbol 的状态永驻
                        desc.enableTimeToLive(org.apache.flink.api.common.state.StateTtlConfig
                                .newBuilder(java.time.Duration.ofDays(7))
                                .setUpdateType(org.apache.flink.api.common.state.StateTtlConfig
                                        .UpdateType.OnCreateAndWrite)
                                .setStateVisibility(org.apache.flink.api.common.state.StateTtlConfig
                                        .StateVisibility.NeverReturnExpired)
                                .cleanupInRocksdbCompactFilter(1000)
                                .build());
                        state = getRuntimeContext().getState(desc);
                    }

                    @Override
                    public void processElement(KlineData kline, Context ctx,
                                               Collector<AnalysisResult> out) throws Exception {
                        RealTimeAnalyzer analyzer = state.value();
                        if (analyzer == null) analyzer = new RealTimeAnalyzer(kline.getSymbol());
                        AnalysisResult result = analyzer.analyze(kline);
                        state.update(analyzer);
                        out.collect(result);
                    }
                })
                .returns(TypeInformation.of(AnalysisResult.class))
                .name("RSI/Trend Analysis");

        // ── 4. 多维度预警生成（类型统一为 AlertRecord）──────────────────────────
        DataStream<AlertRecord> normalAlerts = analysisStream
                .keyBy(AnalysisResult::getSymbol)
                .process(new KeyedProcessFunction<String, AnalysisResult, AlertRecord>() {
                    private transient EnhancedAlertEngine engine;
                    private transient MapState<String, LocalDateTime> recentAlertsState;
                    private transient ValueState<EnhancedAlertEngine.ThresholdConfig> thresholdState;
                    private transient EnhancedAlertEngine.AlertStateStore stateStore;

                    @Override
                    public void open(OpenContext ctx) {
                        engine = new EnhancedAlertEngine();
                        // 7 天 TTL，覆盖 MapState/ValueState；EnhancedAlertEngine
                        // 自身的 removeRecentAlertsBefore 仅作业务窗口清理，TTL 是兜底
                        org.apache.flink.api.common.state.StateTtlConfig ttl =
                                org.apache.flink.api.common.state.StateTtlConfig
                                        .newBuilder(java.time.Duration.ofDays(7))
                                        .setUpdateType(org.apache.flink.api.common.state.StateTtlConfig
                                                .UpdateType.OnCreateAndWrite)
                                        .cleanupInRocksdbCompactFilter(1000)
                                        .build();
                        MapStateDescriptor<String, LocalDateTime> mapDesc = new MapStateDescriptor<>(
                                "enhanced-alert-recent-alerts",
                                Types.STRING,
                                Types.LOCAL_DATE_TIME);
                        mapDesc.enableTimeToLive(ttl);
                        recentAlertsState = getRuntimeContext().getMapState(mapDesc);

                        ValueStateDescriptor<EnhancedAlertEngine.ThresholdConfig> thrDesc =
                                new ValueStateDescriptor<>(
                                        "enhanced-alert-threshold-config",
                                        TypeInformation.of(EnhancedAlertEngine.ThresholdConfig.class));
                        thrDesc.enableTimeToLive(ttl);
                        thresholdState = getRuntimeContext().getState(thrDesc);

                        stateStore = new FlinkAlertStateStore(recentAlertsState, thresholdState);
                    }

                    @Override
                    public void processElement(AnalysisResult analysis, Context ctx, Collector<AlertRecord> out) {
                        List<AlertRecord> alerts = engine.analyzeAndAlert(analysis, stateStore);
                        if (alerts != null) {
                            alerts.forEach(out::collect);
                        }
                    }
                })
                .returns(TypeInformation.of(AlertRecord.class))
                .name("Normal Alert Gen");

        // ── 5. 预警合流输出（统一格式 AlertRecord → Kafka crypto-alerts）─────────
        DataStream<AlertRecord> totalAlertStream = normalAlerts;

        // 按交易对带 key 写入，同一交易对始终进同一分区
        KafkaSink<AlertRecord> alertSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<AlertRecord>builder()
                                .setBootstrapServers(kafkaServers),
                        "kline-aggregation-alerts")
                .setRecordSerializer(KeyedJsonRecordSerializer.alerts(KafkaTopics.CRYPTO_ALERTS))
                .build();

        totalAlertStream
                .sinkTo(alertSink)
                .name("Alert Kafka Sink");
        totalAlertStream
                .sinkTo(new KafkaTopicMonitorRedisSink<>(
                        KafkaTopics.CRYPTO_ALERTS,
                        "KlineAggregationJob",
                        redisHost,
                        redisPort))
                .name("Alert Topic Monitor Sink");

        // 按「交易对|周期」带 key 写入，同一根 K 线的修正版与旧版同分区有序
        KafkaSink<KlineData> klineKafkaSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<KlineData>builder()
                                .setBootstrapServers(kafkaServers),
                        "kline-aggregation-kline")
                .setRecordSerializer(KeyedJsonRecordSerializer.klines(KafkaTopics.CRYPTO_KLINE))
                .build();

        enrichedKlineStream
                .sinkTo(klineKafkaSink)
                .name("Kline Kafka Sink");
        enrichedKlineStream
                .sinkTo(KafkaTopicMonitorRedisSink.withHistory(
                        KafkaTopics.CRYPTO_KLINE,
                        "KlineAggregationJob",
                        redisHost,
                        redisPort))
                .name("Kline Topic Monitor Sink");
        lateTrades
                .map(trade -> JsonUtil.toJson(trade))
                .returns(Types.STRING)
                .sinkTo(stringKafkaSink(kafkaServers, KafkaTopics.CRYPTO_TRADES_LATE,
                        "kline-aggregation-late-trades"))
                .name("Late Trade Replay Kafka Sink");
        lateTrades.sinkTo(new KafkaTopicMonitorRedisSink<>(
                        KafkaTopics.CRYPTO_TRADES_LATE, "KlineAggregationJob", redisHost, redisPort))
                .name("Late Trade Topic Monitor");

        // 分层汇总表是 K 线主存储。旧表写入保留独立迁移开关，只有目标环境
        // 完成主表对账并通过严格读验证后才能停止双写。
        if (legacyKlineSinkEnabled) {
            enrichedKlineStream
                    .sinkTo(new ClickHouseSink(clickhouseUrl, clickhousePassword, redisHost, redisPort))
                    .name("Legacy kline_data Sink");
        } else {
            log.warn("Legacy kline_data sink is disabled; canonical DWS is the only ClickHouse K-line target");
        }
        enrichedKlineStream
                .sinkTo(new DwsKlineClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("DWS 1m Sink");
        enrichedKlineStream
                .sinkTo(new RedisSink(redisHost, redisPort))
                .name("Redis Sink");

        // ── 7. 多周期聚合（5m / 15m / 1h）───────────────────────────────────────
        // 级联聚合：从 1m KlineData 流再次降采样，避免对 raw TradeEvent 重复 shuffle。
        // 注意：上游 enrichedKlineStream 已带 1m interval 标签，下游窗口直接合并 K 线，
        // 网络/算力成本约为原方案的 1/N（N=1m 流条数 vs trade 流条数）。
        // 时间戳沿用 1m K 线的 closeTime（事件时间）；watermark 通过上游 keyBy 自然传递。
        DataStream<KlineData> sourceKlineForCascade = enrichedKlineStream
                .filter(k -> k != null && k.isValid());
        for (TimeframeSpec tf : TimeframeSpec.EXTRA_TIMEFRAMES) {
            OutputTag<KlineData> lateCascadeTag = new OutputTag<>(
                    "late-kline-" + tf.label, TypeInformation.of(KlineData.class));
            SingleOutputStreamOperator<KlineData> qualifiedCascade = sourceKlineForCascade
                    .keyBy(KlineData::getSymbol)
                    .process(new CompleteWindowBootstrapGuard<>(tf.duration,
                            kline -> DateTimeUtil.utcDateTimeToTimestamp(kline.getOpenTime()), lateCascadeTag))
                    .returns(TypeInformation.of(KlineData.class))
                    .name("Complete " + tf.label + " bootstrap window");
            SingleOutputStreamOperator<KlineData> aggregated = qualifiedCascade
                    .keyBy(KlineData::getSymbol)
                    .window(TumblingEventTimeWindows.of(tf.duration))
                    .allowedLateness(Duration.ofSeconds(30))
                    .sideOutputLateData(lateCascadeTag)
                    .aggregate(
                            new KlineToKlineAggregateFunction(),
                            new KlineWindowBoundaryFunction())
                    .returns(TypeInformation.of(KlineData.class));
            aggregated
                    .map(kline -> {
                        kline.setInterval(tf.label);
                        kline.setInsertTime(DateTimeUtil.nowUtc());
                        return CanonicalKlineContract.normalizeMeasurements(kline);
                    })
                    .returns(TypeInformation.of(KlineData.class))
                    .sinkTo(new DwsKlineClickHouseSink(clickhouseUrl, clickhousePassword, tf.dwsTable))
                    .name("DWS " + tf.label + " Sink (cascaded from 1m)");
            DataStream<KlineData> excludedCascade = aggregated.getSideOutput(lateCascadeTag)
                    .union(qualifiedCascade.getSideOutput(lateCascadeTag));
            excludedCascade
                    // 给不同输入类型保留独立的可序列化函数入口。
                    .map(kline -> JsonUtil.toJson(kline))
                    .returns(Types.STRING)
                    .sinkTo(stringKafkaSink(kafkaServers, KafkaTopics.CRYPTO_KLINE_LATE,
                            "kline-cascade-late-" + tf.label))
                    .name("Late " + tf.label + " Kline Replay Kafka Sink");
            excludedCascade
                    .sinkTo(new KafkaTopicMonitorRedisSink<>(
                            KafkaTopics.CRYPTO_KLINE_LATE,
                            "KlineAggregationJob-" + tf.label,
                            redisHost,
                            redisPort))
                    .name("Late " + tf.label + " Kline Topic Monitor");
        }

        if (debugPrintEnabled) {
            totalAlertStream.print("Total Alert");
        }

        env.execute("Kline Aggregation Job");
    }

    private static KafkaSink<String> stringKafkaSink(
            String kafkaServers, String topic, String transactionPrefix) {
        return KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<String>builder().setBootstrapServers(kafkaServers), transactionPrefix)
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(topic)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();
    }

    // ── 多周期时间框定义 ──────────────────────────────────────────────────────────

    private enum TimeframeSpec {
        TF_5M (Duration.ofMinutes(5),  "5m",  "dws_kline_5m"),
        TF_15M(Duration.ofMinutes(15), "15m", "dws_kline_15m"),
        TF_1H (Duration.ofHours(1),    "1h",  "dws_kline_1h");

        static final TimeframeSpec[] EXTRA_TIMEFRAMES = values();
        final Duration duration;
        final String   label;
        final String   dwsTable;

        TimeframeSpec(Duration duration, String label, String dwsTable) {
            this.duration  = duration;
            this.label     = label;
            this.dwsTable  = dwsTable;
        }
    }

    private static final class FlinkAlertStateStore implements EnhancedAlertEngine.AlertStateStore {
        private static final long serialVersionUID = 1L;

        private final MapState<String, LocalDateTime> recentAlertsState;
        private final ValueState<EnhancedAlertEngine.ThresholdConfig> thresholdState;

        private FlinkAlertStateStore(
                MapState<String, LocalDateTime> recentAlertsState,
                ValueState<EnhancedAlertEngine.ThresholdConfig> thresholdState) {
            this.recentAlertsState = recentAlertsState;
            this.thresholdState = thresholdState;
        }

        @Override
        public LocalDateTime getRecentAlert(String cooldownKey) {
            try {
                return recentAlertsState.get(cooldownKey);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to read recent alert state", ex);
            }
        }

        @Override
        public void putRecentAlert(String cooldownKey, LocalDateTime triggerTime) {
            try {
                recentAlertsState.put(cooldownKey, triggerTime);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to update recent alert state", ex);
            }
        }

        @Override
        public void removeRecentAlertsBefore(LocalDateTime cutoff) {
            try {
                List<String> expiredKeys = new ArrayList<>();
                for (Map.Entry<String, LocalDateTime> entry : recentAlertsState.entries()) {
                    if (entry.getValue() != null && entry.getValue().isBefore(cutoff)) {
                        expiredKeys.add(entry.getKey());
                    }
                }
                for (String key : expiredKeys) {
                    recentAlertsState.remove(key);
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to purge recent alert state", ex);
            }
        }

        @Override
        public EnhancedAlertEngine.ThresholdConfig getThresholdConfig(String symbol) {
            try {
                return thresholdState.value();
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to read threshold state", ex);
            }
        }

        @Override
        public void putThresholdConfig(String symbol, EnhancedAlertEngine.ThresholdConfig config) {
            try {
                thresholdState.update(config);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to update threshold state", ex);
            }
        }
    }
}
