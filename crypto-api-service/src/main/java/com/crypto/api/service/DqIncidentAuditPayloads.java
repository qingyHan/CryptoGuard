package com.crypto.api.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DqIncidentAuditPayloads {

    private DqIncidentAuditPayloads() {
    }

    static Map<String, Object> remediationAuditPayload(
            DqIncidentMonitorService.DqRemediationPlan previousPlan,
            DqIncidentMonitorService.DqRemediationPlan currentPlan,
            String triggerType,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride) {
        Map<String, Object> payload = new LinkedHashMap<>();
        String normalizedTriggerType = stringValue(triggerType);
        if (!normalizedTriggerType.isBlank()) {
            payload.put("triggerType", normalizedTriggerType);
        }
        appendManualOverrideExpiryContext(payload, manualOverride);
        payload.put("changeType", deriveAuditChangeType(previousPlan, currentPlan));
        payload.put("previousActive", previousPlan != null && previousPlan.active());
        payload.put("previousOrigin", previousPlan == null ? null : previousPlan.origin().name());
        payload.put("previousAction", previousPlan == null ? "NONE" : previousPlan.action());
        payload.put("previousScope", previousPlan == null ? "NONE" : previousPlan.scope());
        payload.put("previousExchange", previousPlan == null ? "" : previousPlan.exchange());
        payload.put("previousForceLoadShedding", previousPlan != null && previousPlan.forceLoadShedding());
        payload.put("previousPauseExchange", previousPlan != null && previousPlan.pauseExchange());
        payload.put("previousSuppressedSymbols", previousPlan == null ? List.of() : previousPlan.suppressedSymbols());
        payload.put("previousReason", previousPlan == null ? "" : previousPlan.reason());
        payload.put("previousMeasures", previousPlan == null ? List.of() : previousPlan.measures());
        payload.put("measures", currentPlan.measures());
        payload.put("protocolVersion", currentPlan.control().protocolVersion());
        payload.put("evidence", currentPlan.evidence());
        payload.put("active", currentPlan.active());
        payload.put("origin", currentPlan.origin().name());
        payload.put("action", currentPlan.action());
        payload.put("scope", currentPlan.scope());
        payload.put("exchange", currentPlan.exchange());
        payload.put("forceLoadShedding", currentPlan.forceLoadShedding());
        payload.put("pauseExchange", currentPlan.pauseExchange());
        payload.put("suppressedSymbols", currentPlan.suppressedSymbols());
        payload.put("suppressedSymbolCount",
                currentPlan.suppressedSymbols() == null ? 0 : currentPlan.suppressedSymbols().size());
        payload.put("reason", currentPlan.reason());
        payload.put("incidentReason", currentPlan.incidentReason());
        payload.put("incidentStatus", currentPlan.incidentStatus());
        payload.put("updatedAt", currentPlan.updatedAt());
        payload.put("expireAt", currentPlan.expireAt());
        return payload;
    }

    static Map<String, Object> lifecycleAuditPayload(
            DqIncidentMonitorService.DqIncidentSnapshot previousSnapshot,
            DqIncidentMonitorService.DqIncidentSnapshot currentSnapshot,
            String triggerType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        String previousLifecycle = previousSnapshot == null ? "" : stringValue(previousSnapshot.lifecycleStatus());
        String previousStatus = previousSnapshot == null ? "" : stringValue(previousSnapshot.status());
        String previousReason = previousSnapshot == null ? "" : stringValue(previousSnapshot.lifecycleReason());
        boolean previousOperatorActionRequired = previousSnapshot != null && previousSnapshot.operatorActionRequired();
        String normalizedTriggerType = stringValue(triggerType);
        if (!normalizedTriggerType.isBlank()) {
            payload.put("triggerType", normalizedTriggerType);
        }
        payload.put("previousLifecycleStatus", previousLifecycle);
        payload.put("lifecycleStatus", stringValue(currentSnapshot.lifecycleStatus()));
        payload.put("previousStatus", previousStatus);
        payload.put("status", stringValue(currentSnapshot.status()));
        payload.put("severity", currentSnapshot.severity());
        payload.put("previousReason", previousReason);
        payload.put("reason", currentSnapshot.lifecycleReason());
        payload.put("previousOperatorActionRequired", previousOperatorActionRequired);
        payload.put("operatorActionRequired", currentSnapshot.operatorActionRequired());
        payload.put("recentQuarantinedEvents", currentSnapshot.recentQuarantinedEvents());
        payload.put("topExchange", currentSnapshot.topExchange());
        payload.put("topReasonCode", currentSnapshot.topReasonCode());
        payload.put("updatedAt", currentSnapshot.lifecycleUpdatedAt());
        return payload;
    }

    static Map<String, Object> manualOverrideAuditPayload(
            String changeType,
            DqIncidentMonitorService.DqManualOverrideSnapshot snapshot,
            long auditAt) {
        Map<String, Object> payload = new LinkedHashMap<>(snapshot.toMap());
        payload.put("changeType", changeType);
        payload.put("auditAt", auditAt);
        return payload;
    }

    static boolean isExpiredManualOverride(DqIncidentMonitorService.DqManualOverrideSnapshot snapshot) {
        return snapshot != null
                && !snapshot.active()
                && snapshot.expireAt() > 0L
                && snapshot.expireAt() <= System.currentTimeMillis();
    }

    private static void appendManualOverrideExpiryContext(
            Map<String, Object> payload,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride) {
        boolean expired = isExpiredManualOverride(manualOverride);
        payload.put("manualOverrideExpired", expired);
        if (!expired) {
            return;
        }
        payload.put("recoveryReason", "manualOverrideExpired");
        payload.put("manualOverrideAction", manualOverride.action());
        payload.put("manualOverrideScope", manualOverride.scope());
        payload.put("manualOverrideExchange", manualOverride.exchange());
        payload.put("manualOverrideSuppressedSymbols", manualOverride.suppressedSymbols());
        payload.put("manualOverrideOperator", manualOverride.operator());
        payload.put("manualOverrideNote", manualOverride.note());
        payload.put("manualOverrideTicketId", manualOverride.ticketId());
        payload.put("manualOverrideUpdatedAt", manualOverride.updatedAt());
        payload.put("manualOverrideExpireAt", manualOverride.expireAt());
    }

    private static String deriveAuditChangeType(
            DqIncidentMonitorService.DqRemediationPlan previousPlan,
            DqIncidentMonitorService.DqRemediationPlan currentPlan) {
        boolean previousActive = previousPlan != null && previousPlan.active();
        boolean currentActive = currentPlan != null && currentPlan.active();
        if (!previousActive && currentActive) {
            return "ACTIVATED";
        }
        if (previousActive && !currentActive) {
            return "RECOVERED";
        }
        if (previousActive && currentActive) {
            return "UPDATED";
        }
        return "NOOP";
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
