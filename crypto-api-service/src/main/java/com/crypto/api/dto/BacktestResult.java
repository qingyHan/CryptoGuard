package com.crypto.api.dto;

import java.util.List;
import java.util.ArrayList;

/**
 * 回测结果
 */
public class BacktestResult {
    private String strategyName; // 策略名称
    private double totalReturn; // 总收益率(%)
    private double annualizedReturn; // 年化收益率(%)
    private double maxDrawdown; // 最大回撤(%)
    private double sharpeRatio; // 夏普比率
    private int totalTrades; // 总交易次数
    private int winningTrades; // 盈利交易次数
    private int losingTrades; // 亏损交易次数
    private double winRate; // 胜率(%)
    private double avgProfit; // 平均盈利(%)
    private double avgLoss; // 平均亏损(%)
    private List<Trade> trades = new ArrayList<>(); // 交易记录
    private List<EquityPoint> equityCurve = new ArrayList<>(); // 资金曲线

    // Getters
    public String getStrategyName() {
        return strategyName;
    }

    public double getTotalReturn() {
        return totalReturn;
    }

    public double getAnnualizedReturn() {
        return annualizedReturn;
    }

    public double getMaxDrawdown() {
        return maxDrawdown;
    }

    public double getSharpeRatio() {
        return sharpeRatio;
    }

    public int getTotalTrades() {
        return totalTrades;
    }

    public int getWinningTrades() {
        return winningTrades;
    }

    public int getLosingTrades() {
        return losingTrades;
    }

    public double getWinRate() {
        return winRate;
    }

    public double getAvgProfit() {
        return avgProfit;
    }

    public double getAvgLoss() {
        return avgLoss;
    }

    public List<Trade> getTrades() {
        return trades;
    }

    public List<EquityPoint> getEquityCurve() {
        return equityCurve;
    }

    // Setters
    public void setStrategyName(String strategyName) {
        this.strategyName = strategyName;
    }

    public void setTotalReturn(double totalReturn) {
        this.totalReturn = totalReturn;
    }

    public void setAnnualizedReturn(double annualizedReturn) {
        this.annualizedReturn = annualizedReturn;
    }

    public void setMaxDrawdown(double maxDrawdown) {
        this.maxDrawdown = maxDrawdown;
    }

    public void setSharpeRatio(double sharpeRatio) {
        this.sharpeRatio = sharpeRatio;
    }

    public void setTotalTrades(int totalTrades) {
        this.totalTrades = totalTrades;
    }

    public void setWinningTrades(int winningTrades) {
        this.winningTrades = winningTrades;
    }

    public void setLosingTrades(int losingTrades) {
        this.losingTrades = losingTrades;
    }

    public void setWinRate(double winRate) {
        this.winRate = winRate;
    }

    public void setAvgProfit(double avgProfit) {
        this.avgProfit = avgProfit;
    }

    public void setAvgLoss(double avgLoss) {
        this.avgLoss = avgLoss;
    }

    public void setTrades(List<Trade> trades) {
        this.trades = trades;
    }

    public void setEquityCurve(List<EquityPoint> equityCurve) {
        this.equityCurve = equityCurve;
    }
}
