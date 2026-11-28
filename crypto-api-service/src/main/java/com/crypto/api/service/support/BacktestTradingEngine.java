package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 回测交易执行引擎 — 统一处理买入/卖出/持仓结算/资金曲线记录，
 * 供注册策略与模拟盘共用同一套成交和资金口径。
 *
 * <p>用法：构造 → 每根 bar 调用 {@link #onBar} → {@link #closePosition} → {@link #getResult}</p>
 *
 * <p><b>成交时点口径（）</b>：信号在产生它的 bar 上只<i>登记</i>，
 * 在<b>下一根 bar 的开盘价</b>成交。旧实现"信号用 bar i 的收盘价算出、又按同一收盘价成交"
 * 是前视偏差——现实中无法在刚观测到的收盘价上成交，动量类策略收益会被系统性高估。
 * 序列末尾仍未成交的登记信号被丢弃（没有下一根 bar 可成交）。</p>
 *
 */
@Slf4j
public final class BacktestTradingEngine {

    private BacktestResult result;
    private final BigDecimal initialCash;
    private final BigDecimal feeRate;
    private final BigDecimal slippageRate;
    private final BigDecimal positionSize;

    private BigDecimal cash;
    private BigDecimal position = BigDecimal.ZERO;
    private BigDecimal quantity = BigDecimal.ZERO;
    private BigDecimal positionCost = BigDecimal.ZERO;
    private BigDecimal totalFees = BigDecimal.ZERO;
    private BigDecimal totalSlippage = BigDecimal.ZERO;
    private final List<BigDecimal> returns = new ArrayList<>();

    private String previousSignal = "HOLD";

    /** 已登记、待下一根 bar 开盘成交的信号（null = 无挂起） */
    private String pendingSignal;
    private String pendingLabel;

    public BacktestTradingEngine(String strategyName, BacktestParams params) {
        this.result = new BacktestResult();
        result.setStrategyName(strategyName);
        result.setTrades(new ArrayList<>());
        result.setEquityCurve(new ArrayList<>());

        this.initialCash = params.getInitialCash() == null
                ? BigDecimal.valueOf(10000)
                : params.getInitialCash();
        this.cash = initialCash;

        this.feeRate = params.getFeeRate() == null
                ? new BigDecimal("0.001")
                : params.getFeeRate();

        validateSlippage(params.getSlippageBps());
        int slippageBps = params.getSlippageBps() == null ? 5 : params.getSlippageBps();
        this.slippageRate = BigDecimal.valueOf(slippageBps)
                .divide(BigDecimal.valueOf(BacktestParams.BASIS_POINTS_PER_UNIT), 8, RoundingMode.HALF_UP);

        BigDecimal ps = params.getPositionSize() == null ? new BigDecimal("0.95") : params.getPositionSize();
        if (ps.compareTo(BigDecimal.ZERO) <= 0 || ps.compareTo(BigDecimal.ONE) > 0) {
            ps = new BigDecimal("0.95");
        }
        this.positionSize = ps;
    }

    /**
     * 处理一根 K 线（唯一推荐入口）。顺序：
     * <ol>
     * <li>若上一根 bar 登记过信号 → 按本 bar <b>开盘价</b>成交（open 缺失时回落 close）；</li>
     * <li>按本 bar <b>收盘价</b>记录资金曲线（反映成交后持仓）；</li>
     * <li>对本 bar 信号做边沿检测（信号方向切换才登记），登记待下一根 bar 成交。</li>
     * </ol>
     * HOLD 会重置边沿，之后再次出现同向信号视为新边沿。
     */
    public void onBar(long timestamp, BigDecimal openPrice, BigDecimal closePrice,
                      String signal, String signalLabel) {
        if (pendingSignal != null) {
            BigDecimal fillPrice = openPrice != null ? openPrice : closePrice;
            if ("BUY".equals(pendingSignal) && cash.compareTo(BigDecimal.ZERO) > 0) {
                executeBuy(fillPrice, timestamp, pendingLabel);
            } else if ("SELL".equals(pendingSignal) && position.compareTo(BigDecimal.ZERO) > 0) {
                executeSell(fillPrice, timestamp, pendingLabel);
            }
            pendingSignal = null;
            pendingLabel = null;
        }

        recordEquity(timestamp, closePrice);

        if ("BUY".equals(signal) && !"BUY".equals(previousSignal)) {
            pendingSignal = "BUY";
            pendingLabel = signalLabel;
        } else if ("SELL".equals(signal) && !"SELL".equals(previousSignal)) {
            pendingSignal = "SELL";
            pendingLabel = signalLabel;
        }
        previousSignal = signal;
    }

    /** 记录当前时刻资金曲线 */
    public void recordEquity(long timestamp, BigDecimal currentPrice) {
        BigDecimal positionValue = position.multiply(currentPrice);
        BigDecimal totalEquity = cash.add(positionValue);

        EquityPoint ep = new EquityPoint();
        ep.setTimestamp(timestamp);
        ep.setEquity(totalEquity);
        ep.setCash(cash);
        ep.setPosition(positionValue);
        result.getEquityCurve().add(ep);
    }

    /**
     * 回测结束时按末价强制平仓。
     * <p> 平仓走 {@link #executeSell}，与普通卖出同口径：
     * 记入 Trade 列表（signal = "FINAL CLOSE"）、计提利润与单笔收益率，
     * 因此末仓盈亏会进入胜率/盈亏统计，而非只体现在最终资金里。</p>
     */
    public void closePosition(BigDecimal lastPrice) {
        if (position.compareTo(BigDecimal.ZERO) <= 0 || lastPrice == null
                || lastPrice.compareTo(BigDecimal.ZERO) <= 0) return;
        long timestamp = result.getEquityCurve().isEmpty()
                ? 0L
                : result.getEquityCurve().get(result.getEquityCurve().size() - 1).getTimestamp();
        executeSell(lastPrice, timestamp, "FINAL CLOSE");
        // 强平后的现金状态必须进入资金曲线，否则最终资金与回撤/夏普使用的曲线末点不一致。
        recordEquity(timestamp, lastPrice);
    }

    public BacktestResult getResult() {
        return result;
    }

    public BigDecimal getInitialCash() {
        return initialCash;
    }

    /**
     * 期末权益：资金曲线末点（现金 + 持仓按该 bar 收盘价估值）；尚无 bar 时即当前现金。
     * 模拟盘持仓期间据此计算收益，回测强制平仓后与现金相等。
     */
    public BigDecimal getMarkedEquity() {
        List<EquityPoint> curve = result.getEquityCurve();
        return curve.isEmpty() ? cash : curve.get(curve.size() - 1).getEquity();
    }

    public BigDecimal getCash() {
        return cash;
    }

    public List<BigDecimal> getReturns() {
        return returns;
    }

    public BigDecimal getTotalFees() {
        return totalFees;
    }

    public BigDecimal getTotalSlippage() {
        return totalSlippage;
    }

    /**
     * Restore an engine from a persisted state while keeping the same execution code path.
     */
    public static BacktestTradingEngine restore(String strategyName, BacktestParams params, State state) {
        BacktestTradingEngine engine;
        try {
            engine = new BacktestTradingEngine(strategyName, params);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("Persisted trading execution parameters are invalid", invalid);
        }
        engine.restoreState(state);
        return engine;
    }

    /** HTTP 以外的任务与恢复入口也必须满足正成交价的滑点边界。 */
    public static void validateSlippage(Integer bps) {
        if (bps != null && (bps < 0 || bps > BacktestParams.MAX_SLIPPAGE_BPS)) {
            throw new IllegalArgumentException("slippageBps must be between 0 and " + BacktestParams.MAX_SLIPPAGE_BPS);
        }
    }

    public State snapshotState() {
        return State.builder()
                .result(result)
                .cash(cash)
                .position(position)
                .quantity(quantity)
                .positionCost(positionCost)
                .totalFees(totalFees)
                .totalSlippage(totalSlippage)
                .returns(new ArrayList<>(returns))
                .previousSignal(previousSignal)
                .pendingSignal(pendingSignal)
                .pendingLabel(pendingLabel)
                .build();
    }

    private void restoreState(State state) {
        if (state == null) {
            return;
        }
        if (state.getResult() != null) {
            this.result = state.getResult();
            if (this.result.getTrades() == null) {
                this.result.setTrades(new ArrayList<>());
            }
            if (this.result.getEquityCurve() == null) {
                this.result.setEquityCurve(new ArrayList<>());
            }
        }
        this.cash = defaultDecimal(state.getCash(), initialCash);
        this.position = defaultDecimal(state.getPosition(), BigDecimal.ZERO);
        this.quantity = defaultDecimal(state.getQuantity(), BigDecimal.ZERO);
        this.positionCost = defaultDecimal(state.getPositionCost(), BigDecimal.ZERO);
        this.totalFees = defaultDecimal(state.getTotalFees(), BigDecimal.ZERO);
        this.totalSlippage = defaultDecimal(state.getTotalSlippage(), BigDecimal.ZERO);
        this.returns.clear();
        if (state.getReturns() != null) {
            this.returns.addAll(state.getReturns());
        }
        this.previousSignal = state.getPreviousSignal() == null ? "HOLD" : state.getPreviousSignal();
        this.pendingSignal = state.getPendingSignal();
        this.pendingLabel = state.getPendingLabel();
    }

    private BigDecimal defaultDecimal(BigDecimal value, BigDecimal fallback) {
        return value == null ? fallback : value;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class State {
        private BacktestResult result;
        private BigDecimal cash;
        private BigDecimal position;
        private BigDecimal quantity;
        private BigDecimal positionCost;
        private BigDecimal totalFees;
        private BigDecimal totalSlippage;
        private List<BigDecimal> returns;
        private String previousSignal;
        private String pendingSignal;
        private String pendingLabel;
    }

    // ─── internal ──────────────────────────────────────────

    private void executeBuy(BigDecimal currentPrice, long timestamp, String signalLabel) {
        // positionSize 表示包含买入手续费在内的最大现金占用比例。
        // 先预留手续费，避免 positionSize=1 时现金账户被扣成负数。
        BigDecimal cashBudget = cash.multiply(positionSize);
        BigDecimal buyAmount = cashBudget.divide(
                BigDecimal.ONE.add(feeRate),
                16,
                RoundingMode.DOWN);
        BigDecimal effectivePrice = currentPrice.multiply(BigDecimal.ONE.add(slippageRate));
        quantity = buyAmount.divide(effectivePrice, 8, RoundingMode.HALF_UP);
        position = position.add(quantity);
        BigDecimal fee = buyAmount.multiply(feeRate);
        cash = cash.subtract(buyAmount).subtract(fee);
        positionCost = positionCost.add(buyAmount).add(fee);
        totalFees = totalFees.add(fee);
        totalSlippage = totalSlippage.add(effectivePrice.subtract(currentPrice).multiply(quantity));

        Trade trade = new Trade();
        trade.setTimestamp(timestamp);
        trade.setType("BUY");
        trade.setPrice(effectivePrice);
        trade.setQuantity(quantity);
        trade.setSignal(signalLabel);
        result.getTrades().add(trade);

        log.debug("BUY: price={}, qty={}, cash={}", currentPrice, quantity, cash);
    }

    private void executeSell(BigDecimal currentPrice, long timestamp, String signalLabel) {
        BigDecimal effectivePrice = currentPrice.multiply(BigDecimal.ONE.subtract(slippageRate));
        BigDecimal sellValue = position.multiply(effectivePrice);
        BigDecimal slippageCost = currentPrice.multiply(position).multiply(slippageRate);
        BigDecimal fee = sellValue.multiply(feeRate);

        // Capture cost basis BEFORE zeroing — used to compute per-trade ROI correctly.
        // Dividing by positionCost (actual invested capital) rather than initialCash prevents
        // systematic underestimation when positionSize < 1.
        BigDecimal costBasis = positionCost;

        BigDecimal profit = sellValue.subtract(fee).subtract(positionCost);

        cash = cash.add(sellValue).subtract(fee);
        position = BigDecimal.ZERO;
        positionCost = BigDecimal.ZERO;
        totalFees = totalFees.add(fee);
        totalSlippage = totalSlippage.add(slippageCost);

        Trade trade = new Trade();
        trade.setTimestamp(timestamp);
        trade.setType("SELL");
        trade.setPrice(effectivePrice);
        trade.setQuantity(quantity);
        trade.setProfit(profit);
        trade.setSignal(signalLabel);
        result.getTrades().add(trade);

        // Use actual cost basis as divisor; fall back to initialCash only if costBasis is zero
        BigDecimal divisor = costBasis.compareTo(BigDecimal.ZERO) > 0 ? costBasis : initialCash;
        BigDecimal returnRate = profit.divide(divisor, 8, RoundingMode.HALF_UP);
        returns.add(returnRate);

        log.debug("SELL: price={}, qty={}, profit={}, cash={}", currentPrice, quantity, profit, cash);
        quantity = BigDecimal.ZERO;
    }
}
