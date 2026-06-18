package com.crypto.common.constants;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.OnChainTransferEvent;
import com.crypto.common.entity.TradeEvent;

import java.util.Map;
import java.util.List;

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
     * 交叉证伪质疑异动主题 (3.3)
     * <p>
     * <strong>Payload:</strong> SuspectEvent JSON<br>
     * <strong>Producer:</strong> Flink CrossSourceValidator<br>
     * <strong>Consumer:</strong> EvidenceGraphBuilder / API<br>
     * </p>
     */
    public static final String CRYPTO_TRADES_SUSPECT = "crypto-trades-suspect";

    /**
     * K线数据主题
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.KlineData} JSON<br>
     * <strong>Producer:</strong> Flink KlineAggregationJob<br>
     * <strong>Consumer:</strong> Flink FeatureSnapshotJob / optional alert jobs<br>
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

    /**
     * 链上转账事件主题 (E-08)
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.OnChainTransferEvent} JSON<br>
     * <strong>Producer:</strong> External on-chain source (production acceptance)<br>
     * <strong>Consumer:</strong> External on-chain ETL / API evidence pipeline
     * </p>
     */
    public static final String CRYPTO_ONCHAIN_TRANSFERS = "crypto-onchain-transfers";

    /**
     * 盘口深度快照主题 (depth)
     * <p>
     * <strong>Payload:</strong> {@link com.crypto.common.entity.DepthEvent} JSON（top-N 部分簿）<br>
     * <strong>Producer:</strong> DepthCollectorService（部分深度推流）<br>
     * <strong>Consumer:</strong> 流动性指标/ClickHouse 持久化作业（后续）。
     * 最新快照另直写 Redis 供 API OrderbookSource 即时读取。
     * </p>
     */
    public static final String CRYPTO_DEPTH = "crypto-depth";

    public static List<TopicContract> contracts() {
        return List.of(
                new TopicContract(
                        CRYPTO_TRADES,
                        "v1.trade-event",
                        "TradeEvent JSON",
                        TradeEvent.class,
                        "collector",
                        List.of("DataCollectorService"),
                        List.of("TradeIngestJob", "DwdEtlJob"),
                        TopicLifecycle.ACTIVE),
                new TopicContract(
                        CRYPTO_TRADES_DWD,
                        "v1.trade-event.dwd",
                        "TradeEvent JSON",
                        TradeEvent.class,
                        "realtime",
                        List.of("DwdEtlJob"),
                        List.of("KlineAggregationJob", "CrossExchangeArbitrageJob"),
                        TopicLifecycle.ACTIVE),
                new TopicContract(
                        CRYPTO_TRADES_DQ_QUARANTINE,
                        "v1.dq-rejected-trade",
                        "DqRejectedTradeEvent JSON",
                        DqRejectedTradeEvent.class,
                        "data-quality",
                        List.of("DwdEtlJob"),
                        List.of("KafkaConsumerService"),
                        TopicLifecycle.ACTIVE),
                new TopicContract(
                        CRYPTO_KLINE,
                        "v1.kline-data",
                        "KlineData JSON",
                        KlineData.class,
                        "realtime",
                        List.of("KlineAggregationJob"),
                        List.of("PriceCepAlertJob", "PriceAnomalyDetectionJob"),
                        TopicLifecycle.ACTIVE),
                new TopicContract(
                        CRYPTO_ALERTS,
                        "v1.alert-record",
                        "AlertRecord JSON",
                        AlertRecord.class,
                        "alerting",
                        List.of("KlineAggregationJob", "CrossExchangeArbitrageJob"),
                        List.of("KafkaConsumerService"),
                        TopicLifecycle.ACTIVE),
                new TopicContract(
                        CRYPTO_MARKET_STATS,
                        "v1.market-stats",
                        "Market statistics JSON",
                        Map.class,
                        "market",
                        List.of(),
                        List.of("KafkaConsumerService"),
                        TopicLifecycle.RESERVED),
                new TopicContract(
                        CRYPTO_ARBITRAGE,
                        "v1.arbitrage-alert",
                        "ArbitrageAlertEvent JSON",
                        ArbitrageAlertEvent.class,
                        "arbitrage",
                        List.of("CrossExchangeArbitrageJob"),
                        List.of("KafkaConsumerService"),
                        TopicLifecycle.OPTIONAL),
                new TopicContract(
                        CRYPTO_ONCHAIN_TRANSFERS,
                        "v1.onchain-transfer",
                        "OnChainTransferEvent JSON",
                        OnChainTransferEvent.class,
                        "onchain",
                        List.of("ExternalOnChainSource"),
                        List.of("ExternalOnChainEtl", "AnalysisAdvancedController"),
                        TopicLifecycle.EXTERNAL_ACCEPTANCE),
                new TopicContract(
                        CRYPTO_DEPTH,
                        "v1.depth-event",
                        "DepthEvent JSON",
                        DepthEvent.class,
                        "market",
                        List.of("DepthCollectorService"),
                        List.of("DepthLiquidityJob"),
                        TopicLifecycle.OPTIONAL)
        );
    }

    public enum TopicLifecycle {
        ACTIVE,
        OPTIONAL,
        EXTERNAL_ACCEPTANCE,
        RESERVED
    }

    public record TopicContract(
            String topic,
            String schemaVersion,
            String payload,
            Class<?> payloadClass,
            String owner,
            List<String> producers,
            List<String> consumers,
            TopicLifecycle lifecycle
    ) {
        public boolean requiresRuntimeFlow() {
            return lifecycle == TopicLifecycle.ACTIVE;
        }
    }
}
