package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.crypto.common.constants.RedisKeys;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    private DataFlowMonitorService service;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new DataFlowMonitorService(
                redisTemplate,
                storageStatsRepository,
                flinkMonitorService,
                kafkaTopicMonitorService,
                schedulerCoordinatorMonitorService);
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

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "-1", "invalid", "9223372036854775807"})
    void kafkaMissingOrFutureTimeMustNotBecomeFresh(String timestamp) {
        mockKafkaRates();
        when(valueOperations.get(RedisKeys.KAFKA_MESSAGES_RECEIVED)).thenReturn("100");
        when(valueOperations.get(RedisKeys.KAFKA_LAST_MESSAGE_TIME)).thenReturn(timestamp);
        when(kafkaTopicMonitorService.evaluate()).thenReturn(new KafkaTopicMonitorService.TopicHealthSnapshot(
                "RUNNING", true, "trades", Set.of(), Map.of(), List.of(), List.of(), List.of(), List.of()));
        Map<String, Object> result = service.getKafkaStats();
        assertThat(result.get("status")).isEqualTo("DEGRADED");
        assertThat(result.get("messageTimeStatus")).isEqualTo("UNKNOWN");
        assertThat(result.get("lastMessageTime")).isNull();
        assertThat(result.get("lastMessageAgeMs")).isNull();
        assertThat(result.get("statusReason")).isEqualTo("message-time-unavailable");
    }

    @ParameterizedTest
    @ValueSource(longs = {1000, 60000})
    void kafkaObservedTimePreservesFreshAndStaleStates(long age) {
        mockKafkaRates();
        long timestamp = System.currentTimeMillis() - age;
        when(valueOperations.get(RedisKeys.KAFKA_MESSAGES_RECEIVED)).thenReturn("100");
        when(valueOperations.get(RedisKeys.KAFKA_LAST_MESSAGE_TIME)).thenReturn(Long.toString(timestamp));
        when(kafkaTopicMonitorService.evaluate()).thenReturn(new KafkaTopicMonitorService.TopicHealthSnapshot(
                "RUNNING", true, "trades", Set.of(), Map.of(), List.of(), List.of(), List.of(), List.of()));
        Map<String, Object> result = service.getKafkaStats();
        assertThat(result.get("lastMessageTime")).isEqualTo(timestamp);
        assertThat(result.get("status")).isEqualTo(age > 30000 ? "DEGRADED" : "RUNNING");
    }

    @Test
    void kafkaStartupTimestampIsNotAnObservedMessage() {
        mockKafkaRates();
        when(valueOperations.get(RedisKeys.KAFKA_MESSAGES_RECEIVED)).thenReturn("0");
        when(valueOperations.get(RedisKeys.KAFKA_LAST_MESSAGE_TIME)).thenReturn(Long.toString(System.currentTimeMillis()));
        when(kafkaTopicMonitorService.evaluate()).thenReturn(new KafkaTopicMonitorService.TopicHealthSnapshot(
                "RUNNING", true, "trades", Set.of(), Map.of(), List.of(), List.of(), List.of(), List.of()));
        Map<String, Object> result = service.getKafkaStats();
        assertThat(result.get("status")).isEqualTo("STARTING");
        assertThat(result.get("lastMessageTime")).isNull();
    }

    private void mockKafkaRates() {
        when(valueOperations.get(RedisKeys.KAFKA_MESSAGES_PER_SECOND)).thenReturn("1.0");
        when(valueOperations.get(RedisKeys.KAFKA_CONSUMER_LAG)).thenReturn("0");
    }
}
