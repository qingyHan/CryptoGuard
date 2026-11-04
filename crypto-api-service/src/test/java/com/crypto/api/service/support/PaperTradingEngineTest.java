package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("PaperTradingEngine")
class PaperTradingEngineTest {

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("N-07 引擎拒绝非正价格的 Bar（校验之外的防线：内部喂数路径不经过 @Valid）")
    void engineRejectsNonPositivePrices() {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-guard", "BTC-USDT", "MANUAL",
                com.crypto.api.dto.BacktestParams.builder().symbol("BTC-USDT").strategyType("MANUAL")
                        .startTime(1L).endTime(2L).initialCash(new java.math.BigDecimal("1000")).build());
        for (String[] prices : new String[][] {{"0", "1"}, {"1", "0"}, {"-1", "1"}}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> engine.onBar(
                            com.crypto.api.dto.PaperTradingBarRequest.builder().timestamp(1_000L)
                                    .open(new java.math.BigDecimal(prices[0])).close(new java.math.BigDecimal(prices[1]))
                                    .signal("BUY").build()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        org.assertj.core.api.Assertions.assertThat(engine.snapshot().getResult().getTrades()).isEmpty();
    }

    private static final BigDecimal INITIAL_CASH = new BigDecimal("10000");

    @Test
    @DisplayName("FR-19：刚开户、没有任何 bar 时收益为 0，期末资金等于实际初始资金（不回落到 10000）")
    void freshAccountReportsZeroReturnOnItsOwnInitialCash() {
        BacktestParams params = noFeeNoSlippage();
        params.setInitialCash(new BigDecimal("50000"));
        PaperTradingEngine engine = PaperTradingEngine.start("paper-fr19", "BTC-USDT", "MANUAL", params);

        PaperTradingSnapshot snapshot = engine.snapshot();

        assertThat(snapshot.getResult().getTotalReturn()).isEqualTo(0.0);
        assertThat(snapshot.getResult().getFinalCapital()).isEqualTo(50_000.0);
    }

    @Test
    @DisplayName("FR-20：持仓期间收益与期末资金按权益（现金 + 持仓按最新收盘估值）计算")
    void openPositionIsMarkedToMarket() {
        BacktestParams params = noFeeNoSlippage();
        params.setInitialCash(new BigDecimal("50000"));
        params.setPositionSize(new BigDecimal("0.5"));
        PaperTradingEngine engine = PaperTradingEngine.start("paper-fr20", "BTC-USDT", "MANUAL", params);

        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        PaperTradingSnapshot snapshot = engine.onBar(bar(2_000L, "100", "110", "HOLD"));

        // 100 开盘买入 250 单位（25000），收盘 110：权益 = 25000 现金 + 27500 持仓 = 52500
        assertThat(snapshot.getResult().getFinalCapital()).isEqualTo(52_500.0);
        assertThat(snapshot.getResult().getTotalReturn()).isEqualTo(5.0);
    }

    @Test
    @DisplayName("实时 BUY 信号只登记，下一根 bar 开盘价成交")
    void onBar_shouldReuseNextBarOpenExecution() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-1", "BTC-USDT", "MANUAL", noFeeNoSlippage());

        PaperTradingSnapshot first = engine.onBar(bar(1_000L, "100", "100", "BUY"));
        assertThat(first.getResult().getTrades()).isEmpty();

        PaperTradingSnapshot second = engine.onBar(bar(2_000L, "108", "110", "HOLD"));

        assertThat(second.getResult().getTrades()).hasSize(1);
        assertThat(second.getResult().getTrades().get(0).getType()).isEqualTo("BUY");
        assertThat(second.getResult().getTrades().get(0).getPrice()).isEqualByComparingTo("108");
    }

    @Test
    @DisplayName("买入后 SELL 也按下一根 bar 开盘价成交，并复用回测绩效计算")
    void onBar_shouldCalculatePerformanceWithBacktestMetrics() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-2", "BTC-USDT", "MANUAL", noFeeNoSlippage());

        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        engine.onBar(bar(2_000L, "100", "100", "SELL"));
        PaperTradingSnapshot snapshot = engine.onBar(bar(3_000L, "120", "121", "HOLD"));

        assertThat(snapshot.getResult().getTrades()).hasSize(2);
        assertThat(snapshot.getResult().getTotalTrades()).isEqualTo(1);
        assertThat(snapshot.getResult().getWinningTrades()).isEqualTo(1);
        assertThat(snapshot.getResult().getFinalCapital()).isGreaterThan(INITIAL_CASH.doubleValue());
    }

    @Test
    @DisplayName("收盘时调用 BacktestTradingEngine.closePosition，FINAL CLOSE 纳入绩效")
    void close_shouldRecordFinalCloseTrade() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-3", "BTC-USDT", "MANUAL", noFeeNoSlippage());

        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        engine.onBar(bar(2_000L, "100", "100", "HOLD"));
        PaperTradingSnapshot snapshot = engine.close(new BigDecimal("130"));

        assertThat(snapshot.getResult().getTrades()).hasSize(2);
        assertThat(snapshot.getResult().getTrades().get(1).getSignal()).isEqualTo("FINAL CLOSE");
        assertThat(snapshot.getResult().getTotalTrades()).isEqualTo(1);
        assertThat(snapshot.getResult().getFinalCapital()).isGreaterThan(INITIAL_CASH.doubleValue());
    }

    @Test
    @DisplayName("从快照恢复后保留 pending signal，重启后一根 bar 能继续成交")
    void restore_shouldResumePendingSignalAfterRestart() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-4", "BTC-USDT", "MANUAL", noFeeNoSlippage());
        engine.onBar(bar(1_000L, "100", "100", "BUY"));

        PaperTradingEngine restored = PaperTradingEngine.restore(
                "paper-4", "BTC-USDT", "MANUAL", noFeeNoSlippage(), engine.snapshotState());
        PaperTradingSnapshot snapshot = restored.onBar(bar(2_000L, "109", "111", "HOLD"));

        assertThat(snapshot.getResult().getTrades()).hasSize(1);
        assertThat(snapshot.getResult().getTrades().get(0).getPrice()).isEqualByComparingTo("109");
    }

    @Test
    @DisplayName("重复处理同一根实时 Bar 时保持幂等，不重复登记或成交")
    void onBar_shouldIgnoreDuplicateRealtimeBarTimestamp() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-5", "BTC-USDT", "MANUAL", noFeeNoSlippage());

        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        PaperTradingSnapshot duplicate = engine.onBar(bar(1_000L, "100", "100", "BUY"));

        assertThat(duplicate.getResult().getTrades()).isEmpty();
        assertThat(duplicate.getResult().getEquityCurve())
                .extracting(point -> point.getTimestamp())
                .containsExactly(1_000L);

        PaperTradingSnapshot next = engine.onBar(bar(2_000L, "108", "110", "HOLD"));

        assertThat(next.getResult().getTrades()).hasSize(1);
        assertThat(next.getResult().getTrades().get(0).getPrice()).isEqualByComparingTo("108");
        assertThat(next.getResult().getEquityCurve())
                .extracting(point -> point.getTimestamp())
                .containsExactly(1_000L, 2_000L);
    }

    @Test
    @DisplayName("FR-22 应答说明这根 Bar 是否被采纳：重复为 DUPLICATE、更早为 STALE，不再静默忽略")
    void onBar_saysWhetherTheBarWasTaken() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-6", "BTC-USDT", "MANUAL", noFeeNoSlippage());

        PaperTradingSnapshot taken = engine.onBar(bar(2_000L, "100", "100", "HOLD"));
        PaperTradingSnapshot duplicate = engine.onBar(bar(2_000L, "100", "100", "BUY"));
        PaperTradingSnapshot stale = engine.onBar(bar(1_000L, "100", "100", "BUY"));

        assertThat(taken.getAccepted()).isTrue();
        assertThat(taken.getRejectReason()).isNull();
        assertThat(duplicate.getAccepted()).isFalse();
        assertThat(duplicate.getRejectReason()).isEqualTo("DUPLICATE");
        assertThat(stale.getAccepted()).isFalse();
        assertThat(stale.getRejectReason()).isEqualTo("STALE");
        assertThat(engine.snapshot().getAccepted()).as("不是喂数应答时不作答").isNull();
    }

    @Test
    @DisplayName("FR-41 从持久化恢复后保留喂数元数据，被忽略的 Bar 应答仍带模式与来源")
    void restore_keepsTheFeedMetadata() {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-7", "BTC-USDT", "MANUAL", noFeeNoSlippage());
        engine.onBar(bar(1_000L, "100", "100", "HOLD"));

        PaperTradingEngine restored = PaperTradingEngine.restore("paper-7", "BTC-USDT", "MANUAL",
                noFeeNoSlippage(), engine.snapshotState(),
                new PaperTradingEngine.FeedState("REALTIME", "1m", "HOLD", "SYSTEM", "REALTIME_KLINE", 250L));
        PaperTradingSnapshot ignored = restored.onBar(bar(1_000L, "100", "100", "HOLD"));

        assertThat(ignored.getAccepted()).isFalse();
        assertThat(ignored.getFeedMode()).isEqualTo("REALTIME");
        assertThat(ignored.getSignalSource()).isEqualTo("SYSTEM");
        assertThat(ignored.getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(ignored.getDataFreshnessMs()).isEqualTo(250L);
    }

    @Test
    @DisplayName("FR-21 快照公开账户的手续费率、滑点与仓位比例")
    void snapshot_exposesTheTradingSettings() {
        BacktestParams params = noFeeNoSlippage();
        params.setFeeRate(new BigDecimal("0.001"));
        params.setSlippageBps(5);
        params.setPositionSize(new BigDecimal("0.95"));

        PaperTradingSnapshot snapshot = PaperTradingEngine.start("paper-8", "BTC-USDT", "MANUAL", params).snapshot();

        assertThat(snapshot.getFeeRate()).isEqualByComparingTo("0.001");
        assertThat(snapshot.getSlippageBps()).isEqualTo(5);
        assertThat(snapshot.getPositionSize()).isEqualByComparingTo("0.95");
    }

    private BacktestParams noFeeNoSlippage() {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .startTime(1_000L)
                .endTime(2_000L)
                .initialCash(INITIAL_CASH)
                .feeRate(BigDecimal.ZERO)
                .slippageBps(0)
                .positionSize(BigDecimal.ONE)
                .strategyType("MANUAL")
                .build();
    }

    private PaperTradingBarRequest bar(long timestamp, String open, String close, String signal) {
        return PaperTradingBarRequest.builder()
                .timestamp(timestamp)
                .open(new BigDecimal(open))
                .close(new BigDecimal(close))
                .signal(signal)
                .signalLabel(signal)
                .build();
    }
}
