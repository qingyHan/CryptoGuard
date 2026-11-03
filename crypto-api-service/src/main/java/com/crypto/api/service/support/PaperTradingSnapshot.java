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

    @JsonIgnore
    private BacktestTradingEngine.State engineState;

    @JsonIgnore
    private BacktestParams params;
}
