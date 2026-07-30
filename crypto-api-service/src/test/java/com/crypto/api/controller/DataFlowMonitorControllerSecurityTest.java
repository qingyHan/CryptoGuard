package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.FlinkMonitorService;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.KafkaTopicMonitorService;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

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
@SuppressWarnings("null")
class DataFlowMonitorControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RedisTemplate<String, Object> redisTemplate;

    @MockitoBean
    private StorageStatsRepository storageStatsRepository;

    @MockitoBean
    private FlinkMonitorService flinkMonitorService;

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
    private StringRedisTemplate stringRedisTemplate;

    private ValueOperations<String, Object> valueOperations;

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

    private static ValueOperations<String, Object> mockValueOperations() {
        return mock();
    }
}
