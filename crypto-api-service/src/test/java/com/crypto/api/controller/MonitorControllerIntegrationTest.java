package com.crypto.api.controller;

import com.crypto.api.service.DqRemediationEvidence;
import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.monitoring.DqOutlierObservation;
import com.crypto.api.testsupport.DqMeasureFixtures;
import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.config.SourceHealthProperties;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.DqAutonomyMonitorService;
import com.crypto.api.service.DqAnalysisService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.KafkaTopicMonitorService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ModelVersionRegistry;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = { MonitorController.class, DqAnalysisController.class })
@EnableConfigurationProperties(SourceHealthProperties.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class, SourceHealthEvidenceService.class, io.micrometer.core.instrument.simple.SimpleMeterRegistry.class })
class MonitorControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DqAnalysisService dqAnalysisService;

    @ParameterizedTest
    @ValueSource(strings = {"/api/analysis/quality-report", "/api/analysis/dq/quarantine"})
    void dqAnalysisRequiresAuthentication(String path) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/analysis/quality-report", "/api/analysis/dq/quarantine"})
    @WithMockUser(roles = "USER")
    void dqAnalysisRemainsReadableForRegularUsers(String path) throws Exception {
        when(dqAnalysisService.qualityReport(120, false)).thenReturn(Map.of());
        when(dqAnalysisService.quarantine(null, null, null, 120, false)).thenReturn(Map.of());

        mockMvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @MockitoBean
    private ValueOperations<String, String> stringValueOperations;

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
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @BeforeEach
    void passThroughJwtFilter() throws Exception {
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    @WithMockUser
    void sourcesShouldRecomputeConnectivityForSelectedSources() throws Exception {
        when(stringValueOperations.get("monitor:source:health:global")).thenReturn("""
                {
                  "trackedSymbols": 4,
                  "updatedAt": %d,
                  "activeSymbols": 4,
                  "expectedSources": 3,
                  "healthySymbols": 3,
                  "degradedSymbols": 1,
                  "globalCoverage": 0.75,
                  "minHealthyCoverage": 0.666,
                  "sourceActiveSymbols": {"okx": 4, "binance": 0, "bybit": 2}
                }
                """.formatted(System.currentTimeMillis()));
        when(stringValueOperations.get("monitor:source:last_seen:okx"))
                .thenReturn(String.valueOf(System.currentTimeMillis()));

        mockMvc.perform(get("/api/monitor/sources")
                        .param("sources", "okx,binance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.selectedSources[0]").value("okx"))
                .andExpect(jsonPath("$.data.selectedSources[1]").value("binance"))
                .andExpect(jsonPath("$.data.connectedSources[0]").value("okx"))
                .andExpect(jsonPath("$.data.connectedSourceCount").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.selectedSourceCoverage").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.connectivityAvailable").value(false))
                .andExpect(jsonPath("$.data.selectedSourceConnectivity.binance.connected").doesNotHaveJsonPath());
    }

    @Test
    @WithMockUser
    void sourcesShouldSurfaceHeartbeatStalenessDiagnostics() throws Exception {
        when(stringValueOperations.get("monitor:source:health:global")).thenReturn("""
                {
                  "activeSymbols": 4,
                  "trackedSymbols": 4,
                  "healthySymbols": 4,
                  "updatedAt": %d,
                  "degradedSymbols": 0,
                  "globalCoverage": 1.0,
                  "minHealthyCoverage": 0.666,
                  "sourceActiveSymbols": {"okx": 4, "binance": 0, "bybit": 0}
                }
                """.formatted(System.currentTimeMillis()));
        // 无心跳记录表示未知，不能据此断言心跳超时。
        when(stringValueOperations.get("monitor:source:last_seen:okx")).thenReturn(String.valueOf(System.currentTimeMillis()));
        when(stringValueOperations.get("monitor:source:last_seen:binance")).thenReturn(null);

        mockMvc.perform(get("/api/monitor/sources")
                        .param("sources", "okx,binance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.selectedSourceConnectivity.okx.connected").value(true))
                .andExpect(jsonPath("$.data.selectedSourceConnectivity.okx.stale").value(false))
                .andExpect(jsonPath("$.data.selectedSourceConnectivity.binance.connected").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.selectedSourceConnectivity.binance.stale").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.selectedSourceConnectivity.binance.qualityStatus").value("MISSING_HEARTBEAT"))
                .andExpect(jsonPath("$.data.selectedSourceConnectivity.binance.lastSeenAgeMs").doesNotHaveJsonPath());
    }

    @Test
    @WithMockUser
    @SuppressWarnings("unchecked")
    void dqWithoutMeasurementsReportsUnknownInsteadOfAPerfectScore() throws Exception {
        HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(stringRedisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(com.crypto.common.constants.RedisKeys.DQ_AVG_SCORE)).thenReturn(Map.of());
        when(hash.multiGet(DqOutlierObservation.KEY, DqOutlierObservation.FIELDS)).thenReturn(Arrays.asList(null, null));

        // FR-48：采集端两分钟无评分时，均值、缺失率、异常率、覆盖率都未知
        mockMvc.perform(get("/api/monitor/dq"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.measured").value(false))
                .andExpect(jsonPath("$.data.avgScore").doesNotExist())
                .andExpect(jsonPath("$.data.missingRate").doesNotExist())
                .andExpect(jsonPath("$.data.outlierRate").doesNotExist())
                .andExpect(jsonPath("$.data.coverage").doesNotExist());
    }

    @Test
    @WithMockUser
    @SuppressWarnings("unchecked")
    void dqWithMeasurementsReportsThem() throws Exception {
        HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(stringRedisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(com.crypto.common.constants.RedisKeys.DQ_AVG_SCORE)).thenReturn(Map.of("a", "0.8", "b", "0.6"));
        when(stringValueOperations.get(com.crypto.common.constants.RedisKeys.SOURCE_HEALTH_GLOBAL)).thenReturn("""
                {"trackedSymbols":10,"activeSymbols":10,"healthySymbols":9,"degradedSymbols":1,
                 "globalCoverage":0.9,"minHealthyCoverage":0.666,"sourceActiveSymbols":{"okx":9,"binance":9,"bybit":9},"updatedAt":%d}
                """.formatted(System.currentTimeMillis()));
        when(hash.multiGet(DqOutlierObservation.KEY, DqOutlierObservation.FIELDS)).thenReturn(List.of("10", "0"));

        mockMvc.perform(get("/api/monitor/dq"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.measured").value(true))
                .andExpect(jsonPath("$.data.avgScore").value(0.7))
                .andExpect(jsonPath("$.data.outlierRate").value(0.0))
                .andExpect(jsonPath("$.data.coverage").value(0.9));
    }

    @Test
    @WithMockUser
    @SuppressWarnings("unchecked")
    void dqDoesNotPublishARateWhenTheOutlierObservationIsIncompleteOrInconsistent() throws Exception {
        HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(stringRedisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(com.crypto.common.constants.RedisKeys.DQ_AVG_SCORE)).thenReturn(Map.of("a", "0.8"));
        when(hash.multiGet(DqOutlierObservation.KEY, DqOutlierObservation.FIELDS))
                .thenReturn(Arrays.asList("10", null), List.of("10", "11"));

        for (int sample = 0; sample < 2; sample++) {
            mockMvc.perform(get("/api/monitor/dq"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.avgScore").value(0.8))
                    .andExpect(jsonPath("$.data.outlierRate").doesNotExist());
        }
    }

    @Test
    @WithMockUser
    void latencyWithoutMeasurementReportsUnknownInsteadOfZero() throws Exception {
        // FR-49：源→融合 p95 的 Redis 键不存在时为未知，不是 0 ms
        mockMvc.perform(get("/api/monitor/latency"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceToFusedP95Ms").doesNotExist());
    }

    @Test
    void releaseGateShouldRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/monitor/release-gate"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void dqSuspectShouldRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/monitor/dq/suspect"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void dqSuspectShouldReturnSummaryBySourceAndItems() throws Exception {
        when(clickHouseRepository.querySuspectSummary(any(), any(), anyDouble(), anyInt()))
                .thenReturn(Map.of("total_events", 3L, "max_deviation_sigma", 4.2));
        when(clickHouseRepository.querySuspectSourceSummary(any(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of(Map.of("suspect_source", "Binance", "event_count", 2L)));
        when(clickHouseRepository.querySuspectEvents(any(), any(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of(Map.of(
                        "event_id", "e-1",
                        "symbol", "BTC-USDT",
                        "source", "Binance",
                        "deviation_sigma", 4.2)));

        mockMvc.perform(get("/api/monitor/dq/suspect")
                        .param("symbol", "BTC-USDT")
                        .param("minSigma", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.summary.total_events").value(3))
                .andExpect(jsonPath("$.data.bySource[0].suspect_source").value("Binance"))
                .andExpect(jsonPath("$.data.items[0].event_id").value("e-1"))
                .andExpect(jsonPath("$.data.items[0].deviation_sigma").value(4.2));
    }

    @Test
    @WithMockUser
    void dqSuspectShouldApplyAndEchoOneCanonicalSetOfQueryBounds() throws Exception {
        when(clickHouseRepository.querySuspectSummary(any(), any(), anyDouble(), anyInt()))
                .thenReturn(Map.of());
        when(clickHouseRepository.querySuspectSourceSummary(any(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of());
        when(clickHouseRepository.querySuspectEvents(any(), any(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/monitor/dq/suspect")
                        .param("symbol", " btcusdt ")
                        .param("source", " Binance ")
                        .param("minSigma", "-1")
                        .param("recentHours", "999")
                        .param("limit", "999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.source").value("Binance"))
                .andExpect(jsonPath("$.data.minSigma").value(0.0))
                .andExpect(jsonPath("$.data.recentHours").value(168))
                .andExpect(jsonPath("$.data.limit").value(500));

        verify(clickHouseRepository).querySuspectSummary("BTC-USDT", "Binance", 0.0, 168);
        verify(clickHouseRepository).querySuspectSourceSummary("BTC-USDT", 0.0, 168, 10);
        verify(clickHouseRepository).querySuspectEvents("BTC-USDT", "Binance", 0.0, 168, 500);
    }

    @Test
    @WithMockUser
    void releaseGateShouldReturnAggregatedReadinessPayload() throws Exception {
        Map<String, ReleaseGateService.SchemaTableCheck> schemaTables = new LinkedHashMap<>();
        schemaTables.put("ads_feature_snapshot_1m", new ReleaseGateService.SchemaTableCheck(
                true,
                List.of("std_symbol", "ts", "rsi", "macd", "vol", "trend"),
                List.of("std_symbol", "ts", "rsi", "macd", "vol", "trend"),
                List.of(),
                List.of()));

        when(releaseGateService.evaluate()).thenReturn(new ReleaseGateService.ReleaseGateSnapshot(
                "PASS",
                true,
                1_776_420_000_000L,
                true,
                schemaTables,
                new ReleaseGateService.BacktestPersistenceCheck(true, "PASS", "backtest_runs.result_json available"),
                new ReleaseGateService.FlinkCheckpointCheck(
                        true,
                        "PASS",
                        "RUNNING",
                        3L,
                        1_776_419_940_000L,
                        60_000L,
                        List.of("Kline Aggregation Job"),
                        List.of("Kline Aggregation Job"),
                        List.of(),
                        List.of()),
                new ReleaseGateService.WebSocketTransportCheck(
                        true,
                        "PASS",
                        200,
                        true,
                        List.of()),
                new ReleaseGateService.CollectorIngressCheck(
                        true,
                        "PASS_LEADER",
                        "LEADER",
                        "LEADER",
                        true,
                        false,
                        true,
                        false,
                        false,
                        3,
                        0.18d,
                        0L,
                        0L,
                        0L,
                        new ReleaseGateService.CollectorLoadProfileCheck(
                                "applied", true, "", "", 1_776_419_940_000L, true),
                        List.of()),
                new ReleaseGateService.FreshnessCheck(
                        true,
                        "PASS",
                        Map.of(
                                "trade_details", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L),
                                "kline_data", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L),
                                "dws_kline_1m", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L),
                                "ads_feature_snapshot_1m", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L)
                        ),
                        List.of(),
                        List.of()),
                new ReleaseGateService.DqQuarantineCheck(
                        true,
                        "PASS",
                        300,
                        50L,
                        0L,
                        Instant.parse("2026-04-16T20:00:00Z"),
                        "PASS",
                        "stable",
                        List.of()),
                new ReleaseGateService.PipelineOutputCheck(
                        true,
                        "PASS",
                        300,
                        180L,
                        120L,
                        15L,
                        Instant.parse("2026-04-16T20:00:00Z"),
                        Instant.parse("2026-04-16T19:59:00Z"),
                        60L,
                        List.of()),
                new KafkaTopicMonitorService.TopicHealthSnapshot(
                        "PASS",
                        true,
                        "crypto-trades-dwd",
                        Set.of("crypto-trades", "crypto-trades-dwd"),
                        Map.of(
                                "crypto-trades", new KafkaTopicMonitorService.TopicSnapshot(
                                        "crypto-trades", true, true, true, 10L, 1.0d, 1_776_419_990_000L, 10_000L, "RUNNING", "CollectorService"),
                                "crypto-trades-dwd", new KafkaTopicMonitorService.TopicSnapshot(
                                        "crypto-trades-dwd", true, true, true, 10L, 1.0d, 1_776_419_995_000L, 5_000L, "RUNNING", "DwdEtlJob")
                        ),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of()),
                new ReleaseGateService.KafkaTopicContractCheck(
                        true,
                        "PASS",
                        List.of(new ReleaseGateService.TopicContractItem(
                                "crypto-trades-dwd",
                                "trade-event",
                                "TradeEvent JSON",
                                "realtime",
                                List.of("DwdEtlJob"),
                                List.of("KlineAggregationJob"),
                                "ACTIVE",
                                true,
                                List.of())),
                        List.of(),
                        List.of(),
                        List.of()),
                new ReleaseGateService.StorageIdempotenceCheck(
                        true,
                        "PASS",
                        Map.of("dws_kline_1m", new ReleaseGateService.StorageEngineCheck(
                                "dws_kline_1m",
                                "ReplacingMergeTree",
                                true)),
                        List.of(),
                        List.of()),
                new ModelVersionRegistry.RegistryReadiness(
                        true,
                        "PASS",
                        "technical-1m-v1",
                        List.of("1m", "5m", "15m", "1h"),
                        List.of(
                                new ModelVersionRegistry.ModelRegistryEntry(
                                        "baseline",
                                        "stat-v1",
                                        "stat-v1.technical-v1",
                                        "rule-calibrated-bootstrap"),
                                new ModelVersionRegistry.ModelRegistryEntry(
                                        "canary",
                                        "dl-v1",
                                        "dl-v1.linear-v1",
                                        "bootstrap-no-historical-data")),
                        List.of()),
                new SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot(
                        "RUNNING",
                        true,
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
                        0L,
                        List.of(),
                        List.of()),
                List.of()));

        mockMvc.perform(get("/api/monitor/release-gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("PASS"))
                .andExpect(jsonPath("$.data.ready").value(true))
                .andExpect(jsonPath("$.data.schemaReady").value(true))
                .andExpect(jsonPath("$.data.schemaTables.ads_feature_snapshot_1m.ready").value(true))
                .andExpect(jsonPath("$.data.backtestPersistence.status").value("PASS"))
                .andExpect(jsonPath("$.data.flinkCheckpoint.status").value("PASS"))
                .andExpect(jsonPath("$.data.websocketTransport.status").value("PASS"))
                .andExpect(jsonPath("$.data.collectorIngress.status").value("PASS_LEADER"))
                .andExpect(jsonPath("$.data.freshness.status").value("PASS"))
                .andExpect(jsonPath("$.data.dqQuarantine.status").value("PASS"))
                .andExpect(jsonPath("$.data.dqQuarantine.incidentStatus").value("PASS"))
                .andExpect(jsonPath("$.data.dqQuarantine.incidentReason").value("stable"))
                .andExpect(jsonPath("$.data.dqQuarantine.latestQuarantinedAt").value("2026-04-16T20:00:00Z"))
                .andExpect(jsonPath("$.data.pipelineOutput.status").value("PASS"))
                .andExpect(jsonPath("$.data.pipelineOutput.aggregationLagSeconds").value(60))
                .andExpect(jsonPath("$.data.kafkaTopicContract.status").value("PASS"))
                .andExpect(jsonPath("$.data.storageIdempotence.status").value("PASS"))
                .andExpect(jsonPath("$.data.modelRegistry.status").value("PASS"))
                .andExpect(jsonPath("$.data.modelRegistry.featureTimeframes[1]").value("5m"))
                .andExpect(jsonPath("$.data.schedulerCoordinator.status").value("RUNNING"));
    }

    @Test
    @WithMockUser
    void legacyVersionedMonitorRouteShouldBeRetired() throws Exception {
        mockMvc.perform(get("/api/v2/monitor/release-gate"))
                .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser
    void freshnessShouldSerializeLastDataTimeAsUtcInstant() throws Exception {
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(Map.of(
                "trade_details",
                new LatencyMonitorService.LatencySnapshot(
                        "trade_details",
                        "event_time",
                        Instant.parse("2026-04-16T20:00:00Z"),
                        12L,
                        "HEALTHY")));

        mockMvc.perform(get("/api/monitor/freshness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.trade_details.lastDataTime").value("2026-04-16T20:00:00Z"))
                .andExpect(jsonPath("$.data.trade_details.lagSeconds").value(12));
    }

    @Test
    @WithMockUser
    void dqRemediationShouldExposeCurrentCollectorPlan() throws Exception {
        when(dqIncidentMonitorService.getCurrentRemediationPlan()).thenReturn(new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("BYBIT", List.of("BTC-USDT", "ETH-USDT"), true, false, 1_776_420_000_000L, 1_776_420_300_000L), "dqIncident=ALERT,exchange=BYBIT", "ALERT", 1_776_420_000_000L, 1_776_420_000_000L, 1_776_420_300_000L),
                "quarantineBurst=23/20", 23L, "INVALID_PRICE", List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 8L)), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "BYBIT")));

        mockMvc.perform(get("/api/monitor/dq/remediation"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.active").value(true))
                .andExpect(jsonPath("$.data.action").value("REDUCE_LOAD_AND_SUPPRESS_SYMBOLS"))
                .andExpect(jsonPath("$.data.protocolVersion").value(2))
                .andExpect(jsonPath("$.data.exchange").value(""))
                .andExpect(jsonPath("$.data.scope").value("MULTIPLE"))
                .andExpect(jsonPath("$.data.measures[0].kind").value("SUPPRESS_SYMBOLS"))
                .andExpect(jsonPath("$.data.measures[0].exchange").value("BYBIT"))
                .andExpect(jsonPath("$.data.measures[0].suppressedSymbols[0]").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.measures[0].issuedAt").value(1_776_420_000_000L))
                .andExpect(jsonPath("$.data.measures[0].expireAt").value(1_776_420_300_000L))
                .andExpect(jsonPath("$.data.measures[1].kind").value("REDUCE_LOAD"))
                .andExpect(jsonPath("$.data.control").doesNotExist())
                .andExpect(jsonPath("$.data.forceLoadShedding").value(true));
    }

    @Test
    @WithMockUser
    void dqAutonomyShouldExposeCollectorCommandCompliance() throws Exception {
        when(dqAutonomyMonitorService.evaluate()).thenReturn(
                new DqAutonomyMonitorService.DqAutonomySnapshot(
                        true,
                        "PASS",
                        true,
                        true,
                        true,
                        true,
                        "LEADER",
                        "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                        "BYBIT",
                        List.of("BTC-USDT", "ETH-USDT"),
                        List.of(),
                        Map.of(
                                "active", true,
                                "action", "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                                "exchange", "BYBIT",
                                "pauseExchange", true),
                        List.of(),
                        1_776_420_000_000L));

        mockMvc.perform(get("/api/monitor/dq/autonomy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.ready").value(true))
                .andExpect(jsonPath("$.data.collectorCompliant").value(true))
                .andExpect(jsonPath("$.data.expectedExchange").value("BYBIT"))
                .andExpect(jsonPath("$.data.observedDqRemediation.pauseExchange").value(true));
    }

    @Test
    // 处置历史含操作人等运维信息，N-11 起只给 ADMIN / OPS；普通用户被拒由 dqOperatorRecordsAreForbiddenToRegularUsers 覆盖
    @WithMockUser(roles = "OPS")
    void dqRemediationHistoryShouldExposeRecentChanges() throws Exception {
        when(dqIncidentMonitorService.getRecentRemediationAudits(10)).thenReturn(List.of(
                Map.of(
                        "changeType", "ACTIVATED",
                        "action", "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                        "scope", "EXCHANGE",
                        "exchange", "BYBIT",
                        "pauseExchange", true)));

        mockMvc.perform(get("/api/monitor/dq/remediation/history").param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].changeType").value("ACTIVATED"))
                .andExpect(jsonPath("$.data[0].action").value("PAUSE_EXCHANGE_AND_REDUCE_LOAD"))
                .andExpect(jsonPath("$.data[0].scope").value("EXCHANGE"))
                .andExpect(jsonPath("$.data[0].pauseExchange").value(true));
    }

    @Test
    @WithMockUser(roles = "OPS")
    void unconfirmedManualWriteReturnsUnavailableRatherThanAnAppliedResponse() throws Exception {
        when(dqIncidentMonitorService.applyManualOverride(any())).thenThrow(new com.crypto.api.exception.BusinessException(
                com.crypto.api.exception.BizCode.SERVICE_UNAVAILABLE, "请求可能已生效，但关联状态尚未确认；请刷新核对后再操作"));
        mockMvc.perform(post("/api/monitor/dq/remediation/manual").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"note":"synthetic containment","ticketId":"CASE-1","exchange":"BINANCE",
                                 "suppressedSymbols":["BTC-USDT"],"forceLoadShedding":true,"holdMs":60000}
                                """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(10004))
                .andExpect(jsonPath("$.message").value("请求可能已生效，但关联状态尚未确认；请刷新核对后再操作"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "OPS")
    void applyDqManualOverrideShouldRequireOpsAndExposeCurrentOverride() throws Exception {
        when(dqIncidentMonitorService.applyManualOverride(any())).thenReturn(
                new DqIncidentMonitorService.DqManualOverrideSnapshot(
                        true,
                        "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                        "EXCHANGE",
                        "BYBIT",
                        List.of("BTC-USDT"),
                        true,
                        true,
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        1_776_420_000_000L,
                        1_776_420_300_000L));

        mockMvc.perform(post("/api/monitor/dq/remediation/manual")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "operator":"ops-amy",
                                  "note":"manual containment",
                                  "ticketId":"INC-42",
                                  "exchange":"BYBIT",
                                  "suppressedSymbols":["BTC-USDT"],
                                  "forceLoadShedding":true,
                                  "pauseExchange":true,
                                  "holdMs":300000
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.active").value(true))
                .andExpect(jsonPath("$.data.action").value("PAUSE_EXCHANGE_AND_REDUCE_LOAD"))
                .andExpect(jsonPath("$.data.exchange").value("BYBIT"))
                .andExpect(jsonPath("$.data.operator").value("ops-amy"))
                .andExpect(jsonPath("$.data.ticketId").value("INC-42"));
    }

    @Test
    @WithMockUser(username = "ops-amy", roles = "OPS")
    void manualOverrideOperatorIsTheAuthenticatedUserNotTheRequestBody() throws Exception {
        // FR-29：审计里的操作人曾直接取自请求体，可被伪造
        org.mockito.ArgumentCaptor<DqIncidentMonitorService.DqManualOverrideCommand> captor =
                org.mockito.ArgumentCaptor.forClass(DqIncidentMonitorService.DqManualOverrideCommand.class);
        when(dqIncidentMonitorService.applyManualOverride(captor.capture())).thenReturn(
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("test"));

        mockMvc.perform(post("/api/monitor/dq/remediation/manual")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"operator":"someone-else","note":"containment","ticketId":"INC-1",
                                 "exchange":"okx","suppressedSymbols":["SOL-USDT"],"holdMs":60000}
                                """))
                .andExpect(status().isOk());

        org.assertj.core.api.Assertions.assertThat(captor.getValue().operator()).isEqualTo("ops-amy");
    }

    @Test
    @WithMockUser(username = "ops-amy", roles = "OPS")
    void dqWriteRequestsWithoutRequiredFieldsAreRejected() throws Exception {
        // FR-46：原因、工单、整所暂停的交易所曾可为空，由服务端回落为占位值
        String[][] cases = {
                {"/api/monitor/dq/remediation/manual", "{\"ticketId\":\"INC-1\",\"suppressedSymbols\":[\"BTC-USDT\"]}"},
                {"/api/monitor/dq/remediation/manual", "{\"note\":\"x\",\"suppressedSymbols\":[\"BTC-USDT\"]}"},
                {"/api/monitor/dq/remediation/manual", "{\"note\":\"x\",\"ticketId\":\"INC-1\",\"pauseExchange\":true}"},
                {"/api/monitor/dq/remediation/manual", "{\"note\":\"x\",\"ticketId\":\"INC-1\"}"},
                {"/api/monitor/dq/remediation/manual/release", "{}"},
                {"/api/monitor/dq/incident/ack", "{\"note\":\"   \"}"},
                {"/api/monitor/dq/incident/ack", "{\"note\":\"" + "x".repeat(201) + "\"}"},
        };
        for (String[] item : cases) {
            mockMvc.perform(post(item[0]).contentType(MediaType.APPLICATION_JSON).content(item[1]))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/api/monitor/dq/incident/ack")).andExpect(status().isBadRequest());

        verify(dqIncidentMonitorService, never()).applyManualOverride(any());
        verify(dqIncidentMonitorService, never()).releaseManualOverride(any());
        verify(dqIncidentMonitorService, never()).acknowledgeIncident(any());
    }

    @Test
    @WithMockUser(roles = "OPS")
    void acknowledgeDqIncidentShouldExposeAckPayload() throws Exception {
        when(dqIncidentMonitorService.acknowledgeIncident(any())).thenReturn(
                new DqIncidentMonitorService.DqIncidentAcknowledgement(
                        true,
                        "ops-amy",
                        "triaged and watching source health",
                        "INC-43",
                        "ALERT",
                        "quarantineBurst=12/8",
                        1_776_420_000_000L,
                        1_776_420_600_000L));

        mockMvc.perform(post("/api/monitor/dq/incident/ack")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "operator":"ops-amy",
                                  "note":"triaged and watching source health",
                                  "ticketId":"INC-43",
                                  "holdMs":600000
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.active").value(true))
                .andExpect(jsonPath("$.data.operator").value("ops-amy"))
                .andExpect(jsonPath("$.data.ticketId").value("INC-43"))
                .andExpect(jsonPath("$.data.incidentStatus").value("ALERT"));
    }

    // ─── N-11：DQ 处置与确认的历史（含操作人、工单、备注）只给 ADMIN / OPS ──────

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "/api/monitor/dq/remediation/history", "/api/monitor/dq/remediation/manual/history",
            "/api/monitor/dq/incident/ack/history", "/api/monitor/dq/incident/lifecycle/history",
            "/api/monitor/dq/remediation/manual", "/api/monitor/dq/incident/ack"})
    @WithMockUser
    void dqOperatorRecordsAreForbiddenToRegularUsers(String path) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().isForbidden());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "/api/monitor/dq/remediation/manual", "/api/monitor/dq/remediation/manual/release",
            "/api/monitor/dq/incident/ack"})
    @WithMockUser
    void dqWriteOperationsAreForbiddenToRegularUsers(String path) throws Exception {
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void dqOperatorRecordsAreOpenToOperators() throws Exception {
        org.mockito.Mockito.when(dqIncidentMonitorService.getRecentAcknowledgementAudits(20))
                .thenReturn(java.util.List.of());
        mockMvc.perform(get("/api/monitor/dq/incident/ack/history")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .user("ops").roles("OPS")))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser
    void dqIncidentStateStaysReadableForRegularUsers() throws Exception {
        // 运行总览的事件态与处置计划普通用户在用，不含运维信息
        mockMvc.perform(get("/api/monitor/dq/remediation")).andExpect(status().isOk());
    }
}
