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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * {@link JwtRevocationService} 降级可观测性测试。
 * <p>
 * 本服务在 Redis 不可用时**有意** fail-open（放行已撤销的 token）：若改为 fail-closed，
 * Redis 抖动会让全站用户瞬间登出，可用性代价过大。但既然选择了放行，
 * 这个安全降级窗口就必须可观测——否则 token 撤销静默失效，没有任何人会发现。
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
    private JwtRevocationService service;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        service = new JwtRevocationService(redisTemplate, meterRegistry);
    }

    private double counter(String name) {
        var counter = meterRegistry.find(name).counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    @DisplayName("Redis 不可用导致撤销检查放行时，必须累加 fail-open 指标")
    void checkFailureIncrementsFailOpenCounter() {
        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));

        assertFalse(service.isRevoked("jti-1"), "保持 fail-open：Redis 不可用时放行");
        assertEquals(1.0, counter("jwt.revocation.check.failures"),
                "fail-open 是安全降级窗口，必须有指标能被告警捕获");
    }

    @Test
    @DisplayName("撤销写入失败必须累加指标——用户以为登出了，实际 token 仍有效")
    void revokeFailureIncrementsWriteFailureCounter() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        doThrow(new RuntimeException("redis down"))
                .when(valueOperations).set(anyString(), anyString(), any(java.time.Duration.class));

        service.revoke("jti-2", LocalDateTime.now(ZoneOffset.UTC).plusHours(1));

        assertEquals(1.0, counter("jwt.revocation.write.failures"),
                "写入失败意味着撤销没生效，必须可观测");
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
