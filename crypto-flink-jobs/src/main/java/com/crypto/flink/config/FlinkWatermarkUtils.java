package com.crypto.flink.config;

import org.apache.flink.api.common.eventtime.SerializableTimestampAssigner;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;

import java.time.Duration;

/**
 * [M-F5] 统一的 watermark 策略工厂，避免各作业散落不同的 OOO 容忍 / idleness 配置：
 * - DwdEtlJob idleness=1min、KlineAggregationJob 30s、FeatureSnapshotJob 30s、Arbitrage 2min
 * 导致跨 Job 窗口在上游 idle 时表现不一致。
 * <p>
 * 使用方式：
 * <pre>{@code
 *   WatermarkStrategy<KlineData> ws = FlinkWatermarkUtils.standardStrategy(
 *           Duration.ofSeconds(5),
 *           Duration.ofMinutes(1),
 *           (kline, ts) -> DateTimeUtil.utcDateTimeToTimestamp(kline.getCloseTime()));
 * }</pre>
 */
public final class FlinkWatermarkUtils {

    /** 项目级默认 idleness：60s。可通过 -Dflink.watermark.idlenessMs 覆盖。 */
    public static final Duration DEFAULT_IDLENESS =
            Duration.ofMillis(Long.getLong("flink.watermark.idlenessMs", 60_000L));

    /** 项目级默认 OOO 容忍：5s。 */
    public static final Duration DEFAULT_OOO = Duration.ofSeconds(5);

    private FlinkWatermarkUtils() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** 使用项目默认值的策略。 */
    public static <T> WatermarkStrategy<T> standardStrategy(SerializableTimestampAssigner<T> assigner) {
        return standardStrategy(DEFAULT_OOO, DEFAULT_IDLENESS, assigner);
    }

    public static <T> WatermarkStrategy<T> standardStrategy(Duration ooo,
                                                            Duration idleness,
                                                            SerializableTimestampAssigner<T> assigner) {
        WatermarkStrategy<T> ws = WatermarkStrategy.<T>forBoundedOutOfOrderness(ooo)
                .withTimestampAssigner(assigner);
        if (idleness != null && !idleness.isZero() && !idleness.isNegative()) {
            ws = ws.withIdleness(idleness);
        }
        return ws;
    }
}
