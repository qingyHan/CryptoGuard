package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
        Objects.requireNonNull(snapshot, "Incident snapshot is required");
        if (manualOverride == null || !manualOverride.active() || manualOverride.expireAt() <= now) {
            return mergeAutomatic(autoPlan, previousPlan, remediationEnabled, now);
        }
        List<DqRemediationMeasure> measures = manualMeasures(manualOverride);
        return new DqIncidentMonitorService.DqRemediationPlan(new DqRemediationControl(
                DqRemediationControl.PROTOCOL_VERSION, measures, buildManualOverrideReason(manualOverride), snapshot.status(),
                manualOverride.updatedAt(), now, manualOverride.expireAt()), snapshot.statusReason(),
                snapshot.recentQuarantinedEvents(), snapshot.topReasonCode(), autoPlan.impactedSymbols(),
                DqIncidentMonitorService.RemediationOrigin.MANUAL,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, manualOverride.exchange()));
    }

    private static List<DqRemediationMeasure> manualMeasures(DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride) {
        List<DqRemediationMeasure> measures = new ArrayList<>();
        if (!manualOverride.suppressedSymbols().isEmpty()) measures.add(new DqRemediationMeasure(
                DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS, manualOverride.exchange(), manualOverride.suppressedSymbols(),
                manualOverride.updatedAt(), manualOverride.expireAt()));
        if (manualOverride.forceLoadShedding()) measures.add(new DqRemediationMeasure(
                DqRemediationMeasure.Kind.REDUCE_LOAD, "", List.of(), manualOverride.updatedAt(), manualOverride.expireAt()));
        if (manualOverride.pauseExchange()) measures.add(new DqRemediationMeasure(
                DqRemediationMeasure.Kind.PAUSE_EXCHANGE, manualOverride.exchange(), List.of(),
                manualOverride.updatedAt(), manualOverride.expireAt()));
        return List.copyOf(measures);
    }

    static boolean matchesManualIntent(DqIncidentMonitorService.DqRemediationPlan plan,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride, long now) {
        if (manualOverride.active() && manualOverride.expireAt() > now) {
            return plan.origin() == DqIncidentMonitorService.RemediationOrigin.MANUAL
                    && new java.util.HashSet<>(manualMeasures(manualOverride)).equals(new java.util.HashSet<>(plan.measures()));
        }
        return !plan.active() || plan.origin() != DqIncidentMonitorService.RemediationOrigin.MANUAL;
    }

    private static DqIncidentMonitorService.DqRemediationPlan mergeAutomatic(
            DqIncidentMonitorService.DqRemediationPlan proposed,
            DqIncidentMonitorService.DqRemediationPlan previous, boolean enabled, long now) {
        if (!enabled || proposed.evidence().pressure() == DqRemediationEvidence.Pressure.DISABLED
                || proposed.evidence().pressure() == DqRemediationEvidence.Pressure.INACTIVE) return proposed.effectiveAt(now);
        Map<DqRemediationMeasure.Key, DqRemediationMeasure> measures = new LinkedHashMap<>();
        if (previous != null && previous.origin() == DqIncidentMonitorService.RemediationOrigin.AUTOMATIC) {
            previous.measures().stream().filter(measure -> measure.isLive(now)).forEach(measure -> measures.put(measure.key(), measure));
        }
        if (proposed.evidence().pressure() == DqRemediationEvidence.Pressure.ACTIVE) {
            // 总体压力可独立决定降载；目标证据只决定对应交易所的抑制和暂停。
            measures.keySet().removeIf(key -> key.kind() == DqRemediationMeasure.Kind.REDUCE_LOAD);
            if (proposed.evidence().targets() == DqRemediationEvidence.Targets.OBSERVED) {
                measures.keySet().removeIf(key -> key.exchange().equals(proposed.evidence().exchange()));
            }
            proposed.measures().forEach(measure -> measures.put(measure.key(), measure));
        }
        List<DqRemediationMeasure> effective = List.copyOf(measures.values());
        long updatedAt = effective.stream().mapToLong(DqRemediationMeasure::issuedAt).max().orElse(proposed.updatedAt());
        long expireAt = effective.stream().mapToLong(DqRemediationMeasure::expireAt).max().orElse(proposed.expireAt());
        return new DqIncidentMonitorService.DqRemediationPlan(new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                effective, proposed.reason(), proposed.incidentStatus(), updatedAt, now, expireAt),
                proposed.incidentReason(), proposed.recentQuarantinedEvents(), proposed.topReasonCode(),
                proposed.impactedSymbols(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC, proposed.evidence());
    }

    private static String buildManualOverrideReason(DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride) {
        List<String> reasons = new ArrayList<>();
        reasons.add("manualOverride=" + manualOverride.action());
        if (!manualOverride.exchange().isBlank()) {
            reasons.add("exchange=" + manualOverride.exchange());
        }
        return String.join(",", reasons);
    }

}
