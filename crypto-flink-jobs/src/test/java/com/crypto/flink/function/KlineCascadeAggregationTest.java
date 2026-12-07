package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

class KlineCascadeAggregationTest {

    private KlineToKlineAggregateFunction fn;

    @BeforeEach
    void setUp() {
        fn = new KlineToKlineAggregateFunction();
    }

    @Test
    void aCorrectionBelowTheLargestComponentStillIncreasesTheCompositeRevision() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 1, 10, 0);
        KlineData first = bar(start, 100L);
        KlineData last = bar(start.plusMinutes(1), 200L);
        var state = fn.add(last, fn.add(first, fn.createAccumulator()));
        assertEquals(300L, fn.getResult(state).getSourceVersion());
        KlineData correction = first.toBuilder().sourceVersion(150L).volume(new BigDecimal("2"))
                .quoteVolume(new BigDecimal("20")).insertTime(start.minusDays(1)).build();
        fn.add(correction, state);
        assertEquals(350L, fn.getResult(state).getSourceVersion());
        assertEquals(new BigDecimal("3"), state.volume);
        fn.add(first.toBuilder().insertTime(start.plusDays(1)).build(), state);
        assertEquals(350L, fn.getResult(state).getSourceVersion());
        assertEquals(new BigDecimal("3"), state.volume);
    }

    @Test
    void aConflictingMeasurementAtTheSameRevisionIsRejected() {
        KlineData first = bar(LocalDateTime.of(2026, 12, 1, 10, 0), 100L);
        var state = fn.add(first, fn.createAccumulator());
        assertThrows(IllegalStateException.class,
                () -> fn.add(first.toBuilder().volume(new BigDecimal("9")).build(), state));
        assertEquals(BigDecimal.ONE, state.volume);
    }

    private static KlineData bar(LocalDateTime start, long revision) {
        return KlineData.builder().symbol("BTC-USDT").interval("1m").sourceVersion(revision)
                .openTime(start).closeTime(start.plusMinutes(1))
                .open(BigDecimal.TEN).high(BigDecimal.TEN).low(BigDecimal.TEN).close(BigDecimal.TEN)
                .volume(BigDecimal.ONE).quoteVolume(BigDecimal.TEN).trades(1).build();
    }

    @Test
    void testCreateAccumulator_returnsEmptyAcc() {
        KlineToKlineAggregateFunction.Acc acc = fn.createAccumulator();
        assertNotNull(acc);
        assertNull(acc.symbol);
        assertEquals(BigDecimal.ZERO, acc.volume);
        assertEquals(BigDecimal.ZERO, acc.quoteVolume);
        assertEquals(0L, acc.trades);
    }

    @Test
    void testAdd_nullKlineFailsWithoutMutatingAcc() {
        KlineToKlineAggregateFunction.Acc acc = fn.createAccumulator();
        assertThrows(IllegalArgumentException.class, () -> fn.add(null, acc));
        assertNull(acc.symbol);
    }

    @Test
    void testAdd_singleKline_setsAllFields() {
        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 21, 10, 0);
        KlineData k = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("90000"))
                .high(new BigDecimal("91000"))
                .low(new BigDecimal("89500"))
                .close(new BigDecimal("90500"))
                .volume(new BigDecimal("10.5"))
                .quoteVolume(new BigDecimal("950000"))
                .trades(150)
                .openTime(baseTime)
                .closeTime(baseTime.plusMinutes(1).minusNanos(1))
                .build();

        KlineToKlineAggregateFunction.Acc acc = fn.add(k, fn.createAccumulator());
        assertEquals("BTC-USDT", acc.symbol);
        assertEquals(new BigDecimal("90000"), acc.open);
        assertEquals(new BigDecimal("91000"), acc.high);
        assertEquals(new BigDecimal("89500"), acc.low);
        assertEquals(new BigDecimal("90500"), acc.close);
        assertEquals(new BigDecimal("10.5"), acc.volume);
        assertEquals(new BigDecimal("950000"), acc.quoteVolume);
        assertEquals(150L, acc.trades);
        assertEquals(baseTime, acc.firstOpenTime);
        assertEquals(baseTime.plusMinutes(1).minusNanos(1), acc.lastCloseTime);
    }

    @Test
    void testAdd_multipleKlines_aggregatesCorrectly() {
        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 21, 10, 0);
        
        // k1: earliest
        KlineData k1 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("90000"))
                .high(new BigDecimal("90500"))
                .low(new BigDecimal("89900"))
                .close(new BigDecimal("90200"))
                .volume(new BigDecimal("2.5"))
                .quoteVolume(new BigDecimal("225000"))
                .trades(20)
                .openTime(baseTime)
                .closeTime(baseTime.plusMinutes(1).minusNanos(1))
                .build();

        // k2: middle with extreme high and low
        KlineData k2 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("90200"))
                .high(new BigDecimal("91500")) // global high
                .low(new BigDecimal("89000"))  // global low
                .close(new BigDecimal("91100"))
                .volume(new BigDecimal("3.0"))
                .quoteVolume(new BigDecimal("270000"))
                .trades(35)
                .openTime(baseTime.plusMinutes(1))
                .closeTime(baseTime.plusMinutes(2).minusNanos(1))
                .build();

        // k3: latest
        KlineData k3 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("91100"))
                .high(new BigDecimal("91200"))
                .low(new BigDecimal("90800"))
                .close(new BigDecimal("91000")) // global close
                .volume(new BigDecimal("1.5"))
                .quoteVolume(new BigDecimal("136000"))
                .trades(15)
                .openTime(baseTime.plusMinutes(2))
                .closeTime(baseTime.plusMinutes(3).minusNanos(1))
                .build();

        KlineToKlineAggregateFunction.Acc acc = fn.createAccumulator();
        acc = fn.add(k1, acc);
        acc = fn.add(k2, acc);
        acc = fn.add(k3, acc);

        assertEquals("BTC-USDT", acc.symbol);
        assertEquals(new BigDecimal("90000"), acc.open);   // earliest open
        assertEquals(new BigDecimal("91500"), acc.high);   // global max high
        assertEquals(new BigDecimal("89000"), acc.low);    // global min low
        assertEquals(new BigDecimal("91000"), acc.close);  // latest close
        assertEquals(new BigDecimal("7.0"), acc.volume);   // sum of volumes
        assertEquals(new BigDecimal("631000"), acc.quoteVolume); // sum of quoteVolumes
        assertEquals(70L, acc.trades); // sum of trades
        assertEquals(baseTime, acc.firstOpenTime);
        assertEquals(baseTime.plusMinutes(3).minusNanos(1), acc.lastCloseTime);

        // test getResult
        KlineData result = fn.getResult(acc);
        assertNotNull(result);
        assertEquals("BTC-USDT", result.getSymbol());
        assertEquals(new BigDecimal("90000"), result.getOpen());
        assertEquals(new BigDecimal("91500"), result.getHigh());
        assertEquals(new BigDecimal("89000"), result.getLow());
        assertEquals(new BigDecimal("91000"), result.getClose());
        assertEquals(new BigDecimal("7.0"), result.getVolume());
        assertEquals(70, result.getTrades());
        assertEquals(baseTime, result.getOpenTime());
    }

    @Test
    void testAdd_unversionedLateSnapshotCannotReplaceVersionedSnapshot() {
        LocalDateTime openTime = LocalDateTime.of(2026, 5, 21, 11, 0);
        KlineData versioned = KlineData.builder().symbol("BTC-USDT").interval("1m").sourceVersion(2L)
                .open(new BigDecimal("100")).close(new BigDecimal("105"))
                .high(new BigDecimal("106")).low(new BigDecimal("99"))
                .volume(new BigDecimal("2")).quoteVolume(new BigDecimal("205")).trades(2)
                .openTime(openTime).closeTime(openTime.plusMinutes(1))
                .insertTime(openTime.plusSeconds(5)).build();
        KlineData unversioned = versioned.toBuilder().sourceVersion(null)
                .insertTime(openTime.plusDays(1)).build();

        KlineToKlineAggregateFunction.Acc acc = fn.add(versioned, fn.createAccumulator());
        assertThrows(IllegalArgumentException.class, () -> fn.add(unversioned, acc));

        assertEquals(new BigDecimal("105"), acc.close);
        assertEquals(new BigDecimal("2"), acc.volume);
        assertEquals(versioned, acc.points.get(openTime));
    }

    @Test
    void testMerge_combinesTwoAccumulators() {
        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 21, 10, 0);

        // accA
        KlineData k1 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("90000"))
                .high(new BigDecimal("90500"))
                .low(new BigDecimal("89900"))
                .close(new BigDecimal("90200"))
                .volume(new BigDecimal("2.5"))
                .quoteVolume(new BigDecimal("225000"))
                .trades(20)
                .openTime(baseTime)
                .closeTime(baseTime.plusMinutes(1).minusNanos(1))
                .build();
        KlineToKlineAggregateFunction.Acc accA = fn.add(k1, fn.createAccumulator());

        // accB (later, higher highs, lower lows)
        KlineData k2 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("90200"))
                .high(new BigDecimal("91500"))
                .low(new BigDecimal("89000"))
                .close(new BigDecimal("91000"))
                .volume(new BigDecimal("3.0"))
                .quoteVolume(new BigDecimal("270000"))
                .trades(35)
                .openTime(baseTime.plusMinutes(1))
                .closeTime(baseTime.plusMinutes(2).minusNanos(1))
                .build();
        KlineToKlineAggregateFunction.Acc accB = fn.add(k2, fn.createAccumulator());

        KlineToKlineAggregateFunction.Acc merged = fn.merge(accA, accB);

        assertEquals("BTC-USDT", merged.symbol);
        assertEquals(new BigDecimal("90000"), merged.open);   // earliest
        assertEquals(new BigDecimal("91500"), merged.high);   // global max
        assertEquals(new BigDecimal("89000"), merged.low);    // global min
        assertEquals(new BigDecimal("91000"), merged.close);  // latest
        assertEquals(new BigDecimal("5.5"), merged.volume);   // sum
        assertEquals(new BigDecimal("495000"), merged.quoteVolume); // sum
        assertEquals(55L, merged.trades); // sum
        assertEquals(baseTime, merged.firstOpenTime);
        assertEquals(baseTime.plusMinutes(2).minusNanos(1), merged.lastCloseTime);
    }
}
