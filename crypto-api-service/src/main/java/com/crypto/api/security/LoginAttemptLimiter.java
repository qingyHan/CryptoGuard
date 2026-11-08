package com.crypto.api.security;

import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import java.util.List;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 登录的账号维度限流（C-14）：同一账号在窗口内失败达到上限后拒绝登录，直到窗口过去；成功登录清零。补在按 IP 的
 * 限流之上，防止从多个地址对同一账号反复尝试。账号名规范化后取哈希作键，不把原始输入写进 Redis。
 * 计数存储不可用时 fail-closed（与吊销存储相同，登录本来也需要它）。
 */
@Component
public class LoginAttemptLimiter {

    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);
    private static final String KEY_PREFIX = "auth:login:fail:";

    /** 加一，并只在第一次（窗口开始时）设过期：两步在 Redis 里一起完成，不会留下没有过期的计数。 */
    private static final RedisScript<Long> COUNT_FAILURE = new DefaultRedisScript<>(
            "local count = redis.call('INCR', KEYS[1]) "
                    + "if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end "
                    + "return count",
            Long.class);

    private final StringRedisTemplate redis;

    public LoginAttemptLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void requireAllowed(String username) {
        String failures;
        try {
            failures = redis.opsForValue().get(keyOf(username));
        } catch (RuntimeException e) {
            throw new RevocationStoreUnavailableException("login attempt store unavailable", e);
        }
        if (failures != null && Long.parseLong(failures) >= MAX_FAILURES) {
            throw new BusinessException(BizCode.LOGIN_TOO_MANY_ATTEMPTS,
                    "该账号登录失败次数过多，请 " + WINDOW.toMinutes() + " 分钟后再试");
        }
    }

    public void recordFailure(String username) {
        try {
            redis.execute(COUNT_FAILURE, List.of(keyOf(username)), String.valueOf(WINDOW.toMillis()));
        } catch (RuntimeException e) {
            throw new RevocationStoreUnavailableException("login attempt could not be recorded", e);
        }
    }

    public void reset(String username) {
        try {
            redis.delete(keyOf(username));
        } catch (RuntimeException e) {
            throw new RevocationStoreUnavailableException("login attempts could not be cleared", e);
        }
    }

    private static String keyOf(String username) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
            return KEY_PREFIX + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
