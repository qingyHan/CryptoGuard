package com.crypto.api.cognition.sidecar;

import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.cognition.impl.FeatureSourceImpl;
import com.crypto.api.dto.FundingRateHistoryResponse;
import com.crypto.api.dto.HistoricalOutcomeStatistics;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.exception.BizCode;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.service.FundingRateHistoryService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.caselib.model.CaseRecall;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.source.ModelPredictionSource;
import com.crypto.cognition.evidence.source.FeatureSource;
import com.crypto.cognition.evidence.source.OrderbookSource;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.OnChainTransferEvent;
import com.crypto.common.exception.InvalidRequestParameterException;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.time.LocalDateTime;
import java.sql.ResultSet;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class InternalDataControllerTest {
    private final CaseReader caseReader = new CaseReader(2, 7, false);

    @Test
    void internalDiagnosisUsesRawDtoAndServiceFailureDoesNotBecomeSuccessfulData() throws Exception {
        var diagnosis = new DqDiagnoseResponse();
        diagnosis.setCause("clock_skew");
        diagnosis.setConfidence(0.91f);
        diagnosis.setSuggestedAction("throttle");
        diagnosis.setReason("observed clock skew");
        diagnosis.setExecutionPath("SIDECAR");
        when(dqDiagnosisService.diagnose(any())).thenReturn(diagnosis);
        var mvc = MockMvcBuilders.standaloneSetup(newController())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String request = """
                {"symbol":"BTC-USDT","source":"OKX","eventTime":1710000000000,
                 "totalCount":1,"clockSkewCount":1,"avgDqScore":0.9}
                """;
        mvc.perform(post("/api/internal/dq/diagnose")
                .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cause").value("clock_skew"))
                .andExpect(jsonPath("$.confidence").value(0.91))
                .andExpect(jsonPath("$.data").doesNotExist());
        when(dqDiagnosisService.diagnose(any())).thenThrow(new CognitionDiagnosisException(
                CognitionDiagnosisException.Failure.UNAVAILABLE));
        mvc.perform(post("/api/internal/dq/diagnose")
                .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code")
                        .value(BizCode.SERVICE_UNAVAILABLE.getCode()));
    }

    @Test
    void fundingCallbackReturnsTimeoutBeforeWritingExpiredData() throws Exception {
        var expired = new AtomicBoolean();
        var history = mock(FundingRateHistoryService.class);
        when(history.history("BTC-USDT", 6, 4)).thenAnswer(ignored -> {
            expired.set(true);
            return new FundingRateHistoryResponse("BTC-USDT", null, List.of(), 0, "UNAVAILABLE");
        });
        var mvc = MockMvcBuilders.standaloneSetup(new InternalFundingRateController(history))
                .setMessageConverters(new MappingJackson2HttpMessageConverter())
                .setControllerAdvice(new CognitionCallbackResponseAdvice(), new GlobalExceptionHandler()).build();

        try (var budget = mockStatic(CognitionRequestBudget.class)) {
            budget.when(CognitionRequestBudget::requireCurrentTime).thenAnswer(ignored -> {
                if (expired.get()) throw new CognitionRequestBudget.Expired();
                return null;
            });
            // 首个请求在查询返回后过期，后续已过期的请求不得再次查询。
            var request = get("/api/internal/funding-rate")
                    .param("symbol", "BTC-USDT").param("hours", "6").param("limit", "4");
            for (int attempt = 0; attempt < 2; attempt++) {
                mvc.perform(request)
                        .andExpect(status().isGatewayTimeout())
                        .andExpect(jsonPath("$.error").value("cognition_deadline_exceeded"))
                        .andExpect(jsonPath("$.symbol").doesNotExist());
            }
        }
        verify(history).history("BTC-USDT", 6, 4);
    }

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAlertReader(List<String> roles) {
        var authentication = new UsernamePasswordAuthenticationToken("audit-user", null, List.of());
        authentication.setDetails(AuthContext.builder()
                .userId(7L).tenantId(2L).username("audit-user").roles(roles).build());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @Test
    void arbitrageEnvelopeMatchesTheSharedPythonContract() throws Exception {
        when(clickHouseRepository.queryArbitrageEvidence(eq("BTC-USDT"), isNull(), isNull()))
                .thenReturn(List.of(Map.of("symbol", "BTC-USDT", "exchange_a", "binance",
                        "exchange_b", "okx", "spread_pct", 0.004,
                        "alert_time", "2026-09-17T00:00:00Z", "severity", "MEDIUM")));
        ObjectMapper json = new ObjectMapper();
        var expected = json.readTree(getClass().getResourceAsStream("/contracts/arbitrage-evidence.json"));
        var actual = newController().getArbitrage("BTC-USDT", null, null);
        assertEquals(expected, json.readTree(json.writeValueAsString(actual)));
        verify(clickHouseRepository).queryArbitrageEvidence("BTC-USDT", null, null);
    }

    @Test
    void collectionSourcesAreDeclaredAtTheFactBoundaryEvenWhenEmpty() {
        authenticateAlertReader(List.of("ROLE_USER"));
        when(clickHouseRepository.supportsCanonicalKlineInterval("1m")).thenReturn(true);
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), any()))
                .thenReturn(List.of());
        when(alertRecordMapper.selectList(anyAlertQuery())).thenReturn(List.of());
        when(clickHouseRepository.querySuspectEventsBetween(eq("BTC-USDT"), isNull(), isNull())).thenReturn(List.of());
        when(onChainAnalyticsRepository.queryTransferEvents(anyString(), any(), any(),
                eq(OnChainAnalyticsRepository.TransferOrder.LARGEST_USD), eq(100))).thenReturn(List.of());
        InternalDataController controller = newController();
        Map<String, Object> responses = Map.of(
                "canonical-kline", controller.getKline("BTC-USDT", "1m", null, null, 2),
                "mysql/alert_record", controller.getAlerts("BTC-USDT", null, null, 2),
                "clickhouse/ads_dq_suspect_events", controller.getSuspectEvents("BTC-USDT", null, null),
                "clickhouse/dwd_onchain_transfer_norm", controller.getOnchain("BTC-USDT", "2026-09-17T00:00:00Z", 300));
        responses.forEach((source, response) -> {
            assertTrue(response instanceof Map<?, ?>);
            Map<?, ?> envelope = (Map<?, ?>) response;
            assertEquals(source, envelope.get("source"));
            assertEquals("DERIVED", envelope.get("provenance"));
            assertEquals(0, envelope.get("count"));
        });
    }

    @Test
    void marketWindowWireContractsPreserveSourceFieldsAndRealZeros() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules()
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var fixture = json.readTree(getClass().getResourceAsStream("/contracts/market-window-evidence.json"));
        LocalDateTime at = LocalDateTime.parse("2026-09-17T00:00:00");
        when(onChainAnalyticsRepository.queryTransferEvents(eq("BTC-USDT"), eq(at.minusSeconds(300)),
                eq(at.plusSeconds(300)), eq(OnChainAnalyticsRepository.TransferOrder.LARGEST_USD), eq(100)))
                .thenReturn(List.of(OnChainTransferEvent.builder().stdSymbol("BTC-USDT").txHash("tx-1")
                        .fromAddress("from-1").toAddress("to-1")
                        // 与 ClickHouse Decimal(24,8) 的实际读取形式一致。
                        .amountUsd(new BigDecimal("0.00000000")).blockTime(at)
                        .asset("BTC").direction("INFLOW").confidence(new BigDecimal("0.9"))
                        .source("chain-fixture").build()));
        when(clickHouseRepository.querySuspectEventsBetween("BTC-USDT", at, at.plusSeconds(1)))
                .thenReturn(List.of(Map.of("event_id", "suspect-1", "symbol", "BTC-USDT", "timestamp", at,
                        "suspect_source", "binance", "source_median", 100.0, "consensus_median", 100.0,
                        "deviation", 0.0, "stddev", 0.0, "deviation_sigma", 0.0)));
        var controller = newController();
        assertEquals(fixture.path("onchain"), json.readTree(json.writeValueAsString(
                controller.getOnchain("BTC-USDT", "2026-09-17T08:00:00+08:00", 300))));
        assertEquals(fixture.path("suspect"), json.readTree(json.writeValueAsString(
                controller.getSuspectEvents("BTC-USDT", "2026-09-17T00:00:00Z", "2026-09-17T00:00:01Z"))));
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private ClickHouseRepository clickHouseRepository;

    @Mock
    private CaseLibraryService caseLibraryService;

    @Mock
    private AlertService alertService;

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @Mock
    private ReleaseGateService releaseGateService;

    @Mock
    private DataFlowMonitorService dataFlowMonitorService;

    @Mock
    private LatencyMonitorService latencyMonitorService;

    @Mock
    private SourceHealthEvidenceService sourceHealthEvidenceService;

    @Mock
    private OrderbookSource orderbookSource;

    @Mock
    private DqDiagnosisService dqDiagnosisService;

    @Mock
    private ModelPredictionSource modelPredictionSource;

    @Mock
    private FeatureSource featureSource;

    @Mock
    private OnChainAnalyticsRepository onChainAnalyticsRepository;

    @Test
    void getOpsRuntimeEvidenceShouldAggregateReadOnlyRuntimeSignals() {
        InternalDataController controller = newController();
        SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot scheduler =
                schedulerSnapshot("RUNNING", true);
        ReleaseGateService.ReleaseGateSnapshot releaseGate = releaseGateSnapshot(scheduler);
        Map<String, Object> pipeline = Map.of(
                "status", "HEALTHY",
                "kafka", Map.of("status", "RUNNING"),
                "flink", Map.of("status", "RUNNING"));
        Map<String, LatencyMonitorService.LatencySnapshot> freshness = Map.of(
                "dws_fused_ticker_1s",
                new LatencyMonitorService.LatencySnapshot(
                        "dws_fused_ticker_1s",
                        "ts",
                        Instant.parse("2026-06-19T00:00:00Z"),
                        12L,
                        "HEALTHY"));
        Map<String, Object> sourceHealth = Map.of(
                "status", "HEALTHY",
                "globalCoverage", 1.0d,
                "activeSymbols", 2);
        when(releaseGateService.evaluate()).thenReturn(releaseGate);
        when(dataFlowMonitorService.getDataFlowOverview()).thenReturn(pipeline);
        when(dataFlowMonitorService.getSchedulerStats()).thenReturn(scheduler);
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(freshness);
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(sourceHealth);

        Map<String, Object> response = controller.getOpsRuntimeEvidence();

        assertEquals("java-monitor-internal", response.get("source"));
        assertEquals("OBSERVED", response.get("provenance"));
        assertEquals(releaseGate, response.get("releaseGate"));
        assertEquals(pipeline, response.get("pipeline"));
        assertEquals(scheduler, response.get("scheduler"));
        assertEquals(freshness, response.get("freshness"));
        assertEquals(sourceHealth, response.get("sourceHealth"));
        assertTrue(response.containsKey("observedAt"));
    }

    @Test
    void getOpsRuntimeEvidenceShouldNotLogOrReturnSensitiveRuntimeFailurePayload() {
        InternalDataController controller = newController();
        when(releaseGateService.evaluate()).thenThrow(sensitiveFailure("release_gate_runtime"));

        Map<?, ?> response = captureControllerLogs(controller::getOpsRuntimeEvidence);

        assertEquals("java-monitor-internal", response.get("source"));
        assertEquals("OBSERVED", response.get("provenance"));
        assertTrue(response.containsKey("observedAt"));
        Map<?, ?> releaseGate = (Map<?, ?>) response.get("releaseGate");
        assertEquals("UNAVAILABLE", releaseGate.get("status"));
        assertEquals("internal_data_unavailable", releaseGate.get("error"));
        assertEquals("RuntimeException", releaseGate.get("errorType"));
    }

    @Test
    void getModelOutcomeHitRateShouldAggregateOutcomeAndAlignedReturnBps() throws Exception {
        InternalDataController controller = newController();
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(Map.of(
                "sample_count", 2L,
                "hit_count", 1L,
                "avg_aligned_return_bps", 80.0d)));

        Map<?, ?> response = (Map<?, ?>) controller.getModelOutcomeHitRate("BTC-USDT", "BUY", 30);

        var hitRate = assertInstanceOf(HistoricalOutcomeStatistics.class, response.get("historicalHitRate"));
        assertEquals(2L, hitRate.sampleCount());
        assertEquals(30, hitRate.horizonMinutes());
        assertEquals(0.5d, hitRate.winRate(), 1e-9);
        assertEquals(0.008d, hitRate.averageAlignedReturn(), 1e-9);
        var json = new ObjectMapper();
        assertEquals(json.readTree(getClass().getResourceAsStream("/contracts/model-outcome-statistics.json")),
                json.readTree(json.writeValueAsBytes(response)));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).queryForList(sqlCaptor.capture(), any(Object[].class));
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("countIf(outcome = 'HIT')"));
        assertTrue(sql.contains("avg(aligned_return_bps)"));
        assertFalse(sql.contains("post_return"));
    }

    @ParameterizedTest
    @MethodSource("invalidOutcomeAggregates")
    void getModelOutcomeHitRateRejectsInconsistentAggregates(Map<String, Object> aggregate) {
        InternalDataController controller = newController();
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(aggregate));

        var response = assertInstanceOf(ResponseEntity.class,
                controller.getModelOutcomeHitRate("BTC-USDT", "BUY", 30));

        assertEquals(503, response.getStatusCode().value());
        assertEquals("internal_data_unavailable", ((Map<?, ?>) response.getBody()).get("error"));
    }

    static Stream<Map<String, Object>> invalidOutcomeAggregates() {
        return Stream.of(
                Map.of("sample_count", 2L, "hit_count", 5L, "avg_aligned_return_bps", 80d),
                Map.of("sample_count", 2L, "hit_count", -1L, "avg_aligned_return_bps", 80d),
                Map.of("sample_count", 2L, "hit_count", 1L, "avg_aligned_return_bps", Double.NaN),
                Map.of("sample_count", 2L, "hit_count", 1L, "avg_aligned_return_bps", Double.POSITIVE_INFINITY),
                Map.of("sample_count", "bad-count", "hit_count", 1L, "avg_aligned_return_bps", 80d),
                Map.of("sample_count", 2.5d, "hit_count", 1L, "avg_aligned_return_bps", 80d),
                Map.of("sample_count", 2L, "hit_count", 1L),
                Map.of("hit_count", 1L, "avg_aligned_return_bps", 80d));
    }

    @Test
    void emptyOutcomeSamplesAndARealZeroReturnRemainDifferent() {
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(Map.of("sample_count", 0L, "hit_count", 0L, "avg_aligned_return_bps", Double.NaN)))
                .thenReturn(List.of(Map.of("sample_count", 2L, "hit_count", 0L, "avg_aligned_return_bps", 0d)));

        var controller = newController();
        assertNull(((Map<?, ?>) controller.getModelOutcomeHitRate("BTC-USDT", "BUY", 30)).get("historicalHitRate"));
        var response = (Map<?, ?>) controller.getModelOutcomeHitRate("BTC-USDT", "BUY", 60);
        var observed = assertInstanceOf(HistoricalOutcomeStatistics.class, response.get("historicalHitRate"));
        assertEquals(60, observed.horizonMinutes());
        assertEquals(2, observed.sampleCount());
        assertEquals(0, observed.winRate());
        assertEquals(0, observed.averageAlignedReturn());
    }

    @Test
    void invalidHorizonCannotSilentlyBecomeThirtyMinutes() {
        assertThrows(InvalidRequestParameterException.class,
                () -> newController().getModelOutcomeHitRate("BTC-USDT", "BUY", 0));
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    void getModelOutcomeHitRateShouldReturnNullWhenDirectionSignalIsUnknown() {
        InternalDataController controller = newController();

        Map<?, ?> response = (Map<?, ?>) controller.getModelOutcomeHitRate("BTC-USDT", "PRICE_SPIKE", 30);

        assertNull(response.get("historicalHitRate"));
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    void getModelOutcomeHitRateShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenThrow(sensitiveFailure("ads_signal_outcome_eval_1m"));

        ResponseEntity<?> entity = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getModelOutcomeHitRate("BTC-USDT", "BUY", 30));
        Map<?, ?> response = (Map<?, ?>) entity.getBody();

        assertNull(response.get("historicalHitRate"));
        assertEquals("internal_data_unavailable", response.get("error"));
        assertEquals("RuntimeException", response.get("errorType"));
    }

    @Test
    void getKlineShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(clickHouseRepository.supportsCanonicalKlineInterval("1m")).thenReturn(true);
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), any()))
                .thenThrow(sensitiveFailure("kline_data"));

        ResponseEntity<?> entity = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getKline("BTC-USDT", "1m", null, null, 200));
        Map<?, ?> response = (Map<?, ?>) entity.getBody();

        assertEquals(503, entity.getStatusCode().value());
        assertEquals(List.of(), response.get("klines"));
        assertEquals("internal_data_unavailable", response.get("error"));
        assertEquals("RuntimeException", response.get("errorType"));
    }

    @Test
    void getKlineShouldRejectMalformedTimestampInsteadOfUsingCurrentTime() {
        InternalDataController controller = newController();

        assertThrows(InvalidRequestParameterException.class,
                () -> controller.getKline("BTC-USDT", "1m", "not-a-timestamp", null, 200));
        verifyNoInteractions(clickHouseRepository);
    }

    @Test
    void getKlineDistinguishesUnsupportedIntervalFromAnInternalFailure() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(newController())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/internal/kline")
                .param("symbol", "BTC-USDT").param("tf", "2m"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        when(clickHouseRepository.supportsCanonicalKlineInterval("1m")).thenReturn(true);
        when(clickHouseRepository.queryCanonicalKlineData("BTC-USDT", "1m", null, null, 200))
                .thenThrow(new IllegalArgumentException("invalid internal row"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/internal/kline")
                .param("symbol", "BTC-USDT").param("tf", "1m"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value(500));
    }

    @Test
    void getKlineShouldNormalizeOffsetTimestampToUtc() {
        InternalDataController controller = newController();
        when(clickHouseRepository.supportsCanonicalKlineInterval("1m")).thenReturn(true);
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), any()))
                .thenReturn(List.of());

        controller.getKline("BTC-USDT", "1m", "2026-06-19T08:00:00+08:00", null, 200);

        ArgumentCaptor<LocalDateTime> startCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(clickHouseRepository).queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), startCaptor.capture(), isNull(), eq(200));
        assertEquals(LocalDateTime.of(2026, 6, 19, 0, 0), startCaptor.getValue());
    }

    @Test
    void getAlertsShouldNotLogOrReturnSensitiveFailurePayload() {
        authenticateAlertReader(List.of("ROLE_USER"));
        InternalDataController controller = newController();
        when(alertRecordMapper.selectList(anyAlertQuery()))
                .thenThrow(sensitiveFailure("alert_record"));

        ResponseEntity<?> entity = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getAlerts("BTC-USDT", null, null, 50));
        Map<?, ?> response = (Map<?, ?>) entity.getBody();
        assertEquals(503, entity.getStatusCode().value());

        assertEquals(List.of(), response.get("alerts"));
        assertEquals(0, response.get("count"));
        assertEquals("internal_data_unavailable", response.get("error"));
        assertEquals("RuntimeException", response.get("errorType"));
    }

    @Test
    void getArbitrageShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(clickHouseRepository.queryArbitrageEvidence(anyString(), any(), any()))
                .thenThrow(sensitiveFailure("ads_arbitrage_alerts"));

        ResponseEntity<?> entity = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getArbitrage("BTC-USDT", null, null));
        Map<?, ?> response = (Map<?, ?>) entity.getBody();
        assertEquals(503, entity.getStatusCode().value());

        assertEquals(List.of(), response.get("events"));
        assertEquals(0, response.get("count"));
        assertEquals("internal_data_unavailable", response.get("error"));
        assertEquals("RuntimeException", response.get("errorType"));
    }

    @Test
    void getArbitragePassesAbsoluteUtcWindowToTheFactRepository() {
        InternalDataController controller = newController();
        when(clickHouseRepository.queryArbitrageEvidence(anyString(), any(), any())).thenReturn(List.of());

        controller.getArbitrage("BTC-USDT", "2026-07-12T00:00:00Z", "2026-07-12T01:00:00Z");

        verify(clickHouseRepository).queryArbitrageEvidence("BTC-USDT",
                LocalDateTime.parse("2026-07-12T00:00:00"), LocalDateTime.parse("2026-07-12T01:00:00"));
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    void getOnchainShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(onChainAnalyticsRepository.queryTransferEvents(anyString(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt()))
                .thenThrow(sensitiveFailure("dwd_onchain_transfer_norm"));

        ResponseEntity<?> entity = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getOnchain("BTC-USDT", "2026-06-19T00:00:00", 300));
        Map<?, ?> response = (Map<?, ?>) entity.getBody();
        assertEquals(503, entity.getStatusCode().value());

        assertEquals(List.of(), response.get("events"));
        assertEquals(0, response.get("count"));
        assertEquals("internal_data_unavailable", response.get("error"));
        assertEquals("RuntimeException", response.get("errorType"));
    }

    @Test
    void getFeatureSnapshotShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(featureSource.snapshotAt(any()))
                .thenThrow(sensitiveFailure("ads_feature_snapshot_1m"));

        ResponseEntity<?> response = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getFeatureSnapshot("BTC-USDT", "2026-06-19T00:00:00"));

        assertEquals(503, response.getStatusCode().value());
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("internal_data_unavailable", body.get("error"));
        assertEquals("RuntimeException", body.get("errorType"));
    }

    @Test
    void getFeatureSnapshotShouldMarkAdsRowAsDerived() {
        InternalDataController controller = newController();
        when(featureSource.snapshotAt(any()))
                .thenReturn(Map.of("symbol", "BTC-USDT", "feature_version", "feature-1"));

        Object response = controller.getFeatureSnapshot("BTC-USDT", "2026-06-19T00:00:00");

        assertTrue(response instanceof Map<?, ?>);
        assertEquals("DERIVED", ((Map<?, ?>) response).get("provenance"));
        assertEquals("clickhouse/ads_feature_snapshot_1m", ((Map<?, ?>) response).get("source"));
    }

    @Test
    void featureSnapshotUsesTheEventPortAndPreservesTheSharedPythonWireContract() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules()
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var expected = json.readTree(getClass().getResourceAsStream("/contracts/feature-snapshot.json"));
        ResultSet row = mock(ResultSet.class);
        for (String field : List.of("symbol", "timeframe", "feature_version", "feature_set_hash",
                "feature_spec_digest", "fact_id")) {
            when(row.getString(field)).thenReturn(expected.path(field).asText());
        }
        when(row.getString("trend")).thenReturn(expected.path("regime").asText());
        for (String field : List.of("rsi", "macd_ratio", "realized_volatility_20")) {
            when(row.getBigDecimal(field)).thenReturn(expected.path(field).decimalValue());
        }
        when(row.getBigDecimal("vol")).thenReturn(expected.path("volume").decimalValue());
        when(row.getBigDecimal("macd")).thenReturn(BigDecimal.ZERO);
        for (String field : List.of("source_window_start", "source_window_end", "closed_at", "available_at")) {
            when(row.getObject(field, LocalDateTime.class))
                    .thenReturn(LocalDateTime.parse(expected.path(field).asText()));
        }
        when(row.getObject("ts", LocalDateTime.class))
                .thenReturn(LocalDateTime.parse(expected.path("snapshot_time").asText()));
        when(row.getObject("lookback_bars")).thenReturn(expected.path("lookback_bars").intValue());
        when(clickHouseJdbcTemplate.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(),
                eq("2026-09-16 08:00:00.456"), eq("BTC-USDT"))).thenAnswer(invocation -> {
            RowMapper<Map<String, Object>> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(row, 0));
        });
        var source = new FeatureSourceImpl(new FeatureModelRepository(clickHouseJdbcTemplate));
        var controller = newController(source);
        var response = controller.getFeatureSnapshot("BTC-USDT", "2026-09-16T16:00:00.456789+08:00");
        assertEquals(expected, json.readTree(json.writeValueAsString(response)));
        verifyNoInteractions(featureSource);
    }

    @Test
    void featureSnapshotDistinguishesNoPublishedFactFromInvalidEventTime() throws Exception {
        when(featureSource.snapshotAt(any())).thenReturn(Map.of());
        var mvc = MockMvcBuilders.standaloneSetup(newController())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/internal/feature/snapshot")
                .param("symbol", "BTC-USDT").param("ts", "2026-09-16T08:00:00Z"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("no_snapshot"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/internal/feature/snapshot")
                .param("symbol", "BTC-USDT").param("ts", "invalid-time"))
                .andExpect(status().isBadRequest());
        verify(featureSource).snapshotAt(any());
    }

    @Test
    void getAlertByIdShouldNotLogOrReturnSensitiveFailurePayload() {
        authenticateAlertReader(List.of("ROLE_USER"));
        InternalDataController controller = newController();
        when(alertService.getAlertById(42L))
                .thenThrow(sensitiveFailure("alert_record"));

        ResponseEntity<?> response = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getAlertById("42"));

        assertEquals(503, response.getStatusCode().value());
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("internal_data_unavailable", body.get("error"));
        assertEquals("RuntimeException", body.get("errorType"));
    }

    @Test
    void alertCallbacksRequireTenantAndHideOtherTenantsFromAdministrators() {
        InternalDataController controller = newController();
        assertEquals(401, ((ResponseEntity<?>) controller.getAlerts(null, null, null, 10)).getStatusCode().value());
        assertEquals(401, ((ResponseEntity<?>) controller.getAlertById("42")).getStatusCode().value());
        verifyNoInteractions(alertRecordMapper, alertService);

        authenticateAlertReader(List.of("ROLE_ADMIN"));
        var outsideTenant = AlertRecord.builder().tenantId(3L).build();
        var insideTenant = AlertRecord.builder().tenantId(2L).build();
        when(alertService.getAlertById(42L)).thenReturn(outsideTenant);
        when(alertService.getAlertByExternalId("foreign-alert")).thenReturn(outsideTenant);
        when(alertService.getAlertByExternalId("local-alert")).thenReturn(insideTenant);

        assertEquals(404, ((ResponseEntity<?>) controller.getAlertById("42")).getStatusCode().value());
        assertEquals(404, ((ResponseEntity<?>) controller.getAlertById("foreign-alert")).getStatusCode().value());
        assertEquals(insideTenant, controller.getAlertById("local-alert"));
    }

    @Test
    void getModelPredictionShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(modelPredictionSource.predictionAt(any()))
                .thenThrow(sensitiveFailure("ads_model_signal_active_1m"));

        ResponseEntity<?> response = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getModelPrediction("BTC-USDT", "2026-06-19T00:00:00"));

        assertEquals(503, response.getStatusCode().value());
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("internal_data_unavailable", body.get("error"));
        assertEquals("RuntimeException", body.get("errorType"));
    }

    @Test
    void getModelPredictionShouldReadActiveSignalAndExposeGateState() {
        InternalDataController controller = newController();
        when(modelPredictionSource.predictionAt(any())).thenReturn(Map.ofEntries(
                Map.entry("symbol", "BTC-USDT"),
                Map.entry("ts", "2026-06-19T00:00:00Z"),
                Map.entry("score", 0.72d),
                Map.entry("score_semantics", "UNKNOWN"),
                Map.entry("signal", "BUY"),
                Map.entry("provenance", "DERIVED"),
                Map.entry("model_name", "rule-based"),
                Map.entry("model_version", "model-1"),
                Map.entry("timeframe", "1m"),
                Map.entry("feature_version", "feature-1"),
                Map.entry("gate_status", "ACTIVE"),
                Map.entry("gate_action", "ALLOW"),
                Map.entry("recommendation_status", "PUBLISHED")));

        Map<?, ?> response = (Map<?, ?>) controller.getModelPrediction("BTC-USDT", "2026-06-19T00:00:00");

        assertEquals("BUY", response.get("label"));
        assertEquals("ACTIVE", response.get("gate_status"));
        assertEquals("ALLOW", response.get("gate_action"));
        assertEquals("DERIVED", response.get("provenance"));
        assertEquals(response.get("signal"), response.get("label"));
        assertEquals(response.get("score"), response.get("prediction_score"));
        assertEquals(response.get("ts"), response.get("signal_time"));
        assertEquals("UNKNOWN", response.get("score_semantics"));
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    void getOrderbookSnapshotShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(orderbookSource.latestNear(any()))
                .thenThrow(sensitiveFailure("dws_fused_ticker_1s"));

        ResponseEntity<?> response = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getOrderbookSnapshot("BTC-USDT"));

        assertEquals(503, response.getStatusCode().value());
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("internal_data_unavailable", body.get("error"));
        assertEquals("RuntimeException", body.get("errorType"));
    }

    @Test
    void getOrderbookSnapshotShouldReturnProvenanceFromCanonicalDepthSource() {
        InternalDataController controller = newController();
        when(orderbookSource.latestNear(any())).thenReturn(Map.of(
                "symbol", "BTC-USDT",
                "exchange", "binance",
                "provenance", "OBSERVED",
                "synthetic", false,
                "bids", List.of(List.of(64000.0, 1.2)),
                "asks", List.of(List.of(64001.0, 0.8))));

        Object response = controller.getOrderbookSnapshot("BTC-USDT");

        assertTrue(response instanceof Map<?, ?>);
        Map<?, ?> body = (Map<?, ?>) response;
        assertEquals("OBSERVED", body.get("provenance"));
        assertEquals(false, body.get("synthetic"));
        assertTrue(body.containsKey("bids"));
        assertTrue(body.containsKey("asks"));
        var request = ArgumentCaptor.forClass(com.crypto.cognition.evidence.model.MarketEvent.class);
        verify(orderbookSource).latestNear(request.capture());
        assertNull(request.getValue().getTriggerTime(), "latest 查询不使用进入 controller 前的时间冒充历史锚点");
    }

    @Test
    void getSuspectEventsShouldNotLogOrReturnSensitiveFailurePayload() {
        InternalDataController controller = newController();
        when(clickHouseRepository.querySuspectEventsBetween(anyString(), any(), any()))
                .thenThrow(sensitiveFailure("ads_dq_suspect_events"));

        ResponseEntity<?> entity = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.getSuspectEvents("BTC-USDT", null, null));
        Map<?, ?> response = (Map<?, ?>) entity.getBody();
        assertEquals(503, entity.getStatusCode().value());

        assertEquals(List.of(), response.get("events"));
        assertEquals(0, response.get("count"));
        assertEquals("internal_data_unavailable", response.get("error"));
        assertEquals("RuntimeException", response.get("errorType"));
    }

    @Test
    void caseRecallRequiresAPrincipalEvenWhenCalledOutsideTheMvcInterceptor() {
        var response = assertInstanceOf(ResponseEntity.class,
                newController().recallCases(Map.of("eventId", "evt-1", "eventRevision", 1, "k", 5)));
        assertEquals(401, response.getStatusCode().value());
        verifyNoInteractions(caseLibraryService);
    }

    @ParameterizedTest
    @MethodSource("invalidCaseRevisions")
    void recallRejectsInvalidFactVersionsBeforeStorage(Object revision) {
        authenticateAlertReader(List.of("ROLE_USER"));
        var response = assertInstanceOf(ResponseEntity.class,
                newController().recallCases(Map.of("eventId", "evt-1", "eventRevision", revision, "k", 5)));
        assertEquals(400, response.getStatusCode().value());
        verifyNoInteractions(caseLibraryService);
    }

    private static Stream<Object> invalidCaseRevisions() {
        return Stream.of(0, -1, 1.5, true, "1", Double.NaN,
                new java.math.BigInteger("9223372036854775808"), new java.math.BigDecimal("1e1000000"));
    }

    @Test
    void recallUsesTheVerifiedPrincipalRatherThanAuthorityFieldsInTheBody() {
        authenticateAlertReader(List.of("ROLE_USER"));
        when(caseLibraryService.recallSaved("evt-1", 1, caseReader, 5)).thenReturn(new CaseRecall(false, List.of()));
        newController().recallCases(Map.of("eventId", "evt-1", "eventRevision", 1, "k", 5,
                "tenantId", 99, "userId", 99, "admin", true));
        verify(caseLibraryService).recallSaved("evt-1", 1, caseReader, 5);
    }

    @Test
    void recallCasesShouldNotLogOrReturnSensitiveFailurePayload() {
        authenticateAlertReader(List.of("ROLE_USER"));
        InternalDataController controller = newController();
        when(caseLibraryService.recallSaved(anyString(), org.mockito.ArgumentMatchers.anyLong(), any(CaseReader.class), org.mockito.ArgumentMatchers.anyInt()))
                .thenThrow(sensitiveFailure("cog_case_library"));

        ResponseEntity<?> entity = captureControllerLogs(() ->
                (ResponseEntity<?>) controller.recallCases(Map.of(
                        "eventRevision", 1, "eventId", "evt-1",
                        "k", 5)));
        Map<?, ?> response = (Map<?, ?>) entity.getBody();
        assertEquals(503, entity.getStatusCode().value());

        assertEquals(List.of(), response.get("cases"));
        assertEquals(0, response.get("count"));
        assertEquals("internal_data_unavailable", response.get("error"));
        assertEquals("RuntimeException", response.get("errorType"));
    }

    @Test
    void recallCasesDistinguishesUnqualifiedAnchorFromTrueZeroMatches() {
        authenticateAlertReader(List.of("ROLE_USER"));
        when(caseLibraryService.recallSaved("evt-1", 1, caseReader, 5)).thenReturn(new CaseRecall(false, List.of()),
                new CaseRecall(true, List.of()));
        Map<?, ?> unavailable = (Map<?, ?>) newController().recallCases(Map.of("eventRevision", 1, "eventId", "evt-1", "k", 5));
        assertEquals(false, unavailable.get("available"));
        assertEquals(CaseRecall.UNAVAILABLE_ERROR, unavailable.get("error"));
        Map<?, ?> empty = (Map<?, ?>) newController().recallCases(Map.of("eventRevision", 1, "eventId", "evt-1", "k", 5));
        assertEquals(true, empty.get("available"));
        assertEquals(List.of(), empty.get("cases"));
        assertFalse(empty.containsKey("error"));
    }

    @Test
    void savedCasesKeepTheSharedPythonEnvelopeAndFieldContract() throws Exception {
        authenticateAlertReader(List.of("ROLE_USER"));
        ObjectMapper json = new ObjectMapper();
        var expected = json.readTree(java.nio.file.Files.readString(
                java.nio.file.Path.of("..", "tests", "fixtures", "case-recall.json")));
        List<Map<String, Object>> cases = json.convertValue(expected.path("cases"),
                new com.fasterxml.jackson.core.type.TypeReference<>() {});
        when(caseLibraryService.recallSaved("anchor-1", 1, caseReader, 5)).thenReturn(new CaseRecall(true, cases));
        assertEquals(expected, json.readTree(json.writeValueAsString(newController().recallCases(
                Map.of("eventRevision", 1, "eventId", "anchor-1", "k", 5)))));
    }

    @Test
    void recallCountRejectsFractionalInputAndBoundsLargeIntegersWithoutOverflow() {
        authenticateAlertReader(List.of("ROLE_USER"));
        var controller = newController();
        var bad = assertInstanceOf(ResponseEntity.class, controller.recallCases(Map.of("eventRevision", 1, "eventId", "evt-1", "k", 1.5)));
        assertEquals(400, bad.getStatusCode().value());
        verifyNoInteractions(caseLibraryService);
        when(caseLibraryService.recallSaved("evt-1", 1, caseReader, 20)).thenReturn(new CaseRecall(true, List.of()));
        controller.recallCases(Map.of("eventRevision", 1, "eventId", "evt-1", "k", new java.math.BigInteger("18446744073709551617")));
        controller.recallCases(Map.of("eventRevision", 1, "eventId", "evt-1", "k", new java.math.BigDecimal("1e1000000")));
        verify(caseLibraryService, org.mockito.Mockito.times(2)).recallSaved("evt-1", 1, caseReader, 20);
    }

    @Test
    void recallCasesRejectsArbitraryVectorInputBeforeDatabaseCall() {
        authenticateAlertReader(List.of("ROLE_USER"));
        InternalDataController controller = newController();

        Object response = controller.recallCases(Map.of(
                "vector", java.util.Collections.nCopies(30, 0.1d),
                "k", 5));

        assertEquals(
                Map.of("error", "event_id_is_invalid"),
                ((ResponseEntity<?>) response).getBody());
        verifyNoInteractions(caseLibraryService);
    }

    private static RuntimeException sensitiveFailure(String tableName) {
        return new RuntimeException(
                "SELECT * FROM " + tableName + " WHERE token='must-not-log' AND payload='{secret}'"
        );
    }

    private static LambdaQueryWrapper<AlertRecordPO> anyAlertQuery() {
        return org.mockito.ArgumentMatchers.any();
    }

    private static <T> T captureControllerLogs(SupplierWithResult<T> action) {
        Logger logger = (Logger) LoggerFactory.getLogger(InternalDataController.class);
        Level originalLevel = logger.getLevel();
        logger.setLevel(Level.WARN);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            T result = action.get();
            assertSanitizedFailureLog(appender);
            return result;
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(originalLevel);
        }
    }

    private static void assertSanitizedFailureLog(ListAppender<ILoggingEvent> appender) {
        StringBuilder logs = new StringBuilder();
        for (ILoggingEvent event : appender.list) {
            logs.append(event.getFormattedMessage()).append('\n');
            if (event.getThrowableProxy() != null) {
                logs.append(event.getThrowableProxy().getMessage()).append('\n');
            }
        }
        String logText = logs.toString();
        assertFalse(logText.contains("must-not-log"));
        assertFalse(logText.contains("payload"));
        assertFalse(logText.contains("SELECT *"));
        assertTrue(logText.contains("RuntimeException"));
    }

    private InternalDataController newController() {
        return newController(featureSource);
    }

    private InternalDataController newController(FeatureSource source) {
        return new InternalDataController(
                clickHouseRepository,
                caseLibraryService,
                alertService,
                alertRecordMapper,
                releaseGateService,
                dataFlowMonitorService,
                latencyMonitorService,
                sourceHealthEvidenceService,
                orderbookSource,
                dqDiagnosisService,
                modelPredictionSource,
                source,
                new FeatureModelRepository(clickHouseJdbcTemplate),
                onChainAnalyticsRepository);
    }

    private static SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot schedulerSnapshot(
            String status,
            boolean ready) {
        return new SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot(
                status,
                ready,
                "redis",
                "REDIS",
                "api-1",
                true,
                900_000L,
                300_000L,
                true,
                "scheduler:guard:",
                60_000L,
                true,
                0L,
                -1L,
                "",
                0L,
                300_000L,
                0L,
                -1L,
                "",
                "",
                0L,
                List.of("feature-snapshot-build"),
                1L,
                List.of(),
                List.of());
    }

    private static ReleaseGateService.ReleaseGateSnapshot releaseGateSnapshot(
            SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot scheduler) {
        return new ReleaseGateService.ReleaseGateSnapshot(
                "PASS",
                true,
                1_787_068_800_000L,
                true,
                Map.of(),
                null,
                null,
                null,
                null,
                new ReleaseGateService.FreshnessCheck(
                        true,
                        "PASS",
                        Map.of(),
                        List.of(),
                        List.of()),
                null,
                new ReleaseGateService.PipelineOutputCheck(
                        true,
                        "PASS",
                        300,
                        180L,
                        42L,
                        42L,
                        Instant.parse("2026-06-19T00:00:00Z"),
                        Instant.parse("2026-06-19T00:00:30Z"),
                        30L,
                        List.of()),
                null,
                null,
                null,
                null,
                scheduler,
                List.of());
    }

    @FunctionalInterface
    private interface SupplierWithResult<T> {
        T get();
    }
}
