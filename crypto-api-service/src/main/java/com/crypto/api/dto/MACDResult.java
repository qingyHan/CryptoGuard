package com.crypto.api.dto;

/**
 * MACD计算结果
 */
public class MACDResult {
    private double macd; // MACD值
    private double signal; // Signal线
    private double histogram; // 柱状图
    private String signalType; // 信号类型: BUY, SELL, HOLD

    // Getters
    public double getMacd() {
        return macd;
    }

    public double getSignal() {
        return signal;
    }

    public double getHistogram() {
        return histogram;
    }

    public String getSignalType() {
        return signalType;
    }

    // Setters
    public void setMacd(double macd) {
        this.macd = macd;
    }

    public void setSignal(double signal) {
        this.signal = signal;
    }

    public void setHistogram(double histogram) {
        this.histogram = histogram;
    }

    public void setSignalType(String signalType) {
        this.signalType = signalType;
    }
}
