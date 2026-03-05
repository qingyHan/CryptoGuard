package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.common.entity.KlineData;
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
public class MacdStrategy extends AbstractTradingStrategy {

    private static final int    EMA_FAST   = 12;
    private static final int    EMA_SLOW   = 26;
    private static final int    EMA_SIGNAL = 9;
    private static final int    WARMUP     = EMA_SLOW + EMA_SIGNAL - 1; // 34

    /** 滚动 EMA 状态（onBeforeLoop 初始化）*/
    private BigDecimal ema12;
    private BigDecimal ema26;
    private BigDecimal emaSignal;

    /** 预备阶段收集的 MACD 值，供信号线 EMA 初始化用 */
    private final List<BigDecimal> macdHistory = new ArrayList<>();

    private static final double MULT_12     = 2.0 / (EMA_FAST   + 1);
    private static final double MULT_26     = 2.0 / (EMA_SLOW   + 1);
    private static final double MULT_SIGNAL = 2.0 / (EMA_SIGNAL + 1);

    @Override public String getStrategyType()  { return "MACD"; }
    @Override public String getStrategyName()  { return "MACD Cross Strategy"; }
    @Override public int    getMinDataPoints() { return WARMUP; }

    @Override
    protected void onBeforeLoop(List<KlineData> klines, BacktestParams params) {
        macdHistory.clear();

        // 用简单均值初始化 EMA12 / EMA26
        double sum12 = 0, sum26 = 0;
        for (int i = 0; i < EMA_SLOW; i++) {
            double c = klines.get(i).getClose().doubleValue();
            sum26 += c;
            if (i >= EMA_SLOW - EMA_FAST) sum12 += c;
        }
        ema12 = BigDecimal.valueOf(sum12 / EMA_FAST);
        ema26 = BigDecimal.valueOf(sum26 / EMA_SLOW);

        // 从第 26 根开始推进 EMA12/EMA26，收集 MACD 序列供信号线初始化
        for (int i = EMA_SLOW; i < WARMUP; i++) {
            double close = klines.get(i).getClose().doubleValue();
            ema12 = ema(ema12, close, MULT_12);
            ema26 = ema(ema26, close, MULT_26);
            macdHistory.add(ema12.subtract(ema26));
        }

        // 用收集到的 MACD 值的简单均值初始化信号线 EMA
        double sum = macdHistory.stream().mapToDouble(BigDecimal::doubleValue).sum();
        emaSignal = BigDecimal.valueOf(sum / macdHistory.size());
    }

    @Override
    protected SignalResult computeSignal(List<KlineData> klines, int index) {
        double close = klines.get(index).getClose().doubleValue();

        ema12     = ema(ema12, close, MULT_12);
        ema26     = ema(ema26, close, MULT_26);
        BigDecimal macdLine = ema12.subtract(ema26);
        emaSignal = ema(emaSignal, macdLine.doubleValue(), MULT_SIGNAL);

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
