package com.crypto.api.service;

import java.util.Map;

record DqStateSubmissionRequest(
        Map<String, Object> snapshotPayload,
        Map<String, Object> remediationPayload,
        long remediationTtlMs,
        Map<String, Object> gapReportPayload,
        DqIncidentMonitorService.DqRemediationPlan previousPlan,
        DqIncidentMonitorService.DqRemediationPlan remediationPlan,
        DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride,
        Map<String, Object> realtimePayload,
        String triggerType,
        boolean broadcastIncident,
        boolean broadcastSystemMessage,
        int remediationAuditLimit) {
}
