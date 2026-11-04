package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FR-12：策略参数越界或无法解析时明确拒绝并指明参数，不再悄悄换成默认值
 * （此前前端只能自己先拦，并写明「后端会静默改用默认值」）。
 */
@DisplayName("策略参数校验（FR-12）")
class StrategyParamValidationTest {

    private static final TradingStrategyRegistry REGISTRY = StrategyLatestSignalParityTest.registry();

    private static BacktestParams with(String strategy, Map<String, Object> strategyParams) {
        BacktestParams params = StrategyLatestSignalParityTest.params(strategy);
        params.setStrategyParams(strategyParams);
        return params;
    }

    @ParameterizedTest
    @CsvSource({
            "MACD, fastPeriod, 1",
            "MACD, fastPeriod, 101",
            "MACD, slowPeriod, 201",
            "MACD, signalPeriod, 0",
            "RSI, rsiPeriod, 1",
            "RSI, oversoldThreshold, -1",
            "RSI, overboughtThreshold, 101",
            "BOLLINGER, bollingerPeriod, 201",
            "BOLLINGER, stdDevMultiplier, 0.05",
            "KDJ, kdjPeriod, 1",
            "KDJ, overboughtThreshold, 100.5",
            "MACD, fastPeriod, abc",
            "BOLLINGER, stdDevMultiplier, NaN",
    })
    @DisplayName("越界或无法解析的参数被拒绝，原因里有参数名")
    void outOfRangeOrUnparseableParametersAreRejected(String strategy, String key, String value) {
        assertThatThrownBy(() -> REGISTRY.resolve(strategy).validateParams(with(strategy, Map.of(key, value))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(key);
    }

    @Test
    @DisplayName("MACD 慢线不大于快线时拒绝（下限随快线变化）")
    void macdSlowMustExceedFast() {
        assertThatThrownBy(() -> REGISTRY.resolve("MACD")
                .validateParams(with("MACD", Map.of("fastPeriod", 30, "slowPeriod", 30))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("slowPeriod");
    }

    @ParameterizedTest
    @CsvSource({"RSI, 70, 30", "RSI, 50, 50", "KDJ, 80, 20"})
    @DisplayName("超卖线不低于超买线时拒绝，不再悄悄换回默认阈值")
    void oversoldMustBeBelowOverbought(String strategy, double oversold, double overbought) {
        assertThatThrownBy(() -> REGISTRY.resolve(strategy).validateParams(with(strategy,
                Map.of("oversoldThreshold", oversold, "overboughtThreshold", overbought))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("oversoldThreshold");
    }

    @Test
    @DisplayName("边界值与别名照常接受；缺省的参数用默认值（缺省不是错误）")
    void boundariesAliasesAndOmissionsAreAccepted() {
        assertThatCode(() -> REGISTRY.resolve("MACD")
                .validateParams(with("MACD", Map.of("fast", 2, "slow", 200, "signal", 100))))
                .doesNotThrowAnyException();
        assertThatCode(() -> REGISTRY.resolve("RSI")
                .validateParams(with("RSI", Map.of("oversold", 0.0, "overbought", 100.0, "period", "14"))))
                .doesNotThrowAnyException();
        assertThatCode(() -> REGISTRY.resolve("BOLLINGER").validateParams(with("BOLLINGER", Map.of())))
                .doesNotThrowAnyException();
        assertThat(REGISTRY.resolve("MACD").requiredBars(with("MACD", Map.of()))).isEqualTo(35);
    }

    @Test
    @DisplayName("运行回测时同样拒绝，不跑出一个用默认参数的结果")
    void runRejectsTheSameParameters() {
        assertThatThrownBy(() -> REGISTRY.resolve("RSI").run(StrategyLatestSignalParityTest.series(200),
                with("RSI", Map.of("rsiPeriod", 500))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rsiPeriod");
    }
}
