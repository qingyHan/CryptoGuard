package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DqIncidentRemediationPlansTest {

    @Test
    void shouldKeepAutoPlanWhenManualOverrideIsInactive() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = incidentSnapshot();
        DqIncidentMonitorService.DqRemediationPlan autoPlan = remediationPlan(false, "NONE");

        DqIncidentMonitorService.DqRemediationPlan result = DqIncidentRemediationPlans.resolveEffectivePlan(
                snapshot,
                autoPlan,
                null,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                true,
                10_000L);

        assertSame(autoPlan, result);
    }

    @Test
    void shouldBuildManualOverridePlanWithIncidentContext() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = incidentSnapshot();
        DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride = new DqIncidentMonitorService.DqManualOverrideSnapshot(
                true,
                "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                "EXCHANGE",
                "BYBIT",
                List.of("BTC-USDT", "ETH-USDT"),
                true,
                true,
                "ops-amy",
                "manual containment",
                "INC-42",
                10_000L,
                130_000L);

        DqIncidentMonitorService.DqRemediationPlan result = DqIncidentRemediationPlans.resolveEffectivePlan(
                snapshot,
                remediationPlan(false, "NONE"),
                null,
                manualOverride,
                true,
                10_000L);

        assertTrue(result.active());
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", result.action());
        assertEquals("EXCHANGE", result.scope());
        assertEquals("ALERT", result.incidentStatus());
        assertEquals("BYBIT", result.exchange());
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), result.suppressedSymbols());
        assertTrue(result.forceLoadShedding());
        assertTrue(result.pauseExchange());
        assertEquals("source degraded", result.incidentReason());
        assertEquals(42L, result.recentQuarantinedEvents());
        assertEquals("LOW_DQ_SCORE", result.topReasonCode());
        assertEquals(120_000L, result.ttlMs());
        assertEquals(10_000L, result.updatedAt());
        assertEquals(130_000L, result.expireAt());
        assertEquals(List.of(
                Map.of("std_symbol", "BTC-USDT", "rejected_count", 42L),
                Map.of("std_symbol", "ETH-USDT", "rejected_count", 42L)), result.impactedSymbols());
        assertTrue(result.reason().contains("manualOverride=PAUSE_EXCHANGE_AND_REDUCE_LOAD"));
        assertTrue(result.reason().contains("exchange=BYBIT"));
        assertTrue(result.reason().contains("operator=ops-amy"));
        assertTrue(result.reason().contains("ticket=INC-42"));
        assertTrue(result.reason().contains("manual containment"));
    }

    @Test
    void shouldBuildManualOverridePlanWithoutIncidentSnapshot() {
        DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride = new DqIncidentMonitorService.DqManualOverrideSnapshot(
                true,
                "SUPPRESS_SYMBOLS",
                "SYMBOL",
                "OKX",
                List.of("BTC-USDT"),
                false,
                false,
                "ops-bob",
                "",
                "",
                20_000L,
                40_000L);

        DqIncidentMonitorService.DqRemediationPlan result = DqIncidentRemediationPlans.resolveEffectivePlan(
                null,
                remediationPlan(false, "NONE"),
                null,
                manualOverride,
                true,
                10_000L);

        assertTrue(result.active());
        assertEquals("MANUAL", result.incidentStatus());
        assertEquals("manual-override", result.incidentReason());
        assertEquals(0L, result.recentQuarantinedEvents());
        assertEquals("", result.topReasonCode());
        assertEquals(30_000L, result.ttlMs());
        assertEquals(List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 0L)), result.impactedSymbols());
    }

    private static DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot() {
        return incidentSnapshot("ALERT");
    }

    private static DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot(String status) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                status,
                true,
                "HIGH",
                "source degraded",
                15,
                5L,
                20L,
                42L,
                3L,
                2L,
                Instant.ofEpochMilli(9_000L),
                0.31d,
                0.09d,
                "DEGRADED",
                0.61d,
                0.80d,
                6,
                4,
                10,
                "LOW_DQ_SCORE",
                12L,
                "BYBIT",
                19L,
                List.of(Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 12L)),
                List.of(Map.of("exchange", "BYBIT", "rejected_count", 19L)),
                List.of("source degraded"),
                10_000L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "STARTING"})
    void unknownEvidenceRetainsAutomaticMeasuresOnlyUntilTheirOriginalDeadline(String status) {
        var inactive = remediationPlan(false, "NONE");
        var original = remediationPlan(true, "PAUSE_EXCHANGE_AND_REDUCE_LOAD");
        var manual = DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured");
        var first = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), inactive, original, manual, true, 100_000L);
        var second = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), inactive, first, manual, true, 200_000L);
        assertTrue(first.active());
        assertTrue(second.active());
        assertEquals(original.expireAt(), first.expireAt());
        assertEquals(original.expireAt(), second.expireAt());
        assertEquals(original.updatedAt(), second.updatedAt());
        assertEquals(110_000L, second.ttlMs());
        assertEquals(status, second.incidentStatus());
        assertSame(inactive, DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), inactive, second,
                manual, true, original.expireAt()));
        assertSame(inactive, DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), inactive, original,
                manual, false, 100_000L));
        assertSame(inactive, DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("PASS"), inactive, original,
                manual, true, 100_000L));
    }

    @Test
    void releasedManualControlIsNotReclassifiedAndRetainedAsAutomaticControl() {
        var inactive = remediationPlan(false, "NONE");
        var override = new DqIncidentMonitorService.DqManualOverrideSnapshot(true, "SUPPRESS_SYMBOLS", "SYMBOL",
                "OKX", List.of("BTC-USDT"), false, false, "ops", "containment", "INC-1", 10_000L, 310_000L);
        var manual = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(), inactive, null, override, true, 10_000L);
        assertEquals(DqIncidentMonitorService.RemediationOrigin.MANUAL, manual.origin());
        assertSame(inactive, DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("UNKNOWN"), inactive, manual,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("released"), true, 100_000L));
    }

    private static DqIncidentMonitorService.DqRemediationPlan remediationPlan(boolean active, String action) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                active,
                action,
                active ? "EXCHANGE" : "NONE",
                active ? "ALERT" : "PASS",
                active ? "BYBIT" : "",
                active ? List.of("BTC-USDT") : List.of(),
                active,
                active,
                active ? "auto" : "stable",
                active ? "source degraded" : "stable",
                active ? 42L : 0L,
                active ? "LOW_DQ_SCORE" : "",
                300_000L,
                10_000L,
                310_000L,
                active ? List.of(Map.of("std_symbol", "BTC-USDT")) : List.of(),
                DqIncidentMonitorService.RemediationOrigin.AUTOMATIC);
    }
}
