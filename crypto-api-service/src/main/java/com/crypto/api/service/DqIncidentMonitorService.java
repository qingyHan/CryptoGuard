package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.MonitoringUtils;
import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.annotation.JsonFormat;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * DQ 隔离事件态监控服务。
 *
 * <p>将隔离事件爆量与 source health 退化合并成单一 incident 视图，
 * 为工作台、监控接口和 WebSocket 广播提供统一事实源。</p>
 */
@Slf4j
@Service
public class DqIncidentMonitorService {

    private static final String JOB_NAME = "dq-incident-monitor";
    private static final String EVIDENCE_READ_FAILURES = "crypto.dq.incident.evidence.read.failures";
    private static final String REMEDIATION_AUDIT_REDIS_KEY = "monitor:dq:remediation:audit";
    private static final String MANUAL_OVERRIDE_AUDIT_REDIS_KEY = "monitor:dq:remediation:manual:audit";
    private static final String INCIDENT_ACK_AUDIT_REDIS_KEY = "monitor:dq:incident:ack:audit";
    private static final String INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY = "monitor:dq:incident:lifecycle:audit";

    private final ClickHouseRepository clickHouseRepository;
    private final SourceHealthEvidenceService sourceHealthEvidenceService;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final DqIncidentCurrentStateStore currentStateStore;
    private final DqIncidentAuditHistoryStore auditHistoryStore;
    private final DqIncidentStateSubmitter stateSubmitter;
    private final DqIncidentSupplementalAuditSubmitter supplementalAuditSubmitter;
    private final DqIncidentRuntimeState runtimeState;
    private final Counter primaryEvidenceReadFailures;
    private final Counter sourceEvidenceReadFailures;
    private final Counter impactedTargetReadFailures;

    @Value("${crypto.monitor.dqIncidentWindowMinutes:15}")
    private int dqIncidentWindowMinutes = 15;

    @Value("${crypto.monitor.dqIncidentWarningCount:5}")
    private long dqIncidentWarningCount = 5L;

    @Value("${crypto.monitor.dqIncidentAlertCount:20}")
    private long dqIncidentAlertCount = 20L;

    @Value("${crypto.monitor.dqIncidentBroadcastCooldownMs:300000}")
    private long dqIncidentBroadcastCooldownMs = 300_000L;

    @Value("${crypto.monitor.dqIncidentSourceCoverageWarning:0.80}")
    private double dqIncidentSourceCoverageWarning = 0.80d;

    @Value("${crypto.monitor.dqRemediationEnabled:true}")
    private boolean dqRemediationEnabled = true;

    @Value("${crypto.monitor.dqRemediationHoldMs:300000}")
    private long dqRemediationHoldMs = 300_000L;

    @Value("${crypto.monitor.dqRemediationSymbolLimit:3}")
    private int dqRemediationSymbolLimit = 3;

    @Value("${crypto.monitor.dqRemediationScoreSuppressionThreshold:0.35}")
    private double dqRemediationScoreSuppressionThreshold = 0.35d;

    @Value("${crypto.monitor.dqRemediationRecoveryCooldownMs:120000}")
    private long dqRemediationRecoveryCooldownMs = 120_000L;

    @Value("${crypto.monitor.dqRemediationAuditLimit:50}")
    private int dqRemediationAuditLimit = 50;

    @Value("${crypto.monitor.dqManualOverrideAuditLimit:50}")
    private int dqManualOverrideAuditLimit = 50;

    @Value("${crypto.monitor.dqIncidentAckAuditLimit:50}")
    private int dqIncidentAckAuditLimit = 50;

    @Value("${crypto.monitor.dqIncidentLifecycleAuditLimit:50}")
    private int dqIncidentLifecycleAuditLimit = 50;

    @Value("${crypto.monitor.dqIncidentAckTtlMs:14400000}")
    private long dqIncidentAckTtlMs = 14_400_000L;

    @Value("${crypto.monitor.dqManualOverrideMaxHoldMs:21600000}")
    private long dqManualOverrideMaxHoldMs = 21_600_000L;

    public DqIncidentMonitorService(ClickHouseRepository clickHouseRepository,
            StringRedisTemplate stringRedisTemplate,
            SourceHealthEvidenceService sourceHealthEvidenceService,
            RealtimeEventPublisher webSocketPushService,
            ScheduledJobCoordinator scheduledJobCoordinator,
            MeterRegistry meterRegistry) {
        this.clickHouseRepository = clickHouseRepository;
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.primaryEvidenceReadFailures = meterRegistry.counter(EVIDENCE_READ_FAILURES, "stage", "primary");
        this.sourceEvidenceReadFailures = meterRegistry.counter(EVIDENCE_READ_FAILURES, "stage", "source");
        this.impactedTargetReadFailures = meterRegistry.counter(EVIDENCE_READ_FAILURES, "stage", "impacted_targets");
        this.currentStateStore = new DqIncidentCurrentStateStore(stringRedisTemplate);
        this.auditHistoryStore = new DqIncidentAuditHistoryStore(stringRedisTemplate);
        this.stateSubmitter = new DqIncidentStateSubmitter(currentStateStore, auditHistoryStore, webSocketPushService);
        this.supplementalAuditSubmitter = new DqIncidentSupplementalAuditSubmitter(auditHistoryStore);
        this.runtimeState = new DqIncidentRuntimeState(
                defaultSnapshot(),
                defaultManualOverride());
    }

    @Scheduled(fixedRateString = "${crypto.monitor.dqIncidentIntervalMs:60000}")
    public boolean refresh() {
        return scheduledJobCoordinator.run(JOB_NAME, this::refreshInternal);
    }

    public DqIncidentSnapshot getCurrentSnapshot() {
        return runtimeState.currentSnapshot();
    }

    public DqRemediationPlan getCurrentRemediationPlan() {
        // 控制键是执行事实源：部分写入和回执丢失后也须读取实际已生效的计划。
        DqRemediationPlan plan = currentStateStore.readRemediation();
        if (plan == null) return defaultRemediationPlan();
        return plan.effectiveAt(System.currentTimeMillis());
    }

    public DqManualOverrideSnapshot getCurrentManualOverride() {
        return loadManualOverrideState().snapshot();
    }

    public DqIncidentAcknowledgement getCurrentAcknowledgement() {
        return loadAcknowledgement();
    }

    public List<Map<String, Object>> getRecentRemediationAudits(int limit) {
        return auditHistoryStore.read(REMEDIATION_AUDIT_REDIS_KEY, limit, dqRemediationAuditLimit, "remediation");
    }

    public List<Map<String, Object>> getRecentManualOverrideAudits(int limit) {
        return auditHistoryStore.read(MANUAL_OVERRIDE_AUDIT_REDIS_KEY, limit, dqManualOverrideAuditLimit, "manual override");
    }

    public List<Map<String, Object>> getRecentAcknowledgementAudits(int limit) {
        return auditHistoryStore.read(INCIDENT_ACK_AUDIT_REDIS_KEY, limit, dqIncidentAckAuditLimit, "incident acknowledgement");
    }

    public List<Map<String, Object>> getRecentIncidentLifecycleAudits(int limit) {
        return auditHistoryStore.read(INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY, limit, dqIncidentLifecycleAuditLimit, "incident lifecycle");
    }

    public DqManualOverrideSnapshot applyManualOverride(DqManualOverrideCommand command) {
        var result = applyManualOverrideWithResult(command);
        requireConfirmedCurrentState(result.currentStateResult());
        return result.snapshot();
    }

    synchronized DqManualOverrideCommandResult applyManualOverrideWithResult(DqManualOverrideCommand command) {
        long now = System.currentTimeMillis();
        if (command == null) {
            throw new IllegalArgumentException("manual override command is required");
        }
        long holdMs = sanitizeManualOverrideHoldMs(command.holdMs());
        // 审计字段不回落为占位值：操作人、原因、工单缺失即拒绝。
        String operator = requireText(command.operator(), "operator");
        String note = requireText(command.note(), "note");
        String ticketId = requireText(command.ticketId(), "ticketId");
        String exchange = normalizeExchange(command.exchange());
        List<String> suppressedSymbols = toStringList(command.suppressedSymbols()).stream()
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .toList();
        boolean pauseExchange = command.pauseExchange();
        boolean forceLoadShedding = pauseExchange || command.forceLoadShedding();
        if (pauseExchange && exchange.isBlank()) {
            throw new IllegalArgumentException("exchange is required to pause an exchange");
        }
        if (!pauseExchange && !forceLoadShedding && suppressedSymbols.isEmpty()) {
            throw new IllegalArgumentException(
                    "manual override must pause an exchange, shed load or suppress at least one symbol");
        }
        String action = pauseExchange
                ? "PAUSE_EXCHANGE_AND_REDUCE_LOAD"
                : (forceLoadShedding ? (suppressedSymbols.isEmpty() ? "REDUCE_LOAD" : "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS") : "SUPPRESS_SYMBOLS");
        String scope = pauseExchange ? "EXCHANGE" : (suppressedSymbols.isEmpty() ? "GLOBAL" : "SYMBOL");

        DqManualOverrideSnapshot override = new DqManualOverrideSnapshot(
                true,
                action,
                scope,
                exchange,
                suppressedSymbols,
                forceLoadShedding,
                pauseExchange,
                operator,
                note,
                ticketId,
                now,
                now + holdMs);
        persistManualOverride(override);
        boolean auditPersisted = persistManualOverrideAudit("MANUAL_APPLIED", override);
        runtimeState.observeManualOverrideForAudit(override);
        DqCurrentStateResult currentStateResult = applyCurrentState("MANUAL_OVERRIDE_APPLIED");
        return new DqManualOverrideCommandResult(
                override,
                true,
                true,
                auditPersisted,
                currentStateResult);
    }

    public DqManualOverrideSnapshot releaseManualOverride(DqManualReleaseCommand command) {
        var result = releaseManualOverrideWithResult(command);
        requireConfirmedCurrentState(result.currentStateResult());
        return result.snapshot();
    }

    synchronized DqManualOverrideCommandResult releaseManualOverrideWithResult(DqManualReleaseCommand command) {
        long now = System.currentTimeMillis();
        if (command == null) {
            throw new IllegalArgumentException("manual release command is required");
        }
        String operator = requireText(command.operator(), "operator");
        String note = requireText(command.note(), "note");
        String ticketId = stringValue(command.ticketId());
        DqManualOverrideSnapshot current = getCurrentManualOverride();
        DqManualOverrideSnapshot released = new DqManualOverrideSnapshot(
                false,
                "NONE",
                "NONE",
                current.exchange(),
                List.of(),
                false,
                false,
                operator,
                note,
                ticketId,
                now,
                now + Math.max(60_000L, Math.min(dqRemediationHoldMs, 300_000L)));
        persistManualOverride(released);
        boolean auditPersisted = persistManualOverrideAudit("MANUAL_RELEASED", released);
        runtimeState.observeManualOverrideForAudit(released);
        DqCurrentStateResult currentStateResult = applyCurrentState("MANUAL_OVERRIDE_RELEASED");
        return new DqManualOverrideCommandResult(
                released,
                true,
                true,
                auditPersisted,
                currentStateResult);
    }

    public DqIncidentAcknowledgement acknowledgeIncident(DqIncidentAckCommand command) {
        var result = acknowledgeIncidentWithResult(command);
        requireConfirmedCurrentState(result.currentStateResult());
        return result.acknowledgement();
    }

    private static void requireConfirmedCurrentState(DqCurrentStateResult result) {
        if (!result.currentStatePersisted()) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE,
                    "请求可能已生效，但关联状态尚未确认；请刷新核对后再操作");
        }
    }

    synchronized DqIncidentAcknowledgementCommandResult acknowledgeIncidentWithResult(DqIncidentAckCommand command) {
        long now = System.currentTimeMillis();
        if (command == null) {
            throw new IllegalArgumentException("acknowledgement command is required");
        }
        long holdMs = sanitizeAcknowledgementHoldMs(command.holdMs());
        String operator = requireText(command.operator(), "operator");
        String note = requireText(command.note(), "note");
        String ticketId = stringValue(command.ticketId());
        DqIncidentSnapshot snapshot = runtimeState.currentSnapshot();
        if (snapshot == null || "STARTING".equalsIgnoreCase(snapshot.status())) {
            snapshot = evaluateCurrentIncident();
        }
        DqIncidentAcknowledgement acknowledgement = new DqIncidentAcknowledgement(
                true,
                operator,
                note,
                ticketId,
                snapshot.status(),
                snapshot.statusReason(),
                now,
                now + holdMs);
        persistAcknowledgement(acknowledgement);
        boolean auditPersisted = persistAcknowledgementAudit("ACKNOWLEDGED", acknowledgement);
        DqCurrentStateResult currentStateResult = applyCurrentState("INCIDENT_ACKNOWLEDGED");
        return new DqIncidentAcknowledgementCommandResult(
                acknowledgement,
                true,
                true,
                auditPersisted,
                currentStateResult);
    }

    DqIncidentSnapshot evaluateCurrentIncident() {
        int safeWindowMinutes = Math.max(1, Math.min(dqIncidentWindowMinutes, 24 * 60));
        long safeWarningCount = Math.max(0L, dqIncidentWarningCount);
        long safeAlertCount = Math.max(safeWarningCount, dqIncidentAlertCount);

        Map<String, Object> quarantineSummary;
        List<Map<String, Object>> topReasons;
        List<Map<String, Object>> topExchanges;
        Map<String, Object> sourceHealth;
        try {
            quarantineSummary = clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(safeWindowMinutes);
            topReasons = clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(safeWindowMinutes, 3);
            topExchanges = clickHouseRepository.queryDqQuarantineExchangeSummary(safeWindowMinutes, 3);
        } catch (RuntimeException ex) {
            recordEvidenceReadFailure(primaryEvidenceReadFailures);
            log.warn("Failed to evaluate DQ incident primary evidence: windowMinutes={}, reason={}",
                    safeWindowMinutes, FailureDiagnostics.exceptionType(ex));
            return primaryEvidenceUnavailableSnapshot(safeWindowMinutes, safeWarningCount, safeAlertCount, ex);
        }
        try {
            sourceHealth = sourceHealthEvidenceService.getSourceHealth(null);
        } catch (RuntimeException ex) {
            recordEvidenceReadFailure(sourceEvidenceReadFailures);
            log.warn("Failed to read DQ source evidence: reason={}", FailureDiagnostics.exceptionType(ex));
            sourceHealth = Map.of("available", false);
        }

        long recentQuarantinedEvents = MonitoringUtils.toLong(quarantineSummary.get("recent_quarantined"));
        long affectedSymbols = MonitoringUtils.toLong(quarantineSummary.get("affected_symbols"));
        long affectedSources = MonitoringUtils.toLong(quarantineSummary.get("affected_sources"));
        LocalDateTime latestQuarantinedAt = MonitoringUtils.toLocalDateTime(quarantineSummary.get("latest_quarantined_at"));
        Double avgRejectedDqScore = recentQuarantinedEvents > 0 ? nullableScore(quarantineSummary.get("avg_rejected_dq_score")) : null;
        Double minRejectedDqScore = recentQuarantinedEvents > 0 ? nullableScore(quarantineSummary.get("min_rejected_dq_score")) : null;

        Double globalCoverage = MonitoringUtils.toNullableDouble(sourceHealth.get("globalCoverage"));
        Double minHealthyCoverage = MonitoringUtils.toNullableDouble(sourceHealth.get("minHealthyCoverage"));
        boolean sourceMeasured = !Boolean.FALSE.equals(sourceHealth.get("available"))
                && globalCoverage != null && globalCoverage >= 0 && globalCoverage <= 1
                && minHealthyCoverage != null && minHealthyCoverage >= 0 && minHealthyCoverage <= 1;
        boolean sourceStarting = !sourceMeasured && !Boolean.FALSE.equals(sourceHealth.get("available"))
                && "STARTING".equals(sourceHealth.get("status"));
        int degradedSymbols = toInt(sourceHealth.get("degradedSymbols"));
        int activeSymbols = toInt(sourceHealth.get("activeSymbols"));
        int healthySymbols = toInt(sourceHealth.get("healthySymbols"));
        String sourceHealthStatus = sourceMeasured
                ? deriveSourceHealthStatus(sourceHealth, activeSymbols, degradedSymbols, globalCoverage, minHealthyCoverage)
                : sourceStarting ? "STARTING" : "UNKNOWN";

        Map<String, Object> topReason = topReasons.isEmpty() ? Map.of() : topReasons.getFirst();
        String topReasonCode = stringValue(topReason.get("reason_code"));
        if (topReasonCode.isBlank() && !sourceMeasured && !sourceStarting) topReasonCode = "EVIDENCE_UNAVAILABLE";
        long topReasonRejectedCount = MonitoringUtils.toLong(topReason.get("rejected_count"));

        Map<String, Object> topExchange = topExchanges.isEmpty() ? Map.of() : topExchanges.getFirst();
        String topExchangeName = stringValue(topExchange.get("exchange"));
        long topExchangeRejectedCount = MonitoringUtils.toLong(topExchange.get("rejected_count"));

        boolean sourceDegraded = sourceMeasured && activeSymbols > 0
                && (degradedSymbols > 0
                || globalCoverage + 1e-6d < Math.max(minHealthyCoverage, dqIncidentSourceCoverageWarning));
        boolean lowDqScore = DqIncidentAutoRemediationPlans.hasLowDqScore(
                recentQuarantinedEvents, minRejectedDqScore, dqRemediationScoreSuppressionThreshold);

        String severity = sourceMeasured || sourceStarting ? "INFO" : "MEDIUM";
        String status = sourceMeasured ? "PASS" : sourceStarting ? "STARTING" : "UNKNOWN";
        if (recentQuarantinedEvents >= safeAlertCount || (sourceDegraded && recentQuarantinedEvents >= safeWarningCount)) {
            status = "ALERT";
            severity = "HIGH";
        } else if (recentQuarantinedEvents >= safeWarningCount || sourceDegraded || lowDqScore) {
            status = "WATCH";
            severity = "MEDIUM";
        }

        List<String> reasons = new ArrayList<>();
        if (recentQuarantinedEvents >= safeAlertCount) {
            reasons.add("quarantineBurst=" + recentQuarantinedEvents + "/" + safeAlertCount);
        } else if (recentQuarantinedEvents >= safeWarningCount) {
            reasons.add("quarantineWarning=" + recentQuarantinedEvents + "/" + safeWarningCount);
        }
        if (lowDqScore) {
            reasons.add("lowDqScore=" + minRejectedDqScore);
        }
        if (sourceDegraded) {
            reasons.add("sourceHealth=" + sourceHealthStatus + ",coverage=" + globalCoverage + ",degradedSymbols=" + degradedSymbols);
        }
        if (!sourceMeasured) {
            reasons.add(sourceStarting ? "sourceEvidence=awaiting-observations" : "sourceEvidence=unavailable");
        }
        if (!topReasonCode.isBlank()) {
            reasons.add("topReason=" + topReasonCode + ":" + topReasonRejectedCount);
        }
        if (!topExchangeName.isBlank()) {
            reasons.add("topExchange=" + topExchangeName + ":" + topExchangeRejectedCount);
        }
        if (reasons.isEmpty()) {
            reasons.add("stable");
        }

        return new DqIncidentSnapshot(
                status,
                "WATCH".equals(status) || "ALERT".equals(status),
                severity,
                reasons.getFirst(),
                safeWindowMinutes,
                safeWarningCount,
                safeAlertCount,
                recentQuarantinedEvents,
                affectedSymbols,
                affectedSources,
                latestQuarantinedAt == null ? null : DateTimeUtil.utcDateTimeToInstant(latestQuarantinedAt),
                avgRejectedDqScore,
                minRejectedDqScore,
                sourceHealthStatus,
                sourceMeasured ? globalCoverage : null,
                sourceMeasured ? minHealthyCoverage : null,
                healthySymbols,
                degradedSymbols,
                activeSymbols,
                topReasonCode,
                topReasonRejectedCount,
                topExchangeName,
                topExchangeRejectedCount,
                topReasons,
                topExchanges,
                reasons,
                System.currentTimeMillis());
    }

    // 定时刷新与人工命令共享一次状态迁移，禁止旧评估覆盖已完成的人工控制。
    synchronized DqRefreshResult refreshInternal() {
        DqRefreshResult result = evaluateRefreshResult();
        return applyRefreshResult(result);
    }

    private DqRefreshResult evaluateRefreshResult() {
        DqIncidentSnapshot previousSnapshot = runtimeState.currentSnapshot();
        DqIncidentSnapshot rawSnapshot = evaluateCurrentIncident();
        DqRemediationPlan previousPlan = currentStateStore.readRemediation();
        DqManualOverrideSnapshot previousManualOverride = runtimeState.previousManualOverrideForAudit();
        ManualOverrideRead manualRead = loadManualOverrideState();
        DqManualOverrideSnapshot manualOverride = manualRead.snapshot();
        DqIncidentAcknowledgement acknowledgement = loadAcknowledgement();
        DqRemediationPlan remediationPlan = DqIncidentRemediationPlans.resolveEffectivePlan(
                rawSnapshot,
                buildRemediationPlan(rawSnapshot),
                previousPlan,
                manualOverride,
                dqRemediationEnabled,
                System.currentTimeMillis());
        DqIncidentSnapshot snapshot = applyLifecycleState(
                previousSnapshot,
                rawSnapshot,
                remediationPlan,
                manualOverride,
                acknowledgement);
        boolean dqIncidentBroadcasted = shouldBroadcast(snapshot);
        boolean systemMessageBroadcasted = dqIncidentBroadcasted && snapshot.escalated();
        return new DqRefreshResult(
                rawSnapshot,
                snapshot,
                previousSnapshot,
                previousPlan,
                remediationPlan,
                previousManualOverride,
                manualOverride,
                manualRead.recordPresent(),
                acknowledgement,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                dqIncidentBroadcasted,
                systemMessageBroadcasted);
    }

    private DqRefreshResult applyRefreshResult(DqRefreshResult result) {
        DqStateSubmissionResult submissionResult = submitCurrentState(
                result.snapshot(),
                result.previousPlan(),
                result.remediationPlan(),
                result.manualOverride(),
                result.acknowledgement(),
                "SCHEDULED_REFRESH",
                result.dqIncidentBroadcasted(),
                result.systemMessageBroadcasted());
        DqAuditResult manualOverrideExpiryAuditResult = new DqAuditResult(false, false);
        DqAuditResult lifecycleAuditResult = new DqAuditResult(false, false);
        if (submissionResult.currentStatePersisted()) {
            runtimeState.publishSnapshot(result.snapshot());
            manualOverrideExpiryAuditResult = persistManualOverrideExpiryAuditIfNeeded(
                    result.previousManualOverride(),
                    result.manualOverride(),
                    result.manualOverrideRecordPresent());
            runtimeState.observeManualOverrideForAudit(result.manualOverride());
            lifecycleAuditResult = persistIncidentLifecycleAuditIfNeeded(
                    result.previousSnapshot(),
                    result.snapshot(),
                    "SCHEDULED_REFRESH");
        }
        if (submissionResult.broadcastResult().dqIncidentBroadcasted()) {
            runtimeState.markBroadcasted(result.snapshot());
        }
        return result.withSubmissionResult(
                submissionResult,
                lifecycleAuditResult,
                manualOverrideExpiryAuditResult);
    }

    synchronized DqCurrentStateResult applyCurrentState(String triggerType) {
        DqIncidentSnapshot previousSnapshot = runtimeState.currentSnapshot();
        DqIncidentSnapshot snapshot = evaluateCurrentIncident();
        DqManualOverrideSnapshot manualOverride = getCurrentManualOverride();
        DqIncidentAcknowledgement acknowledgement = getCurrentAcknowledgement();
        DqRemediationPlan previousPlan = currentStateStore.readRemediation();
        DqRemediationPlan effectivePlan = DqIncidentRemediationPlans.resolveEffectivePlan(
                snapshot,
                buildRemediationPlan(snapshot),
                previousPlan,
                manualOverride,
                dqRemediationEnabled,
                System.currentTimeMillis());
        snapshot = applyLifecycleState(previousSnapshot, snapshot, effectivePlan, manualOverride, acknowledgement);
        DqStateSubmissionResult submissionResult = submitCurrentState(
                snapshot,
                previousPlan,
                effectivePlan,
                manualOverride,
                acknowledgement,
                triggerType,
                true,
                snapshot.escalated());
        DqAuditResult lifecycleAuditResult = new DqAuditResult(false, false);
        if (submissionResult.currentStatePersisted()) {
            runtimeState.publishSnapshot(snapshot);
            lifecycleAuditResult = persistIncidentLifecycleAuditIfNeeded(previousSnapshot, snapshot, triggerType);
        }
        return new DqCurrentStateResult(
                previousSnapshot,
                snapshot,
                previousPlan,
                effectivePlan,
                manualOverride,
                acknowledgement,
                triggerType,
                submissionResult.currentStatePersisted(),
                submissionResult.remediationAuditRequired(),
                submissionResult.remediationAuditPersisted(),
                lifecycleAuditResult.required(),
                lifecycleAuditResult.persisted(),
                submissionResult.broadcastResult().dqIncidentBroadcasted(),
                submissionResult.broadcastResult().systemMessageBroadcasted());
    }

    DqRemediationPlan buildRemediationPlan(DqIncidentSnapshot snapshot) {
        long now = System.currentTimeMillis();
        int safeSymbolLimit = Math.max(1, Math.min(dqRemediationSymbolLimit, 10));
        List<Map<String, Object>> impactedSymbols = List.of();
        boolean impactedSymbolsAvailable = true;
        boolean shouldQueryImpactedSymbols = DqIncidentAutoRemediationPlans.shouldQueryImpactedSymbols(
                snapshot,
                dqRemediationEnabled,
                dqRemediationScoreSuppressionThreshold);
        if (shouldQueryImpactedSymbols) {
            try {
                impactedSymbols = clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(
                        snapshot.windowMinutes(),
                        normalizeExchange(snapshot.topExchange()),
                        safeSymbolLimit);
            } catch (RuntimeException ex) {
                recordEvidenceReadFailure(impactedTargetReadFailures);
                impactedSymbolsAvailable = false;
                log.warn("Failed to query DQ impacted symbols for remediation: exchange={}, windowMinutes={}, reason={}",
                        normalizeExchange(snapshot.topExchange()), snapshot.windowMinutes(),
                        FailureDiagnostics.exceptionType(ex));
            }
        }
        return DqIncidentAutoRemediationPlans.buildAutoPlan(
                snapshot,
                impactedSymbols,
                dqRemediationEnabled,
                dqRemediationHoldMs,
                dqRemediationSymbolLimit,
                dqRemediationScoreSuppressionThreshold,
                now,
                impactedSymbolsAvailable);
    }

    private static void recordEvidenceReadFailure(Counter counter) {
        try {
            counter.increment();
        } catch (RuntimeException failure) {
            log.warn("Failed to record DQ evidence read failure: reason={}", FailureDiagnostics.exceptionType(failure));
        }
    }

    private boolean shouldBroadcast(DqIncidentSnapshot snapshot) {
        return runtimeState.shouldBroadcast(snapshot, dqIncidentBroadcastCooldownMs);
    }

    private String deriveSourceHealthStatus(Map<String, Object> payload,
            int activeSymbols,
            int degradedSymbols,
            double globalCoverage,
            double minHealthyCoverage) {
        String rawStatus = stringValue(payload.get("status"));
        if (!rawStatus.isBlank()) {
            return rawStatus;
        }
        if (activeSymbols <= 0) {
            return "STARTING";
        }
        if (degradedSymbols > 0 || globalCoverage + 1e-6d < minHealthyCoverage) {
            return "DEGRADED";
        }
        return "HEALTHY";
    }

    private DqRemediationPlan inactiveRemediationPlan(long now, long holdMs, String reason, String incidentStatus) {
        return new DqRemediationPlan(new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                List.of(), reason, incidentStatus, now, now,
                now + Math.max(60_000L, Math.min(holdMs, 300_000L))), reason, 0L, "", List.of(),
                RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.UNKNOWN,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, ""));
    }

    private DqIncidentSnapshot primaryEvidenceUnavailableSnapshot(
            int windowMinutes,
            long warningThreshold,
            long alertThreshold,
            RuntimeException ex) {
        String reason = "primaryEvidence=unavailable,errorType=" + FailureDiagnostics.exceptionType(ex);
        return new DqIncidentSnapshot(
                "UNKNOWN",
                false,
                "MEDIUM",
                reason,
                windowMinutes,
                warningThreshold,
                alertThreshold,
                0L,
                0L,
                0L,
                null,
                null,
                null,
                "UNKNOWN",
                null,
                null,
                0,
                0,
                0,
                "EVIDENCE_UNAVAILABLE",
                0L,
                "",
                0L,
                List.of(Map.of("reason_code", "EVIDENCE_UNAVAILABLE", "rejected_count", 0L)),
                List.of(),
                List.of(reason),
                System.currentTimeMillis());
    }

    private DqRemediationPlan defaultRemediationPlan() {
        return inactiveRemediationPlan(System.currentTimeMillis(), Math.max(60_000L, dqRemediationHoldMs), "not-evaluated-yet", "STARTING");
    }

    private DqManualOverrideSnapshot defaultManualOverride() {
        return DqManualOverrideSnapshot.inactive("not-configured");
    }

    private DqIncidentAcknowledgement defaultAcknowledgement() {
        return DqIncidentAcknowledgement.inactive("not-acknowledged");
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    private String normalizeExchange(String exchange) {
        if (exchange == null || exchange.isBlank()) {
            return "";
        }
        String normalized = exchange.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "BINANCE", "OKX", "BYBIT" -> normalized;
            default -> normalized;
        };
    }

    private DqStateSubmissionResult submitCurrentState(DqIncidentSnapshot snapshot,
            DqRemediationPlan previousPlan,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot manualOverride,
            DqIncidentAcknowledgement acknowledgement,
            String triggerType,
            boolean broadcastIncident,
            boolean broadcastSystemMessage) {
        Map<String, Object> remediationPayload = remediationPayload(snapshot, remediationPlan);
        return stateSubmitter.submit(new DqStateSubmissionRequest(
                snapshot.toMap(),
                remediationPayload,
                buildGapReport(snapshot, remediationPlan),
                previousPlan,
                remediationPlan,
                manualOverride,
                DqIncidentRealtimePayloads.realtimePayload(
                        snapshot,
                        remediationPayload,
                        manualOverride,
                        acknowledgement,
                        triggerType),
                triggerType,
                broadcastIncident,
                broadcastSystemMessage,
                dqRemediationAuditLimit));
    }

    private DqIncidentSnapshot applyLifecycleState(DqIncidentSnapshot previous,
            DqIncidentSnapshot snapshot,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot manualOverride,
            DqIncidentAcknowledgement acknowledgement) {
        DqIncidentLifecycleTransitions.LifecycleState lifecycle = DqIncidentLifecycleTransitions.transition(
                previous,
                snapshot,
                remediationPlan,
                manualOverride,
                acknowledgement,
                System.currentTimeMillis());
        DqIncidentSnapshot enriched = snapshot.withLifecycle(
                lifecycle.status(),
                lifecycle.reason(),
                lifecycle.updatedAt(),
                lifecycle.operatorActionRequired());
        return enriched;
    }

    private DqAuditResult persistIncidentLifecycleAuditIfNeeded(DqIncidentSnapshot previousSnapshot,
            DqIncidentSnapshot currentSnapshot,
            String triggerType) {
        return supplementalAuditSubmitter.submitLifecycleAuditIfNeeded(
                INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY,
                dqIncidentLifecycleAuditLimit,
                previousSnapshot,
                currentSnapshot,
                triggerType);
    }

    private Map<String, Object> remediationPayload(DqIncidentSnapshot snapshot, DqRemediationPlan remediationPlan) {
        Map<String, Object> payload = new LinkedHashMap<>(remediationPlan.toMap());
        if (snapshot != null) {
            payload.put("incidentLifecycleStatus", snapshot.lifecycleStatus());
            payload.put("incidentLifecycleReason", snapshot.lifecycleReason());
            payload.put("operatorActionRequired", snapshot.operatorActionRequired());
            payload.put("autoSuppression", DqIncidentGapReportPayloads.autoSuppressionState(
                    snapshot,
                    remediationPlan,
                    dqRemediationEnabled,
                    dqRemediationScoreSuppressionThreshold,
                    dqRemediationRecoveryCooldownMs));
            payload.put("gapReport", buildGapReport(snapshot, remediationPlan));
        }
        return payload;
    }

    private Map<String, Object> buildGapReport(DqIncidentSnapshot snapshot, DqRemediationPlan remediationPlan) {
        return DqIncidentGapReportPayloads.gapReport(snapshot, remediationPlan, System.currentTimeMillis());
    }

    private ManualOverrideRead loadManualOverrideState() {
        try {
            DqManualOverrideSnapshot stored = currentStateStore.readManualOverride();
            if (stored == null) {
                return new ManualOverrideRead(defaultManualOverride(), false);
            }
            long now = System.currentTimeMillis();
            long expireAt = stored.expireAt();
            boolean active = stored.active() && expireAt > now;
            DqManualOverrideSnapshot snapshot = new DqManualOverrideSnapshot(
                    active,
                    stored.action(),
                    stored.scope(),
                    normalizeExchange(stored.exchange()),
                    stored.suppressedSymbols(),
                    stored.forceLoadShedding() && active,
                    stored.pauseExchange() && active,
                    stored.operator(),
                    stored.note(),
                    stored.ticketId(),
                    stored.updatedAt(),
                    expireAt);
            return new ManualOverrideRead(snapshot, true);
        } catch (Exception ex) {
            log.warn("Failed to load manual remediation override: reason={}",
                    FailureDiagnostics.exceptionType(ex));
            throw ex;
        }
    }

    private void persistManualOverride(DqManualOverrideSnapshot snapshot) {
        long ttlMs = snapshot.active()
                ? Math.max(60_000L, snapshot.expireAt() - System.currentTimeMillis())
                : Math.max(60_000L, Math.min(dqRemediationHoldMs, 300_000L));
        currentStateStore.persistManualOverride(snapshot.toMap(), ttlMs);
    }

    private boolean persistManualOverrideAudit(String changeType, DqManualOverrideSnapshot snapshot) {
        Map<String, Object> payload = DqIncidentAuditPayloads.manualOverrideAuditPayload(
                changeType,
                snapshot,
                System.currentTimeMillis());
        return auditHistoryStore.append(MANUAL_OVERRIDE_AUDIT_REDIS_KEY, payload, dqManualOverrideAuditLimit, "manual override");
    }

    private DqAuditResult persistManualOverrideExpiryAuditIfNeeded(DqManualOverrideSnapshot previousSnapshot,
            DqManualOverrideSnapshot currentSnapshot, boolean recordPresent) {
        return supplementalAuditSubmitter.submitManualOverrideExpiryAuditIfNeeded(
                MANUAL_OVERRIDE_AUDIT_REDIS_KEY,
                dqManualOverrideAuditLimit,
                previousSnapshot,
                currentSnapshot,
                recordPresent);
    }

    private DqIncidentAcknowledgement loadAcknowledgement() {
        try {
            DqIncidentAcknowledgement stored = currentStateStore.readAcknowledgement();
            if (stored == null) {
                return defaultAcknowledgement();
            }
            long now = System.currentTimeMillis();
            long expireAt = stored.expireAt();
            boolean active = stored.active() && expireAt > now;
            return new DqIncidentAcknowledgement(
                    active,
                    stored.operator(),
                    stored.note(),
                    stored.ticketId(),
                    stored.incidentStatus(),
                    stored.incidentReason(),
                    stored.updatedAt(),
                    expireAt);
        } catch (Exception ex) {
            log.warn("Failed to load incident acknowledgement: reason={}",
                    FailureDiagnostics.exceptionType(ex));
            throw ex;
        }
    }

    private void persistAcknowledgement(DqIncidentAcknowledgement acknowledgement) {
        long ttlMs = acknowledgement.active()
                ? Math.max(60_000L, acknowledgement.expireAt() - System.currentTimeMillis())
                : Math.max(60_000L, Math.min(dqIncidentAckTtlMs, 300_000L));
        currentStateStore.persistAcknowledgement(acknowledgement.toMap(), ttlMs);
    }

    private boolean persistAcknowledgementAudit(String changeType, DqIncidentAcknowledgement acknowledgement) {
        Map<String, Object> payload = new LinkedHashMap<>(acknowledgement.toMap());
        payload.put("changeType", changeType);
        return auditHistoryStore.append(
                INCIDENT_ACK_AUDIT_REDIS_KEY,
                payload,
                dqIncidentAckAuditLimit,
                "incident acknowledgement");
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private List<String> toStringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                String str = stringValue(item);
                if (!str.isBlank()) {
                    result.add(str);
                }
            }
            return result;
        }
        return List.of();
    }

    private long sanitizeManualOverrideHoldMs(long holdMs) {
        long requested = holdMs > 0L ? holdMs : dqRemediationHoldMs;
        long bounded = Math.max(60_000L, requested);
        return Math.min(bounded, Math.max(60_000L, dqManualOverrideMaxHoldMs));
    }

    private long sanitizeAcknowledgementHoldMs(long holdMs) {
        long requested = holdMs > 0L ? holdMs : dqIncidentAckTtlMs;
        return Math.max(60_000L, Math.min(requested, Math.max(60_000L, dqIncidentAckTtlMs)));
    }

    private int toInt(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception ex) {
            return 0;
        }
    }

    private Double nullableScore(Object value) {
        Double numeric = MonitoringUtils.toNullableDouble(value);
        return numeric == null || numeric < 0 || numeric > 1 ? null : numeric;
    }

    private DqIncidentSnapshot defaultSnapshot() {
        return new DqIncidentSnapshot(
                "STARTING",
                false,
                "INFO",
                "not-evaluated-yet",
                Math.max(1, dqIncidentWindowMinutes),
                Math.max(0L, dqIncidentWarningCount),
                Math.max(Math.max(0L, dqIncidentWarningCount), dqIncidentAlertCount),
                0L,
                0L,
                0L,
                null,
                null,
                null,
                "STARTING",
                null,
                null,
                0,
                0,
                0,
                "",
                0L,
                "",
                0L,
                List.of(),
                List.of(),
                List.of("not-evaluated-yet"),
                System.currentTimeMillis());
    }

    public record DqIncidentSnapshot(
            String status,
            boolean escalated,
            String severity,
            String statusReason,
            int windowMinutes,
            long warningThreshold,
            long alertThreshold,
            long recentQuarantinedEvents,
            long affectedSymbols,
            long affectedSources,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            Instant latestQuarantinedAt,
            Double avgRejectedDqScore,
            Double minRejectedDqScore,
            String sourceHealthStatus,
            Double sourceGlobalCoverage,
            Double minHealthyCoverage,
            int healthySymbols,
            int degradedSymbols,
            int activeSymbols,
            String topReasonCode,
            long topReasonRejectedCount,
            String topExchange,
            long topExchangeRejectedCount,
            List<Map<String, Object>> topReasons,
            List<Map<String, Object>> topExchanges,
            List<String> reasons,
            long updatedAt,
            String lifecycleStatus,
            String lifecycleReason,
            long lifecycleUpdatedAt,
            boolean operatorActionRequired) {

        public DqIncidentSnapshot(
                String status,
                boolean escalated,
                String severity,
                String statusReason,
                int windowMinutes,
                long warningThreshold,
                long alertThreshold,
                long recentQuarantinedEvents,
                long affectedSymbols,
                long affectedSources,
                Instant latestQuarantinedAt,
                Double avgRejectedDqScore,
                Double minRejectedDqScore,
                String sourceHealthStatus,
                Double sourceGlobalCoverage,
                Double minHealthyCoverage,
                int healthySymbols,
                int degradedSymbols,
                int activeSymbols,
                String topReasonCode,
                long topReasonRejectedCount,
                String topExchange,
                long topExchangeRejectedCount,
                List<Map<String, Object>> topReasons,
                List<Map<String, Object>> topExchanges,
                List<String> reasons,
                long updatedAt) {
            this(
                    status,
                    escalated,
                    severity,
                    statusReason,
                    windowMinutes,
                    warningThreshold,
                    alertThreshold,
                    recentQuarantinedEvents,
                    affectedSymbols,
                    affectedSources,
                    latestQuarantinedAt,
                    avgRejectedDqScore,
                    minRejectedDqScore,
                    sourceHealthStatus,
                    sourceGlobalCoverage,
                    minHealthyCoverage,
                    healthySymbols,
                    degradedSymbols,
                    activeSymbols,
                    topReasonCode,
                    topReasonRejectedCount,
                    topExchange,
                    topExchangeRejectedCount,
                    topReasons,
                    topExchanges,
                    reasons,
                    updatedAt,
                    defaultLifecycleStatus(status),
                    defaultLifecycleReason(status, statusReason),
                    updatedAt,
                    defaultOperatorActionRequired(status));
        }

        public DqIncidentSnapshot withLifecycle(String lifecycleStatus,
                String lifecycleReason,
                long lifecycleUpdatedAt,
                boolean operatorActionRequired) {
            return new DqIncidentSnapshot(
                    status,
                    escalated,
                    severity,
                    statusReason,
                    windowMinutes,
                    warningThreshold,
                    alertThreshold,
                    recentQuarantinedEvents,
                    affectedSymbols,
                    affectedSources,
                    latestQuarantinedAt,
                    avgRejectedDqScore,
                    minRejectedDqScore,
                    sourceHealthStatus,
                    sourceGlobalCoverage,
                    minHealthyCoverage,
                    healthySymbols,
                    degradedSymbols,
                    activeSymbols,
                    topReasonCode,
                    topReasonRejectedCount,
                    topExchange,
                    topExchangeRejectedCount,
                    topReasons,
                    topExchanges,
                    reasons,
                    updatedAt,
                    lifecycleStatus,
                    lifecycleReason,
                    lifecycleUpdatedAt,
                    operatorActionRequired);
        }

        private static String defaultLifecycleStatus(String status) {
            if ("PASS".equalsIgnoreCase(status) || "STARTING".equalsIgnoreCase(status)) {
                return "CLOSED";
            }
            if ("WATCH".equalsIgnoreCase(status) || "ALERT".equalsIgnoreCase(status)) {
                return "OPEN";
            }
            return "CLOSED";
        }

        private static String defaultLifecycleReason(String status, String statusReason) {
            String reason = statusReason == null || statusReason.isBlank() ? "not-evaluated-yet" : statusReason;
            return "phase=" + defaultLifecycleStatus(status) + ",status=" + (status == null ? "UNKNOWN" : status) + "," + reason;
        }

        private static boolean defaultOperatorActionRequired(String status) {
            return "WATCH".equalsIgnoreCase(status) || "ALERT".equalsIgnoreCase(status);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("status", status);
            payload.put("escalated", escalated);
            payload.put("severity", severity);
            payload.put("statusReason", statusReason);
            payload.put("windowMinutes", windowMinutes);
            payload.put("warningThreshold", warningThreshold);
            payload.put("alertThreshold", alertThreshold);
            payload.put("recentQuarantinedEvents", recentQuarantinedEvents);
            payload.put("affectedSymbols", affectedSymbols);
            payload.put("affectedSources", affectedSources);
            payload.put("latestQuarantinedAt", latestQuarantinedAt);
            payload.put("avgRejectedDqScore", avgRejectedDqScore);
            payload.put("minRejectedDqScore", minRejectedDqScore);
            payload.put("sourceHealthStatus", sourceHealthStatus);
            payload.put("sourceGlobalCoverage", sourceGlobalCoverage);
            payload.put("minHealthyCoverage", minHealthyCoverage);
            payload.put("healthySymbols", healthySymbols);
            payload.put("degradedSymbols", degradedSymbols);
            payload.put("activeSymbols", activeSymbols);
            payload.put("topReasonCode", topReasonCode);
            payload.put("topReasonRejectedCount", topReasonRejectedCount);
            payload.put("topExchange", topExchange);
            payload.put("topExchangeRejectedCount", topExchangeRejectedCount);
            payload.put("topReasons", topReasons);
            payload.put("topExchanges", topExchanges);
            payload.put("reasons", reasons);
            payload.put("updatedAt", updatedAt);
            payload.put("lifecycleStatus", lifecycleStatus);
            payload.put("lifecycleReason", lifecycleReason);
            payload.put("lifecycleUpdatedAt", lifecycleUpdatedAt);
            payload.put("operatorActionRequired", operatorActionRequired);
            return payload;
        }
    }

    private record ManualOverrideRead(DqManualOverrideSnapshot snapshot, boolean recordPresent) {}

    record DqRefreshResult(
            DqIncidentSnapshot rawSnapshot,
            DqIncidentSnapshot snapshot,
            DqIncidentSnapshot previousSnapshot,
            DqRemediationPlan previousPlan,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot previousManualOverride,
            DqManualOverrideSnapshot manualOverride,
            boolean manualOverrideRecordPresent,
            DqIncidentAcknowledgement acknowledgement,
            boolean currentStatePersisted,
            boolean remediationAuditRequired,
            boolean remediationAuditPersisted,
            boolean lifecycleAuditRequired,
            boolean lifecycleAuditPersisted,
            boolean manualOverrideExpiryAuditRequired,
            boolean manualOverrideExpiryAuditPersisted,
            boolean dqIncidentBroadcasted,
            boolean systemMessageBroadcasted) {

        DqRefreshResult withSubmissionResult(DqStateSubmissionResult submissionResult,
                DqAuditResult lifecycleAuditResult,
                DqAuditResult manualOverrideExpiryAuditResult) {
            return new DqRefreshResult(
                    rawSnapshot,
                    snapshot,
                    previousSnapshot,
                    previousPlan,
                    remediationPlan,
                    previousManualOverride,
                    manualOverride,
                    manualOverrideRecordPresent,
                    acknowledgement,
                    submissionResult.currentStatePersisted(),
                    submissionResult.remediationAuditRequired(),
                    submissionResult.remediationAuditPersisted(),
                    lifecycleAuditResult.required(),
                    lifecycleAuditResult.persisted(),
                    manualOverrideExpiryAuditResult.required(),
                    manualOverrideExpiryAuditResult.persisted(),
                    submissionResult.broadcastResult().dqIncidentBroadcasted(),
                    submissionResult.broadcastResult().systemMessageBroadcasted());
        }
    }

    record DqCurrentStateResult(
            DqIncidentSnapshot previousSnapshot,
            DqIncidentSnapshot snapshot,
            DqRemediationPlan previousPlan,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot manualOverride,
            DqIncidentAcknowledgement acknowledgement,
            String triggerType,
            boolean currentStatePersisted,
            boolean remediationAuditRequired,
            boolean remediationAuditPersisted,
            boolean lifecycleAuditRequired,
            boolean lifecycleAuditPersisted,
            boolean dqIncidentBroadcasted,
            boolean systemMessageBroadcasted) {
    }

    record DqManualOverrideCommandResult(
            DqManualOverrideSnapshot snapshot,
            boolean manualOverridePersisted,
            boolean manualOverrideAuditRequired,
            boolean manualOverrideAuditPersisted,
            DqCurrentStateResult currentStateResult) {
    }

    record DqIncidentAcknowledgementCommandResult(
            DqIncidentAcknowledgement acknowledgement,
            boolean acknowledgementPersisted,
            boolean acknowledgementAuditRequired,
            boolean acknowledgementAuditPersisted,
            DqCurrentStateResult currentStateResult) {
    }

    public enum RemediationOrigin { AUTOMATIC, MANUAL }

    public record DqRemediationPlan(
            DqRemediationControl control,
            String incidentReason,
            long recentQuarantinedEvents,
            String topReasonCode,
            List<Map<String, Object>> impactedSymbols,
            RemediationOrigin origin,
            DqRemediationEvidence evidence) {

        public DqRemediationPlan {
            Objects.requireNonNull(control, "Remediation control is required");
            Objects.requireNonNull(incidentReason, "Incident reason is required");
            Objects.requireNonNull(topReasonCode, "Top reason is required");
            Objects.requireNonNull(origin, "Remediation origin is required");
            Objects.requireNonNull(evidence, "Remediation evidence is required");
            impactedSymbols = List.copyOf(impactedSymbols);
        }

        public boolean active() { return control.active(); }
        public String action() { return control.action().name(); }
        public String scope() { return control.scope().name(); }
        public String exchange() { return control.exchange(); }
        public String reason() { return control.reason(); }
        public String incidentStatus() { return control.incidentStatus(); }
        public List<String> suppressedSymbols() { return control.suppressedSymbols(); }
        public boolean forceLoadShedding() { return control.forceLoadShedding(); }
        public boolean pauseExchange() { return control.pauseExchange(); }
        public long updatedAt() { return control.updatedAt(); }
        public long expireAt() { return control.expireAt(); }
        public long ttlMs() { return control.ttlMs(); }
        public List<DqRemediationMeasure> measures() { return control.measures(); }

        public DqRemediationPlan effectiveAt(long now) {
            return new DqRemediationPlan(control.effectiveAt(now), incidentReason, recentQuarantinedEvents,
                    topReasonCode, impactedSymbols, origin, evidence);
        }

        @com.fasterxml.jackson.annotation.JsonValue
        public Map<String, Object> toMap() {
            Map<String, Object> payload = new LinkedHashMap<>(control.toMap());
            payload.put("incidentReason", incidentReason);
            payload.put("recentQuarantinedEvents", recentQuarantinedEvents);
            payload.put("topReasonCode", topReasonCode);
            payload.put("impactedSymbols", impactedSymbols);
            payload.put("origin", origin.name());
            payload.put("evidence", evidence);
            return payload;
        }
    }

    public record DqManualOverrideSnapshot(
            boolean active,
            String action,
            String scope,
            String exchange,
            List<String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange,
            String operator,
            String note,
            String ticketId,
            long updatedAt,
            long expireAt) {

        public DqManualOverrideSnapshot {
            Objects.requireNonNull(exchange, "Manual exchange scope is required");
            if (suppressedSymbols == null || suppressedSymbols.stream().anyMatch(symbol -> symbol == null || symbol.isBlank())) {
                throw new IllegalArgumentException("Manual symbol targets must be explicit nonblank symbols");
            }
            suppressedSymbols = List.copyOf(suppressedSymbols.stream().map(SymbolUtils::normalizeSymbol).distinct().toList());
            DqRemediationControl.requireLifetime(active, updatedAt, expireAt);
            DqRemediationControl.Action parsedAction = DqRemediationControl.Action.valueOf(action);
            DqRemediationControl.Scope parsedScope = DqRemediationControl.Scope.valueOf(scope);
            if (active && (parsedScope == DqRemediationControl.Scope.NONE
                    || !DqRemediationControl.matchesAction(parsedAction, forceLoadShedding, pauseExchange))) {
                throw new IllegalArgumentException("Manual override action must match its execution flags");
            }
            if (active && pauseExchange && (parsedScope != DqRemediationControl.Scope.EXCHANGE
                    || exchange.isBlank())) {
                throw new IllegalArgumentException("Paused manual override requires an exchange target");
            }
            if (active && (operator == null || operator.isBlank() || note == null || note.isBlank()
                    || ticketId == null || ticketId.isBlank())) {
                throw new IllegalArgumentException("Active manual override requires audit identity");
            }
            if (active && !forceLoadShedding && !pauseExchange && suppressedSymbols.isEmpty()) {
                throw new IllegalArgumentException("Active manual override requires an executable measure");
            }
        }

        public static DqManualOverrideSnapshot inactive(String note) {
            return new DqManualOverrideSnapshot(
                    false,
                    "NONE",
                    "NONE",
                    "",
                    List.of(),
                    false,
                    false,
                    "",
                    note,
                    "",
                    System.currentTimeMillis(),
                    0L);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("active", active);
            payload.put("action", action);
            payload.put("scope", scope);
            payload.put("exchange", exchange);
            payload.put("suppressedSymbols", suppressedSymbols);
            payload.put("suppressedSymbolCount", suppressedSymbols == null ? 0 : suppressedSymbols.size());
            payload.put("forceLoadShedding", forceLoadShedding);
            payload.put("pauseExchange", pauseExchange);
            payload.put("operator", operator);
            payload.put("note", note);
            payload.put("ticketId", ticketId);
            payload.put("updatedAt", updatedAt);
            payload.put("expireAt", expireAt);
            return payload;
        }
    }

    public record DqIncidentAcknowledgement(
            boolean active,
            String operator,
            String note,
            String ticketId,
            String incidentStatus,
            String incidentReason,
            long updatedAt,
            long expireAt) {

        public DqIncidentAcknowledgement {
            DqRemediationControl.requireLifetime(active, updatedAt, expireAt);
            if (active && (operator == null || operator.isBlank() || note == null || note.isBlank()
                    || incidentStatus == null || incidentStatus.isBlank())) {
                throw new IllegalArgumentException("Active acknowledgement requires audit identity and incident status");
            }
        }

        public static DqIncidentAcknowledgement inactive(String note) {
            return new DqIncidentAcknowledgement(
                    false,
                    "",
                    note,
                    "",
                    "PASS",
                    note,
                    System.currentTimeMillis(),
                    0L);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("active", active);
            payload.put("operator", operator);
            payload.put("note", note);
            payload.put("ticketId", ticketId);
            payload.put("incidentStatus", incidentStatus);
            payload.put("incidentReason", incidentReason);
            payload.put("updatedAt", updatedAt);
            payload.put("expireAt", expireAt);
            return payload;
        }
    }

    public record DqManualOverrideCommand(
            String operator,
            String note,
            String ticketId,
            String exchange,
            List<String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange,
            long holdMs) {
    }

    public record DqManualReleaseCommand(
            String operator,
            String note,
            String ticketId) {
    }

    public record DqIncidentAckCommand(
            String operator,
            String note,
            String ticketId,
            long holdMs) {
    }
}
