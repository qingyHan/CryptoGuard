package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 单元测试：BacktestTradingEngine
 *
 * <p>覆盖核心交易逻辑：next-bar 成交/买入/卖出/平仓/手续费/滑点/收益率公式。</p>
 *
 * <h3>关键回归项</h3>
 * <ul>
 * <li>验证 returnRate 除以 positionCost 而非 initialCash</li>
 * <li> 信号在产生 bar 只登记，下一根 bar 开盘价成交（消除同 bar 收盘价成交的前视偏差）</li>
 * <li> closePosition 记入 Trade（FINAL CLOSE）并计入单笔收益统计</li>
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

    /** 简化 bar：open == close == price（信号登记与成交价位一目了然） */
    private void bar(BacktestTradingEngine engine, long ts, String price, String signal) {
        engine.onBar(ts, new BigDecimal(price), new BigDecimal(price), signal, signal);
    }

    // ─── next-bar 成交语义 ────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(ints = {-1, 10000, 20000, Integer.MAX_VALUE})
    void invalidSlippageCannotCreateOrRestoreAnExecutionEngine(int bps) {
        var invalid = params(INITIAL_CASH, ZERO_FEE, bps, FULL_POSITION);
        assertThatThrownBy(() -> new BacktestTradingEngine("TEST", invalid))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("slippageBps");
        var state = new BacktestTradingEngine("TEST", noFeeNoSlippage()).snapshotState();
        assertThatThrownBy(() -> BacktestTradingEngine.restore("TEST", invalid, state))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
        assertThat(state.getResult().getTrades()).isEmpty();
        assertThat(state.getCash()).isEqualByComparingTo(INITIAL_CASH);
    }

    @Test
    void highestPositivePriceSlippageStillExecutesAValidRoundTrip() {
        var engine = new BacktestTradingEngine("TEST", params(INITIAL_CASH, ZERO_FEE, 9999, FULL_POSITION));
        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "SELL");
        bar(engine, 3000L, "100", "HOLD");
        assertThat(engine.getResult().getTrades()).hasSize(2).allSatisfy(fill ->
                assertThat(fill.getPrice()).isPositive());
        assertThat(engine.getCash()).isPositive();
    }

    @Test
    void omittedSlippageKeepsTheExistingFiveBpsDefault() {
        var parameters = noFeeNoSlippage();
        parameters.setSlippageBps(null);
        var engine = new BacktestTradingEngine("TEST", parameters);
        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "HOLD");
        assertThat(engine.getResult().getTrades()).singleElement().satisfies(fill ->
                assertThat(fill.getPrice()).isEqualByComparingTo("100.05"));
    }

    @Test
    void constantMarketRoundTripDisclosesItsCashLossAsSlippage() {
        // 5050 / 101 = 50，买卖各损耗 50；这组金额不涉及数量舍入或市场盈亏。
        var engine = new BacktestTradingEngine("TEST", params(INITIAL_CASH, ZERO_FEE, 100, new BigDecimal("0.505")));
        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "SELL");
        bar(engine, 3000L, "100", "HOLD");

        assertThat(engine.getCash()).isEqualByComparingTo("9900");
        assertThat(engine.getTotalFees()).isZero();
        assertThat(engine.getTotalSlippage()).isEqualByComparingTo(INITIAL_CASH.subtract(engine.getCash()));
    }

    @Test
    @DisplayName(" 信号 bar 不成交，下一根 bar 的开盘价成交")
    void signalFillsAtNextBarOpen_notSameBarClose() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());

        // bar1: close=100, BUY 信号 → 仅登记，不成交
        bar(engine, 1000L, "100", "BUY");
        assertThat(engine.getResult().getTrades()).isEmpty();

        // bar2: open=108 → 在 108 成交（而不是 bar1 的 100）
        engine.onBar(2000L, new BigDecimal("108"), new BigDecimal("110"), "HOLD", "HOLD");
        assertThat(engine.getResult().getTrades()).hasSize(1);
        assertThat(engine.getResult().getTrades().get(0).getPrice())
                .isEqualByComparingTo(new BigDecimal("108"));
        assertThat(engine.getResult().getTrades().get(0).getTimestamp()).isEqualTo(2000L);
    }

    @Test
    @DisplayName(" 序列末尾的信号没有下一根 bar，被丢弃不成交")
    void pendingSignalAtSeriesEnd_isDiscarded() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        bar(engine, 1000L, "100", "HOLD");
        bar(engine, 2000L, "101", "BUY"); // 最后一根 bar 上的信号

        assertThat(engine.getResult().getTrades()).isEmpty();
        assertThat(engine.getCash()).isEqualByComparingTo(INITIAL_CASH);
    }

    @Test
    @DisplayName(" open 缺失时回落到 close 成交")
    void missingOpen_fallsBackToClose() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        bar(engine, 1000L, "100", "BUY");
        engine.onBar(2000L, null, new BigDecimal("107"), "HOLD", "HOLD");

        assertThat(engine.getResult().getTrades()).hasSize(1);
        assertThat(engine.getResult().getTrades().get(0).getPrice())
                .isEqualByComparingTo(new BigDecimal("107"));
    }

    // ─── 交易循环 ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("初始状态：无信号无交易，资金曲线随 bar 记录")
    void noSignals_equityCurveRecorded() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        bar(engine, 1000L, "50000", "HOLD");

        BacktestResult result = engine.getResult();
        assertThat(result.getTrades()).isEmpty();
        assertThat(result.getEquityCurve()).hasSize(1);
        assertThat(engine.getReturns()).isEmpty();
    }

    @Test
    @DisplayName("买入→卖出 — 盈利路径，无手续费无滑点")
    void singleBuySell_profit_noFeeNoSlippage() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());

        bar(engine, 1000L, "100", "BUY");   // 登记 BUY
        bar(engine, 2000L, "100", "SELL");  // 100 开盘成交 BUY；登记 SELL
        bar(engine, 3000L, "120", "HOLD");  // 120 开盘成交 SELL

        BacktestResult result = engine.getResult();
        assertThat(result.getTrades()).hasSize(2);
        assertThat(engine.getCash()).isGreaterThan(INITIAL_CASH);
        assertThat(engine.getReturns()).hasSize(1);
        assertThat(engine.getReturns().get(0)).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("买入→卖出 — 亏损路径")
    void singleBuySell_loss_noFeeNoSlippage() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());

        bar(engine, 1000L, "120", "BUY");
        bar(engine, 2000L, "120", "SELL"); // 120 买入成交
        bar(engine, 3000L, "100", "HOLD"); // 100 卖出成交

        assertThat(engine.getCash()).isLessThan(INITIAL_CASH);
        assertThat(engine.getReturns()).hasSize(1);
        assertThat(engine.getReturns().get(0)).isLessThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("positionSize=0.5 时 returnRate 不被 initialCash 低估")
    void d1Fix_returnRateDividedByPositionCost_notInitialCash() {
        BigDecimal positionSize = new BigDecimal("0.5");
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST",
                params(INITIAL_CASH, ZERO_FEE, 0, positionSize));

        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "SELL"); // 100 买入
        bar(engine, 3000L, "150", "HOLD"); // 150 卖出 → +50%

        assertThat(engine.getReturns()).hasSize(1);
        BigDecimal returnRate = engine.getReturns().get(0);

        // invested = 5000, profit = 2500 → 正确 returnRate = 0.5；修复前 = 0.25
        assertThat(returnRate.setScale(4, RoundingMode.HALF_UP))
                .isGreaterThan(new BigDecimal("0.40"))
                .isLessThan(new BigDecimal("0.60"));
    }

    @Test
    @DisplayName("手续费计算：买卖均收取手续费，总费用为正")
    void feeCalculation_totalFeesAccumulate() {
        BigDecimal feeRate = new BigDecimal("0.001");
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST",
                params(INITIAL_CASH, feeRate, 0, FULL_POSITION));

        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "SELL");
        bar(engine, 3000L, "110", "HOLD");

        assertThat(engine.getTotalFees()).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("满仓买入应预留手续费，现金账户不得为负")
    void fullPositionWithFee_mustNotCreateNegativeCash() {
        BigDecimal feeRate = new BigDecimal("0.001");
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST",
                params(INITIAL_CASH, feeRate, 0, FULL_POSITION));

        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "HOLD");

        assertThat(engine.getCash()).isGreaterThanOrEqualTo(BigDecimal.ZERO);
        assertThat(engine.getCash()).isLessThan(new BigDecimal("0.00000001"));
        assertThat(engine.getTotalFees()).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("滑点计算：买入价格抬高，卖出价格压低")
    void slippageCalculation_reducesProfit() {
        BacktestTradingEngine engineNoSlip = new BacktestTradingEngine("NO_SLIP",
                params(INITIAL_CASH, ZERO_FEE, 0, FULL_POSITION));
        bar(engineNoSlip, 1000L, "100", "BUY");
        bar(engineNoSlip, 2000L, "100", "SELL");
        bar(engineNoSlip, 3000L, "110", "HOLD");

        BacktestTradingEngine engineSlip = new BacktestTradingEngine("WITH_SLIP",
                params(INITIAL_CASH, ZERO_FEE, 10, FULL_POSITION));
        bar(engineSlip, 1000L, "100", "BUY");
        bar(engineSlip, 2000L, "100", "SELL");
        bar(engineSlip, 3000L, "110", "HOLD");

        assertThat(engineSlip.getCash()).isLessThan(engineNoSlip.getCash());
        assertThat(engineSlip.getTotalSlippage()).isGreaterThan(BigDecimal.ZERO);
    }

    // ─── closePosition ─────────────────────────────────────────────────────

    @Test
    @DisplayName(" closePosition：末价平仓记入 FINAL CLOSE Trade 并计入 returns")
    void closePosition_recordsFinalTradeAndReturn() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "HOLD"); // 100 买入成交

        BigDecimal cashBeforeClose = engine.getCash();
        engine.closePosition(new BigDecimal("120"));

        assertThat(engine.getCash()).isGreaterThan(cashBeforeClose);
        // 平仓是一笔真实卖出：进 Trade 列表（signal=FINAL CLOSE）+ returns
        assertThat(engine.getResult().getTrades()).hasSize(2);
        var closeTrade = engine.getResult().getTrades().get(1);
        assertThat(closeTrade.getType()).isEqualTo("SELL");
        assertThat(closeTrade.getSignal()).isEqualTo("FINAL CLOSE");
        assertThat(closeTrade.getProfit()).isGreaterThan(BigDecimal.ZERO);
        assertThat(engine.getReturns()).hasSize(1);
        assertThat(engine.getResult().getEquityCurve().getLast().getPosition())
                .isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("closePosition：无持仓时调用是幂等的（不记 Trade）")
    void closePosition_noPosition_isIdempotent() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        BigDecimal initialCashOut = engine.getCash();

        engine.closePosition(new BigDecimal("100"));

        assertThat(engine.getCash()).isEqualByComparingTo(initialCashOut);
        assertThat(engine.getResult().getTrades()).isEmpty();
    }

    // ─── 信号边沿 ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("重复 BUY 信号不重复买入（边沿检测）")
    void consecutiveBuySignals_onlyFirstBuyExecuted() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "105", "BUY"); // 成交首个 BUY；连续 BUY 非边沿，不再登记
        bar(engine, 3000L, "108", "BUY");

        BacktestResult result = engine.getResult();
        long buyCount = result.getTrades().stream().filter(t -> "BUY".equals(t.getType())).count();
        assertThat(buyCount).isEqualTo(1);
    }

    @Test
    @DisplayName("多次买卖循环 — returns 列表大小等于卖出次数")
    void multipleCycles_returnsListMatchesSellCount() {
        BacktestTradingEngine engine = new BacktestTradingEngine("TEST", noFeeNoSlippage());
        bar(engine, 1000L, "100", "BUY");
        bar(engine, 2000L, "100", "SELL"); // 买入成交
        bar(engine, 3000L, "110", "BUY");  // 卖出成交
        bar(engine, 4000L, "105", "SELL"); // 买入成交
        bar(engine, 5000L, "115", "HOLD"); // 卖出成交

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
