package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.BacktestParams;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaperTradingSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private String accountId;
    private String symbol;
    private String strategyType;
    private String status;
    private boolean advisoryOnly;
    private BigDecimal initialCash;
    private BacktestResult result;
    private long updatedAt;

    @JsonIgnore
    private BacktestTradingEngine.State engineState;

    @JsonIgnore
    private BacktestParams params;
}
