package com.crypto.cognition.llm.impl;

import com.crypto.cognition.llm.LlmResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * LLM 响应缓存。
 * <p>
 * 基于 Redis String 实现，缓存键为 {@code cognition:cache:{sha256_hash}}，
 * 默认 TTL 为 6 小时。Why-Engine 对同一 alert_id 的响应整轮缓存以节流 50%+ 成本。
 * </p>
 */
@Slf4j
@Component
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class ResponseCache {

    private static final String CACHE_KEY_PREFIX = "cognition:cache:";
    private static final Duration DEFAULT_TTL = Duration.ofHours(6);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Deprecated(since = "3.0.0")
    public ResponseCache(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = new ObjectMapper();
    }

    /**
     * 查询缓存。
     *
     * @param cacheKey 缓存键（明文，内部会 SHA256 哈希）
     * @return 缓存的响应，未命中返回 null
     */
    @Deprecated(since = "3.0.0")
    public LlmResponse get(String cacheKey) {
        if (cacheKey == null) {
            return null;
        }
        String redisKey = CACHE_KEY_PREFIX + sha256(cacheKey);
        try {
            String json = redisTemplate.opsForValue().get(redisKey);
            if (json == null) {
                log.debug("缓存未命中: {}", cacheKey);
                return null;
            }
            log.debug("缓存命中: {}", cacheKey);
            return objectMapper.readValue(json, LlmResponse.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("缓存反序列化失败，尝试删除脏数据: {}", cacheKey, e);
            try {
                redisTemplate.delete(redisKey);
            } catch (Exception ex) {
                log.warn("删除脏数据缓存失败: {}", cacheKey, ex);
            }
            return null;
        } catch (Exception e) {
            log.warn("读取缓存发生底层 Redis 异常，静默穿透: {}", cacheKey, e);
            return null;
        }
    }

    /**
     * 写入缓存。
     *
     * @param cacheKey 缓存键（明文）
     * @param response 待缓存的响应
     */
    @Deprecated(since = "3.0.0")
    public void put(String cacheKey, LlmResponse response) {
        if (cacheKey == null || response == null) {
            return;
        }
        String redisKey = CACHE_KEY_PREFIX + sha256(cacheKey);
        try {
            String json = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(redisKey, json, DEFAULT_TTL);
            log.debug("缓存写入成功: {}，TTL: {}h", cacheKey, DEFAULT_TTL.toHours());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("缓存序列化失败，跳过写入: {}", cacheKey, e);
        } catch (Exception e) {
            log.warn("写入缓存发生底层 Redis 异常，静默跳过: {}", cacheKey, e);
        }
    }

    /**
     * 生成 SHA-256 哈希（用于缓存键规范化）。
     */
    static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 算法不可用", e);
        }
    }
}
