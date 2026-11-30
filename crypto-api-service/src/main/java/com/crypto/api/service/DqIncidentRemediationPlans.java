package com.crypto.api.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DqIncidentRemediationPlans {

    private DqIncidentRemediationPlans() {
    }

    static DqIncidentMonitorService.DqRemediationPlan resolveEffectivePlan(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            DqIncidentMonitorService.DqRemediationPlan autoPlan,
            DqIncidentMonitorService.DqRemediationPlan previousPlan,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride,
            boolean remediationEnabled,
            long now) {
        if (manualOverride == null || !manualOverride.active() || manualOverride.expireAt() <= now) {
            boolean evidencePending = snapshot != null
                    && ("UNKNOWN".equals(snapshot.status()) || "STARTING".equals(snapshot.status()));
            if (remediationEnabled && !autoPlan.active() && evidencePending && previousPlan != null
                    && previousPlan.active() && previousPlan.origin() == DqIncidentMonitorService.RemediationOrigin.AUTOMATIC
                    && previousPlan.expireAt() > now) {
                return new DqIncidentMonitorService.DqRemediationPlan(
                        true, previousPlan.action(), previousPlan.scope(), snapshot.status(), previousPlan.exchange(),
                        previousPlan.suppressedSymbols(), previousPlan.forceLoadShedding(), previousPlan.pauseExchange(),
                        previousPlan.reason(), snapshot.statusReason(), previousPlan.recentQuarantinedEvents(),
                        previousPlan.topReasonCode(), previousPlan.expireAt() - now, previousPlan.updatedAt(),
                        previousPlan.expireAt(), previousPlan.impactedSymbols(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC);
            }
            return autoPlan;
        }
        long ttlMs = manualOverride.expireAt() - now;
        List<Map<String, Object>> impactedSymbols = manualOverride.suppressedSymbols().stream()
                .map(symbol -> {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("std_symbol", symbol);
                    payload.put("rejected_count", snapshot == null ? 0L : snapshot.recentQuarantinedEvents());
                    return payload;
                })
                .toList();
        return new DqIncidentMonitorService.DqRemediationPlan(
                true,
                manualOverride.action(),
                manualOverride.scope(),
                snapshot == null ? "MANUAL" : snapshot.status(),
                manualOverride.exchange(),
                manualOverride.suppressedSymbols(),
                manualOverride.forceLoadShedding(),
                manualOverride.pauseExchange(),
                buildManualOverrideReason(manualOverride),
                snapshot == null ? defaultIfBlank(manualOverride.note(), "manual-override") : snapshot.statusReason(),
                snapshot == null ? 0L : snapshot.recentQuarantinedEvents(),
                snapshot == null ? "" : snapshot.topReasonCode(),
                ttlMs,
                now,
                manualOverride.expireAt(),
                impactedSymbols,
                DqIncidentMonitorService.RemediationOrigin.MANUAL);
    }

    private static String buildManualOverrideReason(DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride) {
        List<String> reasons = new ArrayList<>();
        reasons.add("manualOverride=" + manualOverride.action());
        if (!manualOverride.exchange().isBlank()) {
            reasons.add("exchange=" + manualOverride.exchange());
        }
        if (!manualOverride.operator().isBlank()) {
            reasons.add("operator=" + manualOverride.operator());
        }
        if (!manualOverride.ticketId().isBlank()) {
            reasons.add("ticket=" + manualOverride.ticketId());
        }
        if (!manualOverride.note().isBlank()) {
            reasons.add(manualOverride.note());
        }
        return String.join(",", reasons);
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
