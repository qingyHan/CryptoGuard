package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.common.entity.KlineData;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * MACD 双均线金叉/死叉策略
 * <p>
 * 算法：EMA12 − EMA26 = MACD，再对 MACD 取 EMA9 得信号线；
 * Histogram = MACD − Signal。
 * <ul>
 *   <li>Histogram > 0 且 MACD &gt; Signal → BUY</li>
 *   <li>Histogram &lt; 0 且 MACD &lt; Signal → SELL</li>
 * </ul>
 * 至少需要 34 根 K 线才能完成预热。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class MacdStrategy extends AbstractTradingStrategy {

    private static final int DEFAULT_FAST = 12;
    private static final int DEFAULT_SLOW = 26;
    private static final int DEFAULT_SIGNAL = 9;

    /** 滚动 EMA 状态（onBeforeLoop 初始化）*/
    private BigDecimal ema12;
    private BigDecimal ema26;
    private BigDecimal emaSignal;

    /** 预备阶段收集的 MACD 值，供信号线 EMA 初始化用 */
    private final List<BigDecimal> macdHistory = new ArrayList<>();

    private int fastPeriod = DEFAULT_FAST;
    private int slowPeriod = DEFAULT_SLOW;
    private int signalPeriod = DEFAULT_SIGNAL;
    private int warmup = slowPeriod + signalPeriod - 1;
    private double fastMultiplier = 2.0 / (fastPeriod + 1);
    private double slowMultiplier = 2.0 / (slowPeriod + 1);
    private double signalMultiplier = 2.0 / (signalPeriod + 1);

    @Override public String getStrategyType()  { return "MACD"; }
    @Override public String getStrategyName()  { return "MACD Cross Strategy"; }
    @Override public int    getMinDataPoints() { return DEFAULT_SLOW + DEFAULT_SIGNAL - 1; }

    @Override
    protected int getMinDataPoints(BacktestParams params) {
        int resolvedFast = intParam(params, "fastPeriod", "fast", DEFAULT_FAST, 2, 100);
        int resolvedSlow = intParam(params, "slowPeriod", "slow", DEFAULT_SLOW, resolvedFast + 1, 200);
        int resolvedSignal = intParam(params, "signalPeriod", "signal", DEFAULT_SIGNAL, 1, 100);
        return resolvedSlow + resolvedSignal - 1;
    }

    @Override
    protected int getStartIndex(BacktestParams params) {
        return getMinDataPoints(params);
    }

    @Override
    protected void onBeforeLoop(List<KlineData> klines, BacktestParams params) {
        fastPeriod = intParam(params, "fastPeriod", "fast", DEFAULT_FAST, 2, 100);
        slowPeriod = intParam(params, "slowPeriod", "slow", DEFAULT_SLOW, fastPeriod + 1, 200);
        signalPeriod = intParam(params, "signalPeriod", "signal", DEFAULT_SIGNAL, 1, 100);
        warmup = slowPeriod + signalPeriod - 1;
        fastMultiplier = 2.0 / (fastPeriod + 1);
        slowMultiplier = 2.0 / (slowPeriod + 1);
        signalMultiplier = 2.0 / (signalPeriod + 1);
        macdHistory.clear();

        // 用简单均值初始化 EMA12 / EMA26
        double sum12 = 0, sum26 = 0;
        for (int i = 0; i < slowPeriod; i++) {
            double c = klines.get(i).getClose().doubleValue();
            sum26 += c;
            if (i >= slowPeriod - fastPeriod) sum12 += c;
        }
        ema12 = BigDecimal.valueOf(sum12 / fastPeriod);
        ema26 = BigDecimal.valueOf(sum26 / slowPeriod);

        // 从第 26 根开始推进 EMA12/EMA26，收集 MACD 序列供信号线初始化
        for (int i = slowPeriod; i < warmup; i++) {
            double close = klines.get(i).getClose().doubleValue();
            ema12 = ema(ema12, close, fastMultiplier);
            ema26 = ema(ema26, close, slowMultiplier);
            macdHistory.add(ema12.subtract(ema26));
        }

        // 用收集到的 MACD 值的简单均值初始化信号线 EMA。
        // [可靠性修复] 当 signalPeriod=1 时 warmup==slowPeriod，上面的循环不执行，
        // macdHistory 为空会导致 sum/0 = NaN 污染整条信号线。此时回退为
        // 当前 MACD 值（ema12-ema26）作为信号线初值。
        if (macdHistory.isEmpty()) {
            emaSignal = ema12.subtract(ema26);
        } else {
            double sum = macdHistory.stream().mapToDouble(BigDecimal::doubleValue).sum();
            emaSignal = BigDecimal.valueOf(sum / macdHistory.size());
        }
    }

    @Override
    protected SignalResult computeSignal(List<KlineData> klines, int index) {
        double close = klines.get(index).getClose().doubleValue();

        ema12     = ema(ema12, close, fastMultiplier);
        ema26     = ema(ema26, close, slowMultiplier);
        BigDecimal macdLine = ema12.subtract(ema26);
        emaSignal = ema(emaSignal, macdLine.doubleValue(), signalMultiplier);

        double macd = macdLine.doubleValue();
        double sig  = emaSignal.doubleValue();
        double hist = macd - sig;

        if (hist > 0 && macd > sig) {
            return SignalResult.buy(String.format("MACD=%.6f Signal=%.6f", macd, sig));
        }
        if (hist < 0 && macd < sig) {
            return SignalResult.sell(String.format("MACD=%.6f Signal=%.6f", macd, sig));
        }
        return SignalResult.hold();
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static BigDecimal ema(BigDecimal prev, double current, double mult) {
        double v = prev.doubleValue() * (1.0 - mult) + current * mult;
        return BigDecimal.valueOf(v);
    }
}
