package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.FlinkMonitorService;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.KafkaConsumerLagService;
import com.crypto.api.service.KafkaTopicMonitorService;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import com.crypto.common.constants.KafkaTopics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = DataFlowMonitorController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class, DataFlowMonitorService.class })
class DataFlowMonitorControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StorageStatsRepository storageStatsRepository;

    @MockitoBean
    private FlinkMonitorService flinkMonitorService;

    @MockitoBean
    private KafkaConsumerLagService kafkaConsumerLagService;

    @MockitoBean
    private KafkaTopicMonitorService kafkaTopicMonitorService;

    @MockitoBean
    private SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService;

    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @MockitoBean
    private StringRedisTemplate redisTemplate;

    private ValueOperations<String, String> valueOperations;

    @BeforeEach
    void setUp() throws Exception {
        valueOperations = mockValueOperations();
        doReturn(valueOperations).when(redisTemplate).opsForValue();
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    void monitorUpdateShouldRequireAuthentication() throws Exception {
        mockMvc.perform(post("/api/monitor/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "component":"kafka",
                                  "metrics":{"status":"RUNNING"}
                                }
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void monitorUpdateShouldRejectRegularUser() throws Exception {
        mockMvc.perform(post("/api/monitor/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "component":"kafka",
                                  "metrics":{"status":"RUNNING"}
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void monitorUpdateShouldAllowAdminToPersistMetrics() throws Exception {
        mockMvc.perform(post("/api/monitor/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "component":"kafka",
                                  "metrics":{"status":"RUNNING"}
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("监控统计信息更新成功"));

        verify(valueOperations).set("monitor:kafka:status", "RUNNING", 5L, TimeUnit.MINUTES);
    }

    private static ValueOperations<String, String> mockValueOperations() {
        return mock();
    }

    // ─── N-11：组件内部监控只给 ADMIN / OPS ────────────────────────────────────

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "/api/monitor/kafka/stats", "/api/monitor/flink/jobs", "/api/monitor/clickhouse/stats",
            "/api/monitor/redis/stats", "/api/monitor/scheduler/stats"})
    @WithMockUser
    void componentInternalsAreForbiddenToRegularUsers(String path) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path))
                .andExpect(status().isForbidden());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"OPS", "ADMIN"})
    void componentInternalsAreOpenToOperators(String role) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/monitor/scheduler/stats")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .user("ops").roles(role)))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser
    void overviewStaysReadableForRegularUsers() throws Exception {
        // 运行总览普通用户在用（前端 monitor/overview），不在收紧范围
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/monitor/overview"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "OPS")
    void kafkaStatsSerializeObservedZeroAndOmitUnobservedTopicMetrics() throws Exception {
        String rawTopic = KafkaTopics.CRYPTO_TRADES;
        String missingTopic = KafkaTopics.CRYPTO_TRADES_DWD;
        KafkaTopicMonitorService.TopicSnapshot raw = new KafkaTopicMonitorService.TopicSnapshot(
                rawTopic, true, true, true, 25L, 0.0d, 1_780_000_000_000L, 5_000L, "RUNNING", "collector");
        KafkaTopicMonitorService.TopicSnapshot missing = new KafkaTopicMonitorService.TopicSnapshot(
                missingTopic, true, true, false, null, null, null, null, "MISSING", "");
        doReturn(new KafkaTopicMonitorService.TopicHealthSnapshot("FAIL", false, missingTopic,
                Set.of(rawTopic, missingTopic), Map.of(rawTopic, raw, missingTopic, missing),
                List.of(missingTopic), List.of(), List.of(), List.of("missingTopic=" + missingTopic)))
                .when(kafkaTopicMonitorService).evaluate();
        doReturn(new KafkaConsumerLagService.LagSnapshot("OBSERVED", 0L, Map.of(), 1L))
                .when(kafkaConsumerLagService).current();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/monitor/kafka/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messagesReceived").value(25))
                .andExpect(jsonPath("$.messagesPerSecond").value(0.0d))
                .andExpect(jsonPath("$.consumerLag").value(0))
                .andExpect(jsonPath("$.observationScope").value("RAW_TRADE_PRODUCER_ACKS"))
                .andExpect(jsonPath("$.topicStats['crypto-trades'].messagesPerSecond").value(0.0d))
                .andExpect(jsonPath("$.topicStats['crypto-trades-dwd'].observationScope").value("FLINK_OUTPUT_OBSERVATIONS"))
                .andExpect(jsonPath("$.topicStats['crypto-trades-dwd'].messagesReceived").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.topicStats['crypto-trades-dwd'].messagesPerSecond").doesNotHaveJsonPath());
    }
}
