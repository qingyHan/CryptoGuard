package com.crypto.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DqIncidentSupplementalAuditSubmitterTest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void expiredAuditContextOnlySuppliesADeletedRecordNotAnExplicitRelease(boolean recordPresent) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        var lists = listOperations();
        when(redis.opsForList()).thenReturn(lists);
        var submitter = new DqIncidentSupplementalAuditSubmitter(new DqIncidentAuditHistoryStore(redis));
        long now = System.currentTimeMillis();
        var previous = manualOverride(true, now - 60_000L, now - 1L);
        var absentOrReleased = DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("released-or-absent");
        var result = submitter.submitManualOverrideExpiryAuditIfNeeded("audit", 50, previous, absentOrReleased, recordPresent);
        if (recordPresent) {
            assertFalse(result.required());
            verify(lists, never()).leftPush(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
        } else {
            assertTrue(result.required());
            assertTrue(result.persisted());
            verify(lists).leftPush(eq("audit"), org.mockito.ArgumentMatchers.argThat(jsonMatches(payload ->
                    "MANUAL_EXPIRED".equals(payload.get("changeType")) && Boolean.FALSE.equals(payload.get("active"))
                            && "ops-amy".equals(payload.get("operator")) && "INC-42".equals(payload.get("ticketId")))));
        }
        assertFalse(submitter.submitManualOverrideExpiryAuditIfNeeded("audit", 50,
                manualOverride(true, now, now + 60_000L), absentOrReleased, false).required());
    }

    @Test
    void lifecycleAuditShouldPersistOnlyWhenLifecycleEvidenceChanges() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ListOperations<String, String> listOperations = listOperations();
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        DqIncidentSupplementalAuditSubmitter submitter = new DqIncidentSupplementalAuditSubmitter(
                new DqIncidentAuditHistoryStore(redisTemplate));
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqIncidentSnapshot previous = incidentSnapshot(
                "ALERT",
                "OPEN",
                "phase=OPEN,status=ALERT,source degraded,ack-pending",
                true,
                now);
        DqIncidentMonitorService.DqIncidentSnapshot current = incidentSnapshot(
                "ALERT",
                "MITIGATING",
                "phase=MITIGATING,status=ALERT,source degraded,acknowledged",
                false,
                now + 1_000L);

        DqAuditResult result = submitter.submitLifecycleAuditIfNeeded(
                "monitor:dq:incident:lifecycle:audit",
                50,
                previous,
                current,
                "INCIDENT_ACKNOWLEDGED");

        assertTrue(result.required());
        assertTrue(result.persisted());
        verify(listOperations).leftPush(eq("monitor:dq:incident:lifecycle:audit"), org.mockito.ArgumentMatchers.argThat(jsonMatches(payload ->
                "INCIDENT_ACKNOWLEDGED".equals(payload.get("triggerType"))
                        && "OPEN".equals(payload.get("previousLifecycleStatus"))
                        && "MITIGATING".equals(payload.get("lifecycleStatus"))
                        && Boolean.TRUE.equals(payload.get("previousOperatorActionRequired"))
                        && Boolean.FALSE.equals(payload.get("operatorActionRequired")))));
        verify(listOperations).trim("monitor:dq:incident:lifecycle:audit", 0, 49);
        verify(redisTemplate).expire("monitor:dq:incident:lifecycle:audit", 7, TimeUnit.DAYS);
    }

    @Test
    void lifecycleAuditShouldSkipWhenLifecycleEvidenceDoesNotChange() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ListOperations<String, String> listOperations = listOperations();
        DqIncidentSupplementalAuditSubmitter submitter = new DqIncidentSupplementalAuditSubmitter(
                new DqIncidentAuditHistoryStore(redisTemplate));
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqIncidentSnapshot previous = incidentSnapshot(
                "ALERT",
                "MITIGATING",
                "phase=MITIGATING,status=ALERT,source degraded,acknowledged",
                false,
                now);
        DqIncidentMonitorService.DqIncidentSnapshot current = incidentSnapshot(
                "ALERT",
                "MITIGATING",
                "phase=MITIGATING,status=ALERT,source degraded,acknowledged",
                false,
                now + 1_000L);

        DqAuditResult result = submitter.submitLifecycleAuditIfNeeded(
                "monitor:dq:incident:lifecycle:audit",
                50,
                previous,
                current,
                "SCHEDULED_REFRESH");

        assertFalse(result.required());
        assertFalse(result.persisted());
        verify(redisTemplate, never()).opsForList();
        verify(listOperations, never()).leftPush(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void manualOverrideExpiryAuditShouldPersistOnlyWhenPreviousOverrideWasActive() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ListOperations<String, String> listOperations = listOperations();
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        DqIncidentSupplementalAuditSubmitter submitter = new DqIncidentSupplementalAuditSubmitter(
                new DqIncidentAuditHistoryStore(redisTemplate));
        long now = System.currentTimeMillis();
        DqIncidentMonitorService.DqManualOverrideSnapshot previous = manualOverride(
                true,
                now - 60_000L,
                now - 1L);
        DqIncidentMonitorService.DqManualOverrideSnapshot expired = manualOverride(
                false,
                now - 60_000L,
                now - 1L);

        DqAuditResult result = submitter.submitManualOverrideExpiryAuditIfNeeded(
                "monitor:dq:remediation:manual:audit",
                50,
                previous,
                expired,
                true);

        assertTrue(result.required());
        assertTrue(result.persisted());
        verify(listOperations).leftPush(eq("monitor:dq:remediation:manual:audit"), org.mockito.ArgumentMatchers.argThat(jsonMatches(payload ->
                "MANUAL_EXPIRED".equals(payload.get("changeType"))
                        && Boolean.FALSE.equals(payload.get("active"))
                        && "ops-amy".equals(payload.get("operator"))
                        && "INC-42".equals(payload.get("ticketId"))
                        && "PAUSE_EXCHANGE_AND_REDUCE_LOAD".equals(payload.get("action"))
                        && List.of("BTC-USDT").equals(payload.get("suppressedSymbols")))));
    }

    private static DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot(String status,
            String lifecycleStatus,
            String lifecycleReason,
            boolean operatorActionRequired,
            long updatedAt) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                status,
                true,
                "P2",
                "source degraded",
                15,
                5L,
                20L,
                23L,
                2L,
                1L,
                Instant.ofEpochMilli(updatedAt - 30_000L),
                0.31d,
                0.08d,
                "DEGRADED",
                0.74d,
                0.80d,
                9,
                1,
                10,
                "LOW_DQ_SCORE",
                9L,
                "OKX",
                9L,
                List.of(Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 9L)),
                List.of(Map.of("exchange", "OKX", "rejected_count", 9L)),
                List.of("source degraded"),
                updatedAt,
                lifecycleStatus,
                lifecycleReason,
                updatedAt,
                operatorActionRequired);
    }

    private static DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride(
            boolean active,
            long updatedAt,
            long expireAt) {
        return new DqIncidentMonitorService.DqManualOverrideSnapshot(
                active,
                "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                "EXCHANGE",
                "OKX",
                List.of("BTC-USDT"),
                true,
                true,
                "ops-amy",
                "manual containment",
                "INC-42",
                updatedAt,
                expireAt);
    }

    private static org.mockito.ArgumentMatcher<String> jsonMatches(Predicate<Map<String, Object>> predicate) {
        return rawJson -> {
            try {
                Map<String, Object> payload = OBJECT_MAPPER.readValue(rawJson, MAP_TYPE);
                return predicate.test(payload);
            } catch (Exception ex) {
                return false;
            }
        };
    }

    private static ListOperations<String, String> listOperations() {
        @SuppressWarnings("unchecked")
        ListOperations<String, String> operations = mock(ListOperations.class);
        return operations;
    }
}
