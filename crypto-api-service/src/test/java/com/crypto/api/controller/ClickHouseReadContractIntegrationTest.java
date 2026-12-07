package com.crypto.api.controller;

import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.AuditHistory;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.repository.ClickHouseMonitoringTrends;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.repository.QuoteReferenceRepository;
import com.crypto.api.repository.SymbolConfigMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.risk.RiskConfigService;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.LiveFeaturePolicy;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.DqAutonomyMonitorService;
import com.crypto.api.service.DqAnalysisService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ModelTrainingGovernanceService;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.api.service.impl.MarketDataServiceImpl;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.KlineAggregationService;
import com.crypto.api.service.support.OkxApiFallbackService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import com.crypto.common.entity.KlineData;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real repository/controller boundaries; JDBC faults are synthetic, with no authentication claim. */
class ClickHouseReadContractIntegrationTest {

    private static final List<String> READS = List.of(
            "/api/monitor/dq/trend", "/api/monitor/sources/trend", "/api/monitor/dq/suspect",
            "/api/analysis/quality-report", "/api/analysis/dq/quarantine", "/api/analysis/drift",
            "/api/analysis/onchain/exchange-flow", "/api/analysis/model/signals?model=rule-v1",
            "/api/analysis/model/outcomes?model=rule-v1", "/api/analysis/model/scorecard?model=rule-v1",
            "/api/analysis/volatility/BTC-USDT", "/api/analysis/report/BTC-USDT");

    private static final String MARKET_STATISTICS = "/api/market/statistics";
    private static final String MARKET_OVERVIEW = "/api/market/overview";

    static Stream<Arguments> unavailableReads() {
        return READS.stream().flatMap(ClickHouseReadContractIntegrationTest::readFailures);
    }

    static Stream<Arguments> unavailableMarketMinuteReferences() {
        return Stream.of(MARKET_STATISTICS, MARKET_OVERVIEW)
                .flatMap(ClickHouseReadContractIntegrationTest::readFailures);
    }

    private static Stream<Arguments> readFailures(String path) {
        return Stream.of(
                Arguments.of(path, new DataAccessResourceFailureException("token=must-not-log SELECT private"), 503),
                Arguments.of(path, new QueryTimeoutException("token=must-not-log SELECT private"), 504),
                Arguments.of(path, new IllegalStateException("token=must-not-log SELECT private"), 500));
    }

    @ParameterizedTest
    @MethodSource("unavailableReads")
    void failedReadHasAnErrorStatusAndDoesNotBecomeEmptySuccess(
            String path, RuntimeException cause, int expectedStatus) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenThrow(cause);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), any(Object[].class)))
                .thenThrow(cause);

        String body;
        try (var trends = new ClickHouseMonitoringTrends(jdbc, 2, Duration.ofSeconds(10))) {
            body = http(jdbc, trends).perform(get(path))
                    .andExpect(status().is(expectedStatus))
                    .andExpect(jsonPath("$.code").value(expectedStatus))
                    .andReturn().getResponse().getContentAsString();
        }

        assertFalse(body.contains("must-not-log"));
        assertFalse(body.contains("SELECT"));
        assertFalse(body.contains(cause.getClass().getSimpleName()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/monitor/dq/trend", "/api/monitor/sources/trend"})
    void successfulEmptyTrendIsStillAnEmptySuccess(String path) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

        try (var trends = new ClickHouseMonitoringTrends(jdbc, 2, Duration.ofSeconds(10))) {
            http(jdbc, trends).perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data").isArray())
                    .andExpect(jsonPath("$.data").isEmpty());
        }
    }

    @ParameterizedTest
    @MethodSource("unavailableMarketMinuteReferences")
    void marketAggregatePropagatesARequiredMinuteReferenceFailure(
            String path, RuntimeException cause, int expectedStatus) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(startsWith("SELECT std_symbol AS symbol, open_time, close_time"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), any(Object[].class)))
                .thenThrow(cause);

        String body = marketAggregateHttp(jdbc).perform(get(path))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(expectedStatus))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertFalse(body.contains("must-not-log"));
        assertFalse(body.contains("SELECT"));
        assertFalse(body.contains(cause.getClass().getSimpleName()));
    }

    @ParameterizedTest
    @ValueSource(strings = {MARKET_STATISTICS, MARKET_OVERVIEW})
    void marketAggregateStillSucceedsWhenTheMinuteReferenceIsGenuinelyEmpty(String path) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(startsWith("SELECT std_symbol AS symbol, open_time, close_time"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), any(Object[].class)))
                .thenReturn(List.of());

        marketAggregateHttp(jdbc).perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.totalSymbols").value(1))
                .andExpect(jsonPath("$.data.risingCount").value(0))
                .andExpect(jsonPath("$.data.flatCount").value(0))
                .andExpect(jsonPath("$.data.avgChangePercent").doesNotExist());
        verify(jdbc).query(startsWith("SELECT std_symbol AS symbol, open_time, close_time"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), any(Object[].class));
    }

    private static MockMvc marketAggregateHttp(JdbcTemplate jdbc) {
        when(jdbc.query(startsWith("SELECT std_symbol AS symbol, max(high) as high_24h"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                any(Object[].class)))
                .thenReturn(Map.of("BTC-USDT", Map.of("open_24h", BigDecimal.valueOf(60_000))));

        SymbolConfigMapper symbolMapper = mock(SymbolConfigMapper.class);
        when(symbolMapper.selectList(any())).thenReturn(List.of(SymbolConfig.builder()
                .symbol("BTC-USDT").baseCurrency("BTC").quoteCurrency("USDT").isActive(true).build()));
        StringRedisTemplate emptyRedis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        ClickHouseRepository repository = new ClickHouseRepository(jdbc, mock(ClickHouseMonitoringTrends.class));
        MarketDataServiceImpl service = new MarketDataServiceImpl(repository, symbolMapper, emptyRedis,
                mock(OkxApiFallbackService.class), new KlineAggregationService(repository), new ObjectMapper(),
                new SimpleMeterRegistry(), mock(QuoteReferenceRepository.class));
        return MockMvcBuilders.standaloneSetup(new MarketDataController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void nestedTypedTimeoutTakesPrecedenceOverResourceFailure() {
        ClickHouseQueryException failure = new ClickHouseQueryException("read", new DataAccessResourceFailureException(
                "wrapped", new IllegalStateException(new SQLTimeoutException("driver timeout"))));

        assertEquals(ClickHouseQueryException.FailureKind.TIMEOUT, failure.failureKind());
        assertEquals(504, new GlobalExceptionHandler().handleClickHouseQuery(failure).getStatusCode().value());
        assertEquals(ClickHouseQueryException.FailureKind.QUERY_FAILED,
                new ClickHouseQueryException("read", new PretendTimeoutException()).failureKind());
    }

    private static MockMvc http(JdbcTemplate jdbc, ClickHouseMonitoringTrends trends) {
        ClickHouseRepository repository = new ClickHouseRepository(jdbc, trends);
        DqIncidentMonitorService incident = mock(DqIncidentMonitorService.class);
        MonitorController monitor = new MonitorController(
                mock(StringRedisTemplate.class), mock(DataFlowMonitorService.class), repository,
                mock(LatencyMonitorService.class), mock(ReleaseGateService.class), incident,
                mock(DqAutonomyMonitorService.class), mock(SourceHealthEvidenceService.class));
        AnalysisService service = new AnalysisService(repository, new FeatureModelRepository(jdbc),
                mock(AlertService.class), mock(RiskConfigService.class), new LiveFeaturePolicy(new ModelProperties()));
        ModelGateMonitorService gate = mock(ModelGateMonitorService.class);
        when(gate.getRecentGateAudits("BTC-USDT", 5)).thenReturn(AuditHistory.observed(List.of()));
        AnalysisAdvancedController analysis = new AnalysisAdvancedController(
                service,
                mock(BacktestRunStore.class),
                mock(BacktestRunPersistenceService.class),
                new OnChainAnalyticsRepository(jdbc),
                mock(ModelOutcomeRecommendationService.class),
                gate,
                new ModelProperties(),
                mock(ModelTrainingGovernanceService.class));
        DqAnalysisController dq = new DqAnalysisController(new DqAnalysisService(repository, incident));
        return MockMvcBuilders.standaloneSetup(monitor, analysis, dq, new AnalysisController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private static final class PretendTimeoutException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
