package com.crypto.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class KpiEventServiceTest {

    private static KpiEventService newService(JdbcTemplate clickHouseJdbcTemplate, SimpleMeterRegistry meterRegistry) {
        return new KpiEventService(clickHouseJdbcTemplate, new ObjectMapper(), meterRegistry);
    }

    @Test
    void recordEventShouldInsertSerializedExtraWithoutThrowingToCaller() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("evidenceRefCount", 2);
        extra.put("provenanceWarningCount", 1);
        extra.put("hasProvenanceWarning", true);

        service.recordEvent(
                "alert_brief_generated",
                "alert-brief-1",
                "BTC-USDT",
                null,
                1_787_000_000_000L,
                extra
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(),
                eq("alert_brief_generated"),
                eq("alert-brief-1"),
                eq("BTC-USDT"),
                eq(null),
                eq(1_787_000_000_000L),
                eq("{\"evidenceRefCount\":2,\"provenanceWarningCount\":1,\"hasProvenanceWarning\":true}"), eq("SERVER")
        );
    }

    @Test
    void recordClientEventShouldTrimEventTypeBeforeInsert() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());

        service.recordClientEvent(
                "  agent_chat_response  ",
                "agent:session-1:message-1",
                "BTC-USDT",
                120L,
                1_787_000_000_000L,
                "{\"grounded\":true}"
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(),
                eq("agent_chat_response"),
                eq("agent:session-1:message-1"),
                eq("BTC-USDT"),
                eq(120L),
                eq(1_787_000_000_000L),
                eq("{\"grounded\":true,\"source\":\"CLIENT_INTERACTION\"}"), eq("CLIENT")
        );
    }

    @Test
    void recordClientEventShouldRemoveServerResultFields() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());

        service.recordClientEvent(
                "paper_trading_signal", "alert-1", "BTC-USDT", 100L, 1_787_000_000_010L,
                "{\"resultTotalReturnPct\":99,\"signal\":\"BUY\",\"view\":\"opened\"}"
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(), eq("paper_trading_signal"), eq("alert-1"), eq("BTC-USDT"),
                eq(100L), eq(1_787_000_000_010L),
                eq("{\"view\":\"opened\",\"source\":\"CLIENT_INTERACTION\"}"), eq("CLIENT"));
    }

    @Test
    void clientOriginSurvivesExtraJsonSizeFallback() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        KpiEventService service = newService(clickHouseJdbcTemplate, meters);
        String extra = "{\"view\":\"" + "x".repeat(16_360) + "\"}";

        service.recordClientEvent("alert_view", "alert-1", "BTC-USDT", null, null, extra);

        verify(clickHouseJdbcTemplate).update(
                anyString(), eq("alert_view"), eq("alert-1"), eq("BTC-USDT"), eq(null), eq(null),
                eq("{\"source\":\"CLIENT_INTERACTION\"}"), eq("CLIENT"));
        assertEquals(1.0, meters.counter("kpi.event.extra_json.normalized", "reason", "invalid_or_non_object").count());
    }

    @Test
    void recordEventShouldPersistEmptyJsonObjectWhenExtraIsNull() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());

        service.recordEvent(
                "agent_chat_response",
                "agent:session-1:message-2",
                "ETH-USDT",
                85L,
                1_787_000_000_001L,
                null
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(),
                eq("agent_chat_response"),
                eq("agent:session-1:message-2"),
                eq("ETH-USDT"),
                eq(85L),
                eq(1_787_000_000_001L),
                eq("{}"), eq("SERVER")
        );
    }

    @Test
    void recordClientEventShouldPersistEmptyJsonObjectWhenExtraJsonIsMissing() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());

        service.recordClientEvent(
                "alert_view_duration",
                "alert-1",
                "BTC-USDT",
                1500L,
                1_787_000_000_002L,
                null
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(),
                eq("alert_view_duration"),
                eq("alert-1"),
                eq("BTC-USDT"),
                eq(1500L),
                eq(1_787_000_000_002L),
                eq("{\"source\":\"CLIENT_INTERACTION\"}"), eq("CLIENT")
        );
    }

    @Test
    void recordClientEventShouldPersistEmptyJsonObjectWhenExtraJsonIsInvalid() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());

        service.recordClientEvent(
                "agent_chat_response",
                "agent:session-2:message-1",
                "BTC-USDT",
                95L,
                1_787_000_000_003L,
                "{grounded:true"
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(),
                eq("agent_chat_response"),
                eq("agent:session-2:message-1"),
                eq("BTC-USDT"),
                eq(95L),
                eq(1_787_000_000_003L),
                eq("{\"source\":\"CLIENT_INTERACTION\"}"), eq("CLIENT")
        );
    }

    @Test
    void recordClientEventShouldPersistEmptyJsonObjectWhenExtraJsonIsNotObject() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());

        service.recordClientEvent(
                "paper_trading_signal",
                "paper:account-1:BTC-USDT:1m",
                "BTC-USDT",
                null,
                1_787_000_000_004L,
                "[{\"signal\":\"BUY\"}]"
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(),
                eq("paper_trading_signal"),
                eq("paper:account-1:BTC-USDT:1m"),
                eq("BTC-USDT"),
                eq(null),
                eq(1_787_000_000_004L),
                eq("{\"source\":\"CLIENT_INTERACTION\"}"), eq("CLIENT")
        );
    }

    @Test
    void recordClientEventShouldCountInvalidExtraJsonWithoutRecordingPayload() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        KpiEventService service = newService(clickHouseJdbcTemplate, meterRegistry);

        service.recordClientEvent(
                "agent_chat_response",
                "agent:session-3:message-1",
                "BTC-USDT",
                100L,
                1_787_000_000_005L,
                "{grounded:true"
        );
        service.recordClientEvent(
                "paper_trading_signal",
                "paper:account-2:BTC-USDT:1m",
                "BTC-USDT",
                100L,
                1_787_000_000_006L,
                "[{\"signal\":\"BUY\"}]"
        );
        service.recordClientEvent(
                "alert_action",
                "alert-valid",
                "BTC-USDT",
                100L,
                1_787_000_000_007L,
                "{\"decisionTraceId\":\"alert:alert-valid\"}"
        );

        double downgradedCount = meterRegistry.counter(
                "kpi.event.extra_json.normalized",
                "reason", "invalid_or_non_object"
        ).count();
        assertEquals(2.0d, downgradedCount);
    }

    @Test
    void recordEventShouldPersistEmptyJsonObjectWhenExtraSerializationFails() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        KpiEventService service = newService(clickHouseJdbcTemplate, meterRegistry);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("self", extra);

        service.recordEvent(
                "alert_brief_generated",
                "alert-serialization-failed",
                "BTC-USDT",
                70L,
                1_787_000_000_008L,
                extra
        );

        verify(clickHouseJdbcTemplate).update(
                anyString(),
                eq("alert_brief_generated"),
                eq("alert-serialization-failed"),
                eq("BTC-USDT"),
                eq(70L),
                eq(1_787_000_000_008L),
                eq("{}"), eq("SERVER")
        );
        double downgradedCount = meterRegistry.counter(
                "kpi.event.extra_json.normalized",
                "reason", "serialization_failed"
        ).count();
        assertEquals(1.0d, downgradedCount);
    }

    @Test
    void recordClientEventShouldNotLogWriteFailurePayloadInDebugMessage() {
        JdbcTemplate clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        KpiEventService service = newService(clickHouseJdbcTemplate, new SimpleMeterRegistry());
        doThrow(new RuntimeException("clickhouse failed for payload must-not-log"))
                .when(clickHouseJdbcTemplate).update(
                        anyString(),
                        eq("agent_chat_response"),
                        eq("agent:session-4:message-1"),
                        eq("BTC-USDT"),
                        eq(100L),
                        eq(1_787_000_000_009L),
                        eq("{\"secretPayload\":\"must-not-log\",\"source\":\"CLIENT_INTERACTION\"}"), eq("CLIENT")
                );

        Logger logger = (Logger) LoggerFactory.getLogger(KpiEventService.class);
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);

        try {
            service.recordClientEvent(
                    "agent_chat_response",
                    "agent:session-4:message-1",
                    "BTC-USDT",
                    100L,
                    1_787_000_000_009L,
                    "{\"secretPayload\":\"must-not-log\"}"
            );

            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            String logText = logs.toString();
            assertFalse(logText.contains("must-not-log"));
            assertTrue(logText.contains("RuntimeException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(previousLevel);
        }
    }
}
