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
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Tenant/user scoped realtime execution risk configuration.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("risk_execution_configs")
public class RiskExecutionConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("user_id")
    private Long userId;

    @TableField("symbol")
    private String symbol;

    @TableField("risk_pct")
    private BigDecimal riskPct;

    @TableField("account_equity")
    private BigDecimal accountEquity;

    @TableField("exposure_warn_pct")
    private BigDecimal exposureWarnPct;

    @TableField("exposure_limit_pct")
    private BigDecimal exposureLimitPct;

    @TableField("account_provider")
    private String accountProvider;

    @TableField("config_version")
    private String configVersion;

    @TableField("enabled")
    private Boolean enabled;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
