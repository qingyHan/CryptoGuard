package com.crypto.api.service;

import java.util.concurrent.atomic.AtomicReference;

final class DqIncidentRuntimeState {

    private final DqIncidentMonitorService.DqIncidentSnapshot defaultSnapshot;
    private final DqIncidentMonitorService.DqRemediationPlan defaultRemediationPlan;
    private final DqIncidentMonitorService.DqManualOverrideSnapshot defaultManualOverride;
    private final DqIncidentMonitorService.DqIncidentAcknowledgement defaultAcknowledgement;
    private final AtomicReference<DqIncidentMonitorService.DqIncidentSnapshot> latestSnapshot;
    private final AtomicReference<DqIncidentMonitorService.DqRemediationPlan> latestRemediationPlan;
    private final AtomicReference<DqIncidentMonitorService.DqManualOverrideSnapshot> latestManualOverride;
    private final AtomicReference<DqIncidentMonitorService.DqIncidentAcknowledgement> latestAcknowledgement;

    private volatile long lastBroadcastAtMs = 0L;
    private volatile String lastBroadcastStatus = "STARTING";

    DqIncidentRuntimeState(
            DqIncidentMonitorService.DqIncidentSnapshot defaultSnapshot,
            DqIncidentMonitorService.DqRemediationPlan defaultRemediationPlan,
            DqIncidentMonitorService.DqManualOverrideSnapshot defaultManualOverride,
            DqIncidentMonitorService.DqIncidentAcknowledgement defaultAcknowledgement) {
        this.defaultSnapshot = defaultSnapshot;
        this.defaultRemediationPlan = defaultRemediationPlan;
        this.defaultManualOverride = defaultManualOverride;
        this.defaultAcknowledgement = defaultAcknowledgement;
        this.latestSnapshot = new AtomicReference<>(defaultSnapshot);
        this.latestRemediationPlan = new AtomicReference<>(defaultRemediationPlan);
        this.latestManualOverride = new AtomicReference<>(defaultManualOverride);
        this.latestAcknowledgement = new AtomicReference<>(defaultAcknowledgement);
    }

    DqIncidentMonitorService.DqIncidentSnapshot currentSnapshot() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = latestSnapshot.get();
        return snapshot == null ? defaultSnapshot : snapshot;
    }

    DqIncidentMonitorService.DqRemediationPlan currentRemediationPlan() {
        DqIncidentMonitorService.DqRemediationPlan plan = latestRemediationPlan.get();
        return plan == null ? defaultRemediationPlan : plan;
    }

    DqIncidentMonitorService.DqManualOverrideSnapshot currentManualOverride() {
        DqIncidentMonitorService.DqManualOverrideSnapshot snapshot = latestManualOverride.get();
        return snapshot == null ? defaultManualOverride : snapshot;
    }

    DqIncidentMonitorService.DqIncidentAcknowledgement currentAcknowledgement() {
        DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement = latestAcknowledgement.get();
        return acknowledgement == null ? defaultAcknowledgement : acknowledgement;
    }

    void publishManualOverride(DqIncidentMonitorService.DqManualOverrideSnapshot snapshot) {
        latestManualOverride.set(snapshot == null ? defaultManualOverride : snapshot);
    }

    void publishAcknowledgement(DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement) {
        latestAcknowledgement.set(acknowledgement == null ? defaultAcknowledgement : acknowledgement);
    }

    void publishCommittedState(
            DqIncidentMonitorService.DqIncidentSnapshot snapshot,
            DqIncidentMonitorService.DqRemediationPlan remediationPlan,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride,
            DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement) {
        latestSnapshot.set(snapshot == null ? defaultSnapshot : snapshot);
        latestRemediationPlan.set(remediationPlan == null ? defaultRemediationPlan : remediationPlan);
        publishManualOverride(manualOverride);
        publishAcknowledgement(acknowledgement);
    }

    boolean shouldBroadcast(DqIncidentMonitorService.DqIncidentSnapshot snapshot, long cooldownMs) {
        if (snapshot == null) {
            return false;
        }
        if ("UNKNOWN".equalsIgnoreCase(snapshot.status())) {
            return false;
        }
        if (!snapshot.status().equalsIgnoreCase(lastBroadcastStatus)) {
            return true;
        }
        return snapshot.escalated() && (snapshot.updatedAt() - lastBroadcastAtMs) >= Math.max(60_000L, cooldownMs);
    }

    void markBroadcasted(DqIncidentMonitorService.DqIncidentSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        lastBroadcastAtMs = snapshot.updatedAt();
        lastBroadcastStatus = snapshot.status();
    }
}
