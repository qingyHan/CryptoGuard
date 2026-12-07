package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DqIncidentAutoRemediationPlansTest {

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "STARTING"})
    void pendingEvidenceNeverCreatesANewDeadlineFromResidualScoreFields(String status) {
        var pending = snapshot(status, 1L, 5L, 0.0d, "OKX");
        assertFalse(DqIncidentAutoRemediationPlans.shouldQueryImpactedSymbols(pending, true, 0.35d));
        assertFalse(DqIncidentAutoRemediationPlans.buildAutoPlan(pending, List.of(), true,
                300_000L, 3, 0.35d, 10_000L).active());
    }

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
    void measuredZeroTriggersLowScoreSuppressionWhileMissingScoreRemainsUnknown() {
        var missing = snapshot("PASS", 2L, 5L, null, "OKX");
        var zero = snapshot("PASS", 2L, 5L, 0.0d, "OKX");
        assertFalse(DqIncidentAutoRemediationPlans.shouldQueryImpactedSymbols(missing, true, 0.35d));
        assertTrue(DqIncidentAutoRemediationPlans.shouldQueryImpactedSymbols(zero, true, 0.35d));
        var plan = DqIncidentAutoRemediationPlans.buildAutoPlan(zero,
                List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 2L)), true, 300_000L, 3, 0.35d, 10_000L);
        assertTrue(plan.active());
        assertEquals(true, DqIncidentGapReportPayloads.autoSuppressionState(zero, plan, true, 0.35d, 60_000L).get("scoreTriggered"));
        assertEquals(0.0d, DqIncidentGapReportPayloads.autoSuppressionState(zero, plan, true, 0.35d, 60_000L).get("minRejectedDqScore"));
        assertNull(DqIncidentGapReportPayloads.autoSuppressionState(missing, plan, true, 0.35d, 60_000L).get("minRejectedDqScore"));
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
        assertEquals("MULTIPLE", plan.scope());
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
        assertEquals("REDUCE_LOAD", plan.action());
        assertTrue(plan.forceLoadShedding());
        assertFalse(plan.pauseExchange());
        assertEquals(List.of(), plan.suppressedSymbols());
        assertEquals(List.of(), plan.impactedSymbols());
        assertEquals(DqRemediationEvidence.Targets.UNAVAILABLE, plan.evidence().targets());
        assertTrue(plan.evidence().pending());
    }

    private static DqIncidentMonitorService.DqIncidentSnapshot snapshot(
            String status,
            long recentQuarantinedEvents,
            long warningThreshold,
            Double minRejectedDqScore,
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
