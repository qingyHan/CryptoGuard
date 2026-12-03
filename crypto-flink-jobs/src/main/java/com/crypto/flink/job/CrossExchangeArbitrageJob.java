package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.AbstractClickHouseSinkWriter;
import com.crypto.flink.sink.KafkaTopicMonitorRedisSink;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeHint;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;
import org.apache.kafka.clients.consumer.ConsumerConfig;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 跨交易所套利机会检测 Flink 作业
 *
 * <p>
 * 实时监控 OKX / Binance / Bybit 三所之间同一标准交易对的价差。
 * 当价差连续超过配置阈值（默认 0.3%）达到最小持续时间（默认 5 秒）时，
 * 生成 {@link ArbitrageAlert} 并输出到 Kafka topic {@code crypto-arbitrage}，
 * 同时侧输出到 ClickHouse {@code ads_arbitrage_alerts}。
 * </p>
 *
 * <h3>算法流程：</h3>
 * <ol>
 * <li>默认从 {@code crypto-trades-dwd} 消费 {@link TradeEvent} 流；必要时可通过参数回退。</li>
 * <li>{@code keyBy(symbol)} — 每个交易对独立维护各来源最新价格状态。</li>
 * <li>{@link SpreadMonitorFunction} — 每次收到事件后：
 * <ul>
 * <li>更新 {@code MapState<exchange, price>}</li>
 * <li>计算当前最大–最小价差百分比</li>
 * <li>若价差 &gt; 阈值，记录首次触发时间；持续超过 {@code minDurationMs} 则发出预警</li>
 * <li>若价差已低于阈值，清除触发时间状态（重置窗口）</li>
 * </ul>
 * </li>
 * </ol>
 *
 * <h3>启动方式：</h3>
 * <pre>
 * flink run --class com.crypto.flink.job.CrossExchangeArbitrageJob \
 * crypto-flink-jobs-1.0.0-shaded.jar \
 * --kafka.bootstrap.servers kafka:29092 \
 * --arbitrage.spread.threshold 0.003 \
 * --arbitrage.min.duration.ms 5000
 * </pre>
 *
 */
@Slf4j
public class CrossExchangeArbitrageJob {

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-arbitrage"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));
        String tradeSourceTopic = FlinkJobParameterUtils.resolveString(
                params,
                "trade.source.topic",
                "trade.source.topic",
                "ARBITRAGE_SOURCE_TOPIC",
                KafkaTopics.CRYPTO_TRADES_DWD);

        // Spread threshold as a decimal fraction (e.g. 0.003 = 0.3%)
        double spreadThreshold = params.getDouble("arbitrage.spread.threshold",
                Double.parseDouble(System.getProperty("arbitrage.spread.threshold", "0.003")));
        long minDurationMs = params.getLong("arbitrage.min.duration.ms",
                Long.parseLong(System.getProperty("arbitrage.min.duration.ms", "5000")));
        boolean debugPrintEnabled = params.getBoolean("debug.print.enabled",
                Boolean.parseBoolean(System.getProperty("debug.print.enabled", "false")));
        String redisHost = params.get("redis.host", System.getProperty("redis.host", "redis"));
        int redisPort = params.getInt("redis.port",
                Integer.parseInt(System.getProperty("redis.port", "6379")));

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        log.info("CrossExchangeArbitrageJob starting: spreadThreshold={}%, minDurationMs={}",
                spreadThreshold * 100, minDurationMs);
        log.info("CrossExchangeArbitrageJob sourceTopic={}", tradeSourceTopic);

        // ── Source ────────────────────────────────────────────────────────────
        KafkaSource<DecodedKafkaRecord<TradeEvent>> source = KafkaSource.<DecodedKafkaRecord<TradeEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(tradeSourceTopic)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID))
                .build();

        DataStream<TradeEvent> tradeStream = KafkaDecodedSource.read(env, source,
                        WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                                .withTimestampAssigner((event, ts) ->
                                        event == null || event.getEventTime() == null ? 0L : event.getEventTime())
                                .withIdleness(Duration.ofMinutes(2)),
                        "Kafka Trades Source",
                kafkaServers, "cross-exchange-arbitrage-job-malformed", TradeEvent.class);

        // ── Filter: only process events that have a sourceExchange ────────────
        DataStream<TradeEvent> validStream = tradeStream
                .filter(Objects::nonNull)
                .filter(TradeEvent::isValid)
                .filter(e -> e.getSourceExchange() != null && !e.getSourceExchange().isBlank())
                .name("Filter Valid Cross-Exchange Trades");

        // ── Cross-exchange spread detection ───────────────────────────────────
        DataStream<ArbitrageAlert> alertStream = validStream
                .keyBy(TradeEvent::getSymbol)
                .process(new SpreadMonitorFunction(spreadThreshold, minDurationMs))
                .name("Spread Monitor")
                .uid("cross-exchange-arbitrage-spread-event-time-v2");

        // ── Sink: Kafka crypto-arbitrage ───────────────────────────────────────
        KafkaSink<String> kafkaSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<String>builder()
                                .setBootstrapServers(kafkaServers),
                        "cross-exchange-arbitrage")
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(KafkaTopics.CRYPTO_ARBITRAGE)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();

        alertStream
                .map(JsonUtil::toJson)
                .sinkTo(kafkaSink)
                .name("Kafka Arbitrage Alert Sink");
        alertStream
                .sinkTo(new KafkaTopicMonitorRedisSink<>(
                        KafkaTopics.CRYPTO_ARBITRAGE,
                        "CrossExchangeArbitrageJob",
                        redisHost,
                        redisPort))
                .name("Arbitrage Topic Monitor Sink");

        // ── Sink: ClickHouse ads_arbitrage_alerts ──────────────────────────────
        alertStream
                .sinkTo(new ArbitrageClickHouseSink(
                        params.get("clickhouse.url",
                                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC")),
                        FlinkJobParameterUtils.resolveClickHousePassword(params)))
                .name("ClickHouse Arbitrage Alert Sink");

        if (debugPrintEnabled) {
            alertStream
                    .map(a -> String.format("[ARBITRAGE] %s | %s=%.2f vs %s=%.2f | spread=%.4f%%",
                            a.getSymbol(), a.getHighExchange(), a.getHighPrice(),
                            a.getLowExchange(), a.getLowPrice(), a.getSpreadPct() * 100))
                    .print("Arbitrage Alert");
        }

        env.execute("Cross-Exchange Arbitrage Job");
    }

    // ── ArbitrageAlert POJO ───────────────────────────────────────────────────

    /**
     * 跨交易所套利预警实体。
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArbitrageAlert implements Serializable {
        private static final long serialVersionUID = 1L;

        /** 标准交易对，如 {@code BTC-USDT} */
        private String symbol;
        /** 检测到套利机会的时间戳（epoch ms）*/
        private long   detectedAt;
        /** 价格较高的交易所 */
        private String highExchange;
        /** 较高价格 */
        private double highPrice;
        /** 价格较低的交易所 */
        private String lowExchange;
        /** 较低价格 */
        private double lowPrice;
        /** 价差绝对值 */
        private double spread;
        /** 价差百分比（0-1，如 0.0035 = 0.35%） */
        private double spreadPct;
        /** 价差持续超过阈值的毫秒数 */
        private long   durationMs;
        /** 预警触发时已参与价格比较的交易所数量 */
        private int    exchangeCount;
    }

    // ── SpreadMonitorFunction ─────────────────────────────────────────────────

    /**
     * 按事件时间判断报价新鲜度和价差持续时间，水位跨过最后一条报价的有效期后回收状态。
     */
    static class SpreadMonitorFunction
            extends KeyedProcessFunction<String, TradeEvent, ArbitrageAlert> {

        private static final long serialVersionUID = 1L;
        private static final long MAX_STALE_PRICE_MS = 10_000L;

        private final double spreadThreshold;
        private final long   minDurationMs;

        SpreadMonitorFunction(double spreadThreshold, long minDurationMs) {
            this.spreadThreshold = spreadThreshold;
            this.minDurationMs   = minDurationMs;
        }

        // ── Flink state ───────────────────────────────────────────────────────
        /** exchange → latest price (as double for efficiency). */
        private transient MapState<String, Double> pricesByExchange;
        /** exchange → latest event timestamp. */
        private transient MapState<String, Long> timestampsByExchange;
        /** Timestamp (ms) when current spread first exceeded the threshold; null if below. */
        private transient ValueState<Long> spreadStartTs;
        /** Whether an alert has already been emitted for the current episode. */
        private transient ValueState<Boolean> alertEmittedForEpisode;
        private transient ValueState<Long> latestEventTime;

        @Override
        public void open(OpenContext openContext) {
            MapStateDescriptor<String, Double> pricesDescriptor = new MapStateDescriptor<>(
                    "exchange-prices", TypeInformation.of(String.class), TypeInformation.of(Double.class));
            pricesByExchange = getRuntimeContext().getMapState(pricesDescriptor);
            MapStateDescriptor<String, Long> timestampsDescriptor = new MapStateDescriptor<>(
                    "exchange-price-ts", TypeInformation.of(String.class), TypeInformation.of(Long.class));
            timestampsByExchange = getRuntimeContext().getMapState(timestampsDescriptor);
            spreadStartTs = getRuntimeContext().getState(
                    new ValueStateDescriptor<>("spread-start-ts",
                            TypeInformation.of(new TypeHint<Long>() {})));
            alertEmittedForEpisode = getRuntimeContext().getState(
                    new ValueStateDescriptor<>("spread-alert-emitted",
                            TypeInformation.of(new TypeHint<Boolean>() {})));
            latestEventTime = getRuntimeContext().getState(
                    new ValueStateDescriptor<>("latest-event-time", Long.class));
        }

        @Override
        public void processElement(TradeEvent event,
                                   Context ctx,
                                   Collector<ArbitrageAlert> out) throws Exception {
            final String exchange = event.getSourceExchange();
            Long eventTime = event.getEventTime();
            if (event.getPrice() == null || eventTime == null
                    || expiresAt(eventTime) <= ctx.timerService().currentWatermark()) {
                return;
            }

            Long previousLatest = latestEventTime.value();
            long nowMs = previousLatest == null ? eventTime : Math.max(previousLatest, eventTime);
            if (nowMs - eventTime > MAX_STALE_PRICE_MS) {
                return;
            }

            // 1. Update price for this exchange
            Long existingTs = timestampsByExchange.get(exchange);
            if (existingTs != null && existingTs > eventTime) {
                // 事件时间顺序是权威顺序；迟到更新不得回滚价差和持续时间计算使用的价格。
                return;
            }
            pricesByExchange.put(exchange, event.getPrice().doubleValue());
            timestampsByExchange.put(exchange, eventTime);
            if (previousLatest == null || nowMs > previousLatest) {
                if (previousLatest != null) {
                    ctx.timerService().deleteEventTimeTimer(expiresAt(previousLatest));
                }
                ctx.timerService().registerEventTimeTimer(expiresAt(nowMs));
                latestEventTime.update(nowMs);
            }

            // 2. Compute spread across all known exchanges
            // 同步剔除 stale entry，避免下线交易所的价格永驻 MapState 增大 checkpoint
            Map<String, Double> prices = new HashMap<>();
            java.util.List<String> staleExchanges = new java.util.ArrayList<>();
            for (Map.Entry<String, Double> entry : pricesByExchange.entries()) {
                Long updateTs = timestampsByExchange.get(entry.getKey());
                if (updateTs != null && (nowMs - updateTs) <= MAX_STALE_PRICE_MS) {
                    prices.put(entry.getKey(), entry.getValue());
                } else {
                    staleExchanges.add(entry.getKey());
                }
            }
            for (String stale : staleExchanges) {
                pricesByExchange.remove(stale);
                timestampsByExchange.remove(stale);
            }

            if (prices.size() < 2) {
                clearEpisodeState();
                return;
            }

            SpreadResult spread = computeSpread(prices);

            if (spread.spreadPct >= spreadThreshold) {
                // Spread exceeds threshold
                Long startTs = spreadStartTs.value();
                if (startTs == null) {
                    // First crossing — record start time
                    spreadStartTs.update(nowMs);
                    alertEmittedForEpisode.clear();
                    startTs = nowMs;
                }
                long durationMs = nowMs - startTs;
                if (durationMs >= minDurationMs && !Boolean.TRUE.equals(alertEmittedForEpisode.value())) {
                    // Sustained spread — emit an alert
                    ArbitrageAlert alert = new ArbitrageAlert(
                            event.getSymbol(),
                            nowMs,
                            spread.highExchange,
                            spread.highPrice,
                            spread.lowExchange,
                            spread.lowPrice,
                            spread.spread,
                            spread.spreadPct,
                            durationMs,
                            prices.size()
                    );
                    out.collect(alert);
                    alertEmittedForEpisode.update(true);
                    log.info("ArbitrageAlert: symbol={} spread={} duration={}ms",
                            event.getSymbol(), String.format("%.4f%%", spread.spreadPct * 100), durationMs);
                }
            } else {
                // Spread dropped below threshold — reset window
                clearEpisodeState();
            }
        }

        @Override
        public void onTimer(long timestamp, OnTimerContext ctx, Collector<ArbitrageAlert> out) throws Exception {
            Long latest = latestEventTime.value();
            if (latest != null && timestamp == expiresAt(latest)) {
                pricesByExchange.clear();
                timestampsByExchange.clear();
                latestEventTime.clear();
                clearEpisodeState();
            }
        }

        private static long expiresAt(long eventTime) {
            // 相差正好 MAX_STALE_PRICE_MS 的报价仍可参与比较。
            return eventTime + MAX_STALE_PRICE_MS + 1L;
        }

        private void clearEpisodeState() throws Exception {
            if (spreadStartTs.value() != null) {
                spreadStartTs.clear();
            }
            if (alertEmittedForEpisode.value() != null) {
                alertEmittedForEpisode.clear();
            }
        }

        // ── Helpers ───────────────────────────────────────────────────────────

        private SpreadResult computeSpread(Map<String, Double> prices) {
            String highEx = null, lowEx = null;
            double high = -Double.MAX_VALUE, low = Double.MAX_VALUE;

            for (Map.Entry<String, Double> entry : prices.entrySet()) {
                Double price = entry.getValue();
                if (price == null || !Double.isFinite(price)) {
                    continue;
                }
                if (price > high) { high = price; highEx = entry.getKey(); }
                if (price < low)  { low  = price; lowEx  = entry.getKey(); }
            }

            if (highEx == null || lowEx == null) {
                return new SpreadResult(null, 0.0, null, 0.0, 0.0, 0.0);
            }

            double spread = high - low;
            double spreadPct = low > 0 ? spread / low : 0.0;

            return new SpreadResult(highEx, high, lowEx, low, spread, spreadPct);
        }

        /** Local value object (not serialised). */
        private record SpreadResult(
                String highExchange, double highPrice,
                String lowExchange,  double lowPrice,
                double spread,       double spreadPct) {}
    }

    // ── ArbitrageClickHouseSink ───────────────────────────────────────────────

    /**
     * Sink that writes {@link ArbitrageAlert} rows to {@code ads_arbitrage_alerts}.
     * Follows the same Sink / SinkWriter split as {@code DwsKlineClickHouseSink}.
     */
    static class ArbitrageClickHouseSink
            implements org.apache.flink.api.connector.sink2.Sink<ArbitrageAlert> {

        private static final long serialVersionUID = 1L;

        private final String url;
        private final String password;

        ArbitrageClickHouseSink(String url, String password) {
            this.url      = url;
            this.password = password;
        }

        @Override
        public org.apache.flink.api.connector.sink2.SinkWriter<ArbitrageAlert> createWriter(
                org.apache.flink.api.connector.sink2.WriterInitContext context) throws java.io.IOException {
            return new ArbitrageAlertWriter(url, password);
        }

        // ── inner writer ──────────────────────────────────────────────────────

        private static class ArbitrageAlertWriter
                extends AbstractClickHouseSinkWriter<ArbitrageAlert> {

            ArbitrageAlertWriter(String url, String password) {
                super(url, password);
            }

            @Override
            protected String getInsertSql() {
                return "INSERT INTO ads_arbitrage_alerts " +
                       "(symbol, detected_at, high_exchange, high_price, low_exchange, low_price, " +
                       " spread, spread_pct, duration_ms, exchange_count) " +
                       "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            }

            @Override
            protected String getTableName() {
                return "ads_arbitrage_alerts";
            }

            @Override
            protected void bindRow(java.sql.PreparedStatement ps, ArbitrageAlert alert) throws java.sql.SQLException {
                ps.setString(1, alert.getSymbol());
                ps.setTimestamp(2, new java.sql.Timestamp(alert.getDetectedAt()));
                ps.setString(3, alert.getHighExchange());
                ps.setDouble(4, alert.getHighPrice());
                ps.setString(5, alert.getLowExchange());
                ps.setDouble(6, alert.getLowPrice());
                ps.setBigDecimal(7, BigDecimal.valueOf(alert.getSpread()).setScale(8, RoundingMode.HALF_UP));
                ps.setBigDecimal(8, BigDecimal.valueOf(alert.getSpreadPct()).setScale(8, RoundingMode.HALF_UP));
                ps.setLong(9, alert.getDurationMs());
                ps.setInt(10, alert.getExchangeCount());
            }
        }
    }
}
