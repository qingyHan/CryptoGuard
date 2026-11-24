package com.crypto.common.market;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class MarketQuotePolicyTest {
    @Test
    void deadlineUsesEventTimeAndBoundsAreExplicit() {
        var policy = new MarketQuotePolicy(100, 10);
        assertEquals(1_100L, policy.assess(1_000L, BigDecimal.ONE, BigDecimal.ONE, 1_099L).validUntil());
        assertEquals(MarketQuotePolicy.Status.STALE, policy.assess(1_000L, BigDecimal.ONE, BigDecimal.ONE, 1_100L).status());
        assertTrue(policy.assess(1_010L, BigDecimal.ONE, BigDecimal.ONE, 1_000L).current());
        assertEquals(MarketQuotePolicy.Status.FUTURE, policy.assess(1_011L, BigDecimal.ONE, BigDecimal.ONE, 1_000L).status());
        assertEquals(MarketQuotePolicy.Status.INVALID_TIME, policy.assess(null, BigDecimal.ONE, BigDecimal.ONE, 1_000L).status());
        assertEquals(MarketQuotePolicy.Status.INVALID_QUALITY, policy.assess(1_000L, BigDecimal.ONE, BigDecimal.ZERO, 1_000L).status());
        assertEquals(MarketQuotePolicy.Status.INVALID_QUALITY, policy.assess(1_000L, BigDecimal.ONE, new BigDecimal("1.01"), 1_000L).status());
        assertEquals(MarketQuotePolicy.Status.INVALID_PRICE, policy.assess(1_000L, BigDecimal.ZERO, BigDecimal.ONE, 1_000L).status());
        assertThrows(IllegalArgumentException.class, () -> new MarketQuotePolicy(0, 10));
        assertThrows(IllegalArgumentException.class, () -> new MarketQuotePolicy(100, -1));
        assertThrows(IllegalArgumentException.class, () -> new MarketQuotePolicy(Long.MAX_VALUE, 1));
    }
}
