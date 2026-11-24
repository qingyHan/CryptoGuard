package com.crypto.api.dto;

import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.service.StrategyParameterRules;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 审查 R-06（用户决定）：列表与详情带上参数问题，已启用但不合规的策略可以标为「参数不合规，未执行」。 */
class StrategyConfigViewTest {

    private static StrategyConfig strategy(String type, Map<String, Object> parameters) {
        StrategyConfig config = new StrategyConfig();
        config.setId(1L);
        config.setStrategyType(type);
        config.setParameters(parameters);
        config.setEnabled(true);
        return config;
    }

    @Test
    void aStrategyTheEngineWouldSkipCarriesItsProblems() {
        StrategyConfigView view = StrategyConfigView.from(strategy("PRICE_SPIKE", Map.of("threshold", 500, "timeWindow", 60)));

        assertThat(view.getParameterProblems())
                .extracting(StrategyParameterRules.Problem::field, StrategyParameterRules.Problem::code)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("parameters.threshold", "OUT_OF_RANGE"));
    }

    @Test
    void aCompliantStrategyHasNoProblems() {
        assertThat(StrategyConfigView.from(strategy("PRICE_SPIKE", Map.of("threshold", 5, "timeWindow", 60)))
                .getParameterProblems()).isEmpty();
    }

    @Test
    void aTypeTheEngineDoesNotRunIsAProblemToo() {
        assertThat(StrategyConfigView.from(strategy("VOLATILITY_ALERT", Map.of())).getParameterProblems()).isNotEmpty();
    }
}
