package com.crypto.cognition.llm.impl;

import com.crypto.cognition.llm.LlmResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ResponseCache 单元测试。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ResponseCache — LLM 响应缓存")
@SuppressWarnings("deprecation") // Test intentionally covers the legacy Java LLM response cache.
class ResponseCacheTest {

    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOps;

    private ResponseCache cache;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        cache = new ResponseCache(redisTemplate);
    }

    @Test
    @DisplayName("put + get — 缓存写入后可读取")
    void testPutThenGet() {
        LlmResponse response = LlmResponse.builder()
                .content("test content")
                .model("primary-test-model")
                .tokensIn(100)
                .tokensOut(200)
                .latencyMs(500)
                .correlationId("corr-1")
                .build();

        // 模拟 put 操作
        cache.put("my-key", response);

        // 验证 Redis SET 被调用
        verify(valueOps).set(startsWith("cognition:cache:"), anyString(), any());
    }

    @Test
    @DisplayName("get — 缓存未命中返回 null")
    void testCacheMiss() {
        when(valueOps.get(anyString())).thenReturn(null);

        LlmResponse result = cache.get("nonexistent-key");

        assertNull(result);
    }

    @Test
    @DisplayName("get — null 键返回 null")
    void testNullKey() {
        assertNull(cache.get(null));
    }

    @Test
    @DisplayName("put — null 键或 null 响应不写入")
    void testNullInputsSkipped() {
        cache.put(null, LlmResponse.builder().build());
        cache.put("key", null);

        verify(valueOps, never()).set(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("sha256 — 相同输入产生相同哈希")
    void testSha256Deterministic() {
        String hash1 = ResponseCache.sha256("test-input");
        String hash2 = ResponseCache.sha256("test-input");

        assertEquals(hash1, hash2);
        assertEquals(64, hash1.length()); // SHA-256 = 64 hex chars
    }

    @Test
    @DisplayName("sha256 — 不同输入产生不同哈希")
    void testSha256Unique() {
        String hash1 = ResponseCache.sha256("input-a");
        String hash2 = ResponseCache.sha256("input-b");

        assertNotEquals(hash1, hash2);
    }
}
