package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.schema.TradeEventDeserializationSchema;
import com.crypto.flink.sink.DqSuspectEventClickHouseSink;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.io.Serializable;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 交叉数据源验证作业 (3.3)
 * <p>
 * 跨交易所价格交叉证伪：在同一交易对的 5 秒翻滚窗口中，
 * 对比来自不同交易所（binance、okx、bybit 等）的中位价格，
 * 检测单一来源偏离共识中位价 ≥ 3σ 的异常行情，并将可疑事件发布到 Kafka。
 * </p>
 *
 * <h3>数据流向：</h3>
 * <p>
 * Kafka(crypto-trades-dwd) → keyBy(symbol) → 5s TumblingWindow
 * → CrossSourceWindowFunction → Kafka(crypto-trades-suspect)
 * </p>
 *
 * <h3>检测逻辑：</h3>
 * <ol>
 *   <li>收集窗口内所有 TradeEvent，按 sourceExchange 分组</li>
 *   <li>计算每个来源的中位价格</li>
 *   <li>计算所有价格的共识中位价和标准差</li>
 *   <li>若某来源中位价偏离共识 ≥ 阈值σ 且 stddev &gt; 0，则发射 SuspectEvent</li>
 * </ol>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class CrossSourceValidator {

    public static void main(String[] args) throws Exception {
        // ========== 参数 ==========
        final ParameterTool params = ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-cross-source-validator"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));
        double sigmaThreshold = params.getDouble("deviation.sigma.threshold", 3.0);
        int minSourcesRequired = params.getInt("min.sources.required", 2);
        String clickhouseUrl = params.get("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC");
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);

        // ========== 环境 ==========
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        // ========== Kafka Source ==========
        KafkaSource<TradeEvent> source = KafkaSource.<TradeEvent>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_TRADES_DWD)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new TradeEventDeserializationSchema())
                .build();

        DataStream<TradeEvent> tradeStream = env.fromSource(
                source,
                WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((event, ts) ->
                                event.getEventTime() == null ? 0L : event.getEventTime())
                        .withIdleness(Duration.ofMinutes(1)),
                "Kafka Trade Source (CrossSourceValidator)");

        // ========== 交叉验证管线 ==========
        DataStream<SuspectEvent> suspectStream = tradeStream
                .filter(event -> event != null
                        && event.getSymbol() != null
                        && event.getSourceExchange() != null
                        && event.getPrice() != null)
                .keyBy(TradeEvent::getSymbol)
                .window(TumblingEventTimeWindows.of(Duration.ofSeconds(5)))
                .allowedLateness(Duration.ofSeconds(2))
                .process(new CrossSourceWindowFunction(sigmaThreshold, minSourcesRequired))
                .name("Cross Source Window Validator");

        log.info("CrossSourceValidator starting: sigmaThreshold={}, minSourcesRequired={}",
                sigmaThreshold, minSourcesRequired);

        // ========== Kafka Sink ==========
        KafkaSink<SuspectEvent> suspectSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<SuspectEvent>builder()
                                .setBootstrapServers(kafkaServers),
                        "cross-source-validator-suspect-sink")
                .setRecordSerializer(new SuspectEventKafkaSerializationSchema(
                        KafkaTopics.CRYPTO_TRADES_SUSPECT))
                .build();

        suspectStream.sinkTo(suspectSink).name("Suspect Event Kafka Sink");
        suspectStream
                .sinkTo(new DqSuspectEventClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("ClickHouse ads_dq_suspect_events Sink");

        env.execute("Cross Source Validator — Multi-Exchange Price Verification");
    }

    // ==================== 内部模型 ====================

    /**
     * 可疑事件实体
     * <p>
     * 当某交易所在指定窗口内的中位价格偏离多源共识中位价 ≥ 阈值σ 时产生。
     * </p>
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SuspectEvent implements Serializable {

        private static final long serialVersionUID = 1L;

        /** 事件唯一ID */
        private String eventId;

        /** 窗口结束时间戳（毫秒） */
        private long timestamp;

        /** 交易对符号 */
        private String symbol;

        /** 可疑偏离的交易所来源 */
        private String suspectSource;

        /** 该来源在窗口内的中位价格 */
        private double sourceMedian;

        /** 所有来源的共识中位价格 */
        private double consensusMedian;

        /** 绝对偏差 |sourceMedian - consensusMedian| */
        private double deviation;

        /** 窗口内所有价格的标准差 */
        private double stddev;

        /** 偏差的σ倍数 (deviation / stddev) */
        private double deviationSigma;
    }

    // ==================== 窗口函数 ====================

    /**
     * 交叉来源验证窗口函数
     * <p>
     * 在每个 5 秒窗口内，收集所有 TradeEvent 并按来源交易所分组，
     * 计算各来源中位价、共识中位价和标准差，检测异常偏离。
     * </p>
     */
    static class CrossSourceWindowFunction
            extends ProcessWindowFunction<TradeEvent, SuspectEvent, String, TimeWindow> {

        private static final long serialVersionUID = 1L;

        private final double sigmaThreshold;
        private final int minSourcesRequired;

        CrossSourceWindowFunction(double sigmaThreshold, int minSourcesRequired) {
            this.sigmaThreshold = sigmaThreshold;
            this.minSourcesRequired = minSourcesRequired;
        }

        @Override
        public void process(String symbol,
                            ProcessWindowFunction<TradeEvent, SuspectEvent, String, TimeWindow>.Context context,
                            Iterable<TradeEvent> elements,
                            Collector<SuspectEvent> out) {

            // 按来源交易所分组收集价格
            Map<String, List<Double>> pricesBySource = new HashMap<>();
            List<Double> allPrices = new ArrayList<>();

            for (TradeEvent event : elements) {
                double price = event.getPrice().doubleValue();
                allPrices.add(price);
                pricesBySource
                        .computeIfAbsent(event.getSourceExchange(), k -> new ArrayList<>())
                        .add(price);
            }

            // 来源数不足时跳过
            if (pricesBySource.size() < minSourcesRequired) {
                return;
            }

            // 计算共识中位价和标准差
            double consensusMedian = computeMedian(allPrices);
            double stddev = computeStddev(allPrices);

            // stddev 为 0 表示所有价格完全一致，无法判断偏离
            if (stddev <= 0.0) {
                return;
            }

            long windowEnd = context.window().getEnd();

            // 逐来源检测偏离
            for (Map.Entry<String, List<Double>> entry : pricesBySource.entrySet()) {
                String source = entry.getKey();
                double sourceMedian = computeMedian(entry.getValue());
                double deviation = Math.abs(sourceMedian - consensusMedian);
                double deviationSigma = deviation / stddev;

                if (deviationSigma >= sigmaThreshold) {
                    SuspectEvent suspect = SuspectEvent.builder()
                            .eventId(stableEventId(symbol, windowEnd, source))
                            .timestamp(windowEnd)
                            .symbol(symbol)
                            .suspectSource(source)
                            .sourceMedian(sourceMedian)
                            .consensusMedian(consensusMedian)
                            .deviation(deviation)
                            .stddev(stddev)
                            .deviationSigma(deviationSigma)
                            .build();

                    out.collect(suspect);
                    // 修复：SLF4J 只支持 {} 占位符，原 {:.2f}（Python 风格）会导致参数错位
                    // （deviationSigma 落到 sourceMedian 位、stddev 被丢弃）。改用 {} 并预格式化 sigma。
                    log.warn("跨源偏离告警: symbol={}, source={}, deviationSigma={}, " +
                                    "sourceMedian={}, consensusMedian={}, stddev={}",
                            symbol, source, String.format("%.2f", deviationSigma),
                            sourceMedian, consensusMedian, stddev);
                }
            }
        }
    }

    // ==================== 统计工具方法 ====================

    static String stableEventId(String symbol, long windowEnd, String source) {
        String raw = symbol + "|" + windowEnd + "|" + source;
        return UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * 计算中位数
     * <p>
     * 对价格列表排序后取中间值；偶数个元素取中间两个的平均值。
     * </p>
     *
     * @param values 价格列表（非空）
     * @return 中位数
     */
    static double computeMedian(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0.0;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int size = sorted.size();
        if (size % 2 == 1) {
            return sorted.get(size / 2);
        } else {
            return (sorted.get(size / 2 - 1) + sorted.get(size / 2)) / 2.0;
        }
    }

    /**
     * 计算总体标准差
     * <p>
     * 使用总体标准差公式 σ = sqrt(Σ(xi - μ)² / N)。
     * 当列表不足 2 个元素时返回 0.0。
     * </p>
     *
     * @param values 价格列表
     * @return 标准差
     */
    static double computeStddev(List<Double> values) {
        if (values == null || values.size() < 2) {
            return 0.0;
        }
        double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double sumSquaredDiff = values.stream()
                .mapToDouble(v -> (v - mean) * (v - mean))
                .sum();
        return Math.sqrt(sumSquaredDiff / values.size());
    }

    // ==================== Kafka 序列化 ====================

    /**
     * SuspectEvent Kafka 序列化器
     * <p>
     * 使用 {@link JsonUtil#toJson(Object)} 将 SuspectEvent 序列化为 JSON 字符串，
     * 以 symbol 作为 Kafka 分区键。
     * </p>
     */
    private static class SuspectEventKafkaSerializationSchema
            implements KafkaRecordSerializationSchema<SuspectEvent> {

        private static final long serialVersionUID = 1L;

        private final String topic;
        private final SerializationSchema<String> stringSchema = new SerializationSchema<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public byte[] serialize(String element) {
                return element == null ? null : element.getBytes(StandardCharsets.UTF_8);
            }
        };

        private SuspectEventKafkaSerializationSchema(String topic) {
            this.topic = topic;
        }

        @Override
        public ProducerRecord<byte[], byte[]> serialize(
                SuspectEvent event,
                KafkaRecordSerializationSchema.KafkaSinkContext context,
                Long timestamp) {
            byte[] key = stringSchema.serialize(event == null ? null : event.getSymbol());
            byte[] value = stringSchema.serialize(JsonUtil.toJson(event));
            return new ProducerRecord<>(topic, null, timestamp, key, value);
        }
    }
}
