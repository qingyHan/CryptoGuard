package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.BacktestRunSchemaSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReleaseGateServiceTest {

    @Test
    void evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        when(repository.queryTableColumns("dws_kline_1m")).thenReturn(List.of(
                "std_symbol", "open_time", "close_time", "open", "high",
                "low", "close", "volume", "quote_volume", "trades"));
        when(repository.queryTableColumns("ads_feature_snapshot_1m")).thenReturn(List.of(
                "std_symbol", "ts", "rsi", "macd", "vol", "trend"));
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
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"websocket\":true}", HttpStatus.OK));
        when(restTemplate.getForEntity("http://collector/collector/status", Map.class))
                .thenReturn(new ResponseEntity<>(Map.of(
                        "totalConnections", 3,
                        "loadSheddingEnabled", true,
                        "loadSheddingActive", false,
                        "ingressPressureMode", false,
                        "ingressPressureRatio", 0.21d,
                        "throttledEvents", 0L,
                        "coalescedEvents", 0L,
                        "droppedEvents", 0L
                ), HttpStatus.OK));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertEquals("PASS", snapshot.status());
        assertTrue(snapshot.ready());
        assertTrue(snapshot.schemaReady());
        assertTrue(snapshot.schemaTables().get("ads_feature_snapshot_1m").ready());
        assertTrue(snapshot.backtestPersistence().ready());
        assertTrue(snapshot.flinkCheckpoint().ready());
        assertTrue(snapshot.websocketTransport().ready());
        assertTrue(snapshot.collectorIngress().ready());
        assertTrue(snapshot.freshness().ready());
        assertTrue(snapshot.failures().isEmpty());
    }

    @Test
    void evaluateShouldFailWhenLegacySchemaAndCheckpointStateDriftExist() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        when(repository.queryTableColumns("dws_kline_1m")).thenReturn(List.of(
                "std_symbol", "open_time", "close_time", "open", "high",
                "low", "close", "volume", "quote_volume"));
        when(repository.queryTableColumns("ads_feature_snapshot_1m")).thenReturn(List.of(
                "std_symbol", "snapshot_time", "rsi", "macd", "vol", "trend"));
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(false);

        long now = System.currentTimeMillis();
        Map<String, Object> flinkStats = new LinkedHashMap<>();
        flinkStats.put("status", "DEGRADED");
        flinkStats.put("checkpointCount", 1L);
        flinkStats.put("lastCheckpointTime", now - (ReleaseGateService.MAX_CHECKPOINT_AGE_MS + 5_000L));
        flinkStats.put("requiredJobs", Set.of("Kline Aggregation Job", "Trade Ingest Job", "DWD ETL Job"));
        flinkStats.put("runningRequiredJobs", Set.of("Kline Aggregation Job"));
        flinkStats.put("requiredJobCheckpointCounts", Map.of(
                "Kline Aggregation Job", 1L,
                "Trade Ingest Job", 0L,
                "DWD ETL Job", 0L));
        flinkStats.put("requiredJobLastCheckpointTimes", Map.of(
                "Kline Aggregation Job", now - (ReleaseGateService.MAX_CHECKPOINT_AGE_MS + 5_000L),
                "Trade Ingest Job", 0L,
                "DWD ETL Job", 0L));
        when(flinkMonitorService.getJobStats()).thenReturn(flinkStats);
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(Map.of(
                "trade_details", new LatencyMonitorService.LatencySnapshot(
                        "trade_details", "event_time", LocalDateTime.now().minusMinutes(20), 1_200L, "STALE")
        ));
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"origins\":[\"*\"]}", HttpStatus.OK));
        when(restTemplate.getForEntity("http://collector/collector/status", Map.class))
                .thenReturn(new ResponseEntity<>(Map.of(
                        "totalConnections", 0,
                        "loadSheddingEnabled", false,
                        "loadSheddingActive", false,
                        "ingressPressureMode", true,
                        "ingressPressureRatio", 0.96d,
                        "throttledEvents", 0L,
                        "coalescedEvents", 0L,
                        "droppedEvents", 0L
                ), HttpStatus.OK));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertEquals("FAIL", snapshot.status());
        assertFalse(snapshot.ready());
        assertFalse(snapshot.schemaReady());
        assertEquals(List.of("trades"), snapshot.schemaTables().get("dws_kline_1m").missingColumns());
        assertEquals(List.of("snapshot_time"), snapshot.schemaTables().get("ads_feature_snapshot_1m").legacyColumns());
        assertFalse(snapshot.backtestPersistence().ready());
        assertFalse(snapshot.flinkCheckpoint().ready());
        assertFalse(snapshot.websocketTransport().ready());
        assertFalse(snapshot.collectorIngress().ready());
        assertFalse(snapshot.freshness().ready());
        assertTrue(snapshot.flinkCheckpoint().reasons().stream().anyMatch(reason -> reason.contains("missingRequiredJobs")));
        assertTrue(snapshot.flinkCheckpoint().reasons().stream().anyMatch(reason -> reason.contains("requiredJobsWithoutCheckpoint")));
        assertTrue(snapshot.failures().contains("schema:dws_kline_1m"));
        assertTrue(snapshot.failures().contains("schema:ads_feature_snapshot_1m"));
        assertTrue(snapshot.failures().contains("backtest_runs.result_json"));
        assertTrue(snapshot.failures().contains("flink.checkpoint"));
        assertTrue(snapshot.failures().contains("websocket.transport"));
        assertTrue(snapshot.failures().contains("collector.ingress"));
        assertTrue(snapshot.failures().contains("freshness"));
    }

    @Test
    void evaluateShouldTreatDroppedEventsAsIngressGuardWhenPressureModeIsActive() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        BacktestRunSchemaSupport schemaSupport = mock(BacktestRunSchemaSupport.class);
        FlinkMonitorService flinkMonitorService = mock(FlinkMonitorService.class);
        LatencyMonitorService latencyMonitorService = mock(LatencyMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        ReleaseGateService service = new ReleaseGateService(
                repository, schemaSupport, flinkMonitorService, latencyMonitorService, restTemplate);
        ReflectionTestUtils.setField(service, "websocketInfoUrl", "http://localhost:8080/ws/info");
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/collector/status");

        when(repository.queryTableColumns("dws_kline_1m")).thenReturn(List.of(
                "std_symbol", "open_time", "close_time", "open", "high",
                "low", "close", "volume", "quote_volume", "trades"));
        when(repository.queryTableColumns("ads_feature_snapshot_1m")).thenReturn(List.of(
                "std_symbol", "ts", "rsi", "macd", "vol", "trend"));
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
        when(restTemplate.getForEntity("http://localhost:8080/ws/info", String.class))
                .thenReturn(new ResponseEntity<>("{\"websocket\":true}", HttpStatus.OK));
        when(restTemplate.getForEntity("http://collector/collector/status", Map.class))
                .thenReturn(new ResponseEntity<>(Map.of(
                        "totalConnections", 2,
                        "loadSheddingEnabled", true,
                        "loadSheddingActive", false,
                        "ingressPressureMode", true,
                        "ingressPressureRatio", 0.92d,
                        "throttledEvents", 0L,
                        "coalescedEvents", 0L,
                        "droppedEvents", 12L
                ), HttpStatus.OK));

        ReleaseGateService.ReleaseGateSnapshot snapshot = service.evaluate();

        assertTrue(snapshot.collectorIngress().ready());
    }

    private Map<String, LatencyMonitorService.LatencySnapshot> healthyFreshnessSnapshots() {
        LocalDateTime now = LocalDateTime.now().minusSeconds(30);
        return Map.of(
                "trade_details", new LatencyMonitorService.LatencySnapshot(
                        "trade_details", "event_time", now, 30L, "HEALTHY"),
                "kline_data", new LatencyMonitorService.LatencySnapshot(
                        "kline_data", "close_time", now, 30L, "HEALTHY"),
                "dws_kline_1m", new LatencyMonitorService.LatencySnapshot(
                        "dws_kline_1m", "close_time", now, 30L, "HEALTHY"),
                "ads_feature_snapshot_1m", new LatencyMonitorService.LatencySnapshot(
                        "ads_feature_snapshot_1m", "ts", now, 30L, "HEALTHY")
        );
    }
}
