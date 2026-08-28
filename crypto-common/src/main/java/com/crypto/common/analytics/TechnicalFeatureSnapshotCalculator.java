package com.crypto.common.analytics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 面向特征快照落库场景的轻量技术指标计算器。
 *
 * <p>
 * 这里保留 API/Flink 已在线上使用的 RSI/MACD/趋势判定口径，
 * 作为 ads_feature_snapshot_1m 的共享单一事实来源，
 * 避免调度补算、历史回填和流式写入各自维护一套公式。
 * </p>
 */
public final class TechnicalFeatureSnapshotCalculator {


    private TechnicalFeatureSnapshotCalculator() {
    }

    public static BigDecimal calculateRsi(List<BigDecimal> closes, int period) {
        if (closes == null || closes.size() <= period || period <= 1) {
            return null;
        }
        List<BigDecimal> safeCloses = normalizePositive(closes);
        if (safeCloses.size() <= period) {
            return null;
        }

        BigDecimal periodValue = BigDecimal.valueOf(period);
        BigDecimal periodMinusOne = BigDecimal.valueOf(period - 1L);
        BigDecimal gain = BigDecimal.ZERO;
        BigDecimal loss = BigDecimal.ZERO;
        for (int i = 1; i <= period; i++) {
            BigDecimal current = safeCloses.get(i);
            BigDecimal previous = safeCloses.get(i - 1);
            BigDecimal delta = current.subtract(previous);
            if (delta.compareTo(BigDecimal.ZERO) > 0) {
                gain = gain.add(delta);
            } else {
                loss = loss.add(delta.abs());
            }
        }

        BigDecimal avgGain = gain.divide(periodValue, 12, RoundingMode.HALF_UP);
        BigDecimal avgLoss = loss.divide(periodValue, 12, RoundingMode.HALF_UP);
        for (int i = period + 1; i < safeCloses.size(); i++) {
            BigDecimal delta = safeCloses.get(i).subtract(safeCloses.get(i - 1));
            BigDecimal currentGain = delta.signum() > 0 ? delta : BigDecimal.ZERO;
            BigDecimal currentLoss = delta.signum() < 0 ? delta.abs() : BigDecimal.ZERO;
            avgGain = avgGain.multiply(periodMinusOne)
                    .add(currentGain)
                    .divide(periodValue, 12, RoundingMode.HALF_UP);
            avgLoss = avgLoss.multiply(periodMinusOne)
                    .add(currentLoss)
                    .divide(periodValue, 12, RoundingMode.HALF_UP);
        }
        if (avgGain.signum() == 0 && avgLoss.signum() == 0) {
            return new BigDecimal("50.0000");
        }
        if (avgLoss.compareTo(BigDecimal.ZERO) == 0) {
            return new BigDecimal("100.0000");
        }
        BigDecimal rs = avgGain.divide(avgLoss, 12, RoundingMode.HALF_UP);
        BigDecimal rsi = BigDecimal.valueOf(100)
                .subtract(BigDecimal.valueOf(100)
                        .divide(BigDecimal.ONE.add(rs), 12, RoundingMode.HALF_UP));
        return rsi.setScale(4, RoundingMode.HALF_UP);
    }

    public static BigDecimal calculateMacd(List<BigDecimal> closes, int fastPeriod, int slowPeriod) {
        if (closes == null || closes.size() < slowPeriod || fastPeriod <= 1 || slowPeriod <= fastPeriod) {
            return null;
        }
        List<BigDecimal> safeCloses = normalizePositive(closes);
        if (safeCloses.size() < slowPeriod) {
            return null;
        }
        BigDecimal fast = calculateEma(safeCloses, fastPeriod);
        BigDecimal slow = calculateEma(safeCloses, slowPeriod);
        if (fast == null || slow == null) {
            return null;
        }
        return fast.subtract(slow).setScale(6, RoundingMode.HALF_UP);
    }

    /** MACD 相对最新收盘价，避免不同价格量级直接比较。 */
    public static BigDecimal calculateMacdRatio(List<BigDecimal> closes, int fastPeriod, int slowPeriod) {
        BigDecimal macd = calculateMacd(closes, fastPeriod, slowPeriod);
        if (macd == null || closes == null || closes.isEmpty()) {
            return null;
        }
        BigDecimal latest = closes.get(closes.size() - 1);
        if (latest == null || latest.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return macd.divide(latest, 12, RoundingMode.HALF_UP);
    }

    /** 最近 N 个对数收益率的总体标准差（ddof=0）。 */
    public static BigDecimal calculateRealizedVolatility(List<BigDecimal> closes, int period) {
        if (closes == null || period <= 1) {
            return null;
        }
        List<BigDecimal> safe = normalizePositive(closes);
        if (safe.size() < period + 1) {
            return null;
        }
        int start = safe.size() - period - 1;
        double[] returns = new double[period];
        for (int i = 0; i < period; i++) {
            double previous = safe.get(start + i).doubleValue();
            double current = safe.get(start + i + 1).doubleValue();
            double value = Math.log(current / previous);
            if (!Double.isFinite(value)) {
                return null;
            }
            returns[i] = value;
        }
        double mean = 0.0d;
        for (double value : returns) {
            mean += value;
        }
        mean /= period;
        double variance = 0.0d;
        for (double value : returns) {
            double delta = value - mean;
            variance += delta * delta;
        }
        double result = Math.sqrt(variance / period);
        if (!Double.isFinite(result)) {
            return null;
        }
        return BigDecimal.valueOf(result).setScale(12, RoundingMode.HALF_UP);
    }

    public static String detectTrend(List<BigDecimal> closes, int emaPeriod,
            BigDecimal upperRatio, BigDecimal lowerRatio) {
        if (closes == null || closes.size() < emaPeriod || upperRatio == null || lowerRatio == null) {
            return "FLAT";
        }
        List<BigDecimal> safeCloses = normalizePositive(closes);
        if (safeCloses.size() < emaPeriod) {
            return "FLAT";
        }

        BigDecimal ema = calculateEma(safeCloses, emaPeriod);
        BigDecimal latest = safeCloses.get(safeCloses.size() - 1);
        if (ema == null || latest == null || ema.compareTo(BigDecimal.ZERO) <= 0) {
            return "FLAT";
        }

        BigDecimal upper = ema.multiply(upperRatio);
        BigDecimal lower = ema.multiply(lowerRatio);
        if (latest.compareTo(upper) > 0) {
            return "UP";
        }
        if (latest.compareTo(lower) < 0) {
            return "DOWN";
        }
        return "FLAT";
    }

    public static BigDecimal calculateEma(List<BigDecimal> values, int period) {
        if (values == null || values.size() < period || period <= 1) {
            return null;
        }
        List<BigDecimal> safeValues = normalizePositive(values);
        if (safeValues.size() < period) {
            return null;
        }
        BigDecimal multiplier = BigDecimal.valueOf(2.0 / (period + 1.0));
        BigDecimal ema = safeValues.get(0);
        for (int i = 1; i < safeValues.size(); i++) {
            BigDecimal value = safeValues.get(i);
            ema = value.multiply(multiplier).add(ema.multiply(BigDecimal.ONE.subtract(multiplier)));
        }
        return ema.setScale(8, RoundingMode.HALF_UP);
    }

    private static List<BigDecimal> normalizePositive(List<BigDecimal> values) {
        List<BigDecimal> result = new ArrayList<>();
        if (values == null) {
            return result;
        }
        for (BigDecimal value : values) {
            if (value != null && value.compareTo(BigDecimal.ZERO) > 0) {
                result.add(value);
            }
        }
        return result;
    }
}
