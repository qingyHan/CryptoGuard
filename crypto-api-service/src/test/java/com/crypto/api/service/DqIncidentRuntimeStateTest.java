package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DqIncidentRuntimeStateTest {

    @Test
    void shouldPublishCommittedStateAsSingleRuntimeSnapshot() {
        DqIncidentMonitorService.DqIncidentSnapshot initialSnapshot = incidentSnapshot("STARTING", 1_000L);
        DqIncidentMonitorService.DqRemediationPlan initialPlan = remediationPlan(false, "NONE");
        DqIncidentMonitorService.DqManualOverrideSnapshot initialOverride =
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured");
        DqIncidentMonitorService.DqIncidentAcknowledgement initialAcknowledgement =
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged");
        DqIncidentRuntimeState runtimeState = new DqIncidentRuntimeState(
                initialSnapshot,
                initialPlan,
                initialOverride,
                initialAcknowledgement);

        DqIncidentMonitorService.DqIncidentSnapshot committedSnapshot = incidentSnapshot("ALERT", 2_000L);
        DqIncidentMonitorService.DqRemediationPlan committedPlan =
                remediationPlan(true, "PAUSE_EXCHANGE_AND_REDUCE_LOAD");
        DqIncidentMonitorService.DqManualOverrideSnapshot committedOverride = manualOverride(true, 2_000L);
        DqIncidentMonitorService.DqIncidentAcknowledgement committedAcknowledgement = acknowledgement(true, 2_000L);
        runtimeState.publishCommittedState(
                committedSnapshot,
                committedPlan,
                committedOverride,
                committedAcknowledgement);

        assertEquals(committedSnapshot, runtimeState.currentSnapshot());
        assertEquals(committedPlan, runtimeState.currentRemediationPlan());
        assertEquals(committedOverride, runtimeState.currentManualOverride());
        assertEquals(committedAcknowledgement, runtimeState.currentAcknowledgement());
    }

    @Test
    void shouldOnlyConsumeBroadcastCooldownAfterSuccessfulMark() {
        DqIncidentRuntimeState runtimeState = new DqIncidentRuntimeState(
                incidentSnapshot("PASS", 1_000L),
                remediationPlan(false, "NONE"),
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged"));
        DqIncidentMonitorService.DqIncidentSnapshot alert = incidentSnapshot("ALERT", 10_000L);
        DqIncidentMonitorService.DqIncidentSnapshot sameAlertInsideCooldown = incidentSnapshot("ALERT", 20_000L);

        assertTrue(runtimeState.shouldBroadcast(alert, 60_000L));
        assertTrue(runtimeState.shouldBroadcast(sameAlertInsideCooldown, 60_000L));

        runtimeState.markBroadcasted(alert);

        assertFalse(runtimeState.shouldBroadcast(sameAlertInsideCooldown, 60_000L));
        assertTrue(runtimeState.shouldBroadcast(incidentSnapshot("PASS", 21_000L), 60_000L));
        assertTrue(runtimeState.shouldBroadcast(incidentSnapshot("ALERT", 80_000L), 60_000L));
    }

    private static DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot(String status, long updatedAt) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                status,
                "ALERT".equals(status),
                "ALERT".equals(status) ? "HIGH" : "INFO",
                "status=" + status,
                15,
                5L,
                20L,
                "ALERT".equals(status) ? 23L : 0L,
                2L,
                1L,
                Instant.ofEpochMilli(updatedAt - 1_000L),
                0.31d,
                0.08d,
                "HEALTHY",
                1.0d,
                0.8d,
                10,
                0,
                10,
                "LOW_DQ_SCORE",
                "ALERT".equals(status) ? 9L : 0L,
                "OKX",
                "ALERT".equals(status) ? 9L : 0L,
                List.of(Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 9L)),
                List.of(Map.of("exchange", "OKX", "rejected_count", 9L)),
                List.of("status=" + status),
                updatedAt);
    }

    private static DqIncidentMonitorService.DqRemediationPlan remediationPlan(boolean active, String action) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                active,
                action,
                active ? "EXCHANGE" : "NONE",
                active ? "ALERT" : "PASS",
                active ? "OKX" : "",
                active ? List.of("BTC-USDT") : List.of(),
                active,
                active,
                active ? "manualOverride=" + action : "stable",
                active ? "dq incident active" : "stable",
                active ? 23L : 0L,
                active ? "LOW_DQ_SCORE" : "",
                300_000L,
                1_000L,
                301_000L,
                active ? List.of(Map.of("std_symbol", "BTC-USDT")) : List.of());
    }

    private static DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride(boolean active, long updatedAt) {
        return new DqIncidentMonitorService.DqManualOverrideSnapshot(
                active,
                active ? "PAUSE_EXCHANGE_AND_REDUCE_LOAD" : "NONE",
                active ? "EXCHANGE" : "NONE",
                active ? "OKX" : "",
                active ? List.of("BTC-USDT") : List.of(),
                active,
                active,
                "ops-amy",
                active ? "manual containment" : "not-configured",
                "INC-42",
                updatedAt,
                active ? updatedAt + 300_000L : 0L);
    }

    private static DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement(boolean active, long updatedAt) {
        return new DqIncidentMonitorService.DqIncidentAcknowledgement(
                active,
                "ops-amy",
                active ? "acknowledged" : "not-acknowledged",
                "INC-42",
                active ? "ALERT" : "",
                active ? "source degraded" : "",
                updatedAt,
                active ? updatedAt + 300_000L : 0L);
    }
}
