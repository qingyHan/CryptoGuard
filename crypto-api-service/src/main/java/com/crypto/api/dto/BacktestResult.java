package com.crypto.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 回测结果 DTO
 * <p>
 * 用于策略回测结果的传输和展示
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BacktestResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 策略名称
     */
    private String strategyName;

    /**
     * 总收益率(%)
     */
    private double totalReturn;

    /**
     * 年化收益率(%)
     */
    private double annualizedReturn;

    /**
     * 最大回撤(%)
     */
    private double maxDrawdown;

    /**
     * 夏普比率
     */
    private double sharpeRatio;

    /**
     * 总交易次数
     */
    private int totalTrades;

    /**
     * 盈利交易次数
     */
    private int winningTrades;

    /**
     * 亏损交易次数
     */
    private int losingTrades;

    /**
     * 胜率(%)
     */
    private double winRate;

    /**
     * 平均盈利(%)
     */
    private double avgProfit;

    /**
     * 平均亏损(%)
     */
    private double avgLoss;

    /**
     * 交易记录列表
     */
    @Builder.Default
    private List<Trade> trades = new ArrayList<>();

    /**
     * 资金曲线数据点列表
     */
    @Builder.Default
    private List<EquityPoint> equityCurve = new ArrayList<>();

    /**
     * 最终资金
     */
    private double finalCapital;

    /**
     * Sortino 比率
     */
    private double sortinoRatio;

    /**
     * Calmar 比率
     */
    private double calmarRatio;

    /**
     * Profit Factor
     */
    private double profitFactor;

    // [N4 修复] informationRatio 已删除：原实现无基准收益、与 Sharpe 同构，
    // 输出两个名字不同值相近的指标会误导使用者。待引入基准（标的 buy-and-hold）后以真口径恢复。

    /**
     * 总手续费
     */
    private double totalFees;

    /**
     * 总滑点成本
     */
    private double totalSlippage;
}
