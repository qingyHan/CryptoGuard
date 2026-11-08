package com.crypto.common.dq;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DqScorePolicyTest {

    private static BigDecimal collector(long latencyMs) {
        return DqScorePolicy.score(BigDecimal.TEN, BigDecimal.ONE, latencyMs);
    }

    private static BigDecimal fallback(long latencyMs) {
        return DqScorePolicy.fallbackScore(BigDecimal.TEN, BigDecimal.ONE, latencyMs);
    }

    @Test
    void latencyPenaltyIsPiecewiseLinearWithTheOldAnchorsKept() {
        // N-15：此前为三档阶梯（>500ms 0.9、>1s 0.8、>2s 一律 0.7），延迟 3 秒与 3 分钟同分，0.7 封底。
        // 改为分段线性：500ms 内满分；500ms→2s 线性降到 0.7；2s→120s 线性降到 0；更久为 0。
        assertEquals(new BigDecimal("1.0000"), collector(0L));
        assertEquals(new BigDecimal("1.0000"), collector(500L));
        assertEquals(new BigDecimal("0.9800"), collector(600L));
        assertEquals(new BigDecimal("0.8000"), collector(1_500L));
        assertEquals(new BigDecimal("0.7000"), collector(2_000L));
        assertEquals(new BigDecimal("0.6525"), collector(10_000L));
        assertEquals(new BigDecimal("0.3559"), collector(60_000L));
        assertEquals(new BigDecimal("0.0000"), collector(120_000L));
        assertEquals(new BigDecimal("0.0000"), collector(600_000L));
    }

    @Test
    void scoreNeverRisesAsLatencyGrowsAndHasNoJumpAtTheSegmentBoundaries() {
        BigDecimal previous = collector(0L);
        for (long latency = 0L; latency <= 130_000L; latency += 250L) {
            BigDecimal current = collector(latency);
            assertTrue(current.compareTo(previous) <= 0, "latency=" + latency);
            previous = current;
        }
        BigDecimal step = new BigDecimal("0.0010");
        assertTrue(collector(500L).subtract(collector(501L)).compareTo(step) < 0);
        assertTrue(collector(2_000L).subtract(collector(2_001L)).compareTo(step) < 0);
    }

    @Test
    void invalidValuesAndNegativeLatencyFailClosed() {
        assertEquals(BigDecimal.ZERO, DqScorePolicy.score(
                BigDecimal.ZERO, BigDecimal.ONE, 0L));
        assertEquals(new BigDecimal("1.0000"), DqScorePolicy.score(
                BigDecimal.ONE, BigDecimal.ONE, -1L));
    }

    @Test
    void fallbackProfileDoublesThePenaltyWithAFloorForTheMissingCollectorScore() {
        assertEquals(new BigDecimal("0.8500"), fallback(0L));
        assertEquals(new BigDecimal("0.8500"), fallback(500L));
        assertEquals(new BigDecimal("0.6000"), fallback(1_500L));
        assertEquals(new BigDecimal("0.4000"), fallback(2_000L));
        assertEquals(new BigDecimal("0.3941"), fallback(2_500L));
        assertEquals(new BigDecimal("0.0000"), fallback(60_000L));
        for (long latency = 0L; latency <= 130_000L; latency += 500L) {
            assertTrue(fallback(latency).compareTo(collector(latency)) < 0
                    || collector(latency).signum() == 0, "latency=" + latency);
        }
    }
}
