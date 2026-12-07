package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaperTradingSnapshot {

    private String accountId;
    private String symbol;
    private String strategyType;
    private String status;
    private boolean advisoryOnly;
    private BigDecimal initialCash;
    private BacktestResult result;
    /** 最近一次更新（epoch 毫秒）；库里没有时为 null。 */
    private Long updatedAt;
    private String feedMode;
    private String interval;
    private Long lastBarTimestamp;
    private String signal;
    private String signalSource;
    private String dataSource;
    private Long dataFreshnessMs;
    /** 实时推进与历史恢复的持久进度；旧账户未知时为空。 */
    private PaperTradingFeedProgress feedProgress;
    private String sourceBacktestRunId;
    private String sourceDataVersion;
    private String sourceCodeVersion;
    /**
     * 本次喂数是否推进了至少一根 Bar；读取账户时不作答（null，JSON 中省略）。
     */
    private Boolean accepted;
    /** 调试沿用 DUPLICATE / STALE；实时原因以 feedProgress 为准，无新 Bar 兼容返回 DUPLICATE。 */
    private String rejectReason;
    /** 账户的交易参数：手续费率（比例）、滑点（bps）与仓位比例。 */
    private BigDecimal feeRate;
    private Integer slippageBps;
    private BigDecimal positionSize;

    @JsonIgnore
    private Long tenantId;

    @JsonIgnore
    private BacktestTradingEngine.State engineState;

    @JsonIgnore
    private BacktestParams params;
}
