package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 预警记录持久化实体类 (PO)
 * <p>
 * 用于承载 MyBatis Plus 元信息和数据库映射，实现数据库物理隔离解耦。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName(value = "alert_records", autoResultMap = true)
public class AlertRecordPO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String alertId;

    private AlertType alertType;

    private String symbol;

    private AlertSeverity severity;

    private LocalDateTime triggerTime;

    private BigDecimal currentPrice;

    private BigDecimal changePercent;

    private String message;

    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> metadata;

    public void setMetadata(Map<String, Object> metadata) {
        this.metadata = metadata == null ? null
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(metadata));
    }

    private Long strategyId;

    private Long tenantId;

    private Long userId;

    private String sourceExchange;

    private BigDecimal dqScore;

    private AlertLifecycleStatus lifecycleStatus;

    private String fingerprint;

    private Integer dedupCount;

    private LocalDateTime firstSeenAt;

    private LocalDateTime lastSeenAt;

    private LocalDateTime resolvedAt;

    private LocalDateTime suppressedUntil;

    private String routingChannel;

    private Boolean isRead;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /**
     * 从 DTO 转换为 PO
     */
    public static AlertRecordPO fromDTO(AlertRecord dto) {
        if (dto == null) {
            return null;
        }
        return AlertRecordPO.builder()
                .id(dto.getId())
                .alertId(dto.getAlertId())
                .alertType(dto.getAlertType())
                .symbol(dto.getSymbol())
                .severity(dto.getSeverity())
                .triggerTime(dto.getTriggerTime())
                .currentPrice(dto.getCurrentPrice())
                .changePercent(dto.getChangePercent())
                .message(dto.getMessage())
                .metadata(dto.getMetadata())
                .strategyId(dto.getStrategyId())
                .tenantId(dto.getTenantId())
                .userId(dto.getUserId())
                .sourceExchange(dto.getSourceExchange())
                .dqScore(dto.getDqScore())
                .lifecycleStatus(dto.getLifecycleStatus())
                .fingerprint(dto.getFingerprint())
                .dedupCount(dto.getDedupCount())
                .firstSeenAt(dto.getFirstSeenAt())
                .lastSeenAt(dto.getLastSeenAt())
                .resolvedAt(dto.getResolvedAt())
                .suppressedUntil(dto.getSuppressedUntil())
                .routingChannel(dto.getRoutingChannel())
                .isRead(dto.getIsRead())
                .createdAt(dto.getCreatedAt())
                .updatedAt(dto.getUpdatedAt())
                .build();
    }

    /**
     * 从 PO 转换为 DTO
     */
    public AlertRecord toDTO() {
        return AlertRecord.builder()
                .id(this.getId())
                .alertId(this.getAlertId())
                .alertType(this.getAlertType())
                .symbol(this.getSymbol())
                .severity(this.getSeverity())
                .triggerTime(this.getTriggerTime())
                .currentPrice(this.getCurrentPrice())
                .changePercent(this.getChangePercent())
                .message(this.getMessage())
                .metadata(this.getMetadata())
                .strategyId(this.getStrategyId())
                .tenantId(this.getTenantId())
                .userId(this.getUserId())
                .sourceExchange(this.getSourceExchange())
                .dqScore(this.getDqScore())
                .lifecycleStatus(this.getLifecycleStatus())
                .fingerprint(this.getFingerprint())
                .dedupCount(this.getDedupCount())
                .firstSeenAt(this.getFirstSeenAt())
                .lastSeenAt(this.getLastSeenAt())
                .resolvedAt(this.getResolvedAt())
                .suppressedUntil(this.getSuppressedUntil())
                .routingChannel(this.getRoutingChannel())
                .isRead(this.getIsRead())
                .createdAt(this.getCreatedAt())
                .updatedAt(this.getUpdatedAt())
                .build();
    }
}
