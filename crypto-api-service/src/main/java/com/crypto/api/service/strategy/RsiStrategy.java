package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.common.entity.KlineData;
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
 * @author Qingyang Han
 * @since 2.1.0
 */
@Component
public class RsiStrategy extends AbstractTradingStrategy {

    private static final int    PERIOD   = 14;
    private static final int    WARMUP   = PERIOD + 1; // 15
    private static final double OVERSOLD    = 30.0;
    private static final double OVERBOUGHT  = 70.0;
    private static final double SMOOTH      = 1.0 / PERIOD; // Wilder

    /** 滚动平均涨/跌幅（Wilder 平滑）*/
    private double avgGain;
    private double avgLoss;
    private double prevClose;

    @Override public String getStrategyType()  { return "RSI"; }
    @Override public String getStrategyName()  { return "RSI Oversold/Overbought Strategy"; }
    @Override public int    getMinDataPoints() { return WARMUP; }

    @Override
    protected void onBeforeLoop(List<KlineData> klines, BacktestParams params) {
        // 用前 PERIOD 根变化量的简单均值初始化 avgGain / avgLoss
        double sumGain = 0, sumLoss = 0;
        for (int i = 1; i <= PERIOD; i++) {
            double change = klines.get(i).getClose().doubleValue()
                          - klines.get(i - 1).getClose().doubleValue();
            if (change > 0) sumGain += change;
            else            sumLoss -= change;
        }
        avgGain  = sumGain / PERIOD;
        avgLoss  = sumLoss / PERIOD;
        prevClose = klines.get(PERIOD).getClose().doubleValue();
    }

    @Override
    protected SignalResult computeSignal(List<KlineData> klines, int index) {
        double close  = klines.get(index).getClose().doubleValue();
        double change = close - prevClose;
        prevClose = close;

        double gain = change > 0 ? change : 0.0;
        double loss = change < 0 ? -change : 0.0;

        // Wilder 平滑
        avgGain = avgGain * (1 - SMOOTH) + gain * SMOOTH;
        avgLoss = avgLoss * (1 - SMOOTH) + loss * SMOOTH;

        if (avgLoss == 0.0) {
            // 全为上涨，RSI = 100
            return SignalResult.hold();
        }

        double rs  = avgGain / avgLoss;
        double rsi = 100.0 - (100.0 / (1.0 + rs));

        if (rsi < OVERSOLD) {
            return SignalResult.buy(String.format("RSI=%.2f", rsi));
        }
        if (rsi > OVERBOUGHT) {
            return SignalResult.sell(String.format("RSI=%.2f", rsi));
        }
        return SignalResult.hold();
    }
}
