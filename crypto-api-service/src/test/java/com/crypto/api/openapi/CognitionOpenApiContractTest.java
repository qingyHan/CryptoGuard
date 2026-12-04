package com.crypto.api.openapi;

import com.crypto.api.cognition.outbound.CognitionPyClient;
import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.CognitionController;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.CognitionKpiQueryService;
import com.crypto.api.service.CognitionStreamAdmissionGuard;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.service.KpiEventService;
import com.crypto.api.service.kpi.AgentExperienceKpiQuery;
import com.crypto.api.service.kpi.DecisionQualityKpiQuery;
import com.crypto.api.service.kpi.FeedbackKpiQuery;
import com.crypto.api.service.kpi.PaperTradingKpiQuery;
import com.crypto.api.service.support.PaperTradingPersistenceService;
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
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
    private PaperTradingPersistenceService paperTradingPersistenceService;

    @MockitoBean
    private CognitionPyClient cognitionPyClient;

    @MockitoBean
    private CognitionStreamAdmissionGuard cognitionStreamAdmissionGuard;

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
        JsonNode schemas = OBJECT_MAPPER.readTree(content).path("components").path("schemas");
        JsonNode whyProperties = schemas.path("WhyResponse").path("properties");
        assertTrue(whyProperties.has("collection_status"));
        assertFalse(whyProperties.has("execution_path"));
        assertFalse(whyProperties.has("degraded_reason"));

        JsonNode kpiResponses = paths.path("/api/cognition/kpi").path("get").path("responses");
        assertTrue(kpiResponses.path("200").path("content").path("*/*").path("schema")
                .path("$ref").asText().endsWith("/ApiResponseCognitionKpiResponse"));
        for (String code : List.of("400", "404", "500", "503", "504")) {
            assertTrue(kpiResponses.path(code).path("content").path("application/json").path("schema")
                    .path("$ref").asText().endsWith("/ApiResponseVoid"),
                    "KPI failure response must expose the standard error envelope: " + code);
        }

        JsonNode stream = paths.path("/api/cognition/chat/stream").path("post");
        assertTrue(stream.path("requestBody").path("content").has("application/json"),
                "stream endpoint must retain the ChatRequest JSON request contract");
        assertTrue(stream.path("responses").path("200").path("content").has("text/event-stream"),
                "stream endpoint must advertise text/event-stream");
        assertTrue(stream.path("responses").path("406").path("headers").has("Accept"),
                "stream negotiation errors must advertise the supported response type");
        JsonNode conflictHeaders = stream.path("responses").path("409").path("headers");
        assertTrue(conflictHeaders.has("X-Cognition-Error"),
                "stream conflict must advertise its stable error-reason header");
        assertTrue(conflictHeaders.has("Retry-After"),
                "active-turn conflicts must advertise the database-derived retry delay");
        assertTrue(stream.path("responses").has("429"),
                "stream endpoint must document per-user admission rejection");
        assertTrue(stream.path("responses").has("503"),
                "stream endpoint must document Sidecar transport failure");
        JsonNode chatRequestSchema = schemas.path("ChatRequest");
        assertTrue(chatRequestSchema.path("properties").has("requestId"),
                "ChatRequest must expose the idempotency requestId field");
        JsonNode requestIdSchema = chatRequestSchema.path("properties").path("requestId");
        assertTrue(requestIdSchema.path("minLength").asInt() == 8,
                "ChatRequest requestId minimum length must match Sidecar");
        assertTrue(requestIdSchema.path("maxLength").asInt() == 64,
                "ChatRequest requestId maximum length must match Sidecar");
        assertTrue(java.util.stream.StreamSupport.stream(
                        chatRequestSchema.path("required").spliterator(), false)
                        .anyMatch(node -> "requestId".equals(node.asText())),
                "ChatRequest must require requestId for every persisted turn");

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
                    post("/api/v2/cognition/chat/stream", "/api/cognition/chat/stream"),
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

    @SpringBootApplication(exclude = {
            SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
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
