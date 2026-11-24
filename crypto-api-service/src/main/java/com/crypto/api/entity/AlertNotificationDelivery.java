package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 告警通知与聚合摘要的送达审计记录。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("alert_notification_deliveries")
public class AlertNotificationDelivery implements Serializable {

    private static final long serialVersionUID = 1L;
    public static final String TYPE_ALERT = "ALERT";
    public static final String TYPE_ALERT_DIGEST = "ALERT_DIGEST";
    public static final String TYPE_ALERT_EVENT = "ALERT_EVENT";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("user_id")
    private Long userId;

    @TableField("username")
    private String username;

    @TableField("alert_record_id")
    private Long alertRecordId;

    @TableField("alert_id")
    private String alertId;

    @TableField("symbol")
    private String symbol;

    @TableField("severity")
    private String severity;

    @TableField("channel")
    private String channel;

    @TableField("delivery_status")
    private String deliveryStatus;

    @TableField("routing_reason")
    private String routingReason;

    @TableField("notification_type")
    private String notificationType;

    @TableField("payload_json")
    @JsonIgnore
    private String payloadJson;

    @TableField("idempotency_key")
    private String idempotencyKey;

    @TableField("attempt_count")
    private Integer attemptCount;

    @JsonIgnore
    @TableField(value = "claim_token", updateStrategy = FieldStrategy.ALWAYS)
    private String claimToken;

    @TableField(value = "next_attempt_at", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime nextAttemptAt;

    @TableField("window_start")
    private LocalDateTime windowStart;

    @TableField("window_end")
    private LocalDateTime windowEnd;

    @TableField("delivered_at")
    private LocalDateTime deliveredAt;

    @TableField("read_at")
    private LocalDateTime readAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
