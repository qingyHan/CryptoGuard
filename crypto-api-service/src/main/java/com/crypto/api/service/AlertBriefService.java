package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.crypto.api.cognition.sidecar.CognitionPyClient;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;

@Slf4j
@Service
public class AlertBriefService {

    private static final String JSON_TYPE_HANDLER_MAPPING =
            "typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler";

    private final CognitionPyClient cognitionPyClient;
    private final AlertRecordMapper alertRecordMapper;
    private final WebSocketPushService webSocketPushService;
    private final Executor executor;

    public AlertBriefService(CognitionPyClient cognitionPyClient,
            AlertRecordMapper alertRecordMapper,
            WebSocketPushService webSocketPushService,
            @Qualifier("alertBriefExecutor") Executor executor) {
        this.cognitionPyClient = cognitionPyClient;
        this.alertRecordMapper = alertRecordMapper;
        this.webSocketPushService = webSocketPushService;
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
            log.warn("Alert brief scheduling failed: alertId={}, err={}", snapshot.getAlertId(), e.getMessage());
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
            persistBrief(alertRecord.getId(), brief);
        } catch (Exception e) {
            log.warn("Alert brief generation failed: alertId={}, err={}", alertRecord.getAlertId(), e.getMessage());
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
            webSocketPushService.pushAlertBrief(brief);
        }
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
            copy.setTriggerTime(LocalDateTime.now());
        }
        return copy;
    }
}
