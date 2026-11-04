package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.service.support.BacktestMetricsCalculator;
import com.crypto.api.service.support.BacktestTradingEngine;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * 交易策略抽象基类
 * <p>
 * 封装所有策略共有的回测循环框架与绩效指标计算逻辑，
 * 子类只需实现 {@link #getStartIndex()} 和
 * {@link #computeSignal(List, int)} 两个方法。
 * </p>
 *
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
        int minDataPoints = getMinDataPoints(params);
        if (klines == null || klines.size() < minDataPoints) {
            throw new IllegalArgumentException(
                    "Insufficient data for " + getStrategyName() +
                    " backtest (need >= " + minDataPoints + " bars, got " +
                    (klines == null ? 0 : klines.size()) + ")");
        }

        BacktestTradingEngine engine = new BacktestTradingEngine(getStrategyName(), params);
        // 信号本 bar 登记、下一根 bar 开盘成交（engine.onBar 统一处理）。
        // HOLD 也透传给引擎以重置边沿——与 BacktestService 各回测路径口径统一。
        replay(klines, params, (current, sr) -> engine.onBar(
                DateTimeUtil.utcDateTimeToTimestamp(current.getOpenTime()), current.getOpen(), current.getClose(),
                sr == null ? HOLD : sr.signal(),
                sr == null ? "HOLD" : sr.label()));

        engine.closePosition(klines.get(klines.size() - 1).getClose());
        applyMetrics(engine);
        return engine.getResult();
    }

    @Override
    public SignalResult latestSignal(List<KlineData> klines, BacktestParams params) {
        int required = requiredBars(params);
        if (klines == null || klines.size() < required) {
            throw new IllegalArgumentException(
                    "Insufficient data for " + getStrategyName() +
                    " signal (need >= " + required + " bars, got " +
                    (klines == null ? 0 : klines.size()) + ")");
        }
        KlineData last = klines.get(klines.size() - 1);
        if (last == null || last.getClose() == null) {
            throw new IllegalArgumentException("latest bar has no close price");
        }
        SignalResult[] latest = new SignalResult[1];
        replay(klines, params, (current, sr) -> latest[0] = sr == null ? SignalResult.hold() : sr);
        return latest[0];
    }

    /** 起始下标那根是第一根得到信号的 K 线，因此需要起始下标 + 1 根。 */
    @Override
    public int requiredBars(BacktestParams params) {
        return getStartIndex(params) + 1;
    }

    /** 回测与最新信号共用的逐根循环：同一预热、同一跳过规则、同一状态推进顺序。 */
    private void replay(List<KlineData> klines, BacktestParams params, BiConsumer<KlineData, SignalResult> onSignal) {
        onBeforeLoop(klines, params);
        for (int i = getStartIndex(params); i < klines.size(); i++) {
            // 回测任务被取消时中断执行线程（FR-13）；大区间的逐根循环是主要耗时，在这里停下
            if (Thread.currentThread().isInterrupted()) {
                throw new java.util.concurrent.CancellationException("backtest cancelled");
            }
            KlineData current = klines.get(i);
            if (current == null || current.getClose() == null) {
                continue;
            }
            SignalResult sr = computeSignal(klines, i);
            onSignal.accept(current, sr);
            onAfterBar(i, sr);
        }
    }

    /**
     * 返回策略所需的充分预热后的起始索引（包含）。
     * 默认与 {@link #getMinDataPoints()} 相同，子类可覆盖。
     */
    protected int getStartIndex() {
        return getMinDataPoints();
    }

    protected int getStartIndex(BacktestParams params) {
        return getMinDataPoints(params);
    }

    protected int getMinDataPoints(BacktestParams params) {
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

    protected Map<String, Object> strategyParams(BacktestParams params) {
        if (params == null || params.getStrategyParams() == null) {
            return Collections.emptyMap();
        }
        return params.getStrategyParams();
    }

    protected int intParam(BacktestParams params, String key, int defaultValue, int minValue, int maxValue) {
        return intParam(params, key, null, defaultValue, minValue, maxValue);
    }

    /**
     * 读取整数参数：缺省用默认值；无法解析、不是整数或越界时抛出 {@link IllegalArgumentException}
     * 并指明参数（FR-12：此前一律悄悄换成默认值，跑出的不是用户要的回测）。
     */
    protected int intParam(
            BacktestParams params,
            String primaryKey,
            String aliasKey,
            int defaultValue,
            int minValue,
            int maxValue) {
        String key = suppliedKey(params, primaryKey, aliasKey);
        if (key == null) {
            return defaultValue;
        }
        Object rawValue = strategyParams(params).get(key);
        int parsed;
        try {
            if (rawValue instanceof Number number) {
                double value = number.doubleValue();
                if (!Double.isFinite(value) || value != Math.rint(value)) {
                    throw new NumberFormatException();
                }
                parsed = Math.toIntExact((long) value);
            } else {
                parsed = Integer.parseInt(String.valueOf(rawValue).trim());
            }
        } catch (NumberFormatException | ArithmeticException ex) {
            throw new IllegalArgumentException(
                    "strategy parameter '" + key + "' must be a whole number, got '" + rawValue + "'");
        }
        if (parsed < minValue || parsed > maxValue) {
            throw new IllegalArgumentException("strategy parameter '" + key + "' must be between " + minValue
                    + " and " + maxValue + ", got " + parsed);
        }
        return parsed;
    }

    protected double doubleParam(BacktestParams params, String key, double defaultValue, double minValue, double maxValue) {
        return doubleParam(params, key, null, defaultValue, minValue, maxValue);
    }

    /** 读取小数参数：规则同 {@link #intParam}；NaN 与无穷大视为无法解析。 */
    protected double doubleParam(
            BacktestParams params,
            String primaryKey,
            String aliasKey,
            double defaultValue,
            double minValue,
            double maxValue) {
        String key = suppliedKey(params, primaryKey, aliasKey);
        if (key == null) {
            return defaultValue;
        }
        Object rawValue = strategyParams(params).get(key);
        double parsed;
        try {
            parsed = rawValue instanceof Number number
                    ? number.doubleValue()
                    : Double.parseDouble(String.valueOf(rawValue).trim());
        } catch (NumberFormatException ex) {
            parsed = Double.NaN;
        }
        if (!Double.isFinite(parsed)) {
            throw new IllegalArgumentException(
                    "strategy parameter '" + key + "' must be a number, got '" + rawValue + "'");
        }
        if (parsed < minValue || parsed > maxValue) {
            throw new IllegalArgumentException("strategy parameter '" + key + "' must be between " + minValue
                    + " and " + maxValue + ", got " + parsed);
        }
        return parsed;
    }

    /** 实际提供的键（主键优先，其次别名）；都没有为 null。 */
    private String suppliedKey(BacktestParams params, String primaryKey, String aliasKey) {
        Map<String, Object> supplied = strategyParams(params);
        if (supplied.get(primaryKey) != null) {
            return primaryKey;
        }
        return aliasKey != null && supplied.get(aliasKey) != null ? aliasKey : null;
    }

    /** 超卖线须低于超买线（RSI、KDJ）。 */
    protected static void requireOrderedThresholds(double oversold, double overbought) {
        if (oversold >= overbought) {
            throw new IllegalArgumentException("strategy parameter 'oversoldThreshold' (" + oversold
                    + ") must be below 'overboughtThreshold' (" + overbought + ")");
        }
    }

    @Override
    public void validateParams(BacktestParams params) {
        getMinDataPoints(params);
        validateOtherParams(params);
    }

    /** 预热数以外的参数（阈值、倍数）的校验；默认没有。 */
    protected void validateOtherParams(BacktestParams params) {
        // 只有预热参数的策略（MACD）无需额外校验
    }

    // ── Metrics ──────────────────────────────────────────────────────────────

    protected void applyMetrics(BacktestTradingEngine engine) {
        BacktestMetricsCalculator.apply(engine.getResult(), engine.getInitialCash(), engine.getMarkedEquity(),
                engine.getTotalFees(), engine.getTotalSlippage());

        // 修复：SLF4J 仅支持 {} 占位符，{:.2f}/{:.4f} 会导致参数错位；改用 {} + 预格式化
        log.debug("[{}] Backtest done — trades={} winRate={}% return={}%",
                getStrategyName(),
                engine.getResult().getTotalTrades(),
                String.format("%.2f", engine.getResult().getWinRate()),
                String.format("%.4f", engine.getResult().getTotalReturn()));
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
