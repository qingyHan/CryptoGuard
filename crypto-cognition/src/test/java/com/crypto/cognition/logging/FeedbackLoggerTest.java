package com.crypto.cognition.logging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * FeedbackLogger 单元测试类。
 */
class FeedbackLoggerTest {

    private JdbcTemplate clickHouseJdbcTemplate;
    private FeedbackLogger feedbackLogger;

    @BeforeEach
    void setUp() {
        clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        feedbackLogger = new FeedbackLogger(clickHouseJdbcTemplate);
    }

    @Test
    void shouldWireProductionConstructorsWithTheManagedExecutor() {
        // 必须通过 Spring 创建，避免直接调用测试构造器掩盖生产装配失败。
        Executor executor = mock(Executor.class);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean("clickHouseJdbcTemplate", JdbcTemplate.class, () -> clickHouseJdbcTemplate);
            context.registerBean("mysqlJdbcTemplate", JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.registerBean("cognitionAsyncExecutor", Executor.class, () -> executor);
            context.register(FeedbackLogger.class, DecisionJournalService.class);
            context.refresh();

            context.getBean(FeedbackLogger.class).logFeedbackAsync(
                    FeedbackRequest.builder().alertId("wiring-check").build());
            context.getBean(DecisionJournalService.class)
                    .recordAsync(new DecisionPrincipal(8L, 1L), "SIGNAL_VERDICT", "{}", "{}");

            verify(executor, times(2)).execute(any(Runnable.class));
        }
    }

    @Test
    void shouldLogFeedbackAsynchronously() throws Exception {
        // Given
        LocalDateTime alertTime = LocalDateTime.of(2026, 5, 21, 12, 0, 0);
        LocalDateTime readTime = LocalDateTime.of(2026, 5, 21, 12, 0, 5);
        LocalDateTime decisionTime = LocalDateTime.of(2026, 5, 21, 12, 0, 15); // 15秒延迟 = 15000毫秒

        FeedbackRequest request = FeedbackRequest.builder()
                .alertId("alert-123")
                .symbol("BTC_USDT")
                .alertTime(alertTime)
                .readTime(readTime)
                .decisionTime(decisionTime)
                .decisionAction("ACCEPT")
                .userFeedback("Looks solid")
                .build();

        // When
        feedbackLogger.logFeedbackAsync(request);

        // Allow async thread to run
        Thread.sleep(300);

        // Then
        ArgumentCaptor<Object> argCaptor = ArgumentCaptor.forClass(Object.class);
        verify(clickHouseJdbcTemplate).update(
                anyString(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture()
        );

        var values = argCaptor.getAllValues();
        assertEquals("alert-123", values.get(0));
        assertEquals("BTC_USDT", values.get(1));
        assertEquals(alertTime, values.get(2));
        assertEquals(readTime, values.get(3));
        assertEquals(decisionTime, values.get(4));
        assertEquals("ACCEPT", values.get(5));
        assertEquals(15000L, values.get(6));
        assertEquals("Looks solid", values.get(7));
    }

    @Test
    void shouldHandleExceptionGracefully() throws Exception {
        // Given
        FeedbackRequest request = FeedbackRequest.builder()
                .alertId("alert-555")
                .build();

        when(clickHouseJdbcTemplate.update(anyString(), any(Object[].class)))
                .thenThrow(new RuntimeException("ClickHouse connection error"));

        // When/Then
        // should not throw exception in calling thread since it is async
        assertDoesNotThrow(() -> feedbackLogger.logFeedbackAsync(request));

        // Allow async thread to run
        Thread.sleep(300);

        verify(clickHouseJdbcTemplate).update(anyString(), any(Object[].class));
    }
}
