package com.crypto.api.dto;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 回测参数
 */
public class BacktestParams {
    private String symbol; // 交易对
    private long startTime; // 开始时间
    private long endTime; // 结束时间
    private BigDecimal initialCash; // 初始资金
    private String strategyType; // 策略类型
    private Map<String, Object> strategyParams; // 策略参数

    // Getters
    public String getSymbol() {
        return symbol;
    }

    public long getStartTime() {
        return startTime;
    }

    public long getEndTime() {
        return endTime;
    }

    public BigDecimal getInitialCash() {
        return initialCash;
    }

    public String getStrategyType() {
        return strategyType;
    }

    public Map<String, Object> getStrategyParams() {
        return strategyParams;
    }

    // Setters
    public void setSymbol(String symbol) {
        this.symbol = symbol;
    }

    public void setStartTime(long startTime) {
        this.startTime = startTime;
    }

    public void setEndTime(long endTime) {
        this.endTime = endTime;
    }

    public void setInitialCash(BigDecimal initialCash) {
        this.initialCash = initialCash;
    }

    public void setStrategyType(String strategyType) {
        this.strategyType = strategyType;
    }

    public void setStrategyParams(Map<String, Object> strategyParams) {
        this.strategyParams = strategyParams;
    }
}
