package com.crypto.api.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.monitoring.KafkaTopicObservation;
import com.crypto.common.utils.MonitoringUtils;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Kafka topic 运行态监控服务。
 *
 * <p>聚合 raw / cleaned / alerts 等关键 topic 的最近活动时间、吞吐与 producer 标识，
 * 供监控接口和 release gate 统一复用。</p>
 */
@Service
public class KafkaTopicMonitorService {

    static final String RAW_TRADE_PRODUCER_ACKS = "RAW_TRADE_PRODUCER_ACKS";

    private final StringRedisTemplate redisTemplate;
    private final Clock clock;
    private final Map<String, RateSample> rateSamples = new ConcurrentHashMap<>();
    private final AtomicLong observationOrder = new AtomicLong();

    @Autowired
    public KafkaTopicMonitorService(StringRedisTemplate redisTemplate) {
        this(redisTemplate, Clock.systemUTC());
    }

    KafkaTopicMonitorService(StringRedisTemplate redisTemplate, Clock clock) {
        this.redisTemplate = redisTemplate;
        this.clock = clock;
    }

    @Value("${crypto.monitor.kafka.required-topics:crypto-trades,crypto-trades-dwd}")
    private String requiredTopicsConfig;

    @Value("${crypto.monitor.kafka.observed-topics:crypto-trades,crypto-trades-dwd,crypto-alerts}")
    private String observedTopicsConfig;

    @Value("${crypto.monitor.kafka.current-trade-source-topic:crypto-trades-dwd}")
    private String currentTradeSourceTopic;

    @Value("${crypto.monitor.kafka.include-arbitrage-topic:false}")
    private boolean includeArbitrageTopic;

    @Value("${crypto.monitor.kafka.topic-freshness-threshold-ms:120000}")
    private long topicFreshnessThresholdMs;

    @Value("${crypto.monitor.kafka.rate-sample-interval-ms:5000}")
    private long rateSampleIntervalMs;

    public TopicHealthSnapshot evaluate() {
        LinkedHashSet<String> requiredTopics = new LinkedHashSet<>(parseTopicConfig(requiredTopicsConfig));
        LinkedHashSet<String> observedTopics = new LinkedHashSet<>(parseTopicConfig(observedTopicsConfig));
        String effectiveCurrentTradeSourceTopic = normalizeTopic(currentTradeSourceTopic);
        if (!effectiveCurrentTradeSourceTopic.isBlank()) {
            observedTopics.add(effectiveCurrentTradeSourceTopic);
            requiredTopics.add(effectiveCurrentTradeSourceTopic);
        }
        if (includeArbitrageTopic) {
            observedTopics.add(KafkaTopics.CRYPTO_ARBITRAGE);
            requiredTopics.add(KafkaTopics.CRYPTO_ARBITRAGE);
        }

        LinkedHashSet<String> allTopics = new LinkedHashSet<>(observedTopics);
        allTopics.addAll(requiredTopics);
        // The overview's legacy aggregate fields describe the raw producer's acknowledgements.
        allTopics.add(KafkaTopics.CRYPTO_TRADES);

        Map<String, TopicSnapshot> topics = new LinkedHashMap<>();
        List<String> missingRequiredTopics = new ArrayList<>();
        List<String> staleRequiredTopics = new ArrayList<>();
        List<String> inactiveRequiredTopics = new ArrayList<>();
        List<String> reasons = new ArrayList<>();

        for (String topic : allTopics) {
            boolean required = requiredTopics.contains(topic);
            boolean observed = observedTopics.contains(topic);
            TopicSnapshot snapshot = buildTopicSnapshot(topic, required, observed);
            topics.put(topic, snapshot);

            if (!required) {
                continue;
            }
            switch (snapshot.status()) {
                case "MISSING" -> {
                    missingRequiredTopics.add(topic);
                    reasons.add("missingTopic=" + topic);
                }
                case "STALE" -> {
                    staleRequiredTopics.add(topic);
                    reasons.add("staleTopic=" + topic + ":" + snapshot.lastMessageAgeMs() + "ms");
                }
                case "RUNNING" -> {
                    // healthy
                }
                default -> {
                    inactiveRequiredTopics.add(topic + "=" + snapshot.status());
                    reasons.add("inactiveTopic=" + topic + ":" + snapshot.status());
                }
            }
        }

        boolean ready = missingRequiredTopics.isEmpty()
                && staleRequiredTopics.isEmpty()
                && inactiveRequiredTopics.isEmpty();
        return new TopicHealthSnapshot(
                ready ? "PASS" : "FAIL",
                ready,
                effectiveCurrentTradeSourceTopic,
                Set.copyOf(requiredTopics),
                topics,
                List.copyOf(missingRequiredTopics),
                List.copyOf(staleRequiredTopics),
                List.copyOf(inactiveRequiredTopics),
                List.copyOf(reasons)
        );
    }

    private TopicSnapshot buildTopicSnapshot(String topic, boolean required, boolean observed) {
        long order = observationOrder.incrementAndGet();
        Map<Object, Object> fields;
        try {
            fields = redisTemplate.opsForHash().entries(KafkaTopicObservation.key(topic));
        } catch (RuntimeException failure) {
            observeRate(topic, order, null);
            throw failure;
        }

        long now = clock.millis();
        Long count = MonitoringUtils.toNullableLong(fields.get(KafkaTopicObservation.COUNT));
        Long lastActivity = MonitoringUtils.toNullableLong(fields.get(KafkaTopicObservation.LAST_ACTIVITY_AT));
        String producer = fields.get(KafkaTopicObservation.PRODUCER) instanceof String value ? value.trim() : "";
        UUID series = seriesId(fields.get(KafkaTopicObservation.SERIES));
        if (count == null || count <= 0L || lastActivity == null || lastActivity <= 0L || lastActivity > now
                || producer.isEmpty() || series == null) {
            observeRate(topic, order, null);
            String status = fields.isEmpty() ? (required ? "MISSING" : "UNOBSERVED") : "ERROR";
            return new TopicSnapshot(topic, required, observed, false, null, null, null, null, status, "");
        }

        long ageMs = now - lastActivity;
        boolean fresh = ageMs <= topicFreshnessThresholdMs;
        Double rate = observeRate(topic, order, fresh ? new Observation(now, count, lastActivity, series) : null);
        return new TopicSnapshot(topic, required, observed, fresh, count, rate, lastActivity, ageMs,
                fresh ? "RUNNING" : "STALE", producer);
    }

    private UUID seriesId(Object value) {
        if (!(value instanceof String text) || text.length() != 36) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private Double observeRate(String topic, long order, Observation current) {
        RateSample next = rateSamples.compute(topic, (key, previous) -> nextSample(order, current, previous));
        return next.order() == order ? next.rate() : null;
    }

    private RateSample nextSample(long order, Observation current, RateSample previous) {
        if (previous != null && previous.order() > order) {
            return previous;
        }
        // Retain the order when the observation is unavailable, so older requests cannot restore it.
        if (current == null || previous == null || previous.latest() == null || !previous.latest().canPrecede(current)
                || current.sampledAt() - previous.baseline().sampledAt() > topicFreshnessThresholdMs) {
            return new RateSample(order, current, current, null);
        }

        long elapsed = current.sampledAt() - previous.baseline().sampledAt();
        if (elapsed < Math.max(1L, rateSampleIntervalMs)) {
            return new RateSample(order, previous.baseline(), current, previous.rate());
        }

        double rate = (current.count() - previous.baseline().count()) * 1000.0d / elapsed;
        return new RateSample(order, current, current, rate);
    }

    private record Observation(long sampledAt, long count, long lastActivityAt, UUID series) {
        boolean canPrecede(Observation next) {
            return next.sampledAt >= sampledAt && next.count >= count && next.lastActivityAt >= lastActivityAt
                    && (next.count > count || next.lastActivityAt == lastActivityAt)
                    && series.equals(next.series);
        }
    }

    private record RateSample(long order, Observation baseline, Observation latest, Double rate) {}

    private List<String> parseTopicConfig(String config) {
        LinkedHashSet<String> topics = new LinkedHashSet<>();
        if (config != null) {
            for (String candidate : config.split(",")) {
                String normalized = normalizeTopic(candidate);
                if (!normalized.isBlank()) {
                    topics.add(normalized);
                }
            }
        }
        if (topics.isEmpty()) {
            topics.add(KafkaTopics.CRYPTO_TRADES);
            topics.add(KafkaTopics.CRYPTO_TRADES_DWD);
        }
        return List.copyOf(topics);
    }

    private String normalizeTopic(String topic) {
        return topic == null ? "" : topic.trim();
    }

    public record TopicHealthSnapshot(
            String status,
            boolean ready,
            String currentTradeSourceTopic,
            Set<String> requiredTopics,
            Map<String, TopicSnapshot> topics,
            List<String> missingRequiredTopics,
            List<String> staleRequiredTopics,
            List<String> inactiveRequiredTopics,
            List<String> reasons
    ) {
        public TopicHealthSnapshot {
            requiredTopics = requiredTopics == null ? null : Set.copyOf(requiredTopics);
            topics = topics == null ? null : Map.copyOf(topics);
            missingRequiredTopics = missingRequiredTopics == null ? null : List.copyOf(missingRequiredTopics);
            staleRequiredTopics = staleRequiredTopics == null ? null : List.copyOf(staleRequiredTopics);
            inactiveRequiredTopics = inactiveRequiredTopics == null ? null : List.copyOf(inactiveRequiredTopics);
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record TopicSnapshot(
            String topic,
            boolean required,
            boolean observed,
            boolean healthy,
            Long messagesReceived,
            Double messagesPerSecond,
            Long lastMessageTime,
            Long lastMessageAgeMs,
            String status,
            String producer
    ) {
        @JsonProperty("observationScope")
        public String observationScope() {
            return KafkaTopics.CRYPTO_TRADES.equals(topic) ? RAW_TRADE_PRODUCER_ACKS : "FLINK_OUTPUT_OBSERVATIONS";
        }
    }
}
