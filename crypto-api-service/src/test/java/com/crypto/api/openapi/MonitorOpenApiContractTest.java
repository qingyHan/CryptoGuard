package com.crypto.api.openapi;

import com.crypto.api.config.DeprecatedApiRegistry;
import com.crypto.api.config.OpenApiConfig;
import com.crypto.api.controller.DataFlowMonitorController;
import com.crypto.api.controller.MonitorController;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.DqAutonomyMonitorService;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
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
import org.springframework.data.redis.core.StringRedisTemplate;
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
        classes = MonitorOpenApiContractTest.TestApplication.class,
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
class MonitorOpenApiContractTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final MockMvc mockMvc;

    @MockitoBean
    private StringRedisTemplate redisTemplate;

    @MockitoBean
    private DataFlowMonitorService dataFlowMonitorService;

    @MockitoBean
    private ClickHouseRepository clickHouseRepository;

    @MockitoBean
    private LatencyMonitorService latencyMonitorService;

    @MockitoBean
    private ReleaseGateService releaseGateService;

    @MockitoBean
    private DqIncidentMonitorService dqIncidentMonitorService;

    @MockitoBean
    private DqAutonomyMonitorService dqAutonomyMonitorService;

    @MockitoBean
    private SourceHealthEvidenceService sourceHealthEvidenceService;

    @Autowired
    MonitorOpenApiContractTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void monitorOpenApiShouldExposeUnversionedFacadeAndRetireLegacyV2Routes() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode paths = OBJECT_MAPPER.readTree(content).path("paths");

        assertFalse(paths.has("/api/monitor/update"), "Generic monitor writes must not be exposed");

        for (EndpointSpec spec : EndpointSpec.monitorFacadeSpecs()) {
            assertTrue(paths.has(spec.targetPath()), "missing target path: " + spec.targetPath());
            assertFalse(paths.path(spec.targetPath()).path(spec.method()).path("deprecated").asBoolean(false),
                    "target path must not be deprecated: " + spec.targetPath());
            assertFalse(paths.has(spec.legacyPath()), "legacy path must be retired: " + spec.legacyPath());
        }

        for (String path : List.of("/api/monitor/dq/incident/ack", "/api/monitor/dq/remediation/manual",
                "/api/monitor/dq/remediation/manual/release")) {
            assertTrue(paths.path(path).path("post").path("requestBody").path("required").asBoolean(),
                    "审计原因必填的写操作必须声明请求体必填: " + path);
        }

        Path output = Path.of("target", "openapi-monitor-head.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, content, StandardCharsets.UTF_8);
    }

    private record EndpointSpec(String method, String legacyPath, String targetPath) {

        static List<EndpointSpec> monitorFacadeSpecs() {
            return List.of(
                    get("/api/v2/monitor/latency", "/api/monitor/latency"),
                    get("/api/v2/monitor/freshness", "/api/monitor/freshness"),
                    get("/api/v2/monitor/dq", "/api/monitor/dq"),
                    get("/api/v2/monitor/dq/trend", "/api/monitor/dq/trend"),
                    get("/api/v2/monitor/dq/suspect", "/api/monitor/dq/suspect"),
                    get("/api/v2/monitor/dq/incident", "/api/monitor/dq/incident"),
                    get("/api/v2/monitor/dq/remediation", "/api/monitor/dq/remediation"),
                    get("/api/v2/monitor/dq/autonomy", "/api/monitor/dq/autonomy"),
                    get("/api/v2/monitor/dq/remediation/history", "/api/monitor/dq/remediation/history"),
                    get("/api/v2/monitor/dq/remediation/manual", "/api/monitor/dq/remediation/manual"),
                    get("/api/v2/monitor/dq/remediation/manual/history", "/api/monitor/dq/remediation/manual/history"),
                    post("/api/v2/monitor/dq/remediation/manual", "/api/monitor/dq/remediation/manual"),
                    post("/api/v2/monitor/dq/remediation/manual/release", "/api/monitor/dq/remediation/manual/release"),
                    get("/api/v2/monitor/dq/incident/ack", "/api/monitor/dq/incident/ack"),
                    get("/api/v2/monitor/dq/incident/ack/history", "/api/monitor/dq/incident/ack/history"),
                    get("/api/v2/monitor/dq/incident/lifecycle/history", "/api/monitor/dq/incident/lifecycle/history"),
                    post("/api/v2/monitor/dq/incident/ack", "/api/monitor/dq/incident/ack"),
                    get("/api/v2/monitor/pipeline", "/api/monitor/pipeline"),
                    get("/api/v2/monitor/scheduler", "/api/monitor/scheduler"),
                    get("/api/v2/monitor/release-gate", "/api/monitor/release-gate"),
                    get("/api/v2/monitor/sources", "/api/monitor/sources"),
                    get("/api/v2/monitor/sources/trend", "/api/monitor/sources/trend"));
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
            MonitorController.class,
            DataFlowMonitorController.class,
            OpenApiConfig.class,
            DeprecatedApiRegistry.class
    })
    static class TestApplication {

        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }
    }
}
