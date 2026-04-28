package com.crypto.collector.service;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;

/**
 * Redis-backed collector leadership lease mechanics.
 */
final class CollectorLeadershipLease {

    private static final String VALUE_SEPARATOR = "|";
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT;
    private static final DefaultRedisScript<Long> RENEW_SCRIPT;

    static {
        RELEASE_SCRIPT = new DefaultRedisScript<>();
        RELEASE_SCRIPT.setScriptText(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
                        "  return redis.call('DEL', KEYS[1]) " +
                        "else " +
                        "  return 0 " +
                        "end");
        RELEASE_SCRIPT.setResultType(Long.class);

        RENEW_SCRIPT = new DefaultRedisScript<>();
        RENEW_SCRIPT.setScriptText(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
                        "  redis.call('PSETEX', KEYS[1], ARGV[2], ARGV[3]) " +
                        "  return 1 " +
                        "else " +
                        "  return 0 " +
                        "end");
        RENEW_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redisTemplate;
    private final String lockKey;
    private final String instanceId;
    private final String runId;
    private final long ttlMs;

    CollectorLeadershipLease(StringRedisTemplate redisTemplate,
            String lockKey,
            String instanceId,
            String runId,
            long ttlMs) {
        this.redisTemplate = redisTemplate;
        this.lockKey = lockKey;
        this.instanceId = instanceId == null || instanceId.isBlank() ? "crypto-collector" : instanceId.trim();
        this.runId = runId;
        this.ttlMs = Math.max(10_000L, ttlMs);
    }

    String buildToken(long acquiredAtMs, long updatedAtMs) {
        return String.join(
                VALUE_SEPARATOR,
                instanceId,
                runId,
                String.valueOf(acquiredAtMs),
                String.valueOf(updatedAtMs));
    }

    boolean tryAcquire(String token) {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(
                lockKey,
                token,
                Duration.ofMillis(ttlMs));
        return Boolean.TRUE.equals(acquired);
    }

    boolean renew(String currentToken, String renewedToken) {
        Long renewed = redisTemplate.execute(
                RENEW_SCRIPT,
                List.of(lockKey),
                currentToken,
                String.valueOf(ttlMs),
                renewedToken);
        return Long.valueOf(1L).equals(renewed);
    }

    void releaseIfOwned(String token) {
        redisTemplate.execute(RELEASE_SCRIPT, List.of(lockKey), token);
    }

    String currentToken() {
        return redisTemplate.opsForValue().get(lockKey);
    }

    static LeadershipLockPayload parseToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String[] parts = token.split("\\Q" + VALUE_SEPARATOR + "\\E");
        if (parts.length < 4) {
            return null;
        }
        try {
            return new LeadershipLockPayload(
                    parts[0],
                    parts[1],
                    Long.parseLong(parts[2]),
                    Long.parseLong(parts[3]));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    record LeadershipLockPayload(
            String instanceId,
            String runId,
            long acquiredAtMs,
            long updatedAtMs) {
    }
}
