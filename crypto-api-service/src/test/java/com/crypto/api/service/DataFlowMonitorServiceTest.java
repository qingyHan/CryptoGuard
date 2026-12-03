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
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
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
    void throughputShouldSumSameSecondAcrossSubtasksAndIgnoreMetadataKeys() {
        long targetSecond = System.currentTimeMillis() / 1000L - 2L;
        String firstBucket = "monitor:throughput:subtask:0:" + targetSecond;
        String secondBucket = "monitor:throughput:subtask:1:" + targetSecond;
        String metadataKey = "monitor:throughput:subtask:0:latest";
        List<String> keys = List.of(firstBucket, secondBucket, metadataKey);

        @SuppressWarnings("unchecked")
        Cursor<String> cursor = mock(Cursor.class);
        when(redisTemplate.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(true, true, true, false);
        when(cursor.next()).thenReturn(firstBucket, secondBucket, metadataKey);
        when(valueOperations.multiGet(keys)).thenReturn(List.of("10.0", "5.5", "99.0"));

        Map<String, Object> result = service.getThroughputData();

        Map<?, ?> targetPoint = ((List<?>) result.get("history")).stream()
                .map(Map.class::cast)
                .filter(point -> Long.valueOf(targetSecond * 1000L).equals(point.get("timestamp")))
                .findFirst()
                .orElseThrow();
        assertThat(((Number) targetPoint.get("value")).doubleValue()).isEqualTo(15.5d);
        assertThat(result.get("metricBucketCount")).isEqualTo(3);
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
