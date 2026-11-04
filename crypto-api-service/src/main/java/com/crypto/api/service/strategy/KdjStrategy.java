package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.common.entity.KlineData;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * KDJ 随机指标超买/超卖策略
 * <p>
 * 算法（周期 = 9）：
 * <pre>
 *   RSV = (Close − LowestLow9) / (HighestHigh9 − LowestLow9) × 100
 *   K   = 2/3 × K_prev + 1/3 × RSV
 *   D   = 2/3 × D_prev + 1/3 × K
 *   J   = 3K − 2D
 * </pre>
 * <ul>
 *   <li>J &lt; 20 → BUY（超卖）</li>
 *   <li>J &gt; 80 → SELL（超买）</li>
 * </ul>
 * 至少需要 10 根 K 线（period=9 + 1）。
 * </p>
 *
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class KdjStrategy extends AbstractTradingStrategy {

    private static final int DEFAULT_PERIOD = 9;
    private static final double DEFAULT_OVERSOLD = 20.0;
    private static final double DEFAULT_OVERBOUGHT = 80.0;

    private double prevK  = 50.0;
    private double prevD  = 50.0;
    private int period = DEFAULT_PERIOD;
    private double oversoldThreshold = DEFAULT_OVERSOLD;
    private double overboughtThreshold = DEFAULT_OVERBOUGHT;

    @Override public String getStrategyType()  { return "KDJ"; }
    @Override public String getStrategyName()  { return "KDJ Stochastic Strategy"; }
    @Override public int    getMinDataPoints() { return DEFAULT_PERIOD + 1; }

    @Override
    protected int getMinDataPoints(BacktestParams params) {
        return intParam(params, "kdjPeriod", "period", DEFAULT_PERIOD, 2, 200) + 1;
    }

    @Override
    protected int getStartIndex(BacktestParams params) {
        return getMinDataPoints(params) - 1;
    }

    @Override
    protected void validateOtherParams(BacktestParams params) {
        requireOrderedThresholds(
                doubleParam(params, "oversoldThreshold", "oversold", DEFAULT_OVERSOLD, 0.0, 100.0),
                doubleParam(params, "overboughtThreshold", "overbought", DEFAULT_OVERBOUGHT, 0.0, 100.0));
    }

    @Override
    protected void onBeforeLoop(List<KlineData> klines, BacktestParams params) {
        // 重置状态（单例 Bean 在多次回测间需要复位）
        prevK = 50.0;
        prevD = 50.0;
        period = intParam(params, "kdjPeriod", "period", DEFAULT_PERIOD, 2, 200);
        double resolvedOversold = doubleParam(params, "oversoldThreshold", "oversold", DEFAULT_OVERSOLD, 0.0, 100.0);
        double resolvedOverbought = doubleParam(params, "overboughtThreshold", "overbought", DEFAULT_OVERBOUGHT, 0.0, 100.0);
        // FR-12：阈值颠倒时拒绝，不再悄悄换回默认阈值
        requireOrderedThresholds(resolvedOversold, resolvedOverbought);
        oversoldThreshold = resolvedOversold;
        overboughtThreshold = resolvedOverbought;
    }

    @Override
    protected SignalResult computeSignal(List<KlineData> klines, int index) {
        // 查找 PERIOD 根内的最低价/最高价
        int start = Math.max(0, index - period + 1);
        double lowest  = Double.MAX_VALUE;
        // Double.MIN_VALUE 是最小正数，不是负无穷；使用负最大值才能正确处理合法的负值输入。
        double highest = -Double.MAX_VALUE;
        for (int i = start; i <= index; i++) {
            KlineData bar = klines.get(i);
            double low  = bar.getLow()  != null ? bar.getLow().doubleValue()  : bar.getClose().doubleValue();
            double high = bar.getHigh() != null ? bar.getHigh().doubleValue() : bar.getClose().doubleValue();
            if (low  < lowest)  lowest  = low;
            if (high > highest) highest = high;
        }

        double close = klines.get(index).getClose().doubleValue();
        double range = highest - lowest;
        double rsv   = range > 0 ? (close - lowest) / range * 100.0 : 50.0;

        double k = 2.0 / 3.0 * prevK + 1.0 / 3.0 * rsv;
        double d = 2.0 / 3.0 * prevD + 1.0 / 3.0 * k;
        double j = 3.0 * k - 2.0 * d;
        prevK = k;
        prevD = d;

        if (j < oversoldThreshold) {
            return SignalResult.buy(String.format("J=%.2f K=%.2f D=%.2f", j, k, d));
        }
        if (j > overboughtThreshold) {
            return SignalResult.sell(String.format("J=%.2f K=%.2f D=%.2f", j, k, d));
        }
        return SignalResult.hold();
    }
}
