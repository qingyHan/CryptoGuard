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
        payload.put("manualOverride", withoutOperatorDetails(manualOverride == null
                ? DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured").toMap()
                : manualOverride.toMap()));
        payload.put("acknowledgement", withoutOperatorDetails(acknowledgement == null
                ? DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("not-acknowledged").toMap()
                : acknowledgement.toMap()));
        return payload;
    }

    /**
     * 推送主题全局可见（市场数据质量不分租户），运维信息（操作人、备注、工单）只经 ADMIN / OPS 的接口读取
     * （FR-28，D4-A）。前端合并推送时，缺失的字段保留接口读到的值。
     */
    private static Map<String, Object> withoutOperatorDetails(Map<String, Object> section) {
        Map<String, Object> publicSection = new LinkedHashMap<>(section);
        publicSection.remove("operator");
        publicSection.remove("note");
        publicSection.remove("ticketId");
        return publicSection;
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
