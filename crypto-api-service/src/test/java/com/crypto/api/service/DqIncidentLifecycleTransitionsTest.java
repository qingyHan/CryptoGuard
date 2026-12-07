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

class DqIncidentLifecycleTransitionsTest {

    @Test
    void transitionShouldMoveActiveIncidentWithPlanToMitigating() {
        long now = 1_700_000_000_000L;
        DqIncidentLifecycleTransitions.LifecycleState state = DqIncidentLifecycleTransitions.transition(
                null,
                incidentSnapshot("ALERT", "", 0L),
                remediationPlan(true),
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged"),
                now);

        assertEquals("MITIGATING", state.status());
        assertEquals(now, state.updatedAt());
        assertTrue(state.operatorActionRequired());
        assertEquals(
                "phase=MITIGATING,status=ALERT,source degraded,remediation=REDUCE_LOAD_AND_SUPPRESS_SYMBOLS,ack-pending",
                state.reason());
    }

    @Test
    void anEffectivePreventivePlanIsMitigatingEvenBeforeTheIncidentBurstThreshold() {
        var state = DqIncidentLifecycleTransitions.transition(null, incidentSnapshot("PASS", "", 0L),
                remediationPlan(false), DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged"), 10_000L);
        assertEquals("MITIGATING", state.status());
        assertTrue(state.operatorActionRequired());
    }

    @Test
    void transitionShouldPreserveUpdatedAtWhenLifecycleStatusDoesNotChange() {
        long previousUpdatedAt = 1_700_000_000_000L;
        long now = previousUpdatedAt + 60_000L;
        DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement =
                new DqIncidentMonitorService.DqIncidentAcknowledgement(
                        true,
                        "ops-amy",
                        "triaged",
                        "INC-42",
                        "ALERT",
                        "source degraded",
                        previousUpdatedAt + 1_000L,
                        now + 600_000L);

        DqIncidentLifecycleTransitions.LifecycleState state = DqIncidentLifecycleTransitions.transition(
                incidentSnapshot("ALERT", "MITIGATING", previousUpdatedAt),
                incidentSnapshot("ALERT", "", 0L),
                remediationPlan(true),
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                acknowledgement,
                now);

        assertEquals("MITIGATING", state.status());
        assertEquals(previousUpdatedAt, state.updatedAt());
        assertFalse(state.operatorActionRequired());
        assertTrue(state.reason().contains("acknowledged"));
    }

    @Test
    void transitionShouldRecoverAndCloseAfterSignalClears() {
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqRemediationPlan inactivePlan = inactiveRemediationPlan(now);

        DqIncidentLifecycleTransitions.LifecycleState recovering = DqIncidentLifecycleTransitions.transition(
                incidentSnapshot("ALERT", "OPEN", now - 60_000L),
                incidentSnapshot("PASS", "", 0L),
                inactivePlan,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged"),
                now);
        DqIncidentLifecycleTransitions.LifecycleState closed = DqIncidentLifecycleTransitions.transition(
                incidentSnapshot("PASS", "RECOVERING", now),
                incidentSnapshot("PASS", "", 0L),
                inactivePlan,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged"),
                now + 60_000L);

        assertEquals("RECOVERING", recovering.status());
        assertEquals("CLOSED", closed.status());
        assertFalse(closed.operatorActionRequired());
    }

    @Test
    void missingDecisionEvidenceCannotCloseAnAcknowledgedIncidentOrPretendItsExpiredMeasuresRemainActive() {
        long now = 1_700_000_000_000L;
        var inactive = inactiveRemediationPlan(now);
        var pending = new DqIncidentMonitorService.DqRemediationPlan(inactive.control(), "score unavailable", 2L,
                "LOW_DQ_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.UNKNOWN,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX"));
        var acknowledged = new DqIncidentMonitorService.DqIncidentAcknowledgement(true, "ops", "triaged", "INC-1",
                "WATCH", "score unavailable", now - 1_000L, now + 60_000L);
        var state = DqIncidentLifecycleTransitions.transition(incidentSnapshot("WATCH", "OPEN", now - 1_000L),
                incidentSnapshot("PASS", "", 0L), pending,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"), acknowledged, now);
        assertEquals("OPEN", state.status());
        assertTrue(state.operatorActionRequired());
        assertFalse(pending.active());
    }

    @ParameterizedTest
    @ValueSource(strings = {"OPEN", "MITIGATING", "RECOVERING", "CLOSED"})
    void waitingForCoverageObservationsDoesNotAdvanceAnExistingIncidentToRecovery(String previousStatus) {
        long now = 1_700_000_000_000L;
        var state = DqIncidentLifecycleTransitions.transition(
                incidentSnapshot("ALERT", previousStatus, now - 60_000L),
                incidentSnapshot("STARTING", "", 0L), inactiveRemediationPlan(now),
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged"), now);

        String expected = "MITIGATING".equals(previousStatus) ? "OPEN" : previousStatus;
        assertEquals(expected, state.status());
        assertEquals(expected.equals(previousStatus) ? now - 60_000L : now, state.updatedAt());
    }

    private DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot(String status,
            String lifecycleStatus,
            long lifecycleUpdatedAt) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                status,
                !"PASS".equals(status),
                "P2",
                "source degraded",
                15,
                5L,
                20L,
                23L,
                2L,
                1L,
                Instant.ofEpochMilli(1_699_999_970_000L),
                0.31d,
                0.08d,
                "DEGRADED",
                0.74d,
                0.80d,
                9,
                1,
                10,
                "LOW_DQ_SCORE",
                9L,
                "OKX",
                9L,
                List.of(Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 9L)),
                List.of(Map.of("exchange", "OKX", "rejected_count", 9L)),
                List.of("source degraded"),
                1_700_000_000_000L,
                lifecycleStatus,
                lifecycleStatus.isBlank() ? "" : "phase=" + lifecycleStatus,
                lifecycleUpdatedAt,
                !lifecycleStatus.isBlank());
    }

    private DqIncidentMonitorService.DqRemediationPlan remediationPlan(boolean reduceLoad) {
        long now = 1_700_000_000_000L;
        return new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT"), reduceLoad, false, now, now + 300_000L), "low score quarantine", "ALERT", now, now, now + 300_000L),
                "source degraded", 9L, "LOW_DQ_SCORE", List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 9L)), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.OBSERVED, "OKX"));
    }

    private DqIncidentMonitorService.DqRemediationPlan inactiveRemediationPlan(long now) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                List.of(), "healthy", "PASS", now, now, now + 300_000L),
                "healthy", 0L, "", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.INACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, ""));
    }
}
