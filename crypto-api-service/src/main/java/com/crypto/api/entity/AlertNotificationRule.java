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
 * User or tenant scoped alert notification routing rule.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("alert_notification_rules")
public class AlertNotificationRule implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("user_id")
    private Long userId;

    @TableField("name")
    private String name;

    @TableField("symbol_pattern")
    private String symbolPattern;

    @TableField("severity_min")
    private String severityMin;

    @TableField("channel")
    private String channel;

    @TableField("enabled")
    private Boolean enabled;

    @TableField("quiet_hours_muted")
    private Boolean quietHoursMuted;

    @TableField("max_per_hour")
    private Integer maxPerHour;

    @TableField("routing_reason")
    private String routingReason;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
