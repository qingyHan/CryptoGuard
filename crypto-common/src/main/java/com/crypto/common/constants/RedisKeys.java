package com.crypto.common.constants;

/**
 * Redis键常量
 * <p>
 * 统一定义Redis Key的前缀和生成规则，避免硬编码。
 * </p>
 * 
 * <h3>Key分类：</h3>
 * <ul>
 *   <li>实时价格：crypto:price:{symbol}</li>
 *   <li>K线数据：crypto:kline:{symbol}:{interval}:latest</li>
 *   <li>预警列表：crypto:alerts:latest</li>
 *   <li>交易量MA：crypto:volume:ma:{symbol}:{period}</li>
 * </ul>
 */
public final class RedisKeys {

    private RedisKeys() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * 实时价格键前缀
     * 格式: crypto:price:{symbol}
     */
    public static final String PRICE_PREFIX = "crypto:price:";
    /** 最新价格的事件时间，用于拒绝乱序 K 线覆盖。 */
    public static final String PRICE_TIME_PREFIX = "crypto:price:event-time:";

    /**
     * K线数据键前缀
     * 格式: crypto:kline:{symbol}:{interval}:latest
     */
    public static final String KLINE_PREFIX = "crypto:kline:";
    /** 最新 K 线的收盘事件时间，用于拒绝旧窗口修正覆盖当前缓存。 */
    public static final String KLINE_TIME_PREFIX = "crypto:kline:event-time:";

    /**
     * 预警列表键
     */
    public static final String ALERTS_LATEST = "crypto:alerts:latest";

    /**
     * 交易量移动平均前缀
     * 格式: crypto:volume:ma:{symbol}:{period}
     */
    public static final String VOLUME_MA_PREFIX = "crypto:volume:ma:";

    /**
     * 盘口深度最新快照前缀
     * 格式: market:depth:{exchange}:{symbol}
     * 与 MarketDataServiceImpl 的 market:* 实时缓存族同前缀风格；DepthCollectorService 写、API 读。
     */
    public static final String DEPTH_SNAPSHOT_PREFIX = "market:depth:";

    /** 滚动 DQ 信任分：cognition:trust:{source}:{symbol}。 */
    public static final String TRUST_SCORE_PREFIX = "cognition:trust:";
    public static final String TRUST_SCORE_TIME_PREFIX = "cognition:trust:event-time:";

    /** 跨源偏离热信号：cognition:trust:deviation:{source}:{symbol}。 */
    public static final String TRUST_DEVIATION_PREFIX = "cognition:trust:deviation:";

    /** 单来源完整行情状态：market:source:{source}:{symbol}。 */
    public static final String MARKET_SOURCE_STATE_PREFIX = "market:source:";

    /** 单来源价格：market:price:{source}:{symbol}。 */
    public static final String MARKET_SOURCE_PRICE_PREFIX = "market:price:";

    /** 单来源当前 DQ 分：market:dq:{source}:{symbol}。 */
    public static final String MARKET_SOURCE_DQ_PREFIX = "market:dq:";

    /** 融合行情状态：market:fused:{symbol}。 */
    public static final String MARKET_FUSED_STATE_PREFIX = "market:fused:";

    /** 融合价格：market:price:fused:{symbol}。 */
    public static final String MARKET_FUSED_PRICE_PREFIX = "market:price:fused:";

    /** 来源最后观测时间：monitor:source:last_seen:{source}[:{symbol}]。 */
    public static final String SOURCE_LAST_SEEN_PREFIX = "monitor:source:last_seen:";

    /** 全局来源健康 JSON。 */
    public static final String SOURCE_HEALTH_GLOBAL = "monitor:source:health:global";
    /** 全局来源覆盖率。 */
    public static final String SOURCE_COVERAGE_GLOBAL = "monitor:source:coverage:global";
    /** 降级交易对数量。 */
    public static final String SOURCE_DEGRADED_SYMBOLS = "monitor:source:degraded_symbols";
    /** 单交易对来源健康前缀。 */
    public static final String SOURCE_HEALTH_SYMBOL_PREFIX = "monitor:source:health:symbol:";
    /** 单交易对来源覆盖率前缀。 */
    public static final String SOURCE_COVERAGE_SYMBOL_PREFIX = "monitor:source:coverage:symbol:";
    /** 单交易对降级标记前缀。 */
    public static final String SOURCE_DEGRADED_SYMBOL_PREFIX = "monitor:source:degraded:symbol:";

    /** DQ 事件总数。 */
    public static final String DQ_TOTAL = "monitor:dq:total";
    /** DQ 离群事件数。 */
    public static final String DQ_OUTLIERS = "monitor:dq:outliers";
    /** DQ 离群率。 */
    public static final String DQ_OUTLIER_RATE = "monitor:dq:outlier_rate";
    /** DQ 缺失率。 */
    public static final String DQ_MISSING_RATE = "monitor:dq:missing_rate";
    /** 当前平均 DQ 分。 */
    public static final String DQ_AVG_SCORE = "monitor:dq:avg_score";

    /** Collector 已发送 Kafka 消息总数。 */
    public static final String KAFKA_MESSAGES_RECEIVED = "monitor:kafka:messages_received";
    /** Collector 当前 Kafka 发送速率。 */
    public static final String KAFKA_MESSAGES_PER_SECOND = "monitor:kafka:messages_per_second";
    /** Collector 最近一次 Kafka 消息时间。 */
    public static final String KAFKA_LAST_MESSAGE_TIME = "monitor:kafka:last_message_time";
    /** Collector Kafka 运行状态。 */
    public static final String KAFKA_STATUS = "monitor:kafka:status";
    /** Kafka consumer lag；由外部监控或受保护接口写入。 */
    public static final String KAFKA_CONSUMER_LAG = "monitor:kafka:consumer_lag";
    /** Kafka topic 监控前缀：monitor:kafka:topic:{topic}:{metric}。 */
    public static final String KAFKA_TOPIC_MONITOR_PREFIX = "monitor:kafka:topic:";

    /** Flink Redis sink 已处理记录总数。 */
    public static final String FLINK_RECORDS_PROCESSED = "monitor:flink:records_processed";
    /** Flink subtask 监控前缀：monitor:flink:subtask:{index}:{metric}。 */
    public static final String FLINK_SUBTASK_MONITOR_PREFIX = "monitor:flink:subtask:";

    /** ClickHouse sink 已写入记录总数。 */
    public static final String CLICKHOUSE_RECORDS_WRITTEN = "monitor:clickhouse:records_written";
    /** ClickHouse subtask 监控前缀：monitor:clickhouse:subtask:{index}:{metric}。 */
    public static final String CLICKHOUSE_SUBTASK_MONITOR_PREFIX = "monitor:clickhouse:subtask:";

    /** Flink 吞吐历史前缀：monitor:throughput:subtask:{index}:{second}。 */
    public static final String THROUGHPUT_SUBTASK_PREFIX = "monitor:throughput:subtask:";

    /** API 的 OKX ticker 短期回退缓存。 */
    public static final String OKX_TICKER_PREFIX = "okx:ticker:";
    /** 用户策略告警冷却标记。 */
    public static final String STRATEGY_COOLDOWN_PREFIX = "strategy:cooldown:";
    /** 当前模型门控快照。 */
    public static final String MODEL_GATE_CURRENT_PREFIX = "monitor:model:gate:current:";
    /** 模型门控状态变化审计列表。 */
    public static final String MODEL_GATE_AUDIT = "monitor:model:gate:audit";

    /**
     * 构建实时价格键
     *
     * @param symbol 交易对符号，不可为空
     * @throws IllegalArgumentException 当 symbol 为空时
     */
    public static String buildPriceKey(String symbol) {
        validateSymbol(symbol);
        return PRICE_PREFIX + symbol;
    }

    public static String buildPriceEventTimeKey(String symbol) {
        validateSymbol(symbol);
        return PRICE_TIME_PREFIX + symbol;
    }

    /**
     * 构建K线键
     *
     * @param symbol   交易对符号，不可为空
     * @param interval K线周期，不可为空
     * @throws IllegalArgumentException 当参数为空时
     */
    public static String buildKlineKey(String symbol, String interval) {
        validateSymbol(symbol);
        if (interval == null || interval.isBlank()) {
            throw new IllegalArgumentException("interval must not be blank");
        }
        return KLINE_PREFIX + symbol + ":" + interval + ":latest";
    }

    public static String buildKlineEventTimeKey(String symbol, String interval) {
        validateSymbol(symbol);
        if (interval == null || interval.isBlank()) {
            throw new IllegalArgumentException("interval must not be blank");
        }
        return KLINE_TIME_PREFIX + symbol + ":" + interval;
    }

    /**
     * 构建交易量移动平均键
     */
    public static String buildVolumeMaKey(String symbol, String period) {
        validateSymbol(symbol);
        if (period == null || period.isBlank()) {
            throw new IllegalArgumentException("period must not be blank");
        }
        return VOLUME_MA_PREFIX + symbol + ":" + period;
    }

    /**
     * 构建盘口深度快照键（按交易所+归一化 symbol）。
     *
     * @param exchange 交易所（如 binance），不可为空
     * @param symbol   归一化交易对（BASE-QUOTE），不可为空
     */
    public static String buildDepthSnapshotKey(String exchange, String symbol) {
        validateSymbol(symbol);
        if (exchange == null || exchange.isBlank()) {
            throw new IllegalArgumentException("exchange must not be blank");
        }
        return DEPTH_SNAPSHOT_PREFIX + exchange + ":" + symbol;
    }

    public static String buildTrustScoreKey(String source, String symbol) {
        return buildSourceSymbolKey(TRUST_SCORE_PREFIX, source, symbol);
    }

    public static String buildTrustScoreEventTimeKey(String source, String symbol) {
        String normalizedSource = normalizeSource(source);
        validateSymbol(symbol);
        return TRUST_SCORE_TIME_PREFIX + normalizedSource + ":" + symbol;
    }

    public static String buildTrustDeviationKey(String source, String symbol) {
        return buildSourceSymbolKey(TRUST_DEVIATION_PREFIX, source, symbol);
    }

    public static String buildMarketSourceStateKey(String source, String symbol) {
        return buildSourceSymbolKey(MARKET_SOURCE_STATE_PREFIX, source, symbol);
    }

    public static String buildMarketSourcePriceKey(String source, String symbol) {
        return buildSourceSymbolKey(MARKET_SOURCE_PRICE_PREFIX, source, symbol);
    }

    public static String buildMarketSourceDqKey(String source, String symbol) {
        return buildSourceSymbolKey(MARKET_SOURCE_DQ_PREFIX, source, symbol);
    }

    public static String buildMarketFusedStateKey(String symbol) {
        validateSymbol(symbol);
        return MARKET_FUSED_STATE_PREFIX + symbol;
    }

    public static String buildMarketFusedPriceKey(String symbol) {
        validateSymbol(symbol);
        return MARKET_FUSED_PRICE_PREFIX + symbol;
    }

    public static String buildSourceLastSeenKey(String source) {
        return SOURCE_LAST_SEEN_PREFIX + normalizeSource(source);
    }

    public static String buildSourceLastSeenKey(String source, String symbol) {
        return buildSourceSymbolKey(SOURCE_LAST_SEEN_PREFIX, source, symbol);
    }

    public static String buildSourceHealthSymbolKey(String symbol) {
        validateSymbol(symbol);
        return SOURCE_HEALTH_SYMBOL_PREFIX + symbol;
    }

    public static String buildSourceCoverageSymbolKey(String symbol) {
        validateSymbol(symbol);
        return SOURCE_COVERAGE_SYMBOL_PREFIX + symbol;
    }

    public static String buildSourceDegradedSymbolKey(String symbol) {
        validateSymbol(symbol);
        return SOURCE_DEGRADED_SYMBOL_PREFIX + symbol;
    }

    public static String buildKafkaTopicMetricKey(String topic, String metric) {
        return buildNamedMetricKey(KAFKA_TOPIC_MONITOR_PREFIX, topic, metric);
    }

    public static String buildFlinkSubtaskMetricKey(int subtaskIndex, String metric) {
        return buildIndexedMetricKey(FLINK_SUBTASK_MONITOR_PREFIX, subtaskIndex, metric);
    }

    public static String buildClickHouseSubtaskMetricKey(int subtaskIndex, String metric) {
        return buildIndexedMetricKey(CLICKHOUSE_SUBTASK_MONITOR_PREFIX, subtaskIndex, metric);
    }

    public static String buildThroughputSubtaskLatestKey(int subtaskIndex) {
        return buildIndexedMetricKey(THROUGHPUT_SUBTASK_PREFIX, subtaskIndex, "latest");
    }

    public static String buildThroughputSubtaskLastUpdateKey(int subtaskIndex) {
        return buildIndexedMetricKey(THROUGHPUT_SUBTASK_PREFIX, subtaskIndex, "last_update");
    }

    public static String buildThroughputSubtaskHistoryKey(int subtaskIndex, long epochSecond) {
        if (epochSecond < 0L) {
            throw new IllegalArgumentException("epochSecond must not be negative");
        }
        return THROUGHPUT_SUBTASK_PREFIX + validateSubtaskIndex(subtaskIndex) + ":" + epochSecond;
    }

    public static String buildOkxTickerKey(String instrumentId) {
        return OKX_TICKER_PREFIX + validatePathSegment(instrumentId, "instrumentId");
    }

    public static String buildStrategyCooldownKey(String cooldownIdentity) {
        if (cooldownIdentity == null || cooldownIdentity.isBlank()) {
            throw new IllegalArgumentException("cooldownIdentity must not be blank");
        }
        return STRATEGY_COOLDOWN_PREFIX + cooldownIdentity.trim();
    }

    public static String buildModelGateCurrentKey(String symbol) {
        validateSymbol(symbol);
        return MODEL_GATE_CURRENT_PREFIX + symbol;
    }

    private static String buildNamedMetricKey(String prefix, String name, String metric) {
        return prefix + validatePathSegment(name, "name") + ":" + validateMetric(metric);
    }

    private static String buildIndexedMetricKey(String prefix, int subtaskIndex, String metric) {
        return prefix + validateSubtaskIndex(subtaskIndex) + ":" + validateMetric(metric);
    }

    private static int validateSubtaskIndex(int subtaskIndex) {
        if (subtaskIndex < 0) {
            throw new IllegalArgumentException("subtaskIndex must not be negative");
        }
        return subtaskIndex;
    }

    private static String validateMetric(String metric) {
        if (metric == null || metric.isBlank() || metric.indexOf(':') >= 0) {
            throw new IllegalArgumentException("metric must be a non-blank path segment");
        }
        return metric.trim();
    }

    private static String validatePathSegment(String value, String name) {
        if (value == null || value.isBlank() || value.indexOf(':') >= 0) {
            throw new IllegalArgumentException(name + " must be a non-blank path segment");
        }
        return value.trim();
    }

    private static String buildSourceSymbolKey(String prefix, String source, String symbol) {
        validateSymbol(symbol);
        return prefix + normalizeSource(source) + ":" + symbol;
    }

    private static String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("source must not be blank");
        }
        return source.trim().toLowerCase();
    }

    private static void validateSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("symbol must not be blank");
        }
    }
}
