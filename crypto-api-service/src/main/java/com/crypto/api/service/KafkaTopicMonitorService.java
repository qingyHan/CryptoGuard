package com.crypto.api.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.MonitoringUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Kafka topic 运行态监控服务。
 *
 * <p>聚合 raw / cleaned / alerts 等关键 topic 的最近活动时间、吞吐与 producer 标识，
 * 供监控接口和 release gate 统一复用。</p>
 */
@Service
@RequiredArgsConstructor
public class KafkaTopicMonitorService {

    private final StringRedisTemplate redisTemplate;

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

    public TopicHealthSnapshot evaluate() {
        long now = System.currentTimeMillis();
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

        Map<String, TopicSnapshot> topics = new LinkedHashMap<>();
        List<String> missingRequiredTopics = new ArrayList<>();
        List<String> staleRequiredTopics = new ArrayList<>();
        List<String> inactiveRequiredTopics = new ArrayList<>();
        List<String> reasons = new ArrayList<>();

        for (String topic : allTopics) {
            boolean required = requiredTopics.contains(topic);
            boolean observed = observedTopics.contains(topic);
            TopicSnapshot snapshot = buildTopicSnapshot(topic, required, observed, now);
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

    private TopicSnapshot buildTopicSnapshot(String topic, boolean required, boolean observed, long now) {
        Object messagesReceived = redisTemplate.opsForValue().get(
                RedisKeys.buildKafkaTopicMetricKey(topic, "messages_received"));
        Object messagesPerSecond = redisTemplate.opsForValue().get(
                RedisKeys.buildKafkaTopicMetricKey(topic, "messages_per_second"));
        Object lastMessageTime = redisTemplate.opsForValue().get(
                RedisKeys.buildKafkaTopicMetricKey(topic, "last_message_time"));
        Object statusObj = redisTemplate.opsForValue().get(
                RedisKeys.buildKafkaTopicMetricKey(topic, "status"));
        Object producerObj = redisTemplate.opsForValue().get(
                RedisKeys.buildKafkaTopicMetricKey(topic, "producer"));

        long received = MonitoringUtils.toLong(messagesReceived);
        double mps = MonitoringUtils.toDouble(messagesPerSecond);
        long lastMessageTs = MonitoringUtils.toLong(lastMessageTime);
        long ageMs = lastMessageTs > 0L ? Math.max(now - lastMessageTs, 0L) : -1L;
        String explicitStatus = statusObj == null ? "" : String.valueOf(statusObj).trim().toUpperCase(Locale.ROOT);
        String producer = producerObj == null ? "" : String.valueOf(producerObj).trim();
        boolean hasObservation = lastMessageTs > 0L
                || received > 0L
                || mps > 0.0d
                || !explicitStatus.isBlank()
                || !producer.isBlank();

        String status;
        if (!hasObservation) {
            status = required ? "MISSING" : "UNOBSERVED";
        } else if ("ERROR".equals(explicitStatus) || "FAILED".equals(explicitStatus)) {
            status = explicitStatus;
        } else if ("STOPPED".equals(explicitStatus)) {
            status = "STOPPED";
        } else if ("STARTING".equals(explicitStatus) && received <= 0L) {
            status = "STARTING";
        } else if (lastMessageTs <= 0L) {
            status = required ? "MISSING" : "UNOBSERVED";
        } else if (ageMs > topicFreshnessThresholdMs) {
            status = "STALE";
        } else {
            status = "RUNNING";
        }

        return new TopicSnapshot(
                topic,
                required,
                observed,
                "RUNNING".equals(status),
                received,
                mps,
                lastMessageTs,
                ageMs,
                status,
                producer
        );
    }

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
            long messagesReceived,
            double messagesPerSecond,
            long lastMessageTime,
            long lastMessageAgeMs,
            String status,
            String producer
    ) {}
}
