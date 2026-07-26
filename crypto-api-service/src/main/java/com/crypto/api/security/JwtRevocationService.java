package com.crypto.api.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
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
 *
 * <h2>降级方向：有意 fail-open</h2>
 * <p>
 * Redis 不可用时本服务放行（{@link #isRevoked} 返回 {@code false}），
 * 方向与 {@code InternalApiAuthInterceptor} 的 fail-closed **相反**，这是刻意的权衡：
 * 内部接口只服务 Python sidecar，拒绝的代价是一个后台能力降级；
 * 而 JWT 校验在用户主链路上，一旦 fail-closed，Redis 抖动会让全站已登录用户瞬间登出。
 * </p>
 * <p>
 * 代价是存在一个"撤销静默失效"的安全窗口，因此两条降级路径都必须可观测：
 * </p>
 * <ul>
 *   <li>{@code jwt.revocation.check.failures} —— fail-open 放行次数（已撤销 token 可能被放过）</li>
 *   <li>{@code jwt.revocation.write.failures} —— 撤销写入失败次数（用户以为登出了，其实 token 仍有效）</li>
 * </ul>
 * <p>
 * 对应告警见 {@code docker/prometheus/rules/pipeline-alerts.yml}。
 * </p>
 */
@Slf4j
@Service
public class JwtRevocationService {

    private static final String KEY_PREFIX = "jwt:revoked:";

    private final StringRedisTemplate redisTemplate;
    private final Counter writeFailureCounter;
    private final Counter checkFailureCounter;

    public JwtRevocationService(StringRedisTemplate redisTemplate, MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.writeFailureCounter = Counter.builder("jwt.revocation.write.failures")
                .description("撤销写入 Redis 失败次数；撤销未生效，token 仍可用")
                .register(meterRegistry);
        this.checkFailureCounter = Counter.builder("jwt.revocation.check.failures")
                .description("撤销检查失败并 fail-open 放行的次数；存在已撤销 token 被放过的窗口")
                .register(meterRegistry);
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
            // 撤销没写进去 = 用户以为登出了但 token 仍然有效，必须可观测。
            writeFailureCounter.increment();
            log.warn("Failed to revoke jti (token remains valid), errorType={}", e.getClass().getSimpleName());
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
            // 有意 fail-open（见类注释）：放行的同时把安全降级窗口暴露成指标。
            checkFailureCounter.increment();
            log.warn("Revocation check failed, failing open (revoked tokens may pass), errorType={}",
                    e.getClass().getSimpleName());
            return false;
        }
    }
}
