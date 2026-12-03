package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import com.crypto.common.constants.KafkaTopics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisServerCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Properties;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class DataFlowMonitorServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private StorageStatsRepository storageStatsRepository;
    @Mock
    private FlinkMonitorService flinkMonitorService;
    @Mock
    private KafkaTopicMonitorService kafkaTopicMonitorService;
    @Mock
    private SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService;
    @Mock
    private KafkaConsumerLagService kafkaConsumerLagService;

    private DataFlowMonitorService service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new DataFlowMonitorService(
                redisTemplate,
                storageStatsRepository,
                flinkMonitorService,
                kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService,
                kafkaConsumerLagService);
    }

    @Test
    void clickHouseWithoutAnyWriteTimeIsUnknownNotJustWritten() {
        // FR-06/FR-43：没有写入时间时曾以当前时间兜底并报 STARTING
        when(storageStatsRepository.queryTableStorageStats(any())).thenReturn(List.of());

        Map<String, Object> result = service.getClickHouseStats();

        assertThat(result).containsEntry("lastWriteTime", null);
        assertThat(result.get("status")).isEqualTo("UNKNOWN");
        assertThat(result).containsEntry("tableSize", null);
        assertThat(result).containsEntry("recordsWritten", 0L);
        verifyNoInteractions(valueOperations);
    }

    @Test
    void clickHouseWithStaleWriteRemainsDegradedAfterPartMerge() {
        when(storageStatsRepository.queryTableStorageStats(any())).thenReturn(List.of(
                Map.of("table", "dwd_trade_norm", "bytes_on_disk", 2048L, "rows", 10L,
                        "last_write_time", LocalDateTime.now(java.time.ZoneOffset.UTC))));
        when(storageStatsRepository.queryMaxTime("kline_data", "insert_time"))
                .thenReturn(LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(10));

        Map<String, Object> result = service.getClickHouseStats();

        assertThat(result.get("status")).isEqualTo("DEGRADED");
        assertThat(result.get("lastWriteTime")).isInstanceOf(Long.class);
        assertThat(result.get("tableSize")).isEqualTo("2.00 KB");
    }

    @ParameterizedTest
    @CsvSource({"ERROR,ERROR", "UNKNOWN,STARTING", "DEGRADED,DEGRADED", "RUNNING,HEALTHY"})
    void overviewIncludesRedisInTheCombinedHealth(String redisStatus, String expected) {
        DataFlowMonitorService observed = spy(service);
        doReturn(Map.of("status", "RUNNING")).when(observed).getKafkaStats();
        doReturn(Map.of("status", "RUNNING")).when(observed).getFlinkJobStats();
        doReturn(Map.of("status", "RUNNING")).when(observed).getClickHouseStats();
        doReturn(Map.of("status", redisStatus)).when(observed).getRedisStats();
        SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot scheduler =
                mock(SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot.class);
        when(scheduler.status()).thenReturn("RUNNING");
        doReturn(scheduler).when(observed).getSchedulerStats();

        assertThat(observed.getDataFlowOverview()).containsEntry("status", expected);
    }

    @Test
    void flinkFacadeKeepsTheKlineRateSeparateFromJobsAndRestFailure() {
        List<Map<String, String>> jobs = List.of(Map.of("name", "Kline Aggregation Job"), Map.of("name", "DWD ETL Job"));
        when(flinkMonitorService.getJobStats())
                .thenReturn(Map.of("status", "RUNNING", "jobs", jobs), Map.of("status", "DISCONNECTED", "jobs", List.of()));
        when(kafkaTopicMonitorService.getKlineOutputObservation())
                .thenReturn(klineObservation("RUNNING", 0.0d));

        assertThat(service.getFlinkJobStats()).containsEntry("status", "RUNNING")
                .containsEntry("jobs", jobs)
                .containsEntry("observationScope", "FLINK_KLINE_1M_OUTPUT_OBSERVATIONS")
                .containsEntry("observationTopic", "crypto-kline")
                .containsEntry("observationStatus", "OBSERVED")
                .containsEntry("recordsProcessed", 42L)
                .containsEntry("recordsPerSecond", 0.0d);
        assertThat(service.getFlinkJobStats()).containsEntry("status", "DISCONNECTED")
                .containsEntry("observationStatus", "OBSERVED")
                .containsEntry("recordsPerSecond", 0.0d);
    }

    @Test
    void flinkRestStatusAndCheckpointsRemainAvailableWhenKlineObservationFails() {
        when(flinkMonitorService.getJobStats()).thenReturn(Map.of("status", "RUNNING", "checkpointCount", 3L));
        when(kafkaTopicMonitorService.getKlineOutputObservation())
                .thenThrow(new RedisConnectionFailureException("Redis connection failed"));

        assertThat(service.getFlinkJobStats()).containsEntry("status", "RUNNING")
                .containsEntry("checkpointCount", 3L)
                .containsEntry("observationStatus", "UNAVAILABLE")
                .doesNotContainKeys("recordsPerSecond", "recordsProcessed", "lastMetricUpdate");
    }

    @Test
    void staleKlineObservationKeepsTheCountButHasNoRate() {
        when(flinkMonitorService.getJobStats()).thenReturn(Map.of("status", "RUNNING"));
        when(kafkaTopicMonitorService.getKlineOutputObservation()).thenReturn(klineObservation("STALE", null));

        assertThat(service.getFlinkJobStats()).containsEntry("status", "RUNNING")
                .containsEntry("observationStatus", "STALE").containsEntry("recordsProcessed", 42L)
                .doesNotContainKey("recordsPerSecond");
    }

    private KafkaTopicMonitorService.TopicSnapshot klineObservation(String status, Double rate) {
        return new KafkaTopicMonitorService.TopicSnapshot(KafkaTopics.CRYPTO_KLINE, false, true,
                "RUNNING".equals(status), 42L, rate, 1_780_000_000_000L, 5_000L, status, "KlineAggregationJob");
    }

    @Test
    void kafkaLagComesFromBrokerOffsetsAndIsUnknownWhenUnavailable() {
        mockRawTopic("UNOBSERVED", null, null, null);
        when(kafkaConsumerLagService.current()).thenReturn(
                new KafkaConsumerLagService.LagSnapshot("UNAVAILABLE", null, Map.of(), 1L));

        Map<String, Object> result = service.getKafkaStats();

        // N-12：无写入方的 Redis 键曾让积压恒为 0
        assertThat(result).containsEntry("consumerLag", null);
        assertThat(result.get("consumerLagStatus")).isEqualTo("UNAVAILABLE");
        assertThat(result).doesNotContainKeys("messagesReceived", "messagesPerSecond", "lastMessageTime");
        verifyNoInteractions(valueOperations);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisStatsComeFromServerInfoNotFromKeysNobodyWrites() {
        RedisConnection connection = mock(RedisConnection.class);
        RedisServerCommands server = mock(RedisServerCommands.class);
        when(connection.serverCommands()).thenReturn(server);
        Properties info = new Properties();
        info.setProperty("keyspace_hits", "75");
        info.setProperty("keyspace_misses", "25");
        info.setProperty("used_memory_human", "12.5M");
        when(server.info()).thenReturn(info);
        when(server.dbSize()).thenReturn(321L);
        when(redisTemplate.execute(any(RedisCallback.class))).thenAnswer(
                call -> ((RedisCallback<Object>) call.getArgument(0)).doInRedis(connection));

        Map<String, Object> result = service.getRedisStats();

        assertThat(result.get("cacheHits")).isEqualTo(75L);
        assertThat(result.get("cacheMisses")).isEqualTo(25L);
        assertThat(result.get("keysCount")).isEqualTo(321L);
        assertThat(result.get("memoryUsed")).isEqualTo("12.5M");
        assertThat(result.get("hitRate")).isEqualTo("75.00%");
    }

    @Test
    void throughputUsesScopedKlineHistoryWithoutAddingValues() {
        long now = 1_780_000_000_000L;
        Map<String, Object> measured = Map.of("status", "OBSERVED", "observationTopic", "crypto-kline",
                "history", List.of(Map.of("timestamp", now - 1_000L, "value", 12L), Map.of("timestamp", now)));
        when(kafkaTopicMonitorService.getKlineOutputHistory()).thenReturn(measured);

        assertThat(service.getThroughputData()).isEqualTo(measured);
        verifyNoInteractions(valueOperations);
    }

    @Test
    void kafkaInvalidObservationHasNoMetricsAndRetainsObservedBrokerLag() {
        mockObservedBrokerLag();
        mockRawTopic("ERROR", null, null, null);
        Map<String, Object> result = service.getKafkaStats();
        assertThat(result).containsEntry("status", "ERROR")
                .containsEntry("messageTimeStatus", "UNKNOWN")
                .containsEntry("statusReason", "invalid-raw-topic-observation")
                .containsEntry("consumerLagStatus", "OBSERVED")
                .containsEntry("consumerLag", 0L)
                .doesNotContainKeys("messagesReceived", "messagesPerSecond", "lastMessageTime", "lastMessageAgeMs");
    }

    @ParameterizedTest
    @ValueSource(longs = {1000, 60000})
    void kafkaObservedTimePreservesFreshAndStaleStates(long age) {
        mockObservedBrokerLag();
        mockRawTopic("RUNNING", 100L, 0.0d, age);
        Map<String, Object> result = service.getKafkaStats();
        assertThat(result).containsEntry("lastMessageAgeMs", age)
                .containsEntry("messagesReceived", 100L)
                .containsEntry("observationScope", "RAW_TRADE_PRODUCER_ACKS")
                .containsEntry("status", age > 30_000L ? "DEGRADED" : "RUNNING");
        assertThat(result.get("messagesPerSecond")).isEqualTo(age > 30_000L ? null : 0.0d);
    }

    @Test
    void kafkaReturnsStartingWithoutARecordedAcknowledgement() {
        mockObservedBrokerLag();
        mockRawTopic("MISSING", null, null, null);
        Map<String, Object> result = service.getKafkaStats();
        assertThat(result).containsEntry("status", "STARTING")
                .doesNotContainKeys("messagesReceived", "messagesPerSecond", "lastMessageTime");
    }

    @Test
    void kafkaRedisFailureLeavesBrokerLagIndependent() {
        mockObservedBrokerLag();
        when(kafkaTopicMonitorService.evaluate()).thenThrow(new RedisConnectionFailureException("offline"));

        assertThat(service.getKafkaStats()).containsEntry("status", "ERROR")
                .containsEntry("consumerLagStatus", "OBSERVED")
                .containsEntry("lag", 0L)
                .doesNotContainKeys("messagesReceived", "messagesPerSecond", "lastMessageTime");
    }

    private void mockObservedBrokerLag() {
        when(kafkaConsumerLagService.current()).thenReturn(
                new KafkaConsumerLagService.LagSnapshot("OBSERVED", 0L, Map.of(), 1L));
    }

    private void mockRawTopic(String status, Long count, Double rate, Long age) {
        String topic = KafkaTopics.CRYPTO_TRADES;
        KafkaTopicMonitorService.TopicSnapshot raw = new KafkaTopicMonitorService.TopicSnapshot(
                topic, true, true, "RUNNING".equals(status), count, rate,
                age == null ? null : 1_780_000_000_000L - age, age, status, "collector");
        boolean ready = "RUNNING".equals(status);
        when(kafkaTopicMonitorService.evaluate()).thenReturn(new KafkaTopicMonitorService.TopicHealthSnapshot(
                ready ? "PASS" : "FAIL", ready, topic, Set.of(topic), Map.of(topic, raw),
                List.of(), List.of(), List.of(), List.of()));
    }
}
