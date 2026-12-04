package com.crypto.cognition.logging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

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
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper().findAndRegisterModules());
            context.registerBean(DecisionPrincipalProvider.class, () -> () -> new DecisionPrincipal(8L, 1L));
            context.register(FeedbackLogger.class, DecisionJournalService.class, DecisionJournalAspect.class,
                    AspectConfiguration.class);
            context.refresh();

            var logger = context.getBean(FeedbackLogger.class);
            assertTrue(AopUtils.isAopProxy(logger));
            logger.logFeedbackAsync(feedback());

            verify(executor, times(2)).execute(any(Runnable.class));

            reset(executor);
            doThrow(new RejectedExecutionException("full")).when(executor).execute(any(Runnable.class));
            assertThrows(RejectedExecutionException.class, () -> logger.logFeedbackAsync(feedback()));
            verify(executor).execute(any(Runnable.class));
        }
    }

    @Test
    void shouldPersistVerifiedFactsAndComputeDecisionLatency() {
        var event = feedback();
        feedbackLogger.logFeedbackAsync(event);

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
                argCaptor.capture(),
                argCaptor.capture()
        );

        var values = argCaptor.getAllValues();
        assertEquals(event.alertId(), values.get(0));
        assertEquals(event.symbol(), values.get(1));
        assertEquals(event.alertTime(), values.get(2));
        assertEquals(event.readTime(), values.get(3));
        assertEquals(event.decisionTime(), values.get(4));
        assertEquals("ACCEPT", values.get(5));
        assertEquals(15000L, values.get(6));
        assertEquals("Looks solid", values.get(7));
        assertEquals(event.tenantId(), values.get(8));
    }

    @Test
    void shouldHandleExceptionGracefully() {
        when(clickHouseJdbcTemplate.update(anyString(), any(Object[].class)))
                .thenThrow(new RuntimeException("ClickHouse connection error"));

        assertDoesNotThrow(() -> feedbackLogger.logFeedbackAsync(feedback()));

        verify(clickHouseJdbcTemplate).update(anyString(), any(Object[].class));
    }

    private static FeedbackEvent feedback() {
        LocalDateTime trigger = LocalDateTime.of(2026, 5, 21, 12, 0);
        return new FeedbackEvent("alert-123", "BTC_USDT", trigger, trigger.plusSeconds(5),
                trigger.plusSeconds(15), FeedbackEvent.DecisionAction.ACCEPT, "Looks solid", 7L);
    }

    @Configuration
    @EnableAspectJAutoProxy
    static class AspectConfiguration {
    }
}
