package com.crypto.common.analytics;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TechnicalFeatureSnapshotTest {
    @Test
    void requiredMeasurementsAreNotDefaultedButMeasuredZeroIsValid() {
        assertEquals(BigDecimal.ZERO, snapshot(BigDecimal.ZERO).vol());
        assertThrows(IllegalArgumentException.class, () -> snapshot(null));
        assertThrows(IllegalArgumentException.class, () -> snapshot(BigDecimal.ONE.negate()));
    }

    private TechnicalFeatureSnapshot snapshot(BigDecimal volume) {
        LocalDateTime start = LocalDateTime.of(2026, 4, 30, 10, 0);
        return new TechnicalFeatureSnapshot("BTC-USDT", "1m", start, BigDecimal.TEN, BigDecimal.ZERO, volume,
                TechnicalFeatureSnapshot.Trend.FLAT, "technical-1m", start.minusMinutes(119), start.plusMinutes(1),
                120, "a".repeat(64), BigDecimal.ZERO, BigDecimal.ZERO, start.plusMinutes(1), start.plusMinutes(1),
                "synthetic-contract", LongStream.rangeClosed(1, 120).boxed().toList());
    }
}
