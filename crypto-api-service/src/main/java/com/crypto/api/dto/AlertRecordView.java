package com.crypto.api.dto;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * 预警记录对外视图
 */
@Value
@Builder
public class AlertRecordView {
    Long id;
    String alertId;
    AlertType alertType;
    String symbol;
    AlertSeverity severity;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant triggerTime;
    BigDecimal currentPrice;
    BigDecimal changePercent;
    String message;
    Map<String, Object> metadata;
    Long strategyId;
    Long tenantId;
    Long userId;
    String sourceExchange;
    BigDecimal dqScore;
    Boolean isRead;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant createdAt;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant updatedAt;

    public static AlertRecordView from(AlertRecord alertRecord) {
        if (alertRecord == null) {
            return null;
        }
        return AlertRecordView.builder()
                .id(alertRecord.getId())
                .alertId(alertRecord.getAlertId())
                .alertType(alertRecord.getAlertType())
                .symbol(alertRecord.getSymbol())
                .severity(alertRecord.getSeverity())
                .triggerTime(alertRecord.getTriggerTime() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(alertRecord.getTriggerTime()))
                .currentPrice(alertRecord.getCurrentPrice())
                .changePercent(alertRecord.getChangePercent())
                .message(alertRecord.getMessage())
                .metadata(alertRecord.getMetadata())
                .strategyId(alertRecord.getStrategyId())
                .tenantId(alertRecord.getTenantId())
                .userId(alertRecord.getUserId())
                .sourceExchange(alertRecord.getSourceExchange())
                .dqScore(alertRecord.getDqScore())
                .isRead(alertRecord.getIsRead())
                .createdAt(alertRecord.getCreatedAt() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(alertRecord.getCreatedAt()))
                .updatedAt(alertRecord.getUpdatedAt() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(alertRecord.getUpdatedAt()))
                .build();
    }
}
