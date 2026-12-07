package com.crypto.api.service;

import java.util.concurrent.atomic.AtomicReference;

/** 上次成功发布的事件及人工到期审计上下文；执行控制由 Redis 维护。 */
final class DqIncidentRuntimeState {

    private final DqIncidentMonitorService.DqIncidentSnapshot defaultSnapshot;
    private final DqIncidentMonitorService.DqManualOverrideSnapshot defaultManualOverride;
    private final AtomicReference<DqIncidentMonitorService.DqIncidentSnapshot> latestSnapshot;
    private final AtomicReference<DqIncidentMonitorService.DqManualOverrideSnapshot> previousManualOverrideForAudit;

    private volatile long lastBroadcastAtMs = 0L;
    private volatile String lastBroadcastStatus = "STARTING";

    DqIncidentRuntimeState(
            DqIncidentMonitorService.DqIncidentSnapshot defaultSnapshot,
            DqIncidentMonitorService.DqManualOverrideSnapshot defaultManualOverride) {
        this.defaultSnapshot = defaultSnapshot;
        this.defaultManualOverride = defaultManualOverride;
        this.latestSnapshot = new AtomicReference<>(defaultSnapshot);
        this.previousManualOverrideForAudit = new AtomicReference<>(defaultManualOverride);
    }

    DqIncidentMonitorService.DqIncidentSnapshot currentSnapshot() {
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = latestSnapshot.get();
        return snapshot == null ? defaultSnapshot : snapshot;
    }

    DqIncidentMonitorService.DqManualOverrideSnapshot previousManualOverrideForAudit() {
        DqIncidentMonitorService.DqManualOverrideSnapshot snapshot = previousManualOverrideForAudit.get();
        return snapshot == null ? defaultManualOverride : snapshot;
    }

    void observeManualOverrideForAudit(DqIncidentMonitorService.DqManualOverrideSnapshot snapshot) {
        previousManualOverrideForAudit.set(snapshot == null ? defaultManualOverride : snapshot);
    }

    void publishSnapshot(DqIncidentMonitorService.DqIncidentSnapshot snapshot) {
        latestSnapshot.set(snapshot == null ? defaultSnapshot : snapshot);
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
