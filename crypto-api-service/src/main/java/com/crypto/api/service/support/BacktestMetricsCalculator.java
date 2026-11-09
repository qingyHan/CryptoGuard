package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 回测绩效指标统一计算器。
 *
 * <p>遗留回测流程和策略注册表流程都必须经由这里计算指标，
 * 避免最大回撤、夏普、Sortino、Calmar、Profit Factor 等口径分叉。</p>
 *
 * <p><b> 风险调整指标的收益序列口径</b>：Sharpe/Sortino 基于
 * <i>资金曲线的逐 bar 收益</i>（等间隔周期收益）计算，年化因子
 * {@code sqrt(每年期数)} 由回测实际跨度推算（加密市场 365 天/年）。
 * 旧实现用"每笔交易收益"年化——交易间隔不规则，不同交易频率的策略之间
 * Sharpe 不可比。空仓期收益为 0 会压低波动率，这是正确性质：现金期就是无波动。</p>
 *
 * <p><b></b> 原 InformationRatio 无基准收益、与 Sharpe 同构，
 * 输出两个名字不同值相近的指标会误导使用者，已删除；待引入基准
 * （如标的 buy-and-hold）后再以真口径恢复。</p>
 */
public final class BacktestMetricsCalculator {

    /** 加密市场全年连续交易 */
    private static final double DAYS_PER_YEAR = 365.0;

    private BacktestMetricsCalculator() {
    }

    /**
     * @param initialCash 账户/回测的初始资金（由调用方显式给出，不从资金曲线推断）
     * @param finalEquity 期末权益 = 现金 + 持仓按最新价估值；回测平仓后等于现金
     */
    public static void apply(BacktestResult result, BigDecimal initialCash, BigDecimal finalEquity,
            BigDecimal totalFees, BigDecimal totalSlippage) {
        if (initialCash == null || initialCash.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("initialCash must be positive");
        }
        final BigDecimal initialCashFinal = initialCash;

        BigDecimal totalReturn = finalEquity.subtract(initialCash)
                .divide(initialCash, 8, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
        result.setTotalReturn(totalReturn.doubleValue());
        result.setFinalCapital(finalEquity.doubleValue());

        long sellCount = result.getTrades().stream().filter(t -> "SELL".equalsIgnoreCase(t.getType())).count();
        result.setTotalTrades((int) sellCount);

        long winCount = result.getTrades().stream()
                .filter(t -> "SELL".equalsIgnoreCase(t.getType()) && t.getProfit() != null
                        && t.getProfit().compareTo(BigDecimal.ZERO) > 0)
                .count();
        long lossCount = result.getTrades().stream()
                .filter(t -> "SELL".equalsIgnoreCase(t.getType()) && t.getProfit() != null
                        && t.getProfit().compareTo(BigDecimal.ZERO) < 0)
                .count();
        result.setWinningTrades((int) winCount);
        result.setLosingTrades((int) lossCount);
        result.setWinRate(sellCount > 0 ? (double) winCount / sellCount * 100 : 0.0);

        if (sellCount > 0) {
            double avgProfit = result.getTrades().stream()
                    .filter(t -> "SELL".equalsIgnoreCase(t.getType()) && t.getProfit() != null
                            && t.getProfit().compareTo(BigDecimal.ZERO) > 0)
                    .mapToDouble(t -> t.getProfit().divide(initialCashFinal, 8, RoundingMode.HALF_UP)
                            .multiply(BigDecimal.valueOf(100)).doubleValue())
                    .average()
                    .orElse(0.0);
            double avgLoss = result.getTrades().stream()
                    .filter(t -> "SELL".equalsIgnoreCase(t.getType()) && t.getProfit() != null
                            && t.getProfit().compareTo(BigDecimal.ZERO) < 0)
                    .mapToDouble(t -> t.getProfit().divide(initialCashFinal, 8, RoundingMode.HALF_UP)
                            .multiply(BigDecimal.valueOf(100)).doubleValue())
                    .average()
                    .orElse(0.0);
            result.setAvgProfit(avgProfit);
            result.setAvgLoss(Math.abs(avgLoss));
        } else {
            result.setAvgProfit(0.0);
            result.setAvgLoss(0.0);
        }

        BigDecimal maxEquity = initialCash;
        BigDecimal maxDrawdown = BigDecimal.ZERO;
        for (EquityPoint point : result.getEquityCurve()) {
            if (point.getEquity().compareTo(maxEquity) > 0) {
                maxEquity = point.getEquity();
            }
            BigDecimal drawdown = maxEquity.subtract(point.getEquity())
                    .divide(maxEquity, 8, RoundingMode.HALF_UP);
            if (drawdown.compareTo(maxDrawdown) > 0) {
                maxDrawdown = drawdown;
            }
        }
        result.setMaxDrawdown(maxDrawdown.multiply(BigDecimal.valueOf(100)).doubleValue());

        double backtestDays = computeBacktestDays(result);

        // 等间隔周期收益序列：r_i = equity_i / equity_{i-1} − 1
        List<Double> periodReturns = computePeriodReturns(result.getEquityCurve());
        double annualizationFactor = annualizationFactor(periodReturns.size(), backtestDays);

        if (!periodReturns.isEmpty()) {
            double avgReturn = periodReturns.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
            double stdDev = Math.sqrt(periodReturns.stream()
                    .mapToDouble(r -> Math.pow(r - avgReturn, 2))
                    .average()
                    .orElse(0.0));
            result.setSharpeRatio(stdDev > 0 ? (avgReturn / stdDev) * annualizationFactor : 0.0);

            double downside = periodReturns.stream()
                    .mapToDouble(r -> Math.min(0.0, r))
                    .map(r -> r * r)
                    .average()
                    .orElse(0.0);
            double downsideDev = Math.sqrt(downside);
            result.setSortinoRatio(downsideDev > 0 ? (avgReturn / downsideDev) * annualizationFactor : 0.0);
        } else {
            result.setSharpeRatio(0.0);
            result.setSortinoRatio(0.0);
        }

        // 不足一天的观测按复利年化会溢出（1 分钟 +0.79% 年化为 Infinity，Jackson 写出非法 JSON 记号），
        // 区间为 0 时曾把总收益冒充年化；两种情况都不可年化，记为 null。
        Double annualized = null;
        if (backtestDays >= 1.0 && backtestDays < 365 * 10) {
            double totalReturnDecimal = result.getTotalReturn() / 100.0;
            double annualizedPct = (Math.pow(1.0 + totalReturnDecimal, DAYS_PER_YEAR / backtestDays) - 1.0) * 100.0;
            annualized = Double.isFinite(annualizedPct) ? annualizedPct : null;
        }
        result.setAnnualizedReturn(annualized);

        double maxDd = result.getMaxDrawdown() / 100.0;
        result.setCalmarRatio(annualized != null && maxDd > 0 ? (annualized / 100.0) / maxDd : null);

        double grossProfit = result.getTrades().stream()
                .filter(t -> "SELL".equalsIgnoreCase(t.getType()))
                .map(Trade::getProfit)
                .filter(Objects::nonNull)
                .mapToDouble(p -> Math.max(0.0, p.doubleValue()))
                .sum();
        double grossLoss = result.getTrades().stream()
                .filter(t -> "SELL".equalsIgnoreCase(t.getType()))
                .map(Trade::getProfit)
                .filter(Objects::nonNull)
                .mapToDouble(p -> Math.min(0.0, p.doubleValue()))
                .sum();
        // 没有亏损样本时 Profit Factor 的分母为零，数学上未定义；用 null 明确表达 N/A，
        // 避免 0 被前端误解为策略表现极差，也避免 Infinity 破坏 JSON 兼容性。
        result.setProfitFactor(grossLoss < 0 ? grossProfit / Math.abs(grossLoss) : null);

        result.setTotalFees(totalFees == null ? 0.0 : totalFees.doubleValue());
        result.setTotalSlippage(totalSlippage == null ? 0.0 : totalSlippage.doubleValue());
    }

    /** 资金曲线逐 bar 简单收益；曲线 < 2 点时为空。 */
    private static List<Double> computePeriodReturns(List<EquityPoint> curve) {
        List<Double> returns = new ArrayList<>();
        if (curve == null || curve.size() < 2) {
            return returns;
        }
        for (int i = 1; i < curve.size(); i++) {
            BigDecimal prev = curve.get(i - 1).getEquity();
            BigDecimal curr = curve.get(i).getEquity();
            if (prev != null && curr != null && prev.compareTo(BigDecimal.ZERO) > 0) {
                returns.add(curr.divide(prev, 12, RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE).doubleValue());
            }
        }
        return returns;
    }

    private static double computeBacktestDays(BacktestResult result) {
        List<EquityPoint> curve = result.getEquityCurve();
        if (curve == null || curve.size() < 2) {
            return 0.0;
        }
        long firstTs = curve.get(0).getTimestamp();
        long lastTs = curve.get(curve.size() - 1).getTimestamp();
        return (lastTs - firstTs) / (1000.0 * 60 * 60 * 24);
    }

    /** sqrt(每年期数)：期数/天 × 365。回测跨度未知时退化为 sqrt(期数)。 */
    private static double annualizationFactor(int periodCount, double backtestDays) {
        double periodsPerYear = backtestDays > 0
                ? periodCount * (DAYS_PER_YEAR / backtestDays)
                : periodCount;
        return Math.sqrt(Math.max(1.0, periodsPerYear));
    }
}
