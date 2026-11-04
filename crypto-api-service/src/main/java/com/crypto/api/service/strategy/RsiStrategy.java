package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.common.entity.KlineData;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * RSI（相对强弱指数）超买/超卖策略
 * <p>
 * 算法：Wilder 平滑 RSI，周期 14。
 * <ul>
 *   <li>RSI &lt; 30 → BUY（超卖）</li>
 *   <li>RSI &gt; 70 → SELL（超买）</li>
 * </ul>
 * 至少需要 15 根 K 线（14 + 1）才能产生第一个有效 RSI 值。
 * </p>
 *
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class RsiStrategy extends AbstractTradingStrategy {

    private static final int DEFAULT_PERIOD = 14;
    private static final double DEFAULT_OVERSOLD = 30.0;
    private static final double DEFAULT_OVERBOUGHT = 70.0;

    /** 滚动平均涨/跌幅（Wilder 平滑）*/
    private double avgGain;
    private double avgLoss;
    private double prevClose;
    private int period = DEFAULT_PERIOD;
    private double oversoldThreshold = DEFAULT_OVERSOLD;
    private double overboughtThreshold = DEFAULT_OVERBOUGHT;
    private double smooth = 1.0 / period;

    @Override public String getStrategyType()  { return "RSI"; }
    @Override public String getStrategyName()  { return "RSI Oversold/Overbought Strategy"; }
    @Override public int    getMinDataPoints() { return DEFAULT_PERIOD + 1; }

    @Override
    protected int getMinDataPoints(BacktestParams params) {
        return intParam(params, "rsiPeriod", "period", DEFAULT_PERIOD, 2, 100) + 1;
    }

    @Override
    protected int getStartIndex(BacktestParams params) {
        return getMinDataPoints(params);
    }

    @Override
    protected void validateOtherParams(BacktestParams params) {
        requireOrderedThresholds(
                doubleParam(params, "oversoldThreshold", "oversold", DEFAULT_OVERSOLD, 0.0, 100.0),
                doubleParam(params, "overboughtThreshold", "overbought", DEFAULT_OVERBOUGHT, 0.0, 100.0));
    }

    @Override
    protected void onBeforeLoop(List<KlineData> klines, BacktestParams params) {
        period = intParam(params, "rsiPeriod", "period", DEFAULT_PERIOD, 2, 100);
        smooth = 1.0 / period;
        double resolvedOversold = doubleParam(params, "oversoldThreshold", "oversold", DEFAULT_OVERSOLD, 0.0, 100.0);
        double resolvedOverbought = doubleParam(params, "overboughtThreshold", "overbought", DEFAULT_OVERBOUGHT, 0.0, 100.0);
        // FR-12：阈值颠倒时拒绝，不再悄悄换回默认阈值
        requireOrderedThresholds(resolvedOversold, resolvedOverbought);
        oversoldThreshold = resolvedOversold;
        overboughtThreshold = resolvedOverbought;
        // 用前 PERIOD 根变化量的简单均值初始化 avgGain / avgLoss
        double sumGain = 0, sumLoss = 0;
        for (int i = 1; i <= period; i++) {
            double change = klines.get(i).getClose().doubleValue()
                          - klines.get(i - 1).getClose().doubleValue();
            if (change > 0) sumGain += change;
            else            sumLoss -= change;
        }
        avgGain  = sumGain / period;
        avgLoss  = sumLoss / period;
        prevClose = klines.get(period).getClose().doubleValue();
    }

    @Override
    protected SignalResult computeSignal(List<KlineData> klines, int index) {
        double close  = klines.get(index).getClose().doubleValue();
        double change = close - prevClose;
        prevClose = close;

        double gain = change > 0 ? change : 0.0;
        double loss = change < 0 ? -change : 0.0;

        // Wilder 平滑
        avgGain = avgGain * (1 - smooth) + gain * smooth;
        avgLoss = avgLoss * (1 - smooth) + loss * smooth;

        if (avgLoss == 0.0) {
            // 全为上涨，RSI = 100
            return SignalResult.hold();
        }

        double rs  = avgGain / avgLoss;
        double rsi = 100.0 - (100.0 / (1.0 + rs));

        if (rsi < oversoldThreshold) {
            return SignalResult.buy(String.format("RSI=%.2f", rsi));
        }
        if (rsi > overboughtThreshold) {
            return SignalResult.sell(String.format("RSI=%.2f", rsi));
        }
        return SignalResult.hold();
    }
}
