package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.constants.SystemConstants;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.function.PriceChangeWindow;
import com.crypto.flink.function.PriceChangeWithVolatilityCalculator;
import com.crypto.flink.function.RealizedVolatilityThresholds;
import com.crypto.flink.schema.KlineDataDeserializationSchema;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.util.ParameterTool;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.windowing.assigners.SlidingEventTimeWindows;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 价格异常检测作业
 * <p>
 * 实时监控价格剧烈波动（暴涨/暴跌）。
 * </p>
 * 
 * <h3>检测机制：</h3>
 * 使用 <strong>滑动窗口 (Sliding Window)</strong>：
 * <ul>
 *   <li><strong>窗口大小</strong>: 5分钟 (覆盖短期趋势)</li>
 *   <li><strong>滑动步长</strong>: 1分钟 (高频检测，避免跨窗口漏报)</li>
 * </ul>
 * 
 * <p>如果 (当前价格 - 5分钟前价格) / 5分钟前价格 > 阈值，则触发预警。</p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class PriceAnomalyDetectionJob {

        public static void main(String[] args) throws Exception {
                // 解析命令行参数
                final ParameterTool params = ParameterTool.fromArgs(args);

                // 获取配置
                String kafkaServers = params.get("kafka.bootstrap.servers",
                                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
                String kafkaGroupId = params.get("kafka.group.id",
                                System.getProperty("kafka.group.id", "flink-price-anomaly-detection"));
                String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                                System.getProperty("kafka.starting.offsets", "latest"));
                boolean debugPrintEnabled = params.getBoolean("debug.print.enabled",
                                Boolean.parseBoolean(System.getProperty("debug.print.enabled", "false")));
                boolean adaptiveThresholdEnabled = params.getBoolean("adaptive.threshold.enabled",
                                Boolean.parseBoolean(System.getProperty("adaptive.threshold.enabled", "true")));
                double priceChangeThreshold = params.getDouble("price.change.threshold",
                                SystemConstants.AlertThresholds.PRICE_CHANGE_THRESHOLD);
                log.info("PriceAnomalyDetectionJob threshold: static={}%, adaptive={}",
                                priceChangeThreshold, adaptiveThresholdEnabled);

                // 创建执行环境
                StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
                env.getConfig().setGlobalJobParameters(params);

                env.setParallelism(params.getInt("parallelism", 2));
                FlinkCheckpointUtils.configure(env, params);

                // 创建Kafka Source读取K线数据
                KafkaSource<KlineData> source = KafkaSource.<KlineData>builder()
                                .setBootstrapServers(kafkaServers)
                                .setTopics(KafkaTopics.CRYPTO_KLINE)
                                .setGroupId(kafkaGroupId)
                                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                                .setValueOnlyDeserializer(new KlineDataDeserializationSchema())
                                .build();

                // 读取K线数据流
                DataStream<KlineData> klineStream = env
                                .fromSource(source, WatermarkStrategy
                                                .<KlineData>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                                                // [M-F6] closeTime 可能为 null（反序列化容错），fallback 到 openTime 再到当前时间
                                                .withTimestampAssigner((kline, timestamp) -> {
                                                        if (kline == null) return System.currentTimeMillis();
                                                        if (kline.getCloseTime() != null) {
                                                                return DateTimeUtil.utcDateTimeToTimestamp(kline.getCloseTime());
                                                        }
                                                        if (kline.getOpenTime() != null) {
                                                                return DateTimeUtil.utcDateTimeToTimestamp(kline.getOpenTime());
                                                        }
                                                        return System.currentTimeMillis();
                                                })
                                                .withIdleness(Duration.ofMinutes(1)),
                                                "Kafka Kline Source");

                // 按交易对分组,使用5分钟滑动窗口计算价格变化
                // [H-F2] 加 allowedLateness(1min) 避免上游 backpressure > 5s 时窗口直接静默丢弃
                DataStream<PriceChangeWindow> priceChangeStream = klineStream
                                .filter(Objects::nonNull)
                                .filter(KlineData::isValid)
                                .keyBy(KlineData::getSymbol)
                                .window(SlidingEventTimeWindows.of(Duration.ofMinutes(5), Duration.ofMinutes(1))) // 窗口大小和滑动步长
                                .allowedLateness(Duration.ofMinutes(1))
                                .aggregate(new PriceChangeWithVolatilityCalculator());
                                // 返回：(交易对, 窗口第一条K线, 窗口最后一条K线)

                // 检测异常并生成预警
                DataStream<AlertRecord> alertStream = priceChangeStream
                                .filter(window -> {
                                        if (window.getFirstKline() == null || window.getLastKline() == null) {
                                                return false;
                                        }
                                        return shouldTriggerPriceChange(
                                                        window.getFirstKline(),
                                                        window.getLastKline(),
                                                        window.getRealizedVolatilityPct(),
                                                        priceChangeThreshold,
                                                        adaptiveThresholdEnabled);
                                })
                                .map(window -> {
                                        String symbol = window.getSymbol();
                                        KlineData firstKline = window.getFirstKline();
                                        KlineData lastKline = window.getLastKline();

                                        // 计算涨跌幅
                                        BigDecimal changePercent = lastKline.getClose()
                                                        .subtract(firstKline.getOpen())
                                                        .divide(firstKline.getOpen(), 4, RoundingMode.HALF_UP)
                                                        .multiply(new BigDecimal("100"));

                                        // 判断是涨还是跌
                                        AlertType alertType = changePercent.doubleValue() > 0
                                                        ? AlertType.PRICE_SPIKE
                                                        : AlertType.PRICE_DROP;

                                        // 判断严重程度
                                        AlertSeverity severity = AlertSeverity
                                                        .fromChangePercent(changePercent.doubleValue());

                                        // 构建预警消息
                                        String message = String.format("%s价格5分钟内%s%.2f%%",
                                                        symbol,
                                                        changePercent.doubleValue() > 0 ? "暴涨" : "暴跌",
                                                        Math.abs(changePercent.doubleValue()));

                                        // 元数据
                                        Map<String, Object> metadata = new HashMap<>();
                                        metadata.put("startPrice", firstKline.getOpen());
                                        metadata.put("endPrice", lastKline.getClose());
                                        metadata.put("highPrice", lastKline.getHigh());
                                        metadata.put("lowPrice", lastKline.getLow());
                                        metadata.put("timeWindow", "5m");
                                        metadata.put("startTime", DateTimeUtil.format(firstKline.getOpenTime()));
                                        metadata.put("endTime", DateTimeUtil.format(lastKline.getCloseTime()));
                                        metadata.put("realizedVolatilityPct", window.getRealizedVolatilityPct());
                                        metadata.put("adaptiveThresholdEnabled", adaptiveThresholdEnabled);
                                        metadata.put("effectiveThresholdPct",
                                                        RealizedVolatilityThresholds.adaptiveThresholdPct(
                                                                        priceChangeThreshold,
                                                                        window.getRealizedVolatilityPct(),
                                                                        adaptiveThresholdEnabled));

                                        // [H-F1] triggerTime 用最后一根 K 线收盘时间（事件时间），
                                        // alertId 用业务确定性 hash 替代随机 UUID，保证重放/回溯幂等。
                                        java.time.LocalDateTime triggerTime = lastKline.getCloseTime() != null
                                                        ? lastKline.getCloseTime()
                                                        : DateTimeUtil.nowUtc();
                                        String deterministicId = buildDeterministicAlertId(
                                                        symbol, alertType, "5m", triggerTime);
                                        return AlertRecord.builder()
                                                        .alertId(deterministicId)
                                                        .alertType(alertType)
                                                        .symbol(symbol)
                                                        .severity(severity)
                                                        .triggerTime(triggerTime)
                                                        .currentPrice(lastKline.getClose())
                                                        .changePercent(changePercent)
                                                        .message(message)
                                                        .metadata(metadata)
                                                        .isRead(false)
                                                        .createdAt(triggerTime)
                                                        .build();
                                });

                // 打印预警
                if (debugPrintEnabled) {
                        alertStream.print("ALERT");
                }

                // Sink到Kafka
                KafkaSink<AlertRecord> kafkaSink = KafkaSinkUtils.withExactlyOnce(
                                                KafkaSink.<AlertRecord>builder()
                                                                .setBootstrapServers(kafkaServers),
                                                "price-anomaly-alert-sink")
                                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                                                .setTopic(KafkaTopics.CRYPTO_ALERTS)
                                                .setValueSerializationSchema(new org.apache.flink.api.common.serialization.SerializationSchema<AlertRecord>() {
                                                    @Override
                                                    public byte[] serialize(AlertRecord element) {
                                                        return JsonUtil.toJson(element).getBytes(StandardCharsets.UTF_8);
                                                    }
                                                })
                                                .build())
                                .build();

                alertStream.sinkTo(kafkaSink);

                // 执行作业
                env.execute("Price Anomaly Detection Job");
        }

        /**
         * [H-F1] 构造业务确定性 alertId，使 Kafka 重放/回溯 idempotent。
         * 同一 (symbol, alertType, window, triggerTime) 必产生同一 id；
         * 下游 ReplacingMergeTree(insert_time) 据此去重。
         */
        public static String buildDeterministicAlertId(String symbol,
                                                       com.crypto.common.enums.AlertType alertType,
                                                       String window,
                                                       java.time.LocalDateTime triggerTime) {
                String key = symbol + "|" + alertType.name() + "|" + window + "|"
                                + (triggerTime == null ? "0" : triggerTime.toString());
                return "alert-" + Long.toHexString(0x100000000L | (key.hashCode() & 0xFFFFFFFFL)) + "-"
                                + Integer.toHexString(key.length());
        }

        public static boolean shouldTriggerPriceChange(KlineData firstKline,
                                                       KlineData lastKline,
                                                       double realizedVolatilityPct,
                                                       double staticThresholdPct,
                                                       boolean adaptiveThresholdEnabled) {
                if (firstKline == null || lastKline == null
                                || firstKline.getOpen() == null || lastKline.getClose() == null
                                || firstKline.getOpen().compareTo(BigDecimal.ZERO) == 0) {
                        return false;
                }
                double changePercent = lastKline.getClose()
                                .subtract(firstKline.getOpen())
                                .divide(firstKline.getOpen(), 6, RoundingMode.HALF_UP)
                                .multiply(new BigDecimal("100"))
                                .doubleValue();
                double effectiveThreshold = RealizedVolatilityThresholds.adaptiveThresholdPct(
                                staticThresholdPct, realizedVolatilityPct, adaptiveThresholdEnabled);
                return Math.abs(changePercent) >= effectiveThreshold;
        }

}
