package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.common.entity.KlineData;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Bollinger Bands 价格突破策略
 * <p>
 * 算法：SMA(20) ± 2σ 构成上下轨。
 * <ul>
 *   <li>收盘价 ≤ 下轨 → BUY</li>
 *   <li>收盘价 ≥ 上轨 → SELL</li>
 * </ul>
 * 至少需要 21 根 K 线（period=20 + 1 个信号 K）。
 * </p>
 *
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class BollingerStrategy extends AbstractTradingStrategy {

    private static final int DEFAULT_PERIOD = 20;
    private static final double DEFAULT_MULTIPLIER = 2.0;

    /** 滑动窗口保存最近 PERIOD 根收盘价 */
    private final Deque<Double> window = new ArrayDeque<>(DEFAULT_PERIOD);
    private int period = DEFAULT_PERIOD;
    private double multiplier = DEFAULT_MULTIPLIER;

    @Override public String getStrategyType()  { return "BOLLINGER"; }
    @Override public String getStrategyName()  { return "Bollinger Bands Breakout Strategy"; }
    @Override public int    getMinDataPoints() { return DEFAULT_PERIOD + 1; }

    @Override
    protected int getMinDataPoints(BacktestParams params) {
        return intParam(params, "bollingerPeriod", "period", DEFAULT_PERIOD, 2, 200) + 1;
    }

    @Override
    protected int getStartIndex(BacktestParams params) {
        return getMinDataPoints(params) - 1;
    }

    @Override
    protected void validateOtherParams(BacktestParams params) {
        doubleParam(params, "stdDevMultiplier", "multiplier", DEFAULT_MULTIPLIER, 0.1, 10.0);
    }

    @Override
    protected void onBeforeLoop(List<KlineData> klines, BacktestParams params) {
        period = intParam(params, "bollingerPeriod", "period", DEFAULT_PERIOD, 2, 200);
        multiplier = doubleParam(params, "stdDevMultiplier", "multiplier", DEFAULT_MULTIPLIER, 0.1, 10.0);
        window.clear();
        for (int i = 0; i < period; i++) {
            window.addLast(klines.get(i).getClose().doubleValue());
        }
    }

    @Override
    protected SignalResult computeSignal(List<KlineData> klines, int index) {
        double close = klines.get(index).getClose().doubleValue();

        // 推进滑动窗口
        if (window.size() == period) window.pollFirst();
        window.addLast(close);

        // SMA
        double sum = 0;
        for (double v : window) sum += v;
        double sma = sum / window.size();

        // σ
        double variance = 0;
        for (double v : window) {
            double d = v - sma;
            variance += d * d;
        }
        double stdDev = Math.sqrt(variance / window.size());

        double upper = sma + multiplier * stdDev;
        double lower = sma - multiplier * stdDev;

        if (close <= lower) {
            return SignalResult.buy(String.format("BB lower=%.4f close=%.4f", lower, close));
        }
        if (close >= upper) {
            return SignalResult.sell(String.format("BB upper=%.4f close=%.4f", upper, close));
        }
        return SignalResult.hold();
    }
}
