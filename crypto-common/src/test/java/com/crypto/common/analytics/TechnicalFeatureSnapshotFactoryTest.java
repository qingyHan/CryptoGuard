package com.crypto.common.analytics;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TechnicalFeatureSnapshotFactoryTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 4, 16, 10, 0);
    private static final LocalDateTime READY_AT = START.plusDays(1);

    @Test
    void kafkaAndStoredClosePrecisionProduceTheSameExclusiveWindowIdentity() {
        List<KlineData> bars = bars(120, "1m", 1);
        var stored = build(bars, "1m", 120);
        bars.forEach(bar -> bar.setCloseTime(bar.getCloseTime().plusNanos(999_000_000)));
        var streamed = build(bars, "1m", 120);
        assertEquals(START.plusMinutes(120), streamed.closedAt());
        assertEquals(stored.featureSetHash(), streamed.featureSetHash());
        assertEquals(stored.sourceRevisions(), streamed.sourceRevisions());
    }

    @Test
    void correctingAnOlderInputIsVisibleEvenWhenTheLargestRevisionDoesNotChange() {
        List<KlineData> bars = bars(120, "1m", 1);
        var first = build(bars, "1m", 120);
        bars.getFirst().setSourceVersion(2L);
        var revised = build(bars, "1m", 120);
        assertEquals(first.sourceRevisions().getFirst(), revised.sourceRevisions().getFirst());
        assertNotEquals(first.sourceRevisions(), revised.sourceRevisions());
        assertEquals(2L, revised.sourceRevisions().getLast());
    }

    @ParameterizedTest
    @ValueSource(ints = {30, 40, 120, 240})
    void theModelSpecAlwaysUsesTheLatest120Bars(int configured) {
        List<KlineData> bars = bars(240, "1m", 1);
        var expected = build(bars, "1m", 120);
        var actual = build(bars, "1m", configured);
        assertEquals(120, TechnicalFeatureSnapshotFactory.lookbackBars("1m", configured));
        assertEquals(120, actual.lookbackBars());
        assertEquals(START.plusMinutes(120), actual.sourceWindowStart());
        assertEquals(expected.featureSetHash(), actual.featureSetHash());
        assertEquals(expected.rsi(), actual.rsi());
        assertEquals(expected.macdRatio(), actual.macdRatio());
    }

    @Test
    void measuredZeroAndNeutralIndicatorsRemainMeasured() {
        List<KlineData> bars = bars(120, "1m", 1);
        for (KlineData bar : bars) {
            bar.setOpen(BigDecimal.valueOf(100));
            bar.setHigh(BigDecimal.valueOf(100));
            bar.setLow(BigDecimal.valueOf(100));
            bar.setClose(BigDecimal.valueOf(100));
            bar.setVolume(BigDecimal.ZERO);
        }
        var actual = build(bars, "1m", 120);
        assertEquals(0, actual.vol().signum());
        assertEquals(new BigDecimal("50.0000"), actual.rsi());
        assertEquals(0, actual.macd().signum());
        assertEquals(0, actual.realizedVolatility20().signum());
        assertEquals(TechnicalFeatureSnapshot.Trend.FLAT, actual.trend());
    }

    @Test
    void formattingAndRepeatedCalculationDoNotInventNewFeatureValues() {
        List<KlineData> bars = bars(120, "1m", 1);
        var first = build(bars, "1m", 120);
        KlineData last = bars.getLast();
        last.setVolume(last.getVolume().setScale(12));
        last.setSourceVersion(last.getSourceVersion() + 1);
        var repeated = TechnicalFeatureSnapshotFactory.build(bars, "1m", 120,
                "technical-1m", READY_AT.plusMinutes(1)).snapshot().orElseThrow();
        assertEquals(first.featureSetHash(), repeated.featureSetHash());
        assertTrue(repeated.sourceRevisions().getFirst() > first.sourceRevisions().getFirst());
        assertNotEquals(TechnicalFeatureSnapshotFactory.publicationId(first),
                TechnicalFeatureSnapshotFactory.publicationId(repeated));
        assertNotEquals(first.availableAt(), repeated.availableAt());
    }

    @Test
    void publicationIdentityIgnoresRecalculationTimeForTheSameInputFacts() {
        List<KlineData> bars = bars(120, "1m", 1);
        var original = build(bars, "1m", 120);
        var duplicate = TechnicalFeatureSnapshotFactory.build(bars, "1m", 120,
                "technical-1m", READY_AT.plusMinutes(1)).snapshot().orElseThrow();
        assertEquals(TechnicalFeatureSnapshotFactory.publicationId(original),
                TechnicalFeatureSnapshotFactory.publicationId(duplicate));
    }

    @Test
    void aRecentGapIsNotFilledButAnOlderGapOutsideTheInputWindowDoesNotBlock() {
        List<KlineData> recentGap = bars(240, "1m", 1);
        recentGap.remove(230);
        assertEquals(TechnicalFeatureSnapshotFactory.Outcome.DISCONTINUOUS_HISTORY,
                outcome(recentGap, READY_AT));
        List<KlineData> oldGap = bars(240, "1m", 1);
        oldGap.remove(2);
        assertEquals(120, build(oldGap, "1m", 120).lookbackBars());
    }

    @Test
    void missingMeasurementsAndSourceIdentityAreNotDefaulted() {
        List<KlineData> bars = bars(120, "1m", 1);
        KlineData last = bars.getLast();
        last.setVolume(null);
        assertEquals(TechnicalFeatureSnapshotFactory.Outcome.INVALID_INPUT, outcome(bars, READY_AT));
        last.setVolume(BigDecimal.ONE.negate());
        assertEquals(TechnicalFeatureSnapshotFactory.Outcome.INVALID_INPUT, outcome(bars, READY_AT));
        last.setVolume(BigDecimal.ZERO);
        last.setSourceVersion(null);
        assertEquals(TechnicalFeatureSnapshotFactory.Outcome.INVALID_INPUT, outcome(bars, READY_AT));
    }

    @Test
    void aFutureCloseCannotBecomeAvailableEarly() {
        List<KlineData> bars = bars(120, "1m", 1);
        assertEquals(TechnicalFeatureSnapshotFactory.Outcome.FUTURE_CLOSE,
                outcome(bars, bars.getLast().getCloseTime().minusSeconds(1)));
    }

    @Test
    void higherTimeframesKeepTheirActualWindowAndConfigurationIdentity() {
        List<KlineData> bars = bars(35, "5m", 5);
        var shorter = build(bars, "5m", 30);
        var longer = build(bars, "5m", 120);
        assertEquals(30, shorter.lookbackBars());
        assertEquals(35, longer.lookbackBars());
        assertNotEquals(shorter.featureVersion(), longer.featureVersion());
        assertNotEquals(shorter.featureSpecDigest(), longer.featureSpecDigest());
        assertNotEquals(shorter.featureSetHash(), longer.featureSetHash());
    }

    private static TechnicalFeatureSnapshot build(List<KlineData> bars, String timeframe, int configured) {
        var result = TechnicalFeatureSnapshotFactory.build(bars, timeframe, configured, "technical-1m", READY_AT);
        assertEquals(TechnicalFeatureSnapshotFactory.Outcome.READY, result.outcome());
        return result.snapshot().orElseThrow();
    }

    private static TechnicalFeatureSnapshotFactory.Outcome outcome(List<KlineData> bars, LocalDateTime at) {
        var result = TechnicalFeatureSnapshotFactory.build(bars, "1m", 120, "technical-1m", at);
        assertTrue(result.snapshot().isEmpty());
        return result.outcome();
    }

    private static List<KlineData> bars(int count, String timeframe, int minutes) {
        List<KlineData> result = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            LocalDateTime open = START.plusMinutes((long) index * minutes);
            BigDecimal price = BigDecimal.valueOf(100L + index);
            result.add(KlineData.builder().symbol("BTC-USDT").interval(timeframe)
                    .openTime(open).closeTime(open.plusMinutes(minutes).minusSeconds(1))
                    .open(price).high(price.add(BigDecimal.ONE)).low(price.subtract(BigDecimal.ONE))
                    .close(price).volume(BigDecimal.ONE).quoteVolume(price).trades(1)
                    .sourceVersion((long) index + 1)
                    .sourceRevisions("1m".equals(timeframe) ? null
                            : java.util.Map.of(DateTimeUtil.utcDateTimeToTimestamp(open), (long) index + 1))
                    .build());
        }
        return result;
    }
}
