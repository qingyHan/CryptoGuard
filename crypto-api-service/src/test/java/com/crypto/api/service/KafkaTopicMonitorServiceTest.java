package com.crypto.api.service;

import com.crypto.common.monitoring.KafkaTopicObservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KafkaTopicMonitorServiceTest {

    private static final String SERIES = "123e4567-e89b-12d3-a456-426614174000";

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private HashOperations<String, Object, Object> hashOperations;

    @Mock
    private Clock clock;

    private KafkaTopicMonitorService service;
    private final Map<String, Map<Object, Object>> observations = new HashMap<>();
    private boolean redisUnavailable;
    private long now = 1_780_000_000_000L;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries(anyString())).thenAnswer(invocation -> {
            if (redisUnavailable) {
                throw new RedisConnectionFailureException("offline");
            }
            return observations.getOrDefault(invocation.getArgument(0), Map.of());
        });
        when(clock.millis()).thenAnswer(invocation -> now);
        service = new KafkaTopicMonitorService(redisTemplate, clock);
        ReflectionTestUtils.setField(service, "requiredTopicsConfig", "crypto-trades,crypto-trades-dwd");
        ReflectionTestUtils.setField(service, "observedTopicsConfig", "crypto-trades,crypto-trades-dwd,crypto-alerts");
        ReflectionTestUtils.setField(service, "currentTradeSourceTopic", "crypto-trades-dwd");
        ReflectionTestUtils.setField(service, "includeArbitrageTopic", false);
        ReflectionTestUtils.setField(service, "topicFreshnessThresholdMs", 120_000L);
        ReflectionTestUtils.setField(service, "rateSampleIntervalMs", 5_000L);
    }

    @Test
    void evaluateShouldPassWhenRequiredTopicsAreFresh() {
        mockTopic("crypto-trades", 200L, now - 5_000L, "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, now - 3_000L, "DwdEtlJob");
        mockTopic("crypto-alerts", 14L, now - 8_000L, "KlineAggregationJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isTrue();
        assertThat(snapshot.currentTradeSourceTopic()).isEqualTo("crypto-trades-dwd");
        assertThat(snapshot.topics()).containsKeys("crypto-trades", "crypto-trades-dwd", "crypto-alerts");
        assertThat(snapshot.topics().get("crypto-trades-dwd").healthy()).isTrue();
        assertThat(snapshot.topics().get("crypto-trades").messagesReceived()).isEqualTo(200L);
        assertThat(snapshot.topics().get("crypto-trades").messagesPerSecond()).isNull();
        assertThat(snapshot.topics().get("crypto-trades").observationScope()).isEqualTo("RAW_TRADE_PRODUCER_ACKS");
        assertThat(snapshot.topics().get("crypto-trades-dwd").observationScope()).isEqualTo("FLINK_OUTPUT_OBSERVATIONS");
        assertThat(snapshot.reasons()).isEmpty();
    }

    @Test
    void evaluateShouldFailWhenCurrentTradeSourceTopicIsStale() {
        mockTopic("crypto-trades", 200L, now - 5_000L, "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, now - 300_000L, "DwdEtlJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isFalse();
        assertThat(snapshot.staleRequiredTopics()).contains("crypto-trades-dwd");
        assertThat(snapshot.reasons()).anyMatch(reason -> reason.contains("staleTopic=crypto-trades-dwd"));
        assertThat(snapshot.topics().get("crypto-trades-dwd").status()).isEqualTo("STALE");
        assertThat(snapshot.topics().get("crypto-trades-dwd").messagesReceived()).isEqualTo(190L);
        assertThat(snapshot.topics().get("crypto-trades-dwd").messagesPerSecond()).isNull();
    }

    @Test
    void evaluateShouldMarkMissingRequiredTopicWhenNoSignalsExist() {
        mockTopic("crypto-trades", 200L, now - 5_000L, "CollectorService");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isFalse();
        assertThat(snapshot.missingRequiredTopics()).contains("crypto-trades-dwd");
        assertThat(snapshot.topics().get("crypto-trades-dwd").status()).isEqualTo("MISSING");
        assertThat(snapshot.topics().get("crypto-trades-dwd").messagesReceived()).isNull();
        assertThat(snapshot.topics().get("crypto-alerts").status()).isEqualTo("UNOBSERVED");
        assertThat(snapshot.topics().get("crypto-alerts").lastMessageTime()).isNull();
    }

    @Test
    void evaluateRejectsAnEmptyCounterAndAnImpossibleActivityTime() {
        mockTopic("crypto-trades", 0L, now - 1_000L, "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, now + 3_000L, "DwdEtlJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isFalse();
        assertThat(snapshot.inactiveRequiredTopics()).containsExactlyInAnyOrder("crypto-trades=ERROR", "crypto-trades-dwd=ERROR");
        assertThat(snapshot.topics().get("crypto-trades").messagesReceived()).isNull();
        assertThat(snapshot.topics().get("crypto-trades-dwd").lastMessageTime()).isNull();
    }

    @Test
    void evaluateShouldRequireArbitrageTopicWhenFeatureToggleEnabled() {
        ReflectionTestUtils.setField(service, "includeArbitrageTopic", true);
        mockTopic("crypto-trades", 200L, now - 5_000L, "CollectorService");
        mockTopic("crypto-trades-dwd", 190L, now - 3_000L, "DwdEtlJob");
        mockTopic("crypto-arbitrage", 15L, now - 2_000L, "CrossExchangeArbitrageJob");

        KafkaTopicMonitorService.TopicHealthSnapshot snapshot = service.evaluate();

        assertThat(snapshot.ready()).isTrue();
        assertThat(snapshot.requiredTopics()).contains("crypto-arbitrage");
        assertThat(snapshot.topics().get("crypto-arbitrage").required()).isTrue();
        assertThat(snapshot.topics().get("crypto-arbitrage").status()).isEqualTo("RUNNING");
    }

    @Test
    void rateUsesComparableSamplesAndPreservesObservedZero() {
        long activity = now;
        mockTopic("crypto-trades", 200L, activity, "CollectorService");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
        now += 4_999L;
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
        now += 1L;
        assertThat(rawSnapshot().messagesPerSecond()).isZero();
        now += 5_000L;
        mockTopic("crypto-trades", 215L, now, "AnotherCollector");
        assertThat(rawSnapshot().messagesPerSecond()).isEqualTo(3.0d);

        now += 121_000L;
        mockTopic("crypto-trades", 225L, now, "CollectorService");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
    }

    @Test
    void replacingTheSeriesResetsRateEvenIfTheNewCountIsHigher() {
        mockTopic("crypto-trades", 100L, now, "CollectorService");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();

        now += 5_000L;
        mockTopic("crypto-trades", 200L, now, "CollectorService", "123e4567-e89b-12d3-a456-426614174001");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
        now += 5_000L;
        assertThat(rawSnapshot().messagesPerSecond()).isZero();
    }

    @Test
    void rateDoesNotBridgeAnOutageResetOrClockRegression() {
        mockTopic("crypto-trades", 100L, now, "CollectorService");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();

        now += 5_000L;
        redisUnavailable = true;
        assertThatThrownBy(service::evaluate).isInstanceOf(RedisConnectionFailureException.class);
        redisUnavailable = false;

        now += 5_000L;
        mockTopic("crypto-trades", 120L, now, "CollectorService");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
        now += 1_000L;
        mockTopic("crypto-trades", 125L, now, "CollectorService");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
        now += 4_000L;
        mockTopic("crypto-trades", 121L, now, "CollectorService");
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
        now += 5_000L;
        assertThat(rawSnapshot().messagesPerSecond()).isZero();

        now -= 1_000L;
        assertThat(rawSnapshot().messagesPerSecond()).isNull();
    }

    private KafkaTopicMonitorService.TopicSnapshot rawSnapshot() {
        return service.evaluate().topics().get("crypto-trades");
    }

    private void mockTopic(String topic, long count, long lastActivityAt, String producer) {
        mockTopic(topic, count, lastActivityAt, producer, SERIES);
    }

    private void mockTopic(String topic, long count, long lastActivityAt, String producer, String series) {
        observations.put(KafkaTopicObservation.key(topic), Map.of(
                KafkaTopicObservation.COUNT, String.valueOf(count),
                KafkaTopicObservation.LAST_ACTIVITY_AT, String.valueOf(lastActivityAt),
                KafkaTopicObservation.PRODUCER, producer,
                KafkaTopicObservation.SERIES, series));
    }
}
