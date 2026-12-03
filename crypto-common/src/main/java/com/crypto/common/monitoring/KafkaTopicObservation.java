package com.crypto.common.monitoring;

import com.crypto.common.constants.RedisKeys;

/**
 * Atomic Redis projection of producer-side activity. Count measures observations since the key
 * was created. The timestamp and producer identify the latest observation across all writers.
 */
public final class KafkaTopicObservation {

    public static final String COUNT = "count";
    public static final String LAST_ACTIVITY_AT = "lastActivityAt";
    public static final String PRODUCER = "producer";
    public static final String SERIES = "series";

    /**
     * KEYS[1] is the topic hash. ARGV holds the positive count delta, observed epoch ms, producer
     * and a new UUID for this write, retained as the series identifier only on hash creation.
     */
    public static final String UPDATE_SCRIPT = """
            local observedAt = tonumber(ARGV[2])
            local delta = tonumber(ARGV[1])
            if not delta or delta < 1 or not observedAt or observedAt < 1
                    or not ARGV[3] or ARGV[3] == '' or not ARGV[4] or ARGV[4] == '' then
                return redis.error_reply('invalid topic observation')
            end
            local lastActivity = tonumber(redis.call('HGET', KEYS[1], '$LAST_ACTIVITY_AT'))
            redis.call('HINCRBY', KEYS[1], '$COUNT', ARGV[1])
            redis.call('HSETNX', KEYS[1], '$SERIES', ARGV[4])
            if not lastActivity or observedAt >= lastActivity then
                redis.call('HSET', KEYS[1], '$LAST_ACTIVITY_AT', ARGV[2], '$PRODUCER', ARGV[3])
            end
            return 1
            """.replace("$LAST_ACTIVITY_AT", LAST_ACTIVITY_AT)
            .replace("$COUNT", COUNT)
            .replace("$SERIES", SERIES)
            .replace("$PRODUCER", PRODUCER);

    private KafkaTopicObservation() {
    }

    public static String key(String topic) {
        return RedisKeys.buildKafkaTopicObservationKey(topic);
    }
}
