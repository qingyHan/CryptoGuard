package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FeatureSnapshotRecordTest {
    @Test
    void requiresAMeasurementInsteadOfARepositoryDefaultButAcceptsMeasuredZero() {
        assertEquals(BigDecimal.ZERO, snapshot(BigDecimal.ZERO).vol());
        assertThrows(IllegalArgumentException.class, () -> snapshot(null));
        assertThrows(IllegalArgumentException.class, () -> snapshot(BigDecimal.ONE.negate()));
    }

    private FeatureSnapshotRecord snapshot(BigDecimal volume) {
        LocalDateTime start = LocalDateTime.of(2026, 4, 30, 10, 0);
        return new FeatureSnapshotRecord("BTC-USDT", "1m", start, BigDecimal.TEN, BigDecimal.ZERO, volume,
                "FLAT", "technical-1m", start.minusMinutes(119), start.plusSeconds(59), 120, "a".repeat(64),
                BigDecimal.ZERO, BigDecimal.ZERO, start.plusSeconds(59), start.plusMinutes(1), "synthetic-contract");
    }
}
