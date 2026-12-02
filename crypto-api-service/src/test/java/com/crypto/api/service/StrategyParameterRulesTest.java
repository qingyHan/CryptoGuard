package com.crypto.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FR-10 / FR-39：策略参数按类型校验，与引擎读取同一套键与范围；引擎不执行的类型在校验时拒绝。
 * FR-09：每项问题带字段、代码与原因。
 */
@DisplayName("策略参数规则（FR-10 / FR-39 / FR-09）")
class StrategyParameterRulesTest {

    @Test
    void sharedParameterCasesFixBackendValidationAndTheValuesReadByTheEngine() throws Exception {
        var mapper = new ObjectMapper();
        var fixture = mapper.readTree(Files.readString(Path.of("..", "tests", "fixtures", "strategy-parameter-cases.json")));
        assertThat(fixture.get("contractVersion").asText()).isEqualTo("strategy-parameters-v1");
        for (var row : fixture.get("cases")) {
            Map<String, Object> parameters = mapper.convertValue(row.get("parameters"), new TypeReference<>() { });
            var actual = StrategyParameterRules.check(row.get("type").asText(), parameters);
            List<String> expected = new ArrayList<>();
            for (var problem : row.get("errors")) {
                expected.add(problem.get("field").asText() + ":" + problem.get("code").asText());
            }
            assertThat(codes(actual)).as(row.get("id").asText()).containsExactlyElementsOf(expected);
            var values = StrategyParameterRules.values(row.get("type").asText(), parameters);
            assertThat(values.isPresent()).isEqualTo(expected.isEmpty());
            if (values.isPresent()) {
                for (var entry : parameters.entrySet()) {
                    assertThat(values.get().decimal(entry.getKey()))
                            .isEqualTo(new BigDecimal(entry.getValue().toString()).doubleValue());
                }
            }
        }
    }

    private static List<String> codes(List<StrategyParameterRules.Problem> problems) {
        return problems.stream().map(problem -> problem.field() + ":" + problem.code()).toList();
    }

    @Test
    @DisplayName("每种在用类型的边界值通过")
    void boundariesPass() {
        assertThat(StrategyParameterRules.check("PRICE_SPIKE", Map.of("threshold", 0.1, "timeWindow", 1))).isEmpty();
        assertThat(StrategyParameterRules.check("PRICE_DROP", Map.of("threshold", 50, "timeWindow", 1440))).isEmpty();
        assertThat(StrategyParameterRules.check("VOLUME_ANOMALY", Map.of("multiplier", 1, "baseWindow", 168))).isEmpty();
        assertThat(StrategyParameterRules.check("VOLUME_ALERT", Map.of("multiplier", 10, "baseWindow", 1))).isEmpty();
        assertThat(StrategyParameterRules.check("WHALE_TRADE", Map.of("minAmount", 10_000))).isEmpty();
        assertThat(StrategyParameterRules.check("WHALE_ALERT", Map.of("minAmount", "10000000"))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "PRICE_SPIKE, threshold, 0.05, OUT_OF_RANGE",
            "PRICE_SPIKE, threshold, 50.1, OUT_OF_RANGE",
            "PRICE_DROP, timeWindow, 0, OUT_OF_RANGE",
            "PRICE_DROP, timeWindow, 1441, OUT_OF_RANGE",
            "PRICE_DROP, timeWindow, 2.5, NOT_INTEGER",
            "VOLUME_ANOMALY, multiplier, 0.9, OUT_OF_RANGE",
            "VOLUME_ANOMALY, baseWindow, 169, OUT_OF_RANGE",
            "WHALE_TRADE, minAmount, 9999, OUT_OF_RANGE",
            "WHALE_TRADE, minAmount, lots, NOT_A_NUMBER",
    })
    @DisplayName("越界、非整数与非数字逐项给出字段与代码")
    void outOfRangeValuesAreNamed(String type, String key, String value, String code) {
        Map<String, Object> parameters = new HashMap<>(defaults(type));
        parameters.put(key, value);

        assertThat(codes(StrategyParameterRules.check(type, parameters)))
                .containsExactly("parameters." + key + ":" + code);
        assertThat(StrategyParameterRules.values(type, parameters)).as("引擎不执行不合规则的配置").isEmpty();
    }

    @Test
    @DisplayName("缺参数为 REQUIRED，多个问题全部列出；参数为空同样逐项列出")
    void missingParametersAreAllListed() {
        assertThat(codes(StrategyParameterRules.check("PRICE_SPIKE", Map.of())))
                .containsExactlyInAnyOrder("parameters.threshold:REQUIRED", "parameters.timeWindow:REQUIRED");
        assertThat(codes(StrategyParameterRules.check("WHALE_TRADE", null)))
                .containsExactly("parameters.minAmount:REQUIRED");
    }

    @Test
    @DisplayName("引擎读到的就是校验过的值，没有默认值")
    void theEngineReadsTheCheckedValues() {
        StrategyParameterRules.Values values = StrategyParameterRules
                .values("PRICE_DROP", Map.of("threshold", "2.5", "timeWindow", 15)).orElseThrow();
        assertThat(values.decimal("threshold")).isEqualTo(2.5);
        assertThat(values.whole("timeWindow")).isEqualTo(15);
    }

    @ParameterizedTest
    @CsvSource({"PRICE_ALERT", "VOLATILITY_ALERT"})
    @DisplayName("引擎不执行的类型在校验时拒绝（此前接受、保存后永不触发）")
    void typesTheEngineDoesNotRunAreRefused(String type) {
        assertThat(codes(StrategyParameterRules.check(type, Map.of("x", 1))))
                .containsExactly("strategyType:UNSUPPORTED_TYPE");
        assertThat(StrategyParameterRules.executes(type)).isFalse();
    }

    @Test
    @DisplayName("未知类型为 INVALID_TYPE；原因写给人看")
    void unknownTypeIsInvalid() {
        List<StrategyParameterRules.Problem> problems = StrategyParameterRules.check("MOON", Map.of());
        assertThat(codes(problems)).containsExactly("strategyType:INVALID_TYPE");
        assertThat(problems.get(0).message()).contains("MOON");
    }

    private static Map<String, Object> defaults(String type) {
        return switch (type) {
            case "PRICE_SPIKE", "PRICE_DROP" -> Map.of("threshold", 5, "timeWindow", 60);
            case "VOLUME_ANOMALY" -> Map.of("multiplier", 3, "baseWindow", 24);
            default -> Map.of("minAmount", 100_000);
        };
    }
}
