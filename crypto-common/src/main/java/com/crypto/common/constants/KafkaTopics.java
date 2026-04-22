package com.crypto.common.constants;

/**
 * Kafka主题常量定义
 * <p>
 * 集中管理系统中的所有 Kafka Topic 名称，确保生产者和消费者引用的一致性。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public final class KafkaTopics {

    private KafkaTopics() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * 实时交易数据主题
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.TradeEvent} JSON<br>
     * <strong>Producer:</strong> Collector Service<br>
     * <strong>Consumer:</strong> Flink Jobs (Kline, Anomaly)<br>
     * <strong>Key:</strong> Symbol (Partition Key)
     * </p>
     */
    public static final String CRYPTO_TRADES = "crypto-trades";

    /**
     * DWD 清洗后的标准化交易数据主题
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.TradeEvent} JSON<br>
     * <strong>Producer:</strong> Flink DwdEtlJob<br>
     * <strong>Consumer:</strong> Flink Kline / Arbitrage Jobs<br>
     * <strong>用途:</strong> 作为实时主链的 cleaned stream，承接 DQ 过滤与去重后的统一事实流
     * </p>
     */
    public static final String CRYPTO_TRADES_DWD = "crypto-trades-dwd";

    /**
     * DQ 隔离交易事件主题
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.DqRejectedTradeEvent} JSON<br>
     * <strong>Producer:</strong> Flink DwdEtlJob<br>
     * <strong>Consumer:</strong> API/排障系统（当前主要用于事件留痕与未来 drill-down）<br>
     * <strong>用途:</strong> 保留被 DQ 过滤拒绝的原始证据，避免低质事件直接蒸发
     * </p>
     */
    public static final String CRYPTO_TRADES_DQ_QUARANTINE = "crypto-trades-dq-quarantine";

    /**
     * K线数据主题
     * <p>
     * 预留用于 K 线数据的流转。目前主要直接写入 ClickHouse。
     * </p>
     */
    public static final String CRYPTO_KLINE = "crypto-kline";

    /**
     * 预警消息主题
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.AlertRecord} JSON<br>
     * <strong>Producer:</strong> Flink Alert Engine<br>
     * <strong>Consumer:</strong> API Service (Push to DB/WebSocket)
     * </p>
     */
    public static final String CRYPTO_ALERTS = "crypto-alerts";

    /**
     * 市场统计数据主题
     */
    public static final String CRYPTO_MARKET_STATS = "crypto-market-stats";

    /**
     * 跨交易所套利预警主题 (LT6)
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.ArbitrageAlertEvent} JSON<br>
     * <strong>Producer:</strong> CrossExchangeArbitrageJob<br>
     * <strong>Consumer:</strong> API Service, downstream notification systems
     * </p>
     */
    public static final String CRYPTO_ARBITRAGE = "crypto-arbitrage";
}
