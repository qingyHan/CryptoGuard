package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BacktestMetricsCalculatorTest {

    @Test
    void profitFactorWithoutLossesMustBeUndefinedRatherThanZero() {
        BacktestResult result = resultWithTrades(List.of(
                Trade.builder().type("SELL").profit(new BigDecimal("120")).build()));

        BacktestMetricsCalculator.apply(
                result,
                new BigDecimal("10000"),
                new BigDecimal("10120"),
                BigDecimal.ZERO,
                BigDecimal.ZERO);

        assertThat(result.getProfitFactor()).isNull();
    }

    @Test
    void profitFactorWithProfitAndLossMustUseGrossAmounts() {
        BacktestResult result = resultWithTrades(List.of(
                Trade.builder().type("SELL").profit(new BigDecimal("300")).build(),
                Trade.builder().type("SELL").profit(new BigDecimal("-100")).build()));

        BacktestMetricsCalculator.apply(
                result,
                new BigDecimal("10000"),
                new BigDecimal("10200"),
                BigDecimal.ZERO,
                BigDecimal.ZERO);

        assertThat(result.getProfitFactor()).isEqualTo(3.0);
    }

    @Test
    void returnUsesTheGivenInitialCashEvenWhenTheEquityCurveIsEmpty() {
        BacktestResult result = BacktestResult.builder().trades(List.of()).equityCurve(new java.util.ArrayList<>()).build();

        BacktestMetricsCalculator.apply(
                result, new BigDecimal("50000"), new BigDecimal("50000"), BigDecimal.ZERO, BigDecimal.ZERO);

        assertThat(result.getTotalReturn()).isEqualTo(0.0);
        assertThat(result.getFinalCapital()).isEqualTo(50_000.0);
    }

    @Test
    void lessThanADayIsNotAnnualizedInsteadOfOverflowingToInfinity() {
        // 真实栈：模拟盘持仓 1 分钟、收益 +0.79% 时年化为 Infinity，Jackson 写出非法 JSON 记号
        BacktestResult result = BacktestResult.builder()
                .trades(List.of())
                .equityCurve(new java.util.ArrayList<>(List.of(
                        EquityPoint.builder().timestamp(0L).equity(new BigDecimal("50000")).build(),
                        EquityPoint.builder().timestamp(60_000L).equity(new BigDecimal("50393.82")).build())))
                .maxDrawdown(1.0)
                .build();

        BacktestMetricsCalculator.apply(
                result, new BigDecimal("50000"), new BigDecimal("50393.82"), BigDecimal.ZERO, BigDecimal.ZERO);

        assertThat(result.getAnnualizedReturn()).isNull();
        assertThat(result.getCalmarRatio()).isNull();
        assertThat(result.getTotalReturn()).isCloseTo(0.787640, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    void aMonthIsAnnualizedToAFiniteFigure() {
        long day = 86_400_000L;
        BacktestResult result = BacktestResult.builder()
                .trades(List.of())
                .equityCurve(new java.util.ArrayList<>(List.of(
                        EquityPoint.builder().timestamp(0L).equity(new BigDecimal("10000")).build(),
                        EquityPoint.builder().timestamp(30 * day).equity(new BigDecimal("10100")).build())))
                .build();

        BacktestMetricsCalculator.apply(
                result, new BigDecimal("10000"), new BigDecimal("10100"), BigDecimal.ZERO, BigDecimal.ZERO);

        assertThat(result.getAnnualizedReturn()).isNotNull();
        assertThat(Double.isFinite(result.getAnnualizedReturn())).isTrue();
        assertThat(result.getAnnualizedReturn()).isGreaterThan(1.0);
    }

    @Test
    void returnIsMeasuredOnFinalEquityNotCash() {
        BacktestResult result = resultWithTrades(List.of());

        BacktestMetricsCalculator.apply(
                result, new BigDecimal("10000"), new BigDecimal("10500"), BigDecimal.ZERO, BigDecimal.ZERO);

        assertThat(result.getTotalReturn()).isEqualTo(5.0);
        assertThat(result.getFinalCapital()).isEqualTo(10_500.0);
    }

    private BacktestResult resultWithTrades(List<Trade> trades) {
        return BacktestResult.builder()
                .trades(trades)
                .equityCurve(List.of(
                        EquityPoint.builder().timestamp(1_000L).equity(new BigDecimal("10000")).build(),
                        EquityPoint.builder().timestamp(2_000L).equity(new BigDecimal("10100")).build()))
                .build();
    }
}
