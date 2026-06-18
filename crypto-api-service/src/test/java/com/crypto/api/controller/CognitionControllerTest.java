package com.crypto.api.controller;

import com.crypto.api.cognition.sidecar.CognitionRouteOwnership;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.logging.FeedbackRequest;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import com.crypto.api.cognition.sidecar.CognitionPyClient;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.FlinkDryRunService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.cognition.sandbox.ReplayShareService;

import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;

import com.crypto.cognition.ops.OpsCopilotService;
import com.crypto.cognition.model.ModelDriftService;
import com.crypto.api.service.UserDashboardService;
import com.crypto.api.entity.UserDashboardEntity;
import com.crypto.cognition.feedback.ModelRetrainService;
import com.crypto.cognition.ops.FlinkScalingAdvisor;
import com.crypto.cognition.report.MonthlyReviewService;
import java.util.Optional;
import java.util.List;

import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.HashMap;

import static com.crypto.api.testsupport.MockitoGenericSupport.anyResultSetExtractor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * CognitionController 单元测试类。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@SuppressWarnings("deprecation") // Unit tests intentionally cover P3 Java fallback legacy routes.
class CognitionControllerTest {

    private WhyEngineService whyEngineService;
    private AlertService alertService;
    private AlertRecordMapper alertRecordMapper;
    private ObjectMapper objectMapper;
    private FeedbackLogger feedbackLogger;
    private JdbcTemplate clickHouseJdbcTemplate;
    private CognitionPyClient cognitionPyClient;
    private CepRuleCompiler cepRuleCompiler;
    private FlinkDryRunService flinkDryRunService;
    private CounterfactualReplayService counterfactualReplayService;
    private ReplayShareService replayShareService;
    private LlmGateway llmGateway;

    private OpsCopilotService opsCopilotService;
    private ModelDriftService modelDriftService;
    private UserDashboardService userDashboardService;
    private ModelRetrainService modelRetrainService;
    private FlinkScalingAdvisor flinkScalingAdvisor;
    private MonthlyReviewService monthlyReviewService;

    private CognitionController controller;

    @BeforeEach
    void setUp() {
        whyEngineService = mock(WhyEngineService.class);
        alertService = mock(AlertService.class);
        alertRecordMapper = mock(AlertRecordMapper.class);
        feedbackLogger = mock(FeedbackLogger.class);
        clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        cognitionPyClient = mock(CognitionPyClient.class);
        cepRuleCompiler = mock(CepRuleCompiler.class);
        flinkDryRunService = mock(FlinkDryRunService.class);
        counterfactualReplayService = mock(CounterfactualReplayService.class);
        replayShareService = mock(ReplayShareService.class);
        llmGateway = mock(LlmGateway.class);

        opsCopilotService = mock(OpsCopilotService.class);
        modelDriftService = mock(ModelDriftService.class);
        userDashboardService = mock(UserDashboardService.class);
        modelRetrainService = mock(ModelRetrainService.class);
        flinkScalingAdvisor = mock(FlinkScalingAdvisor.class);
        monthlyReviewService = mock(MonthlyReviewService.class);

        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        controller = new CognitionController(
                whyEngineService,
                alertService,
                alertRecordMapper,
                objectMapper,
                feedbackLogger,
                clickHouseJdbcTemplate,
                cognitionPyClient,
                cepRuleCompiler,
                flinkDryRunService,
                counterfactualReplayService,
                replayShareService,
                llmGateway,
                opsCopilotService,
                modelDriftService,
                userDashboardService,
                modelRetrainService,
                flinkScalingAdvisor,
                monthlyReviewService
        );
    }

    @Test
    void shouldAnalyzeByLongId() {
        // Given
        Long id = 123L;
        AlertRecord record = AlertRecord.builder()
                .id(id)
                .alertId("alert-123")
                .alertType(AlertType.PRICE_SPIKE)
                .symbol("BTC_USDT")
                .triggerTime(LocalDateTime.now())
                .message("Price pump alert")
                .metadata(new HashMap<>())
                .build();
        when(alertService.getAlertById(id)).thenReturn(record);

        WhyResponse whyResponse = WhyResponse.builder()
                .summary("大模型因果总结：这是由于短时间买单激增引起的。")
                .build();
        when(whyEngineService.analyze(any(MarketEvent.class))).thenReturn(whyResponse);

        // When
        ApiResponse<WhyResponse> response = controller.getWhyAnalysis("123");

        // Then
        assertEquals(200, response.getCode());
        assertEquals("Success", response.getMessage());
        assertNotNull(response.getData());
        assertEquals(whyResponse.getSummary(), response.getData().getSummary());
        assertJavaFallbackMetadata(response, "/api/cognition/why/{alertId}");

        ArgumentCaptor<MarketEvent> triggerCaptor = ArgumentCaptor.forClass(MarketEvent.class);
        verify(whyEngineService).analyze(triggerCaptor.capture());
        MarketEvent trigger = triggerCaptor.getValue();
        assertEquals("alert-123", trigger.getEventId());
        assertEquals("PRICE_SPIKE", trigger.getEventType());
        assertEquals("BTC_USDT", trigger.getSymbol());

        verify(alertService).updateAlertExplanation(id, whyResponse.getSummary());
    }

    @Test
    void shouldAnalyzeByStringUuid() {
        // Given
        String uuid = "alert-12345-abcde";
        AlertRecordPO po = new AlertRecordPO();
        po.setId(789L);
        po.setAlertId(uuid);
        po.setAlertType(AlertType.VOLUME_ANOMALY);
        po.setSymbol("ETH_USDT");
        po.setTriggerTime(LocalDateTime.now());
        po.setMessage("Volume spike alert");
        po.setMetadata(new HashMap<>());

        when(alertRecordMapper.selectOne(any())).thenReturn(po);

        WhyResponse whyResponse = WhyResponse.builder()
                .summary("交易量激增分析。")
                .build();
        when(whyEngineService.analyze(any(MarketEvent.class))).thenReturn(whyResponse);

        // When
        ApiResponse<WhyResponse> response = controller.getWhyAnalysis(uuid);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(whyResponse.getSummary(), response.getData().getSummary());
        assertJavaFallbackMetadata(response, "/api/cognition/why/{alertId}");

        verify(alertService).updateAlertExplanation(789L, whyResponse.getSummary());
    }

    @Test
    void compileCepRuleShouldExposeJavaFallbackMetadata() {
        CognitionController.CepCompileRequest request = new CognitionController.CepCompileRequest();
        request.setSymbol("BTC-USDT");
        request.setRule("5分钟上涨超过3%");
        when(cepRuleCompiler.compile("5分钟上涨超过3%", "BTC-USDT")).thenReturn("{\"rule\":\"ok\"}");

        ApiResponse<String> response = controller.compileCepRule(request);

        assertEquals(200, response.getCode());
        assertEquals("{\"rule\":\"ok\"}", response.getData());
        assertJavaFallbackMetadata(response, "/api/cognition/cep/compile");
    }

    @Test
    void shouldSubmitFeedbackSuccessfully() {
        // Given
        FeedbackRequest request = FeedbackRequest.builder()
                .alertId("alert-123")
                .symbol("BTC_USDT")
                .decisionAction("ACCEPT")
                .userFeedback("Great catch!")
                .build();

        // When
        ApiResponse<Void> response = controller.submitFeedback(request);

        // Then
        assertEquals(200, response.getCode());
        verify(feedbackLogger).logFeedbackAsync(request);
    }

    @Test
    void shouldGetKpiReportSuccessfully() {
        // Given
        CognitionKpiResponse expectedKpi = CognitionKpiResponse.builder()
                .mttdMs(15000)
                .totalDecisions(10)
                .acceptCount(6)
                .rejectCount(3)
                .holdCount(1)
                .build();

        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor()))
                .thenAnswer(invocation -> {
                    ResultSetExtractor<CognitionKpiResponse> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.next()).thenReturn(true);
                    when(rs.getLong("mttd_ms")).thenReturn(15000L);
                    when(rs.getLong("total_decisions")).thenReturn(10L);
                    when(rs.getLong("accept_count")).thenReturn(6L);
                    when(rs.getLong("reject_count")).thenReturn(3L);
                    when(rs.getLong("hold_count")).thenReturn(1L);
                    return extractor.extractData(rs);
                });

        // When
        ApiResponse<CognitionKpiResponse> response = controller.getKpiReport();

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(15000, response.getData().getMttdMs());
        assertEquals(10, response.getData().getTotalDecisions());
        assertEquals(6, response.getData().getAcceptCount());
        assertEquals(3, response.getData().getRejectCount());
        assertEquals(1, response.getData().getHoldCount());
    }

    @Test
    void shouldReturnEmptyKpiOnException() {
        // Given
        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor()))
                .thenThrow(new RuntimeException("ClickHouse connection broken"));

        // When
        ApiResponse<CognitionKpiResponse> response = controller.getKpiReport();

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(0, response.getData().getMttdMs());
        assertEquals(0, response.getData().getTotalDecisions());
        assertEquals(0, response.getData().getAcceptCount());
        assertEquals(0, response.getData().getRejectCount());
        assertEquals(0, response.getData().getHoldCount());
    }

    @Test
    void shouldDiagnoseDqAnomaliesWithLlm() {
        // Given
        CognitionController.DqDiagnoseRequest request = new CognitionController.DqDiagnoseRequest();
        request.setSymbol("BTC_USDT");
        request.setSource("binance");
        request.setEventTime(1234567890L);
        request.setTotalCount(100);
        request.setClockSkewCount(10);
        request.setAvgDqScore(0.85);

        LlmResponse llmResponse = new LlmResponse();
        llmResponse.setContent("{\"cause\":\"clock_skew\",\"confidence\":0.95,\"suggestedAction\":\"throttle\",\"reason\":\"LLM clock skew diagnosis\"}");
        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(llmResponse);

        // When
        ApiResponse<CognitionController.DqDiagnoseResponse> response = controller.diagnoseDqAnomalies(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("clock_skew", response.getData().getCause());
        assertEquals(0.95f, response.getData().getConfidence(), 0.001);
        assertEquals("throttle", response.getData().getSuggestedAction());
        assertEquals("LLM clock skew diagnosis", response.getData().getReason());
    }

    @Test
    void shouldDiagnoseDqAnomaliesWithFallback() {
        // Given
        CognitionController.DqDiagnoseRequest request = new CognitionController.DqDiagnoseRequest();
        request.setSymbol("BTC_USDT");
        request.setSource("binance");
        request.setEventTime(1234567890L);
        request.setTotalCount(100);
        request.setClockSkewCount(10);
        request.setLatencySpikeCount(2);
        request.setSeqGapCount(0);
        request.setAvgDqScore(0.85);

        // Simulate LLM failure to trigger fallback
        when(llmGateway.complete(any(LlmRequest.class))).thenThrow(new RuntimeException("LLM timeout"));

        // When
        ApiResponse<CognitionController.DqDiagnoseResponse> response = controller.diagnoseDqAnomalies(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("clock_skew", response.getData().getCause());
        assertEquals(0.90f, response.getData().getConfidence(), 0.001);
        assertEquals("throttle", response.getData().getSuggestedAction());
        assertTrue(response.getData().getReason().contains("检测到大量时钟偏置异常"));
    }

    @Test
    void diagnoseOps_手动触发故障诊断测试() {
        // Given
        CognitionController.OpsDiagnoseRequest request = new CognitionController.OpsDiagnoseRequest();
        request.setServiceName("crypto-api-service");
        request.setErrorMessage("NullPointerException");
        request.setStackTrace("java.lang.NullPointerException\n\tat com.crypto.api.controller.CognitionController.diagnoseOps");

        OpsCopilotService.DiagnosisResult mockResult = OpsCopilotService.DiagnosisResult.builder()
                .cause("NullPointerException in diagnoseOps")
                .confidence(0.98f)
                .suggestedAction("CHECK_CODE")
                .remediationSteps(List.of("Check line 520", "Add non-null check"))
                .build();
        when(opsCopilotService.diagnose(anyString(), anyString(), anyString())).thenReturn(mockResult);

        // When
        ApiResponse<OpsCopilotService.DiagnosisResult> response = controller.diagnoseOps(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("NullPointerException in diagnoseOps", response.getData().getCause());
        assertEquals(0.98f, response.getData().getConfidence());
        assertEquals("CHECK_CODE", response.getData().getSuggestedAction());
        assertEquals(2, response.getData().getRemediationSteps().size());
        assertJavaFallbackMetadata(response, "/api/cognition/ops/diagnose");
    }

    @Test
    void checkModelDrift_手动触发模型漂移切换测试() {
        // Given
        CognitionController.ModelDriftCheckRequest request = new CognitionController.ModelDriftCheckRequest();
        request.setCurrentMae(0.35);
        request.setActiveModelVersion("v1.0");
        request.setCandidateModelVersion("v2.0_shadow");
        request.setCandidateModelPath("models/signal_model_v2.onnx");

        when(modelDriftService.checkDriftAndSwitch(anyDouble(), anyString(), anyString(), anyString())).thenReturn(true);

        // When
        ApiResponse<Boolean> response = controller.checkModelDrift(request);

        // Then
        assertEquals(200, response.getCode());
        assertTrue(response.getData());
    }

    @Test
    void retrainModel_手动触发主动学习重训测试() {
        // Given
        CognitionController.ModelRetrainRequest request = new CognitionController.ModelRetrainRequest();
        request.setModelName("anomaly_detector");

        when(modelRetrainService.evaluateAndTriggerRetrain("anomaly_detector")).thenReturn(Optional.of("v2.1_shadow"));

        // When
        ApiResponse<String> response = controller.retrainModel(request);

        // Then
        assertEquals(200, response.getCode());
        assertEquals("v2.1_shadow", response.getData());
    }

    @Test
    void getScalingSuggestions_Flink弹性扩缩容建议测试() {
        // Given
        CognitionController.ScalingSuggestionsRequest request = new CognitionController.ScalingSuggestionsRequest();
        FlinkScalingAdvisor.ScalingMetrics metrics = new FlinkScalingAdvisor.ScalingMetrics();
        metrics.setCurrentLag(25000L);
        metrics.setIngestionRate(5000.0);
        metrics.setCpuUsage(75.0);
        
        request.setMetrics(metrics);
        request.setEvents(List.of());
        request.setCurrentParallelism(4);
        request.setSlotsPerTaskManager(2);

        FlinkScalingAdvisor.ScalingSuggestion suggestion = FlinkScalingAdvisor.ScalingSuggestion.builder()
                .currentParallelism(4)
                .recommendedParallelism(8)
                .recommendedSlotsPerTaskManager(2)
                .reason("Kafka lag is extremely high and influx rate exceeds current processing capacity.")
                .predictionPeakRate(5000.0)
                .triggerTime(LocalDateTime.now())
                .build();
        
        when(flinkScalingAdvisor.suggestScaling(any(), any(), anyInt(), anyInt())).thenReturn(suggestion);

        // When
        ApiResponse<FlinkScalingAdvisor.ScalingSuggestion> response = controller.getScalingSuggestions(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(8, response.getData().getRecommendedParallelism());
        assertEquals(2, response.getData().getRecommendedSlotsPerTaskManager());
        assertTrue(response.getData().getReason().contains("Kafka lag"));
    }

    @Test
    void saveDashboard_保存自定义看板测试() {
        // Given
        CognitionController.DashboardSaveRequest request = new CognitionController.DashboardSaveRequest();
        request.setId("dash-123");
        request.setUserId(1001L);
        request.setTitle("BTC Performance Dashboard");
        request.setViewSpec("{\"layout\":\"grid\",\"widgets\":[]}");

        UserDashboardEntity savedEntity = UserDashboardEntity.builder()
                .id("dash-123")
                .userId(1001L)
                .title("BTC Performance Dashboard")
                .viewSpec("{\"layout\":\"grid\",\"widgets\":[]}")
                .isShared(false)
                .createdAt(LocalDateTime.now())
                .build();

        when(userDashboardService.save(anyString(), anyLong(), anyString(), anyString())).thenReturn(savedEntity);

        // When
        ApiResponse<UserDashboardEntity> response = controller.saveDashboard(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("dash-123", response.getData().getId());
        assertEquals(1001L, response.getData().getUserId());
        assertEquals("BTC Performance Dashboard", response.getData().getTitle());
    }

    @Test
    void loadDashboard_读取自定义看板测试() {
        // Given
        UserDashboardEntity entity = UserDashboardEntity.builder()
                .id("dash-123")
                .userId(1001L)
                .title("BTC Performance Dashboard")
                .viewSpec("{\"layout\":\"grid\",\"widgets\":[]}")
                .isShared(false)
                .build();

        when(userDashboardService.load("dash-123")).thenReturn(Optional.of(entity));

        // When
        ApiResponse<UserDashboardEntity> response = controller.loadDashboard("dash-123");

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("dash-123", response.getData().getId());
    }

    @Test
    void shareDashboard_授权生成看板提取码测试() {
        // Given
        CognitionController.DashboardShareRequest request = new CognitionController.DashboardShareRequest();
        request.setId("dash-123");
        request.setUserId(1001L);

        String shareCode = "sha256-hash-code-123";
        when(userDashboardService.share("dash-123", 1001L)).thenReturn(shareCode);

        // When
        ApiResponse<String> response = controller.shareDashboard(request);

        // Then
        assertEquals(200, response.getCode());
        assertEquals(shareCode, response.getData());
    }

    @Test
    void loadDashboardByShareCode_根据提取码加载看板测试() {
        // Given
        String shareCode = "sha256-hash-code-123";
        UserDashboardEntity entity = UserDashboardEntity.builder()
                .id("dash-123")
                .userId(1001L)
                .title("BTC Performance Dashboard")
                .viewSpec("{\"layout\":\"grid\",\"widgets\":[]}")
                .isShared(true)
                .shareCode(shareCode)
                .build();

        when(userDashboardService.loadByShareCode(shareCode)).thenReturn(Optional.of(entity));

        // When
        ApiResponse<UserDashboardEntity> response = controller.loadDashboardByShareCode(shareCode);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("dash-123", response.getData().getId());
        assertTrue(response.getData().getIsShared());
        assertEquals(shareCode, response.getData().getShareCode());
    }

    @Test
    void getPublicGallery_加载公开看板广场广场测试() {
        // Given
        UserDashboardEntity entity1 = UserDashboardEntity.builder()
                .id("dash-123")
                .userId(1001L)
                .title("BTC Dashboard")
                .isShared(true)
                .build();
        UserDashboardEntity entity2 = UserDashboardEntity.builder()
                .id("dash-456")
                .userId(1002L)
                .title("ETH Dashboard")
                .isShared(true)
                .build();

        when(userDashboardService.getPublicGallery()).thenReturn(List.of(entity1, entity2));

        // When
        ApiResponse<List<UserDashboardEntity>> response = controller.getPublicGallery();

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(2, response.getData().size());
        assertEquals("dash-123", response.getData().get(0).getId());
        assertEquals("dash-456", response.getData().get(1).getId());
    }

    @Test
    void generateMonthlyReport_手动触发生成月度报告测试() {
        // Given
        Long userId = 1001L;
        int year = 2026;
        int month = 5;
        String mockReport = "# 2026-05 个人复盘报告\n- 触发预警：5次\n- 胜率：60%";

        when(monthlyReviewService.generateMonthlyReport(userId, year, month)).thenReturn(mockReport);

        // When
        ApiResponse<String> response = controller.generateMonthlyReport(userId, year, month);

        // Then
        assertEquals(200, response.getCode());
        assertEquals(mockReport, response.getData());
        assertJavaFallbackMetadata(response, "/api/cognition/report/monthly");
        verify(monthlyReviewService, times(1)).generateMonthlyReport(userId, year, month);
    }

    private static void assertJavaFallbackMetadata(ApiResponse<?> response, String route) {
        CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(route);
        assertEquals("java-fallback", response.getSource());
        assertEquals(policy.fallbackReason(), response.getFallbackReason());
    }

}
