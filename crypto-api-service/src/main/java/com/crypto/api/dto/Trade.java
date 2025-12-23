package com.crypto.api.dto;

import java.math.BigDecimal;

/**
 * 交易记录
 */
public class Trade {
    private long timestamp;
    private String type; // BUY/SELL
    private BigDecimal price;
    private BigDecimal quantity;
    private BigDecimal profit; // 此交易的盈亏
    private String signal; // 交易信号

    // Getters
    public long getTimestamp() {
        return timestamp;
    }

    public String getType() {
        return type;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public BigDecimal getProfit() {
        return profit;
    }

    public String getSignal() {
        return signal;
    }

    // Setters
    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public void setType(String type) {
        this.type = type;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public void setQuantity(BigDecimal quantity) {
        this.quantity = quantity;
    }

    public void setProfit(BigDecimal profit) {
        this.profit = profit;
    }

    public void setSignal(String signal) {
        this.signal = signal;
    }
}
