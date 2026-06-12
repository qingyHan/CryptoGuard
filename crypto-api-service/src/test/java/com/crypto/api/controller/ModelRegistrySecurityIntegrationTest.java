package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
import com.crypto.api.service.ModelVersionRegistry;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AnalysisAdvancedController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
@SuppressWarnings("null")
class ModelRegistrySecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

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
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    void passThroughJwtFilter() throws Exception {
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    @WithMockUser(roles = "USER")
    void modelRegistryMutationShouldRejectRegularUser() throws Exception {
        mockMvc.perform(post("/api/analysis/model/registry/promote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role":"canary",
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-20260430"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @WithMockUser(roles = "USER")
    void unversionedModelRegistryMutationShouldRejectRegularUser() throws Exception {
        mockMvc.perform(post("/api/analysis/model/registry/promote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role":"canary",
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-20260430"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @WithMockUser(roles = "OPS")
    void modelRegistryMutationShouldAllowOps() throws Exception {
        mockSuccessfulPromotion();

        mockMvc.perform(post("/api/analysis/model/registry/promote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role":"canary",
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-20260430",
                                  "operator":"mlops",
                                  "reason":"outcome gate passed"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.action").value("PROMOTE"))
                .andExpect(jsonPath("$.data.target.status").value("ACTIVE"));
    }

    @Test
    @WithMockUser(roles = "OPS")
    void unversionedModelRegistryMutationShouldAllowOps() throws Exception {
        mockSuccessfulPromotion();

        mockMvc.perform(post("/api/analysis/model/registry/promote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role":"canary",
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-20260430",
                                  "operator":"mlops",
                                  "reason":"outcome gate passed"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.action").value("PROMOTE"))
                .andExpect(jsonPath("$.data.target.status").value("ACTIVE"));
    }

    private void mockSuccessfulPromotion() {
        ModelVersionRegistry.PhysicalModelRegistryEntry target =
                new ModelVersionRegistry.PhysicalModelRegistryEntry(
                        "canary",
                        "dl-v1",
                        "dl-v1.real-20260430",
                        "technical-1m-v2",
                        "2026-04-01..2026-04-30",
                        "models/signal_model.onnx",
                        "sha256-real",
                        "clickhouse://dataset",
                        "{}",
                        "ACTIVE",
                        "mlops",
                        null,
                        null,
                        null);
        when(modelGateMonitorService.promoteModelArtifact(any())).thenReturn(
                new ModelVersionRegistry.ModelRegistryTransitionResult(
                        "PROMOTE",
                        target,
                        List.of(),
                        "outcome gate passed",
                        "mlops",
                        null));
    }
}
