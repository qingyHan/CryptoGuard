package com.crypto.common.lineage;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CanonicalKlineContractTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final long FIRST = DateTimeUtil.utcDateTimeToTimestamp(START);
    private static final long SECOND = FIRST + 60_000;

    @Test
    void aLargerSumCannotReplaceARevisionThatContainsANewerConstituent() {
        var existing = bar(Map.of(FIRST, 4L, SECOND, 1L));
        var mixed = bar(Map.of(FIRST, 1L, SECOND, 5L));
        assertThrows(IllegalStateException.class, () -> CanonicalKlineContract.replaces(existing, mixed));
        var converged = bar(Map.of(FIRST, 4L, SECOND, 5L));
        assertTrue(CanonicalKlineContract.replaces(existing, converged));
        assertTrue(CanonicalKlineContract.replaces(mixed, converged));
        assertFalse(CanonicalKlineContract.replaces(converged, existing));
    }

    @Test
    void replayIsIdempotentButOneInputIdentityCannotDescribeConflictingMeasurements() {
        var existing = bar(Map.of(FIRST, 4L, SECOND, 5L));
        assertFalse(CanonicalKlineContract.replaces(existing, existing.toBuilder().build()));
        var conflict = existing.toBuilder().volume(BigDecimal.TEN).build();
        assertThrows(IllegalStateException.class, () -> CanonicalKlineContract.replaces(existing, conflict));
    }

    private KlineData bar(Map<Long, Long> inputs) {
        return KlineData.builder().symbol("BTC-USDT").interval("5m")
                .openTime(START).closeTime(START.plusMinutes(5)).open(BigDecimal.ONE).high(BigDecimal.ONE)
                .low(BigDecimal.ONE).close(BigDecimal.ONE).volume(BigDecimal.ONE).quoteVolume(BigDecimal.ONE)
                .trades(1).sourceVersion(inputs.values().stream().reduce(0L, Math::addExact))
                .sourceRevisions(inputs).build();
    }
}
