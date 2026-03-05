package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 单元测试：BacktestTradingEngine
 *
 * <p>覆盖核心交易逻辑：买入/卖出/平仓/手续费/滑点/收益率公式。</p>
 *
 * <h3>关键回归项</h3>
 * <ul>
 *   <li>D1 修复验证：returnRate 除以 positionCost 而非 initialCash</li>
 * </ul>
 */
@DisplayName("BacktestTradingEngine")
class BacktestTradingEngineTest {

    private static final BigDecimal INITIAL_CASH = new BigDecimal("10000");
    private static final BigDecimal ZERO_FEE = BigDecimal.ZERO;
    private static final BigDecimal FULL_POSITION = BigDecimal.ONE;

    // ─── helpers ───────────────────────────────────────────────────────────────

    private BacktestParams params(BigDecimal initialCash, BigDecimal feeRate, int slippageBps, BigDecimal positionSize) {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .startTime(1_000_000L)
                .endTime(2_000_000L)
                .initialCash(initialCash)
                .feeRate(feeRate)
                .slippageBps(slippageBps)
                .positionSize(positionSize)
                .build();
    }

    private BacktestParams noFeeNoSlippage() {
        return params(INITIAL_CASH, ZERO_FEE, 0, FULL_POSITION);
    }

    // ─── tests ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("初始状态：无交易，finalCapital=initialCash，trades 为空")
    void noSignals_equityCurveRecorded() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        engine.recordEquity(1000L, new BigDecimal("50000"));

        BacktestResult result = engine.getResult();
        assertThat(result.getTrades()).isEmpty();
        assertThat(result.getEquityCurve()).hasSize(1);
        assertThat(engine.getReturns()).isEmpty();
    }

    @Test
    @DisplayName("单次买入然后卖出 — 盈利路径，无手续费无滑点")
    void singleBuySell_profit_noFeeNoSlippage() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());

        long ts = 1_000L;
        BigDecimal buyPrice = new BigDecimal("100");
        BigDecimal sellPrice = new BigDecimal("120");

        engine.processSignal("BUY", "BUY", buyPrice, ts);
        engine.processSignal("SELL", "SELL", sellPrice, ts + 1);

        BacktestResult result = engine.getResult();
        assertThat(result.getTrades()).hasSize(2);

        // Profit = 10000 * 1.20 - 10000 * 1.00 = 2000 (approx, ignoring qty precision)
        BigDecimal cashAfter = engine.getCash();
        assertThat(cashAfter).isGreaterThan(INITIAL_CASH);

        // returnRate = profit / positionCost (D1 fix). positionSize=1.0 so positionCost ≈ initialCash.
        // In this case both divisors are equal (positionSize=1), so returnRate ≈ profit/initialCash.
        assertThat(engine.getReturns()).hasSize(1);
        BigDecimal ret = engine.getReturns().get(0);
        assertThat(ret).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("单次买入然后卖出 — 亏损路径")
    void singleBuySell_loss_noFeeNoSlippage() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());

        engine.processSignal("BUY", "BUY", new BigDecimal("120"), 1000L);
        engine.processSignal("SELL", "SELL", new BigDecimal("100"), 2000L);

        assertThat(engine.getCash()).isLessThan(INITIAL_CASH);
        assertThat(engine.getReturns()).hasSize(1);
        assertThat(engine.getReturns().get(0)).isLessThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("D1 修复验证：positionSize=0.5 时 returnRate 不被 initialCash 低估")
    void d1Fix_returnRateDividedByPositionCost_notInitialCash() {
        // positionSize = 0.5: only half the capital is used for buying.
        // Before fix: returnRate = profit / initialCash → underestimates by ~2×
        // After fix:  returnRate = profit / positionCost → correct per-trade ROI
        BigDecimal positionSize = new BigDecimal("0.5");
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST",
                params(INITIAL_CASH, ZERO_FEE, 0, positionSize));

        BigDecimal buyPrice = new BigDecimal("100");
        BigDecimal sellPrice = new BigDecimal("150"); // +50% gain on invested capital

        engine.processSignal("BUY", "BUY", buyPrice, 1000L);
        engine.processSignal("SELL", "SELL", sellPrice, 2000L);

        assertThat(engine.getReturns()).hasSize(1);
        BigDecimal returnRate = engine.getReturns().get(0);

        // With positionSize=0.5: invested = 5000, sell_value = 5000*1.5 = 7500, profit = 2500
        // Correct returnRate = 2500 / 5000 = 0.5 (50%)
        // Wrong   returnRate = 2500 / 10000 = 0.25 (25%) — the pre-fix bug
        assertThat(returnRate.setScale(4, RoundingMode.HALF_UP))
                .isGreaterThan(new BigDecimal("0.40"))  // clearly above the pre-fix value
                .isLessThan(new BigDecimal("0.60"));    // approximately 50%
    }

    @Test
    @DisplayName("手续费计算：买卖均收取手续费，总费用为正")
    void feeCalculation_totalFeesAccumulate() {
        BigDecimal feeRate = new BigDecimal("0.001"); // 0.1%
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST",
                params(INITIAL_CASH, feeRate, 0, FULL_POSITION));

        engine.processSignal("BUY", "BUY", new BigDecimal("100"), 1000L);
        engine.processSignal("SELL", "SELL", new BigDecimal("110"), 2000L);

        assertThat(engine.getTotalFees()).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("滑点计算：买入价格抬高，卖出价格压低")
    void slippageCalculation_reducesProfit() {
        // Without slippage
        BacktestTradingEngine engineNoSlip = new BacktestTradingEngine("NO_SLIP",
                params(INITIAL_CASH, ZERO_FEE, 0, FULL_POSITION));
        engineNoSlip.processSignal("BUY", "BUY", new BigDecimal("100"), 1000L);
        engineNoSlip.processSignal("SELL", "SELL", new BigDecimal("110"), 2000L);

        // With slippage (10 bps)
        BacktestTradingEngine engineSlip = new BacktestTradingEngine("WITH_SLIP",
                params(INITIAL_CASH, ZERO_FEE, 10, FULL_POSITION));
        engineSlip.processSignal("BUY", "BUY", new BigDecimal("100"), 1000L);
        engineSlip.processSignal("SELL", "SELL", new BigDecimal("110"), 2000L);

        // Slippage should reduce final cash
        assertThat(engineSlip.getCash()).isLessThan(engineNoSlip.getCash());
        assertThat(engineSlip.getTotalSlippage()).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("closePosition：末价平仓，持仓清零，资金更新")
    void closePosition_clearHoldings_updateCash() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        engine.processSignal("BUY", "BUY", new BigDecimal("100"), 1000L);

        BigDecimal cashBeforeClose = engine.getCash();
        engine.closePosition(new BigDecimal("120"));

        // After close, cash should increase (we sold at 120 > 100)
        assertThat(engine.getCash()).isGreaterThan(cashBeforeClose);
    }

    @Test
    @DisplayName("closePosition：无持仓时调用是幂等的")
    void closePosition_noPosition_isIdempotent() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        BigDecimal initialCashOut = engine.getCash();

        engine.closePosition(new BigDecimal("100")); // no position, should be no-op

        assertThat(engine.getCash()).isEqualByComparingTo(initialCashOut);
    }

    @Test
    @DisplayName("重复 BUY 信号不重复买入（信号去重）")
    void consecutiveBuySignals_onlyFirstBuyExecuted() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        engine.processSignal("BUY", "BUY", new BigDecimal("100"), 1000L);
        // Second BUY without a SELL in between — should be ignored
        engine.processSignal("BUY", "BUY", new BigDecimal("105"), 2000L);

        BacktestResult result = engine.getResult();
        long buyCount = result.getTrades().stream().filter(t -> "BUY".equals(t.getType())).count();
        assertThat(buyCount).isEqualTo(1);
    }

    @Test
    @DisplayName("多次买卖循环 — returns 列表大小等于卖出次数")
    void multipleCycles_returnsListMatchesSellCount() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        BigDecimal[] prices = { new BigDecimal("100"), new BigDecimal("110"),
                                 new BigDecimal("105"), new BigDecimal("115") };

        engine.processSignal("BUY",  "BUY",  prices[0], 1000L);
        engine.processSignal("SELL", "SELL", prices[1], 2000L);
        engine.processSignal("BUY",  "BUY",  prices[2], 3000L);
        engine.processSignal("SELL", "SELL", prices[3], 4000L);

        assertThat(engine.getReturns()).hasSize(2);
        assertThat(engine.getResult().getTrades()).hasSize(4); // 2 BUY + 2 SELL
    }

    @Test
    @DisplayName("recordEquity 每次调用追加一个资金曲线点")
    void recordEquity_appendsToEquityCurve() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        engine.recordEquity(1000L, new BigDecimal("50000"));
        engine.recordEquity(2000L, new BigDecimal("51000"));
        engine.recordEquity(3000L, new BigDecimal("49000"));

        assertThat(engine.getResult().getEquityCurve()).hasSize(3);
    }

    @Test
    @DisplayName("getResult 返回策略名称正确")
    void getResult_containsStrategyName() {
        BacktestTradingEngine engine = new BacktestTradingEngine("MACD_TEST", noFeeNoSlippage());
        assertThat(engine.getResult().getStrategyName()).isEqualTo("MACD_TEST");
    }
}
