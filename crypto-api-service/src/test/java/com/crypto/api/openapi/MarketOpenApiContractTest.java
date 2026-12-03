package com.crypto.api.openapi;

import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.MarketDataController;
import com.crypto.api.controller.FundingRateController;
import com.crypto.api.controller.MarketRealtimeController;
import com.crypto.api.service.MarketDataService;
import com.crypto.api.service.FundingRateHistoryService;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
        classes = MarketOpenApiContractTest.TestApplication.class,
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
class MarketOpenApiContractTest {

    private final MockMvc mockMvc;

    @MockitoBean
    private MarketDataService marketDataService;

    @MockitoBean
    private FundingRateHistoryService fundingRateHistoryService;

    @Autowired
    MarketOpenApiContractTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void marketOpenApiShouldExposeUnversionedFacadeAndDropAllVersionedRoutes() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/market/price'].get").exists())
                .andExpect(jsonPath("$.paths['/api/market/kline'].get").exists())
                .andExpect(jsonPath("$.paths['/api/market/list'].get").exists())
                .andExpect(jsonPath("$.paths['/api/market/spread'].get").exists())
                .andExpect(jsonPath("$.paths['/api/market/overview'].get").exists())
                .andExpect(jsonPath("$.paths['/api/market/funding-rates/{symbol}'].get").exists())
                // canonical（无版本）路径不得被弃用
                .andExpect(jsonPath("$.paths['/api/market/price'].get.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/market/kline'].get.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/market/list'].get.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/market/spread'].get.deprecated").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/market/overview'].get.deprecated").doesNotExist())
                // 版本号已彻底移除：任何 /api/v2/market/* 别名都不应再出现在 OpenAPI 规格里
                .andExpect(jsonPath("$.paths['/api/v2/market/price']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v2/market/kline']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v2/market/list']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v2/market/overview']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v2/market/spread']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/market/mappings']").doesNotExist())
                .andReturn();

        Path output = Path.of("target", "openapi-market-head.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, result.getResponse().getContentAsString(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    @SpringBootApplication(exclude = {
            SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
    @Import({
            MarketRealtimeController.class,
            MarketDataController.class,
            FundingRateController.class,
            OpenApiConfig.class,
            DeprecatedApiRegistry.class
    })
    static class TestApplication {

        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }
    }
}
