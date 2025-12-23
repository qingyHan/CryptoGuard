package com.crypto.common.constants;

/**
 * Kafka主题常量类 - 系统消息队列主题定义
 * 
 * 本类定义了系统中所有Kafka消息队列的主题名称。Kafka主题是消息的逻辑分组，
 * 不同的主题存储不同类型的消息，实现了系统的解耦和异步处理。
 * 
 * 主题说明：
 * - crypto-trades：实时交易数据主题
 *   生产者：DataCollectorService（数据采集服务）
 *   消费者：Flink作业（KlineAggregationJob、PriceAnomalyDetectionJob等）
 *   消息格式：TradeEvent对象的JSON序列化
 *   数据流：OKX WebSocket → Collector → Kafka → Flink
 * 
 * - crypto-kline：K线数据主题（当前未使用，K线直接存储到ClickHouse）
 *   预留主题，可用于K线数据的消息传递
 * 
 * - crypto-alerts：预警消息主题
 *   生产者：Flink预警作业（EnhancedAlertEngine）
 *   消费者：KafkaConsumerService（API服务）
 *   消息格式：AlertRecord对象的JSON序列化
 *   数据流：Flink作业 → Kafka → API服务 → MySQL + WebSocket推送
 * 
 * - crypto-market-stats：市场统计数据主题
 *   生产者：Flink作业或其他统计服务
 *   消费者：KafkaConsumerService（API服务）
 *   消息格式：市场统计信息的JSON对象
 *   用途：实时市场数据统计和推送
 * 
 * 主题分区策略：
 * - crypto-trades：按交易对符号分区（确保同一交易对的数据有序）
 * - crypto-alerts：单分区（预警消息相对较少，单分区足够）
 * 
 * 使用示例：
 * 发送消息：kafkaTemplate.send(KafkaTopics.CRYPTO_TRADES, symbol, jsonMessage);
 * 消费消息：@KafkaListener(topics = KafkaTopics.CRYPTO_ALERTS) public void consumeAlert(String message) { ... }
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
public final class KafkaTopics {

    private KafkaTopics() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * 实时交易数据主题
     * 存储从交易所WebSocket接收到的实时成交数据
     */
    public static final String CRYPTO_TRADES = "crypto-trades";

    /**
     * K线数据主题（预留）
     * 可用于K线数据的消息传递，当前K线数据直接存储到ClickHouse
     */
    public static final String CRYPTO_KLINE = "crypto-kline";

    /**
     * 预警消息主题
     * 存储Flink作业生成的各种预警消息（价格异常、交易量异常等）
     */
    public static final String CRYPTO_ALERTS = "crypto-alerts";

    /**
     * 市场统计数据主题
     * 存储市场统计数据，用于实时推送和展示
     */
    public static final String CRYPTO_MARKET_STATS = "crypto-market-stats";
}
