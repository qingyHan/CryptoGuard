package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import com.crypto.common.utils.SymbolUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

final class DqIncidentAutoRemediationPlans {
    private DqIncidentAutoRemediationPlans() {}

    static boolean shouldQueryImpactedSymbols(DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            boolean remediationEnabled, double scoreSuppressionThreshold) {
        return remediationEnabled && pressure(snapshot, scoreSuppressionThreshold) == DqRemediationEvidence.Pressure.ACTIVE
                && !normalizeExchange(snapshot.topExchange()).isBlank();
    }

    static DqIncidentMonitorService.DqRemediationPlan buildAutoPlan(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot, List<Map<String, Object>> impactedSymbols,
            boolean remediationEnabled, long holdMs, int symbolLimit, double scoreSuppressionThreshold, long now) {
        return buildAutoPlan(snapshot, impactedSymbols, remediationEnabled, holdMs, symbolLimit,
                scoreSuppressionThreshold, now, true);
    }

    static DqIncidentMonitorService.DqRemediationPlan buildAutoPlan(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot, List<Map<String, Object>> impactedSymbols,
            boolean remediationEnabled, long holdMs, int symbolLimit, double scoreSuppressionThreshold,
            long now, boolean impactedSymbolsAvailable) {
        Objects.requireNonNull(snapshot, "Incident snapshot is required");
        long expireAt = now + Math.max(60_000L, holdMs);
        var pressure = remediationEnabled ? pressure(snapshot, scoreSuppressionThreshold)
                : DqRemediationEvidence.Pressure.DISABLED;
        String exchange = normalizeExchange(snapshot.topExchange());
        boolean targetsValid = impactedSymbolsAvailable && impactedSymbols != null && impactedSymbols.stream()
                .allMatch(row -> row != null && row.get("std_symbol") instanceof String symbol && !symbol.isBlank());
        List<Map<String, Object>> rows = targetsValid && pressure == DqRemediationEvidence.Pressure.ACTIVE
                ? List.copyOf(impactedSymbols) : List.of();
        List<String> symbols = rows.stream().map(row -> row.get("std_symbol"))
                .filter(String.class::isInstance).map(String.class::cast).filter(symbol -> !symbol.isBlank())
                .map(SymbolUtils::normalizeSymbol).distinct().toList();
        var targets = pressure != DqRemediationEvidence.Pressure.ACTIVE ? DqRemediationEvidence.Targets.NOT_REQUIRED
                : !targetsValid || exchange.isBlank() ? DqRemediationEvidence.Targets.UNAVAILABLE
                : symbols.isEmpty() ? DqRemediationEvidence.Targets.EMPTY : DqRemediationEvidence.Targets.OBSERVED;
        List<DqRemediationMeasure> measures = new ArrayList<>();
        if (pressure == DqRemediationEvidence.Pressure.ACTIVE) {
            boolean alert = "ALERT".equalsIgnoreCase(snapshot.status());
            if (alert) measures.add(new DqRemediationMeasure(DqRemediationMeasure.Kind.REDUCE_LOAD, "", List.of(), now, expireAt));
            if (targets == DqRemediationEvidence.Targets.OBSERVED) {
                measures.add(new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS, exchange, symbols, now, expireAt));
                if (alert && symbols.size() >= Math.max(1, Math.min(symbolLimit, 10))) {
                    measures.add(new DqRemediationMeasure(DqRemediationMeasure.Kind.PAUSE_EXCHANGE, exchange, List.of(), now, expireAt));
                }
            }
        }
        String reason = "dqIncident=" + snapshot.status() + ",pressure=" + pressure + ",targets=" + targets
                + ",exchange=" + exchange + ",topReason=" + snapshot.topReasonCode()
                + (hasLowDqScore(snapshot, scoreSuppressionThreshold) ? ",lowDqScore=" + snapshot.minRejectedDqScore() : "");
        if (pressure == DqRemediationEvidence.Pressure.INACTIVE) reason = "stable";
        if (pressure == DqRemediationEvidence.Pressure.UNKNOWN) reason = snapshot.statusReason();
        return new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION, measures, reason, snapshot.status(), now, now, expireAt),
                snapshot.statusReason(), snapshot.recentQuarantinedEvents(), snapshot.topReasonCode(), rows,
                DqIncidentMonitorService.RemediationOrigin.AUTOMATIC, new DqRemediationEvidence(pressure, targets, exchange));
    }

    private static DqRemediationEvidence.Pressure pressure(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot, double threshold) {
        Objects.requireNonNull(snapshot, "Incident snapshot is required");
        if ("UNKNOWN".equalsIgnoreCase(snapshot.status()) || "STARTING".equalsIgnoreCase(snapshot.status())) {
            return DqRemediationEvidence.Pressure.UNKNOWN;
        }
        if (snapshot.recentQuarantinedEvents() == 0L) return DqRemediationEvidence.Pressure.INACTIVE;
        if (snapshot.recentQuarantinedEvents() < 0L) return DqRemediationEvidence.Pressure.UNKNOWN;
        if (snapshot.recentQuarantinedEvents() >= snapshot.warningThreshold() || hasLowDqScore(snapshot, threshold)) {
            return DqRemediationEvidence.Pressure.ACTIVE;
        }
        Double score = snapshot.minRejectedDqScore();
        return score == null || !Double.isFinite(score) || score < 0d || score > 1d
                ? DqRemediationEvidence.Pressure.UNKNOWN : DqRemediationEvidence.Pressure.INACTIVE;
    }

    static boolean hasLowDqScore(DqIncidentMonitorService.DqIncidentSnapshot snapshot, double threshold) {
        return snapshot != null && hasLowDqScore(snapshot.recentQuarantinedEvents(), snapshot.minRejectedDqScore(), threshold);
    }

    static boolean hasLowDqScore(long recentQuarantinedEvents, Double minRejectedDqScore, double threshold) {
        return recentQuarantinedEvents > 0L && minRejectedDqScore != null && Double.isFinite(minRejectedDqScore)
                && minRejectedDqScore >= 0d && minRejectedDqScore <= Math.max(0.01d, threshold);
    }

    private static String normalizeExchange(String exchange) {
        return exchange == null ? "" : exchange.trim().toUpperCase(Locale.ROOT);
    }
}
