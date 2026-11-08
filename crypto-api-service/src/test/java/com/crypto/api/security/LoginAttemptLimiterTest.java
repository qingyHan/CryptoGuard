package com.crypto.api.security;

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
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(redis);

    {
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    @DisplayName("失败次数达到上限后该账号 429，账号名大小写与空白不影响，键里不出现原始账号名")
    void tooManyFailuresLockTheAccountForTheWindow() {
        when(values.get(startsWith("auth:login:fail:"))).thenReturn(String.valueOf(LoginAttemptLimiter.MAX_FAILURES));

        assertThatThrownBy(() -> limiter.requireAllowed(" Alice "))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getHttpStatus().value()).isEqualTo(429));
        verify(values, never()).get("auth:login:fail:alice");
    }

    @Test
    @DisplayName("上限以下放行；首次失败设置窗口过期，成功登录清零")
    void failuresAreCountedInAWindowAndASuccessClearsThem() {
        when(values.get(anyString())).thenReturn(String.valueOf(LoginAttemptLimiter.MAX_FAILURES - 1));
        limiter.requireAllowed("alice");

        when(values.increment(anyString())).thenReturn(1L);
        limiter.recordFailure("alice");
        verify(redis).expire(startsWith("auth:login:fail:"), org.mockito.ArgumentMatchers.eq(LoginAttemptLimiter.WINDOW));

        limiter.reset("ALICE");
        verify(redis).delete(startsWith("auth:login:fail:"));
        assertThat(LoginAttemptLimiter.WINDOW).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    @DisplayName("计数存储不可用时不放行（与吊销存储同样 fail-closed）")
    void anUnavailableStoreDoesNotLetLoginsThrough() {
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));

        assertThatThrownBy(() -> limiter.requireAllowed("alice")).isInstanceOf(RevocationStoreUnavailableException.class);
    }
}
