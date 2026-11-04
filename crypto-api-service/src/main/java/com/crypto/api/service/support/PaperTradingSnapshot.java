package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.BacktestParams;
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
    private String sourceBacktestRunId;
    private String sourceDataVersion;
    private String sourceCodeVersion;
    /**
     * 喂数应答中这根 Bar 是否被采纳（FR-22）；读取账户时不作答（null，JSON 中省略）。
     */
    private Boolean accepted;
    /** 未采纳的原因：DUPLICATE（与最新一根同时刻）或 STALE（早于最新一根）。 */
    private String rejectReason;
    /** 账户的交易参数（FR-21）：手续费率（比例）、滑点（bps）与仓位比例。 */
    private BigDecimal feeRate;
    private Integer slippageBps;
    private BigDecimal positionSize;

    @JsonIgnore
    private BacktestTradingEngine.State engineState;

    @JsonIgnore
    private BacktestParams params;
}
