package com.crypto.api.openapi;

import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.PaperTradingController;
import com.crypto.api.service.PaperTradingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
        classes = PaperTradingOpenApiContractTest.TestApplication.class,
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
class PaperTradingOpenApiContractTest {

    private final MockMvc mockMvc;

    @MockitoBean
    private PaperTradingService paperTradingService;

    @Autowired
    PaperTradingOpenApiContractTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void paperTradingOpenApiShouldExposeOnlyCanonicalSimulationRoutes() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts'].post").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}/bars'].post").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}/feed/realtime'].post").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}/performance'].get").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}/trades'].get").exists())
                // FR-17：账户列表、停止、软删除
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts'].get").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}/stop'].post").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}'].delete").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingAccountSummary.properties.status").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingBarRequest.required")
                        .value(hasItems("timestamp", "close")))
                .andExpect(jsonPath("$.components.schemas.PaperTradingRealtimeFeedRequest").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingSnapshot.properties.feedMode").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingSnapshot.properties.lastBarTimestamp").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingSnapshot.properties.signalSource").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingSnapshot.properties.signal").exists())
                .andExpect(jsonPath("$.components.schemas.PaperTradingSnapshot.properties.dataFreshnessMs").exists())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts'].post.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/paper-trading/accounts/{accountId}'].get.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v1/paper-trading/accounts']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v2/paper-trading/accounts']").doesNotExist())
                .andReturn();

        Path output = Path.of("target", "openapi-paper-trading-head.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, result.getResponse().getContentAsString(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    @SpringBootApplication(exclude = {
            SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
    @Import({
            PaperTradingController.class,
            OpenApiConfig.class,
            DeprecatedApiRegistry.class
    })
    static class TestApplication {

        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }
    }
}
