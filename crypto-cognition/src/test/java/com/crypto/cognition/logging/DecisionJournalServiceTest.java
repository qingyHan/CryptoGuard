package com.crypto.cognition.logging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * DecisionJournalService 单元测试类。
 *
 * @author Antigravity
 * @since 1.0.0
 */
class DecisionJournalServiceTest {

    private JdbcTemplate mysqlJdbcTemplate;
    private DecisionJournalService decisionJournalService;

    @BeforeEach
    void setUp() {
        mysqlJdbcTemplate = mock(JdbcTemplate.class);
        decisionJournalService = new DecisionJournalService(mysqlJdbcTemplate);
    }

    @Test
    void shouldRecordDecisionJournalAsynchronously() throws Exception {
        // Given
        Long userId = 10001L;
        String actionType = "SIGNAL_VERDICT";
        String actionDetail = "{\"verdict\":\"ACCEPT\",\"symbol\":\"BTCUSDT\"}";
        String featureSnapshot = "{\"rsi\":65.2,\"volatility\":0.015}";

        // When
        decisionJournalService.recordAsync(userId, actionType, actionDetail, featureSnapshot);

        // Allow async thread to run
        Thread.sleep(300);

        // Then
        ArgumentCaptor<Object> argCaptor = ArgumentCaptor.forClass(Object.class);
        verify(mysqlJdbcTemplate).update(
                anyString(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture()
        );

        var values = argCaptor.getAllValues();
        assertNotNull(values.get(0)); // generated UUID ID
        assertTrue(((String) values.get(0)).length() > 0);
        assertEquals(userId, values.get(1));
        assertEquals(actionType, values.get(2));
        assertEquals(actionDetail, values.get(3));
        assertEquals(featureSnapshot, values.get(4));
    }

    @Test
    void shouldHandleExceptionGracefully() throws Exception {
        // Given
        Long userId = 10002L;
        when(mysqlJdbcTemplate.update(anyString(), any(Object[].class)))
                .thenThrow(new RuntimeException("MySQL database down"));

        // When/Then
        assertDoesNotThrow(() -> decisionJournalService.recordAsync(userId, "CEP_CHANGE", "detail", "snapshot"));

        // Allow async thread to run
        Thread.sleep(300);

        verify(mysqlJdbcTemplate).update(anyString(), any(Object[].class));
    }

    @Test
    void shouldIgnoreNullUserId() throws Exception {
        // When
        decisionJournalService.recordAsync(null, "REPLAY_RUN", "detail", "snapshot");

        // Allow async thread to run
        Thread.sleep(100);

        // Then
        verifyNoInteractions(mysqlJdbcTemplate);
    }
}
