package com.crypto.api.service;

import com.crypto.common.control.DqRemediationMeasure;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DqIncidentGapReportPayloads {

    private DqIncidentGapReportPayloads() {
    }

    static Map<String, Object> gapReport(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            DqIncidentMonitorService.DqRemediationPlan remediationPlan,
            long generatedAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", snapshot == null ? "UNKNOWN" : snapshot.status());
        payload.put("windowMinutes", snapshot == null ? 0 : snapshot.windowMinutes());
        payload.put("recentQuarantinedEvents", snapshot == null ? 0L : snapshot.recentQuarantinedEvents());
        payload.put("affectedSymbols", snapshot == null ? 0L : snapshot.affectedSymbols());
        payload.put("affectedSources", snapshot == null ? 0L : snapshot.affectedSources());
        payload.put("topExchange", snapshot == null ? "" : snapshot.topExchange());
        payload.put("topReasonCode", snapshot == null ? "" : snapshot.topReasonCode());
        payload.put("latestQuarantinedAt", snapshot == null ? null : snapshot.latestQuarantinedAt());
        payload.put("impactedSymbols", remediationPlan == null ? List.of() : remediationPlan.impactedSymbols());
        payload.put("suppressedSymbols", remediationPlan == null ? List.of() : remediationPlan.suppressedSymbols());
        payload.put("replayRecommended", snapshot != null && snapshot.recentQuarantinedEvents() > 0);
        payload.put("recommendedReplayScope", recommendedReplayScope(snapshot, remediationPlan));
        payload.put("generatedAt", generatedAt);
        return payload;
    }

    static Map<String, Object> autoSuppressionState(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            DqIncidentMonitorService.DqRemediationPlan remediationPlan,
            boolean enabled,
            double configuredScoreThreshold,
            long configuredCooldownMs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        double threshold = Math.max(0.01d, configuredScoreThreshold);
        boolean scoreTriggered = DqIncidentAutoRemediationPlans.hasLowDqScore(snapshot, threshold);
        payload.put("enabled", enabled);
        payload.put("active", remediationPlan != null && remediationPlan.active());
        payload.put("scoreTriggered", scoreTriggered);
        payload.put("scoreThreshold", threshold);
        payload.put("minRejectedDqScore", snapshot == null ? null : snapshot.minRejectedDqScore());
        payload.put("cooldownMs", Math.max(60_000L, configuredCooldownMs));
        payload.put("expireAt", remediationPlan == null ? 0L : remediationPlan.expireAt());
        return payload;
    }

    private static Map<String, Object> recommendedReplayScope(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            DqIncidentMonitorService.DqRemediationPlan remediationPlan) {
        Map<String, Object> scope = new LinkedHashMap<>();
        List<DqRemediationMeasure> targets = remediationPlan == null ? List.of() : remediationPlan.measures().stream()
                .filter(measure -> measure.kind() != DqRemediationMeasure.Kind.REDUCE_LOAD).toList();
        List<String> exchanges = targets.stream().map(DqRemediationMeasure::exchange).distinct().toList();
        scope.put("exchange", exchanges.size() > 1 ? null : exchanges.size() == 1 ? exchanges.getFirst()
                : snapshot == null ? "" : snapshot.topExchange());
        scope.put("symbols", exchanges.size() > 1 || remediationPlan == null ? List.of() : remediationPlan.suppressedSymbols());
        scope.put("scopes", targets);
        scope.put("windowMinutes", snapshot == null ? 0 : snapshot.windowMinutes());
        scope.put("reasonCode", snapshot == null ? "" : snapshot.topReasonCode());
        return scope;
    }
}
