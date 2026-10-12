package com.crypto.common.dq;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DqScorePolicyTest {

    @Test
    void usesCanonicalLatencyPenalties() {
        assertEquals(new BigDecimal("1.0000"), DqScorePolicy.score(
                new BigDecimal("10"), new BigDecimal("1"), 0L));
        assertEquals(new BigDecimal("0.9000"), DqScorePolicy.score(
                new BigDecimal("10"), new BigDecimal("1"), 501L));
        assertEquals(new BigDecimal("0.8000"), DqScorePolicy.score(
                new BigDecimal("10"), new BigDecimal("1"), 1001L));
        assertEquals(new BigDecimal("0.7000"), DqScorePolicy.score(
                new BigDecimal("10"), new BigDecimal("1"), 2001L));
    }

    @Test
    void invalidValuesAndNegativeLatencyFailClosed() {
        assertEquals(BigDecimal.ZERO, DqScorePolicy.score(
                BigDecimal.ZERO, BigDecimal.ONE, 0L));
        assertEquals(new BigDecimal("1.0000"), DqScorePolicy.score(
                BigDecimal.ONE, BigDecimal.ONE, -1L));
    }

    @Test
    void fallbackProfileIsConservativeForMissingCollectorScore() {
        assertEquals(new BigDecimal("0.8500"), DqScorePolicy.fallbackScore(
                BigDecimal.TEN, BigDecimal.ONE, 500L));
        assertEquals(new BigDecimal("0.4000"), DqScorePolicy.fallbackScore(
                BigDecimal.TEN, BigDecimal.ONE, 2_001L));
    }
}
