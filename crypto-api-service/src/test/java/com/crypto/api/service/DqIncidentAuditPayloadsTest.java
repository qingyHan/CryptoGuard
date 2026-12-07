package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.api.testsupport.DqMeasureFixtures;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DqIncidentAuditPayloadsTest {

    @Test
    void remediationAuditPayloadShouldPreservePreviousPlanAndExpiredManualOverrideContext() {
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqRemediationPlan previousPlan = remediationPlan(
                true,
                "OKX",
                List.of("BTC-USDT"),
                true,
                true,
                "manualOverride=PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                now);
        DqIncidentMonitorService.DqRemediationPlan currentPlan = remediationPlan(
                true,
                "OKX",
                List.of("BTC-USDT", "ETH-USDT"),
                true,
                false,
                "auto recovery after manual override expiry",
                now + 1_000L);
        DqIncidentMonitorService.DqManualOverrideSnapshot expiredOverride =
                new DqIncidentMonitorService.DqManualOverrideSnapshot(
                        false,
                        "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                        "EXCHANGE",
                        "OKX",
                        List.of("BTC-USDT"),
                        true,
                        true,
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        now - 600_000L,
                        now - 1L);

        Map<String, Object> payload = DqIncidentAuditPayloads.remediationAuditPayload(
                previousPlan,
                currentPlan,
                "SCHEDULED_REFRESH",
                expiredOverride);

        assertEquals("SCHEDULED_REFRESH", payload.get("triggerType"));
        assertEquals("UPDATED", payload.get("changeType"));
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", payload.get("previousAction"));
        assertEquals("MULTIPLE", payload.get("previousScope"));
        assertEquals(previousPlan.measures(), payload.get("previousMeasures"));
        assertEquals("", payload.get("previousExchange"));
        assertEquals(List.of("BTC-USDT"), payload.get("previousSuppressedSymbols"));
        assertEquals("REDUCE_LOAD_AND_SUPPRESS_SYMBOLS", payload.get("action"));
        assertEquals("MULTIPLE", payload.get("scope"));
        assertEquals(currentPlan.measures(), payload.get("measures"));
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), payload.get("suppressedSymbols"));
        assertEquals(2, payload.get("suppressedSymbolCount"));
        assertEquals(true, payload.get("manualOverrideExpired"));
        assertEquals("manualOverrideExpired", payload.get("recoveryReason"));
        assertEquals("ops-amy", payload.get("manualOverrideOperator"));
        assertEquals("INC-42", payload.get("manualOverrideTicketId"));
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", payload.get("manualOverrideAction"));
        assertEquals(List.of("BTC-USDT"), payload.get("manualOverrideSuppressedSymbols"));
    }

    @Test
    void remediationAuditPayloadShouldMarkActivationWithoutManualExpiryContext() {
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqRemediationPlan previousPlan = remediationPlan(
                false,
                "",
                List.of(),
                false,
                false,
                "healthy",
                now);
        DqIncidentMonitorService.DqRemediationPlan currentPlan = remediationPlan(
                true,
                "OKX",
                List.of("BTC-USDT"),
                false,
                false,
                "low score quarantine",
                now + 1_000L);

        Map<String, Object> payload = DqIncidentAuditPayloads.remediationAuditPayload(
                previousPlan,
                currentPlan,
                "SCHEDULED_REFRESH",
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"));

        assertEquals("ACTIVATED", payload.get("changeType"));
        assertEquals(false, payload.get("manualOverrideExpired"));
        assertFalse(payload.containsKey("manualOverrideOperator"));
    }

    @Test
    void lifecycleAuditPayloadShouldPreservePreviousAndCurrentIncidentEvidence() {
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqIncidentSnapshot previousSnapshot = incidentSnapshot(
                "ALERT",
                "P2",
                "source degraded",
                "OPEN",
                "phase=OPEN,status=ALERT,source degraded,ack-pending",
                true,
                now);
        DqIncidentMonitorService.DqIncidentSnapshot currentSnapshot = incidentSnapshot(
                "ALERT",
                "P2",
                "source degraded",
                "MITIGATING",
                "phase=MITIGATING,status=ALERT,source degraded,remediation=REDUCE_LOAD_AND_SUPPRESS_SYMBOLS,acknowledged",
                false,
                now + 1_000L);

        Map<String, Object> payload = DqIncidentAuditPayloads.lifecycleAuditPayload(
                previousSnapshot,
                currentSnapshot,
                "INCIDENT_ACKNOWLEDGED");

        assertEquals("INCIDENT_ACKNOWLEDGED", payload.get("triggerType"));
        assertEquals("OPEN", payload.get("previousLifecycleStatus"));
        assertEquals("MITIGATING", payload.get("lifecycleStatus"));
        assertEquals("ALERT", payload.get("previousStatus"));
        assertEquals("ALERT", payload.get("status"));
        assertEquals("P2", payload.get("severity"));
        assertEquals("phase=OPEN,status=ALERT,source degraded,ack-pending", payload.get("previousReason"));
        assertEquals(
                "phase=MITIGATING,status=ALERT,source degraded,remediation=REDUCE_LOAD_AND_SUPPRESS_SYMBOLS,acknowledged",
                payload.get("reason"));
        assertEquals(true, payload.get("previousOperatorActionRequired"));
        assertEquals(false, payload.get("operatorActionRequired"));
        assertEquals(23L, payload.get("recentQuarantinedEvents"));
        assertEquals("OKX", payload.get("topExchange"));
        assertEquals("LOW_DQ_SCORE", payload.get("topReasonCode"));
        assertEquals(now + 1_000L, payload.get("updatedAt"));
    }

    @Test
    void manualOverrideAuditPayloadShouldPreserveSnapshotAndAuditMetadata() {
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqManualOverrideSnapshot snapshot =
                new DqIncidentMonitorService.DqManualOverrideSnapshot(
                        true,
                        "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                        "EXCHANGE",
                        "OKX",
                        List.of("BTC-USDT", "ETH-USDT"),
                        true,
                        true,
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        now - 60_000L,
                        now + 300_000L);

        Map<String, Object> payload = DqIncidentAuditPayloads.manualOverrideAuditPayload(
                "MANUAL_APPLIED",
                snapshot,
                now);

        assertEquals("MANUAL_APPLIED", payload.get("changeType"));
        assertEquals(true, payload.get("active"));
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", payload.get("action"));
        assertEquals("EXCHANGE", payload.get("scope"));
        assertEquals("OKX", payload.get("exchange"));
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), payload.get("suppressedSymbols"));
        assertEquals(2, payload.get("suppressedSymbolCount"));
        assertEquals(true, payload.get("forceLoadShedding"));
        assertEquals(true, payload.get("pauseExchange"));
        assertEquals("ops-amy", payload.get("operator"));
        assertEquals("manual containment", payload.get("note"));
        assertEquals("INC-42", payload.get("ticketId"));
        assertEquals(now - 60_000L, payload.get("updatedAt"));
        assertEquals(now + 300_000L, payload.get("expireAt"));
        assertEquals(now, payload.get("auditAt"));
    }

    private DqIncidentMonitorService.DqRemediationPlan remediationPlan(boolean active,
            String exchange,
            List<String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange,
            String reason,
            long updatedAt) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                (active) ? DqMeasureFixtures.measures(exchange, suppressedSymbols, forceLoadShedding, pauseExchange, updatedAt, updatedAt + 300_000L) : List.of(), reason, active ? "ALERT" : "PASS", updatedAt, updatedAt, updatedAt + 300_000L),
                "incident-reason", active ? 9L : 0L, active ? "LOW_DQ_SCORE" : "", List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 9L)), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence((active) ? DqRemediationEvidence.Pressure.ACTIVE : DqRemediationEvidence.Pressure.INACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, exchange));
    }

    private DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot(String status,
            String severity,
            String statusReason,
            String lifecycleStatus,
            String lifecycleReason,
            boolean operatorActionRequired,
            long updatedAt) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                status,
                true,
                severity,
                statusReason,
                15,
                5L,
                20L,
                23L,
                2L,
                1L,
                Instant.ofEpochMilli(updatedAt - 30_000L),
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
                List.of(statusReason),
                updatedAt,
                lifecycleStatus,
                lifecycleReason,
                updatedAt,
                operatorActionRequired);
    }
}
