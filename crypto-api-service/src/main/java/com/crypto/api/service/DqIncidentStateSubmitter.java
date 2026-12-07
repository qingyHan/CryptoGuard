package com.crypto.api.service;

import com.crypto.api.port.outbound.RealtimeEventPublisher;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

@Slf4j
final class DqIncidentStateSubmitter {

    private static final String REMEDIATION_AUDIT_REDIS_KEY = "monitor:dq:remediation:audit";

    private final DqIncidentCurrentStateStore currentStateStore;
    private final DqIncidentAuditHistoryStore auditHistoryStore;
    private final RealtimeEventPublisher webSocketPushService;

    DqIncidentStateSubmitter(
            DqIncidentCurrentStateStore currentStateStore,
            DqIncidentAuditHistoryStore auditHistoryStore,
            RealtimeEventPublisher webSocketPushService) {
        this.currentStateStore = currentStateStore;
        this.auditHistoryStore = auditHistoryStore;
        this.webSocketPushService = webSocketPushService;
    }

    DqStateSubmissionResult submit(DqStateSubmissionRequest request) {
        boolean remediationAuditRequired = requiresAudit(request.previousPlan(), request.remediationPlan());
        if (!persistCurrentStateSafely(request)) {
            return new DqStateSubmissionResult(
                    false,
                    remediationAuditRequired,
                    false,
                    new DqBroadcastResult(false, false));
        }

        DqAuditResult auditResult = persistRemediationAuditIfNeeded(request);
        DqBroadcastResult broadcastResult = request.broadcastIncident()
                ? publishRealtimePayload(request.realtimePayload(), request.broadcastSystemMessage(), request.triggerType())
                : new DqBroadcastResult(false, false);
        return new DqStateSubmissionResult(
                true,
                auditResult.required(),
                auditResult.persisted(),
                broadcastResult);
    }

    private boolean persistCurrentStateSafely(DqStateSubmissionRequest request) {
        try {
            currentStateStore.persistSnapshot(request.snapshotPayload());
            currentStateStore.persistRemediation(request.remediationPayload(), request.remediationPlan().expireAt());
            currentStateStore.persistGapReport(request.gapReportPayload());
            return true;
        } catch (Exception ex) {
            log.warn("Persist DQ incident current state failed: triggerType={}, reason={}, detail={}",
                    request.triggerType(),
                    FailureDiagnostics.exceptionType(ex),
                    FailureDiagnostics.exceptionMessage(ex));
            return false;
        }
    }

    private DqAuditResult persistRemediationAuditIfNeeded(DqStateSubmissionRequest request) {
        if (!requiresAudit(request.previousPlan(), request.remediationPlan())) {
            return new DqAuditResult(false, false);
        }
        Map<String, Object> payload = DqIncidentAuditPayloads.remediationAuditPayload(
                request.previousPlan(),
                request.remediationPlan(),
                request.triggerType(),
                request.manualOverride());
        return new DqAuditResult(
                true,
                auditHistoryStore.append(
                        REMEDIATION_AUDIT_REDIS_KEY,
                        payload,
                        request.remediationAuditLimit(),
                        "remediation"));
    }

    private DqBroadcastResult publishRealtimePayload(Map<String, Object> payload,
            boolean broadcastSystemMessage,
            String triggerType) {
        boolean incidentBroadcasted = false;
        try {
            webSocketPushService.pushDqIncident(payload);
            incidentBroadcasted = true;
        } catch (Exception ex) {
            log.warn("Failed to publish DQ incident realtime payload: triggerType={}, reason={}",
                    triggerType,
                    FailureDiagnostics.exceptionType(ex));
            return new DqBroadcastResult(false, false);
        }
        boolean systemMessageBroadcasted = false;
        if (broadcastSystemMessage) {
            try {
                webSocketPushService.broadcastSystemMessage(payload);
                systemMessageBroadcasted = true;
            } catch (Exception ex) {
                log.warn("Failed to publish DQ incident system message: triggerType={}, reason={}",
                        triggerType,
                        FailureDiagnostics.exceptionType(ex));
            }
        }
        return new DqBroadcastResult(incidentBroadcasted, systemMessageBroadcasted);
    }

    private boolean requiresAudit(DqIncidentMonitorService.DqRemediationPlan previousPlan,
            DqIncidentMonitorService.DqRemediationPlan currentPlan) {
        if (previousPlan == null) {
            return currentPlan != null && currentPlan.active();
        }
        if (currentPlan == null) {
            return previousPlan.active();
        }
        return previousPlan.active() != currentPlan.active()
                || !previousPlan.measures().equals(currentPlan.measures())
                || !previousPlan.evidence().equals(currentPlan.evidence())
                || previousPlan.origin() != currentPlan.origin()
                || !stringValue(previousPlan.incidentStatus()).equalsIgnoreCase(stringValue(currentPlan.incidentStatus()))
                || !stringValue(previousPlan.action()).equalsIgnoreCase(stringValue(currentPlan.action()))
                || !stringValue(previousPlan.scope()).equalsIgnoreCase(stringValue(currentPlan.scope()))
                || !stringValue(previousPlan.exchange()).equalsIgnoreCase(stringValue(currentPlan.exchange()))
                || previousPlan.forceLoadShedding() != currentPlan.forceLoadShedding()
                || previousPlan.pauseExchange() != currentPlan.pauseExchange()
                || !previousPlan.suppressedSymbols().equals(currentPlan.suppressedSymbols());
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
