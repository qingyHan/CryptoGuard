package com.crypto.api.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * [M-A6] JWT 主动吊销服务（jti 黑名单）。
 * <p>
 * 解决"access token 泄露后 24h 内无法主动失效"的安全缺口。
 * 使用 Redis 维护 {@code jwt:revoked:{jti} -> 1}，TTL = 该 token 的剩余有效期，
 * 自动随 token 过期清理，零外部维护成本。
 * </p>
 */
@Slf4j
@Service
public class JwtRevocationService {

    private static final String KEY_PREFIX = "jwt:revoked:";

    private final StringRedisTemplate redisTemplate;

    public JwtRevocationService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 吊销一个 token。
     *
     * @param jti        JWT 唯一 id（{@link JwtTokenProvider#getJti(String)}）
     * @param expiration token 过期时间（用作 Redis TTL）
     */
    public void revoke(String jti, LocalDateTime expiration) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        long ttlSeconds = 0;
        if (expiration != null) {
            ttlSeconds = expiration.toEpochSecond(ZoneOffset.UTC) - LocalDateTime.now(ZoneOffset.UTC).toEpochSecond(ZoneOffset.UTC);
        }
        if (ttlSeconds <= 0) {
            return; // 已过期，无需写入
        }
        try {
            redisTemplate.opsForValue().set(KEY_PREFIX + jti, "1", Duration.ofSeconds(ttlSeconds));
        } catch (Exception e) {
            log.warn("Failed to revoke jti={}: {}", jti, e.getMessage());
        }
    }

    /** 返回 true 表示该 jti 在黑名单中。Redis 不可用时降级为放行（fail-open，保证可用性）。 */
    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        try {
            Boolean has = redisTemplate.hasKey(KEY_PREFIX + jti);
            return Boolean.TRUE.equals(has);
        } catch (Exception e) {
            log.debug("Revocation check failed (fail-open) jti={}: {}", jti, e.getMessage());
            return false;
        }
    }
}
