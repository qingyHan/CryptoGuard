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
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 回测运行记录
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("backtest_runs")
public class BacktestRun implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("run_id")
    private String runId;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("user_id")
    private Long userId;

    @TableField("strategy_type")
    private String strategyType;

    @TableField("symbol")
    private String symbol;

    @TableField("interval_val")
    private String intervalVal;

    @TableField("start_time")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime startTime;

    @TableField("end_time")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime endTime;

    @TableField("initial_cash")
    private BigDecimal initialCash;

    @TableField("final_cash")
    private BigDecimal finalCash;

    @TableField("total_return")
    private BigDecimal totalReturn;

    @TableField("max_drawdown")
    private BigDecimal maxDrawdown;

    @TableField("sharpe_ratio")
    private BigDecimal sharpeRatio;

    @TableField("status")
    private String status;

    @TableField("params_json")
    private String paramsJson;

    @TableField("data_snapshot")
    private String dataSnapshot;

    @TableField("result_json")
    private String resultJson;

    @TableField("code_version")
    private String codeVersion;

    @TableField("created_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
