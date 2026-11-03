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
