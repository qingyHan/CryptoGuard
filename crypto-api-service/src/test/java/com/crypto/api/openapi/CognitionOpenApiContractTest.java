package com.crypto.api.openapi;

import com.crypto.api.cognition.outbound.CognitionPyClient;
import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.CognitionController;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.CognitionKpiQueryService;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.service.KpiEventService;
import com.crypto.api.service.UserDashboardService;
import com.crypto.api.service.kpi.AgentExperienceKpiQuery;
import com.crypto.api.service.kpi.DecisionQualityKpiQuery;
import com.crypto.api.service.kpi.FeedbackKpiQuery;
import com.crypto.api.service.kpi.PaperTradingKpiQuery;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.CepRuleDryRunService;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.ops.FlinkScalingAdvisor;
import com.crypto.cognition.ops.OpsCopilotService;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.report.MonthlyReviewService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.cognition.sandbox.ReplayShareService;
import com.crypto.cognition.why.WhyEngineService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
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
        classes = CognitionOpenApiContractTest.TestApplication.class,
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
@SuppressWarnings("deprecation") // This contract intentionally loads Java fallback route beans.
class CognitionOpenApiContractTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final MockMvc mockMvc;

    @MockitoBean
    private WhyEngineService whyEngineService;

    @MockitoBean
    private AlertService alertService;

    @MockitoBean
    private AlertRecordMapper alertRecordMapper;

    @MockitoBean
    private FeedbackLogger feedbackLogger;

    @MockitoBean
    private KpiEventService kpiEventService;

    @MockitoBean
    @Qualifier("clickHouseJdbcTemplate")
    private JdbcTemplate clickHouseJdbcTemplate;

    @MockitoBean
    private CognitionPyClient cognitionPyClient;

    @MockitoBean
    private CepRuleCompiler cepRuleCompiler;

    @MockitoBean
    private CepRuleDryRunService cepRuleDryRunService;

    @MockitoBean
    private CounterfactualReplayService counterfactualReplayService;

    @MockitoBean
    private ReplayShareService replayShareService;

    @MockitoBean
    private OpsCopilotService opsCopilotService;

    @MockitoBean
    private UserDashboardService userDashboardService;

    @MockitoBean
    private FlinkScalingAdvisor flinkScalingAdvisor;

    @MockitoBean
    private MonthlyReviewService monthlyReviewService;

    @MockitoBean
    private CognitionSidecarOutcomeRecorder cognitionSidecarOutcomeRecorder;

    @Autowired
    CognitionOpenApiContractTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void cognitionOpenApiShouldExposeUnversionedFacadeAndRetireLegacyV2Routes() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode paths = OBJECT_MAPPER.readTree(content).path("paths");

        for (EndpointSpec spec : EndpointSpec.cognitionFacadeSpecs()) {
            assertTrue(paths.has(spec.targetPath()), "missing target path: " + spec.targetPath());
            assertFalse(paths.path(spec.targetPath()).path(spec.method()).path("deprecated").asBoolean(false),
                    "target path must not be deprecated: " + spec.targetPath());
            assertFalse(paths.has(spec.legacyPath()), "legacy path must be retired: " + spec.legacyPath());
        }

        Path output = Path.of("target", "openapi-cognition-head.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, content, StandardCharsets.UTF_8);
    }

    private record EndpointSpec(String method, String legacyPath, String targetPath) {

        static List<EndpointSpec> cognitionFacadeSpecs() {
            return List.of(
                    get("/api/v2/cognition/why/{alertId}", "/api/cognition/why/{alertId}"),
                    post("/api/v2/cognition/feedback", "/api/cognition/feedback"),
                    get("/api/v2/cognition/kpi", "/api/cognition/kpi"),
                    post("/api/v2/cognition/kpi/event", "/api/cognition/kpi/event"),
                    post("/api/v2/cognition/chat", "/api/cognition/chat"),
                    get("/api/v2/cognition/chat/sessions", "/api/cognition/chat/sessions"),
                    get("/api/v2/cognition/chat/sessions/{sessionId}/messages",
                            "/api/cognition/chat/sessions/{sessionId}/messages"),
                    delete("/api/v2/cognition/chat/sessions/{sessionId}",
                            "/api/cognition/chat/sessions/{sessionId}"),
                    post("/api/v2/cognition/cep/compile", "/api/cognition/cep/compile"),
                    post("/api/v2/cognition/cep/dryrun", "/api/cognition/cep/dryrun"),
                    post("/api/v2/cognition/sandbox/replay", "/api/cognition/sandbox/replay"),
                    post("/api/v2/cognition/sandbox/share", "/api/cognition/sandbox/share"),
                    get("/api/v2/cognition/sandbox/gallery", "/api/cognition/sandbox/gallery"),
                    post("/api/v2/cognition/sandbox/gallery/{id}/like",
                            "/api/cognition/sandbox/gallery/{id}/like"),
                    post("/api/v2/cognition/diagnose", "/api/cognition/diagnose"),
                    post("/api/v2/cognition/ops/diagnose", "/api/cognition/ops/diagnose"),
                    post("/api/v2/cognition/scaling/suggestions", "/api/cognition/scaling/suggestions"),
                    post("/api/v2/cognition/dashboard/save", "/api/cognition/dashboard/save"),
                    get("/api/v2/cognition/dashboard/load/{id}", "/api/cognition/dashboard/load/{id}"),
                    post("/api/v2/cognition/dashboard/share", "/api/cognition/dashboard/share"),
                    get("/api/v2/cognition/dashboard/share/{shareCode}",
                            "/api/cognition/dashboard/share/{shareCode}"),
                    get("/api/v2/cognition/dashboard/gallery", "/api/cognition/dashboard/gallery"),
                    post("/api/v2/cognition/report/monthly", "/api/cognition/report/monthly"));
        }

        private static EndpointSpec get(String legacyPath, String targetPath) {
            return new EndpointSpec("get", legacyPath, targetPath);
        }

        private static EndpointSpec post(String legacyPath, String targetPath) {
            return new EndpointSpec("post", legacyPath, targetPath);
        }

        private static EndpointSpec delete(String legacyPath, String targetPath) {
            return new EndpointSpec("delete", legacyPath, targetPath);
        }
    }

    @SpringBootApplication(exclude = SecurityAutoConfiguration.class)
    @Import({
            CognitionController.class,
            CognitionKpiQueryService.class,
            FeedbackKpiQuery.class,
            AgentExperienceKpiQuery.class,
            DecisionQualityKpiQuery.class,
            PaperTradingKpiQuery.class,
            DqDiagnosisService.class,
            OpenApiConfig.class,
            DeprecatedApiRegistry.class
    })
    static class TestApplication {

        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }
    }
}
