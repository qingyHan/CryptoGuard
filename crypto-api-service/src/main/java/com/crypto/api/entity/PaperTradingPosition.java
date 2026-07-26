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

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("paper_trading_position")
public class PaperTradingPosition implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("account_id")
    private String accountId;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("user_id")
    private Long userId;

    @TableField("symbol")
    private String symbol;

    @TableField("strategy_type")
    private String strategyType;

    @TableField("status")
    private String status;

    @TableField("initial_cash")
    private BigDecimal initialCash;

    @TableField("trade_count")
    private Integer tradeCount;

    @TableField("feed_mode")
    private String feedMode;

    @TableField("`interval`")
    private String interval;

    @TableField("last_bar_timestamp")
    private Long lastBarTimestamp;

    @TableField("signal_source")
    private String signalSource;

    @TableField("last_signal")
    private String lastSignal;

    @TableField("data_source")
    private String dataSource;

    @TableField("data_freshness_ms")
    private Long dataFreshnessMs;

    @TableField("params_json")
    private String paramsJson;

    @TableField("engine_state_json")
    private String engineStateJson;

    @TableField("result_json")
    private String resultJson;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
