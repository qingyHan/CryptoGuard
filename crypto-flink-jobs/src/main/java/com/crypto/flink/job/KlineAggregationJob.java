package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.analytics.EnhancedAlertEngine;
import com.crypto.flink.analytics.EnhancedAlertEngine.Alert;
import com.crypto.flink.analytics.RealTimeAnalyzer;
import com.crypto.flink.analytics.RealTimeAnalyzer.AnalysisResult;
import com.crypto.flink.function.TradeToKlineAggregateFunction;
import com.crypto.flink.schema.TradeEventDeserializationSchema;
import com.crypto.flink.sink.ClickHouseSink;
import com.crypto.flink.sink.RedisSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.FlatMapFunction;
import org.apache.flink.api.common.functions.MapFunction;
import org.apache.flink.api.common.functions.RichMapFunction;
import org.apache.flink.util.ParameterTool;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.util.Collector;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * K线聚合Flink作业 - 核心流处理任务
 * 
 * 这是系统的核心流处理作业，负责将实时交易数据聚合成K线数据。
 * 
 * 主要功能：
 * 1. 数据源：从Kafka的crypto-trades主题读取实时交易数据流
 * 2. 数据聚合：按交易对分组，使用1分钟滚动窗口（Tumbling Window）聚合
 * 3. K线计算：计算每1分钟的OHLCV（开盘价、最高价、最低价、收盘价、成交量）
 * 4. 实时分析：对K线数据进行趋势分析、异常检测、技术指标计算
 * 5. 智能预警：基于分析结果生成多维度预警
 * 6. 数据存储：将K线数据写入ClickHouse（持久化）和Redis（实时缓存）
 * 
 * 数据流处理流程：
 * Kafka (crypto-trades) → TradeEvent流 → 过滤无效数据 → 按交易对分组 →
 * 1分钟滚动窗口聚合 → KlineData对象 → 实时分析（趋势、波动率、技术指标） →
 * 智能预警生成 → ClickHouse + Redis存储
 * 
 * 窗口类型说明：
 * - 使用TumblingEventTimeWindows（滚动事件时间窗口）
 * - 窗口大小：1分钟
 * - 使用事件时间（Event Time）而非处理时间，保证数据准确性
 * - Watermark策略：允许5秒的延迟数据（forBoundedOutOfOrderness）
 * 
 * 并行度配置：
 * - 默认并行度：4（可通过命令行参数--parallelism调整）
 * - Kafka Source会按交易对符号进行分区消费
 * - 窗口聚合按交易对分组（keyBy），天然并行处理
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
public class KlineAggregationJob {

        public static void main(String[] args) throws Exception {
                // 解析命令行参数
                final ParameterTool params = ParameterTool.fromArgs(args);

                // 获取配置，优先级：命令行参数 > 系统属性 > 默认值
                String kafkaServers = params.get("kafka.bootstrap.servers",
                                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
                String clickhouseUrl = params.get("clickhouse.url",
                                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data"));
                String clickhousePassword = params.get("clickhouse.password",
                                System.getProperty("clickhouse.password", ""));
                String redisHost = params.get("redis.host",
                                System.getProperty("redis.host", "redis"));
                int redisPort = params.getInt("redis.port",
                                Integer.parseInt(System.getProperty("redis.port", "6379")));

                // 创建执行环境
                StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();

                // 将参数注册为全局配置，方便在Function中获取
                env.getConfig().setGlobalJobParameters(params);

                // 设置并行度 - 默认4，可通过参数调整
                env.setParallelism(params.getInt("parallelism", 4));

                // ========== Checkpoint配置 (容错机制) ==========
                // 启用Checkpoint，间隔30秒
                env.enableCheckpointing(30000L);

                // Checkpoint配置
                var checkpointConfig = env.getCheckpointConfig();
                // 两次Checkpoint之间最小暂停时间
                checkpointConfig.setMinPauseBetweenCheckpoints(15000L);
                // Checkpoint超时时间
                checkpointConfig.setCheckpointTimeout(60000L);
                // 同时进行的Checkpoint数量
                checkpointConfig.setMaxConcurrentCheckpoints(1);

                log.info("Flink Checkpoint已启用: 间隔=30s, 超时=60s");

                // 创建Kafka Source
                KafkaSource<TradeEvent> source = KafkaSource.<TradeEvent>builder()
                                .setBootstrapServers(kafkaServers)
                                .setTopics(KafkaTopics.CRYPTO_TRADES)
                                .setGroupId("flink-kline-aggregation")
                                .setStartingOffsets(OffsetsInitializer.latest())
                                .setValueOnlyDeserializer(new TradeEventDeserializationSchema())
                                .build();

                // 读取数据流
                DataStream<TradeEvent> tradeStream = env
                                .fromSource(source, WatermarkStrategy
                                                .<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                                                .withTimestampAssigner((event, timestamp) -> event.getEventTime()),
                                                "Kafka Source");

                // 过滤无效数据
                DataStream<TradeEvent> validTradeStream = tradeStream
                                .filter(TradeEvent::isValid)
                                .name("Filter Valid Trades");

                // ============ 核心逻辑：K线聚合 ============
                // 按交易对分组,使用1分钟滚动窗口聚合生成K线
                // keyBy确保相同交易对的数据分配到同一个算子实例处理，保证聚合的正确性
                // TumblingEventTimeWindows：滚动窗口，每个窗口互不重叠，窗口结束时触发聚合
                DataStream<KlineData> klineStream = validTradeStream
                                .keyBy(TradeEvent::getSymbol) // 按交易对分组（如：BTCUSDT、ETHUSDT）
                                .window(TumblingEventTimeWindows.of(Duration.ofMinutes(1))) // 1分钟滚动窗口
                                .aggregate(new TradeToKlineAggregateFunction()); // 聚合函数：计算OHLCV

                // 设置interval字段
                DataStream<KlineData> enrichedKlineStream = klineStream
                                .map((MapFunction<KlineData, KlineData>) klineData -> {
                                        klineData.setInterval("1m");
                                        klineData.setInsertTime(DateTimeUtil.now());
                                        return klineData;
                                });

                // ============ 增强功能：实时数据分析与智能预警 ============
                // 这部分是系统的增强功能，对聚合后的K线数据进行深度分析

                // 应用实时分析器（趋势、异常、技术指标）
                // RealTimeAnalyzer会分析：价格趋势、波动率、RSI指标、支撑压力位等
                DataStream<AnalysisResult> analysisStream = enrichedKlineStream
                                .keyBy(KlineData::getSymbol)
                                .map(new RichMapFunction<KlineData, AnalysisResult>() {
                                        private transient Map<String, RealTimeAnalyzer> analyzers;

                                        @Override
                                        public void open(OpenContext openContext) {
                                                analyzers = new HashMap<>();
                                        }

                                        @Override
                                        public AnalysisResult map(KlineData klineData) {
                                                String symbol = klineData.getSymbol();
                                                RealTimeAnalyzer analyzer = analyzers.computeIfAbsent(
                                                                symbol, k -> new RealTimeAnalyzer(symbol));
                                                return analyzer.analyze(klineData);
                                        }
                                })
                                .name("Real-Time Analysis");

                // 打印分析报告
                analysisStream
                                .map(AnalysisResult::generateReport)
                                .print("Analysis Report");

                // 生成智能预警
                DataStream<Alert> alertStream = analysisStream
                                .map(new RichMapFunction<AnalysisResult, List<Alert>>() {
                                        private transient EnhancedAlertEngine alertEngine;

                                        @Override
                                        public void open(OpenContext openContext) {
                                                alertEngine = new EnhancedAlertEngine();
                                        }

                                        @Override
                                        public List<Alert> map(AnalysisResult analysis) {
                                                return alertEngine.analyzeAndAlert(analysis);
                                        }
                                })
                                .name("Alert Generation")
                                .flatMap(new FlatMapFunction<List<Alert>, Alert>() {
                                        @Override
                                        public void flatMap(List<Alert> alerts, Collector<Alert> out) throws Exception {
                                                for (Alert alert : alerts) {
                                                        out.collect(alert);
                                                }
                                        }
                                })
                                .name("Flatten Alerts");

                // 打印预警信息
                alertStream
                                .map(alert -> String.format("[%s] %s - %s: %s (评分: %d, 置信度: %.2f)",
                                                alert.getTimestamp(),
                                                alert.getSeverity().getLabel(),
                                                alert.getSymbol(),
                                                alert.getMessage(),
                                                alert.getScore(),
                                                alert.getConfidence()))
                                .print("Smart Alert");

                // ============ 数据存储（原有功能） ============

                // Sink到ClickHouse (Flink 2.0 API)
                enrichedKlineStream.sinkTo(new ClickHouseSink(clickhouseUrl, clickhousePassword))
                                .name("ClickHouse Sink");

                // Sink到Redis (Flink 2.0 API)
                enrichedKlineStream.sinkTo(new RedisSink(redisHost, redisPort))
                                .name("Redis Sink");

                // 打印到控制台(调试用)
                enrichedKlineStream.print("K-Line");

                // 执行作业
                env.execute("Kline Aggregation Job");
        }
}