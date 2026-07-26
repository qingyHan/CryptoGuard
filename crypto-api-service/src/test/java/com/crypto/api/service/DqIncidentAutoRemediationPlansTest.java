package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DqIncidentAutoRemediationPlansTest {

    @Test
    void shouldNotQueryImpactedSymbolsWhenIncidentHasNoPressure() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = snapshot(
                "PASS",
                1L,
                5L,
                0.72d,
                "OKX");

        assertFalse(DqIncidentAutoRemediationPlans.shouldQueryImpactedSymbols(snapshot, true, 0.35d));

        DqIncidentMonitorService.DqRemediationPlan plan = DqIncidentAutoRemediationPlans.buildAutoPlan(
                snapshot,
                List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 1L)),
                true,
                300_000L,
                3,
                0.35d,
                10_000L);

        assertFalse(plan.active());
        assertEquals("stable", plan.reason());
        assertEquals(List.of(), plan.impactedSymbols());
    }

    @Test
    void shouldSuppressLowDqScoreEvenBeforeBurstThreshold() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = snapshot(
                "PASS",
                2L,
                5L,
                0.08d,
                "OKX");

        assertTrue(DqIncidentAutoRemediationPlans.shouldQueryImpactedSymbols(snapshot, true, 0.35d));

        DqIncidentMonitorService.DqRemediationPlan plan = DqIncidentAutoRemediationPlans.buildAutoPlan(
                snapshot,
                List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 2L)),
                true,
                300_000L,
                3,
                0.35d,
                10_000L);

        assertTrue(plan.active());
        assertEquals("SUPPRESS_SYMBOLS", plan.action());
        assertEquals("SYMBOL", plan.scope());
        assertEquals("OKX", plan.exchange());
        assertEquals(List.of("BTC-USDT"), plan.suppressedSymbols());
        assertTrue(plan.reason().contains("lowDqScore=0.08"));
    }

    @Test
    void shouldPauseExchangeWhenAlertHasEnoughImpactedSymbols() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = snapshot(
                "ALERT",
                23L,
                5L,
                0.05d,
                "BYBIT");

        DqIncidentMonitorService.DqRemediationPlan plan = DqIncidentAutoRemediationPlans.buildAutoPlan(
                snapshot,
                List.of(
                        Map.of("std_symbol", "BTC-USDT", "rejected_count", 8L),
                        Map.of("std_symbol", "ETH-USDT", "rejected_count", 6L),
                        Map.of("std_symbol", "SOL-USDT", "rejected_count", 5L)),
                true,
                300_000L,
                3,
                0.35d,
                10_000L);

        assertTrue(plan.active());
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", plan.action());
        assertEquals("EXCHANGE", plan.scope());
        assertTrue(plan.forceLoadShedding());
        assertTrue(plan.pauseExchange());
        assertEquals(List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"), plan.suppressedSymbols());
        assertEquals(10_000L, plan.updatedAt());
        assertEquals(310_000L, plan.expireAt());
    }

    @Test
    void shouldKeepLoadSheddingEvidenceWhenImpactedSymbolLookupFails() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = snapshot(
                "ALERT",
                23L,
                5L,
                0.05d,
                "BYBIT");

        DqIncidentMonitorService.DqRemediationPlan plan = DqIncidentAutoRemediationPlans.buildAutoPlan(
                snapshot,
                List.of(),
                true,
                300_000L,
                3,
                0.35d,
                10_000L,
                false);

        assertTrue(plan.active());
        assertEquals("REDUCE_LOAD_AND_SUPPRESS_SYMBOLS", plan.action());
        assertTrue(plan.forceLoadShedding());
        assertFalse(plan.pauseExchange());
        assertEquals(List.of(), plan.suppressedSymbols());
        assertEquals(List.of(), plan.impactedSymbols());
        assertTrue(plan.reason().contains("impactedSymbols=unavailable"));
    }

    private static DqIncidentMonitorService.DqIncidentSnapshot snapshot(
            String status,
            long recentQuarantinedEvents,
            long warningThreshold,
            double minRejectedDqScore,
            String topExchange) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                status,
                "ALERT".equals(status),
                "ALERT".equals(status) ? "HIGH" : "INFO",
                "stable",
                15,
                warningThreshold,
                20L,
                recentQuarantinedEvents,
                1L,
                1L,
                null,
                0.31d,
                minRejectedDqScore,
                "HEALTHY",
                0.98d,
                0.80d,
                10,
                0,
                10,
                "LOW_DQ_SCORE",
                1L,
                topExchange,
                1L,
                List.of(Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 1L)),
                List.of(Map.of("exchange", topExchange, "rejected_count", 1L)),
                List.of("stable"),
                10_000L);
    }
}
