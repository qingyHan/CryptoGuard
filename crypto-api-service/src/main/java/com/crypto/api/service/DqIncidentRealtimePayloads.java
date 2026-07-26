package com.crypto.api.service;

import java.util.LinkedHashMap;
import java.util.Map;

final class DqIncidentRealtimePayloads {

    private DqIncidentRealtimePayloads() {
    }

    static Map<String, Object> realtimePayload(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            Map<String, Object> remediationPayload,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride,
            DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement,
            String triggerType) {
        Map<String, Object> payload = new LinkedHashMap<>(snapshot.toMap());
        payload.put("type", "DQ_INCIDENT");
        String normalizedTriggerType = stringValue(triggerType);
        if (!normalizedTriggerType.isBlank()) {
            payload.put("triggerType", normalizedTriggerType);
        }
        payload.put("remediation", remediationPayload);
        payload.put("manualOverride", manualOverride == null
                ? DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured").toMap()
                : manualOverride.toMap());
        payload.put("acknowledgement", acknowledgement == null
                ? DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged").toMap()
                : acknowledgement.toMap());
        return payload;
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
