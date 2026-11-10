package com.crypto.cognition.logging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.JoinPoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * DecisionJournalService 单元测试类。
 *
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
    void shouldRecordDecisionWithTheScopeCapturedBeforeAsyncExecution() {
        var principal = new DecisionPrincipal(8L, 10001L);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        var service = new DecisionJournalService(mysqlJdbcTemplate, queued::set);
        String actionType = "SIGNAL_VERDICT";
        String actionDetail = "{\"verdict\":\"ACCEPT\",\"symbol\":\"BTCUSDT\"}";
        String featureSnapshot = "{\"rsi\":65.2,\"volatility\":0.015}";

        service.recordAsync(principal, actionType, actionDetail, featureSnapshot);
        verifyNoInteractions(mysqlJdbcTemplate);
        queued.get().run();

        // Then
        ArgumentCaptor<Object> argCaptor = ArgumentCaptor.forClass(Object.class);
        verify(mysqlJdbcTemplate).update(
                anyString(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture()
        );

        var values = argCaptor.getAllValues();
        assertNotNull(values.get(0)); // generated UUID ID
        assertTrue(((String) values.get(0)).length() > 0);
        assertEquals(principal.tenantId(), values.get(1));
        assertEquals(principal.userId(), values.get(2));
        assertEquals(actionType, values.get(3));
        assertEquals(actionDetail, values.get(4));
        assertEquals(featureSnapshot, values.get(5));
    }

    @Test
    void shouldHandleExceptionGracefully() {
        // Given
        var principal = new DecisionPrincipal(8L, 10002L);
        when(mysqlJdbcTemplate.update(anyString(), any(Object[].class)))
                .thenThrow(new RuntimeException("MySQL database down"));

        // When/Then
        assertDoesNotThrow(() -> decisionJournalService.recordAsync(principal, "CEP_CHANGE", "detail", "snapshot"));

        verify(mysqlJdbcTemplate).update(anyString(), any(Object[].class));
    }

    @Test
    void shouldIgnoreMissingPrincipal() {
        // When
        decisionJournalService.recordAsync(null, "REPLAY_RUN", "detail", "snapshot");

        // Then
        verifyNoInteractions(mysqlJdbcTemplate);
    }

    @Test
    void aspectKeepsAuthenticatedOwnershipWhenTheArgumentContainsAnotherUserId() {
        var principal = new DecisionPrincipal(8L, 42L);
        DecisionPrincipalProvider provider = () -> principal;
        var beans = new StaticListableBeanFactory(Map.of("principalProvider", provider));
        var journal = mock(DecisionJournalService.class);
        var aspect = new DecisionJournalAspect(
                journal, new ObjectMapper(), beans.getBeanProvider(DecisionPrincipalProvider.class));
        var joinPoint = mock(JoinPoint.class);
        var annotation = mock(RecordDecision.class);
        when(joinPoint.getArgs()).thenReturn(new Object[] {new SubmittedDecision(7L)});
        when(annotation.actionType()).thenReturn("SIGNAL_VERDICT");

        aspect.doAfterReturning(joinPoint, annotation, Map.of("saved", true));

        verify(journal).recordAsync(eq(principal), eq("SIGNAL_VERDICT"), contains("\"userId\":7"), anyString());
    }

    public record SubmittedDecision(long userId) {
        public long getUserId() {
            return userId;
        }
    }
}
