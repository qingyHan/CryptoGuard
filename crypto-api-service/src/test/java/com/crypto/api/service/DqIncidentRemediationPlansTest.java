package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.api.testsupport.DqMeasureFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DqIncidentRemediationPlansTest {

    @Test
    void shouldKeepAutoPlanWhenManualOverrideIsInactive() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = incidentSnapshot();
        DqIncidentMonitorService.DqRemediationPlan autoPlan = remediationPlan(false);

        DqIncidentMonitorService.DqRemediationPlan result = DqIncidentRemediationPlans.resolveEffectivePlan(
                snapshot,
                autoPlan,
                null,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                true,
                10_000L);

        assertEquals(autoPlan.effectiveAt(10_000L), result);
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
                remediationPlan(false),
                null,
                manualOverride,
                true,
                10_000L);

        assertTrue(result.active());
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", result.action());
        assertEquals("MULTIPLE", result.scope());
        assertEquals("ALERT", result.incidentStatus());
        assertEquals("", result.exchange());
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), result.suppressedSymbols());
        assertTrue(result.forceLoadShedding());
        assertTrue(result.pauseExchange());
        assertEquals("source degraded", result.incidentReason());
        assertEquals(42L, result.recentQuarantinedEvents());
        assertEquals("LOW_DQ_SCORE", result.topReasonCode());
        assertEquals(120_000L, result.ttlMs());
        assertEquals(10_000L, result.updatedAt());
        assertEquals(130_000L, result.expireAt());
        assertEquals(List.of(), result.impactedSymbols());
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), result.control().suppressedSymbolsFor("BYBIT"));
        assertTrue(result.reason().contains("manualOverride=PAUSE_EXCHANGE_AND_REDUCE_LOAD"));
        assertTrue(result.reason().contains("exchange=BYBIT"));
        assertFalse(result.toMap().toString().contains("ops-amy"));
        assertFalse(result.toMap().toString().contains("INC-42"));
        assertFalse(result.toMap().toString().contains("manual containment"));
        assertEquals("ops-amy", manualOverride.toMap().get("operator"));
        assertEquals("INC-42", manualOverride.toMap().get("ticketId"));
        assertEquals("manual containment", manualOverride.toMap().get("note"));
    }

    @Test
    void shouldBuildManualOverridePlanWithUnknownIncidentContext() {
        DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride = new DqIncidentMonitorService.DqManualOverrideSnapshot(
                true,
                "SUPPRESS_SYMBOLS",
                "SYMBOL",
                "OKX",
                List.of("BTC-USDT"),
                false,
                false,
                "ops-bob",
                "manual containment",
                "INC-7",
                1_000L,
                40_000L);

        DqIncidentMonitorService.DqRemediationPlan result = DqIncidentRemediationPlans.resolveEffectivePlan(
                incidentSnapshot("UNKNOWN"),
                remediationPlan(false),
                null,
                manualOverride,
                true,
                10_000L);

        assertTrue(result.active());
        assertEquals("UNKNOWN", result.incidentStatus());
        assertEquals("source degraded", result.incidentReason());
        assertEquals(42L, result.recentQuarantinedEvents());
        assertEquals("LOW_DQ_SCORE", result.topReasonCode());
        assertEquals(30_000L, result.ttlMs());
        assertEquals(List.of(), result.impactedSymbols());
        assertEquals(List.of("BTC-USDT"), result.control().suppressedSymbolsFor("OKX"));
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
        var pending = DqIncidentAutoRemediationPlans.buildAutoPlan(incidentSnapshot(status), List.of(),
                true, 300_000L, 3, 0.35d, 100_000L);
        var original = remediationPlan(true);
        var manual = DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured");
        var first = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), pending, original, manual, true, 100_000L);
        var second = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), pending, first, manual, true, 200_000L);
        assertEquals(original.measures(), first.measures());
        assertEquals(original.measures(), second.measures());
        assertEquals(original.expireAt(), second.expireAt());
        assertEquals(original.updatedAt(), second.updatedAt());
        assertEquals(110_000L, second.ttlMs());
        assertEquals(status, second.incidentStatus());
        assertTrue(second.evidence().pending());
        assertFalse(DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), pending, second,
                manual, true, original.expireAt()).active());
        assertFalse(DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(status), remediationPlan(false), original,
                manual, false, 100_000L).active());
        assertFalse(DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("PASS"), remediationPlan(false), original,
                manual, true, 100_000L).active());
    }

    @Test
    void releasedManualControlIsNotReclassifiedAndRetainedAsAutomaticControl() {
        var inactive = remediationPlan(false);
        var override = new DqIncidentMonitorService.DqManualOverrideSnapshot(true, "SUPPRESS_SYMBOLS", "SYMBOL",
                "OKX", List.of("BTC-USDT"), false, false, "ops", "containment", "INC-1", 10_000L, 310_000L);
        var manual = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot(), inactive, null, override, true, 10_000L);
        assertEquals(DqIncidentMonitorService.RemediationOrigin.MANUAL, manual.origin());
        assertFalse(DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("UNKNOWN"), inactive, manual,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("released"), true, 100_000L).active());
    }

    @Test
    void confirmedReductionAndUnverifiedSuppressionKeepIndependentDeadlines() {
        var manual = DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured");
        var prior = DqIncidentAutoRemediationPlans.buildAutoPlan(incidentSnapshot("WATCH"),
                List.of(Map.of("std_symbol", "BTC-USDT")), true, 60_000L, 3, 0.35d, 10_000L);
        var partial = DqIncidentAutoRemediationPlans.buildAutoPlan(incidentSnapshot("ALERT"),
                List.of(), true, 120_000L, 3, 0.35d, 30_000L, false);
        var merged = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("ALERT"), partial, prior, manual, true, 30_000L);
        assertEquals(prior.measures().getFirst(), merged.measures().getFirst());
        assertEquals(2, merged.measures().size());
        assertEquals(150_000L, merged.expireAt());
        assertEquals(30_000L, merged.measures().getLast().issuedAt());
        assertTrue(merged.evidence().pending());

        var unknown = DqIncidentAutoRemediationPlans.buildAutoPlan(incidentSnapshot("UNKNOWN"), List.of(),
                true, 300_000L, 3, 0.35d, 50_000L);
        var held = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("UNKNOWN"), unknown, merged, manual, true, 50_000L);
        assertEquals(merged.measures(), held.measures());
        var firstExpired = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("UNKNOWN"), unknown, held, manual, true, 70_000L);
        assertTrue(firstExpired.suppressedSymbols().isEmpty());
        assertEquals("REDUCE_LOAD", firstExpired.action());
        assertEquals(30_000L, firstExpired.measures().getFirst().issuedAt());
        assertEquals(150_000L, firstExpired.measures().getFirst().expireAt());
        assertFalse(firstExpired.effectiveAt(150_000L).active());
    }

    @Test
    void emptyTargetsCannotMintNoopSuppressionOrRenewItsPreviousLease() {
        var prior = DqIncidentAutoRemediationPlans.buildAutoPlan(incidentSnapshot("WATCH"),
                List.of(Map.of("std_symbol", "BTC-USDT")), true, 60_000L, 3, 0.35d, 10_000L);
        var empty = DqIncidentAutoRemediationPlans.buildAutoPlan(incidentSnapshot("WATCH"),
                List.of(), true, 300_000L, 3, 0.35d, 30_000L);
        assertFalse(empty.active());
        assertEquals(DqRemediationEvidence.Targets.EMPTY, empty.evidence().targets());
        var held = DqIncidentRemediationPlans.resolveEffectivePlan(incidentSnapshot("WATCH"), empty, prior,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"), true, 30_000L);
        assertEquals(prior.measures(), held.measures());
        assertEquals(70_000L, held.expireAt());
        assertFalse(held.effectiveAt(70_000L).active());
    }

    private static DqIncidentMonitorService.DqRemediationPlan remediationPlan(boolean active) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(2, active ? DqMeasureFixtures.measures("BYBIT", List.of("BTC-USDT"),
                        true, true, 10_000L, 310_000L) : List.of(), active ? "auto" : "stable",
                        active ? "ALERT" : "PASS", 10_000L, 10_000L, 310_000L),
                active ? "source degraded" : "stable", active ? 42L : 0L, active ? "LOW_DQ_SCORE" : "",
                active ? List.of(Map.of("std_symbol", "BTC-USDT")) : List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(active ? DqRemediationEvidence.Pressure.ACTIVE : DqRemediationEvidence.Pressure.INACTIVE,
                        active ? DqRemediationEvidence.Targets.OBSERVED : DqRemediationEvidence.Targets.NOT_REQUIRED, active ? "BYBIT" : ""));
    }
}
