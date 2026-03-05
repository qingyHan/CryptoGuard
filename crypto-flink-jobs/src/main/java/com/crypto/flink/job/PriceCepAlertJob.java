package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.schema.KlineDataDeserializationSchema;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.cep.CEP;
import org.apache.flink.cep.PatternSelectFunction;
import org.apache.flink.cep.PatternStream;
import org.apache.flink.cep.pattern.Pattern;
import org.apache.flink.cep.pattern.conditions.SimpleCondition;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.KeyedStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.util.ParameterTool;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * 基于 Flink CEP 的复杂事件处理预警作业
 *
 * <h3>检测规则：</h3>
 * <ol>
 *   <li><strong>价格突破 (Breakout)</strong>：连续 3 根 K 线收盘价单调上涨/下跌超过阈值</li>
 *   <li><strong>异常波动 (Volatility Spike)</strong>：单根 K 线振幅 (High-Low)/Open 超过3%</li>
 *   <li><strong>放量突破 (Volume Breakout)</strong>：成交量 ≥ 前一根的 3 倍</li>
 * </ol>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class PriceCepAlertJob {

    /** 连续涨跌触发阈值 (%) */
    private static final double BREAKOUT_THRESHOLD = 2.0;
    /** 单根 K 线振幅触发阈值 (%) */
    private static final double VOLATILITY_THRESHOLD = 3.0;
    /** 放量倍数阈值 */
    private static final double VOLUME_MULTIPLIER = 3.0;

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-cep-alert"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        // Kafka Source
        KafkaSource<KlineData> source = KafkaSource.<KlineData>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_KLINE)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new KlineDataDeserializationSchema())
                .build();

        DataStream<KlineData> klineStream = env.fromSource(source,
                WatermarkStrategy.<KlineData>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((kline, ts) ->
                                DateTimeUtil.localDateTimeToTimestamp(kline.getCloseTime()))
                        .withIdleness(Duration.ofMinutes(1)),
                "Kafka Kline Source")
                .filter(k -> k != null && k.isValid());

        KeyedStream<KlineData, String> keyedStream = klineStream.keyBy(KlineData::getSymbol);

        // ══════════════════════════════════════════════════════════
        // Rule 1: Breakout — 连续3根K线单调上涨或下跌，累计涨跌超阈值
        // ══════════════════════════════════════════════════════════
        Pattern<KlineData, ?> breakoutPattern = Pattern.<KlineData>begin("first")
                .where(new SimpleCondition<>() {
                    @Override
                    public boolean filter(KlineData k) {
                        return k.getClose() != null && k.getOpen() != null;
                    }
                })
                .next("second")
                .where(new SimpleCondition<>() {
                    @Override
                    public boolean filter(KlineData k) {
                        // 第二根存在即可，条件在 select 中判断
                        return k.getClose() != null;
                    }
                })
                .next("third")
                .where(new SimpleCondition<>() {
                    @Override
                    public boolean filter(KlineData k) {
                        return k.getClose() != null;
                    }
                })
                .within(Duration.ofMinutes(10));

        PatternStream<KlineData> breakoutStream = CEP.pattern(keyedStream, breakoutPattern);
        DataStream<AlertRecord> breakoutAlerts = breakoutStream.select(
                (PatternSelectFunction<KlineData, AlertRecord>) pattern -> {
                    KlineData first = pattern.get("first").get(0);
                    KlineData second = pattern.get("second").get(0);
                    KlineData third = pattern.get("third").get(0);

                    boolean allRising = second.getClose().compareTo(first.getClose()) > 0
                            && third.getClose().compareTo(second.getClose()) > 0;
                    boolean allFalling = second.getClose().compareTo(first.getClose()) < 0
                            && third.getClose().compareTo(second.getClose()) < 0;

                    if (!allRising && !allFalling) return null;

                    double changePct = third.getClose().subtract(first.getOpen())
                            .divide(first.getOpen(), 6, RoundingMode.HALF_UP)
                            .multiply(BigDecimal.valueOf(100)).doubleValue();

                    if (Math.abs(changePct) < BREAKOUT_THRESHOLD) return null;

                    AlertType alertType = changePct > 0 ? AlertType.PRICE_SPIKE : AlertType.PRICE_DROP;
                    Map<String, Object> metadata = new HashMap<>();
                    metadata.put("pattern", "breakout");
                    metadata.put("startPrice", first.getOpen());
                    metadata.put("endPrice", third.getClose());
                    metadata.put("klineCount", 3);

                    return AlertRecord.builder()
                            .alertId(AlertRecord.generateAlertId())
                            .alertType(alertType)
                            .symbol(first.getSymbol())
                            .severity(AlertSeverity.fromChangePercent(changePct))
                            .triggerTime(DateTimeUtil.now())
                            .currentPrice(third.getClose())
                            .changePercent(BigDecimal.valueOf(changePct).setScale(2, RoundingMode.HALF_UP))
                            .message(String.format("[CEP-Breakout] %s 连续3K线%s %.2f%%",
                                    first.getSymbol(), changePct > 0 ? "突破上涨" : "持续下跌",
                                    Math.abs(changePct)))
                            .metadata(metadata)
                            .isRead(false)
                            .createdAt(DateTimeUtil.now())
                            .build();
                }).filter(a -> a != null);

        // ══════════════════════════════════════════════════════════
        // Rule 2: Volatility Spike — 单根K线振幅超阈值
        // ══════════════════════════════════════════════════════════
        Pattern<KlineData, ?> volatilityPattern = Pattern.<KlineData>begin("spike")
                .where(new SimpleCondition<>() {
                    @Override
                    public boolean filter(KlineData k) {
                        if (k.getHigh() == null || k.getLow() == null || k.getOpen() == null
                                || k.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                        double amplitude = k.getHigh().subtract(k.getLow())
                                .divide(k.getOpen(), 6, RoundingMode.HALF_UP)
                                .multiply(BigDecimal.valueOf(100)).doubleValue();
                        return amplitude >= VOLATILITY_THRESHOLD;
                    }
                });

        PatternStream<KlineData> volatilityStream = CEP.pattern(keyedStream, volatilityPattern);
        DataStream<AlertRecord> volatilityAlerts = volatilityStream.select(
                (PatternSelectFunction<KlineData, AlertRecord>) pattern -> {
                    KlineData k = pattern.get("spike").get(0);
                    double amplitude = k.getHigh().subtract(k.getLow())
                            .divide(k.getOpen(), 4, RoundingMode.HALF_UP)
                            .multiply(BigDecimal.valueOf(100)).doubleValue();

                    Map<String, Object> metadata = new HashMap<>();
                    metadata.put("pattern", "volatility_spike");
                    metadata.put("high", k.getHigh());
                    metadata.put("low", k.getLow());
                    metadata.put("amplitude", amplitude);

                    return AlertRecord.builder()
                            .alertId(AlertRecord.generateAlertId())
                            .alertType(AlertType.VOLATILITY_ANOMALY)
                            .symbol(k.getSymbol())
                            .severity(amplitude >= 5.0 ? AlertSeverity.CRITICAL : AlertSeverity.HIGH)
                            .triggerTime(DateTimeUtil.now())
                            .currentPrice(k.getClose())
                            .changePercent(BigDecimal.valueOf(amplitude).setScale(2, RoundingMode.HALF_UP))
                            .message(String.format("[CEP-Volatility] %s 单K线振幅 %.2f%%",
                                    k.getSymbol(), amplitude))
                            .metadata(metadata)
                            .isRead(false)
                            .createdAt(DateTimeUtil.now())
                            .build();
                });

        // ══════════════════════════════════════════════════════════
        // Rule 3: Volume Breakout — 成交量突增（当前≥前一根的N倍）
        // ══════════════════════════════════════════════════════════
        Pattern<KlineData, ?> volumePattern = Pattern.<KlineData>begin("prev")
                .where(new SimpleCondition<>() {
                    @Override
                    public boolean filter(KlineData k) {
                        return k.getVolume() != null && k.getVolume().compareTo(BigDecimal.ZERO) > 0;
                    }
                })
                .next("current")
                .where(new SimpleCondition<>() {
                    @Override
                    public boolean filter(KlineData k) {
                        return k.getVolume() != null;
                    }
                })
                .within(Duration.ofMinutes(5));

        PatternStream<KlineData> volumeStream = CEP.pattern(keyedStream, volumePattern);
        DataStream<AlertRecord> volumeAlerts = volumeStream.select(
                (PatternSelectFunction<KlineData, AlertRecord>) pattern -> {
                    KlineData prev = pattern.get("prev").get(0);
                    KlineData current = pattern.get("current").get(0);

                    if (prev.getVolume().compareTo(BigDecimal.ZERO) == 0) return null;

                    double ratio = current.getVolume()
                            .divide(prev.getVolume(), 4, RoundingMode.HALF_UP).doubleValue();
                    if (ratio < VOLUME_MULTIPLIER) return null;

                    Map<String, Object> metadata = new HashMap<>();
                    metadata.put("pattern", "volume_breakout");
                    metadata.put("prevVolume", prev.getVolume());
                    metadata.put("currentVolume", current.getVolume());
                    metadata.put("ratio", ratio);

                    return AlertRecord.builder()
                            .alertId(AlertRecord.generateAlertId())
                            .alertType(AlertType.VOLUME_ANOMALY)
                            .symbol(current.getSymbol())
                            .severity(ratio >= 5.0 ? AlertSeverity.CRITICAL : AlertSeverity.HIGH)
                            .triggerTime(DateTimeUtil.now())
                            .currentPrice(current.getClose())
                            .changePercent(BigDecimal.valueOf(ratio).setScale(2, RoundingMode.HALF_UP))
                            .message(String.format("[CEP-Volume] %s 成交量突增 %.1f 倍",
                                    current.getSymbol(), ratio))
                            .metadata(metadata)
                            .isRead(false)
                            .createdAt(DateTimeUtil.now())
                            .build();
                }).filter(a -> a != null);

        // Union all alert streams and sink to Kafka
        DataStream<AlertRecord> allAlerts = breakoutAlerts
                .union(volatilityAlerts)
                .union(volumeAlerts);

        KafkaSink<AlertRecord> kafkaSink = KafkaSink.<AlertRecord>builder()
                .setBootstrapServers(kafkaServers)
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(KafkaTopics.CRYPTO_ALERTS)
                        .setValueSerializationSchema(
                            new org.apache.flink.api.common.serialization.SerializationSchema<AlertRecord>() {
                                @Override
                                public byte[] serialize(AlertRecord element) {
                                    return JsonUtil.toJson(element).getBytes(StandardCharsets.UTF_8);
                                }
                            })
                        .build())
                .setTransactionalIdPrefix("price-cep-alert-sink")
                .build();

        allAlerts.sinkTo(kafkaSink);

        env.execute("Price CEP Alert Job");
    }

    private static OffsetsInitializer resolveOffsetsInitializer(String mode) {
        if ("earliest".equalsIgnoreCase(mode)) {
            return OffsetsInitializer.earliest();
        }
        return OffsetsInitializer.latest();
    }
}
