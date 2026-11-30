package com.crypto.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.types.Expiration;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.nio.charset.StandardCharsets;

final class DqIncidentCurrentStateStore {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule());
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final String INCIDENT_KEY = "monitor:dq:incident:current";
    private static final String REMEDIATION_KEY = "control:collector:dq:remediation:current";
    private static final String GAP_REPORT_KEY = "monitor:dq:gap-report:current";
    private static final String MANUAL_OVERRIDE_KEY = "control:collector:dq:remediation:manual";
    private static final String ACKNOWLEDGEMENT_KEY = "monitor:dq:incident:ack:current";

    private final StringRedisTemplate redisTemplate;

    DqIncidentCurrentStateStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    void persistSnapshot(Map<String, Object> snapshot) {
        redisTemplate.opsForValue().set(INCIDENT_KEY, toJson(snapshot), 10, TimeUnit.MINUTES);
    }

    void persistRemediation(Map<String, Object> remediation, long expireAt) {
        if (expireAt <= 0L) throw new IllegalArgumentException("Remediation requires an absolute expiry");
        byte[] key = REMEDIATION_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] payload = toJson(remediation).getBytes(StandardCharsets.UTF_8);
        Boolean written = redisTemplate.execute((RedisCallback<Boolean>) connection -> connection.stringCommands().set(
                key, payload, Expiration.unixTimestamp(expireAt, TimeUnit.MILLISECONDS), RedisStringCommands.SetOption.UPSERT));
        if (!Boolean.TRUE.equals(written)) throw new DataAccessResourceFailureException("DQ remediation write was not confirmed");
    }

    DqIncidentMonitorService.DqRemediationPlan readRemediation() {
        Map<String, Object> payload = toMap(redisTemplate.opsForValue().get(REMEDIATION_KEY));
        if (payload.isEmpty()) return null;
        try {
            return OBJECT_MAPPER.readerFor(DqIncidentMonitorService.DqRemediationPlan.class)
                    .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(toJson(payload));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid DQ remediation state", ex);
        }
    }

    void persistGapReport(Map<String, Object> gapReport) {
        redisTemplate.opsForValue().set(GAP_REPORT_KEY, toJson(gapReport), 10, TimeUnit.MINUTES);
    }

    Map<String, Object> readManualOverride() {
        return toMap(redisTemplate.opsForValue().get(MANUAL_OVERRIDE_KEY));
    }

    void persistManualOverride(Map<String, Object> manualOverride, long ttlMs) {
        redisTemplate.opsForValue().set(MANUAL_OVERRIDE_KEY, toJson(manualOverride), ttlMs, TimeUnit.MILLISECONDS);
    }

    Map<String, Object> readAcknowledgement() {
        return toMap(redisTemplate.opsForValue().get(ACKNOWLEDGEMENT_KEY));
    }

    void persistAcknowledgement(Map<String, Object> acknowledgement, long ttlMs) {
        redisTemplate.opsForValue().set(ACKNOWLEDGEMENT_KEY, toJson(acknowledgement), ttlMs, TimeUnit.MILLISECONDS);
    }

    private static Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (key != null) {
                    result.put(String.valueOf(key), item);
                }
            });
            return result;
        }
        if (value instanceof String json && !json.isBlank()) {
            try {
                return OBJECT_MAPPER.readValue(json, MAP_TYPE);
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Invalid DQ incident current state JSON", ex);
            }
        }
        return Map.of();
    }

    private static String toJson(Map<String, Object> payload) {
        try {
            return OBJECT_MAPPER.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize DQ incident current state", ex);
        }
    }
}
