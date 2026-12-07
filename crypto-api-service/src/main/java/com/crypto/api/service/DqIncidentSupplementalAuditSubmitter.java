package com.crypto.api.service;

import java.util.Map;

final class DqIncidentSupplementalAuditSubmitter {

    private final DqIncidentAuditHistoryStore auditHistoryStore;

    DqIncidentSupplementalAuditSubmitter(DqIncidentAuditHistoryStore auditHistoryStore) {
        this.auditHistoryStore = auditHistoryStore;
    }

    DqAuditResult submitLifecycleAuditIfNeeded(
            String redisKey,
            int auditLimit,
            DqIncidentMonitorService.DqIncidentSnapshot previousSnapshot,
            DqIncidentMonitorService.DqIncidentSnapshot currentSnapshot,
            String triggerType) {
        if (currentSnapshot == null) {
            return new DqAuditResult(false, false);
        }
        if (!requiresLifecycleAudit(previousSnapshot, currentSnapshot)) {
            return new DqAuditResult(false, false);
        }
        Map<String, Object> payload = DqIncidentAuditPayloads.lifecycleAuditPayload(
                previousSnapshot,
                currentSnapshot,
                triggerType);
        return new DqAuditResult(
                true,
                auditHistoryStore.append(redisKey, payload, auditLimit, "incident lifecycle"));
    }

    DqAuditResult submitManualOverrideExpiryAuditIfNeeded(
            String redisKey,
            int auditLimit,
            DqIncidentMonitorService.DqManualOverrideSnapshot previousSnapshot,
            DqIncidentMonitorService.DqManualOverrideSnapshot currentSnapshot,
            boolean currentRecordPresent) {
        if (previousSnapshot == null
                || !previousSnapshot.active()
                || currentSnapshot == null || currentSnapshot.active()) {
            return new DqAuditResult(false, false);
        }
        long now = System.currentTimeMillis();
        boolean expired = currentRecordPresent ? DqIncidentAuditPayloads.isExpiredManualOverride(currentSnapshot)
                : previousSnapshot.expireAt() > 0L && previousSnapshot.expireAt() <= now;
        if (!expired) {
            return new DqAuditResult(false, false);
        }
        Map<String, Object> payload = DqIncidentAuditPayloads.manualOverrideAuditPayload(
                "MANUAL_EXPIRED",
                currentRecordPresent ? currentSnapshot : previousSnapshot,
                now);
        payload.put("active", false);
        payload.put("forceLoadShedding", false);
        payload.put("pauseExchange", false);
        return new DqAuditResult(
                true,
                auditHistoryStore.append(redisKey, payload, auditLimit, "manual override"));
    }

    private boolean requiresLifecycleAudit(
            DqIncidentMonitorService.DqIncidentSnapshot previousSnapshot,
            DqIncidentMonitorService.DqIncidentSnapshot currentSnapshot) {
        String previousLifecycle = previousSnapshot == null ? "" : stringValue(previousSnapshot.lifecycleStatus());
        String currentLifecycle = stringValue(currentSnapshot.lifecycleStatus());
        String previousStatus = previousSnapshot == null ? "" : stringValue(previousSnapshot.status());
        String currentStatus = stringValue(currentSnapshot.status());
        String previousReason = previousSnapshot == null ? "" : stringValue(previousSnapshot.lifecycleReason());
        String currentReason = stringValue(currentSnapshot.lifecycleReason());
        boolean previousOperatorActionRequired = previousSnapshot != null && previousSnapshot.operatorActionRequired();
        boolean currentOperatorActionRequired = currentSnapshot.operatorActionRequired();
        return !previousLifecycle.equalsIgnoreCase(currentLifecycle)
                || !previousStatus.equalsIgnoreCase(currentStatus)
                || !previousReason.equalsIgnoreCase(currentReason)
                || previousOperatorActionRequired != currentOperatorActionRequired;
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
