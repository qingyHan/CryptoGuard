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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

    @BeforeEach
    void setUp() throws Exception {
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    void anonymousRequestsCannotReachTheRetiredMonitorWrite() throws Exception {
        mockMvc.perform(retiredMonitorWrite())
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(redisTemplate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"USER", "OPS", "ADMIN"})
    void authenticatedRequestsCannotWriteThroughTheRetiredMonitorRoute(String role) throws Exception {
        mockMvc.perform(retiredMonitorWrite().with(user("operator").roles(role)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(redisTemplate);
    }

    private static MockHttpServletRequestBuilder retiredMonitorWrite() {
        return post("/api/monitor/update")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"component":"kafka","metrics":{"status":"RUNNING"}}
                        """);
    }

    // ─── N-11：组件内部监控只给 ADMIN / OPS ────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/monitor/kafka/stats", "/api/monitor/flink/jobs", "/api/monitor/clickhouse/stats",
            "/api/monitor/redis/stats", "/api/monitor/scheduler/stats"})
    @WithMockUser
    void componentInternalsAreForbiddenToRegularUsers(String path) throws Exception {
        mockMvc.perform(get(path))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"OPS", "ADMIN"})
    void componentInternalsAreOpenToOperators(String role) throws Exception {
        mockMvc.perform(get("/api/monitor/scheduler/stats").with(user("operator").roles(role)))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser
    void overviewStaysReadableForRegularUsers() throws Exception {
        // 运行总览普通用户在用（前端 monitor/overview），不在收紧范围
        mockMvc.perform(get("/api/monitor/overview"))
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

        mockMvc.perform(get("/api/monitor/kafka/stats"))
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
