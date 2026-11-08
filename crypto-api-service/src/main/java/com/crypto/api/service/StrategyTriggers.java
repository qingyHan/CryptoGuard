package com.crypto.api.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;

/**
 * 策略触发的判定函数，监控引擎（{@link StrategyMonitorService}）与策略预览（{@link StrategyPreviewService}，FR-42）共用：
 * 预览回放用的就是引擎实际的判定与冷却，不是另一套近似。
 */
public final class StrategyTriggers {

    /** 同一策略、同一交易对触发后的冷却期。 */
    public static final Duration COOLDOWN = Duration.ofMinutes(5);
    /** 引擎一次最多读取的 1m K 线数（成交量基准窗口因此最多约 16 小时）。 */
    static final int MAX_MINUTE_BARS = 1000;

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private StrategyTriggers() {
    }

    /** 相对 {@code earlier} 的涨跌幅（百分比）；{@code earlier} 不为正时无法计算，为 null。 */
    public static BigDecimal changePercent(BigDecimal current, BigDecimal earlier) {
        if (current == null || earlier == null || earlier.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return current.subtract(earlier).divide(earlier, 6, RoundingMode.HALF_UP).multiply(HUNDRED);
    }

    public static boolean priceSpikes(BigDecimal changePercent, double threshold) {
        return changePercent != null && changePercent.doubleValue() >= threshold;
    }

    public static boolean priceDrops(BigDecimal changePercent, double threshold) {
        return changePercent != null && changePercent.doubleValue() <= -threshold;
    }

    /** 成交量基准窗口的 K 线根数（不含最近一根）。 */
    public static int volumeBaselineBars(int baseWindowHours) {
        return Math.min(MAX_MINUTE_BARS, Math.max(3, baseWindowHours * 60 + 1)) - 1;
    }

    /** 最近一根成交量相对基准均值的倍数；基准为空或均值不为正时为 null。 */
    public static BigDecimal volumeRatio(BigDecimal latest, List<BigDecimal> baseline) {
        if (latest == null || baseline == null || baseline.isEmpty()) {
            return null;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal value : baseline) {
            sum = sum.add(value);
        }
        BigDecimal average = sum.divide(BigDecimal.valueOf(baseline.size()), 8, RoundingMode.HALF_UP);
        if (average.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return latest.divide(average, 6, RoundingMode.HALF_UP);
    }

    public static boolean volumeAnomalous(BigDecimal ratio, double multiplier) {
        return ratio != null && ratio.doubleValue() >= multiplier;
    }

    public static boolean whaleTrade(BigDecimal quoteAmount, BigDecimal minAmount) {
        return quoteAmount != null && quoteAmount.compareTo(minAmount) >= 0;
    }
}
