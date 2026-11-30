package com.crypto.api.service;

import java.util.ArrayList;
import java.util.List;

final class DqIncidentLifecycleTransitions {

    private DqIncidentLifecycleTransitions() {
    }

    static LifecycleState transition(
            DqIncidentMonitorService.DqIncidentSnapshot previous,
            DqIncidentMonitorService.DqIncidentSnapshot current,
            DqIncidentMonitorService.DqRemediationPlan remediationPlan,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride,
            DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement,
            long now) {
        String previousStatus = previous == null ? "CLOSED" : defaultIfBlank(previous.lifecycleStatus(), "CLOSED");
        boolean signalActive = current != null
                && !"PASS".equalsIgnoreCase(current.status())
                && !"STARTING".equalsIgnoreCase(current.status());
        boolean remediationActive = remediationPlan != null && remediationPlan.active();
        boolean manualActive = manualOverride != null && manualOverride.active();
        boolean acknowledged = acknowledgement != null && acknowledgement.active();

        String nextStatus;
        if (remediationActive || manualActive) {
            nextStatus = "MITIGATING";
        } else if (current != null && "STARTING".equalsIgnoreCase(current.status()) && previous != null) {
            nextStatus = "MITIGATING".equalsIgnoreCase(previousStatus) ? "OPEN" : previousStatus;
        } else if (signalActive) {
            nextStatus = "OPEN";
        } else if ("OPEN".equalsIgnoreCase(previousStatus) || "MITIGATING".equalsIgnoreCase(previousStatus)) {
            nextStatus = "RECOVERING";
        } else {
            nextStatus = "CLOSED";
        }

        long updatedAt = previous != null
                && nextStatus.equalsIgnoreCase(previous.lifecycleStatus())
                ? previous.lifecycleUpdatedAt()
                : now;
        String reason = buildLifecycleReason(nextStatus, current, remediationPlan, manualOverride, acknowledged);
        boolean operatorActionRequired = ("OPEN".equalsIgnoreCase(nextStatus) || "MITIGATING".equalsIgnoreCase(nextStatus))
                && !acknowledged;
        return new LifecycleState(nextStatus, reason, updatedAt, operatorActionRequired);
    }

    private static String buildLifecycleReason(String lifecycleStatus,
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            DqIncidentMonitorService.DqRemediationPlan remediationPlan,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride,
            boolean acknowledged) {
        List<String> reasons = new ArrayList<>();
        reasons.add("phase=" + lifecycleStatus);
        if (snapshot != null) {
            reasons.add("status=" + snapshot.status());
            if (!snapshot.statusReason().isBlank()) {
                reasons.add(snapshot.statusReason());
            }
        }
        if (remediationPlan != null && remediationPlan.active()) {
            reasons.add("remediation=" + remediationPlan.action());
        }
        if (manualOverride != null && manualOverride.active()) {
            reasons.add("manualOverride=" + manualOverride.operator());
        }
        reasons.add(acknowledged ? "acknowledged" : "ack-pending");
        return String.join(",", reasons);
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    record LifecycleState(
            String status,
            String reason,
            long updatedAt,
            boolean operatorActionRequired) {
    }
}
