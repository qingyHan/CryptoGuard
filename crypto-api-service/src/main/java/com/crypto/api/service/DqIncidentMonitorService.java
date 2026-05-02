package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.MonitoringUtils;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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
    private static final String REDIS_KEY = "monitor:dq:incident:current";
    private static final String REMEDIATION_REDIS_KEY = "control:collector:dq:remediation:current";
    private static final String REMEDIATION_AUDIT_REDIS_KEY = "monitor:dq:remediation:audit";
    private static final String MANUAL_OVERRIDE_REDIS_KEY = "control:collector:dq:remediation:manual";
    private static final String MANUAL_OVERRIDE_AUDIT_REDIS_KEY = "monitor:dq:remediation:manual:audit";
    private static final String INCIDENT_ACK_REDIS_KEY = "monitor:dq:incident:ack:current";
    private static final String INCIDENT_ACK_AUDIT_REDIS_KEY = "monitor:dq:incident:ack:audit";
    private static final String INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY = "monitor:dq:incident:lifecycle:audit";
    private static final String GAP_REPORT_REDIS_KEY = "monitor:dq:gap-report:current";

    private final ClickHouseRepository clickHouseRepository;
    private final RedisTemplate<String, Object> redisTemplate;
    private final WebSocketPushService webSocketPushService;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    private final AtomicReference<DqIncidentSnapshot> latestSnapshot = new AtomicReference<>(defaultSnapshot());
    private final AtomicReference<DqRemediationPlan> latestRemediationPlan = new AtomicReference<>(defaultRemediationPlan());
    private final AtomicReference<DqManualOverrideSnapshot> latestManualOverride = new AtomicReference<>(defaultManualOverride());
    private final AtomicReference<DqIncidentAcknowledgement> latestAcknowledgement = new AtomicReference<>(defaultAcknowledgement());

    private volatile long lastBroadcastAtMs = 0L;
    private volatile String lastBroadcastStatus = "STARTING";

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
            RedisTemplate<String, Object> redisTemplate,
            WebSocketPushService webSocketPushService,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.clickHouseRepository = clickHouseRepository;
        this.redisTemplate = redisTemplate;
        this.webSocketPushService = webSocketPushService;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(fixedRateString = "${crypto.monitor.dqIncidentIntervalMs:60000}")
    public void refresh() {
        scheduledJobCoordinator.run(JOB_NAME, this::refreshInternal);
    }

    public DqIncidentSnapshot getCurrentSnapshot() {
        DqIncidentSnapshot snapshot = latestSnapshot.get();
        return snapshot == null ? defaultSnapshot() : snapshot;
    }

    public DqRemediationPlan getCurrentRemediationPlan() {
        DqRemediationPlan plan = latestRemediationPlan.get();
        return plan == null ? defaultRemediationPlan() : plan;
    }

    public DqManualOverrideSnapshot getCurrentManualOverride() {
        DqManualOverrideSnapshot snapshot = latestManualOverride.get();
        if (snapshot != null && (!snapshot.active() || snapshot.expireAt() <= 0L || snapshot.expireAt() > System.currentTimeMillis())) {
            return snapshot;
        }
        DqManualOverrideSnapshot loaded = loadManualOverride();
        latestManualOverride.set(loaded);
        return loaded;
    }

    public DqIncidentAcknowledgement getCurrentAcknowledgement() {
        DqIncidentAcknowledgement acknowledgement = latestAcknowledgement.get();
        if (acknowledgement != null
                && (!acknowledgement.active()
                || acknowledgement.expireAt() <= 0L
                || acknowledgement.expireAt() > System.currentTimeMillis())) {
            return acknowledgement;
        }
        DqIncidentAcknowledgement loaded = loadAcknowledgement();
        latestAcknowledgement.set(loaded);
        return loaded;
    }

    public List<Map<String, Object>> getRecentRemediationAudits(int limit) {
        return readAuditHistory(REMEDIATION_AUDIT_REDIS_KEY, limit, dqRemediationAuditLimit, "remediation");
    }

    public List<Map<String, Object>> getRecentManualOverrideAudits(int limit) {
        return readAuditHistory(MANUAL_OVERRIDE_AUDIT_REDIS_KEY, limit, dqManualOverrideAuditLimit, "manual override");
    }

    public List<Map<String, Object>> getRecentAcknowledgementAudits(int limit) {
        return readAuditHistory(INCIDENT_ACK_AUDIT_REDIS_KEY, limit, dqIncidentAckAuditLimit, "incident acknowledgement");
    }

    public List<Map<String, Object>> getRecentIncidentLifecycleAudits(int limit) {
        return readAuditHistory(INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY, limit, dqIncidentLifecycleAuditLimit, "incident lifecycle");
    }

    public Map<String, Object> getCurrentGapReport() {
        return buildGapReport(getCurrentSnapshot(), getCurrentRemediationPlan());
    }

    public DqManualOverrideSnapshot applyManualOverride(DqManualOverrideCommand command) {
        long now = System.currentTimeMillis();
        long holdMs = sanitizeManualOverrideHoldMs(command == null ? 0L : command.holdMs());
        String operator = command == null ? "manual-operator" : defaultIfBlank(command.operator(), "manual-operator");
        String note = command == null ? "manual-remediation-override" : defaultIfBlank(command.note(), "manual-remediation-override");
        String ticketId = command == null ? "" : stringValue(command.ticketId());
        String exchange = normalizeExchange(command == null ? "" : command.exchange());
        List<String> suppressedSymbols = command == null
                ? List.of()
                : toStringList(command.suppressedSymbols()).stream()
                        .filter(symbol -> !symbol.isBlank())
                        .distinct()
                        .toList();
        boolean pauseExchange = command != null && command.pauseExchange();
        boolean forceLoadShedding = pauseExchange || (command != null && command.forceLoadShedding());
        String action = pauseExchange
                ? "PAUSE_EXCHANGE_AND_REDUCE_LOAD"
                : (forceLoadShedding ? "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS" : "SUPPRESS_SYMBOLS");
        String scope = pauseExchange ? "EXCHANGE" : (suppressedSymbols.isEmpty() ? "EXCHANGE" : "SYMBOL");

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
        persistManualOverrideAudit("MANUAL_APPLIED", override);
        latestManualOverride.set(override);
        applyCurrentState("MANUAL_OVERRIDE_APPLIED");
        return override;
    }

    public DqManualOverrideSnapshot releaseManualOverride(DqManualReleaseCommand command) {
        long now = System.currentTimeMillis();
        String operator = command == null ? "manual-operator" : defaultIfBlank(command.operator(), "manual-operator");
        String note = command == null ? "manual-remediation-released" : defaultIfBlank(command.note(), "manual-remediation-released");
        String ticketId = command == null ? "" : stringValue(command.ticketId());
        DqManualOverrideSnapshot current = getCurrentManualOverride();
        DqManualOverrideSnapshot released = new DqManualOverrideSnapshot(
                false,
                "NONE",
                "NONE",
                current == null ? "" : current.exchange(),
                List.of(),
                false,
                false,
                operator,
                note,
                ticketId,
                now,
                now + Math.max(60_000L, Math.min(dqRemediationHoldMs, 300_000L)));
        persistManualOverride(released);
        persistManualOverrideAudit("MANUAL_RELEASED", released);
        latestManualOverride.set(released);
        applyCurrentState("MANUAL_OVERRIDE_RELEASED");
        return released;
    }

    public DqIncidentAcknowledgement acknowledgeIncident(DqIncidentAckCommand command) {
        long now = System.currentTimeMillis();
        long holdMs = sanitizeAcknowledgementHoldMs(command == null ? 0L : command.holdMs());
        String operator = command == null ? "dq-operator" : defaultIfBlank(command.operator(), "dq-operator");
        String note = command == null ? "incident-acknowledged" : defaultIfBlank(command.note(), "incident-acknowledged");
        String ticketId = command == null ? "" : stringValue(command.ticketId());
        DqIncidentSnapshot snapshot = latestSnapshot.get();
        if (snapshot == null || "STARTING".equalsIgnoreCase(snapshot.status())) {
            snapshot = evaluateCurrentIncident();
            latestSnapshot.set(snapshot);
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
        persistAcknowledgementAudit("ACKNOWLEDGED", acknowledgement);
        latestAcknowledgement.set(acknowledgement);
        applyCurrentState("INCIDENT_ACKNOWLEDGED");
        return acknowledgement;
    }

    DqIncidentSnapshot evaluateCurrentIncident() {
        int safeWindowMinutes = Math.max(1, Math.min(dqIncidentWindowMinutes, 24 * 60));
        long safeWarningCount = Math.max(0L, dqIncidentWarningCount);
        long safeAlertCount = Math.max(safeWarningCount, dqIncidentAlertCount);

        Map<String, Object> quarantineSummary = clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(safeWindowMinutes);
        List<Map<String, Object>> topReasons = clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(safeWindowMinutes, 3);
        List<Map<String, Object>> topExchanges = clickHouseRepository.queryDqQuarantineExchangeSummary(safeWindowMinutes, 3);
        Map<String, Object> sourceHealth = toMap(redisTemplate.opsForValue().get("monitor:source:health:global"));

        long recentQuarantinedEvents = MonitoringUtils.toLong(quarantineSummary.get("recent_quarantined"));
        long affectedSymbols = MonitoringUtils.toLong(quarantineSummary.get("affected_symbols"));
        long affectedSources = MonitoringUtils.toLong(quarantineSummary.get("affected_sources"));
        LocalDateTime latestQuarantinedAt = MonitoringUtils.toLocalDateTime(quarantineSummary.get("latest_quarantined_at"));
        double avgRejectedDqScore = boundedDouble(quarantineSummary.get("avg_rejected_dq_score"));
        double minRejectedDqScore = boundedDouble(quarantineSummary.get("min_rejected_dq_score"));

        double globalCoverage = boundedDouble(sourceHealth.get("globalCoverage"));
        double minHealthyCoverage = boundedDouble(sourceHealth.get("minHealthyCoverage"));
        int degradedSymbols = toInt(sourceHealth.get("degradedSymbols"));
        int activeSymbols = toInt(sourceHealth.get("activeSymbols"));
        int healthySymbols = toInt(sourceHealth.get("healthySymbols"));
        String sourceHealthStatus = deriveSourceHealthStatus(sourceHealth, activeSymbols, degradedSymbols, globalCoverage, minHealthyCoverage);

        Map<String, Object> topReason = topReasons.isEmpty() ? Map.of() : topReasons.getFirst();
        String topReasonCode = stringValue(topReason.get("reason_code"));
        long topReasonRejectedCount = MonitoringUtils.toLong(topReason.get("rejected_count"));

        Map<String, Object> topExchange = topExchanges.isEmpty() ? Map.of() : topExchanges.getFirst();
        String topExchangeName = stringValue(topExchange.get("exchange"));
        long topExchangeRejectedCount = MonitoringUtils.toLong(topExchange.get("rejected_count"));

        boolean sourceDegraded = activeSymbols > 0
                && (degradedSymbols > 0
                || globalCoverage + 1e-6d < Math.max(minHealthyCoverage, dqIncidentSourceCoverageWarning));

        String severity = "INFO";
        String status = "PASS";
        if (recentQuarantinedEvents >= safeAlertCount || (sourceDegraded && recentQuarantinedEvents >= safeWarningCount)) {
            status = "ALERT";
            severity = "HIGH";
        } else if (recentQuarantinedEvents >= safeWarningCount || sourceDegraded) {
            status = "WATCH";
            severity = "MEDIUM";
        }

        List<String> reasons = new ArrayList<>();
        if (recentQuarantinedEvents >= safeAlertCount) {
            reasons.add("quarantineBurst=" + recentQuarantinedEvents + "/" + safeAlertCount);
        } else if (recentQuarantinedEvents >= safeWarningCount) {
            reasons.add("quarantineWarning=" + recentQuarantinedEvents + "/" + safeWarningCount);
        }
        if (sourceDegraded) {
            reasons.add("sourceHealth=" + sourceHealthStatus + ",coverage=" + globalCoverage + ",degradedSymbols=" + degradedSymbols);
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
                !"PASS".equals(status),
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
                globalCoverage,
                minHealthyCoverage,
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

    void refreshInternal() {
        DqIncidentSnapshot rawSnapshot = evaluateCurrentIncident();
        DqRemediationPlan previousPlan = getCurrentRemediationPlan();
        DqManualOverrideSnapshot manualOverride = loadManualOverride();
        DqIncidentAcknowledgement acknowledgement = loadAcknowledgement();
        DqRemediationPlan remediationPlan = resolveEffectivePlan(rawSnapshot, buildRemediationPlan(rawSnapshot), manualOverride);
        DqIncidentSnapshot snapshot = withLifecycleState(rawSnapshot, remediationPlan, manualOverride, acknowledgement);
        latestSnapshot.set(snapshot);
        latestRemediationPlan.set(remediationPlan);
        latestManualOverride.set(manualOverride);
        latestAcknowledgement.set(acknowledgement);
        redisTemplate.opsForValue().set(REDIS_KEY, snapshot.toMap(), 10, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(
                REMEDIATION_REDIS_KEY,
                remediationPayload(snapshot, remediationPlan),
                remediationPlan.ttlMs(),
                TimeUnit.MILLISECONDS);
        redisTemplate.opsForValue().set(GAP_REPORT_REDIS_KEY, buildGapReport(snapshot, remediationPlan), 10, TimeUnit.MINUTES);
        persistRemediationAuditIfNeeded(previousPlan, remediationPlan);

        if (shouldBroadcast(snapshot)) {
            Map<String, Object> payload = buildRealtimePayload(snapshot, remediationPlan, manualOverride, acknowledgement);
            webSocketPushService.pushDqIncident(payload);
            if (snapshot.escalated()) {
                webSocketPushService.broadcastSystemMessage(payload);
            }
            lastBroadcastAtMs = snapshot.updatedAt();
            lastBroadcastStatus = snapshot.status();
        }
    }

    private void applyCurrentState(String triggerType) {
        DqIncidentSnapshot snapshot = latestSnapshot.get();
        if (snapshot == null || "STARTING".equalsIgnoreCase(snapshot.status())) {
            snapshot = evaluateCurrentIncident();
            latestSnapshot.set(snapshot);
        }
        DqManualOverrideSnapshot manualOverride = getCurrentManualOverride();
        DqIncidentAcknowledgement acknowledgement = getCurrentAcknowledgement();
        DqRemediationPlan previousPlan = getCurrentRemediationPlan();
        DqRemediationPlan effectivePlan = resolveEffectivePlan(snapshot, buildRemediationPlan(snapshot), manualOverride);
        snapshot = withLifecycleState(snapshot, effectivePlan, manualOverride, acknowledgement);
        latestSnapshot.set(snapshot);
        latestRemediationPlan.set(effectivePlan);
        redisTemplate.opsForValue().set(REDIS_KEY, snapshot.toMap(), 10, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(
                REMEDIATION_REDIS_KEY,
                remediationPayload(snapshot, effectivePlan),
                effectivePlan.ttlMs(),
                TimeUnit.MILLISECONDS);
        redisTemplate.opsForValue().set(GAP_REPORT_REDIS_KEY, buildGapReport(snapshot, effectivePlan), 10, TimeUnit.MINUTES);
        persistRemediationAuditIfNeeded(previousPlan, effectivePlan);
        Map<String, Object> payload = buildRealtimePayload(snapshot, effectivePlan, manualOverride, acknowledgement);
        payload.put("triggerType", triggerType);
        webSocketPushService.pushDqIncident(payload);
        if (snapshot.escalated()) {
            webSocketPushService.broadcastSystemMessage(payload);
        }
    }

    DqRemediationPlan buildRemediationPlan(DqIncidentSnapshot snapshot) {
        long now = System.currentTimeMillis();
        long safeHoldMs = Math.max(60_000L, dqRemediationHoldMs);
        int safeSymbolLimit = Math.max(1, Math.min(dqRemediationSymbolLimit, 10));
        if (!dqRemediationEnabled || snapshot == null) {
            return inactiveRemediationPlan(now, safeHoldMs, "disabled");
        }

        String exchange = normalizeExchange(snapshot.topExchange());
        List<Map<String, Object>> impactedSymbols = exchange.isBlank()
                ? List.of()
                : clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(
                        snapshot.windowMinutes(),
                        exchange,
                        safeSymbolLimit);
        List<String> suppressedSymbols = impactedSymbols.stream()
                .map(row -> stringValue(row.get("std_symbol")))
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .toList();

        boolean hasQuarantinePressure = snapshot.recentQuarantinedEvents() >= snapshot.warningThreshold();
        boolean lowDqScore = snapshot.minRejectedDqScore() > 0d
                && snapshot.minRejectedDqScore() <= Math.max(0.01d, dqRemediationScoreSuppressionThreshold);
        boolean active = (hasQuarantinePressure || lowDqScore)
                && !exchange.isBlank();
        boolean forceLoadShedding = active && "ALERT".equalsIgnoreCase(snapshot.status());
        boolean pauseExchange = forceLoadShedding && suppressedSymbols.size() >= safeSymbolLimit;
        if (!active) {
            return inactiveRemediationPlan(now, safeHoldMs, "stable");
        }

        String action = pauseExchange
                ? "PAUSE_EXCHANGE_AND_REDUCE_LOAD"
                : (forceLoadShedding
                ? "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS"
                : "SUPPRESS_SYMBOLS");
        String reason = "dqIncident=" + snapshot.status()
                + ",exchange=" + exchange
                + ",topReason=" + (snapshot.topReasonCode().isBlank() ? "UNKNOWN" : snapshot.topReasonCode())
                + (lowDqScore ? ",lowDqScore=" + snapshot.minRejectedDqScore() : "");
        return new DqRemediationPlan(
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
                impactedSymbols);
    }

    private boolean shouldBroadcast(DqIncidentSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        if (!snapshot.status().equalsIgnoreCase(lastBroadcastStatus)) {
            return true;
        }
        return snapshot.escalated() && (snapshot.updatedAt() - lastBroadcastAtMs) >= Math.max(60_000L, dqIncidentBroadcastCooldownMs);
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

    private DqRemediationPlan inactiveRemediationPlan(long now, long holdMs, String reason) {
        return new DqRemediationPlan(
                false,
                "NONE",
                "NONE",
                "PASS",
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
                List.of());
    }

    private DqRemediationPlan resolveEffectivePlan(DqIncidentSnapshot snapshot,
            DqRemediationPlan autoPlan,
            DqManualOverrideSnapshot manualOverride) {
        if (manualOverride == null || !manualOverride.active()) {
            return autoPlan;
        }
        long now = System.currentTimeMillis();
        long ttlMs = Math.max(60_000L, manualOverride.expireAt() - now);
        List<Map<String, Object>> impactedSymbols = manualOverride.suppressedSymbols().stream()
                .map(symbol -> {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("std_symbol", symbol);
                    payload.put("rejected_count", snapshot == null ? 0L : snapshot.recentQuarantinedEvents());
                    return payload;
                })
                .toList();
        return new DqRemediationPlan(
                true,
                manualOverride.action(),
                manualOverride.scope(),
                snapshot == null ? "MANUAL" : snapshot.status(),
                manualOverride.exchange(),
                manualOverride.suppressedSymbols(),
                manualOverride.forceLoadShedding(),
                manualOverride.pauseExchange(),
                buildManualOverrideReason(manualOverride),
                snapshot == null ? defaultIfBlank(manualOverride.note(), "manual-override") : snapshot.statusReason(),
                snapshot == null ? 0L : snapshot.recentQuarantinedEvents(),
                snapshot == null ? "" : snapshot.topReasonCode(),
                ttlMs,
                now,
                manualOverride.expireAt(),
                impactedSymbols);
    }

    private String buildManualOverrideReason(DqManualOverrideSnapshot manualOverride) {
        List<String> reasons = new ArrayList<>();
        reasons.add("manualOverride=" + manualOverride.action());
        if (!manualOverride.exchange().isBlank()) {
            reasons.add("exchange=" + manualOverride.exchange());
        }
        if (!manualOverride.operator().isBlank()) {
            reasons.add("operator=" + manualOverride.operator());
        }
        if (!manualOverride.ticketId().isBlank()) {
            reasons.add("ticket=" + manualOverride.ticketId());
        }
        if (!manualOverride.note().isBlank()) {
            reasons.add(manualOverride.note());
        }
        return String.join(",", reasons);
    }

    private DqRemediationPlan defaultRemediationPlan() {
        return inactiveRemediationPlan(System.currentTimeMillis(), Math.max(60_000L, dqRemediationHoldMs), "not-evaluated-yet");
    }

    private DqManualOverrideSnapshot defaultManualOverride() {
        return DqManualOverrideSnapshot.inactive("not-configured");
    }

    private DqIncidentAcknowledgement defaultAcknowledgement() {
        return DqIncidentAcknowledgement.inactive("not-acknowledged");
    }

    private String normalizeExchange(String exchange) {
        if (exchange == null || exchange.isBlank()) {
            return "";
        }
        String normalized = exchange.trim().toUpperCase();
        return switch (normalized) {
            case "BINANCE", "OKX", "BYBIT" -> normalized;
            default -> normalized;
        };
    }

    private void persistRemediationAuditIfNeeded(DqRemediationPlan previousPlan, DqRemediationPlan currentPlan) {
        if (!requiresAudit(previousPlan, currentPlan)) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("changeType", deriveAuditChangeType(previousPlan, currentPlan));
        payload.put("active", currentPlan.active());
        payload.put("action", currentPlan.action());
        payload.put("scope", currentPlan.scope());
        payload.put("exchange", currentPlan.exchange());
        payload.put("forceLoadShedding", currentPlan.forceLoadShedding());
        payload.put("pauseExchange", currentPlan.pauseExchange());
        payload.put("suppressedSymbols", currentPlan.suppressedSymbols());
        payload.put("suppressedSymbolCount", currentPlan.suppressedSymbols() == null ? 0 : currentPlan.suppressedSymbols().size());
        payload.put("reason", currentPlan.reason());
        payload.put("incidentReason", currentPlan.incidentReason());
        payload.put("incidentStatus", currentPlan.incidentStatus());
        payload.put("updatedAt", currentPlan.updatedAt());
        payload.put("expireAt", currentPlan.expireAt());
        try {
            ListOperations<String, Object> listOperations = redisTemplate.opsForList();
            listOperations.leftPush(REMEDIATION_AUDIT_REDIS_KEY, payload);
            listOperations.trim(REMEDIATION_AUDIT_REDIS_KEY, 0, Math.max(0, dqRemediationAuditLimit - 1));
            redisTemplate.expire(REMEDIATION_AUDIT_REDIS_KEY, 7, TimeUnit.DAYS);
        } catch (Exception ex) {
            log.warn("Persist remediation audit failed: {}", ex.getMessage());
        }
    }

    private Map<String, Object> buildRealtimePayload(DqIncidentSnapshot snapshot,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot manualOverride,
            DqIncidentAcknowledgement acknowledgement) {
        Map<String, Object> payload = snapshot.toMap();
        payload.put("type", "DQ_INCIDENT");
        payload.put("remediation", remediationPayload(snapshot, remediationPlan));
        payload.put("manualOverride", manualOverride == null ? defaultManualOverride().toMap() : manualOverride.toMap());
        payload.put("acknowledgement", acknowledgement == null ? defaultAcknowledgement().toMap() : acknowledgement.toMap());
        return payload;
    }

    private DqIncidentSnapshot withLifecycleState(DqIncidentSnapshot snapshot,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot manualOverride,
            DqIncidentAcknowledgement acknowledgement) {
        DqIncidentSnapshot previous = latestSnapshot.get();
        DqIncidentLifecycle lifecycle = transitionLifecycle(previous, snapshot, remediationPlan, manualOverride, acknowledgement);
        DqIncidentSnapshot enriched = snapshot.withLifecycle(
                lifecycle.status(),
                lifecycle.reason(),
                lifecycle.updatedAt(),
                lifecycle.operatorActionRequired());
        persistIncidentLifecycleAuditIfNeeded(previous, enriched);
        return enriched;
    }

    private DqIncidentLifecycle transitionLifecycle(DqIncidentSnapshot previous,
            DqIncidentSnapshot current,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot manualOverride,
            DqIncidentAcknowledgement acknowledgement) {
        long now = System.currentTimeMillis();
        String previousStatus = previous == null ? "CLOSED" : defaultIfBlank(previous.lifecycleStatus(), "CLOSED");
        boolean signalActive = current != null
                && !"PASS".equalsIgnoreCase(current.status())
                && !"STARTING".equalsIgnoreCase(current.status());
        boolean remediationActive = remediationPlan != null && remediationPlan.active();
        boolean manualActive = manualOverride != null && manualOverride.active();
        boolean acknowledged = acknowledgement != null && acknowledgement.active();

        String nextStatus;
        if (signalActive && (remediationActive || manualActive)) {
            nextStatus = "MITIGATING";
        } else if (signalActive) {
            nextStatus = "OPEN";
        } else if ("OPEN".equalsIgnoreCase(previousStatus) || "MITIGATING".equalsIgnoreCase(previousStatus)) {
            nextStatus = "RECOVERING";
        } else if ("RECOVERING".equalsIgnoreCase(previousStatus)) {
            nextStatus = "CLOSED";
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
        return new DqIncidentLifecycle(nextStatus, reason, updatedAt, operatorActionRequired);
    }

    private String buildLifecycleReason(String lifecycleStatus,
            DqIncidentSnapshot snapshot,
            DqRemediationPlan remediationPlan,
            DqManualOverrideSnapshot manualOverride,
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

    private void persistIncidentLifecycleAuditIfNeeded(DqIncidentSnapshot previousSnapshot,
            DqIncidentSnapshot currentSnapshot) {
        if (currentSnapshot == null) {
            return;
        }
        String previousLifecycle = previousSnapshot == null ? "" : stringValue(previousSnapshot.lifecycleStatus());
        String currentLifecycle = stringValue(currentSnapshot.lifecycleStatus());
        String previousStatus = previousSnapshot == null ? "" : stringValue(previousSnapshot.status());
        String currentStatus = stringValue(currentSnapshot.status());
        if (previousLifecycle.equalsIgnoreCase(currentLifecycle) && previousStatus.equalsIgnoreCase(currentStatus)) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("previousLifecycleStatus", previousLifecycle);
        payload.put("lifecycleStatus", currentLifecycle);
        payload.put("previousStatus", previousStatus);
        payload.put("status", currentStatus);
        payload.put("severity", currentSnapshot.severity());
        payload.put("reason", currentSnapshot.lifecycleReason());
        payload.put("operatorActionRequired", currentSnapshot.operatorActionRequired());
        payload.put("recentQuarantinedEvents", currentSnapshot.recentQuarantinedEvents());
        payload.put("topExchange", currentSnapshot.topExchange());
        payload.put("topReasonCode", currentSnapshot.topReasonCode());
        payload.put("updatedAt", currentSnapshot.lifecycleUpdatedAt());
        try {
            ListOperations<String, Object> listOperations = redisTemplate.opsForList();
            listOperations.leftPush(INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY, payload);
            listOperations.trim(INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY, 0, Math.max(0, dqIncidentLifecycleAuditLimit - 1));
            redisTemplate.expire(INCIDENT_LIFECYCLE_AUDIT_REDIS_KEY, 7, TimeUnit.DAYS);
        } catch (Exception ex) {
            log.warn("Persist incident lifecycle audit failed: {}", ex.getMessage());
        }
    }

    private Map<String, Object> remediationPayload(DqIncidentSnapshot snapshot, DqRemediationPlan remediationPlan) {
        Map<String, Object> payload = new LinkedHashMap<>(remediationPlan.toMap());
        if (snapshot != null) {
            payload.put("incidentLifecycleStatus", snapshot.lifecycleStatus());
            payload.put("incidentLifecycleReason", snapshot.lifecycleReason());
            payload.put("operatorActionRequired", snapshot.operatorActionRequired());
            payload.put("autoSuppression", buildAutoSuppressionState(snapshot, remediationPlan));
            payload.put("gapReport", buildGapReport(snapshot, remediationPlan));
        }
        return payload;
    }

    private Map<String, Object> buildAutoSuppressionState(DqIncidentSnapshot snapshot, DqRemediationPlan remediationPlan) {
        Map<String, Object> payload = new LinkedHashMap<>();
        double threshold = Math.max(0.01d, dqRemediationScoreSuppressionThreshold);
        boolean scoreTriggered = snapshot != null
                && snapshot.minRejectedDqScore() > 0d
                && snapshot.minRejectedDqScore() <= threshold;
        payload.put("enabled", dqRemediationEnabled);
        payload.put("active", remediationPlan != null && remediationPlan.active());
        payload.put("scoreTriggered", scoreTriggered);
        payload.put("scoreThreshold", threshold);
        payload.put("minRejectedDqScore", snapshot == null ? 0d : snapshot.minRejectedDqScore());
        payload.put("cooldownMs", Math.max(60_000L, dqRemediationRecoveryCooldownMs));
        payload.put("expireAt", remediationPlan == null ? 0L : remediationPlan.expireAt());
        return payload;
    }

    private Map<String, Object> buildGapReport(DqIncidentSnapshot snapshot, DqRemediationPlan remediationPlan) {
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
        payload.put("generatedAt", System.currentTimeMillis());
        return payload;
    }

    private Map<String, Object> recommendedReplayScope(DqIncidentSnapshot snapshot, DqRemediationPlan remediationPlan) {
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("exchange", remediationPlan == null ? (snapshot == null ? "" : snapshot.topExchange()) : remediationPlan.exchange());
        scope.put("symbols", remediationPlan == null ? List.of() : remediationPlan.suppressedSymbols());
        scope.put("windowMinutes", snapshot == null ? 0 : snapshot.windowMinutes());
        scope.put("reasonCode", snapshot == null ? "" : snapshot.topReasonCode());
        return scope;
    }

    private record DqIncidentLifecycle(
            String status,
            String reason,
            long updatedAt,
            boolean operatorActionRequired) {
    }

    private List<Map<String, Object>> readAuditHistory(String redisKey, int limit, int configuredLimit, String label) {
        int safeLimit = Math.max(1, Math.min(limit, Math.max(1, configuredLimit)));
        try {
            ListOperations<String, Object> listOperations = redisTemplate.opsForList();
            List<Object> rows = listOperations.range(redisKey, 0, safeLimit - 1);
            if (rows == null || rows.isEmpty()) {
                return List.of();
            }
            return rows.stream()
                    .map(this::toMap)
                    .filter(map -> !map.isEmpty())
                    .toList();
        } catch (Exception ex) {
            log.warn("Read {} audit history failed: {}", label, ex.getMessage());
            return List.of();
        }
    }

    private DqManualOverrideSnapshot loadManualOverride() {
        try {
            Map<String, Object> payload = toMap(redisTemplate.opsForValue().get(MANUAL_OVERRIDE_REDIS_KEY));
            if (payload.isEmpty()) {
                return defaultManualOverride();
            }
            long now = System.currentTimeMillis();
            long expireAt = MonitoringUtils.toLong(payload.get("expireAt"));
            boolean active = toBoolean(payload.get("active")) && (expireAt <= 0L || expireAt > now);
            return new DqManualOverrideSnapshot(
                    active,
                    stringValue(payload.get("action")),
                    stringValue(payload.get("scope")),
                    normalizeExchange(payload.get("exchange") == null ? "" : String.valueOf(payload.get("exchange"))),
                    toStringList(payload.get("suppressedSymbols")),
                    toBoolean(payload.get("forceLoadShedding")) && active,
                    toBoolean(payload.get("pauseExchange")) && active,
                    stringValue(payload.get("operator")),
                    stringValue(payload.get("note")),
                    stringValue(payload.get("ticketId")),
                    MonitoringUtils.toLong(payload.get("updatedAt")),
                    expireAt);
        } catch (Exception ex) {
            log.warn("Failed to load manual remediation override: {}", ex.getMessage());
            return DqManualOverrideSnapshot.inactive("read-error");
        }
    }

    private void persistManualOverride(DqManualOverrideSnapshot snapshot) {
        long ttlMs = snapshot.active()
                ? Math.max(60_000L, snapshot.expireAt() - System.currentTimeMillis())
                : Math.max(60_000L, Math.min(dqRemediationHoldMs, 300_000L));
        redisTemplate.opsForValue().set(
                MANUAL_OVERRIDE_REDIS_KEY,
                snapshot.toMap(),
                ttlMs,
                TimeUnit.MILLISECONDS);
    }

    private void persistManualOverrideAudit(String changeType, DqManualOverrideSnapshot snapshot) {
        Map<String, Object> payload = new LinkedHashMap<>(snapshot.toMap());
        payload.put("changeType", changeType);
        try {
            ListOperations<String, Object> listOperations = redisTemplate.opsForList();
            listOperations.leftPush(MANUAL_OVERRIDE_AUDIT_REDIS_KEY, payload);
            listOperations.trim(MANUAL_OVERRIDE_AUDIT_REDIS_KEY, 0, Math.max(0, dqManualOverrideAuditLimit - 1));
            redisTemplate.expire(MANUAL_OVERRIDE_AUDIT_REDIS_KEY, 7, TimeUnit.DAYS);
        } catch (Exception ex) {
            log.warn("Persist manual override audit failed: {}", ex.getMessage());
        }
    }

    private DqIncidentAcknowledgement loadAcknowledgement() {
        try {
            Map<String, Object> payload = toMap(redisTemplate.opsForValue().get(INCIDENT_ACK_REDIS_KEY));
            if (payload.isEmpty()) {
                return defaultAcknowledgement();
            }
            long now = System.currentTimeMillis();
            long expireAt = MonitoringUtils.toLong(payload.get("expireAt"));
            boolean active = toBoolean(payload.get("active")) && (expireAt <= 0L || expireAt > now);
            return new DqIncidentAcknowledgement(
                    active,
                    stringValue(payload.get("operator")),
                    stringValue(payload.get("note")),
                    stringValue(payload.get("ticketId")),
                    stringValue(payload.get("incidentStatus")),
                    stringValue(payload.get("incidentReason")),
                    MonitoringUtils.toLong(payload.get("updatedAt")),
                    expireAt);
        } catch (Exception ex) {
            log.warn("Failed to load incident acknowledgement: {}", ex.getMessage());
            return DqIncidentAcknowledgement.inactive("read-error");
        }
    }

    private void persistAcknowledgement(DqIncidentAcknowledgement acknowledgement) {
        long ttlMs = acknowledgement.active()
                ? Math.max(60_000L, acknowledgement.expireAt() - System.currentTimeMillis())
                : Math.max(60_000L, Math.min(dqIncidentAckTtlMs, 300_000L));
        redisTemplate.opsForValue().set(
                INCIDENT_ACK_REDIS_KEY,
                acknowledgement.toMap(),
                ttlMs,
                TimeUnit.MILLISECONDS);
    }

    private void persistAcknowledgementAudit(String changeType, DqIncidentAcknowledgement acknowledgement) {
        Map<String, Object> payload = new LinkedHashMap<>(acknowledgement.toMap());
        payload.put("changeType", changeType);
        try {
            ListOperations<String, Object> listOperations = redisTemplate.opsForList();
            listOperations.leftPush(INCIDENT_ACK_AUDIT_REDIS_KEY, payload);
            listOperations.trim(INCIDENT_ACK_AUDIT_REDIS_KEY, 0, Math.max(0, dqIncidentAckAuditLimit - 1));
            redisTemplate.expire(INCIDENT_ACK_AUDIT_REDIS_KEY, 7, TimeUnit.DAYS);
        } catch (Exception ex) {
            log.warn("Persist incident acknowledgement audit failed: {}", ex.getMessage());
        }
    }

    private boolean requiresAudit(DqRemediationPlan previousPlan, DqRemediationPlan currentPlan) {
        if (previousPlan == null) {
            return currentPlan != null && currentPlan.active();
        }
        if (currentPlan == null) {
            return previousPlan.active();
        }
        return previousPlan.active() != currentPlan.active()
                || !stringValue(previousPlan.action()).equalsIgnoreCase(stringValue(currentPlan.action()))
                || !stringValue(previousPlan.scope()).equalsIgnoreCase(stringValue(currentPlan.scope()))
                || !stringValue(previousPlan.exchange()).equalsIgnoreCase(stringValue(currentPlan.exchange()))
                || previousPlan.forceLoadShedding() != currentPlan.forceLoadShedding()
                || previousPlan.pauseExchange() != currentPlan.pauseExchange()
                || !previousPlan.suppressedSymbols().equals(currentPlan.suppressedSymbols());
    }

    private String deriveAuditChangeType(DqRemediationPlan previousPlan, DqRemediationPlan currentPlan) {
        boolean previousActive = previousPlan != null && previousPlan.active();
        boolean currentActive = currentPlan != null && currentPlan.active();
        if (!previousActive && currentActive) {
            return "ACTIVATED";
        }
        if (previousActive && !currentActive) {
            return "RECOVERED";
        }
        if (previousActive && currentActive) {
            return "UPDATED";
        }
        return "NOOP";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (key != null) {
                    result.put(String.valueOf(key), item);
                }
            });
            return result;
        }
        return Map.of();
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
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

    private String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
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

    private double boundedDouble(Object value) {
        double numeric = MonitoringUtils.toDouble(value);
        if (Double.isNaN(numeric) || Double.isInfinite(numeric) || numeric < 0) {
            return 0.0d;
        }
        return numeric;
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
                0.0d,
                0.0d,
                "STARTING",
                0.0d,
                0.0d,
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
            double avgRejectedDqScore,
            double minRejectedDqScore,
            String sourceHealthStatus,
            double sourceGlobalCoverage,
            double minHealthyCoverage,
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
                double avgRejectedDqScore,
                double minRejectedDqScore,
                String sourceHealthStatus,
                double sourceGlobalCoverage,
                double minHealthyCoverage,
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

    public record DqRemediationPlan(
            boolean active,
            String action,
            String scope,
            String incidentStatus,
            String exchange,
            List<String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange,
            String reason,
            String incidentReason,
            long recentQuarantinedEvents,
            String topReasonCode,
            long ttlMs,
            long updatedAt,
            long expireAt,
            List<Map<String, Object>> impactedSymbols) {

        public Map<String, Object> toMap() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("active", active);
            payload.put("action", action);
            payload.put("scope", scope);
            payload.put("incidentStatus", incidentStatus);
            payload.put("exchange", exchange);
            payload.put("suppressedSymbols", suppressedSymbols);
            payload.put("suppressedSymbolCount", suppressedSymbols == null ? 0 : suppressedSymbols.size());
            payload.put("forceLoadShedding", forceLoadShedding);
            payload.put("pauseExchange", pauseExchange);
            payload.put("reason", reason);
            payload.put("incidentReason", incidentReason);
            payload.put("recentQuarantinedEvents", recentQuarantinedEvents);
            payload.put("topReasonCode", topReasonCode);
            payload.put("ttlMs", ttlMs);
            payload.put("updatedAt", updatedAt);
            payload.put("expireAt", expireAt);
            payload.put("impactedSymbols", impactedSymbols);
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
