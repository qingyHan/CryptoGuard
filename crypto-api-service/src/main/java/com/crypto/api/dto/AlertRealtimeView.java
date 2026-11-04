package com.crypto.api.dto;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * 告警实时推送视图。
 *
 * <p>实时主题面向多个连接广播，不能携带租户、用户和已读状态等存储/权限字段；
 * 这些字段只通过已经授权的 HTTP 查询返回。</p>
 */
public record AlertRealtimeView(
        Long id,
        String alertId,
        AlertType alertType,
        String symbol,
        AlertSeverity severity,
        Instant triggerTime,
        BigDecimal currentPrice,
        BigDecimal changePercent,
        String message,
        Map<String, Object> metadata,
        String sourceExchange,
        BigDecimal dqScore,
        AlertLifecycleStatus lifecycleStatus,
        String fingerprint,
        Integer dedupCount,
        Instant firstSeenAt,
        Instant lastSeenAt,
        String routingChannel,
        /** 触发该告警的策略（FR-11）；非策略告警为 null。 */
        Long strategyId) {

    public static AlertRealtimeView from(AlertRecord alert) {
        if (alert == null) {
            return null;
        }
        return new AlertRealtimeView(
                alert.getId(),
                alert.getAlertId(),
                alert.getAlertType(),
                alert.getSymbol(),
                alert.getSeverity(),
                toInstant(alert.getTriggerTime()),
                alert.getCurrentPrice(),
                alert.getChangePercent(),
                alert.getMessage(),
                alert.getMetadata(),
                alert.getSourceExchange(),
                alert.getDqScore(),
                alert.getLifecycleStatus(),
                alert.getFingerprint(),
                alert.getDedupCount(),
                toInstant(alert.getFirstSeenAt()),
                toInstant(alert.getLastSeenAt()),
                alert.getRoutingChannel(),
                alert.getStrategyId());
    }

    private static Instant toInstant(java.time.LocalDateTime value) {
        return value == null ? null : DateTimeUtil.utcDateTimeToInstant(value);
    }
}
