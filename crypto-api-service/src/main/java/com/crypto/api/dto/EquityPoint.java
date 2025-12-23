package com.crypto.api.dto;

import java.math.BigDecimal;

/**
 * 资金曲线点
 */
public class EquityPoint {
    private long timestamp;
    private BigDecimal equity; // 总资产
    private BigDecimal cash; // 现金
    private BigDecimal position; // 持仓价值

    // Getters
    public long getTimestamp() {
        return timestamp;
    }

    public BigDecimal getEquity() {
        return equity;
    }

    public BigDecimal getCash() {
        return cash;
    }

    public BigDecimal getPosition() {
        return position;
    }

    // Setters
    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public void setEquity(BigDecimal equity) {
        this.equity = equity;
    }

    public void setCash(BigDecimal cash) {
        this.cash = cash;
    }

    public void setPosition(BigDecimal position) {
        this.position = position;
    }
}
