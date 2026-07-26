package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("PaperTradingEngine")
class PaperTradingEngineTest {

    private static final BigDecimal INITIAL_CASH = new BigDecimal("10000");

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
