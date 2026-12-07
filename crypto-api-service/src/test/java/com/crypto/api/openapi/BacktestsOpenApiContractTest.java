package com.crypto.api.openapi;

import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.BacktestController;
import com.crypto.api.controller.BacktestRunController;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import com.crypto.api.service.support.BacktestDataService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
        classes = BacktestsOpenApiContractTest.TestApplication.class,
        properties = {
                "springdoc.swagger-ui.enabled=false",
                "springdoc.api-docs.enabled=true",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                        + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                        + "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration,"
                        + "org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration,"
                        + "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration,"
                        + "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration,"
                        + "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration,"
                        + "com.alibaba.druid.spring.boot4.autoconfigure.DruidDataSourceAutoConfigure"
        })
@AutoConfigureMockMvc
class BacktestsOpenApiContractTest {

    private final MockMvc mockMvc;

    @MockitoBean
    private BacktestDataService backtestDataService;

    @MockitoBean
    private BacktestRunStore backtestRunStore;

    @MockitoBean
    private BacktestRunPersistenceService persistenceService;

    @MockitoBean
    private TradingStrategyRegistry strategyRegistry;

    @MockitoBean
    private PaperTradingService paperTradingService;

    @MockitoBean
    private ClickHouseRepository clickHouseRepository;

    @MockitoBean
    private com.crypto.api.service.backtest.BacktestJobService backtestJobService;

    @Autowired
    BacktestsOpenApiContractTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void backtestsOpenApiShouldExposeOnlyCanonicalRoutesWithNoLegacyOrDeprecation() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                // canonical（复数）路径存在
                .andExpect(jsonPath("$.paths['/api/backtests/runs'].post").exists())
                .andExpect(jsonPath("$.components.schemas.BacktestParams.properties.slippageBps.minimum").value(0))
                .andExpect(jsonPath("$.components.schemas.BacktestParams.properties.slippageBps.maximum").value(9999))
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}/trades'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}/equity'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}/paper-trading-account'].post").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingSnapshot.properties.sourceBacktestRunId").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingSnapshot.properties.sourceDataVersion").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/strategies'].get").exists())
                // FR-13：回测任务
                .andExpect(jsonPath("$.paths['/api/backtests/jobs'].post").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/jobs/{jobId}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/backtests/jobs/{jobId}'].delete").exists())
                .andExpect(jsonPath("$.components.schemas.BacktestJobView.properties.phase").exists())
                // canonical 不被弃用
                .andExpect(jsonPath("$.paths['/api/backtests/runs'].post.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/backtests/runs/{runId}'].get.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/backtests/strategies'].get.deprecated").doesNotExist())
                // 旧单数 /api/backtest/* 便捷端点已彻底移除，不应出现在规格里
                .andExpect(jsonPath("$.paths['/api/backtest/macd']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/backtest/rsi']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/backtest/strategies']").doesNotExist())
                .andReturn();

        Path output = Path.of("target", "openapi-backtests-head.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, result.getResponse().getContentAsString(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    @SpringBootApplication(exclude = {
            SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
    @Import({
            BacktestController.class,
            BacktestRunController.class,
            com.crypto.api.controller.BacktestJobController.class,
            com.crypto.api.service.backtest.BacktestRunExecutor.class,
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
