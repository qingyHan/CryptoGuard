package com.crypto.api.security;

import org.springframework.data.redis.core.script.RedisScript;
import java.util.List;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import com.crypto.api.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** C-14：登录此前只按 IP 限流，同一账号可从多个地址无限尝试。 */
@DisplayName("登录账号维度限流（C-14）")
class LoginAttemptLimiterTest {

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_000_000L);
    private final RevocationStoreBackoff backoff = new RevocationStoreBackoff(now::get);
    private final io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(redis, backoff, meters);

    {
        when(redis.opsForValue()).thenReturn(values);
    }

    private static RedisScript<Long> anyLongScript() {
        return any();
    }

    @Test
    @DisplayName("同一来源对同一账号失败达到上限后 429，账号名大小写与空白不影响，键里不出现原始账号名与地址")
    void tooManyFailuresLockTheAccountForTheWindow() {
        when(values.get(startsWith("auth:login:fail:"))).thenReturn(String.valueOf(LoginAttemptLimiter.MAX_FAILURES));

        assertThatThrownBy(() -> limiter.requireAllowed(" Alice ", "203.0.113.7"))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getHttpStatus().value()).isEqualTo(429));
        verify(values, never()).get(org.mockito.ArgumentMatchers.contains("alice"));
        verify(values, never()).get(org.mockito.ArgumentMatchers.contains("203.0.113.7"));
    }

    @Test
    @DisplayName("审查 R-04：锁定按「账号 + 来源」计，他人从别的地址输错密码锁不住本人")
    void anotherSourceCannotLockTheAccount() {
        java.util.Map<String, String> counts = new java.util.HashMap<>();
        when(values.get(anyString())).thenAnswer(invocation -> counts.get(invocation.getArgument(0, String.class)));
        when(redis.execute(anyLongScript(), anyList(), any())).thenAnswer(invocation -> {
            List<String> keys = invocation.getArgument(1);
            keys.forEach(key -> counts.merge(key, "1", (a, b) -> String.valueOf(Long.parseLong(a) + 1)));
            return Long.parseLong(counts.get(keys.get(1)));
        });

        for (int i = 0; i < LoginAttemptLimiter.MAX_FAILURES; i++) {
            limiter.recordFailure("alice", "198.51.100.9");
        }

        assertThatThrownBy(() -> limiter.requireAllowed("alice", "198.51.100.9")).isInstanceOf(BusinessException.class);
        limiter.requireAllowed("alice", "203.0.113.7");
    }

    @Test
    @DisplayName("审查 R-04：同一账号在窗口内累计失败达到告警线时告警一次（不锁定），之后不重复")
    void manyFailuresOnOneAccountRaiseAnAlertOnce() {
        when(redis.execute(anyLongScript(), anyList(), any()))
                .thenReturn(LoginAttemptLimiter.ACCOUNT_ALERT_FAILURES - 1L)
                .thenReturn((long) LoginAttemptLimiter.ACCOUNT_ALERT_FAILURES)
                .thenReturn(LoginAttemptLimiter.ACCOUNT_ALERT_FAILURES + 1L);

        limiter.recordFailure("alice", "198.51.100.1");
        assertThat(meters.find("auth.login.account.failure.alerts").counter().count()).isZero();
        limiter.recordFailure("alice", "198.51.100.2");
        limiter.recordFailure("alice", "198.51.100.3");
        assertThat(meters.find("auth.login.account.failure.alerts").counter().count()).isEqualTo(1.0);
        assertThat(LoginAttemptLimiter.ACCOUNT_ALERT_FAILURES).isGreaterThan(LoginAttemptLimiter.MAX_FAILURES);
    }

    @Test
    @DisplayName("审查 R-02：吊销存储刚判定不可用时，登录限流在退避期内直接报存储不可用，不再等超时")
    void theSharedBackoffRefusesWithoutAskingTheStore() {
        backoff.storeFailed();

        assertThatThrownBy(() -> limiter.requireAllowed("alice", "198.51.100.1"))
                .isInstanceOf(RevocationStoreUnavailableException.class);
        assertThatThrownBy(() -> limiter.recordFailure("alice", "198.51.100.1"))
                .isInstanceOf(RevocationStoreUnavailableException.class);
        org.mockito.Mockito.verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("上限以下放行；失败计数与窗口过期在一次脚本里写入，成功登录清零")
    void failuresAreCountedInAWindowAndASuccessClearsThem() {
        when(values.get(anyString())).thenReturn(String.valueOf(LoginAttemptLimiter.MAX_FAILURES - 1));
        limiter.requireAllowed("alice", "198.51.100.1");

        // 审查 R-03：此前先 INCR 再单独 EXPIRE，后一步失败时键没有过期，满 10 次的账号被永久锁定。
        // 计数与过期改为同一次脚本调用，不再分两步写。
        when(redis.execute(anyLongScript(), anyList(), any())).thenReturn(1L);
        limiter.recordFailure("alice", "198.51.100.1");
        verify(redis).execute(anyLongScript(), argThat((List<String> keys) ->
                keys.size() == 2 && keys.get(0).startsWith("auth:login:fail:") && keys.get(1).startsWith("auth:login:account:")),
                org.mockito.ArgumentMatchers.eq(String.valueOf(LoginAttemptLimiter.WINDOW.toMillis())));
        verify(values, never()).increment(anyString());
        verify(redis, never()).expire(anyString(), any(Duration.class));

        limiter.reset("ALICE", "198.51.100.1");
        verify(redis).delete(startsWith("auth:login:fail:"));
        // 成功登录只清本来源的计数；账号总计数留到窗口结束，分布式尝试不会被一次成功登录抹掉
        verify(redis, never()).delete(startsWith("auth:login:account:"));
        assertThat(LoginAttemptLimiter.WINDOW).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    @DisplayName("失败计数写不进存储时如实报存储不可用")
    @SuppressWarnings("unchecked")
    void aFailureThatCannotBeRecordedIsReported() {
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenThrow(new RedisConnectionFailureException("down"));

        assertThatThrownBy(() -> limiter.recordFailure("alice", "198.51.100.1")).isInstanceOf(RevocationStoreUnavailableException.class);
    }

    @Test
    @DisplayName("计数存储不可用时不放行（与吊销存储同样 fail-closed）")
    void anUnavailableStoreDoesNotLetLoginsThrough() {
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));

        assertThatThrownBy(() -> limiter.requireAllowed("alice", "198.51.100.1")).isInstanceOf(RevocationStoreUnavailableException.class);
    }
}
