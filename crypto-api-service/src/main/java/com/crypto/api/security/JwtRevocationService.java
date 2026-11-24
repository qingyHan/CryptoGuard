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
 * JWT 主动吊销服务（jti 黑名单）。
 * <p>
 * 解决"access token 泄露后 24h 内无法主动失效"的安全缺口。
 * 使用 Redis 维护 {@code jwt:revoked:{jti} -> 1}，TTL = 该 token 的剩余有效期，
 * 自动随 token 过期清理，零外部维护成本。
 * </p>
 *
 * <h2>降级方向：默认 fail-closed</h2>
 * <p>
 * Redis 不可用时本服务默认拒绝认证：{@link #isRevoked} 抛出 {@link RevocationStoreUnavailableException}，
 * 由调用方返回 503 {@code AUTH_BACKEND_UNAVAILABLE}——令牌既不被放行，也不被当作「未登录」（FR-50）。
 * 若业务明确接受可用性优先的安全窗口，可通过配置显式开启 fail-open，且必须配套告警和变更审批。
 * </p>
 * <p>
 * 代价是存在一个"撤销静默失效"的安全窗口，因此两条降级路径都必须可观测：
 * </p>
 * <ul>
 * <li>{@code jwt.revocation.check.failures} —— Redis 检查失败次数</li>
 * <li>{@code jwt.revocation.write.failures} —— 撤销写入失败次数（用户以为登出了，其实 token 仍有效）</li>
 * </ul>
 * <p>
 * 对应告警见 {@code docker/prometheus/rules/pipeline-alerts.yml}。
 * </p>
 */
@Slf4j
@Service
public class JwtRevocationService {

    private static final String KEY_PREFIX = "jwt:revoked:";
    /** 用户级吊销水位（FR-26）：值为秒级时间戳，该用户在此（含）之前签发的令牌全部失效。 */
    private static final String USER_KEY_PREFIX = "jwt:revoked:user:";

    private final StringRedisTemplate redisTemplate;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final RevocationStoreBackoff backoff;
    private final Counter writeFailureCounter;
    private final Counter checkFailureCounter;

    /** Redis 故障时默认拒绝认证；仅在明确接受安全窗口时才允许 fail-open。 */
    @org.springframework.beans.factory.annotation.Value("${crypto.security.jwt-revocation.fail-open-on-redis-error:false}")
    private boolean failOpenOnRedisError;

    public JwtRevocationService(StringRedisTemplate redisTemplate, MeterRegistry meterRegistry,
            org.springframework.context.ApplicationEventPublisher events, RevocationStoreBackoff backoff) {
        this.redisTemplate = redisTemplate;
        this.events = events;
        this.backoff = backoff;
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
            // 撤销没写进去 = 用户以为登出了但 token 仍然有效：必须可观测，并让调用方如实告知（不再静默成功）。
            backoff.storeFailed();
            writeFailureCounter.increment();
            log.warn("Failed to revoke jti (token remains valid), errorType={}", e.getClass().getSimpleName());
            throw new RevocationStoreUnavailableException("token revocation could not be recorded", e);
        }
        // 写入成功后通知本实例：用该令牌建立的 WebSocket 会话立即断开（N-06）
        events.publishEvent(new TokenRevokedEvent(jti));
    }

    /**
     * 登出所有设备（FR-26）：记下用户级水位，{@code cutoff} 及之前签发的令牌全部失效。{@code ttl} 取最长令牌寿命
     * （此前签发的令牌最迟那时过期，水位随之不再需要）。写不进时如实上抛，并且不通知断开会话。
     */
    public void revokeAllForUser(Long userId, java.time.Instant cutoff, Duration ttl) {
        long cutoffSecond = cutoff.getEpochSecond();
        try {
            redisTemplate.opsForValue().set(USER_KEY_PREFIX + userId, String.valueOf(cutoffSecond), ttl);
        } catch (Exception e) {
            backoff.storeFailed();
            writeFailureCounter.increment();
            log.warn("Failed to record user-wide revocation (tokens remain valid), errorType={}",
                    e.getClass().getSimpleName());
            throw new RevocationStoreUnavailableException("user-wide revocation could not be recorded", e);
        }
        events.publishEvent(new UserTokensRevokedEvent(userId, cutoffSecond));
    }

    /**
     * 该用户的令牌是否因「登出所有设备」失效：签发时间不晚于水位（同一秒按失效）。有水位而令牌没有签发时间时
     * 按失效处理；存储不可用时与 {@link #isRevoked} 相同，默认 fail-closed。
     */
    public boolean isRevokedForUser(Long userId, java.util.Date issuedAt) {
        if (userId == null) {
            return false;
        }
        if (backoff.inBackoff()) {
            return refusedDuringBackoff();
        }
        String cutoff;
        try {
            cutoff = redisTemplate.opsForValue().get(USER_KEY_PREFIX + userId);
        } catch (Exception e) {
            return unavailable(e);
        }
        if (cutoff == null) {
            return false;
        }
        return issuedAt == null || issuedAt.toInstant().getEpochSecond() <= Long.parseLong(cutoff);
    }

    /**
     * 返回该 jti 是否在黑名单中。撤销存储不可用时默认抛出 {@link RevocationStoreUnavailableException}
     * （fail-closed）；只有显式开启 fail-open 时才返回 false 放行。
     */
    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        if (backoff.inBackoff()) {
            return refusedDuringBackoff();
        }
        try {
            Boolean has = redisTemplate.hasKey(KEY_PREFIX + jti);
            return Boolean.TRUE.equals(has);
        } catch (Exception e) {
            return unavailable(e);
        }
    }

    /**
     * 签发令牌前确认撤销存储可用（login、refresh）：存储不可用时签发的令牌无法通过任何一次认证，
     * 签了只会让客户端以为登录成功。fail-open 配置下不拦截。
     */
    public void requireAvailable() {
        if (backoff.inBackoff()) {
            refusedDuringBackoff();
            return;
        }
        try {
            redisTemplate.hasKey(KEY_PREFIX + "availability-probe");
        } catch (Exception e) {
            unavailable(e);
        }
    }

    /**
     * 退避期内（审查 R-02）：不访问存储，结论与刚失败的那次相同。同样计入检查失败；不逐次写 ERROR，
     * 进入退避的那次失败已经记过。
     */
    private boolean refusedDuringBackoff() {
        checkFailureCounter.increment();
        if (failOpenOnRedisError) {
            return false;
        }
        throw new RevocationStoreUnavailableException("token revocation store unavailable (backing off)");
    }

    private boolean unavailable(Exception e) {
        backoff.storeFailed();
        checkFailureCounter.increment();
        log.error("Revocation store unavailable, failing {} (revoked tokens may pass only when explicitly configured), errorType={}",
                failOpenOnRedisError ? "open" : "closed", e.getClass().getSimpleName());
        if (failOpenOnRedisError) {
            return false;
        }
        throw new RevocationStoreUnavailableException("token revocation store unavailable", e);
    }
}
