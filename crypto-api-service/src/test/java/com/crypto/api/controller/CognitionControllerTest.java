package com.crypto.api.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import com.crypto.cognition.agent.orchestrator.AgentOrchestrator;
import com.crypto.cognition.agent.store.PgChatSessionStore;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.FlinkDryRunService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;

import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * CognitionController 单元测试类。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
class CognitionControllerTest {

    private WhyEngineService whyEngineService;
    private AlertService alertService;
    private AlertRecordMapper alertRecordMapper;
    private ObjectMapper objectMapper;
    private FeedbackLogger feedbackLogger;
    private JdbcTemplate clickHouseJdbcTemplate;
    private AgentOrchestrator agentOrchestrator;
    private PgChatSessionStore pgChatSessionStore;
    private CepRuleCompiler cepRuleCompiler;
    private FlinkDryRunService flinkDryRunService;
    private CounterfactualReplayService counterfactualReplayService;
    private CognitionController controller;

    @BeforeEach
    void setUp() {
        whyEngineService = mock(WhyEngineService.class);
        alertService = mock(AlertService.class);
        alertRecordMapper = mock(AlertRecordMapper.class);
        feedbackLogger = mock(FeedbackLogger.class);
        clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        agentOrchestrator = mock(AgentOrchestrator.class);
        pgChatSessionStore = mock(PgChatSessionStore.class);
        cepRuleCompiler = mock(CepRuleCompiler.class);
        flinkDryRunService = mock(FlinkDryRunService.class);
        counterfactualReplayService = mock(CounterfactualReplayService.class);
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        controller = new CognitionController(
                whyEngineService,
                alertService,
                alertRecordMapper,
                objectMapper,
                feedbackLogger,
                clickHouseJdbcTemplate,
                agentOrchestrator,
                pgChatSessionStore,
                cepRuleCompiler,
                flinkDryRunService,
                counterfactualReplayService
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

        verify(alertService).updateAlertExplanation(789L, whyResponse.getSummary());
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

        when(clickHouseJdbcTemplate.query(anyString(), any(ResultSetExtractor.class)))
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
        when(clickHouseJdbcTemplate.query(anyString(), any(ResultSetExtractor.class)))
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
}
