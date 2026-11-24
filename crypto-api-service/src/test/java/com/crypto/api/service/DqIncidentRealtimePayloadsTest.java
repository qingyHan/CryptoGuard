package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DqIncidentRealtimePayloadsTest {

    @Test
    void realtimePayloadShouldPreserveIncidentContextWithoutOperatorDetails() {
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = incidentSnapshot(now);
        Map<String, Object> remediation = Map.of(
                "active", true,
                "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                "incidentLifecycleStatus", "MITIGATING");
        DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride =
                new DqIncidentMonitorService.DqManualOverrideSnapshot(
                        true,
                        "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                        "EXCHANGE",
                        "OKX",
                        List.of("BTC-USDT"),
                        true,
                        true,
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        now - 60_000L,
                        now + 300_000L);
        DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement =
                new DqIncidentMonitorService.DqIncidentAcknowledgement(
                        true,
                        "ops-ben",
                        "acknowledged by ops",
                        "INC-42",
                        "ALERT",
                        "source degraded",
                        now - 30_000L,
                        now + 600_000L);

        Map<String, Object> payload = DqIncidentRealtimePayloads.realtimePayload(
                snapshot,
                remediation,
                manualOverride,
                acknowledgement,
                "MANUAL_OVERRIDE_APPLIED");

        assertEquals("DQ_INCIDENT", payload.get("type"));
        assertEquals("MANUAL_OVERRIDE_APPLIED", payload.get("triggerType"));
        assertEquals("ALERT", payload.get("status"));
        assertEquals("P2", payload.get("severity"));
        assertEquals("MITIGATING", payload.get("lifecycleStatus"));
        assertEquals(false, payload.get("operatorActionRequired"));
        assertEquals(remediation, payload.get("remediation"));
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", nested(payload, "manualOverride").get("action"));
        assertEquals(true, nested(payload, "manualOverride").get("active"));
        assertEquals(true, nested(payload, "acknowledgement").get("active"));
        assertEquals("ALERT", nested(payload, "acknowledgement").get("incidentStatus"));
        // 运维信息（操作人、工单、备注）只经 ADMIN / OPS 的接口读取，不进全局推送
        for (String section : List.of("manualOverride", "acknowledgement")) {
            for (String field : List.of("operator", "note", "ticketId")) {
                assertFalse(nested(payload, section).containsKey(field), section + "." + field);
            }
        }
        org.junit.jupiter.api.Assertions.assertFalse(payload.toString().contains("ops-amy"));
        org.junit.jupiter.api.Assertions.assertFalse(payload.toString().contains("INC-42"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> nested(Map<String, Object> payload, String key) {
        return (Map<String, Object>) payload.get(key);
    }

    private DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot(long updatedAt) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                "ALERT",
                true,
                "P2",
                "source degraded",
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
                List.of("source degraded"),
                updatedAt,
                "MITIGATING",
                "phase=MITIGATING,status=ALERT,source degraded,acknowledged",
                updatedAt,
                false);
    }
}
