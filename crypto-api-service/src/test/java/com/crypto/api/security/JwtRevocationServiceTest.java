package com.crypto.api.security;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * {@link JwtRevocationService} 降级可观测性测试。
 * <p>
 * 本服务在 Redis 不可用时默认 fail-closed，避免已撤销 token 在故障窗口继续使用；
 * 检查失败仍必须可观测。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("JwtRevocationService — 降级可观测性")
class JwtRevocationServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private MeterRegistry meterRegistry;
    private org.springframework.context.ApplicationEventPublisher events;
    private JwtRevocationService service;
    private final java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_000_000L);
    private RevocationStoreBackoff backoff;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        events = org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class);
        backoff = new RevocationStoreBackoff(now::get);
        service = new JwtRevocationService(redisTemplate, meterRegistry, events, backoff);
    }

    @Test
    @DisplayName("审查 R-02：一次检查失败后，退避期内的检查不再访问存储，直接 fail-closed 并计入检查失败")
    void aFailedCheckBacksOffInsteadOfWaitingOutEveryTimeout() {
        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));
        assertThrows(RevocationStoreUnavailableException.class, () -> service.isRevoked("jti-a"));

        now.addAndGet(RevocationStoreBackoff.BACKOFF_MS - 1);
        assertThrows(RevocationStoreUnavailableException.class, () -> service.isRevoked("jti-b"));
        assertThrows(RevocationStoreUnavailableException.class, () -> service.isRevokedForUser(42L, new java.util.Date()));
        assertThrows(RevocationStoreUnavailableException.class, service::requireAvailable);

        // 只在第一次访问了存储；其余三次都是退避期内的直接拒绝，同样可观测
        org.mockito.Mockito.verify(redisTemplate, org.mockito.Mockito.times(1)).hasKey(anyString());
        org.mockito.Mockito.verify(redisTemplate, org.mockito.Mockito.never()).opsForValue();
        assertEquals(4.0, counter("jwt.revocation.check.failures"));
    }

    @Test
    @DisplayName("审查 R-02：退避期过后重新探测，存储恢复即照常检查")
    void theStoreIsAskedAgainOnceTheBackoffEnds() {
        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("redis down")).thenReturn(false);
        assertThrows(RevocationStoreUnavailableException.class, () -> service.isRevoked("jti-a"));

        now.addAndGet(RevocationStoreBackoff.BACKOFF_MS);
        assertFalse(service.isRevoked("jti-a"));
        org.mockito.Mockito.verify(redisTemplate, org.mockito.Mockito.times(2)).hasKey(anyString());
    }

    private double counter(String name) {
        var counter = meterRegistry.find(name).counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    @DisplayName("Redis 不可用时默认拒绝：抛出「存储不可用」（不放行、也不当作未登录），并记录检查失败（FR-50）")
    void checkFailureIncrementsFailOpenCounter() {
        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));

        assertThrows(RevocationStoreUnavailableException.class, () -> service.isRevoked("jti-1"),
                "默认 fail-closed：Redis 不可用时既不返回「未吊销」，也不伪装成「已吊销/未登录」");
        assertEquals(1.0, counter("jwt.revocation.check.failures"),
                "Redis 检查失败必须有指标能被告警捕获");
    }

    @Test
    @DisplayName("撤销写入失败必须累加指标并如实上抛——用户以为登出了，实际 token 仍有效（FR-50）")
    void revokeFailureIncrementsWriteFailureCounter() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        doThrow(new RuntimeException("redis down"))
                .when(valueOperations).set(anyString(), anyString(), any(java.time.Duration.class));

        assertThrows(RevocationStoreUnavailableException.class,
                () -> service.revoke("jti-2", LocalDateTime.now(ZoneOffset.UTC).plusHours(1)));

        assertEquals(1.0, counter("jwt.revocation.write.failures"),
                "写入失败意味着撤销没生效，必须可观测");
    }

    @Test
    @DisplayName("FR-26：登出所有设备记下用户级水位，水位及之前签发的令牌全部失效，之后签发的不受影响")
    void userWatermarkEndsEveryTokenIssuedUpToIt() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        java.time.Instant cutoff = java.time.Instant.parse("2026-11-05T08:00:00Z");

        service.revokeAllForUser(42L, cutoff, java.time.Duration.ofDays(7));

        org.mockito.Mockito.verify(valueOperations).set("jwt:revoked:user:42",
                String.valueOf(cutoff.getEpochSecond()), java.time.Duration.ofDays(7));
        org.mockito.Mockito.verify(events).publishEvent(new UserTokensRevokedEvent(42L, cutoff.getEpochSecond()));

        when(valueOperations.get("jwt:revoked:user:42")).thenReturn(String.valueOf(cutoff.getEpochSecond()));
        assertTrue(service.isRevokedForUser(42L, java.util.Date.from(cutoff.minusSeconds(60))), "之前签发：失效");
        assertTrue(service.isRevokedForUser(42L, java.util.Date.from(cutoff)), "同一秒签发：失效（宁可多吊销）");
        assertFalse(service.isRevokedForUser(42L, java.util.Date.from(cutoff.plusSeconds(1))), "之后签发：有效");
        assertTrue(service.isRevokedForUser(42L, null), "有水位而令牌没有签发时间：按失效处理");

        when(valueOperations.get("jwt:revoked:user:7")).thenReturn(null);
        assertFalse(service.isRevokedForUser(7L, null), "没有水位：不受影响");
    }

    @Test
    @DisplayName("FR-26：水位读不到时 fail-closed，写不进时如实上抛且不通知")
    void userWatermarkFailsClosed() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenThrow(new RuntimeException("redis down"));
        assertThrows(RevocationStoreUnavailableException.class,
                () -> service.isRevokedForUser(42L, new java.util.Date()));

        doThrow(new RuntimeException("redis down"))
                .when(valueOperations).set(anyString(), anyString(), any(java.time.Duration.class));
        assertThrows(RevocationStoreUnavailableException.class,
                () -> service.revokeAllForUser(42L, java.time.Instant.now(), java.time.Duration.ofDays(7)));
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never()).publishEvent(any(UserTokensRevokedEvent.class));
    }

    @Test
    @DisplayName("吊销写入成功后通知本实例断开该令牌的 WebSocket 会话；写入失败时不通知（N-06）")
    void revokePublishesTheRevocationOnlyOnceRecorded() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        service.revoke("jti-5", LocalDateTime.now(ZoneOffset.UTC).plusHours(1));
        org.mockito.Mockito.verify(events).publishEvent(new TokenRevokedEvent("jti-5"));

        doThrow(new RuntimeException("redis down"))
                .when(valueOperations).set(anyString(), anyString(), any(java.time.Duration.class));
        assertThrows(RevocationStoreUnavailableException.class,
                () -> service.revoke("jti-6", LocalDateTime.now(ZoneOffset.UTC).plusHours(1)));
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never()).publishEvent(new TokenRevokedEvent("jti-6"));
    }

    @Test
    @DisplayName("签发前探测：存储不可用时拒绝签发，可用时放行（FR-50）")
    void requireAvailableProbesTheStore() {
        when(redisTemplate.hasKey(anyString())).thenReturn(false);
        assertDoesNotThrow(service::requireAvailable);

        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));
        assertThrows(RevocationStoreUnavailableException.class, service::requireAvailable);
    }

    @Test
    @DisplayName("只有显式开启 fail-open 时才放行，且仍记录检查失败")
    void failOpenOnlyWhenConfigured() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "failOpenOnRedisError", true);
        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));

        assertFalse(service.isRevoked("jti-4"));
        assertDoesNotThrow(service::requireAvailable);
        assertEquals(2.0, counter("jwt.revocation.check.failures"));
    }

    @Test
    @DisplayName("正常路径不产生失败指标")
    void happyPathDoesNotIncrementFailureCounters() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.hasKey(anyString())).thenReturn(true);

        service.revoke("jti-3", LocalDateTime.now(ZoneOffset.UTC).plusHours(1));
        assertTrue(service.isRevoked("jti-3"));

        assertEquals(0.0, counter("jwt.revocation.write.failures"));
        assertEquals(0.0, counter("jwt.revocation.check.failures"));
    }
}
