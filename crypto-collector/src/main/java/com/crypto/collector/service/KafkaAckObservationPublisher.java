package com.crypto.collector.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.monitoring.KafkaTopicObservation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Slf4j
@Component
public class KafkaAckObservationPublisher {
    private static final DefaultRedisScript<Long> UPDATE =
            new DefaultRedisScript<>(KafkaTopicObservation.UPDATE_SCRIPT, Long.class);
    private static final List<String> KEYS = List.of(KafkaTopicObservation.key(KafkaTopics.CRYPTO_TRADES));

    private final StringRedisTemplate redis;

    public KafkaAckObservationPublisher(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void publish(long count, long lastAckAt) {
        try {
            redis.execute(UPDATE, KEYS, Long.toString(count), Long.toString(lastAckAt),
                    "CollectorService", UUID.randomUUID().toString());
        } catch (RuntimeException ex) {
            // The update may have reached Redis before the connection failed. Retrying could count it twice.
            log.warn("Kafka ACK observation write failed: batchSize={}", count, ex);
        }
    }
}
