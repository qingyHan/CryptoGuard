package com.crypto.api.openapi;

import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.AnalysisController;
import com.crypto.api.controller.AnalysisAdvancedController;
import com.crypto.api.controller.DqAnalysisController;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.DqAnalysisService;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelTrainingGovernanceService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
        classes = AnalysisOpenApiContractTest.TestApplication.class,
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
class AnalysisOpenApiContractTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final MockMvc mockMvc;

    @MockitoBean
    private AnalysisService analysisService;

    @MockitoBean
    private BacktestRunStore backtestRunStore;

    @MockitoBean
    private BacktestRunPersistenceService persistenceService;

    @MockitoBean
    private ClickHouseRepository clickHouseRepository;

    @MockitoBean
    private OnChainAnalyticsRepository onChainAnalyticsRepository;

    @MockitoBean
    private DqIncidentMonitorService dqIncidentMonitorService;

    @MockitoBean
    private ModelOutcomeRecommendationService modelOutcomeRecommendationService;

    @MockitoBean
    private ModelGateMonitorService modelGateMonitorService;

    @MockitoBean
    private com.crypto.api.config.ModelProperties modelProperties;

    @MockitoBean
    private ModelTrainingGovernanceService modelTrainingGovernanceService;

    @Autowired
    AnalysisOpenApiContractTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void analysisOpenApiShouldExposeUnversionedFacadeAndDropAllVersionedRoutes() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode paths = OBJECT_MAPPER.readTree(content).path("paths");

        for (String classicPath : List.of(
                "/api/analysis/trend/{symbol}",
                "/api/analysis/indicators/{symbol}",
                "/api/analysis/anomaly/{symbol}",
                "/api/analysis/levels/{symbol}",
                "/api/analysis/sentiment/{symbol}",
                "/api/analysis/report/{symbol}",
                "/api/analysis/overview",
                "/api/analysis/volatility/{symbol}",
                "/api/analysis/correlation")) {
            assertTrue(paths.has(classicPath), "missing classic analysis path: " + classicPath);
        }

        // 版本号已彻底移除：canonical（无版本）路径存在且未被弃用；旧 /api/v2 别名必须不复存在
        for (EndpointSpec spec : EndpointSpec.analysisCanonicalSpecs()) {
            assertTrue(paths.has(spec.targetPath()), "missing canonical path: " + spec.targetPath());
            assertFalse(paths.path(spec.targetPath()).path(spec.method()).path("deprecated").asBoolean(false),
                    "canonical path must not be deprecated: " + spec.targetPath());
            assertFalse(paths.has(spec.legacyPath()),
                    "versioned alias must be fully removed from spec: " + spec.legacyPath());
        }

        Path output = Path.of("target", "openapi-analysis-head.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, content, StandardCharsets.UTF_8);
    }

    private record EndpointSpec(String method, String legacyPath, String targetPath) {

        static List<EndpointSpec> analysisCanonicalSpecs() {
            return List.of(
                    get("/api/v2/analysis/factors", "/api/analysis/factors"),
                    get("/api/v2/analysis/backtest/runs/recent", "/api/analysis/backtest/runs/recent"),
                    get("/api/v2/analysis/attribution/{runId}", "/api/analysis/attribution/{runId}"),
                    get("/api/v2/analysis/anomaly", "/api/analysis/anomaly"),
                    get("/api/v2/analysis/quality-report", "/api/analysis/quality-report"),
                    get("/api/v2/analysis/drift", "/api/analysis/drift"),
                    get("/api/v2/analysis/model/signals", "/api/analysis/model/signals"),
                    get("/api/v2/analysis/model/drift", "/api/analysis/model/drift"),
                    get("/api/v2/analysis/model/outcomes", "/api/analysis/model/outcomes"),
                    get("/api/v2/analysis/model/scorecard", "/api/analysis/model/scorecard"),
                    get("/api/v2/analysis/model/gate", "/api/analysis/model/gate"),
                    get("/api/v2/analysis/model/governance", "/api/analysis/model/governance"),
                    post("/api/v2/analysis/model/registry/register", "/api/analysis/model/registry/register"),
                    post("/api/v2/analysis/model/registry/approve", "/api/analysis/model/registry/approve"),
                    post("/api/v2/analysis/model/registry/promote", "/api/analysis/model/registry/promote"),
                    post("/api/v2/analysis/model/registry/rollback", "/api/analysis/model/registry/rollback"),
                    get("/api/v2/analysis/model/training/runs", "/api/analysis/model/training/runs"),
                    post("/api/v2/analysis/model/training/runs", "/api/analysis/model/training/runs"),
                    get("/api/v2/analysis/model/training/shadow-comparisons",
                            "/api/analysis/model/training/shadow-comparisons"),
                    post("/api/v2/analysis/model/training/shadow-comparisons",
                            "/api/analysis/model/training/shadow-comparisons"),
                    get("/api/v2/analysis/timeframe/confluence", "/api/analysis/timeframe/confluence"),
                    get("/api/v2/analysis/risk/decision", "/api/analysis/risk/decision"),
                    get("/api/v2/analysis/onchain/exchange-flow", "/api/analysis/onchain/exchange-flow"),
                    get("/api/v2/analysis/dq/quarantine", "/api/analysis/dq/quarantine"));
        }

        private static EndpointSpec get(String legacyPath, String targetPath) {
            return new EndpointSpec("get", legacyPath, targetPath);
        }

        private static EndpointSpec post(String legacyPath, String targetPath) {
            return new EndpointSpec("post", legacyPath, targetPath);
        }
    }

    @SpringBootApplication(exclude = {
            SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
    @Import({
            AnalysisController.class,
            AnalysisAdvancedController.class,
            DqAnalysisController.class,
            DqAnalysisService.class,
            OpenApiConfig.class,
            DeprecatedApiRegistry.class
    })
    static class TestApplication {

        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }
    }
}
