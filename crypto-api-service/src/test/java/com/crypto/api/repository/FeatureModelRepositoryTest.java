package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FeatureModelRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void queryActiveModelSignalsBindsSymbolAndClampsLimit() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("decision_id", "first"), Map.of("decision_id", "revised"));
        when(clickHouseJdbcTemplate.queryForList(anyString(), eq("BTC-USDT"), eq(500))).thenReturn(rows);

        assertEquals(rows, repository.queryActiveModelSignals("BTC-USDT", 1000));

        verify(clickHouseJdbcTemplate).queryForList(anyString(), eq("BTC-USDT"), eq(500));
    }

    @Test
    void queryActiveOutcomesBindsBothScopesAndClampsLimit() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("decision_id", "revised", "outcome", "MISS"));
        when(clickHouseJdbcTemplate.queryForList(anyString(), eq("BTC-USDT"), eq("BTC-USDT"), eq(15), eq(500)))
                .thenReturn(rows);

        assertEquals(rows, repository.queryActiveSignalOutcomeEvaluations("BTC-USDT", 15, 1000));

        verify(clickHouseJdbcTemplate).queryForList(anyString(), eq("BTC-USDT"), eq("BTC-USDT"), eq(15), eq(500));
    }

    @Test
    void queryActiveScorecardsBindsUtcCutoffAndClampsLimit() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("sample_count", 2L, "hit_count", 1L));
        when(clickHouseJdbcTemplate.queryForList(anyString(), eq("BTC-USDT"), eq("BTC-USDT"), anyString(), eq(100)))
                .thenReturn(rows);
        LocalDateTime before = com.crypto.common.utils.DateTimeUtil.nowUtc().minusHours(72).withNano(0);

        assertEquals(rows, repository.queryActiveSignalOutcomeScorecards("BTC-USDT", 72, 1000));

        ArgumentCaptor<String> cutoff = ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).queryForList(anyString(), eq("BTC-USDT"), eq("BTC-USDT"), cutoff.capture(), eq(100));
        LocalDateTime value = LocalDateTime.parse(cutoff.getValue().replace(' ', 'T'));
        assertFalse(value.isBefore(before));
        assertFalse(value.isAfter(com.crypto.common.utils.DateTimeUtil.nowUtc().minusHours(72)));
    }

    @Test
    void queryLatestFeatureSnapshotsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.queryLatestFeatureSnapshots(List.of("BTC-USDT"), "1m")));

        assertEquals("queryLatestFeatureSnapshots", failure.getSqlKey());
    }

    @Test
    void queryFeatureSnapshotsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.queryFeatureSnapshots(List.of("BTC-USDT"), sampleTs(), sampleTs().plusMinutes(5), "1m")));

        assertEquals("queryFeatureSnapshots", failure.getSqlKey());
    }

    @Test
    void featurePublicationLookupShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.isFeaturePublished(sampleFeature())));

        assertEquals("isFeaturePublished", failure.getSqlKey());
    }

    private com.crypto.common.analytics.TechnicalFeatureSnapshot sampleFeature() {
        var start = sampleTs();
        return new com.crypto.common.analytics.TechnicalFeatureSnapshot("BTC-USDT", "1m", start,
                java.math.BigDecimal.TEN, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                com.crypto.common.analytics.TechnicalFeatureSnapshot.Trend.FLAT, "technical-1m",
                start.minusMinutes(119), start.plusMinutes(1), 120, "a".repeat(64),
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, start.plusMinutes(1), start.plusMinutes(1),
                "synthetic-contract", java.util.stream.LongStream.rangeClosed(1,120).boxed().toList());
    }

    @Test
    void existsModelDriftShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.existsModelDrift("BTC-USDT", "model-v1", sampleTs())));

        assertEquals("existsModelDrift", failure.getSqlKey());
    }

    @Test
    void querySignalsForOutcomeEvaluationShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.querySignalsForOutcomeEvaluation(
                        List.of("BTC-USDT"), sampleTs(), sampleTs().plusMinutes(5), 99)));

        assertEquals("querySignalsForOutcomeEvaluation", failure.getSqlKey());
    }

    @Test
    void existsSignalOutcomeShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.existsSignalOutcome("BTC-USDT", "1m", "model-v1", sampleTs(), 15)));

        assertEquals("existsSignalOutcome", failure.getSqlKey());
    }

    @Test
    void queryModelSignalsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.queryModelSignals("BTC-USDT", "model-v1", "1m", 99)));

        assertEquals("queryModelSignals", failure.getSqlKey());
    }

    @Test
    void queryActiveModelSignalsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.queryActiveModelSignals("BTC-USDT", "1m", 99)));

        assertEquals("queryActiveModelSignals", failure.getSqlKey());
    }

    @Test
    void queryModelDriftsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.queryModelDrifts("BTC-USDT", "model-v1", 99)));

        assertEquals("queryModelDrifts", failure.getSqlKey());
    }

    @Test
    void querySignalOutcomeEvaluationsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.querySignalOutcomeEvaluations("BTC-USDT", "model-v1", 15, 99)));

        assertEquals("querySignalOutcomeEvaluations", failure.getSqlKey());
    }

    @Test
    void queryActiveSignalOutcomeEvaluationsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.queryActiveSignalOutcomeEvaluations("BTC-USDT", 15, 99)));

        assertEquals("queryActiveSignalOutcomeEvaluations", failure.getSqlKey());
    }

    @Test
    void querySignalOutcomeScorecardsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.querySignalOutcomeScorecards("BTC-USDT", "model-v1", 72, 99)));

        assertEquals("querySignalOutcomeScorecards", failure.getSqlKey());
    }

    @Test
    void queryActiveSignalOutcomeScorecardsShouldPropagateFailureWithoutLoggingPayload() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryLogs(() ->
                assertThrows(ClickHouseQueryException.class, () ->
                        repository.queryActiveSignalOutcomeScorecards("BTC-USDT", 72, 99)));

        assertEquals("queryActiveSignalOutcomeScorecards", failure.getSqlKey());
    }

    private static LocalDateTime sampleTs() {
        return LocalDateTime.of(2026, 4, 21, 10, 15);
    }

    private static RuntimeException sensitiveFailure() {
        return new RuntimeException(
                "SELECT * FROM ads_model_signal_1m WHERE token='must-not-log' AND payload='{secret}'"
        );
    }

    private static <T> T captureRepositoryLogs(SupplierWithResult<T> action) {
        Logger logger = (Logger) LoggerFactory.getLogger(FeatureModelRepository.class);
        Level originalLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            T result = action.get();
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

    @FunctionalInterface
    private interface SupplierWithResult<T> {
        T get();
    }
}
