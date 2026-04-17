package com.crypto.api.service.support;

import com.crypto.common.analytics.TechnicalFeatureSnapshotCalculator;

import java.math.BigDecimal;
import java.util.List;

/**
 * 技术特征计算工具（RSI/MACD/趋势）。
 */
public final class TechnicalFeatureCalculator {

    private TechnicalFeatureCalculator() {
    }

    public static BigDecimal calculateRsi(List<BigDecimal> closes, int period) {
        return TechnicalFeatureSnapshotCalculator.calculateRsi(closes, period);
    }

    public static BigDecimal calculateMacd(List<BigDecimal> closes, int fastPeriod, int slowPeriod) {
        return TechnicalFeatureSnapshotCalculator.calculateMacd(closes, fastPeriod, slowPeriod);
    }

    public static String detectTrend(List<BigDecimal> closes, int emaPeriod, BigDecimal upperRatio, BigDecimal lowerRatio) {
        return TechnicalFeatureSnapshotCalculator.detectTrend(closes, emaPeriod, upperRatio, lowerRatio);
    }

    public static BigDecimal calculateEma(List<BigDecimal> values, int period) {
        return TechnicalFeatureSnapshotCalculator.calculateEma(values, period);
    }
}
