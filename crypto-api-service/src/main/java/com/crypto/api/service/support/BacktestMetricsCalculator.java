package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;

/**
 * 回测绩效指标统一计算器。
 *
 * <p>V1 BacktestService 和 V2 TradingStrategyRegistry 策略都必须经由这里计算指标，
 * 避免最大回撤、夏普、Sortino、Calmar、Profit Factor 等口径分叉。</p>
 */
public final class BacktestMetricsCalculator {

    private BacktestMetricsCalculator() {
    }

    public static void apply(BacktestResult result, BigDecimal finalCash,
            List<BigDecimal> returns, BigDecimal totalFees, BigDecimal totalSlippage) {
        BigDecimal initialCash = result.getEquityCurve().isEmpty()
                ? BigDecimal.ZERO
                : result.getEquityCurve().get(0).getEquity();
        if (initialCash.compareTo(BigDecimal.ZERO) <= 0) {
            initialCash = BigDecimal.valueOf(10000);
        }
        final BigDecimal initialCashFinal = initialCash;

        BigDecimal totalReturn = finalCash.subtract(initialCash)
                .divide(initialCash, 8, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
        result.setTotalReturn(totalReturn.doubleValue());
        result.setFinalCapital(finalCash.doubleValue());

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

        if (returns != null && !returns.isEmpty()) {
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
        List<BigDecimal> safeReturns = returns == null ? List.of() : returns;
        if (!safeReturns.isEmpty()) {
            double avgReturn = safeReturns.stream().mapToDouble(BigDecimal::doubleValue).average().orElse(0.0);
            double stdDev = Math.sqrt(safeReturns.stream()
                    .mapToDouble(r -> Math.pow(r.doubleValue() - avgReturn, 2))
                    .average()
                    .orElse(0.0));
            double annualizationFactor = annualizationFactor(safeReturns.size(), backtestDays);
            result.setSharpeRatio(stdDev > 0 ? (avgReturn / stdDev) * annualizationFactor : 0.0);
        } else {
            result.setSharpeRatio(0.0);
        }

        if (backtestDays > 0 && backtestDays < 365 * 10) {
            double totalReturnDecimal = result.getTotalReturn() / 100.0;
            double annualizedDecimal = Math.pow(1.0 + totalReturnDecimal, 365.0 / backtestDays) - 1.0;
            result.setAnnualizedReturn(annualizedDecimal * 100.0);
        } else {
            result.setAnnualizedReturn(result.getTotalReturn());
        }

        if (!safeReturns.isEmpty()) {
            double avg = safeReturns.stream().mapToDouble(BigDecimal::doubleValue).average().orElse(0.0);
            double downside = safeReturns.stream()
                    .mapToDouble(r -> Math.min(0.0, r.doubleValue()))
                    .map(r -> r * r)
                    .average()
                    .orElse(0.0);
            double downsideDev = Math.sqrt(downside);
            double annualizationFactor = annualizationFactor(safeReturns.size(), backtestDays);
            result.setSortinoRatio(downsideDev > 0 ? (avg / downsideDev) * annualizationFactor : 0.0);
        } else {
            result.setSortinoRatio(0.0);
        }

        double maxDd = result.getMaxDrawdown() / 100.0;
        result.setCalmarRatio(maxDd > 0 ? (result.getAnnualizedReturn() / 100.0) / maxDd : 0.0);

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
        result.setProfitFactor(grossLoss < 0 ? grossProfit / Math.abs(grossLoss) : 0.0);

        if (safeReturns.size() > 1) {
            double meanReturn = safeReturns.stream().mapToDouble(BigDecimal::doubleValue).average().orElse(0.0);
            double trackingError = Math.sqrt(safeReturns.stream()
                    .mapToDouble(r -> Math.pow(r.doubleValue() - meanReturn, 2))
                    .average()
                    .orElse(0.0));
            double annualizationFactor = annualizationFactor(safeReturns.size(), backtestDays);
            result.setInformationRatio(trackingError > 0 ? (meanReturn / trackingError) * annualizationFactor : 0.0);
        } else {
            result.setInformationRatio(0.0);
        }

        result.setTotalFees(totalFees == null ? 0.0 : totalFees.doubleValue());
        result.setTotalSlippage(totalSlippage == null ? 0.0 : totalSlippage.doubleValue());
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

    private static double annualizationFactor(int returnCount, double backtestDays) {
        double tradesPerYear = backtestDays > 0
                ? returnCount * (365.0 / backtestDays)
                : returnCount;
        return Math.sqrt(Math.max(1.0, tradesPerYear));
    }
}
