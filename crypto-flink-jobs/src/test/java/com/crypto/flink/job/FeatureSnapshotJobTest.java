package com.crypto.flink.job;

import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import com.crypto.common.entity.KlineData;
import com.crypto.flink.model.FeatureSnapshot;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FeatureSnapshotJobTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 4, 16, 10, 0);
    private static final Clock READY = Clock.fixed(START.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);

    @ParameterizedTest
    @ValueSource(ints = {30, 40, 120, 240})
    void realMapStateUsesExactly120ModelBarsRegardlessOfConfiguredRetention(int configured) throws Exception {
        try (var harness = harness(configured, READY)) {
            harness.open();
            for (int index = 0; index < 122; index++) send(harness, bar(index));
            assertEquals(3, harness.extractOutputValues().size());
            FeatureSnapshot snapshot = harness.extractOutputValues().getLast();
            assertEquals("BTC-USDT", snapshot.getStdSymbol());
            assertEquals("1m", snapshot.getTimeframe());
            assertEquals(START.plusMinutes(121), snapshot.getTs());
            assertEquals(START.plusMinutes(2), snapshot.getSourceWindowStart());
            assertEquals(START.plusMinutes(122), snapshot.getClosedAt());
            assertEquals(snapshot.getClosedAt(), snapshot.getSourceWindowEnd());
            assertEquals(120, snapshot.getLookbackBars());
            assertEquals(120, snapshot.getSourceRevisions().size());
            assertEquals(122L, snapshot.getSourceRevisions().getFirst());
            assertEquals(new BigDecimal("88.12345679"), snapshot.getVol());
            assertTrue(snapshot.getRsi().compareTo(new BigDecimal("50")) > 0);
            assertTrue(snapshot.getMacd().signum() > 0);
            assertNotNull(snapshot.getMacdRatio());
            assertNotNull(snapshot.getRealizedVolatility20());
            assertEquals("UP", snapshot.getTrend());
            assertEquals(TechnicalFeatureSnapshotFactory.MODEL_FEATURE_SPEC_DIGEST, snapshot.getFeatureSpecDigest());
            assertEquals(64, snapshot.getFeatureSetHash().length());
        }
    }

    @Test
    void aGapDoesNotBecomeContinuousUntil120NewConsecutiveCandlesExist() throws Exception {
        try (var harness = harness(40, READY)) {
            harness.open();
            for (int index = 0; index < 140; index++) {
                if (index != 20) send(harness, bar(index));
            }
            assertTrue(harness.extractOutputValues().isEmpty());
            send(harness, bar(140));
            assertEquals(1, harness.extractOutputValues().size());
            assertEquals(START.plusMinutes(21), harness.extractOutputValues().getFirst().getSourceWindowStart());
        }
    }

    @Test
    void olderRevisionsAndNewWriteTimesCannotUndoAConfirmedCorrection() throws Exception {
        try (var harness = harness(40, READY)) {
            harness.open();
            for (int index = 0; index < 120; index++) send(harness, bar(index));
            KlineData corrected = bar(0).toBuilder().sourceVersion(500L)
                    .open(new BigDecimal("101")).high(new BigDecimal("102")).low(new BigDecimal("100"))
                    .close(new BigDecimal("101")).insertTime(START.minusDays(1)).build();
            send(harness, corrected);
            assertEquals(2, harness.extractOutputValues().size());
            assertEquals(500L, harness.extractOutputValues().getLast().getSourceRevisions().getLast());
            send(harness, bar(0).toBuilder().insertTime(START.plusYears(1)).build());
            send(harness, corrected.toBuilder().insertTime(START.plusYears(2)).build());
            assertEquals(2, harness.extractOutputValues().size());
        }
    }

    @Test
    void missingNegativeAndUnversionedValuesAreRejectedButMeasuredZeroIsPublished() throws Exception {
        try (var harness = harness(120, READY)) {
            harness.open();
            for (int index = 0; index < 119; index++) send(harness, bar(index));
            assertThrows(IllegalArgumentException.class, () -> send(harness, bar(119).toBuilder().volume(null).build()));
            assertThrows(IllegalArgumentException.class, () -> send(harness, bar(119).toBuilder().volume(BigDecimal.ONE.negate()).build()));
            assertThrows(IllegalArgumentException.class, () -> send(harness, bar(119).toBuilder().sourceVersion(null).build()));
            assertTrue(harness.extractOutputValues().isEmpty());
            send(harness, bar(119).toBuilder().volume(BigDecimal.ZERO).build());
            assertEquals(0, harness.extractOutputValues().getFirst().getVol().signum());
        }
    }

    @Test
    void conflictingMeasurementsAtOneRevisionFailInsteadOfSelectingArrivalOrder() throws Exception {
        try (var harness = harness(120, READY)) {
            harness.open();
            send(harness, bar(0));
            assertThrows(IllegalStateException.class,
                    () -> send(harness, bar(0).toBuilder().volume(new BigDecimal("99")).build()));
            assertTrue(harness.extractOutputValues().isEmpty());
        }
    }

    @Test
    void notYetClosedInputDoesNotGetAFutureAvailabilityTimestamp() throws Exception {
        Clock early = Clock.fixed(START.plusMinutes(120).minusSeconds(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        try (var harness = harness(120, early)) {
            harness.open();
            for (int index = 0; index < 120; index++) send(harness, bar(index));
            assertTrue(harness.extractOutputValues().isEmpty());
        }
    }

    @Test
    void checkpointRestoresRealKlineStateAndItsInputVersions() throws Exception {
        org.apache.flink.runtime.checkpoint.OperatorSubtaskState snapshot;
        try (var original = harness(40, READY)) {
            original.open();
            for (int index = 0; index < 70; index++) send(original, bar(index));
            snapshot = original.snapshot(1L, 0L);
        }
        try (var restored = harness(40, READY)) {
            restored.initializeState(snapshot);
            restored.open();
            for (int index = 70; index < 120; index++) send(restored, bar(index));
            FeatureSnapshot result = restored.extractOutputValues().getFirst();
            assertEquals(120, result.getLookbackBars());
            assertEquals(1L, result.getSourceRevisions().getLast());
            assertEquals(120L, result.getSourceRevisions().getFirst());
        }
    }

    @Test
    void configurationAndEventCoordinatesAreValidatedAtTheirProductionBoundaries() {
        assertEquals(Set.of("1m"), FeatureSnapshotJob.parseTimeframes(""));
        assertEquals(Set.of("1m", "5m"), FeatureSnapshotJob.parseTimeframes("1m, 5m,1m"));
        assertThrows(IllegalArgumentException.class, () -> FeatureSnapshotJob.parseTimeframes("1m,invalid"));
        assertThrows(IllegalArgumentException.class, () -> new FeatureSnapshotJob.FeatureSnapshotProcessFunction(0, "technical-1m"));
        assertEquals("BTC-USDT|1m", FeatureSnapshotJob.snapshotKey(bar(0)));
        assertEquals(START.plusSeconds(59).toInstant(ZoneOffset.UTC).toEpochMilli(), FeatureSnapshotJob.eventTimeMillis(bar(0)));
    }

    private static KeyedOneInputStreamOperatorTestHarness<String, KlineData, FeatureSnapshot> harness(
            int lookback, Clock clock) throws Exception {
        return new KeyedOneInputStreamOperatorTestHarness<>(new KeyedProcessOperator<>(
                new FeatureSnapshotJob.FeatureSnapshotProcessFunction(lookback, "technical-1m", clock)),
                FeatureSnapshotJob::snapshotKey, Types.STRING);
    }

    private static void send(KeyedOneInputStreamOperatorTestHarness<String, KlineData, FeatureSnapshot> harness,
            KlineData bar) throws Exception {
        harness.processElement(new StreamRecord<>(bar, FeatureSnapshotJob.eventTimeMillis(bar)));
    }

    private static KlineData bar(int index) {
        BigDecimal close = BigDecimal.valueOf(100L + index);
        return KlineData.builder().symbol("BTC-USDT").interval("1m").sourceVersion((long) index + 1)
                .openTime(START.plusMinutes(index)).closeTime(START.plusMinutes(index + 1).minusSeconds(1))
                .open(close).high(close.add(BigDecimal.ONE)).low(close.subtract(BigDecimal.ONE)).close(close)
                .volume(new BigDecimal("88.123456789")).quoteVolume(new BigDecimal("1000")).trades(10).build();
    }
}
