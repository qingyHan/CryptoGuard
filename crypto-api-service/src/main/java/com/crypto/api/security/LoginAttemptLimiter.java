package com.crypto.api.security;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 登录失败限流（C-14），补在按 IP 的请求限流之上。
 * <ul>
 * <li>锁定按「账号 + 来源地址」计（审查 R-04）：同一来源对同一账号在窗口内失败达到 {@link #MAX_FAILURES} 次后，
 * 该来源对该账号的登录被拒绝，直到窗口过去；成功登录清零。此前只按账号锁定且在校验密码之前，任何人从任何地址
 * 输错 10 次就能让别人（包括管理员）一直无法登录。</li>
 * <li>账号总失败数只告警、不锁定：窗口内累计达到 {@link #ACCOUNT_ALERT_FAILURES} 次时记一次告警指标与 WARN，
 * 用来发现从多个地址对同一账号的尝试；锁定它会重新给出可被滥用的锁死手段。</li>
 * </ul>
 * 账号名规范化后与地址一起取哈希作键，不把原始输入写进 Redis。计数存储与吊销存储同为 Redis：不可用时
 * fail-closed，并与吊销检查共用退避（审查 R-02），退避期内直接报不可用，不再等超时。
 */
@Slf4j
@Component
public class LoginAttemptLimiter {

    static final int MAX_FAILURES = 10;
    static final int ACCOUNT_ALERT_FAILURES = 50;
    static final Duration WINDOW = Duration.ofMinutes(15);
    private static final String KEY_PREFIX = "auth:login:fail:";
    private static final String ACCOUNT_KEY_PREFIX = "auth:login:account:";

    /**
     * 本来源与账号总数各加一，并只在各自第一次（窗口开始时）设过期，返回账号总数：在 Redis 里一起完成，不会留下
     * 没有过期的计数（审查 R-03）。
     */
    private static final RedisScript<Long> COUNT_FAILURE = new DefaultRedisScript<>(
            "local source = redis.call('INCR', KEYS[1]) "
                    + "if source == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end "
                    + "local account = redis.call('INCR', KEYS[2]) "
                    + "if account == 1 then redis.call('PEXPIRE', KEYS[2], ARGV[1]) end "
                    + "return account",
            Long.class);

    private final StringRedisTemplate redis;
    private final RevocationStoreBackoff backoff;
    private final Counter accountAlerts;

    public LoginAttemptLimiter(StringRedisTemplate redis, RevocationStoreBackoff backoff, MeterRegistry meterRegistry) {
        this.redis = redis;
        this.backoff = backoff;
        this.accountAlerts = Counter.builder("auth.login.account.failure.alerts")
                .description("同一账号在窗口内累计登录失败达到告警线的次数（多来源尝试的迹象）")
                .register(meterRegistry);
    }

    public void requireAllowed(String username, String clientIp) {
        String failures = callStore(() -> redis.opsForValue().get(sourceKeyOf(username, clientIp)),
                "login attempt store unavailable");
        if (failures != null && Long.parseLong(failures) >= MAX_FAILURES) {
            throw new BusinessException(BizCode.LOGIN_TOO_MANY_ATTEMPTS,
                    "该账号登录失败次数过多，请 " + WINDOW.toMinutes() + " 分钟后再试");
        }
    }

    public void recordFailure(String username, String clientIp) {
        Long accountFailures = callStore(() -> redis.execute(COUNT_FAILURE,
                List.of(sourceKeyOf(username, clientIp), ACCOUNT_KEY_PREFIX + digest(normalized(username))),
                String.valueOf(WINDOW.toMillis())), "login attempt could not be recorded");
        // 恰好到线时告警一次；窗口内之后的失败不重复告警
        if (accountFailures != null && accountFailures == ACCOUNT_ALERT_FAILURES) {
            accountAlerts.increment();
            log.warn("Login failures for one account reached {} within {} min from multiple attempts, accountKey={}",
                    ACCOUNT_ALERT_FAILURES, WINDOW.toMinutes(), digest(normalized(username)).substring(0, 12));
        }
    }

    /** 成功登录清掉本来源的计数；账号总数留到窗口结束，一次成功登录不抹掉从别处的尝试。 */
    public void reset(String username, String clientIp) {
        callStore(() -> redis.delete(sourceKeyOf(username, clientIp)), "login attempts could not be cleared");
    }

    private <T> T callStore(java.util.function.Supplier<T> call, String failure) {
        if (backoff.inBackoff()) {
            throw new RevocationStoreUnavailableException(failure);
        }
        try {
            return call.get();
        } catch (RuntimeException e) {
            backoff.storeFailed();
            throw new RevocationStoreUnavailableException(failure, e);
        }
    }

    private static String normalized(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    private static String sourceKeyOf(String username, String clientIp) {
        return KEY_PREFIX + digest(normalized(username) + "|" + (clientIp == null ? "" : clientIp.trim()));
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
