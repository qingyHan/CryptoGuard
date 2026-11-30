package com.crypto.api.testsupport;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.types.Expiration;
import org.mockito.Answers;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 执行真实 RedisCallback，让单元测试能核对原子字符串命令与到期参数。 */
public final class RedisStringCommandStub {
    private RedisStringCommandStub() {}

    public static Stub create() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        RedisConnection connection = mock(RedisConnection.class);
        RedisStringCommands commands = mock(RedisStringCommands.class);
        when(template.opsForValue()).thenReturn(valueOperations());
        when(connection.stringCommands()).thenReturn(commands);
        when(commands.set(any(byte[].class), any(byte[].class), any(Expiration.class), eq(RedisStringCommands.SetOption.UPSERT)))
                .thenAnswer(invocation -> {
                    byte[] key = invocation.getArgument(0);
                    byte[] payload = invocation.getArgument(1);
                    if (key == null || payload == null) return null;
                    template.opsForValue().set(new String(key, StandardCharsets.UTF_8), new String(payload, StandardCharsets.UTF_8));
                    return true;
                });
        when(template.execute(org.mockito.ArgumentMatchers.<RedisCallback<Boolean>>any())).thenAnswer(invocation -> {
            RedisCallback<Boolean> callback = invocation.getArgument(0);
            return callback.doInRedis(connection);
        });
        return new Stub(template, commands);
    }

    public record Stub(StringRedisTemplate template, RedisStringCommands commands) {}

    /** 只模拟本组测试使用的字符串读写；到期行为由真实 Redis 验收。 */
    public static ValueOperations<String, String> valueOperations() {
        Map<String, String> stored = new ConcurrentHashMap<>();
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class, invocation -> {
            Object key = invocation.getArguments().length > 0 ? invocation.getArgument(0) : null;
            if ("get".equals(invocation.getMethod().getName())) return key == null ? null : stored.get(key);
            if ("set".equals(invocation.getMethod().getName()) && key instanceof String name
                    && invocation.getArgument(1) instanceof String value) {
                stored.put(name, value);
                return null;
            }
            return Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        return values;
    }
}
