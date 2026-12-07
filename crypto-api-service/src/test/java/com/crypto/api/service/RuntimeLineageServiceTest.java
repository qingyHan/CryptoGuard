package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.common.constants.KafkaTopics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RuntimeLineageServiceTest {

    @Mock
    private KafkaTopicMonitorService kafkaTopicMonitorService;

    @Mock
    private FlinkMonitorService flinkMonitorService;

    @Mock
    private LatencyMonitorService latencyMonitorService;

    @Mock
    private StorageStatsRepository storageStatsRepository;

    @Test
    void describeShouldExposeRuntimeNodeAndLinkStatuses() {
        RuntimeLineageService service = new RuntimeLineageService(
                kafkaTopicMonitorService,
                flinkMonitorService,
                latencyMonitorService,
                storageStatsRepository
        );

        when(kafkaTopicMonitorService.evaluate()).thenReturn(topicHealthSnapshot());
        when(flinkMonitorService.getJobStats()).thenReturn(flinkStats());
        doNothing().when(latencyMonitorService).measurePipelineLatency();
        when(latencyMonitorService.getLatencySnapshots()).thenReturn(latencySnapshots());
        when(storageStatsRepository.queryTableStorageStats(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(
                Map.of("table", "ads_signal_outcome_eval_1m", "rows", 12L, "last_write_time", LocalDateTime.now().minusMinutes(10)),
                Map.of("table", "ads_model_drift_1h", "rows", 3L, "last_write_time", LocalDateTime.now().minusHours(1)),
                Map.of("table", "ads_dq_event_quarantine", "rows", 7L, "last_write_time", LocalDateTime.now().minusMinutes(2)),
                Map.of("table", "ods_onchain_transfer_raw", "rows", 4L, "last_write_time", LocalDateTime.now().minusHours(2)),
                Map.of("table", "ads_onchain_exchange_flow_1h", "rows", 2L, "last_write_time", LocalDateTime.now().minusHours(2))
        ));

        RuntimeLineageService.RuntimeLineageGraph graph = service.describe();

        Map<String, Map<String, Object>> nodes = graph.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(
                        node -> String.valueOf(node.get("name")),
                        node -> node,
                        (left, right) -> left,
                        java.util.LinkedHashMap::new
                ));

        assertEquals("RUNNING", nodes.get("crypto-trades-dwd (cleaned)").get("status"));
        assertEquals(0.0d, nodes.get("crypto-trades (raw)").get("throughputPerSecond"));
        assertEquals(0.0d, nodes.get("OKX WS").get("throughputPerSecond"));
        assertFalse(nodes.get("crypto-trades-dwd (cleaned)").containsKey("throughputPerSecond"));
        assertEquals("RUNNING", nodes.get("crypto-kline (Kafka)").get("status"));
        assertEquals(20.0d, nodes.get("crypto-kline (Kafka)").get("throughputPerSecond"));
        assertEquals("DEGRADED", nodes.get("dws_kline_1m").get("status"));
        assertEquals("RUNNING", nodes.get("FeatureSnapshotJob").get("status"));
        assertFalse(nodes.get("FeatureSnapshotJob").containsKey("throughputPerSecond"));
        assertEquals("STOPPED", nodes.get("CrossExchangeArbitrageJob").get("status"));
        assertEquals("STALE", nodes.get("WebSocket Push").get("status"));
        assertFalse(nodes.get("WebSocket Push").containsKey("throughputPerSecond"));
        assertEquals("IDLE", nodes.get("ads_arbitrage_alerts").get("status"));
        assertEquals("RUNNING", nodes.get("ads_signal_outcome_eval_1m").get("status"));
        assertEquals("RUNNING", nodes.get("ads_model_active_decision").get("status"));
        assertEquals("RUNNING", nodes.get("crypto-liquidity (Kafka)").get("status"));
        assertEquals("RUNNING", nodes.get("Liquidity Fusion Job").get("status"));
        assertEquals("RUNNING", nodes.get("dws_liquidity_1m").get("status"));
        assertEquals("RUNNING", nodes.get("dws_fused_ticker_1s").get("status"));
        assertEquals("UNOBSERVED", nodes.get("crypto-onchain-transfers (external)").get("status"));
        assertFalse(nodes.get("crypto-onchain-transfers (external)").containsKey("lastSeenTime"));
        assertEquals("RUNNING", nodes.get("ads_onchain_exchange_flow_1h").get("status"));

        Map<String, Map<String, Object>> links = graph.links().stream()
                .collect(java.util.stream.Collectors.toMap(
                        link -> link.get("source") + "->" + link.get("target"),
                        link -> link,
                        (left, right) -> left,
                        java.util.LinkedHashMap::new
                ));

        assertEquals("DEGRADED", links.get("KlineAggregationJob->dws_kline_1m").get("status"));
        assertEquals("RUNNING", links.get("KlineAggregationJob->crypto-kline (Kafka)").get("status"));
        assertEquals("RUNNING", links.get("crypto-kline (Kafka)->FeatureSnapshotJob").get("status"));
        assertEquals("RUNNING", links.get("FeatureSnapshotJob->ads_feature_snapshot_1m").get("status"));
        assertEquals("STALE", links.get("crypto-alerts (Kafka)->WebSocket Push").get("status"));
        assertEquals("RUNNING", links.get("Liquidity Fusion Job->crypto-liquidity (Kafka)").get("status"));
        assertEquals("RUNNING", links.get("dws_fused_ticker_1s->REST API").get("status"));
        assertEquals("IDLE", links.get("crypto-onchain-transfers (external)->ods_onchain_transfer_raw").get("status"));
        assertTrue(((Number) graph.summary().get("riskCount")).longValue() >= 2L);
        assertTrue(((Map<?, ?>) graph.summary().get("statusCounts")).containsKey("DEGRADED"));
    }

    @Test
    void requiredFlinkNodesAreDegradedWhenCheckpointEvidenceIsMissingOrZero() {
        RuntimeLineageService service = new RuntimeLineageService(
                kafkaTopicMonitorService, flinkMonitorService, latencyMonitorService, storageStatsRepository);
        when(kafkaTopicMonitorService.evaluate()).thenReturn(topicHealthSnapshot());
        List<String> jobNames = List.of("Trade Ingest Job", "DWD ETL Job", "Kline Aggregation Job",
                "Cross-Exchange Arbitrage Job");
        when(flinkMonitorService.getJobStats()).thenReturn(Map.of(
                "jobs", jobNames.stream().map(name -> Map.of("name", name, "status", "RUNNING")).toList(),
                "requiredJobs", jobNames,
                "runningRequiredJobs", jobNames,
                "requiredJobCheckpointCounts", Map.of("DWD ETL Job", 0L, "Kline Aggregation Job", 3L),
                "requiredJobLastCheckpointTimes", Map.of("Kline Aggregation Job", Long.MAX_VALUE)));

        var nodes = service.describe().nodes();
        Map<String, String> expectedReasons = Map.of(
                "TradeIngestJob", "checkpointCount=UNKNOWN",
                "DwdEtlJob", "checkpointCount=0",
                "KlineAggregationJob", "checkpointTime=UNKNOWN",
                "CrossExchangeArbitrageJob", "checkpointCount=UNKNOWN");
        expectedReasons.forEach((name, reason) -> {
            var node = nodes.stream().filter(candidate -> name.equals(candidate.get("name"))).findFirst().orElseThrow();
            assertEquals(true, node.get("required"));
            assertEquals(false, node.get("healthy"));
            assertEquals("DEGRADED", node.get("status"));
            assertEquals(reason, node.get("reason"));
            assertFalse(node.containsKey("lastSeenTime"));
        });
    }

    private KafkaTopicMonitorService.TopicHealthSnapshot topicHealthSnapshot() {
        return new KafkaTopicMonitorService.TopicHealthSnapshot(
                "FAIL",
                false,
                KafkaTopics.CRYPTO_TRADES_DWD,
                java.util.Set.of(KafkaTopics.CRYPTO_TRADES, KafkaTopics.CRYPTO_TRADES_DWD),
                Map.of(
                        KafkaTopics.CRYPTO_TRADES,
                        new KafkaTopicMonitorService.TopicSnapshot(KafkaTopics.CRYPTO_TRADES, true, true, true,
                                10_000L, 0.0d, System.currentTimeMillis() - 1_000L, 1_000L, "RUNNING", "CollectorService"),
                        KafkaTopics.CRYPTO_TRADES_DWD,
                        new KafkaTopicMonitorService.TopicSnapshot(KafkaTopics.CRYPTO_TRADES_DWD, true, true, true,
                                9_800L, null, System.currentTimeMillis() - 1_200L, 1_200L, "RUNNING", "DwdEtlJob"),
                        KafkaTopics.CRYPTO_KLINE,
                        new KafkaTopicMonitorService.TopicSnapshot(KafkaTopics.CRYPTO_KLINE, true, true, true,
                                1_200L, 20.0d, System.currentTimeMillis() - 2_000L, 2_000L, "RUNNING", "KlineAggregationJob"),
                        KafkaTopics.CRYPTO_ALERTS,
                        new KafkaTopicMonitorService.TopicSnapshot(KafkaTopics.CRYPTO_ALERTS, false, true, false,
                                5_000L, null, System.currentTimeMillis() - 500_000L, 500_000L, "STALE", "KlineAggregationJob"),
                        "crypto-liquidity",
                        new KafkaTopicMonitorService.TopicSnapshot("crypto-liquidity", false, true, true,
                                2_400L, 15.0d, System.currentTimeMillis() - 3_000L, 3_000L, "RUNNING", "Liquidity Fusion Job")
                ),
                List.of(),
                List.of(KafkaTopics.CRYPTO_ALERTS),
                List.of(),
                List.of("staleTopic=crypto-alerts")
        );
    }

    private Map<String, Object> flinkStats() {
        long checkpointTs = System.currentTimeMillis() - 30_000L;
        return Map.of(
                "status", "RUNNING",
                "jobs", List.of(
                        Map.of("name", "Trade Ingest Job", "status", "RUNNING", "recordsPerSecond", 120.0d),
                        Map.of("name", "DWD ETL Job", "status", "RUNNING", "recordsPerSecond", 120.0d),
                        Map.of("name", "Kline Aggregation Job", "status", "RUNNING", "recordsPerSecond", 110.0d),
                        Map.of("name", "Feature Snapshot Job", "status", "RUNNING", "recordsPerSecond", 20.0d),
                        Map.of("name", "Liquidity Fusion Job", "status", "RUNNING", "recordsPerSecond", 22.0d)
                ),
                "requiredJobs", List.of("Trade Ingest Job", "DWD ETL Job", "Kline Aggregation Job", "Feature Snapshot Job"),
                "runningRequiredJobs", List.of("Trade Ingest Job", "DWD ETL Job", "Kline Aggregation Job", "Feature Snapshot Job"),
                "requiredJobCheckpointCounts", Map.of(
                        "Trade Ingest Job", 3L,
                        "DWD ETL Job", 3L,
                        "Kline Aggregation Job", 3L,
                        "Feature Snapshot Job", 3L
                ),
                "requiredJobLastCheckpointTimes", Map.of(
                        "Trade Ingest Job", checkpointTs,
                        "DWD ETL Job", checkpointTs,
                        "Kline Aggregation Job", checkpointTs,
                        "Feature Snapshot Job", checkpointTs
                )
        );
    }

    private Map<String, LatencyMonitorService.LatencySnapshot> latencySnapshots() {
        Instant now = Instant.now();
        return Map.of(
                "trade_details", new LatencyMonitorService.LatencySnapshot("trade_details", "insert_time", now.minusSeconds(10), 10L, "HEALTHY"),
                "ods_trade_raw", new LatencyMonitorService.LatencySnapshot("ods_trade_raw", "event_time", now.minusSeconds(8), 8L, "HEALTHY"),
                "dwd_trade_norm", new LatencyMonitorService.LatencySnapshot("dwd_trade_norm", "event_time", now.minusSeconds(7), 7L, "HEALTHY"),
                "kline_data", new LatencyMonitorService.LatencySnapshot("kline_data", "close_time", now.minusSeconds(20), 20L, "HEALTHY"),
                "dws_kline_1m", new LatencyMonitorService.LatencySnapshot("dws_kline_1m", "close_time", now.minusSeconds(180), 180L, "DEGRADED"),
                "dws_fused_ticker_1s", new LatencyMonitorService.LatencySnapshot("dws_fused_ticker_1s", "ts", now.minusSeconds(4), 4L, "HEALTHY"),
                "dws_liquidity_1m", new LatencyMonitorService.LatencySnapshot("dws_liquidity_1m", "ts", now.minusSeconds(15), 15L, "HEALTHY"),
                "ads_feature_snapshot_1m", new LatencyMonitorService.LatencySnapshot("ads_feature_snapshot_1m", "ts", now.minusSeconds(45), 45L, "HEALTHY"),
                "ads_model_signal_1m", new LatencyMonitorService.LatencySnapshot("ads_model_signal_1m", "decided_at", now.minusSeconds(80), 80L, "HEALTHY"),
                "ads_model_active_decision", new LatencyMonitorService.LatencySnapshot("ads_model_active_decision", "decided_at", now.minusSeconds(40), 40L, "HEALTHY")
        );
    }
}
