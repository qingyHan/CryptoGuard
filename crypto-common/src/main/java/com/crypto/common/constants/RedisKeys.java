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
 *
 * @author Qingyang Han
 * @since 1.0.0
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

    /**
     * K线数据键前缀
     * 格式: crypto:kline:{symbol}:{interval}:latest
     */
    public static final String KLINE_PREFIX = "crypto:kline:";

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
