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
     * <strong>Payload:</strong> SuspectEvent JSON（类型定义在 crypto-flink-jobs 的
     * {@code CrossSourceValidator.SuspectEvent}，crypto-common 不依赖下游模块，故契约中以 Map 描述）<br>
     * <strong>Producer:</strong> Flink CrossSourceValidator<br>
     * <strong>Consumer:</strong> 暂无 Kafka 消费者；下游一律从 ClickHouse
     * {@code ads_dq_suspect_events} 读取（该表由同一作业直接写入）。<br>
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
                        CRYPTO_TRADES_SUSPECT,
                        "v1.suspect-event",
                        "SuspectEvent JSON (CrossSourceValidator.SuspectEvent, defined in crypto-flink-jobs)",
                        Map.class,
                        "data-quality",
                        List.of("CrossSourceValidator"),
                        // Kafka 侧无消费者：下游从 ClickHouse ads_dq_suspect_events 读取（同一作业直接写入）。
                        List.of(),
                        TopicLifecycle.PRODUCER_ONLY),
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
        /** 生产者与消费者都在运行链路上，两端都必须登记。 */
        ACTIVE,
        /**
         * 持续产出但**刻意没有 Kafka 消费者**：下游从该作业写入的存储表读取。
         * 与 {@link #OPTIONAL} 的区别是它并非由特性开关控制，而是始终在跑。
         */
        PRODUCER_ONLY,
        /** 受特性开关控制，默认不启用。 */
        OPTIONAL,
        /** 由外部系统生产，运行链路不做强校验。 */
        EXTERNAL_ACCEPTANCE,
        /** 预留，尚未接入。 */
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

        /** 必须登记生产者：始终在跑的链路（ACTIVE 与 PRODUCER_ONLY）。 */
        public boolean requiresProducer() {
            return lifecycle == TopicLifecycle.ACTIVE || lifecycle == TopicLifecycle.PRODUCER_ONLY;
        }

        /** 必须登记 Kafka 消费者：仅 ACTIVE。PRODUCER_ONLY 的下游走存储表，不经 Kafka。 */
        public boolean requiresConsumer() {
            return lifecycle == TopicLifecycle.ACTIVE;
        }
    }
}
