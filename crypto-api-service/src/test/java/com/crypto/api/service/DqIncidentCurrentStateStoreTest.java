package com.crypto.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Map;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DqIncidentCurrentStateStoreTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void persistSnapshotShouldWriteCurrentIncidentAsJsonStringWithTenMinuteTtl() throws Exception {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        Map<String, Object> snapshot = Map.of("status", "ALERT", "severity", "HIGH");
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        store.persistSnapshot(snapshot);

        Map<String, Object> payload = captureJsonWrite(valueOperations, "monitor:dq:incident:current", 10, TimeUnit.MINUTES);
        assertEquals("ALERT", payload.get("status"));
        assertEquals("HIGH", payload.get("severity"));
    }

    @Test
    void persistSnapshotShouldSerializeInstantValues() {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        Instant latestQuarantinedAt = Instant.parse("2026-08-26T10:00:00Z");
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        new DqIncidentCurrentStateStore(redisTemplate)
                .persistSnapshot(Map.of("latestQuarantinedAt", latestQuarantinedAt));

        org.mockito.ArgumentCaptor<String> valueCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq("monitor:dq:incident:current"), valueCaptor.capture(), eq(10L), eq(TimeUnit.MINUTES));
        assertTrue(valueCaptor.getValue().contains("latestQuarantinedAt"));
    }

    @Test
    void persistRemediationShouldWriteCurrentPlanAsJsonStringWithPlanTtl() throws Exception {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        Map<String, Object> remediation = Map.of("action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS");
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        store.persistRemediation(remediation, 120_000L);

        Map<String, Object> payload = captureJsonWrite(
                valueOperations,
                "control:collector:dq:remediation:current",
                120_000L,
                TimeUnit.MILLISECONDS);
        assertEquals("REDUCE_LOAD_AND_SUPPRESS_SYMBOLS", payload.get("action"));
    }

    @Test
    void persistGapReportShouldWriteCurrentGapReportAsJsonStringWithTenMinuteTtl() throws Exception {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        Map<String, Object> gapReport = Map.of("status", "WATCH", "replayRecommended", true);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        store.persistGapReport(gapReport);

        Map<String, Object> payload = captureJsonWrite(valueOperations, "monitor:dq:gap-report:current", 10, TimeUnit.MINUTES);
        assertEquals("WATCH", payload.get("status"));
        assertEquals(true, payload.get("replayRecommended"));
    }

    @Test
    void readManualOverrideShouldReadJsonStringKeys() {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("control:collector:dq:remediation:manual"))
                .thenReturn("{\"42\":\"numeric-key\",\"active\":true}");

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        Map<String, Object> payload = store.readManualOverride();

        assertEquals("numeric-key", payload.get("42"));
        assertEquals(true, payload.get("active"));
    }

    @Test
    void readManualOverrideShouldParseJsonStringPayload() {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("control:collector:dq:remediation:manual"))
                .thenReturn("{\"active\":true,\"operator\":\"ops\",\"expireAt\":1780000000000}");

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        Map<String, Object> payload = store.readManualOverride();

        assertEquals(true, payload.get("active"));
        assertEquals("ops", payload.get("operator"));
        assertEquals(1780000000000L, ((Number) payload.get("expireAt")).longValue());
    }

    @Test
    void persistManualOverrideShouldWriteCurrentOverrideAsJsonStringWithProvidedTtl() throws Exception {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        Map<String, Object> override = Map.of("active", true, "operator", "ops");
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        store.persistManualOverride(override, 300_000L);

        Map<String, Object> payload = captureJsonWrite(
                valueOperations,
                "control:collector:dq:remediation:manual",
                300_000L,
                TimeUnit.MILLISECONDS);
        assertEquals(true, payload.get("active"));
        assertEquals("ops", payload.get("operator"));
    }

    @Test
    void readAcknowledgementShouldReadJsonStringKeys() {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:dq:incident:ack:current"))
                .thenReturn("{\"7\":\"numeric-key\",\"operator\":\"dq-operator\"}");

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        Map<String, Object> payload = store.readAcknowledgement();

        assertEquals("numeric-key", payload.get("7"));
        assertEquals("dq-operator", payload.get("operator"));
    }

    @Test
    void readAcknowledgementShouldParseJsonStringPayload() {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:dq:incident:ack:current"))
                .thenReturn("{\"active\":true,\"operator\":\"dq-operator\",\"expireAt\":1780000000000}");

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        Map<String, Object> payload = store.readAcknowledgement();

        assertEquals(true, payload.get("active"));
        assertEquals("dq-operator", payload.get("operator"));
        assertEquals(1780000000000L, ((Number) payload.get("expireAt")).longValue());
    }

    @Test
    void persistAcknowledgementShouldWriteCurrentAckAsJsonStringWithProvidedTtl() throws Exception {
        StringRedisTemplate redisTemplate = stringRedisTemplate();
        ValueOperations<String, String> valueOperations = valueOperations();
        Map<String, Object> acknowledgement = Map.of("active", true, "operator", "dq-operator");
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        DqIncidentCurrentStateStore store = new DqIncidentCurrentStateStore(redisTemplate);

        store.persistAcknowledgement(acknowledgement, 600_000L);

        Map<String, Object> payload = captureJsonWrite(
                valueOperations,
                "monitor:dq:incident:ack:current",
                600_000L,
                TimeUnit.MILLISECONDS);
        assertEquals(true, payload.get("active"));
        assertEquals("dq-operator", payload.get("operator"));
    }

    private Map<String, Object> captureJsonWrite(
            ValueOperations<String, String> valueOperations,
            String key,
            long ttl,
            TimeUnit unit) throws Exception {
        org.mockito.ArgumentCaptor<String> valueCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(key), valueCaptor.capture(), eq(ttl), eq(unit));
        return OBJECT_MAPPER.readValue(valueCaptor.getValue(), new TypeReference<>() {});
    }

    private StringRedisTemplate stringRedisTemplate() {
        return mock(StringRedisTemplate.class);
    }

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> valueOperations() {
        return mock(ValueOperations.class);
    }
}
