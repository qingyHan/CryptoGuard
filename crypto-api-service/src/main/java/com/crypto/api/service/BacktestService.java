package com.crypto.api.service;

import com.crypto.api.dto.MACDResult;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.Trade;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.service.support.BacktestTradingEngine;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.util.*;

/**
 * 策略回测服务
 * 支持基于历史数据进行交易策略回测
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class BacktestService {

    /**
     * 计算简化版MACD指标
     * 使用EMA12, EMA26, Signal=EMA9(MACD)
     */
    private MACDResult calculateSimplifiedMACD(List<KlineData> klines) {
        if (klines.size() < 26) {
            MACDResult result = new MACDResult();
            result.setSignalType("HOLD");
            return result;
        }

        // 计算EMA12和EMA26
        double ema12 = calculateEMA(klines, 12);
        double ema26 = calculateEMA(klines, 26);
        double macd = ema12 - ema26;

        // 计算Signal线(MACD的9日EMA)
        // 简化实现：使用最近9个MACD值的EMA
        double signal = macd; // 简化版，直接使用当前MACD作为signal
        if (klines.size() >= 34) {
            // 如果数据足够，计算更准确的signal
            List<Double> macdValues = new ArrayList<>();
            for (int i = Math.max(0, klines.size() - 34); i < klines.size(); i++) {
                List<KlineData> window = klines.subList(0, i + 1);
                if (window.size() >= 26) {
                    double e12 = calculateEMA(window, 12);
                    double e26 = calculateEMA(window, 26);
                    macdValues.add(e12 - e26);
                }
            }
            if (!macdValues.isEmpty()) {
                signal = calculateSimpleEMA(macdValues, 9);
            }
        }

        double histogram = macd - signal;

        MACDResult result = new MACDResult();
        result.setMacd(macd);
        result.setSignal(signal);
        result.setHistogram(histogram);

        // 生成交易信号
        if (histogram > 0 && macd > signal) {
            result.setSignalType("BUY");
        } else if (histogram < 0 && macd < signal) {
            result.setSignalType("SELL");
        } else {
            result.setSignalType("HOLD");
        }

        return result;
    }

    /**
     * 计算EMA (指数移动平均)
     */
    private double calculateEMA(List<KlineData> klines, int period) {
        if (klines.size() < period) {
            return klines.stream()
                    .mapToDouble(k -> k.getClose().doubleValue())
                    .average()
                    .orElse(0.0);
        }

        double multiplier = 2.0 / (period + 1);

        // 初始EMA使用SMA
        double ema = klines.subList(0, period).stream()
                .mapToDouble(k -> k.getClose().doubleValue())
                .average()
                .orElse(0.0);

        // 计算EMA
        for (int i = period; i < klines.size(); i++) {
            double price = klines.get(i).getClose().doubleValue();
            ema = (price - ema) * multiplier + ema;
        }

        return ema;
    }

    /**
     * 计算简单EMA (用于double列表)
     */
    private double calculateSimpleEMA(List<Double> values, int period) {
        if (values.isEmpty()) {
            return 0.0;
        }

        int actualPeriod = Math.min(period, values.size());
        double multiplier = 2.0 / (actualPeriod + 1);

        double ema = values.subList(0, actualPeriod).stream()
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);

        for (int i = actualPeriod; i < values.size(); i++) {
            ema = (values.get(i) - ema) * multiplier + ema;
        }

        return ema;
    }

    /**
     * 计算简化版RSI指标
     */
    private double calculateSimplifiedRSI(List<KlineData> klines, int period) {
        if (klines.size() < period + 1) {
            return 50.0; // 默认中性值
        }

        List<BigDecimal> gains = new ArrayList<>();
        List<BigDecimal> losses = new ArrayList<>();

        // 计算价格变动
        for (int i = klines.size() - period; i < klines.size(); i++) {
            if (i > 0) {
                BigDecimal change = klines.get(i).getClose().subtract(klines.get(i - 1).getClose());
                if (change.compareTo(BigDecimal.ZERO) > 0) {
                    gains.add(change);
                    losses.add(BigDecimal.ZERO);
                } else {
                    gains.add(BigDecimal.ZERO);
                    losses.add(change.abs());
                }
            }
        }

        // 计算平均涨跌幅
        BigDecimal avgGain = gains.stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(period), 8, RoundingMode.HALF_UP);

        BigDecimal avgLoss = losses.stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(period), 8, RoundingMode.HALF_UP);

        if (avgLoss.compareTo(BigDecimal.ZERO) == 0) {
            return 100.0;
        }

        // RSI = 100 - (100 / (1 + RS))
        BigDecimal rs = avgGain.divide(avgLoss, 8, RoundingMode.HALF_UP);
        BigDecimal rsi = BigDecimal.valueOf(100).subtract(
                BigDecimal.valueOf(100).divide(
                        BigDecimal.ONE.add(rs), 8, RoundingMode.HALF_UP));

        return rsi.doubleValue();
    }

    /**
     * 执行MACD策略回测
     */
    public BacktestResult runMACDBacktest(List<KlineData> klines, BacktestParams params) {
        if (klines == null || klines.size() < 34) {
            throw new IllegalArgumentException("Insufficient data for MACD backtest");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine("MACD Cross Strategy", params);

        for (int i = 34; i < klines.size(); i++) {
            List<KlineData> window = klines.subList(0, i + 1);
            MACDResult macd = calculateSimplifiedMACD(window);
            KlineData currentKline = klines.get(i);
            BigDecimal currentPrice = currentKline.getClose();
            long timestamp = currentKline.getOpenTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

            engine.recordEquity(timestamp, currentPrice);
            String signal = macd.getSignalType();
            engine.processSignal(signal, "MACD " + signal, currentPrice, timestamp);
        }

        engine.closePosition(klines.get(klines.size() - 1).getClose());
        calculateBacktestMetrics(engine.getResult(), engine.getCash(),
                engine.getReturns(), engine.getTotalFees(), engine.getTotalSlippage());
        return engine.getResult();
    }

    /**
     * 执行事件驱动 MACD 策略回测（Tick级）
     */
    public BacktestResult runMACDBacktestEventDriven(List<KlineData> series, BacktestParams params) {
        if (series == null || series.size() < 35) {
            throw new IllegalArgumentException("Insufficient data for MACD tick backtest");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine("MACD Cross Strategy (TICK)", params);

        final int fastPeriod = 12;
        final int slowPeriod = 26;
        final int signalPeriod = 9;
        double emaFast = averageClose(series, fastPeriod);
        double emaSlow = averageClose(series, slowPeriod);
        double fastMultiplier = 2.0 / (fastPeriod + 1);
        double slowMultiplier = 2.0 / (slowPeriod + 1);
        double signalMultiplier = 2.0 / (signalPeriod + 1);
        double signalEma = 0.0;
        boolean signalInitialized = false;

        for (int i = slowPeriod; i < series.size(); i++) {
            KlineData currentKline = series.get(i);
            if (currentKline == null || currentKline.getClose() == null) {
                continue;
            }
            BigDecimal currentPrice = currentKline.getClose();
            double price = currentPrice.doubleValue();

            emaFast = (price - emaFast) * fastMultiplier + emaFast;
            emaSlow = (price - emaSlow) * slowMultiplier + emaSlow;
            double macd = emaFast - emaSlow;
            if (!signalInitialized) {
                signalEma = macd;
                signalInitialized = true;
            } else {
                signalEma = (macd - signalEma) * signalMultiplier + signalEma;
            }
            double histogram = macd - signalEma;

            String signal;
            if (histogram > 0 && macd > signalEma) {
                signal = "BUY";
            } else if (histogram < 0 && macd < signalEma) {
                signal = "SELL";
            } else {
                signal = "HOLD";
            }

            long timestamp = toEpochMillis(currentKline);
            engine.recordEquity(timestamp, currentPrice);
            engine.processSignal(signal, "MACD " + signal, currentPrice, timestamp);
        }

        engine.closePosition(series.get(series.size() - 1).getClose());
        calculateBacktestMetrics(engine.getResult(), engine.getCash(),
                engine.getReturns(), engine.getTotalFees(), engine.getTotalSlippage());
        return engine.getResult();
    }

    /**
     * 执行RSI策略回测
     */
    public BacktestResult runRSIBacktest(List<KlineData> klines, BacktestParams params) {
        if (klines == null || klines.size() < 15) {
            throw new IllegalArgumentException("Insufficient data for RSI backtest");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine("RSI Oversold/Overbought Strategy", params);
        double oversoldThreshold = 30.0;
        double overboughtThreshold = 70.0;

        for (int i = 15; i < klines.size(); i++) {
            List<KlineData> window = klines.subList(0, i + 1);
            double rsi = calculateSimplifiedRSI(window, 14);
            KlineData currentKline = klines.get(i);
            BigDecimal currentPrice = currentKline.getClose();
            long timestamp = currentKline.getOpenTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

            engine.recordEquity(timestamp, currentPrice);

            String signal;
            String label;
            if (rsi < oversoldThreshold) {
                signal = "BUY";
                label = "RSI OVERSOLD (" + String.format("%.2f", rsi) + ")";
            } else if (rsi > overboughtThreshold) {
                signal = "SELL";
                label = "RSI OVERBOUGHT (" + String.format("%.2f", rsi) + ")";
            } else {
                signal = "HOLD";
                label = "HOLD";
            }
            engine.processSignal(signal, label, currentPrice, timestamp);
        }

        engine.closePosition(klines.get(klines.size() - 1).getClose());
        calculateBacktestMetrics(engine.getResult(), engine.getCash(),
                engine.getReturns(), engine.getTotalFees(), engine.getTotalSlippage());
        return engine.getResult();
    }

    /**
     * 执行事件驱动 RSI 策略回测（Tick级）
     */
    public BacktestResult runRSIBacktestEventDriven(List<KlineData> series, BacktestParams params) {
        if (series == null || series.size() < 15) {
            throw new IllegalArgumentException("Insufficient data for RSI tick backtest");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine("RSI Oversold/Overbought Strategy (TICK)", params);
        double oversoldThreshold = 30.0;
        double overboughtThreshold = 70.0;

        final int period = 14;
        double avgGain = 0.0;
        double avgLoss = 0.0;
        for (int i = 1; i <= period; i++) {
            BigDecimal prev = series.get(i - 1).getClose();
            BigDecimal curr = series.get(i).getClose();
            if (prev == null || curr == null) {
                continue;
            }
            double change = curr.subtract(prev).doubleValue();
            if (change > 0) {
                avgGain += change;
            } else {
                avgLoss += Math.abs(change);
            }
        }
        avgGain /= period;
        avgLoss /= period;

        for (int i = period + 1; i < series.size(); i++) {
            KlineData currentKline = series.get(i);
            if (currentKline == null || currentKline.getClose() == null) {
                continue;
            }
            BigDecimal currentPrice = currentKline.getClose();

            BigDecimal prevPrice = series.get(i - 1).getClose();
            if (prevPrice != null) {
                double change = currentPrice.subtract(prevPrice).doubleValue();
                double gain = Math.max(change, 0.0);
                double loss = Math.max(-change, 0.0);
                avgGain = (avgGain * (period - 1) + gain) / period;
                avgLoss = (avgLoss * (period - 1) + loss) / period;
            }

            double rsi = avgLoss == 0 ? 100.0 : (100.0 - (100.0 / (1.0 + (avgGain / avgLoss))));

            long timestamp = toEpochMillis(currentKline);
            engine.recordEquity(timestamp, currentPrice);

            String signal;
            String label;
            if (rsi < oversoldThreshold) {
                signal = "BUY";
                label = "RSI OVERSOLD (" + String.format("%.2f", rsi) + ")";
            } else if (rsi > overboughtThreshold) {
                signal = "SELL";
                label = "RSI OVERBOUGHT (" + String.format("%.2f", rsi) + ")";
            } else {
                signal = "HOLD";
                label = "HOLD";
            }
            engine.processSignal(signal, label, currentPrice, timestamp);
        }

        engine.closePosition(series.get(series.size() - 1).getClose());
        calculateBacktestMetrics(engine.getResult(), engine.getCash(),
                engine.getReturns(), engine.getTotalFees(), engine.getTotalSlippage());
        return engine.getResult();
    }

    /**
     * 执行布林带策略回测
     * <p>
     * 策略逻辑：价格触及下轨买入，触及上轨卖出
     */
    public BacktestResult runBollingerBacktest(List<KlineData> klines, BacktestParams params) {
        int period = 20;
        double multiplier = 2.0;
        if (klines == null || klines.size() < period + 1) {
            throw new IllegalArgumentException("Insufficient data for Bollinger Bands backtest (need >= " + (period + 1) + " bars)");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine("Bollinger Bands Strategy", params);

        for (int i = period; i < klines.size(); i++) {
            List<KlineData> window = klines.subList(i - period, i);
            double sma = window.stream().mapToDouble(k -> k.getClose().doubleValue()).average().orElse(0);
            double variance = window.stream().mapToDouble(k -> {
                double diff = k.getClose().doubleValue() - sma;
                return diff * diff;
            }).average().orElse(0);
            double stdDev = Math.sqrt(variance);
            double upper = sma + multiplier * stdDev;
            double lower = sma - multiplier * stdDev;

            KlineData current = klines.get(i);
            BigDecimal currentPrice = current.getClose();
            double price = currentPrice.doubleValue();
            long timestamp = current.getOpenTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

            engine.recordEquity(timestamp, currentPrice);

            String signal;
            String label;
            if (price <= lower) {
                signal = "BUY";
                label = String.format("BB LOWER (%.2f)", lower);
            } else if (price >= upper) {
                signal = "SELL";
                label = String.format("BB UPPER (%.2f)", upper);
            } else {
                signal = "HOLD";
                label = "HOLD";
            }
            engine.processSignal(signal, label, currentPrice, timestamp);
        }

        engine.closePosition(klines.get(klines.size() - 1).getClose());
        calculateBacktestMetrics(engine.getResult(), engine.getCash(),
                engine.getReturns(), engine.getTotalFees(), engine.getTotalSlippage());
        return engine.getResult();
    }

    /**
     * 执行KDJ策略回测
     * <p>
     * 策略逻辑：J值超卖区（<20）买入，J值超买区（>80）卖出
     */
    public BacktestResult runKDJBacktest(List<KlineData> klines, BacktestParams params) {
        int period = 9;
        if (klines == null || klines.size() < period + 1) {
            throw new IllegalArgumentException("Insufficient data for KDJ backtest (need >= " + (period + 1) + " bars)");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine("KDJ Strategy", params);
        double prevK = 50.0;
        double prevD = 50.0;

        for (int i = period; i < klines.size(); i++) {
            List<KlineData> window = klines.subList(i - period, i + 1);
            double high = window.stream().mapToDouble(k -> k.getHigh().doubleValue()).max().orElse(0);
            double low = window.stream().mapToDouble(k -> k.getLow().doubleValue()).min().orElse(0);
            double close = klines.get(i).getClose().doubleValue();

            double rsv = (high == low) ? 50.0 : ((close - low) / (high - low)) * 100;
            double k = (2.0 / 3) * prevK + (1.0 / 3) * rsv;
            double d = (2.0 / 3) * prevD + (1.0 / 3) * k;
            double j = 3 * k - 2 * d;

            prevK = k;
            prevD = d;

            KlineData current = klines.get(i);
            BigDecimal currentPrice = current.getClose();
            long timestamp = current.getOpenTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

            engine.recordEquity(timestamp, currentPrice);

            String signal;
            String label;
            if (j < 20) {
                signal = "BUY";
                label = String.format("KDJ OVERSOLD (J=%.2f)", j);
            } else if (j > 80) {
                signal = "SELL";
                label = String.format("KDJ OVERBOUGHT (J=%.2f)", j);
            } else {
                signal = "HOLD";
                label = "HOLD";
            }
            engine.processSignal(signal, label, currentPrice, timestamp);
        }

        engine.closePosition(klines.get(klines.size() - 1).getClose());
        calculateBacktestMetrics(engine.getResult(), engine.getCash(),
                engine.getReturns(), engine.getTotalFees(), engine.getTotalSlippage());
        return engine.getResult();
    }

    /**
     * 计算回测指标
     */
    private void calculateBacktestMetrics(BacktestResult result, BigDecimal finalCash,
            List<BigDecimal> returns, BigDecimal totalFees, BigDecimal totalSlippage) {
        BigDecimal initialCash = result.getEquityCurve().isEmpty()
                ? BigDecimal.ZERO
                : result.getEquityCurve().get(0).getEquity();
        if (initialCash.compareTo(BigDecimal.ZERO) <= 0) {
            initialCash = BigDecimal.valueOf(10000);
        }
        final BigDecimal initialCashFinal = initialCash;
        // 总收益率
        BigDecimal totalReturn = finalCash.subtract(initialCash)
                .divide(initialCash, 8, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
        result.setTotalReturn(totalReturn.doubleValue());
        result.setFinalCapital(finalCash.doubleValue());

        // 统计交易
        long sellCount = result.getTrades().stream().filter(t -> t.getType().equals("SELL")).count();
        result.setTotalTrades((int) sellCount);

        // 盈亏统计
        long winCount = result.getTrades().stream()
                .filter(t -> t.getType().equals("SELL") && t.getProfit() != null
                        && t.getProfit().compareTo(BigDecimal.ZERO) > 0)
                .count();
        long lossCount = result.getTrades().stream()
                .filter(t -> t.getType().equals("SELL") && t.getProfit() != null
                        && t.getProfit().compareTo(BigDecimal.ZERO) < 0)
                .count();

        result.setWinningTrades((int) winCount);
        result.setLosingTrades((int) lossCount);
        result.setWinRate(sellCount > 0 ? (double) winCount / sellCount * 100 : 0.0);

        // 平均盈亏
        if (!returns.isEmpty()) {
            double avgProfit = result.getTrades().stream()
                    .filter(t -> t.getType().equals("SELL") && t.getProfit() != null
                            && t.getProfit().compareTo(BigDecimal.ZERO) > 0)
                    .mapToDouble(t -> t.getProfit().divide(initialCashFinal, 8, RoundingMode.HALF_UP)
                            .multiply(BigDecimal.valueOf(100)).doubleValue())
                    .average()
                    .orElse(0.0);

            double avgLoss = result.getTrades().stream()
                    .filter(t -> t.getType().equals("SELL") && t.getProfit() != null
                            && t.getProfit().compareTo(BigDecimal.ZERO) < 0)
                    .mapToDouble(t -> t.getProfit().divide(initialCashFinal, 8, RoundingMode.HALF_UP)
                            .multiply(BigDecimal.valueOf(100)).doubleValue())
                    .average()
                    .orElse(0.0);

            result.setAvgProfit(avgProfit);
            result.setAvgLoss(Math.abs(avgLoss));
        }

        // 最大回撤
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

        // 夏普比率 — 年化：Sharpe_annual = (avgReturn / stdDev) * sqrt(N)
        // 其中 N = crypto 全年交易数（365 天 × 24h，按每笔交易频率近似为 per-trade Sharpe × sqrt(交易数/年)）
        if (!returns.isEmpty()) {
            double avgReturn = returns.stream()
                    .mapToDouble(BigDecimal::doubleValue)
                    .average()
                    .orElse(0.0);

            double stdDev = Math.sqrt(returns.stream()
                    .mapToDouble(r -> Math.pow(r.doubleValue() - avgReturn, 2))
                    .average()
                    .orElse(0.0));

            // 计算回测时间跨度（毫秒），用于推算年化因子
            double backtestDays = computeBacktestDays(result);
            double tradesPerYear = backtestDays > 0
                    ? returns.size() * (365.0 / backtestDays)
                    : returns.size(); // fallback: 假设 1 年
            double annualizationFactor = Math.sqrt(Math.max(1.0, tradesPerYear));
            result.setSharpeRatio(stdDev > 0 ? (avgReturn / stdDev) * annualizationFactor : 0.0);
        } else {
            result.setSharpeRatio(0.0);
        }

        // 年化收益率: R_annual = (1 + R_total)^(365/T) - 1
        double backtestDays = computeBacktestDays(result);
        if (backtestDays > 0 && backtestDays < 365 * 10) {
            double totalReturnDecimal = result.getTotalReturn() / 100.0;
            double annualizedDecimal = Math.pow(1.0 + totalReturnDecimal, 365.0 / backtestDays) - 1.0;
            result.setAnnualizedReturn(annualizedDecimal * 100.0);
        } else {
            result.setAnnualizedReturn(result.getTotalReturn());
        }

        // Sortino 比率 — 年化
        if (!returns.isEmpty()) {
            double avg = returns.stream().mapToDouble(BigDecimal::doubleValue).average().orElse(0.0);
            double downside = returns.stream()
                    .mapToDouble(r -> Math.min(0.0, r.doubleValue()))
                    .map(r -> r * r)
                    .average()
                    .orElse(0.0);
            double downsideDev = Math.sqrt(downside);
            double tradesPerYear = backtestDays > 0
                    ? returns.size() * (365.0 / backtestDays)
                    : returns.size();
            double annualizationFactor = Math.sqrt(Math.max(1.0, tradesPerYear));
            result.setSortinoRatio(downsideDev > 0 ? (avg / downsideDev) * annualizationFactor : 0.0);
        } else {
            result.setSortinoRatio(0.0);
        }

        // Calmar 比率
        double maxDd = result.getMaxDrawdown() / 100.0;
        result.setCalmarRatio(maxDd > 0 ? (result.getAnnualizedReturn() / 100.0) / maxDd : 0.0);

        // Profit Factor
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

        // Information Ratio: IR = mean(excess returns) / std(excess returns)
        // Using 0% benchmark (risk-free rate ≈ 0 for crypto)
        if (!returns.isEmpty() && returns.size() > 1) {
            double meanReturn = returns.stream().mapToDouble(BigDecimal::doubleValue).average().orElse(0.0);
            double trackingError = Math.sqrt(returns.stream()
                    .mapToDouble(r -> Math.pow(r.doubleValue() - meanReturn, 2))
                    .average()
                    .orElse(0.0));
            double tradesPerYear = backtestDays > 0
                    ? returns.size() * (365.0 / backtestDays)
                    : returns.size();
            double annualizationFactor = Math.sqrt(Math.max(1.0, tradesPerYear));
            result.setInformationRatio(trackingError > 0 ? (meanReturn / trackingError) * annualizationFactor : 0.0);
        } else {
            result.setInformationRatio(0.0);
        }

        result.setTotalFees(totalFees == null ? 0.0 : totalFees.doubleValue());
        result.setTotalSlippage(totalSlippage == null ? 0.0 : totalSlippage.doubleValue());
    }

    /** 根据资金曲线首末时间戳计算回测天数 */
    private double computeBacktestDays(BacktestResult result) {
        List<EquityPoint> curve = result.getEquityCurve();
        if (curve == null || curve.size() < 2) {
            return 0.0;
        }
        long firstTs = curve.get(0).getTimestamp();
        long lastTs = curve.get(curve.size() - 1).getTimestamp();
        double ms = lastTs - firstTs;
        return ms / (1000.0 * 60 * 60 * 24);
    }

    private double averageClose(List<KlineData> series, int period) {
        if (series == null || series.isEmpty()) {
            return 0.0;
        }
        int limit = Math.min(period, series.size());
        double sum = 0.0;
        int count = 0;
        for (int i = 0; i < limit; i++) {
            KlineData kline = series.get(i);
            if (kline == null || kline.getClose() == null) {
                continue;
            }
            sum += kline.getClose().doubleValue();
            count++;
        }
        return count == 0 ? 0.0 : sum / count;
    }

    private long toEpochMillis(KlineData kline) {
        if (kline == null) {
            return System.currentTimeMillis();
        }
        if (kline.getOpenTime() != null) {
            return kline.getOpenTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
        if (kline.getCloseTime() != null) {
            return kline.getCloseTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
        return System.currentTimeMillis();
    }
}
