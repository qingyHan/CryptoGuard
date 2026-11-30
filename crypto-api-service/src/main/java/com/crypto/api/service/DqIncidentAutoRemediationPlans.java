package com.crypto.api.service;

import java.util.List;
import java.util.Map;

final class DqIncidentAutoRemediationPlans {

    private DqIncidentAutoRemediationPlans() {
    }

    static boolean shouldQueryImpactedSymbols(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            boolean remediationEnabled,
            double scoreSuppressionThreshold) {
        if (!remediationEnabled || snapshot == null || evidencePending(snapshot)
                || normalizeExchange(snapshot.topExchange()).isBlank()) {
            return false;
        }
        return hasQuarantinePressure(snapshot) || hasLowDqScore(snapshot, scoreSuppressionThreshold);
    }

    static DqIncidentMonitorService.DqRemediationPlan buildAutoPlan(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            List<Map<String, Object>> impactedSymbols,
            boolean remediationEnabled,
            long holdMs,
            int symbolLimit,
            double scoreSuppressionThreshold,
            long now) {
        return buildAutoPlan(
                snapshot,
                impactedSymbols,
                remediationEnabled,
                holdMs,
                symbolLimit,
                scoreSuppressionThreshold,
                now,
                true);
    }

    static DqIncidentMonitorService.DqRemediationPlan buildAutoPlan(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            List<Map<String, Object>> impactedSymbols,
            boolean remediationEnabled,
            long holdMs,
            int symbolLimit,
            double scoreSuppressionThreshold,
            long now,
            boolean impactedSymbolsAvailable) {
        long safeHoldMs = Math.max(60_000L, holdMs);
        int safeSymbolLimit = Math.max(1, Math.min(symbolLimit, 10));
        if (!remediationEnabled || snapshot == null) {
            return inactiveRemediationPlan(now, safeHoldMs, "disabled", snapshot == null ? "UNKNOWN" : snapshot.status());
        }
        if (evidencePending(snapshot)) {
            return inactiveRemediationPlan(now, safeHoldMs, stringValue(snapshot.statusReason()), snapshot.status());
        }

        String exchange = normalizeExchange(snapshot.topExchange());
        boolean lowDqScore = hasLowDqScore(snapshot, scoreSuppressionThreshold);
        boolean active = (hasQuarantinePressure(snapshot) || lowDqScore) && !exchange.isBlank();
        if (!active) {
            return inactiveRemediationPlan(now, safeHoldMs, "stable", snapshot.status());
        }

        List<Map<String, Object>> safeImpactedSymbols = impactedSymbols == null ? List.of() : impactedSymbols;
        List<String> suppressedSymbols = safeImpactedSymbols.stream()
                .map(row -> stringValue(row.get("std_symbol")))
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .toList();

        boolean forceLoadShedding = "ALERT".equalsIgnoreCase(snapshot.status());
        boolean pauseExchange = forceLoadShedding && suppressedSymbols.size() >= safeSymbolLimit;
        String action = pauseExchange
                ? "PAUSE_EXCHANGE_AND_REDUCE_LOAD"
                : (forceLoadShedding ? "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS" : "SUPPRESS_SYMBOLS");
        String reason = "dqIncident=" + snapshot.status()
                + ",exchange=" + exchange
                + ",topReason=" + (snapshot.topReasonCode().isBlank() ? "UNKNOWN" : snapshot.topReasonCode())
                + (lowDqScore ? ",lowDqScore=" + snapshot.minRejectedDqScore() : "")
                + (impactedSymbolsAvailable ? "" : ",impactedSymbols=unavailable");
        return new DqIncidentMonitorService.DqRemediationPlan(
                true,
                action,
                pauseExchange ? "EXCHANGE" : "SYMBOL",
                snapshot.status(),
                exchange,
                suppressedSymbols,
                forceLoadShedding,
                pauseExchange,
                reason,
                snapshot.statusReason(),
                snapshot.recentQuarantinedEvents(),
                snapshot.topReasonCode(),
                safeHoldMs,
                now,
                now + safeHoldMs,
                safeImpactedSymbols,
                DqIncidentMonitorService.RemediationOrigin.AUTOMATIC);
    }

    private static boolean hasQuarantinePressure(DqIncidentMonitorService.DqIncidentSnapshot snapshot) {
        return snapshot.recentQuarantinedEvents() >= snapshot.warningThreshold();
    }

    private static boolean evidencePending(DqIncidentMonitorService.DqIncidentSnapshot snapshot) {
        return "UNKNOWN".equalsIgnoreCase(snapshot.status()) || "STARTING".equalsIgnoreCase(snapshot.status());
    }

    static boolean hasLowDqScore(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            double scoreSuppressionThreshold) {
        return snapshot != null && hasLowDqScore(snapshot.recentQuarantinedEvents(), snapshot.minRejectedDqScore(),
                scoreSuppressionThreshold);
    }

    static boolean hasLowDqScore(long recentQuarantinedEvents, Double minRejectedDqScore, double scoreSuppressionThreshold) {
        return recentQuarantinedEvents > 0 && minRejectedDqScore != null && minRejectedDqScore >= 0d
                && minRejectedDqScore <= Math.max(0.01d, scoreSuppressionThreshold);
    }

    private static DqIncidentMonitorService.DqRemediationPlan inactiveRemediationPlan(long now, long holdMs, String reason, String incidentStatus) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                false,
                "NONE",
                "NONE",
                incidentStatus,
                "",
                List.of(),
                false,
                false,
                reason,
                reason,
                0L,
                "",
                Math.max(60_000L, holdMs),
                now,
                now + Math.max(60_000L, Math.min(holdMs, 300_000L)),
                List.of(),
                DqIncidentMonitorService.RemediationOrigin.AUTOMATIC);
    }

    private static String normalizeExchange(String exchange) {
        return exchange == null ? "" : exchange.trim().toUpperCase();
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
