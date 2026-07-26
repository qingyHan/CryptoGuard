package com.crypto.api.service;

record DqStateSubmissionResult(
        boolean currentStatePersisted,
        boolean remediationAuditRequired,
        boolean remediationAuditPersisted,
        DqBroadcastResult broadcastResult) {
}
