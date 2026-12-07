package com.crypto.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.crypto.common.control.DqControlStateJson;
import com.crypto.common.control.DqRemediationControl;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.types.Expiration;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.nio.charset.StandardCharsets;

final class DqIncidentCurrentStateStore {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule());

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
        String json = toJson(remediation);
        var plan = decodeRemediation(json);
        if (plan.expireAt() != expireAt) throw new IllegalArgumentException("Remediation expiry must match its stored deadline");
        byte[] key = REMEDIATION_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        Boolean written = redisTemplate.execute((RedisCallback<Boolean>) connection -> connection.stringCommands().set(
                key, payload, Expiration.unixTimestamp(expireAt, TimeUnit.MILLISECONDS), RedisStringCommands.SetOption.UPSERT));
        if (!Boolean.TRUE.equals(written)) throw new DataAccessResourceFailureException("DQ remediation write was not confirmed");
    }

    DqIncidentMonitorService.DqRemediationPlan readRemediation() {
        String json = redisTemplate.opsForValue().get(REMEDIATION_KEY);
        if (json == null) return null;
        return decodeRemediation(json);
    }

    private static DqIncidentMonitorService.DqRemediationPlan decodeRemediation(String json) {
        DqRemediationControl control = decode(json, DqRemediationControl.class);
        RemediationMetadata metadata = decode(json, RemediationMetadata.class);
        return new DqIncidentMonitorService.DqRemediationPlan(control, metadata.incidentReason(),
                metadata.recentQuarantinedEvents(), metadata.topReasonCode(), metadata.impactedSymbols(),
                metadata.origin(), metadata.evidence());
    }

    private record RemediationMetadata(String incidentReason, long recentQuarantinedEvents,
            String topReasonCode, java.util.List<Map<String, Object>> impactedSymbols,
            DqIncidentMonitorService.RemediationOrigin origin, DqRemediationEvidence evidence) {}

    private static <T> T decode(String json, Class<T> type) {
        try {
            T record = DqControlStateJson.read(json, type);
            if (record instanceof DqRemediationControl control) requireObservedTime(control.evaluatedAt());
            if (record instanceof DqIncidentMonitorService.DqManualOverrideSnapshot manual) requireObservedTime(manual.updatedAt());
            if (record instanceof DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement) requireObservedTime(acknowledgement.updatedAt());
            return record;
        } catch (IllegalArgumentException exception) {
            throw new DataAccessResourceFailureException("Invalid DQ persisted control state");
        }
    }

    private static void requireObservedTime(long observedAt) {
        if (observedAt > System.currentTimeMillis()) throw new IllegalArgumentException("DQ observation cannot come from the future");
    }

    void persistGapReport(Map<String, Object> gapReport) {
        redisTemplate.opsForValue().set(GAP_REPORT_KEY, toJson(gapReport), 10, TimeUnit.MINUTES);
    }

    DqIncidentMonitorService.DqManualOverrideSnapshot readManualOverride() {
        String json = redisTemplate.opsForValue().get(MANUAL_OVERRIDE_KEY);
        return json == null ? null : decode(json, DqIncidentMonitorService.DqManualOverrideSnapshot.class);
    }

    void persistManualOverride(Map<String, Object> manualOverride, long ttlMs) {
        String json = toJson(manualOverride);
        decode(json, DqIncidentMonitorService.DqManualOverrideSnapshot.class);
        redisTemplate.opsForValue().set(MANUAL_OVERRIDE_KEY, json, ttlMs, TimeUnit.MILLISECONDS);
    }

    DqIncidentMonitorService.DqIncidentAcknowledgement readAcknowledgement() {
        String json = redisTemplate.opsForValue().get(ACKNOWLEDGEMENT_KEY);
        return json == null ? null : decode(json, DqIncidentMonitorService.DqIncidentAcknowledgement.class);
    }

    void persistAcknowledgement(Map<String, Object> acknowledgement, long ttlMs) {
        String json = toJson(acknowledgement);
        decode(json, DqIncidentMonitorService.DqIncidentAcknowledgement.class);
        redisTemplate.opsForValue().set(ACKNOWLEDGEMENT_KEY, json, ttlMs, TimeUnit.MILLISECONDS);
    }

    private static String toJson(Map<String, Object> payload) {
        try {
            return OBJECT_MAPPER.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize DQ incident current state", ex);
        }
    }
}
