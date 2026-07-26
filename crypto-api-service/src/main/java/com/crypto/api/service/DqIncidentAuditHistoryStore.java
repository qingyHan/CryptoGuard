package com.crypto.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Slf4j
final class DqIncidentAuditHistoryStore {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final StringRedisTemplate redisTemplate;

    DqIncidentAuditHistoryStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    List<Map<String, Object>> read(String redisKey, int requestedLimit, int configuredLimit, String label) {
        int safeLimit = Math.max(1, Math.min(requestedLimit, Math.max(1, configuredLimit)));
        try {
            ListOperations<String, String> listOperations = redisTemplate.opsForList();
            List<String> rows = listOperations.range(redisKey, 0, safeLimit - 1);
            if (rows == null || rows.isEmpty()) {
                return List.of();
            }
            return rows.stream()
                    .map(DqIncidentAuditHistoryStore::toMap)
                    .filter(map -> !map.isEmpty())
                    .toList();
        } catch (Exception ex) {
            log.warn("Read {} audit history failed: reason={}",
                    label, FailureDiagnostics.exceptionType(ex));
            return List.of();
        }
    }

    boolean append(String redisKey, Map<String, Object> payload, int configuredLimit, String label) {
        try {
            ListOperations<String, String> listOperations = redisTemplate.opsForList();
            listOperations.leftPush(redisKey, toJson(payload));
            listOperations.trim(redisKey, 0, Math.max(0, configuredLimit - 1));
            redisTemplate.expire(redisKey, 7, TimeUnit.DAYS);
            return true;
        } catch (Exception ex) {
            log.warn("Persist {} audit failed: reason={}",
                    label, FailureDiagnostics.exceptionType(ex));
            return false;
        }
    }

    private static Map<String, Object> toMap(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return OBJECT_MAPPER.readValue(value, MAP_TYPE);
        } catch (JsonProcessingException ex) {
            return Map.of();
        }
    }

    private static String toJson(Map<String, Object> payload) {
        try {
            return OBJECT_MAPPER.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize DQ incident audit history", ex);
        }
    }
}
