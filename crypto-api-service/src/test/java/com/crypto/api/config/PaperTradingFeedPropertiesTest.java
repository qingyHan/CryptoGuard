package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PaperTradingFeedPropertiesTest {
    private static final String MAX_BATCH = "crypto.paper-trading.feed.max-bars-per-batch";
    private static final String WINDOW = "crypto.paper-trading.feed.strategy-window-bars";

    @Test
    void actualApplicationYamlResolvesTheEnvironmentInputsAndBindsTheBudget() throws IOException {
        runner().withPropertyValues("PAPER_TRADING_FEED_MAX_BARS_PER_BATCH=7",
                "PAPER_TRADING_FEED_STRATEGY_WINDOW_BARS=47").run(context -> {
            assertThat(context).hasNotFailed();
            var bound = context.getBean(PaperTradingFeedProperties.class);
            assertThat(bound.getMaxBarsPerBatch()).isEqualTo(7);
            assertThat(bound.getStrategyWindowBars()).isEqualTo(47);
            assertThat(bound.isQueryBudgetValid()).isTrue();
        });
    }

    @ParameterizedTest
    @CsvSource({"0,500", "100,0", "600,500", "-1,1"})
    void invalidOrOversizedBudgetsFailDuringBinding(int batch, int window) throws IOException {
        runner().withPropertyValues("PAPER_TRADING_FEED_MAX_BARS_PER_BATCH=" + batch,
                "PAPER_TRADING_FEED_STRATEGY_WINDOW_BARS=" + window).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class);
        });
    }

    private ApplicationContextRunner runner() throws IOException {
        var yaml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml")).getFirst();
        // 只载入本测试的两个键，其他配置及凭据占位符不参与上下文创建。
        Map<String, Object> fields = Map.of(MAX_BATCH, yaml.getProperty(MAX_BATCH), WINDOW, yaml.getProperty(WINDOW));
        return new ApplicationContextRunner().withUserConfiguration(Binding.class)
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withInitializer(context -> context.getEnvironment().getPropertySources()
                        .addLast(new MapPropertySource("paper-feed-yaml", fields)));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(PaperTradingFeedProperties.class)
    static class Binding { }
}
