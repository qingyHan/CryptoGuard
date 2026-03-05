package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.service.support.BacktestTradingEngine;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.util.List;

/**
 * 交易策略抽象基类
 * <p>
 * 封装所有策略共有的回测循环框架与绩效指标计算逻辑，
 * 子类只需实现 {@link #getStartIndex()} 和
 * {@link #computeSignal(List, int)} 两个方法。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
public abstract class AbstractTradingStrategy implements TradingStrategy {

    /** 信号标识常量 */
    protected static final String BUY  = "BUY";
    protected static final String SELL = "SELL";
    protected static final String HOLD = "HOLD";

    // ── Template Method ──────────────────────────────────────────────────────

    @Override
    public BacktestResult run(List<KlineData> klines, BacktestParams params) {
        if (klines == null || klines.size() < getMinDataPoints()) {
            throw new IllegalArgumentException(
                    "Insufficient data for " + getStrategyName() +
                    " backtest (need >= " + getMinDataPoints() + " bars, got " +
                    (klines == null ? 0 : klines.size()) + ")");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine(getStrategyName(), params);
        onBeforeLoop(klines, params);

        for (int i = getStartIndex(); i < klines.size(); i++) {
            KlineData current = klines.get(i);
            if (current == null || current.getClose() == null) {
                continue;
            }
            BigDecimal price = current.getClose();
            long ts = current.getOpenTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

            engine.recordEquity(ts, price);
            SignalResult sr = computeSignal(klines, i);
            if (sr != null && !HOLD.equals(sr.signal())) {
                engine.processSignal(sr.signal(), sr.label(), price, ts);
            }

            onAfterBar(i, sr);
        }

        engine.closePosition(klines.get(klines.size() - 1).getClose());
        applyMetrics(engine);
        return engine.getResult();
    }

    /**
     * 返回策略所需的充分预热后的起始索引（包含）。
     * 默认与 {@link #getMinDataPoints()} 相同，子类可覆盖。
     */
    protected int getStartIndex() {
        return getMinDataPoints();
    }

    /**
     * 计算第 {@code index} 根 K 线的交易信号。
     *
     * @param klines 全量 K 线序列
     * @param index  当前 K 线下标
     * @return 信号结果，或 {@code null} / HOLD 表示不操作
     */
    protected abstract SignalResult computeSignal(List<KlineData> klines, int index);

    /**
     * 回测循环开始前的初始化钩子，子类可覆盖（如预计算 EMA 初始值）。
     */
    protected void onBeforeLoop(List<KlineData> klines, BacktestParams params) {
        // no-op by default
    }

    /**
     * 每根 K 线处理完毕后的钩子，子类可用于更新滚动状态。
     */
    protected void onAfterBar(int index, SignalResult result) {
        // no-op by default
    }

    // ── Metrics ──────────────────────────────────────────────────────────────

    protected void applyMetrics(BacktestTradingEngine engine) {
        BacktestResult result = engine.getResult();
        BigDecimal finalCash  = engine.getCash();
        List<BigDecimal> returns = engine.getReturns();
        BigDecimal totalFees  = engine.getTotalFees();
        BigDecimal totalSlippage = engine.getTotalSlippage();

        BigDecimal initialCash = result.getEquityCurve().isEmpty()
                ? BigDecimal.valueOf(10000)
                : result.getEquityCurve().get(0).getEquity();
        if (initialCash.compareTo(BigDecimal.ZERO) <= 0) {
            initialCash = BigDecimal.valueOf(10000);
        }

        BigDecimal totalReturn = finalCash.subtract(initialCash)
                .divide(initialCash, 8, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
        result.setTotalReturn(totalReturn.doubleValue());
        result.setFinalCapital(finalCash.doubleValue());

        long sellCount = result.getTrades().stream().filter(t -> "SELL".equals(t.getType())).count();
        result.setTotalTrades((int) sellCount);

        long winCount = result.getTrades().stream()
                .filter(t -> "SELL".equals(t.getType()) && t.getProfit() != null
                        && t.getProfit().compareTo(BigDecimal.ZERO) > 0).count();
        long lossCount = result.getTrades().stream()
                .filter(t -> "SELL".equals(t.getType()) && t.getProfit() != null
                        && t.getProfit().compareTo(BigDecimal.ZERO) < 0).count();
        result.setWinningTrades((int) winCount);
        result.setLosingTrades((int) lossCount);
        result.setWinRate(sellCount > 0 ? (double) winCount / sellCount * 100 : 0.0);

        if (!returns.isEmpty()) {
            double mean = returns.stream().mapToDouble(BigDecimal::doubleValue).average().orElse(0);
            double variance = returns.stream().mapToDouble(r -> {
                double d = r.doubleValue() - mean; return d * d;
            }).average().orElse(0);
            double stdDev = Math.sqrt(variance);
            result.setSharpeRatio(stdDev > 0 ? mean / stdDev * Math.sqrt(252) : 0);
        }

        result.setTotalFees(totalFees.doubleValue());
        result.setTotalSlippage(totalSlippage.doubleValue());

        log.debug("[{}] Backtest done — trades={} winRate={:.2f}% return={:.4f}%",
                getStrategyName(), result.getTotalTrades(), result.getWinRate(), result.getTotalReturn());
    }

    // ── Signal record ─────────────────────────────────────────────────────────

    /**
     * 信号计算结果：信号方向 + 显示标签。
     */
    public record SignalResult(String signal, String label) {
        public static SignalResult buy(String label)  { return new SignalResult(BUY,  label); }
        public static SignalResult sell(String label) { return new SignalResult(SELL, label); }
        public static SignalResult hold()             { return new SignalResult(HOLD, "HOLD"); }
    }
}
