package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import org.junit.jupiter.api.function.Executable;
import static org.junit.jupiter.api.Assertions.assertThrows;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseSourceHealthRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void querySourceHealthMetricsShouldUseRequestedLimit() {
        ClickHouseSourceHealthRepository repository = new ClickHouseSourceHealthRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("status", "healthy"));
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_source_health_1m"),
                eq(120)))
                .thenReturn(rows);

        List<Map<String, Object>> metrics = repository.querySourceHealthMetrics(120);

        assertEquals(rows, metrics);
        verify(clickHouseJdbcTemplate).queryForList(
                contains("FROM ads_source_health_1m FINAL"),
                eq(120));
    }

    @Test
    void querySourceHealthMetricsShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseSourceHealthRepository repository = new ClickHouseSourceHealthRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() -> repository.querySourceHealthMetrics(120));

        assertEquals("querySourceHealthMetrics", failure.getSqlKey());
    }

    private static RuntimeException sensitiveFailure() {
        return new RuntimeException(
                "SELECT * FROM ads_source_health_1m WHERE token='must-not-log' AND payload='{secret}'"
        );
    }

    private static ClickHouseQueryException captureRepositoryFailure(Executable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseSourceHealthRepository.class);
        Level originalLevel = logger.getLevel();
        logger.setLevel(Level.WARN);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ClickHouseQueryException result = assertThrows(ClickHouseQueryException.class, action);
            assertTrue(result.getCause() instanceof RuntimeException);
            assertFalse(result.getMessage().contains("must-not-log"));
            assertSanitizedFailureLog(appender);
            return result;
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(originalLevel);
        }
    }

    private static void assertSanitizedFailureLog(ListAppender<ILoggingEvent> appender) {
        StringBuilder logs = new StringBuilder();
        for (ILoggingEvent event : appender.list) {
            logs.append(event.getFormattedMessage()).append('\n');
            if (event.getThrowableProxy() != null) {
                logs.append(event.getThrowableProxy().getMessage()).append('\n');
            }
        }
        String logText = logs.toString();
        assertFalse(logText.contains("must-not-log"));
        assertFalse(logText.contains("payload"));
        assertFalse(logText.contains("SELECT *"));
        assertTrue(logText.contains("RuntimeException"));
    }

}
