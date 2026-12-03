package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.AuditHistory;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelTrainingGovernanceService;
import com.crypto.api.exception.BusinessException;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AnalysisAdvancedController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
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
    private OnChainAnalyticsRepository onChainAnalyticsRepository;

    @MockitoBean
    private ModelOutcomeRecommendationService modelOutcomeRecommendationService;

    @MockitoBean
    private ModelGateMonitorService modelGateMonitorService;

    @MockitoBean
    private com.crypto.api.config.ModelProperties modelProperties;

    @MockitoBean
    private ModelTrainingGovernanceService modelTrainingGovernanceService;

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
    void controlledTrainingShouldRejectRegularUser() throws Exception {
        mockMvc.perform(post("/api/analysis/model/training/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-1",
                                  "timeframe":"1m",
                                  "symbols":["BTC-USDT"],
                                  "lookbackDays":30,
                                  "horizonMinutes":30,
                                  "sampleLimit":5000
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @WithMockUser(roles = "USER")
    void controlledShadowComparisonShouldRejectRegularUser() throws Exception {
        mockMvc.perform(post("/api/analysis/model/training/shadow-comparisons")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "trainingRunId":"train-1",
                                  "baselineModelName":"baseline-v1",
                                  "baselineModelVersion":"baseline-v1.real-1",
                                  "symbols":["BTC-USDT"],
                                  "timeframe":"1m",
                                  "start":"2026-08-01T00:00:00",
                                  "end":"2026-08-01T01:00:00",
                                  "snapshotLimit":100
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @WithMockUser(username = "ops-reviewer", roles = "OPS")
    void controlledTrainingShouldDeriveOperatorFromAuthenticatedPrincipal() throws Exception {
        when(modelTrainingGovernanceService.startTraining(any(), any())).thenReturn(
                new ModelTrainingGovernanceService.TrainingRunSnapshot(
                        "train-1", "FAILED", "dl-v1", "dl-v1.real-1", null, null, null, null,
                        null, null, null, "TRAINING_PROCESS_FAILED", "controlled exit", "ops-reviewer",
                        null, null, null));

        mockMvc.perform(post("/api/analysis/model/training/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-1",
                                  "timeframe":"1m",
                                  "symbols":["BTC-USDT"],
                                  "lookbackDays":30,
                                  "horizonMinutes":30,
                                  "sampleLimit":5000
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operator").value("ops-reviewer"));

        var requestCaptor = forClass(ModelTrainingGovernanceService.TrainingRequest.class);
        verify(modelTrainingGovernanceService).startTraining(requestCaptor.capture(), org.mockito.ArgumentMatchers.eq("ops-reviewer"));
        assertEquals("dl-v1", requestCaptor.getValue().modelName());
    }

    @Test
    @WithMockUser(username = "ops-reviewer", roles = "OPS")
    void concurrentControlledTrainingShouldReturnRetryableConflict() throws Exception {
        when(modelTrainingGovernanceService.startTraining(any(), any())).thenThrow(
                BusinessException.conflict("another controlled training run is already active"));

        mockMvc.perform(post("/api/analysis/model/training/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-1",
                                  "timeframe":"1m",
                                  "symbols":["BTC-USDT"],
                                  "lookbackDays":30,
                                  "horizonMinutes":30,
                                  "sampleLimit":5000
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(10003));
    }

    @Test
    @WithMockUser(username = "ops-reviewer", roles = "OPS")
    void lostControlledTrainingLeaseShouldReturnConflict() throws Exception {
        when(modelTrainingGovernanceService.startTraining(any(), any())).thenThrow(
                new ModelTrainingGovernanceService.TrainingLeaseLostException("internal lease detail"),
                new ModelTrainingGovernanceService.TrainingRenewalInconclusiveException(
                        "internal renewal detail", new IllegalStateException()),
                new IllegalStateException("internal artifact path"));

        var request = post("/api/analysis/model/training/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "modelName":"dl-v1",
                                  "modelVersion":"dl-v1.real-1",
                                  "timeframe":"1m",
                                  "symbols":["BTC-USDT"],
                                  "lookbackDays":30,
                                  "horizonMinutes":30,
                                  "sampleLimit":5000
                                }
                                """);
        mockMvc.perform(request)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(10003))
                .andExpect(jsonPath("$.message").value("训练任务已失去执行权，请刷新后重试"));
        mockMvc.perform(request)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("暂时无法确认训练任务的执行状态"));
        mockMvc.perform(request)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("服务器内部错误，请稍后重试"));
    }

    @Test
    void modelGovernanceShouldStillRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/analysis/model/governance"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    @WithMockUser(roles = "USER")
    void modelGovernanceSerializesAuditFailureIndependentlyOfRegistryStatus() throws Exception {
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 10))
                .thenReturn(AuditHistory.observed(List.of()), AuditHistory.unavailable());
        when(modelGateMonitorService.getPhysicalRegistrySnapshot(20)).thenReturn(
                new ModelVersionRegistry.PhysicalRegistrySnapshot(true, true, "PASS", List.of(),
                        List.of(), AuditHistory.Status.UNAVAILABLE, List.of(), 1_713_600_000_000L),
                new ModelVersionRegistry.PhysicalRegistrySnapshot(true, true, "PASS", List.of(),
                        List.of(), AuditHistory.Status.EMPTY, List.of(), 1_713_600_000_000L));

        mockMvc.perform(get("/api/analysis/model/governance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.historyStatus").value("EMPTY"))
                .andExpect(jsonPath("$.data.history").isEmpty())
                .andExpect(jsonPath("$.data.physicalRegistry.status").value("PASS"))
                .andExpect(jsonPath("$.data.physicalRegistry.auditStatus").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.physicalRegistry.audits").isEmpty());
        mockMvc.perform(get("/api/analysis/model/governance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.historyStatus").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.physicalRegistry.auditStatus").value("EMPTY"));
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
    @WithMockUser(username = "ops-reviewer", roles = "OPS")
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

        var requestCaptor = forClass(ModelVersionRegistry.ModelRegistryTransitionRequest.class);
        verify(modelGateMonitorService).promoteModelArtifact(requestCaptor.capture());
        assertEquals("ops-reviewer", requestCaptor.getValue().operator());
    }

    private void mockSuccessfulPromotion() {
        ModelVersionRegistry.PhysicalModelRegistryEntry target =
                new ModelVersionRegistry.PhysicalModelRegistryEntry(
                        "canary",
                        "dl-v1",
                        "dl-v1.real-20260430",
                        "technical-1m-v1",
                        "2026-04-01..2026-04-30",
                        "models/signal_model.json",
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
