package com.crypto.api.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DqIncidentAuditHistoryStoreTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String SENSITIVE_FAILURE =
            "SELECT * FROM dq_audit WHERE token='must-not-log' AND payload='{secret}'";

    @Test
    void readShouldClampLimitAndParseJsonStringRows() {
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ListOperations<String, String> listOperations = listOperations();
        when(stringRedisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.range("monitor:dq:remediation:audit", 0, 2)).thenReturn(List.of(
                "{\"42\":\"numeric-key\",\"action\":\"SUPPRESS_SYMBOLS\"}",
                "ignored-row",
                "{}"));

        DqIncidentAuditHistoryStore store = new DqIncidentAuditHistoryStore(stringRedisTemplate);

        List<Map<String, Object>> rows = store.read("monitor:dq:remediation:audit", 10, 3, "remediation");

        assertEquals(1, rows.size());
        assertEquals("numeric-key", rows.get(0).get("42"));
        assertEquals("SUPPRESS_SYMBOLS", rows.get(0).get("action"));
        verify(listOperations).range("monitor:dq:remediation:audit", 0, 2);
    }

    @Test
    void readShouldReturnEmptyWhenRedisReadFails() {
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ListOperations<String, String> listOperations = listOperations();
        when(stringRedisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.range("monitor:dq:incident:lifecycle:audit", 0, 4))
                .thenThrow(new IllegalStateException("redis unavailable"));

        DqIncidentAuditHistoryStore store = new DqIncidentAuditHistoryStore(stringRedisTemplate);

        assertEquals(List.of(), store.read("monitor:dq:incident:lifecycle:audit", 5, 50, "incident lifecycle"));
    }

    @Test
    void appendShouldPushJsonStringTrimAndExpireAuditList() throws Exception {
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ListOperations<String, String> listOperations = listOperations();
        Map<String, Object> payload = Map.of("changeType", "UPDATED", "active", true);
        when(stringRedisTemplate.opsForList()).thenReturn(listOperations);

        DqIncidentAuditHistoryStore store = new DqIncidentAuditHistoryStore(stringRedisTemplate);

        store.append("monitor:dq:remediation:audit", payload, 50, "remediation");

        org.mockito.ArgumentCaptor<String> valueCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(listOperations).leftPush(eq("monitor:dq:remediation:audit"), valueCaptor.capture());
        Map<String, Object> written = OBJECT_MAPPER.readValue(valueCaptor.getValue(), new TypeReference<>() {});
        assertEquals("UPDATED", written.get("changeType"));
        assertEquals(true, written.get("active"));
        verify(listOperations).trim("monitor:dq:remediation:audit", 0, 49);
        verify(stringRedisTemplate).expire("monitor:dq:remediation:audit", 7, TimeUnit.DAYS);
    }

    @Test
    void appendShouldSwallowRedisWriteFailure() {
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ListOperations<String, String> listOperations = listOperations();
        Map<String, Object> payload = Map.of("changeType", "UPDATED");
        when(stringRedisTemplate.opsForList()).thenReturn(listOperations);
        doThrow(new IllegalStateException("redis unavailable"))
                .when(listOperations)
                .leftPush(eq("monitor:dq:remediation:audit"), org.mockito.ArgumentMatchers.anyString());

        DqIncidentAuditHistoryStore store = new DqIncidentAuditHistoryStore(stringRedisTemplate);

        store.append("monitor:dq:remediation:audit", payload, 50, "remediation");
    }

    @Test
    void readAndAppendShouldNotLogSensitiveRedisFailurePayload() {
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ListOperations<String, String> listOperations = listOperations();
        when(stringRedisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.range("monitor:dq:incident:lifecycle:audit", 0, 4))
                .thenThrow(new IllegalStateException(SENSITIVE_FAILURE));
        doThrow(new IllegalStateException(SENSITIVE_FAILURE))
                .when(listOperations)
                .leftPush(eq("monitor:dq:remediation:audit"), org.mockito.ArgumentMatchers.anyString());
        DqIncidentAuditHistoryStore store = new DqIncidentAuditHistoryStore(stringRedisTemplate);

        String logs = captureLogs(() -> {
            store.read("monitor:dq:incident:lifecycle:audit", 5, 50, "incident lifecycle");
            store.append("monitor:dq:remediation:audit", Map.of("changeType", "UPDATED"), 50, "remediation");
        });

        assertFalse(logs.contains("must-not-log"));
        assertFalse(logs.contains("payload"));
        assertTrue(logs.contains("IllegalStateException"));
    }

    private static String captureLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(DqIncidentAuditHistoryStore.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            return logs.toString();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private StringRedisTemplate stringRedisTemplate() {
        return mock(StringRedisTemplate.class);
    }

    @SuppressWarnings("unchecked")
    private ListOperations<String, String> listOperations() {
        return mock(ListOperations.class);
    }
}
