package com.crypto.common.analytics;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TechnicalFeatureSnapshotCalculatorTest {

    @Test
    void flatSeriesRsiShouldBeNeutral() {
        List<BigDecimal> closes = java.util.Collections.nCopies(20, new BigDecimal("100"));

        assertEquals(
                new BigDecimal("50.0000"),
                TechnicalFeatureSnapshotCalculator.calculateRsi(closes, 14));
    }

    @Test
    void increasingSeriesShouldYieldUpTrendAndPositiveMacd() {
        List<BigDecimal> closes = series(100, 140, 1.0);

        BigDecimal rsi = TechnicalFeatureSnapshotCalculator.calculateRsi(closes, 14);
        BigDecimal macd = TechnicalFeatureSnapshotCalculator.calculateMacd(closes, 12, 26);
        String trend = TechnicalFeatureSnapshotCalculator.detectTrend(
                closes, 20, new BigDecimal("1.0010"), new BigDecimal("0.9990"));

        assertNotNull(rsi);
        assertNotNull(macd);
        assertTrue(rsi.doubleValue() > 50.0);
        assertTrue(macd.doubleValue() > 0.0);
        assertEquals("UP", trend);
    }

    @Test
    void decreasingSeriesShouldYieldDownTrendAndNegativeMacd() {
        List<BigDecimal> closes = series(140, 100, -1.0);

        BigDecimal rsi = TechnicalFeatureSnapshotCalculator.calculateRsi(closes, 14);
        BigDecimal macd = TechnicalFeatureSnapshotCalculator.calculateMacd(closes, 12, 26);
        String trend = TechnicalFeatureSnapshotCalculator.detectTrend(
                closes, 20, new BigDecimal("1.0010"), new BigDecimal("0.9990"));

        assertNotNull(rsi);
        assertNotNull(macd);
        assertTrue(rsi.doubleValue() < 50.0);
        assertTrue(macd.doubleValue() < 0.0);
        assertEquals("DOWN", trend);
    }

    @Test
    void derivedModelFeaturesUseStableDefinitions() {
        List<BigDecimal> closes = series(100, 140, 1.0);

        BigDecimal macd = TechnicalFeatureSnapshotCalculator.calculateMacd(closes, 12, 26);
        BigDecimal ratio = TechnicalFeatureSnapshotCalculator.calculateMacdRatio(closes, 12, 26);
        BigDecimal volatility = TechnicalFeatureSnapshotCalculator.calculateRealizedVolatility(closes, 20);

        assertNotNull(macd);
        assertNotNull(ratio);
        assertNotNull(volatility);
        assertEquals(macd.divide(closes.getLast(), 12, java.math.RoundingMode.HALF_UP), ratio);
        assertTrue(volatility.doubleValue() >= 0.0d);
        assertEquals(BigDecimal.ZERO.setScale(12),
                TechnicalFeatureSnapshotCalculator.calculateRealizedVolatility(
                        java.util.Collections.nCopies(25, new BigDecimal("100")), 20));
    }

    private List<BigDecimal> series(double start, double end, double step) {
        List<BigDecimal> values = new ArrayList<>();
        double current = start;
        if (step > 0) {
            while (current <= end) {
                values.add(BigDecimal.valueOf(current));
                current += step;
            }
        } else {
            while (current >= end) {
                values.add(BigDecimal.valueOf(current));
                current += step;
            }
        }
        return values;
    }
}
