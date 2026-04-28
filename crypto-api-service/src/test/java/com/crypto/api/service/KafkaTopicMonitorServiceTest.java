package com.crypto.api.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("null")
class KafkaTopicMonitorServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private KafkaTopicMonitorService service;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        service = new KafkaTopicMonitorService(redisTemplate);
        ReflectionTestUtils.setField(service, "requiredTopicsConfig", "crypto-trades,crypto-trades-dwd");
        ReflectionTestUtils.setField(service, "observedTopicsConfig", "crypto-trades,crypto-trades-dwd,crypto-alerts");
        ReflectionTestUtils.setField(service, "currentTradeSourceTopic", "crypto-trades-dwd");
        ReflectionTestUtils.setField(service, "includeArbitrageTopic", false);
        ReflectionTestUtils.setField(service, "topicFreshnessThresholdMs", 120_000L);
    }

    @Test
    void evaluateShouldPassWhenRequiredTopicsAreFresh() {
        long now = System.currentTimeMillis();
        mockTopic("crypto-trades", 200L, 25.5d, now - 5_000L, "RUNNING", "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, 24.8d, now - 3_000L, "RUNNING", "DwdEtlJob");
        mockTopic("crypto-alerts", 14L, 0.9d, now - 8_000L, "RUNNING", "KlineAggregationJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isTrue();
        assertThat(snapshot.currentTradeSourceTopic()).isEqualTo("crypto-trades-dwd");
        assertThat(snapshot.topics()).containsKeys("crypto-trades", "crypto-trades-dwd", "crypto-alerts");
        assertThat(snapshot.topics().get("crypto-trades-dwd").healthy()).isTrue();
        assertThat(snapshot.reasons()).isEmpty();
    }

    @Test
    void evaluateShouldFailWhenCurrentTradeSourceTopicIsStale() {
        long now = System.currentTimeMillis();
        mockTopic("crypto-trades", 200L, 25.5d, now - 5_000L, "RUNNING", "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, 0.0d, now - 300_000L, "RUNNING", "DwdEtlJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isFalse();
        assertThat(snapshot.staleRequiredTopics()).contains("crypto-trades-dwd");
        assertThat(snapshot.reasons()).anyMatch(reason -> reason.contains("staleTopic=crypto-trades-dwd"));
        assertThat(snapshot.topics().get("crypto-trades-dwd").status()).isEqualTo("STALE");
    }

    @Test
    void evaluateShouldMarkMissingRequiredTopicWhenNoSignalsExist() {
        long now = System.currentTimeMillis();
        mockTopic("crypto-trades", 200L, 25.5d, now - 5_000L, "RUNNING", "CollectorService");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isFalse();
        assertThat(snapshot.missingRequiredTopics()).contains("crypto-trades-dwd");
        assertThat(snapshot.topics().get("crypto-trades-dwd").status()).isEqualTo("MISSING");
    }

    @Test
    void evaluateShouldHandlePlainStringStartingStatus() {
        long now = System.currentTimeMillis();
        mockTopic("crypto-trades", 0L, 0.0d, now - 1_000L, "STARTING", "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, 24.8d, now - 3_000L, "RUNNING", "DwdEtlJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isFalse();
        assertThat(snapshot.inactiveRequiredTopics()).contains("crypto-trades=STARTING");
        assertThat(snapshot.topics().get("crypto-trades").status()).isEqualTo("STARTING");
    }

    @Test
    void evaluateShouldRequireArbitrageTopicWhenFeatureToggleEnabled() {
        long now = System.currentTimeMillis();
        ReflectionTestUtils.setField(service, "includeArbitrageTopic", true);
        mockTopic("crypto-trades", 200L, 25.5d, now - 5_000L, "RUNNING", "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, 24.8d, now - 3_000L, "RUNNING", "DwdEtlJob");
        mockTopic("crypto-arbitrage", 15L, 0.8d, now - 2_000L, "RUNNING", "CrossExchangeArbitrageJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isTrue();
        assertThat(snapshot.requiredTopics()).contains("crypto-arbitrage");
        assertThat(snapshot.topics().get("crypto-arbitrage").required()).isTrue();
        assertThat(snapshot.topics().get("crypto-arbitrage").status()).isEqualTo("RUNNING");
    }

    private void mockTopic(String topic,
                           long messagesReceived,
                           double messagesPerSecond,
                           long lastMessageTime,
                           String status,
                           String producer) {
        String prefix = "monitor:kafka:topic:" + topic + ":";
        Map<String, String> values = Map.of(
                prefix + "messages_received", String.valueOf(messagesReceived),
                prefix + "messages_per_second", String.format("%.2f", messagesPerSecond),
                prefix + "last_message_time", String.valueOf(lastMessageTime),
                prefix + "status", status,
                prefix + "producer", producer
        );
        values.forEach((key, value) -> when(valueOperations.get(key)).thenReturn(value));
    }
}
