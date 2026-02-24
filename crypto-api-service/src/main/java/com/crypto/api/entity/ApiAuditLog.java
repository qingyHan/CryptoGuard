package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * API 审计日志
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("api_audit_logs")
public class ApiAuditLog implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("user_id")
    private Long userId;

    @TableField("endpoint")
    private String endpoint;

    @TableField("method")
    private String method;

    @TableField("request_id")
    private String requestId;

    @TableField("client_ip")
    private String clientIp;

    @TableField("status_code")
    private Integer statusCode;

    @TableField("duration_ms")
    private Long durationMs;

    @TableField("created_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}

