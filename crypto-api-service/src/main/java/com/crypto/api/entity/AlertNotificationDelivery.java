package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Alert notification delivery audit record.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("alert_notification_deliveries")
public class AlertNotificationDelivery implements Serializable {

    private static final long serialVersionUID = 1L;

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

    @TableField("delivered_at")
    private LocalDateTime deliveredAt;

    @TableField("read_at")
    private LocalDateTime readAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
