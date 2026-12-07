package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.repository.ModelRegistryAuditMapper;
import com.crypto.api.repository.ModelRegistryEntryMapper;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.BacktestRunSchemaSupport;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReleaseGateServiceTest {

    @Test
    void appendOnlyMarketStorageRequiresItsConvergenceView() {
        var fixture = healthyReleaseGate(Map.of());
        when(fixture.repository().queryTableEngine("v_ads_feature_snapshot_current")).thenReturn("");

        var result = fixture.service().evaluate().storageIdempotence();

        assertFalse(result.ready());
        assertFalse(result.tables().get("ads_feature_snapshot_1m").ready());
    }

    @Test
    void checkpointGateKeepsUnknownCountsDistinctFromMeasuredZeroAndUnknownTime() {
        var fixture = healthyReleaseGate(Map.of());
        long now = System.currentTimeMillis();
        Set<String> jobs = Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job", "Feature Snapshot Job");
        when(fixture.flinkMonitorService().getJobStats()).thenReturn(Map.of(
                "status", "RUNNING",
                "requiredJobs", jobs,
                "runningRequiredJobs", jobs,
                "requiredJobCheckpointCounts", Map.of(
                        "Trade Ingest Job", 0L, "DWD ETL Job", 2L, "Feature Snapshot Job", 3L),
                "requiredJobLastCheckpointTimes", Map.of(
                        "DWD ETL Job", Long.MAX_VALUE,
                        "Feature Snapshot Job", now - ReleaseGateService.MAX_CHECKPOINT_AGE_MS - 5_000L)));

        var snapshot = fixture.service().evaluate();
        var flink = snapshot.flinkCheckpoint();

        assertFalse(snapshot.ready());
        assertTrue(snapshot.failures().contains("flink.checkpoint"));
        assertFalse(flink.ready());
        assertNull(flink.checkpointCount());
        assertEquals(List.of(
                "checkpointCount=UNKNOWN",
                "requiredJobsWithoutCheckpointCountEvidence=Kline Aggregation Job",
                "requiredJobsWithoutCheckpoint=Trade Ingest Job",
                "requiredJobsWithoutCheckpointTimeEvidence=DWD ETL Job",
                "requiredJobsWithStaleCheckpoint=Feature Snapshot Job"), flink.reasons());
    }

    @Test
    void evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        KafkaTopicMonitorService kafkaTopicMonitorService = mock(KafkaTopicMonitorService.class);
        SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService = mock(SchedulerCoordinatorMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService, healthyModelVersionRegistry(), healthyDqIncidentMonitorService(), restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        stubCanonicalSchema(repository);
        stubIdempotentEngines(repository);
        when(repository.countRowsLastSeconds("ads_dq_event_quarantine", "quarantined_at", 300)).thenReturn(0L);
        when(repository.queryMaxTime("ads_dq_event_quarantine", "quarantined_at")).thenReturn(null);
        stubBusinessOutputReady(repository);
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(true);

        long now = System.currentTimeMillis();
        Map<String, Object> flinkStats = new LinkedHashMap<>();
        flinkStats.put("status", "RUNNING");
        flinkStats.put("checkpointCount", 7L);
        flinkStats.put("lastCheckpointTime", now - 30_000L);
        flinkStats.put("requiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"));
        flinkStats.put("runningRequiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"));
        flinkStats.put("requiredJobCheckpointCounts", Map.of(
                "Kline Aggregation Job", 7L,
                "Trade Ingest Job", 8L,
                "DWD ETL Job", 7L));
        flinkStats.put("requiredJobLastCheckpointTimes", Map.of(
                "Kline Aggregation Job", now - 30_000L,
                "Trade Ingest Job", now - 25_000L,
                "DWD ETL Job", now - 28_000L));
        when(flinkMonitorService.getJobStats()).thenReturn(flinkStats);
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(healthyFreshnessSnapshots());
        when(kafkaTopicMonitorService.evaluate()).thenReturn(healthyKafkaTopics());
        when(schedulerCoordinatorMonitorService.evaluate()).thenReturn(healthySchedulerCoordinator());
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"websocket\":true}", HttpStatus.OK));
        stubCollectorStatus(restTemplate, Map.of(
                        "totalConnections", 3,
                        "loadSheddingEnabled", true,
                        "loadSheddingActive", false,
                        "ingressPressureMode", false,
                        "ingressPressureRatio", 0.21d,
                        "throttledEvents", 0L,
                        "coalescedEvents", 0L,
                        "droppedEvents", 0L
                ));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertEquals("PASS", snapshot.status(), snapshot.failures().toString());
        assertTrue(snapshot.ready());
        assertTrue(snapshot.schemaReady());
        assertTrue(snapshot.schemaTables().get("ads_feature_snapshot_1m").ready());
        assertTrue(snapshot.schemaTables().get("ads_decision_trace_event").ready());
        assertTrue(snapshot.schemaTables().get("ads_decision_quality_fact").ready());
        assertTrue(snapshot.schemaTables().get("ads_paper_trading_fixed_horizon_outcome_1m").ready());
        assertTrue(snapshot.backtestPersistence().ready());
        assertTrue(snapshot.flinkCheckpoint().ready());
        assertTrue(snapshot.websocketTransport().ready());
        assertTrue(snapshot.collectorIngress().ready());
        assertTrue(snapshot.freshness().ready());
        assertTrue(snapshot.dqQuarantine().ready());
        assertTrue(snapshot.pipelineOutput().ready());
        assertTrue(snapshot.kafkaTopics().ready());
        assertTrue(snapshot.kafkaTopicContract().ready());
        assertTrue(snapshot.storageIdempotence().ready());
        assertTrue(snapshot.modelRegistry().ready());
        assertTrue(snapshot.schedulerCoordinator().ready());
        assertTrue(snapshot.failures().isEmpty());
    }

    @Test
    void evaluateShouldPassCollectorStandbyWhenLeaderIsNotRequired() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 0);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("leadershipEnabled", true);
        collectorStatus.put("leadershipStatus", "STANDBY");
        collectorStatus.put("collectorRole", "STANDBY");
        collectorStatus.put("collectorRuntimeActive", false);
        collectorStatus.put("isLeader", false);

        ReleaseGateFixture fixture = healthyReleaseGate(collectorStatus);

        ReleaseGateService.ReleaseGateSnapshot snapshot = fixture.service().evaluate();

        assertEquals("PASS", snapshot.status(), snapshot.failures().toString());
        assertTrue(snapshot.ready());
        assertTrue(snapshot.collectorIngress().ready());
        assertEquals("PASS_STANDBY", snapshot.collectorIngress().status());
        assertEquals("STANDBY", snapshot.collectorIngress().collectorRole());
        assertNull(snapshot.collectorIngress().droppedEvents());
        assertFalse(snapshot.failures().contains("collector.ingress"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"unavailable", "-1", "0.5"})
    void activeCollectorCannotPassWithUnknownDropCount(String droppedEvents) {
        Map<String, Object> status = new LinkedHashMap<>(Map.of(
                "collectorRuntimeActive", true, "collectorRole", "STANDALONE", "totalConnections", 2,
                "loadSheddingEnabled", true, "loadSheddingActive", false, "ingressPressureMode", false,
                "ingressPressureRatio", 0.0d, "throttledEvents", 0L, "coalescedEvents", 0L));
        if (droppedEvents != null) {
            status.put("droppedEvents", droppedEvents);
        }

        var result = healthyReleaseGate(status).service().evaluate();

        assertFalse(result.collectorIngress().ready());
        assertTrue(result.failures().contains("collector.ingress"));
        assertTrue(result.collectorIngress().reasons().contains("ingress_drop_count_unavailable"));
        assertNull(result.collectorIngress().droppedEvents());
    }

    @Test
    void activeCollectorRequiresPressureModeAndAcceptsOnlyMeasuredGuardEvidenceUnderPressure() {
        Map<String, Object> status = new LinkedHashMap<>(Map.of(
                "collectorRuntimeActive", true, "collectorRole", "STANDALONE", "totalConnections", 2,
                "loadSheddingEnabled", true, "loadSheddingActive", false,
                "ingressPressureMode", "malformed", "ingressPressureRatio", "NaN",
                "throttledEvents", 0.5d, "coalescedEvents", 0L, "droppedEvents", 0L));
        var missingMode = healthyReleaseGate(status).service().evaluate().collectorIngress();
        assertFalse(missingMode.ready());
        assertTrue(missingMode.reasons().contains("ingress_pressure_mode_unavailable"));
        assertNull(missingMode.ingressPressureMode());
        assertNull(missingMode.ingressPressureRatio());
        assertNull(missingMode.throttledEvents());
        assertEquals(0L, missingMode.coalescedEvents());
        assertEquals(0L, missingMode.droppedEvents());

        status.put("ingressPressureMode", true);
        status.put("coalescedEvents", 8L);
        var inactiveGuard = healthyReleaseGate(status).service().evaluate().collectorIngress();
        assertFalse(inactiveGuard.ready());
        assertTrue(inactiveGuard.reasons().contains("pressure_without_guard"));

        status.remove("loadSheddingActive");
        var missingGuard = healthyReleaseGate(status).service().evaluate().collectorIngress();
        assertFalse(missingGuard.ready());
        assertTrue(missingGuard.reasons().contains("pressure_guard_unavailable"));

        status.put("loadSheddingActive", true);
        assertTrue(healthyReleaseGate(status).service().evaluate().collectorIngress().ready());
    }

    @Test
    void unavailableCollectorStatusKeepsMeasurementsUnknownAndReturnsAGenericReason() {
        var fixture = healthyReleaseGate(Map.of());
        when(fixture.restTemplate().exchange(eq("http://collector/collector/status"), eq(HttpMethod.GET),
                isNull(), anyCollectorStatusType()))
                .thenThrow(new ResourceAccessException("synthetic private transport detail"))
                .thenReturn(ResponseEntity.noContent().build());

        for (int attempt = 0; attempt < 2; attempt++) {
            var result = fixture.service().evaluate().collectorIngress();
            assertFalse(result.ready());
            assertEquals(List.of("collector_status_unavailable"), result.reasons());
            assertNull(result.totalConnections());
            assertNull(result.ingressPressureMode());
            assertNull(result.ingressPressureRatio());
            assertNull(result.throttledEvents());
            assertNull(result.coalescedEvents());
            assertNull(result.droppedEvents());
        }
    }

    @Test
    void evaluateShouldFailWhenDqIncidentPrimaryEvidenceIsUnavailable() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 2);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("ingressPressureRatio", 0.0d);
        collectorStatus.put("throttledEvents", 0L);
        collectorStatus.put("coalescedEvents", 0L);
        collectorStatus.put("droppedEvents", 0L);

        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        KafkaTopicMonitorService kafkaTopicMonitorService = mock(KafkaTopicMonitorService.class);
        SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService = mock(SchedulerCoordinatorMonitorService.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService, healthyModelVersionRegistry(), dqIncidentMonitorService, restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        stubCanonicalSchema(repository);
        stubIdempotentEngines(repository);
        when(repository.countRowsLastSeconds("ads_dq_event_quarantine", "quarantined_at", 300)).thenReturn(0L);
        when(repository.queryMaxTime("ads_dq_event_quarantine", "quarantined_at")).thenReturn(null);
        stubBusinessOutputReady(repository);
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(true);
        long now = System.currentTimeMillis();
        when(flinkMonitorService.getJobStats()).thenReturn(Map.of(
                "status", "RUNNING",
                "checkpointCount", 2L,
                "lastCheckpointTime", now - 20_000L,
                "requiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "runningRequiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "requiredJobCheckpointCounts", Map.of(
                        "Kline Aggregation Job", 2L,
                        "Trade Ingest Job", 2L,
                        "DWD ETL Job", 2L),
                "requiredJobLastCheckpointTimes", Map.of(
                        "Kline Aggregation Job", now - 20_000L,
                        "Trade Ingest Job", now - 18_000L,
                        "DWD ETL Job", now - 19_000L)
        ));
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(healthyFreshnessSnapshots());
        when(kafkaTopicMonitorService.evaluate()).thenReturn(healthyKafkaTopics());
        when(schedulerCoordinatorMonitorService.evaluate()).thenReturn(healthySchedulerCoordinator());
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"websocket\":true}", HttpStatus.OK));
        stubCollectorStatus(restTemplate, collectorStatus);
        when(dqIncidentMonitorService.getCurrentSnapshot()).thenReturn(unknownDqIncidentSnapshot(now));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.ready());
        assertFalse(snapshot.dqQuarantine().ready());
        assertEquals("UNKNOWN", snapshot.dqQuarantine().incidentStatus());
        assertEquals("primaryEvidence=unavailable,error=clickhouse unavailable",
                snapshot.dqQuarantine().incidentReason());
        assertTrue(snapshot.dqQuarantine().reasons().contains("incidentStatus=UNKNOWN"));
        assertTrue(snapshot.dqQuarantine().reasons()
                .contains("incidentReason=primaryEvidence=unavailable,error=clickhouse unavailable"));
        assertTrue(snapshot.failures().contains("dq.quarantine"));
    }

    @Test
    void evaluateShouldFailLeaderCollectorWhenConnectionsAreMissing() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 0);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("ingressPressureRatio", 0.0d);
        collectorStatus.put("throttledEvents", 0L);
        collectorStatus.put("coalescedEvents", 0L);
        collectorStatus.put("droppedEvents", 0L);
        collectorStatus.put("leadershipEnabled", true);
        collectorStatus.put("leadershipStatus", "LEADER");
        collectorStatus.put("collectorRole", "LEADER");
        collectorStatus.put("collectorRuntimeActive", true);
        collectorStatus.put("isLeader", true);

        ReleaseGateFixture fixture = healthyReleaseGate(collectorStatus);

        ReleaseGateService.ReleaseGateSnapshot snapshot = fixture.service().evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.ready());
        assertFalse(snapshot.collectorIngress().ready());
        assertEquals("FAIL", snapshot.collectorIngress().status());
        assertTrue(snapshot.collectorIngress().reasons().contains("totalConnections=0"));
        assertTrue(snapshot.failures().contains("collector.ingress"));
    }

    @Test
    void evaluateShouldFailCollectorStandbyWhenLeaderIsRequired() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 0);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("ingressPressureRatio", 0.0d);
        collectorStatus.put("throttledEvents", 0L);
        collectorStatus.put("coalescedEvents", 0L);
        collectorStatus.put("droppedEvents", 0L);
        collectorStatus.put("leadershipEnabled", true);
        collectorStatus.put("leadershipStatus", "STANDBY");
        collectorStatus.put("collectorRole", "STANDBY");
        collectorStatus.put("collectorRuntimeActive", false);
        collectorStatus.put("isLeader", false);

        ReleaseGateFixture fixture = healthyReleaseGate(collectorStatus);
        ReflectionTestUtils.setField(fixture.service(), "collectorRequireLeader", true);

        ReleaseGateService.ReleaseGateSnapshot snapshot = fixture.service().evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.collectorIngress().ready());
        assertEquals("FAIL", snapshot.collectorIngress().status());
        assertTrue(snapshot.collectorIngress().reasons().contains("collectorRole=STANDBY:leader_required"));
        assertTrue(snapshot.failures().contains("collector.ingress"));
    }

    @Test
    void evaluateShouldFailWhenLegacySchemaAndCheckpointStateDriftExist() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        KafkaTopicMonitorService kafkaTopicMonitorService = mock(KafkaTopicMonitorService.class);
        SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService = mock(SchedulerCoordinatorMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService, healthyModelVersionRegistry(), healthyDqIncidentMonitorService(), restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        when(repository.queryTableColumns("dws_kline_1m")).thenReturn(List.of(
                "std_symbol", "open_time", "close_time", "open", "high",
                "low", "close", "volume", "quote_volume"));
        when(repository.queryTableColumns("ads_feature_snapshot_1m")).thenReturn(List.of(
                "std_symbol", "snapshot_time", "rsi", "macd", "vol", "trend"));
        when(repository.queryTableColumns("ads_model_signal_1m")).thenReturn(modelSignalColumns());
        when(repository.queryTableColumns("ads_model_decision_publication")).thenReturn(modelPublicationColumns());
        when(repository.queryTableColumns("ads_model_active_decision")).thenReturn(activeModelSignalColumns());
        when(repository.queryTableColumns("ads_signal_outcome_eval_1m")).thenReturn(signalOutcomeColumns());
        when(repository.queryTableColumns("ads_decision_trace_event")).thenReturn(decisionTraceEventColumns());
        when(repository.queryTableColumns("ads_decision_quality_fact")).thenReturn(decisionQualityFactColumns());
        when(repository.queryTableColumns("ads_decision_quality_horizon_fact"))
                .thenReturn(decisionQualityHorizonFactColumns());
        when(repository.queryTableColumns("ads_paper_trading_fixed_horizon_outcome_1m"))
                .thenReturn(paperTradingFixedHorizonOutcomeColumns());
        when(repository.queryTableColumns("ods_onchain_transfer_raw")).thenReturn(odsOnchainTransferColumns());
        when(repository.queryTableColumns("dwd_onchain_transfer_norm")).thenReturn(dwdOnchainTransferColumns());
        when(repository.queryTableColumns("dws_onchain_exchange_flow_1h")).thenReturn(dwsOnchainFlowColumns());
        when(repository.queryTableColumns("ads_onchain_exchange_flow_1h")).thenReturn(adsOnchainFlowColumns());
        when(repository.countRowsLastSeconds("ads_dq_event_quarantine", "quarantined_at", 300)).thenReturn(77L);
        when(repository.queryMaxTime("ads_dq_event_quarantine", "quarantined_at"))
                .thenReturn(LocalDateTime.now().minusSeconds(30));
        stubBusinessOutputReady(repository);
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(false);

        long now = System.currentTimeMillis();
        Map<String, Object> flinkStats = new LinkedHashMap<>();
        flinkStats.put("status", "DEGRADED");
        flinkStats.put("requiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"));
        flinkStats.put("runningRequiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job"));
        flinkStats.put("requiredJobCheckpointCounts", Map.of("Kline Aggregation Job", 1L, "Trade Ingest Job", 0L));
        flinkStats.put("requiredJobLastCheckpointTimes", Map.of(
                "Kline Aggregation Job", now - (ReleaseGateService.MAX_CHECKPOINT_AGE_MS + 5_000L)));
        when(flinkMonitorService.getJobStats()).thenReturn(flinkStats);
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(Map.of(
                "trade_details", new LatencyMonitorService.LatencySnapshot(
                        "trade_details", "event_time", Instant.now().minusSeconds(1_200L), 1_200L, "STALE")
        ));
        when(kafkaTopicMonitorService.evaluate()).thenReturn(unhealthyKafkaTopics());
        when(schedulerCoordinatorMonitorService.evaluate()).thenReturn(unhealthySchedulerCoordinator());
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"origins\":[\"*\"]}", HttpStatus.OK));
        stubCollectorStatus(restTemplate, Map.of(
                        "totalConnections", 0,
                        "loadSheddingEnabled", false,
                        "loadSheddingActive", false,
                        "ingressPressureMode", true,
                        "ingressPressureRatio", 0.96d,
                        "throttledEvents", 0L,
                        "coalescedEvents", 0L,
                        "droppedEvents", 0L
                ));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.ready());
        assertFalse(snapshot.schemaReady());
        assertEquals(List.of("trades", "version", "source_times", "source_revisions"),
                snapshot.schemaTables().get("dws_kline_1m").missingColumns());
        assertEquals(List.of("snapshot_time"), snapshot.schemaTables().get("ads_feature_snapshot_1m").legacyColumns());
        assertFalse(snapshot.backtestPersistence().ready());
        assertFalse(snapshot.flinkCheckpoint().ready());
        assertFalse(snapshot.websocketTransport().ready());
        assertFalse(snapshot.collectorIngress().ready());
        assertFalse(snapshot.freshness().ready());
        assertFalse(snapshot.dqQuarantine().ready());
        assertTrue(snapshot.pipelineOutput().ready());
        assertFalse(snapshot.kafkaTopics().ready());
        assertFalse(snapshot.schedulerCoordinator().ready());
        assertTrue(snapshot.flinkCheckpoint().reasons().stream().anyMatch(reason -> reason.contains("missingRequiredJobs")));
        assertTrue(snapshot.flinkCheckpoint().reasons().contains("requiredJobsWithoutCheckpoint=Trade Ingest Job"));
        assertTrue(snapshot.failures().contains("schema:dws_kline_1m"));
        assertTrue(snapshot.failures().contains("schema:ads_feature_snapshot_1m"));
        assertTrue(snapshot.failures().contains("backtest_runs.result_json"));
        assertTrue(snapshot.failures().contains("flink.checkpoint"));
        assertTrue(snapshot.failures().contains("websocket.transport"));
        assertTrue(snapshot.failures().contains("collector.ingress"));
        assertTrue(snapshot.failures().contains("freshness"));
        assertTrue(snapshot.failures().contains("dq.quarantine"));
        assertTrue(snapshot.failures().contains("kafka.topics"));
        assertTrue(snapshot.failures().contains("scheduler.coordinator"));
    }

    @Test
    void evaluateShouldFailWhenDroppedEventsAreReported() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        KafkaTopicMonitorService kafkaTopicMonitorService = mock(KafkaTopicMonitorService.class);
        SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService = mock(SchedulerCoordinatorMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService, healthyModelVersionRegistry(), healthyDqIncidentMonitorService(), restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        stubCanonicalSchema(repository);
        stubIdempotentEngines(repository);
        when(repository.countRowsLastSeconds("ads_dq_event_quarantine", "quarantined_at", 300)).thenReturn(0L);
        when(repository.queryMaxTime("ads_dq_event_quarantine", "quarantined_at")).thenReturn(null);
        stubBusinessOutputReady(repository);
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(true);
        long now = System.currentTimeMillis();
        when(flinkMonitorService.getJobStats()).thenReturn(Map.of(
                "status", "RUNNING",
                "checkpointCount", 2L,
                "lastCheckpointTime", now - 20_000L,
                "requiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "runningRequiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "requiredJobCheckpointCounts", Map.of(
                        "Kline Aggregation Job", 2L,
                        "Trade Ingest Job", 2L,
                        "DWD ETL Job", 2L),
                "requiredJobLastCheckpointTimes", Map.of(
                        "Kline Aggregation Job", now - 20_000L,
                        "Trade Ingest Job", now - 18_000L,
                        "DWD ETL Job", now - 19_000L)
        ));
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(healthyFreshnessSnapshots());
        when(kafkaTopicMonitorService.evaluate()).thenReturn(healthyKafkaTopics());
        when(schedulerCoordinatorMonitorService.evaluate()).thenReturn(healthySchedulerCoordinator());
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"websocket\":true}", HttpStatus.OK));
        stubCollectorStatus(restTemplate, Map.of(
                        "totalConnections", 2,
                        "loadSheddingEnabled", true,
                        "loadSheddingActive", false,
                        "ingressPressureMode", true,
                        "ingressPressureRatio", 0.92d,
                        "throttledEvents", 0L,
                        "coalescedEvents", 0L,
                        "droppedEvents", 12L
                ));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertFalse(snapshot.collectorIngress().ready());
        assertTrue(snapshot.collectorIngress().reasons().stream()
                .anyMatch(reason -> reason.startsWith("ingress_dropped_events=")));
    }

    @Test
    void evaluateShouldFailWhenCurrentTradeSourceTopicIsNotHealthy() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        KafkaTopicMonitorService kafkaTopicMonitorService = mock(KafkaTopicMonitorService.class);
        SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService = mock(SchedulerCoordinatorMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService, healthyModelVersionRegistry(), healthyDqIncidentMonitorService(), restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        stubCanonicalSchema(repository);
        stubIdempotentEngines(repository);
        stubBusinessOutputReady(repository);
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(true);
        long now = System.currentTimeMillis();
        when(flinkMonitorService.getJobStats()).thenReturn(Map.of(
                "status", "RUNNING",
                "checkpointCount", 2L,
                "lastCheckpointTime", now - 20_000L,
                "requiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "runningRequiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "requiredJobCheckpointCounts", Map.of(
                        "Kline Aggregation Job", 2L,
                        "Trade Ingest Job", 2L,
                        "DWD ETL Job", 2L),
                "requiredJobLastCheckpointTimes", Map.of(
                        "Kline Aggregation Job", now - 20_000L,
                        "Trade Ingest Job", now - 18_000L,
                        "DWD ETL Job", now - 19_000L)
        ));
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(healthyFreshnessSnapshots());
        when(kafkaTopicMonitorService.evaluate()).thenReturn(unhealthyKafkaTopics());
        when(schedulerCoordinatorMonitorService.evaluate()).thenReturn(healthySchedulerCoordinator());
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"websocket\":true}", HttpStatus.OK));
        stubCollectorStatus(restTemplate, Map.of(
                        "totalConnections", 2,
                        "loadSheddingEnabled", true,
                        "loadSheddingActive", false,
                        "ingressPressureMode", false,
                        "ingressPressureRatio", 0.18d,
                        "throttledEvents", 0L,
                        "coalescedEvents", 0L,
                        "droppedEvents", 0L
                ));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertFalse(snapshot.ready());
        assertFalse(snapshot.kafkaTopics().ready());
        assertTrue(snapshot.kafkaTopics().staleRequiredTopics().contains("crypto-trades-dwd"));
        assertTrue(snapshot.failures().contains("kafka.topics"));
    }

    @Test
    void evaluateShouldFailWhenCollectorLoadProfileRollbackLeavesRuntimeInconsistent() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 2);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("ingressPressureRatio", 0.0d);
        collectorStatus.put("throttledEvents", 0L);
        collectorStatus.put("coalescedEvents", 0L);
        collectorStatus.put("droppedEvents", 0L);
        collectorStatus.put("loadProfileApply", Map.of(
                "outcome", "rollback_failed",
                "runtimeConsistent", false,
                "desiredApplied", false,
                "originalFailureStage", "target_commit",
                "rollbackFailureStage", "rollback_switch",
                "observedAt", System.currentTimeMillis()));

        ReleaseGateFixture fixture = healthyReleaseGate(collectorStatus);

        ReleaseGateService.ReleaseGateSnapshot snapshot = fixture.service().evaluate();

        assertFalse(snapshot.ready());
        assertFalse(snapshot.collectorIngress().ready());
        assertEquals("rollback_failed", snapshot.collectorIngress().loadProfile().outcome());
        assertFalse(snapshot.collectorIngress().loadProfile().runtimeConsistent());
        assertTrue(snapshot.collectorIngress().reasons()
                .contains("load_profile_runtime_inconsistent:rollback_switch"));
        assertTrue(snapshot.failures().contains("collector.ingress"));
    }

    @Test
    void evaluateShouldFailWhenFlinkRunsButBusinessOutputOrAggregationReconciliationBreaks() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 2);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("ingressPressureRatio", 0.0d);
        collectorStatus.put("throttledEvents", 0L);
        collectorStatus.put("coalescedEvents", 0L);
        collectorStatus.put("droppedEvents", 0L);

        ReleaseGateFixture fixture = healthyReleaseGate(collectorStatus);
        LocalDateTime dwdLatest = LocalDateTime.of(2026, 6, 18, 1, 30);
        LocalDateTime klineLatest = LocalDateTime.of(2026, 6, 18, 1, 20);
        when(fixture.repository().countRowsLastSeconds("dwd_trade_norm", "event_time", 300)).thenReturn(20L);
        when(fixture.repository().countRowsLastSeconds("dws_kline_1m", "close_time", 300)).thenReturn(0L);
        when(fixture.repository().queryMaxTime("dwd_trade_norm", "event_time")).thenReturn(dwdLatest);
        when(fixture.repository().queryMaxTime("dws_kline_1m", "close_time")).thenReturn(klineLatest);

        ReleaseGateService.ReleaseGateSnapshot snapshot = fixture.service().evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.ready());
        assertFalse(snapshot.pipelineOutput().ready());
        assertEquals(20L, snapshot.pipelineOutput().dwdTradeRows());
        assertEquals(0L, snapshot.pipelineOutput().kline1mRows());
        assertEquals(600L, snapshot.pipelineOutput().aggregationLagSeconds());
        assertTrue(snapshot.pipelineOutput().reasons().contains("dws_kline_1m.noRecentRows"));
        assertTrue(snapshot.pipelineOutput().reasons().contains("aggregationLagSeconds=600/180"));
        assertTrue(snapshot.failures().contains("pipeline.output"));
    }

    @Test
    void evaluateShouldFailWhenModelRegistryMetadataIsIncomplete() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 2);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("ingressPressureRatio", 0.0d);
        collectorStatus.put("throttledEvents", 0L);
        collectorStatus.put("coalescedEvents", 0L);
        collectorStatus.put("droppedEvents", 0L);

        ReleaseGateFixture fixture = healthyReleaseGate(collectorStatus, incompleteModelVersionRegistry());

        ReleaseGateService.ReleaseGateSnapshot snapshot = fixture.service().evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.ready());
        assertFalse(snapshot.modelRegistry().ready());
        assertTrue(snapshot.failures().contains("model.registry"));
        assertTrue(snapshot.modelRegistry().reasons().stream()
                .anyMatch(reason -> reason.contains("baseline.modelVersion")));
    }

    @Test
    void evaluateShouldFailWhenPhysicalModelRegistryCannotBeRead() {
        Map<String, Object> collectorStatus = new LinkedHashMap<>();
        collectorStatus.put("totalConnections", 2);
        collectorStatus.put("loadSheddingEnabled", true);
        collectorStatus.put("loadSheddingActive", false);
        collectorStatus.put("ingressPressureMode", false);
        collectorStatus.put("ingressPressureRatio", 0.0d);
        collectorStatus.put("throttledEvents", 0L);
        collectorStatus.put("coalescedEvents", 0L);
        collectorStatus.put("droppedEvents", 0L);
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        when(entryMapper.selectList(any())).thenThrow(new IllegalStateException("model_registry_entries missing"));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ReleaseGateFixture fixture = healthyReleaseGate(collectorStatus, registry);

        ReleaseGateService.ReleaseGateSnapshot snapshot = fixture.service().evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.ready());
        assertFalse(snapshot.modelRegistry().ready());
        assertTrue(snapshot.failures().contains("model.registry"));
        assertTrue(snapshot.modelRegistry().reasons().contains("physicalRegistry.readFailed"));
    }

    private Map<String, LatencyMonitorService.LatencySnapshot> healthyFreshnessSnapshots() {
        Instant now = Instant.now().minusSeconds(30);
        return Map.of(
                "trade_details", new LatencyMonitorService.LatencySnapshot(
                        "trade_details", "event_time", now, 30L, "HEALTHY"),
                "ods_trade_raw", new LatencyMonitorService.LatencySnapshot(
                        "ods_trade_raw", "event_time", now, 30L, "HEALTHY"),
                "dwd_trade_norm", new LatencyMonitorService.LatencySnapshot(
                        "dwd_trade_norm", "event_time", now, 30L, "HEALTHY"),
                "kline_data", new LatencyMonitorService.LatencySnapshot(
                        "kline_data", "close_time", now, 30L, "HEALTHY"),
                "dws_kline_1m", new LatencyMonitorService.LatencySnapshot(
                        "dws_kline_1m", "close_time", now, 30L, "HEALTHY"),
                "dws_fused_ticker_1s", new LatencyMonitorService.LatencySnapshot(
                        "dws_fused_ticker_1s", "ts", now, 30L, "HEALTHY"),
                "ads_feature_snapshot_1m", new LatencyMonitorService.LatencySnapshot(
                        "ads_feature_snapshot_1m", "ts", now, 30L, "HEALTHY")
        );
    }

    private void stubCanonicalSchema(StorageStatsRepository repository) {
        when(repository.queryTableColumns("dws_fused_ticker_1s")).thenReturn(List.of(
                "std_symbol", "fused_price", "source_prices", "source_weights", "confidence", "ts"));
        when(repository.queryTableColumns("dws_kline_1m")).thenReturn(List.of(
                "std_symbol", "open_time", "close_time", "open", "high",
                "low", "close", "volume", "quote_volume", "trades", "version", "source_times", "source_revisions"));
        when(repository.queryTableColumns("ads_feature_snapshot_1m")).thenReturn(featureSnapshotColumns());
        when(repository.queryTableColumns("ads_feature_publication")).thenReturn(List.of("fact_id", "feature_ts", "acknowledged_at"));
        when(repository.queryTableColumns("market_data_source_binding"))
                .thenReturn(List.of("pipeline", "topic", "topic_id", "partitions", "contract_version"));
        when(repository.queryTableColumns("ads_model_signal_1m")).thenReturn(modelSignalColumns());
        when(repository.queryTableColumns("ads_model_decision_publication")).thenReturn(modelPublicationColumns());
        when(repository.queryTableColumns("ads_model_active_decision")).thenReturn(activeModelSignalColumns());
        when(repository.queryTableColumns("ads_signal_outcome_eval_1m")).thenReturn(signalOutcomeColumns());
        when(repository.queryTableColumns("ads_decision_trace_event")).thenReturn(decisionTraceEventColumns());
        when(repository.queryTableColumns("ads_decision_quality_fact")).thenReturn(decisionQualityFactColumns());
        when(repository.queryTableColumns("ads_decision_quality_horizon_fact"))
                .thenReturn(decisionQualityHorizonFactColumns());
        when(repository.queryTableColumns("ads_paper_trading_fixed_horizon_outcome_1m"))
                .thenReturn(paperTradingFixedHorizonOutcomeColumns());
        when(repository.queryTableColumns("ods_onchain_transfer_raw")).thenReturn(odsOnchainTransferColumns());
        when(repository.queryTableColumns("dwd_onchain_transfer_norm")).thenReturn(dwdOnchainTransferColumns());
        when(repository.queryTableColumns("dws_onchain_exchange_flow_1h")).thenReturn(dwsOnchainFlowColumns());
        when(repository.queryTableColumns("ads_onchain_exchange_flow_1h")).thenReturn(adsOnchainFlowColumns());
    }

    private List<String> featureSnapshotColumns() {
        return List.of(
                "std_symbol", "timeframe", "ts", "rsi", "macd", "vol", "trend",
                "feature_version", "source_window_start", "source_window_end",
                "lookback_bars", "feature_set_hash", "closed_at", "available_at", "feature_spec_digest", "source_revisions", "fact_id");
    }

    private List<String> modelSignalColumns() {
        return List.of(
                "std_symbol", "timeframe", "ts", "model_name", "signal", "score",
                "model_version", "feature_version", "feature_ts", "training_window", "decision_id", "decided_at", "evaluation_ts",
                "snapshot_digest", "input_json", "publication_required");
    }

    private List<String> modelPublicationColumns() {
        return List.of("std_symbol", "decision_id", "decision_ts", "acknowledged_at");
    }

    private List<String> activeModelSignalColumns() {
        return List.of(
                "std_symbol", "timeframe", "ts", "model_name", "signal", "score",
                "gate_status", "gate_action", "recommendation_status",
                "model_version", "feature_version", "feature_ts", "training_window", "decision_id", "decided_at", "evaluation_ts", "snapshot_digest", "input_json");
    }

    private List<String> signalOutcomeColumns() {
        return List.of(
                "std_symbol", "timeframe", "signal_ts", "model_name", "signal", "score",
                "horizon_minutes", "evaluated_at", "entry_price", "exit_price",
                "return_bps", "aligned_return_bps", "max_adverse_excursion_bps", "outcome", "model_version", "feature_version", "decision_id", "decided_at", "evaluation_ts");
    }

    private List<String> decisionTraceEventColumns() {
        return List.of(
                "tenant_id", "event_time", "event_type", "decision_trace_id", "decision_source",
                "event_role", "alert_id", "symbol", "decision_trigger_ts_ms",
                "feedback_action", "outcome_mode", "risk_metric_type",
                "outcome_provenance", "advisory_only",
                "account_id", "feed_mode", "data_source", "data_freshness_ms",
                "last_bar_ts_ms",
                "signal", "signal_source", "strategy_type", "timeframe",
                "outcome_return_pct", "outcome_max_drawdown_pct", "outcome_win_rate_pct",
                "outcome_trade_count", "outcome_final_capital",
                "outcome_horizon_minutes", "outcome_return_bps", "outcome_aligned_return_bps",
                "outcome_max_adverse_excursion_bps", "outcome_label", "outcome_evaluated_at_ms");
    }

    private List<String> decisionQualityFactColumns() {
        return List.of(
                "tenant_id", "decision_trace_id", "decision_source", "symbol", "alert_id",
                "first_event_time", "last_event_time", "decision_trigger_ts_ms",
                "suggestion_event_count", "feedback_event_count", "evidence_interaction_count",
                "has_suggestion", "has_feedback", "has_evidence_interaction", "has_outcome",
                "feedback_action", "outcome_mode", "risk_metric_type",
                "outcome_provenance", "advisory_only",
                "account_id", "feed_mode", "data_source", "data_freshness_ms",
                "last_bar_ts_ms",
                "signal", "signal_source", "strategy_type", "timeframe",
                "outcome_return_pct", "outcome_max_drawdown_pct", "outcome_win_rate_pct",
                "outcome_trade_count", "outcome_final_capital",
                "outcome_horizon_minutes", "outcome_return_bps", "outcome_aligned_return_bps",
                "outcome_max_adverse_excursion_bps", "outcome_label", "outcome_evaluated_at_ms");
    }

    private List<String> decisionQualityHorizonFactColumns() {
        return List.of(
                "tenant_id", "decision_trace_id", "decision_source", "symbol", "decision_trigger_ts_ms",
                "account_id", "feed_mode", "signal", "signal_source", "strategy_type", "timeframe",
                "outcome_horizon_minutes", "outcome_return_bps", "outcome_aligned_return_bps",
                "outcome_max_adverse_excursion_bps", "outcome_label", "outcome_mode",
                "risk_metric_type", "outcome_provenance", "outcome_evaluated_at_ms");
    }

    private List<String> paperTradingFixedHorizonOutcomeColumns() {
        return List.of(
                "tenant_id", "decision_trace_id", "symbol", "account_id", "feed_mode",
                "signal", "signal_source", "strategy_type", "timeframe",
                "horizon_minutes", "decision_trigger_ts_ms", "entry_time", "exit_time",
                "entry_price", "exit_price", "return_bps", "aligned_return_bps",
                "max_adverse_excursion_bps", "outcome_label", "outcome_mode",
                "risk_metric_type", "outcome_provenance", "evaluated_at");
    }

    private List<String> odsOnchainTransferColumns() {
        return List.of(
                "chain", "tx_hash", "log_index", "asset", "block_time", "ingest_time",
                "from_address", "to_address", "amount", "amount_usd", "source", "raw_json");
    }

    private List<String> dwdOnchainTransferColumns() {
        return List.of(
                "chain", "tx_hash", "log_index", "asset", "std_symbol", "block_time", "ingest_time",
                "from_address", "to_address", "from_label", "to_label", "direction",
                "amount", "amount_usd", "confidence", "source");
    }

    private List<String> dwsOnchainFlowColumns() {
        return List.of(
                "std_symbol", "chain", "window_start", "inflow_usd", "outflow_usd", "netflow_usd",
                "transfer_count", "whale_count", "source_count");
    }

    private List<String> adsOnchainFlowColumns() {
        return List.of(
                "std_symbol", "window_start", "inflow_usd", "outflow_usd", "netflow_usd",
                "netflow_signal", "whale_count", "transfer_count", "top_chain", "confidence");
    }

    private ReleaseGateFixture healthyReleaseGate(Map<String, Object> collectorStatus) {
        return healthyReleaseGate(collectorStatus, healthyModelVersionRegistry());
    }

    private ReleaseGateFixture healthyReleaseGate(
            Map<String, Object> collectorStatus,
            ModelVersionRegistry modelVersionRegistry) {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        KafkaTopicMonitorService kafkaTopicMonitorService = mock(KafkaTopicMonitorService.class);
        SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService = mock(SchedulerCoordinatorMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService, modelVersionRegistry, healthyDqIncidentMonitorService(), restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        stubCanonicalSchema(repository);
        stubIdempotentEngines(repository);
        when(repository.countRowsLastSeconds("ads_dq_event_quarantine", "quarantined_at", 300)).thenReturn(0L);
        when(repository.queryMaxTime("ads_dq_event_quarantine", "quarantined_at")).thenReturn(null);
        stubBusinessOutputReady(repository);
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(true);
        long now = System.currentTimeMillis();
        when(flinkMonitorService.getJobStats()).thenReturn(Map.of(
                "status", "RUNNING",
                "checkpointCount", 2L,
                "lastCheckpointTime", now - 20_000L,
                "requiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "runningRequiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"),
                "requiredJobCheckpointCounts", Map.of(
                        "Kline Aggregation Job", 2L,
                        "Trade Ingest Job", 2L,
                        "DWD ETL Job", 2L),
                "requiredJobLastCheckpointTimes", Map.of(
                        "Kline Aggregation Job", now - 20_000L,
                        "Trade Ingest Job", now - 18_000L,
                        "DWD ETL Job", now - 19_000L)
        ));
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(healthyFreshnessSnapshots());
        when(kafkaTopicMonitorService.evaluate()).thenReturn(healthyKafkaTopics());
        when(schedulerCoordinatorMonitorService.evaluate()).thenReturn(healthySchedulerCoordinator());
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"websocket\":true}", HttpStatus.OK));
        stubCollectorStatus(restTemplate, collectorStatus);
        return new ReleaseGateFixture(service, repository, restTemplate, flinkMonitorService);
    }

    @Test
    void missingIncompleteAndRolledBackApplicationsCannotPassTheLeaderReleaseGate() {
        Object[] receipts = {null, Map.of(), Map.of("outcome", "rolled_back", "runtimeConsistent", true,
                "desiredApplied", false, "originalFailureStage", "target_switch", "rollbackFailureStage", "",
                "observedAt", System.currentTimeMillis())};
        for (Object receipt : receipts) {
            Map<String, Object> status = new LinkedHashMap<>(Map.of("totalConnections", 2,
                    "loadSheddingEnabled", true, "loadSheddingActive", false, "ingressPressureMode", false,
                    "ingressPressureRatio", 0.0d, "throttledEvents", 0L, "coalescedEvents", 0L, "droppedEvents", 0L));
            status.put("loadProfileApply", receipt);
            var result = healthyReleaseGate(status).service().evaluate();
            assertFalse(result.collectorIngress().ready());
            assertFalse(result.collectorIngress().loadProfile().desiredApplied());
            assertTrue(result.collectorIngress().reasons().contains("load_profile_target_not_applied"));
        }
    }

    private void stubCollectorStatus(RestTemplate restTemplate, Map<String, Object> body) {
        Map<String, Object> status = new LinkedHashMap<>(body);
        status.putIfAbsent("loadProfileObservationCurrent", true);
        if (!status.containsKey("loadProfileApply")) status.put("loadProfileApply", Map.of(
                "outcome", "applied", "runtimeConsistent", true, "desiredApplied", true,
                "originalFailureStage", "", "rollbackFailureStage", "", "observedAt", System.currentTimeMillis()));
        when(restTemplate.exchange(
                eq("http://collector/collector/status"),
                eq(HttpMethod.GET),
                isNull(),
                anyCollectorStatusType())).thenReturn(new ResponseEntity<>(status, HttpStatus.OK));
    }

    private ParameterizedTypeReference<Map<String, Object>> anyCollectorStatusType() {
        return any();
    }

    private void stubIdempotentEngines(StorageStatsRepository repository) {
        when(repository.queryTableEngine(anyString())).thenReturn("ReplacingMergeTree");
        for (String table : List.of("ads_feature_snapshot_1m", "dws_kline_5m", "dws_kline_15m", "dws_kline_1h")) {
            when(repository.queryTableEngine(table)).thenReturn("MergeTree");
            when(repository.queryTableEngine(com.crypto.common.constants.MarketDataTables.currentView(table).orElseThrow()))
                    .thenReturn("View");
        }
    }

    private void stubBusinessOutputReady(StorageStatsRepository repository) {
        LocalDateTime latestDwd = LocalDateTime.of(2026, 6, 18, 1, 30);
        LocalDateTime latestKline = LocalDateTime.of(2026, 6, 18, 1, 29);
        when(repository.countRowsLastSeconds("dwd_trade_norm", "event_time", 300)).thenReturn(120L);
        when(repository.countRowsLastSeconds("dws_kline_1m", "close_time", 300)).thenReturn(15L);
        when(repository.queryMaxTime("dwd_trade_norm", "event_time")).thenReturn(latestDwd);
        when(repository.queryMaxTime("dws_kline_1m", "close_time")).thenReturn(latestKline);
    }

    private ModelVersionRegistry healthyModelVersionRegistry() {
        return new ModelVersionRegistry(new ModelProperties());
    }

    private ModelVersionRegistry incompleteModelVersionRegistry() {
        ModelProperties properties = new ModelProperties();
        properties.setBaselineModelVersion("");
        properties.setCanaryTrainingWindow("");
        properties.setFeatureTimeframes(List.of("1m", "unsafe/window"));
        return new ModelVersionRegistry(properties);
    }

    private DqIncidentMonitorService healthyDqIncidentMonitorService() {
        DqIncidentMonitorService service = mock(DqIncidentMonitorService.class);
        long now = System.currentTimeMillis();
        when(service.getCurrentSnapshot()).thenReturn(new DqIncidentMonitorService.DqIncidentSnapshot(
                "PASS",
                false,
                "INFO",
                "stable",
                15,
                10L,
                50L,
                0L,
                0L,
                0L,
                null,
                0.0d,
                0.0d,
                "HEALTHY",
                1.0d,
                0.8d,
                3,
                0,
                3,
                "",
                0L,
                "",
                0L,
                List.of(),
                List.of(),
                List.of(),
                now));
        return service;
    }

    private record ReleaseGateFixture(
            ReleaseGateService service, StorageStatsRepository repository, RestTemplate restTemplate,
            FlinkMonitorService flinkMonitorService) {}

    private KafkaTopicMonitorService.TopicHealthSnapshot healthyKafkaTopics() {
        long now = System.currentTimeMillis();
        return new KafkaTopicMonitorService.TopicHealthSnapshot(
                "PASS",
                true,
                "crypto-trades-dwd",
                Set.of("crypto-trades", "crypto-trades-dwd"),
                Map.of(
                        "crypto-trades", new KafkaTopicMonitorService.TopicSnapshot(
                                "crypto-trades", true, true, true, 100L, 12.5d, now - 10_000L, 10_000L, "RUNNING", "CollectorService"),
                        "crypto-trades-dwd", new KafkaTopicMonitorService.TopicSnapshot(
                                "crypto-trades-dwd", true, true, true, 95L, 11.7d, now - 8_000L, 8_000L, "RUNNING", "DwdEtlJob"),
                        "crypto-alerts", new KafkaTopicMonitorService.TopicSnapshot(
                                "crypto-alerts", false, true, true, 12L, 0.8d, now - 6_000L, 6_000L, "RUNNING", "KlineAggregationJob")
                ),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
    }

    private KafkaTopicMonitorService.TopicHealthSnapshot unhealthyKafkaTopics() {
        long now = System.currentTimeMillis();
        return new KafkaTopicMonitorService.TopicHealthSnapshot(
                "FAIL",
                false,
                "crypto-trades-dwd",
                Set.of("crypto-trades", "crypto-trades-dwd"),
                Map.of(
                        "crypto-trades", new KafkaTopicMonitorService.TopicSnapshot(
                                "crypto-trades", true, true, true, 100L, 12.5d, now - 10_000L, 10_000L, "RUNNING", "CollectorService"),
                        "crypto-trades-dwd", new KafkaTopicMonitorService.TopicSnapshot(
                                "crypto-trades-dwd", true, true, false, 95L, 0.0d, now - 500_000L, 500_000L, "STALE", "DwdEtlJob")
                ),
                List.of(),
                List.of("crypto-trades-dwd"),
                List.of(),
                List.of("staleTopic=crypto-trades-dwd:500000ms")
        );
    }

    private SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot healthySchedulerCoordinator() {
        return new SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot(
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
                List.of(new SchedulerCoordinatorMonitorService.JobLockSnapshot(
                        "feature-snapshot-build",
                        "IDLE",
                        false,
                        "redis",
                        "",
                        "",
                        0L,
                        -1L,
                        -1L,
                        0L,
                        0L,
                        0,
                        "",
                        false,
                        0L,
                        false,
                        0L,
                        "",
                        false,
                        "no active lock")),
                List.of()
        );
    }

    private SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot unhealthySchedulerCoordinator() {
        return new SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot(
                "DEGRADED",
                false,
                "redis",
                "LOCAL_FALLBACK",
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
                System.currentTimeMillis() - 1_000L,
                1_000L,
                "strategy-monitor",
                "redis down",
                1L,
                List.of("strategy-monitor"),
                0L,
                List.of(new SchedulerCoordinatorMonitorService.JobLockSnapshot(
                        "strategy-monitor",
                        "IDLE",
                        false,
                        "redis",
                        "",
                        "",
                        0L,
                        -1L,
                        -1L,
                        0L,
                        0L,
                        0,
                        "",
                        false,
                        0L,
                        false,
                        0L,
                        "",
                        false,
                        "no active lock")),
                List.of("recentLocalFallback=strategy-monitor")
        );
    }

    private DqIncidentMonitorService.DqIncidentSnapshot unknownDqIncidentSnapshot(long now) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                "UNKNOWN",
                false,
                "MEDIUM",
                "primaryEvidence=unavailable,error=clickhouse unavailable",
                15,
                10L,
                50L,
                0L,
                0L,
                0L,
                null,
                0.0d,
                0.0d,
                "UNKNOWN",
                0.0d,
                0.8d,
                0,
                0,
                0,
                "EVIDENCE_UNAVAILABLE",
                0L,
                "",
                0L,
                List.of(),
                List.of(),
                List.of("primaryEvidence=unavailable,error=clickhouse unavailable"),
                now);
    }

    @Test
    void readinessSnapshotsDoNotShareMutableCollectionContainers() {
        var columns = new java.util.ArrayList<>(List.of("event_id"));
        var check = new ReleaseGateService.SchemaTableCheck(true, columns, columns, List.of(), List.of());
        columns.clear();
        assertEquals(List.of("event_id"), check.expectedColumns());
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> check.actualColumns().clear());
        var topics = new LinkedHashMap<String, KafkaTopicMonitorService.TopicSnapshot>();
        var snapshot = new KafkaTopicMonitorService.TopicHealthSnapshot("PASS", true, "trades", Set.of(),
                topics, List.of(), List.of(), List.of(), List.of());
        topics.put("late", null);
        assertTrue(snapshot.topics().isEmpty());
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> snapshot.reasons().add("mutated"));
    }

}
