package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.crypto.api.cognition.outbound.CognitionPyClient;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

@Slf4j
@Service
public class AlertBriefService {

    private static final String JSON_TYPE_HANDLER_MAPPING =
            "typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler";
    private static final Set<String> ALLOWED_EVIDENCE_PROVENANCE =
            Set.of("OBSERVED", "DERIVED", "SYNTHETIC", "UNKNOWN");
    private static final Set<String> ALLOWED_DATA_MISSING_REASONS = Set.of(
            "missing_project_evidence",
            "project_evidence_empty",
            "project_evidence_timeout",
            "project_evidence_unavailable");

    private final CognitionPyClient cognitionPyClient;
    private final AlertRecordMapper alertRecordMapper;
    private final RealtimeEventPublisher webSocketPushService;
    private final KpiEventService kpiEventService;
    private final Executor executor;

    public AlertBriefService(CognitionPyClient cognitionPyClient,
            AlertRecordMapper alertRecordMapper,
            RealtimeEventPublisher webSocketPushService,
            KpiEventService kpiEventService,
            @Qualifier("alertBriefExecutor") Executor executor) {
        this.cognitionPyClient = cognitionPyClient;
        this.alertRecordMapper = alertRecordMapper;
        this.webSocketPushService = webSocketPushService;
        this.kpiEventService = kpiEventService;
        this.executor = executor;
    }

    public void submitBriefGeneration(AlertRecord alertRecord) {
        if (!shouldGenerateBrief(alertRecord)) {
            return;
        }
        AlertRecord snapshot = copyAlert(alertRecord);
        try {
            executor.execute(() -> generateAndPersist(snapshot));
        } catch (Exception e) {
            log.warn("Alert brief scheduling failed: alertId={}, reason={}",
                    snapshot.getAlertId(), FailureDiagnostics.exceptionType(e));
        }
    }

    private boolean shouldGenerateBrief(AlertRecord alertRecord) {
        if (alertRecord == null || alertRecord.getId() == null) {
            return false;
        }
        AlertSeverity severity = alertRecord.getSeverity();
        return severity == AlertSeverity.HIGH || severity == AlertSeverity.CRITICAL;
    }

    private void generateAndPersist(AlertRecord alertRecord) {
        try {
            Map<String, Object> brief = new LinkedHashMap<>(cognitionPyClient.generateBrief(buildRequest(alertRecord)));
            brief.put("isAdvisoryOnly", true);
            ensureEvidenceRefs(alertRecord, brief);
            persistBrief(alertRecord.getId(), brief);
        } catch (Exception e) {
            log.warn("Alert brief generation failed: alertId={}, reason={}",
                    alertRecord.getAlertId(), FailureDiagnostics.exceptionType(e));
        }
    }

    private void ensureEvidenceRefs(AlertRecord alertRecord, Map<String, Object> brief) {
        Object evidenceRefs = brief.get("evidenceRefs");
        if (evidenceRefs instanceof List<?> refs && !refs.isEmpty()) {
            List<Map<String, Object>> normalizedRefs = normalizeEvidenceRefs(refs);
            if (!normalizedRefs.isEmpty()) {
                brief.put("evidenceRefs", normalizedRefs);
                return;
            }
        }

        String alertId = String.valueOf(brief.getOrDefault(
                "alertId",
                alertRecord.getAlertId() == null ? alertRecord.getId() : alertRecord.getAlertId()));
        Map<String, Object> payloadForHash = new LinkedHashMap<>();
        payloadForHash.put("alertId", alertId);
        payloadForHash.put("summary", brief.get("summary"));
        payloadForHash.put("recommendation", brief.get("recommendation"));
        payloadForHash.put("generatedAt", brief.get("generatedAt"));

        Map<String, Object> fallbackRef = new LinkedHashMap<>();
        fallbackRef.put("nodeId", "brief:" + safeNodeSegment(alertId) + ":0:java-alert-brief");
        fallbackRef.put("type", "alert_brief_service");
        fallbackRef.put("toolName", "alert_brief_service");
        fallbackRef.put("source", "java-api");
        fallbackRef.put("provenance", "UNKNOWN");
        fallbackRef.put("observedAt", brief.get("generatedAt"));
        fallbackRef.put("payloadHash", sha256(payloadForHash.toString()));
        brief.put("evidenceRefs", List.of(fallbackRef));
    }

    private List<Map<String, Object>> normalizeEvidenceRefs(List<?> refs) {
        List<Map<String, Object>> normalizedRefs = new ArrayList<>();
        for (Object ref : refs) {
            if (!(ref instanceof Map<?, ?> refMap)) {
                continue;
            }
            Map<String, Object> normalizedRef = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : refMap.entrySet()) {
                if (entry.getKey() != null) {
                    normalizedRef.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            normalizeEvidenceProvenance(normalizedRef);
            normalizedRefs.add(normalizedRef);
        }
        return normalizedRefs;
    }

    private void normalizeEvidenceProvenance(Map<String, Object> ref) {
        Object rawProvenance = ref.get("provenance");
        String normalized = rawProvenance == null
                ? ""
                : String.valueOf(rawProvenance).trim().toUpperCase(Locale.ROOT);
        if (ALLOWED_EVIDENCE_PROVENANCE.contains(normalized)) {
            ref.put("provenance", normalized);
            return;
        }
        if (rawProvenance != null) {
            ref.put("originalProvenance", String.valueOf(rawProvenance));
        }
        ref.put("provenance", "UNKNOWN");
        ref.put("provenanceWarning", "INVALID_PROVENANCE_NORMALIZED");
    }

    private String safeNodeSegment(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.trim().replaceAll("\\s+", "_");
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private Map<String, Object> buildRequest(AlertRecord alertRecord) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("alertId", alertRecord.getAlertId() == null ? String.valueOf(alertRecord.getId()) : alertRecord.getAlertId());
        request.put("symbol", alertRecord.getSymbol());
        request.put("alertType", alertRecord.getAlertType() == null ? "UNKNOWN" : alertRecord.getAlertType().name());
        request.put("severity", alertRecord.getSeverity() == null ? "UNKNOWN" : alertRecord.getSeverity().name());
        request.put("triggerTime", alertRecord.getTriggerTime() == null
                ? System.currentTimeMillis()
                : DateTimeUtil.utcDateTimeToTimestamp(alertRecord.getTriggerTime()));
        request.put("metadata", alertRecord.getMetadata() == null ? Map.of() : alertRecord.getMetadata());
        request.put("message", alertRecord.getMessage());
        request.put("currentPrice", alertRecord.getCurrentPrice());
        request.put("changePercent", alertRecord.getChangePercent());
        return request;
    }

    private void persistBrief(Long id, Map<String, Object> brief) {
        AlertRecordPO existing = alertRecordMapper.selectById(id);
        if (existing == null) {
            return;
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (existing.getMetadata() != null) {
            metadata.putAll(existing.getMetadata());
        }
        metadata.put("brief", brief);

        LambdaUpdateWrapper<AlertRecordPO> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(AlertRecordPO::getId, id)
                .set(AlertRecordPO::getMetadata, metadata, JSON_TYPE_HANDLER_MAPPING)
                .set(AlertRecordPO::getUpdatedAt, DateTimeUtil.nowUtc());
        int updated = alertRecordMapper.update(null, updateWrapper);
        if (updated > 0) {
            try {
                webSocketPushService.pushAlertBrief(existing.getTenantId(), existing.getUserId(), brief);
            } catch (RuntimeException pushFailed) {
                // 简报已入库，告警详情照样能读到；推送失败只是没有实时到达（推送服务已计数），不算生成失败
                log.warn("Alert brief stored but its realtime push failed: alertId={}, reason={}",
                        existing.getAlertId(), FailureDiagnostics.exceptionType(pushFailed));
            }
            recordBriefKpiEvent(existing, brief);
        }
    }

    private void recordBriefKpiEvent(AlertRecordPO existing, Map<String, Object> brief) {
        List<?> refs = brief.get("evidenceRefs") instanceof List<?> list ? list : List.of();
        long warningCount = refs.stream()
                .filter(ref -> ref instanceof Map<?, ?> refMap && refMap.get("provenanceWarning") != null)
                .count();
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("evidenceRefCount", refs.size());
        extra.put("provenanceWarningCount", warningCount);
        extra.put("hasProvenanceWarning", warningCount > 0);
        if (warningCount > 0) {
            extra.put("provenanceWarning", "INVALID_PROVENANCE_NORMALIZED");
        }
        extra.put("isAdvisoryOnly", true);
        extra.put("model", brief.get("model"));
        boolean grounded = grounded(brief, refs);
        extra.put("grounded", grounded);
        extra.put("evidenceCount", evidenceCount(brief, refs));
        if (!grounded) {
            extra.put("dataMissingReason", dataMissingReason(brief.get("dataMissingReason")));
        }
        String alertId = resolveBriefAlertId(existing, brief.get("alertId"));
        extra.put("source", "SERVER_AGENT");
        extra.put("decisionTraceId", "alert:" + safeDecisionTracePart(alertId));
        Long decisionTriggerTimestamp = alertTriggerTimestamp(existing);
        if (decisionTriggerTimestamp != null) {
            extra.put("decisionTriggerTimestamp", decisionTriggerTimestamp);
        }
        kpiEventService.recordEvent(
                "alert_brief_generated",
                alertId,
                existing.getSymbol(),
                null,
                generatedAtMillis(brief.get("generatedAt")),
                extra,
                existing.getTenantId()
        );
    }

    private boolean grounded(Map<String, Object> brief, List<?> refs) {
        Object value = brief.get("grounded");
        if (value instanceof Boolean bool) {
            return bool;
        }
        return refs.stream().anyMatch(ref -> ref instanceof Map<?, ?> map
                && !"evidence_unavailable".equals(String.valueOf(map.get("type"))));
    }

    private int evidenceCount(Map<String, Object> brief, List<?> refs) {
        Object value = brief.get("evidenceCount");
        if (value instanceof Number number) {
            return Math.max(0, number.intValue());
        }
        return (int) refs.stream().filter(ref -> ref instanceof Map<?, ?> map
                && !"evidence_unavailable".equals(String.valueOf(map.get("type")))).count();
    }

    private String dataMissingReason(Object value) {
        String reason = value == null ? "" : String.valueOf(value).trim();
        return ALLOWED_DATA_MISSING_REASONS.contains(reason)
                ? reason
                : "missing_project_evidence";
    }

    private String resolveBriefAlertId(AlertRecordPO existing, Object briefAlertId) {
        String candidate = briefAlertId == null ? "" : String.valueOf(briefAlertId).trim();
        if (!candidate.isBlank() && !"null".equalsIgnoreCase(candidate)) {
            return candidate;
        }
        String persistedAlertId = existing.getAlertId();
        if (persistedAlertId != null && !persistedAlertId.isBlank()) {
            return persistedAlertId;
        }
        return existing.getId() == null ? null : String.valueOf(existing.getId());
    }

    private String safeDecisionTracePart(String value) {
        String text = value == null ? "" : value.trim();
        if (text.isBlank()) {
            return "unknown";
        }
        return text.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private Long alertTriggerTimestamp(AlertRecordPO existing) {
        long triggerTimestamp = DateTimeUtil.utcDateTimeToTimestamp(existing.getTriggerTime());
        return triggerTimestamp > 0 ? triggerTimestamp : null;
    }

    private Long generatedAtMillis(Object generatedAt) {
        if (generatedAt instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    private AlertRecord copyAlert(AlertRecord source) {
        AlertRecord copy = AlertRecord.builder()
                .id(source.getId())
                .alertId(source.getAlertId())
                .alertType(source.getAlertType())
                .symbol(source.getSymbol())
                .severity(source.getSeverity())
                .triggerTime(source.getTriggerTime())
                .currentPrice(source.getCurrentPrice())
                .changePercent(source.getChangePercent())
                .message(source.getMessage())
                .metadata(source.getMetadata() == null ? null : new LinkedHashMap<>(source.getMetadata()))
                .strategyId(source.getStrategyId())
                .tenantId(source.getTenantId())
                .userId(source.getUserId())
                .sourceExchange(source.getSourceExchange())
                .dqScore(source.getDqScore())
                .lifecycleStatus(source.getLifecycleStatus())
                .fingerprint(source.getFingerprint())
                .dedupCount(source.getDedupCount())
                .firstSeenAt(source.getFirstSeenAt())
                .lastSeenAt(source.getLastSeenAt())
                .resolvedAt(source.getResolvedAt())
                .suppressedUntil(source.getSuppressedUntil())
                .routingChannel(source.getRoutingChannel())
                .isRead(source.getIsRead())
                .createdAt(source.getCreatedAt())
                .updatedAt(source.getUpdatedAt())
                .build();
        if (copy.getTriggerTime() == null) {
            copy.setTriggerTime(DateTimeUtil.nowUtc());
        }
        return copy;
    }
}
