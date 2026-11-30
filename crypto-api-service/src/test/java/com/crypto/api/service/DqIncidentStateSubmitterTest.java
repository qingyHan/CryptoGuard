package com.crypto.api.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.api.testsupport.RedisStringCommandStub;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DqIncidentStateSubmitterTest {

    private static final String SENSITIVE_FAILURE =
            "SELECT * FROM dq_state WHERE token='must-not-log' AND payload='{secret}'";

    @Test
    void submitShouldSuppressAuditAndBroadcastWhenCurrentStateFails() {
        StringRedisTemplate redisTemplate = RedisStringCommandStub.create().template();
        ValueOperations<String, String> valueOperations = valueOperations();
        ListOperations<String, String> listOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        doThrow(new IllegalStateException("redis unavailable"))
                .when(valueOperations)
                .set(eq("monitor:dq:incident:current"), anyString(), eq(10L), eq(TimeUnit.MINUTES));
        DqIncidentStateSubmitter submitter = newSubmitter(redisTemplate, webSocketPushService);

        DqStateSubmissionResult result = submitter.submit(request(
                inactivePlan(),
                activePlan(),
                true,
                true));

        assertFalse(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertFalse(result.remediationAuditPersisted());
        assertFalse(result.broadcastResult().dqIncidentBroadcasted());
        assertFalse(result.broadcastResult().systemMessageBroadcasted());
        verify(redisTemplate, never()).opsForList();
        verifyNoInteractions(webSocketPushService);
    }

    @Test
    void submitShouldKeepBroadcastingWhenOnlyRemediationAuditFails() {
        StringRedisTemplate redisTemplate = RedisStringCommandStub.create().template();
        ValueOperations<String, String> valueOperations = valueOperations();
        ListOperations<String, String> listOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        doThrow(new IllegalStateException("redis unavailable"))
                .when(listOperations)
                .leftPush(eq("monitor:dq:remediation:audit"), anyString());
        DqIncidentStateSubmitter submitter = newSubmitter(redisTemplate, webSocketPushService);
        Map<String, Object> realtimePayload = Map.of("type", "DQ_INCIDENT", "triggerType", "SCHEDULED_REFRESH");

        DqStateSubmissionResult result = submitter.submit(new DqStateSubmissionRequest(
                Map.of("status", "ALERT"),
                Map.of("active", true, "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS"),
                Map.of("status", "ALERT"),
                inactivePlan(),
                activePlan(),
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                realtimePayload,
                "SCHEDULED_REFRESH",
                true,
                true,
                50));

        assertTrue(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertFalse(result.remediationAuditPersisted());
        assertTrue(result.broadcastResult().dqIncidentBroadcasted());
        assertTrue(result.broadcastResult().systemMessageBroadcasted());
        verify(webSocketPushService).pushDqIncident(realtimePayload);
        verify(webSocketPushService).broadcastSystemMessage(realtimePayload);
    }

    @Test
    void submitShouldNotLogSensitiveCurrentStateFailurePayload() {
        StringRedisTemplate redisTemplate = RedisStringCommandStub.create().template();
        ValueOperations<String, String> valueOperations = valueOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        doThrow(new IllegalStateException(SENSITIVE_FAILURE))
                .when(valueOperations)
                .set(eq("monitor:dq:incident:current"), anyString(), eq(10L), eq(TimeUnit.MINUTES));
        DqIncidentStateSubmitter submitter = newSubmitter(redisTemplate, webSocketPushService);

        String logs = captureLogs(() -> submitter.submit(request(
                inactivePlan(),
                activePlan(),
                true,
                true)));

        assertFalse(logs.contains("must-not-log"));
        assertFalse(logs.contains("payload='{secret}'"));
        assertFalse(logs.contains("SELECT *"));
        assertTrue(logs.contains("IllegalStateException"));
    }

    @Test
    void submitShouldNotLogSensitiveRealtimePublishFailurePayload() {
        StringRedisTemplate redisTemplate = RedisStringCommandStub.create().template();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations());
        when(redisTemplate.opsForList()).thenReturn(listOperations());
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        doThrow(new IllegalStateException(SENSITIVE_FAILURE))
                .when(webSocketPushService)
                .pushDqIncident(org.mockito.ArgumentMatchers.anyMap());
        DqIncidentStateSubmitter submitter = newSubmitter(redisTemplate, webSocketPushService);

        String logs = captureLogs(() -> submitter.submit(request(
                inactivePlan(),
                inactivePlan(),
                true,
                true)));

        assertFalse(logs.contains("must-not-log"));
        assertFalse(logs.contains("payload='{secret}'"));
        assertFalse(logs.contains("SELECT *"));
        assertTrue(logs.contains("IllegalStateException"));
    }

    private static String captureLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(DqIncidentStateSubmitter.class);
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

    private static DqIncidentStateSubmitter newSubmitter(
            StringRedisTemplate redisTemplate,
            WebSocketPushService webSocketPushService) {
        return new DqIncidentStateSubmitter(
                new DqIncidentCurrentStateStore(redisTemplate),
                new DqIncidentAuditHistoryStore(redisTemplate),
                webSocketPushService);
    }

    private static DqStateSubmissionRequest request(
            DqIncidentMonitorService.DqRemediationPlan previousPlan,
            DqIncidentMonitorService.DqRemediationPlan remediationPlan,
            boolean broadcastIncident,
            boolean broadcastSystemMessage) {
        return new DqStateSubmissionRequest(
                Map.of("status", "ALERT"),
                Map.of("active", true, "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS"),
                Map.of("status", "ALERT"),
                previousPlan,
                remediationPlan,
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"),
                Map.of("type", "DQ_INCIDENT", "triggerType", "MANUAL_OVERRIDE_RELEASED"),
                "MANUAL_OVERRIDE_RELEASED",
                broadcastIncident,
                broadcastSystemMessage,
                50);
    }

    private static DqIncidentMonitorService.DqRemediationPlan inactivePlan() {
        return new DqIncidentMonitorService.DqRemediationPlan(
                false,
                "NONE",
                "NONE",
                "OK",
                "",
                List.of(),
                false,
                false,
                "stable",
                "stable",
                0L,
                "",
                120_000L,
                1_000L,
                121_000L,
                List.of(),
                DqIncidentMonitorService.RemediationOrigin.AUTOMATIC);
    }

    private static DqIncidentMonitorService.DqRemediationPlan activePlan() {
        return new DqIncidentMonitorService.DqRemediationPlan(
                true,
                "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                "SYMBOL",
                "ALERT",
                "BINANCE",
                List.of("BTCUSDT"),
                true,
                false,
                "dqIncident=ALERT",
                "burst",
                30L,
                "PRICE_OUTLIER",
                120_000L,
                2_000L,
                122_000L,
                List.of(),
                DqIncidentMonitorService.RemediationOrigin.AUTOMATIC);
    }

    private static ValueOperations<String, String> valueOperations() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        return operations;
    }

    private static ListOperations<String, String> listOperations() {
        @SuppressWarnings("unchecked")
        ListOperations<String, String> operations = mock(ListOperations.class);
        return operations;
    }
}
