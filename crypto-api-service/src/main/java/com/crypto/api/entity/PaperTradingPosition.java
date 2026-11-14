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

    @TableField("last_feed_attempt_at")
    private LocalDateTime lastFeedAttemptAt;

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

    @TableField("feed_progress_json")
    private String feedProgressJson;

    /** 创建账户的受权回测来源；手工创建账户为空。 */
    @TableField("source_backtest_run_id")
    private String sourceBacktestRunId;

    /** 来源回测所使用的数据版本，仅作可追溯披露。 */
    @TableField("source_data_version")
    private String sourceDataVersion;

    /** 来源回测的构建版本，仅作可追溯披露。 */
    @TableField("source_code_version")
    private String sourceCodeVersion;

    /** 来源账户的规范化归属键，仅用于并发幂等约束，不对外暴露。 */
    @TableField("source_owner_key")
    private String sourceOwnerKey;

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
