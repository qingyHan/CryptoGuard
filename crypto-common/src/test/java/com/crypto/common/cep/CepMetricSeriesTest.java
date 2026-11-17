package com.crypto.common.cep;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static com.crypto.common.cep.CepMetricObservation.Status.*;
import static com.crypto.common.cep.CepRuleDefinition.ConditionType.*;
import static com.crypto.common.cep.CepRuleDefinition.Operator.*;
import static org.junit.jupiter.api.Assertions.*;

class CepMetricSeriesTest {
    @Test
    void fiveMinuteReturnUsesFirstOpenAndLastCloseWithNoFutureBars() {
        List<CepMetricSeries.Bar> bars = new ArrayList<>();
        for (int i = 0; i < 5; i++) bars.add(bar(i, "100", "100.4", "10"));
        bars.set(4, bar(4, "101.6", "102", "10"));
        bars.add(bar(5, "102", "1", "10"));
        CepMetricSeries series = new CepMetricSeries(bars, 1);
        var condition = condition(PRICE_SPIKE, "1", 5);
        assertEquals(INSUFFICIENT_HISTORY, series.observe(3, condition).getStatus());
        var observation = series.observe(4, condition);
        assertTrue(observation.matches(condition));
        assertEquals(0, observation.getStartTimeMs());
        assertEquals(300_000, observation.getEndTimeMs());
        assertFalse(series.observe(5, condition).matches(condition));
    }

    @Test
    void volumeComparesAdjacentNonOverlappingEqualWindows() {
        List<CepMetricSeries.Bar> bars = new ArrayList<>();
        for (int i = 0; i < 10; i++) bars.add(bar(i, "100", "100", i < 5 ? "10" : "20"));
        CepMetricSeries series = new CepMetricSeries(bars, 1);
        var condition = new CepRuleDefinition.Condition(VOLUME_ANOMALY, GREATER_THAN_OR_EQUAL, new BigDecimal("2"), 5);
        assertEquals(INSUFFICIENT_HISTORY, series.observe(8, condition).getStatus());
        var observation = series.observe(9, condition);
        assertTrue(observation.matches(condition));
        assertEquals(new BigDecimal("100"), observation.getNumerator());
        assertEquals(new BigDecimal("50"), observation.getDenominator());
    }

    @Test
    void precisionIsPreservedForPricesAndRepeatingRatios() {
        CepMetricSeries series = new CepMetricSeries(List.of(
                bar(0, "100", "100.000000000000000002", "3"),
                bar(1, "100", "100", "1")), 1);
        var price = condition(PRICE_ABOVE, "100.000000000000000001", null);
        assertTrue(series.observe(0, price).matches(price));
        var ratio = condition(VOLUME_ANOMALY, "0.333333333333333333", 1);
        assertTrue(series.observe(1, ratio).matches(ratio));
        assertFalse(series.observe(1, ratio).matches(condition(VOLUME_ANOMALY, "0.333333333333333334", 1)));
    }

    @Test
    void gapsUnalignedBarsInvalidValuesAndZeroBaselinesRemainUnknown() {
        var condition = condition(VOLUME_ANOMALY, "2", 1);
        assertEquals(GAP, new CepMetricSeries(List.of(bar(0, "100", "100", "1"), bar(2, "100", "100", "3")), 1)
                .observe(1, condition).getStatus());
        assertEquals(GAP, new CepMetricSeries(List.of(bar(0, "100", "100", "1"), bar(5, "100", "100", "3")), 1)
                .observe(1, condition(VOLUME_ANOMALY, "2", 5)).getStatus());
        assertEquals(ZERO_BASELINE, new CepMetricSeries(List.of(bar(0, "100", "100", "0"), bar(1, "100", "100", "3")), 1)
                .observe(1, condition).getStatus());
        assertEquals(INVALID_VALUE, new CepMetricSeries(List.of(bar(0, "100", "100", "-1"), bar(1, "100", "100", "3")), 1)
                .observe(1, condition).getStatus());
        var unaligned = new CepMetricSeries.Bar(1, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        assertEquals(GAP, new CepMetricSeries(List.of(unaligned), 1).observe(0, condition(PRICE_ABOVE, "0", null)).getStatus());
        var badPrice = new CepMetricSeries.Bar(0, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        var unknown = new CepMetricSeries(List.of(badPrice), 1).observe(0, condition(PRICE_SPIKE, "0", 1));
        assertEquals(INVALID_VALUE, unknown.getStatus());
        assertFalse(unknown.matches(condition(PRICE_SPIKE, "0", 1)));
        assertEquals(INVALID_VALUE, new CepMetricSeries(List.of(bar(0, "100", "101", "-1")), 1)
                .observe(0, condition(PRICE_ABOVE, "100", null)).getStatus());
    }

    @Test
    void rangeUsesWholeWindowExtremesAndDropUsesPositiveMagnitude() {
        var series = new CepMetricSeries(List.of(bar(0, "100", "110", "1"), bar(1, "110", "90", "1")), 1);
        assertTrue(series.observe(1, condition(VOLATILITY_ANOMALY, "19", 2)).matches(condition(VOLATILITY_ANOMALY, "19", 2)));
        assertTrue(series.observe(1, condition(PRICE_DROP, "9", 2)).matches(condition(PRICE_DROP, "9", 2)));
        assertFalse(series.observe(1, condition(PRICE_SPIKE, "0", 2)).matches(condition(PRICE_SPIKE, "0", 2)));
    }

    @Test
    void orderingAndWindowCadenceAreExplicitPreconditions() {
        assertThrows(IllegalArgumentException.class, () -> new CepMetricSeries(List.of(bar(1, "1", "1", "1"), bar(0, "1", "1", "1")), 1));
        assertThrows(IllegalArgumentException.class, () -> new CepMetricSeries(List.of(bar(0, "1", "1", "1"), bar(0, "1", "1", "1")), 1));
        var series = new CepMetricSeries(List.of(bar(0, "1", "1", "1")), 5);
        assertThrows(IllegalArgumentException.class, () -> series.observe(0, condition(PRICE_SPIKE, "1", 1)));
    }

    private static CepRuleDefinition.Condition condition(CepRuleDefinition.ConditionType type, String value, Integer window) {
        return new CepRuleDefinition.Condition(type, GREATER_THAN, new BigDecimal(value), window);
    }

    private static CepMetricSeries.Bar bar(int minute, String open, String close, String volume) {
        BigDecimal start = new BigDecimal(open);
        BigDecimal end = new BigDecimal(close);
        return new CepMetricSeries.Bar(minute * 60_000L, start, start.max(end), start.min(end), end, new BigDecimal(volume));
    }
}
