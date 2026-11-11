package com.crypto.api.service.support;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("FixedHorizonOutcomeCalculator")
class FixedHorizonOutcomeCalculatorTest {

    private final FixedHorizonOutcomeCalculator calculator = new FixedHorizonOutcomeCalculator();

    @Test
    @DisplayName("BUY 按固定 horizon 计算方向收益和最大不利波动")
    void evaluate_shouldCalculateBuyOutcomeAndMae() {
        LocalDateTime signalTs = LocalDateTime.of(2026, 6, 20, 12, 0);

        FixedHorizonOutcomeCalculator.FixedHorizonOutcome outcome = calculator.evaluate(
                "BUY",
                signalTs,
                3,
                List.of(
                        kline(signalTs, "100.00", "101.00", "99.20", "100.00"),
                        kline(signalTs.plusMinutes(1), "100.00", "100.80", "98.50", "99.00"),
                        kline(signalTs.plusMinutes(2), "99.00", "102.00", "98.80", "101.00"),
                        kline(signalTs.plusMinutes(3), "101.00", "102.40", "100.50", "102.00")
                ),
                8.0
        ).orElseThrow();

        assertThat(outcome.entryPrice()).isEqualByComparingTo("100.00");
        assertThat(outcome.exitPrice()).isEqualByComparingTo("102.00");
        assertThat(outcome.returnBps()).isEqualByComparingTo("200.0000");
        assertThat(outcome.alignedReturnBps()).isEqualByComparingTo("200.0000");
        assertThat(outcome.maxAdverseExcursionBps()).isEqualByComparingTo("150.0000");
        assertThat(outcome.outcome()).isEqualTo("HIT");
    }

    @Test
    @DisplayName("SELL 的最大不利波动来自 horizon 内最高价上冲")
    void evaluate_shouldCalculateSellOutcomeAndMae() {
        LocalDateTime signalTs = LocalDateTime.of(2026, 6, 20, 12, 0);

        FixedHorizonOutcomeCalculator.FixedHorizonOutcome outcome = calculator.evaluate(
                "SELL",
                signalTs,
                2,
                List.of(
                        kline(signalTs, "100.00", "100.20", "99.20", "100.00"),
                        kline(signalTs.plusMinutes(1), "100.00", "101.30", "97.50", "98.00"),
                        kline(signalTs.plusMinutes(2), "98.00", "99.00", "96.00", "97.00")
                ),
                8.0
        ).orElseThrow();

        assertThat(outcome.returnBps()).isEqualByComparingTo("-300.0000");
        assertThat(outcome.alignedReturnBps()).isEqualByComparingTo("300.0000");
        assertThat(outcome.maxAdverseExcursionBps()).isEqualByComparingTo("130.0000");
        assertThat(outcome.outcome()).isEqualTo("HIT");
    }

    @Test
    @DisplayName("HOLD 的方向收益惩罚绝对波动，MAE 取 horizon 内最大偏离")
    void evaluate_shouldCalculateHoldOutcomeAndMae() {
        LocalDateTime signalTs = LocalDateTime.of(2026, 6, 20, 12, 0);

        FixedHorizonOutcomeCalculator.FixedHorizonOutcome outcome = calculator.evaluate(
                "HOLD",
                signalTs,
                2,
                List.of(
                        kline(signalTs, "100.00", "100.10", "99.90", "100.00"),
                        kline(signalTs.plusMinutes(1), "100.00", "100.30", "99.75", "100.20"),
                        kline(signalTs.plusMinutes(2), "100.20", "100.25", "99.80", "100.05")
                ),
                8.0
        ).orElseThrow();

        assertThat(outcome.returnBps()).isEqualByComparingTo("5.0000");
        assertThat(outcome.alignedReturnBps()).isEqualByComparingTo("-5.0000");
        assertThat(outcome.maxAdverseExcursionBps()).isEqualByComparingTo("30.0000");
        assertThat(outcome.outcome()).isEqualTo("HIT");
    }

    @Test
    @DisplayName("缺少 entry 或 exit K 线时不编造 outcome")
    void evaluate_shouldReturnEmptyWhenEntryOrExitIsMissing() {
        LocalDateTime signalTs = LocalDateTime.of(2026, 6, 20, 12, 0);

        assertThat(calculator.evaluate(
                "BUY",
                signalTs,
                2,
                List.of(kline(signalTs, "100.00", "100.00", "100.00", "100.00")),
                8.0
        )).isEmpty();
    }

    @Test
    void openBasedOutcomeExcludesTheExitBarAndRejectsMissingPathMinutes() {
        LocalDateTime entry = LocalDateTime.of(2026, 11, 11, 12, 1);
        List<KlineData> path = List.of(
                kline(entry, "100", "101", "99", "110"),
                kline(entry.plusMinutes(1), "110", "112", "98", "111"),
                kline(entry.plusMinutes(2), "120", "200", "1", "130"));
        var outcome = calculator.evaluateFromOpen("BUY", entry, 2, path, 8).orElseThrow();
        assertThat(outcome.entryPrice()).isEqualByComparingTo("100");
        assertThat(outcome.exitPrice()).isEqualByComparingTo("120");
        assertThat(outcome.returnBps()).isEqualByComparingTo("2000");
        assertThat(outcome.maxAdverseExcursionBps()).isEqualByComparingTo("200");
        assertThat(calculator.evaluateFromOpen("BUY", entry, 2, List.of(path.get(0), path.get(2)), 8)).isEmpty();
    }

    private KlineData kline(LocalDateTime openTime, String open, String high, String low, String close) {
        return KlineData.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .openTime(openTime)
                .closeTime(openTime.plusSeconds(59))
                .open(new BigDecimal(open))
                .high(new BigDecimal(high))
                .low(new BigDecimal(low))
                .close(new BigDecimal(close))
                .volume(BigDecimal.ONE)
                .quoteVolume(BigDecimal.TEN)
                .trades(1)
                .build();
    }
}
