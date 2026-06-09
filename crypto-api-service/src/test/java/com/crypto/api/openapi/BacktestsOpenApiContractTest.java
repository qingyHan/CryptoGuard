package com.crypto.api.openapi;

import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.BacktestController;
import com.crypto.api.controller.BacktestRunController;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.BacktestService;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import com.crypto.api.service.support.BacktestDataService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
        classes = BacktestsOpenApiContractTest.TestApplication.class,
        properties = {
                "springdoc.swagger-ui.enabled=false",
                "springdoc.api-docs.enabled=true",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration,"
                        + "org.springframework.boot.actuate.autoconfigure.security.servlet.ManagementWebSecurityAutoConfiguration,"
                        + "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration,"
                        + "com.alibaba.druid.spring.boot3.autoconfigure.DruidDataSourceAutoConfigure"
        })
@AutoConfigureMockMvc
class BacktestsOpenApiContractTest {

    private final MockMvc mockMvc;

    @MockitoBean
    private BacktestService backtestService;

    @MockitoBean
    private BacktestDataService backtestDataService;

    @MockitoBean
    private BacktestRunStore backtestRunStore;

    @MockitoBean
    private BacktestRunPersistenceService persistenceService;

    @MockitoBean
    private TradingStrategyRegistry strategyRegistry;

    @MockitoBean
    private ClickHouseRepository clickHouseRepository;

    @Autowired
    BacktestsOpenApiContractTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void backtestsOpenApiShouldExposeUnversionedFacadeAndDeprecateLegacyRoutes() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/backtests/runs'].post").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}/trades'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}/equity'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/strategies'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/runs'].post.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}'].get.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/backtests/strategies'].get.deprecated").doesNotExist())
                .andReturn();

        for (EndpointSpec spec : EndpointSpec.backtestsSpecs()) {
            String operation = "$.paths['" + spec.legacyPath() + "']." + spec.method();
            mockMvc.perform(get("/v3/api-docs"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath(operation + ".deprecated").value(true))
                    .andExpect(jsonPath(operation + "['x-successor-path']").value(spec.targetPath()));
        }

        Path output = Path.of("target", "openapi-backtests-head.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, result.getResponse().getContentAsString(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    private record EndpointSpec(String method, String legacyPath, String targetPath) {

        static List<EndpointSpec> backtestsSpecs() {
            return List.of(
                    post("/api/v2/backtests/runs", "/api/backtests/runs"),
                    getSpec("/api/v2/backtests/runs/{runId}", "/api/backtests/runs/{runId}"),
                    getSpec("/api/v2/backtests/runs/{runId}/trades", "/api/backtests/runs/{runId}/trades"),
                    getSpec("/api/v2/backtests/runs/{runId}/equity", "/api/backtests/runs/{runId}/equity"),
                    post("/api/backtest/macd", "/api/backtests/runs"),
                    post("/api/backtest/rsi", "/api/backtests/runs"),
                    getSpec("/api/backtest/strategies", "/api/backtests/strategies"));
        }

        private static EndpointSpec getSpec(String legacyPath, String targetPath) {
            return new EndpointSpec("get", legacyPath, targetPath);
        }

        private static EndpointSpec post(String legacyPath, String targetPath) {
            return new EndpointSpec("post", legacyPath, targetPath);
        }
    }

    @SpringBootApplication(exclude = SecurityAutoConfiguration.class)
    @Import({
            BacktestController.class,
            BacktestRunController.class,
            OpenApiConfig.class,
            DeprecatedApiRegistry.class
    })
    static class TestApplication {

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }
    }
}
