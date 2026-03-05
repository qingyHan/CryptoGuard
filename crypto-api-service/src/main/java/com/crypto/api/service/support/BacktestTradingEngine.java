package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 回测交易执行引擎 — 统一处理买入/卖出/持仓结算/资金曲线记录，
 * 消除 BacktestService 中 4 个回测方法的重复交易逻辑。
 *
 * <p>用法：构造 → 循环内调用 recordEquity + executeBuyIfSignal/executeSellIfSignal → closePosition → getResult</p>
 *
 * @author System
 * @since 1.0.0
 */
@Slf4j
public class BacktestTradingEngine {

    private final BacktestResult result;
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

        int slippageBps = params.getSlippageBps() == null ? 5 : params.getSlippageBps();
        this.slippageRate = BigDecimal.valueOf(slippageBps)
                .divide(new BigDecimal("10000"), 8, RoundingMode.HALF_UP);

        BigDecimal ps = params.getPositionSize() == null ? new BigDecimal("0.95") : params.getPositionSize();
        if (ps.compareTo(BigDecimal.ZERO) <= 0 || ps.compareTo(BigDecimal.ONE) > 0) {
            ps = new BigDecimal("0.95");
        }
        this.positionSize = ps;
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
     * 尝试执行买入。仅在信号切换为 BUY 且有可用现金时生效。
     *
     * @param signal      当前信号 ("BUY" / "SELL" / "HOLD")
     * @param signalLabel 信号标签（如 "MACD BUY"）
     * @param currentPrice 当前价格
     * @param timestamp   交易时间戳
     */
    public void processSignal(String signal, String signalLabel, BigDecimal currentPrice, long timestamp) {
        if ("BUY".equals(signal) && !"BUY".equals(previousSignal)
                && cash.compareTo(BigDecimal.ZERO) > 0) {
            executeBuy(currentPrice, timestamp, signalLabel);
        } else if ("SELL".equals(signal) && !"SELL".equals(previousSignal)
                && position.compareTo(BigDecimal.ZERO) > 0) {
            executeSell(currentPrice, timestamp, signalLabel);
        }
        previousSignal = signal;
    }

    /** 回测结束时按末价平仓 */
    public void closePosition(BigDecimal lastPrice) {
        if (position.compareTo(BigDecimal.ZERO) <= 0) return;
        BigDecimal effectivePrice = lastPrice.multiply(BigDecimal.ONE.subtract(slippageRate));
        BigDecimal sellValue = position.multiply(effectivePrice);
        BigDecimal slippageCost = lastPrice.multiply(position).multiply(slippageRate);
        BigDecimal fee = sellValue.multiply(feeRate);
        cash = cash.add(sellValue).subtract(fee);
        totalFees = totalFees.add(fee);
        totalSlippage = totalSlippage.add(slippageCost);
        position = BigDecimal.ZERO;
        positionCost = BigDecimal.ZERO;
    }

    public BacktestResult getResult() {
        return result;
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

    // ─── internal ──────────────────────────────────────────

    private void executeBuy(BigDecimal currentPrice, long timestamp, String signalLabel) {
        BigDecimal buyAmount = cash.multiply(positionSize);
        BigDecimal effectivePrice = currentPrice.multiply(BigDecimal.ONE.add(slippageRate));
        quantity = buyAmount.divide(effectivePrice, 8, RoundingMode.HALF_UP);
        position = position.add(quantity);
        BigDecimal fee = buyAmount.multiply(feeRate);
        cash = cash.subtract(buyAmount).subtract(fee);
        positionCost = positionCost.add(buyAmount).add(fee);
        totalFees = totalFees.add(fee);
        totalSlippage = totalSlippage.add(buyAmount.multiply(slippageRate));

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
