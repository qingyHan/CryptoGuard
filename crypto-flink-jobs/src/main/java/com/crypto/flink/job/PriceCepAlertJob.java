package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.function.RealizedVolatilityThresholds;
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
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.KeyedStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.util.ParameterTool;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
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

    /** [L-F2] 默认值；运行时通过 --cep.breakout.threshold / --cep.volatility.threshold / --cep.volume.multiplier 覆盖。 */
    private static final double DEFAULT_BREAKOUT_THRESHOLD = 2.0;
    private static final double DEFAULT_VOLATILITY_THRESHOLD = 3.0;
    private static final double DEFAULT_VOLUME_MULTIPLIER = 3.0;

    // 运行时实际阈值（由 main 注入；effectively final，闭包内可直接捕获）
    private static double BREAKOUT_THRESHOLD = DEFAULT_BREAKOUT_THRESHOLD;
    private static double VOLATILITY_THRESHOLD = DEFAULT_VOLATILITY_THRESHOLD;
    private static double VOLUME_MULTIPLIER = DEFAULT_VOLUME_MULTIPLIER;
    private static boolean ADAPTIVE_THRESHOLDS_ENABLED = true;

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-cep-alert"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));

        // [L-F2] 从 ParameterTool 注入阈值，便于不同环境/symbol bucket 灵活调整
        BREAKOUT_THRESHOLD = params.getDouble("cep.breakout.threshold", DEFAULT_BREAKOUT_THRESHOLD);
        VOLATILITY_THRESHOLD = params.getDouble("cep.volatility.threshold", DEFAULT_VOLATILITY_THRESHOLD);
        VOLUME_MULTIPLIER = params.getDouble("cep.volume.multiplier", DEFAULT_VOLUME_MULTIPLIER);
        ADAPTIVE_THRESHOLDS_ENABLED = params.getBoolean("adaptive.threshold.enabled",
                Boolean.parseBoolean(System.getProperty("adaptive.threshold.enabled", "true")));
        log.info("PriceCepAlertJob thresholds: breakout={}%, volatility={}%, volumeMultiplier={}, adaptive={}",
                BREAKOUT_THRESHOLD, VOLATILITY_THRESHOLD, VOLUME_MULTIPLIER, ADAPTIVE_THRESHOLDS_ENABLED);

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        // Kafka Source
        KafkaSource<KlineData> source = KafkaSource.<KlineData>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_KLINE)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new KlineDataDeserializationSchema())
                .build();

        DataStream<KlineData> klineStream = env.fromSource(source,
                WatermarkStrategy.<KlineData>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        // [M-F6] closeTime null 时 fallback openTime → 当前时间，防止 NPE 触发 task failover
                        .withTimestampAssigner((kline, ts) -> {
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
                "Kafka Kline Source")
                .filter(k -> k != null && k.isValid());

        KeyedStream<KlineData, String> keyedStream = klineStream.keyBy(KlineData::getSymbol);

        // ══════════════════════════════════════════════════════════
        // Rule 1: Breakout — 连续3根K线单调上涨或下跌，累计涨跌超阈值
        // [M-F4] 改用 times(3).consecutive() + IterativeCondition 让单调性判断
        // 在 NFA 状态机内完成，避免 next() 三段链路下 NFA 同时维护多个候选导致状态膨胀。
        // ══════════════════════════════════════════════════════════
        Pattern<KlineData, ?> breakoutPattern = buildBreakoutPattern();
        PatternStream<KlineData> breakoutStream = CEP.pattern(keyedStream, breakoutPattern);
        DataStream<AlertRecord> breakoutAlerts = breakoutStream
                .select(buildBreakoutSelectFunction(BREAKOUT_THRESHOLD, ADAPTIVE_THRESHOLDS_ENABLED))
                .filter(a -> a != null);

        // ══════════════════════════════════════════════════════════
        // Rule 2: Volatility Spike — 单根K线振幅超阈值
        // ══════════════════════════════════════════════════════════
        Pattern<KlineData, ?> volatilityPattern = buildVolatilityPattern(VOLATILITY_THRESHOLD);
        PatternStream<KlineData> volatilityStream = CEP.pattern(keyedStream, volatilityPattern);
        DataStream<AlertRecord> volatilityAlerts = volatilityStream
                .select(buildVolatilitySelectFunction(VOLATILITY_THRESHOLD, ADAPTIVE_THRESHOLDS_ENABLED))
                .filter(a -> a != null);

        // ══════════════════════════════════════════════════════════
        // Rule 3: Volume Breakout — 成交量突增（当前≥前一根的N倍）
        // ══════════════════════════════════════════════════════════
        Pattern<KlineData, ?> volumePattern = buildVolumePattern();
        PatternStream<KlineData> volumeStream = CEP.pattern(keyedStream, volumePattern);
        DataStream<AlertRecord> volumeAlerts = volumeStream.select(buildVolumeSelectFunction(VOLUME_MULTIPLIER)).filter(a -> a != null);

        // Union all alert streams and sink to Kafka
        DataStream<AlertRecord> allAlerts = breakoutAlerts
                .union(volatilityAlerts)
                .union(volumeAlerts);

        KafkaSink<AlertRecord> kafkaSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<AlertRecord>builder()
                                .setBootstrapServers(kafkaServers),
                        "price-cep-alert-sink")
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
                .build();

        allAlerts.sinkTo(kafkaSink);

        env.execute("Price CEP Alert Job");
    }

    public static Pattern<KlineData, ?> buildBreakoutPattern() {
        return Pattern.<KlineData>begin("seq")
                .where(new org.apache.flink.cep.pattern.conditions.IterativeCondition<KlineData>() {
                    @Override
                    public boolean filter(KlineData k,
                                          org.apache.flink.cep.pattern.conditions.IterativeCondition.Context<KlineData> ctx)
                            throws Exception {
                        if (k == null || k.getClose() == null || k.getOpen() == null) {
                            return false;
                        }
                        Iterable<KlineData> prev = ctx.getEventsForPattern("seq");
                        KlineData last = null;
                        int count = 0;
                        for (KlineData prior : prev) {
                            last = prior;
                            count++;
                        }
                        if (last == null) {
                            return true; // 第一根：放行
                        }
                        int cmp = k.getClose().compareTo(last.getClose());
                        if (cmp == 0) return false; // 持平不算单调
                        if (count == 1) {
                            return true; // 第二根：建立方向
                        }
                        // 第三根：方向必须与前两根一致
                        KlineData first = prev.iterator().next();
                        int prevDir = last.getClose().compareTo(first.getClose());
                        return Integer.signum(cmp) == Integer.signum(prevDir);
                    }
                })
                .times(3).consecutive()
                .within(Duration.ofMinutes(10));
    }

    public static PatternSelectFunction<KlineData, AlertRecord> buildBreakoutSelectFunction(double breakoutThreshold) {
        return buildBreakoutSelectFunction(breakoutThreshold, false);
    }

    public static PatternSelectFunction<KlineData, AlertRecord> buildBreakoutSelectFunction(
            double breakoutThreshold,
            boolean adaptiveThresholdEnabled) {
        return pattern -> {
            java.util.List<KlineData> seq = pattern.get("seq");
            if (seq == null || seq.size() < 3) return null;
            KlineData first = seq.get(0);
            KlineData second = seq.get(1);
            KlineData third = seq.get(2);

            boolean allRising = second.getClose().compareTo(first.getClose()) > 0
                    && third.getClose().compareTo(second.getClose()) > 0;
            boolean allFalling = second.getClose().compareTo(first.getClose()) < 0
                    && third.getClose().compareTo(second.getClose()) < 0;

            if (!allRising && !allFalling) return null;

            double changePct = third.getClose().subtract(first.getOpen())
                    .divide(first.getOpen(), 6, RoundingMode.HALF_UP)
                    .multiply(BigDecimal.valueOf(100)).doubleValue();

            double realizedVolatilityPct = RealizedVolatilityThresholds.realizedVolatilityPct(seq);
            double effectiveThreshold = RealizedVolatilityThresholds.adaptiveThresholdPct(
                    breakoutThreshold, realizedVolatilityPct, adaptiveThresholdEnabled);

            if (Math.abs(changePct) < effectiveThreshold) return null;

            AlertType alertType = changePct > 0 ? AlertType.PRICE_SPIKE : AlertType.PRICE_DROP;
            Map<String, Object> metadata = new HashMap<>();
            metadata.put("pattern", "breakout");
            metadata.put("startPrice", first.getOpen());
            metadata.put("endPrice", third.getClose());
            metadata.put("klineCount", 3);
            metadata.put("realizedVolatilityPct", realizedVolatilityPct);
            metadata.put("adaptiveThresholdEnabled", adaptiveThresholdEnabled);
            metadata.put("effectiveThresholdPct", effectiveThreshold);

            java.time.LocalDateTime triggerTime = third.getCloseTime() != null
                    ? third.getCloseTime() : DateTimeUtil.nowUtc();
            String aid = PriceAnomalyDetectionJob.buildDeterministicAlertId(
                    first.getSymbol(), alertType, "cep-breakout-3k", triggerTime);
            return AlertRecord.builder()
                    .alertId(aid)
                    .alertType(alertType)
                    .symbol(first.getSymbol())
                    .severity(AlertSeverity.fromChangePercent(changePct))
                    .triggerTime(triggerTime)
                    .currentPrice(third.getClose())
                    .changePercent(BigDecimal.valueOf(changePct).setScale(2, RoundingMode.HALF_UP))
                    .message(String.format("[CEP-Breakout] %s 连续3K线%s %.2f%%",
                            first.getSymbol(), changePct > 0 ? "突破上涨" : "持续下跌",
                            Math.abs(changePct)))
                    .metadata(metadata)
                    .isRead(false)
                    .createdAt(triggerTime)
                    .build();
        };
    }

    public static Pattern<KlineData, ?> buildVolatilityPattern(double volatilityThreshold) {
        return Pattern.<KlineData>begin("spike")
                .where(new SimpleCondition<>() {
                    @Override
                    public boolean filter(KlineData k) {
                        if (k.getHigh() == null || k.getLow() == null || k.getOpen() == null
                                || k.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                        double amplitude = k.getHigh().subtract(k.getLow())
                                .divide(k.getOpen(), 6, RoundingMode.HALF_UP)
                                .multiply(BigDecimal.valueOf(100)).doubleValue();
                        return amplitude >= volatilityThreshold;
                    }
                });
    }

    public static PatternSelectFunction<KlineData, AlertRecord> buildVolatilitySelectFunction() {
        return buildVolatilitySelectFunction(DEFAULT_VOLATILITY_THRESHOLD, false);
    }

    public static PatternSelectFunction<KlineData, AlertRecord> buildVolatilitySelectFunction(
            double volatilityThreshold,
            boolean adaptiveThresholdEnabled) {
        return pattern -> {
            KlineData k = pattern.get("spike").get(0);
            double amplitude = amplitudePct(k, 4);
            double effectiveThreshold = RealizedVolatilityThresholds.adaptiveThresholdPct(
                    volatilityThreshold, amplitude, adaptiveThresholdEnabled);

            if (amplitude < effectiveThreshold) {
                return null;
            }

            Map<String, Object> metadata = new HashMap<>();
            metadata.put("pattern", "volatility_spike");
            metadata.put("high", k.getHigh());
            metadata.put("low", k.getLow());
            metadata.put("amplitude", amplitude);
            metadata.put("realizedVolatilityPct", amplitude);
            metadata.put("adaptiveThresholdEnabled", adaptiveThresholdEnabled);
            metadata.put("effectiveThresholdPct", effectiveThreshold);

            java.time.LocalDateTime triggerTime = k.getCloseTime() != null
                    ? k.getCloseTime() : DateTimeUtil.nowUtc();
            String aid = PriceAnomalyDetectionJob.buildDeterministicAlertId(
                    k.getSymbol(), AlertType.VOLATILITY_ANOMALY, "cep-vol-1k", triggerTime);
            return AlertRecord.builder()
                    .alertId(aid)
                    .alertType(AlertType.VOLATILITY_ANOMALY)
                    .symbol(k.getSymbol())
                    .severity(amplitude >= 5.0 ? AlertSeverity.CRITICAL : AlertSeverity.HIGH)
                    .triggerTime(triggerTime)
                    .currentPrice(k.getClose())
                    .changePercent(BigDecimal.valueOf(amplitude).setScale(2, RoundingMode.HALF_UP))
                    .message(String.format("[CEP-Volatility] %s 单K线振幅 %.2f%%",
                            k.getSymbol(), amplitude))
                    .metadata(metadata)
                    .isRead(false)
                    .createdAt(triggerTime)
                    .build();
        };
    }

    private static double amplitudePct(KlineData k, int scale) {
        return k.getHigh().subtract(k.getLow())
                .divide(k.getOpen(), scale, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100)).doubleValue();
    }

    public static Pattern<KlineData, ?> buildVolumePattern() {
        return Pattern.<KlineData>begin("prev")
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
    }

    public static PatternSelectFunction<KlineData, AlertRecord> buildVolumeSelectFunction(double volumeMultiplier) {
        return pattern -> {
            KlineData prev = pattern.get("prev").get(0);
            KlineData current = pattern.get("current").get(0);

            if (prev.getVolume().compareTo(BigDecimal.ZERO) == 0) return null;

            double ratio = current.getVolume()
                    .divide(prev.getVolume(), 4, RoundingMode.HALF_UP).doubleValue();
            if (ratio < volumeMultiplier) return null;

            Map<String, Object> metadata = new HashMap<>();
            metadata.put("pattern", "volume_breakout");
            metadata.put("prevVolume", prev.getVolume());
            metadata.put("currentVolume", current.getVolume());
            metadata.put("ratio", ratio);

            java.time.LocalDateTime triggerTime = current.getCloseTime() != null
                    ? current.getCloseTime() : DateTimeUtil.nowUtc();
            String aid = PriceAnomalyDetectionJob.buildDeterministicAlertId(
                    current.getSymbol(), AlertType.VOLUME_ANOMALY, "cep-vol-breakout", triggerTime);
            return AlertRecord.builder()
                    .alertId(aid)
                    .alertType(AlertType.VOLUME_ANOMALY)
                    .symbol(current.getSymbol())
                    .severity(ratio >= 5.0 ? AlertSeverity.CRITICAL : AlertSeverity.HIGH)
                    .triggerTime(triggerTime)
                    .currentPrice(current.getClose())
                    .changePercent(BigDecimal.valueOf(ratio).setScale(2, RoundingMode.HALF_UP))
                    .message(String.format("[CEP-Volume] %s 成交量突增 %.1f 倍",
                            current.getSymbol(), ratio))
                    .metadata(metadata)
                    .isRead(false)
                    .createdAt(triggerTime)
                    .build();
        };
    }
}
