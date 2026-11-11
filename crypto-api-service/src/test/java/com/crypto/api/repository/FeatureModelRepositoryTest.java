package com.crypto.api.repository;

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
    void queryActiveModelSignalsShouldCollapseReplacingMergeTreeVersions() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), eq("BTC-USDT"), eq(10)))
                .thenReturn(List.of());

        repository.queryActiveModelSignals("BTC-USDT", 10);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).queryForList(sqlCaptor.capture(), eq("BTC-USDT"), eq(10));
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("argMax(model_name, updated_at)"));
        assertTrue(sql.contains("argMax(signal, updated_at)"));
        assertTrue(sql.contains("GROUP BY std_symbol, timeframe, ts"));
    }

    @Test
    void queryLatestActiveModelSignalShouldReadLatestBucketVersion() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        LocalDateTime ts = LocalDateTime.of(2026, 4, 21, 10, 15);
        when(clickHouseJdbcTemplate.queryForList(anyString(), eq("BTC-USDT"), eq("1m"), eq("2026-04-21 10:15:00")))
                .thenReturn(List.of(Map.of("model_name", "dl-v1", "gate_status", "CANARY_PROMOTED")));

        Map<String, Object> row = repository.queryLatestActiveModelSignal("BTC-USDT", ts);

        assertEquals("dl-v1", row.get("model_name"));
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).queryForList(
                sqlCaptor.capture(), eq("BTC-USDT"), eq("1m"), eq("2026-04-21 10:15:00"));
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("argMax(model_name, updated_at)"));
        assertTrue(sql.contains("max(updated_at) AS latest_updated_at"));
        assertTrue(sql.contains("GROUP BY std_symbol, timeframe, ts"));
    }

    @Test
    void queryActiveSignalOutcomeEvaluationsShouldJoinLatestActiveSignalPath() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), eq("BTC-USDT"), eq("BTC-USDT"), eq(15), eq(20)))
                .thenReturn(List.of());

        repository.queryActiveSignalOutcomeEvaluations("BTC-USDT", 15, 20);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).queryForList(
                sqlCaptor.capture(), eq("BTC-USDT"), eq("BTC-USDT"), eq(15), eq(20));
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("FROM ads_signal_outcome_eval_1m AS o FINAL"));
        assertTrue(sql.contains("INNER JOIN (SELECT std_symbol, timeframe, ts"));
        assertTrue(sql.contains("FROM ads_model_signal_active_1m WHERE std_symbol = ?"));
        assertTrue(sql.contains("argMax(model_name, updated_at) AS model_name"));
        assertTrue(sql.contains("o.timeframe = a.timeframe"));
        assertTrue(sql.contains("o.signal_ts = a.ts"));
        assertTrue(sql.contains("o.model_name = a.model_name"));
        assertTrue(sql.contains("a.gate_status"));
        assertTrue(sql.contains("1 AS active_path"));
    }

    @Test
    void queryActiveSignalOutcomeScorecardsShouldAggregateOnlyActivePath() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), eq("BTC-USDT"), eq("BTC-USDT"), anyString(), eq(12)))
                .thenReturn(List.of());

        repository.queryActiveSignalOutcomeScorecards("BTC-USDT", 72, 12);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).queryForList(
                sqlCaptor.capture(), eq("BTC-USDT"), eq("BTC-USDT"), anyString(), eq(12));
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("FROM ads_signal_outcome_eval_1m AS o FINAL"));
        assertTrue(sql.contains("INNER JOIN (SELECT std_symbol, timeframe, ts"));
        assertTrue(sql.contains("FROM ads_model_signal_active_1m WHERE std_symbol = ?"));
        assertTrue(sql.contains("countIf(o.outcome = 'HIT') AS hit_count"));
        assertTrue(sql.contains("argMax(a.gate_status, a.latest_updated_at) AS gate_status"));
        assertTrue(sql.contains("o.signal_ts >= toDateTime(?)"));
        assertTrue(sql.contains("o.timeframe = a.timeframe"));
        assertTrue(sql.contains("GROUP BY o.std_symbol, o.timeframe, o.model_name, o.model_version, o.feature_version, o.horizon_minutes"));
        assertTrue(sql.contains("1 AS active_path"));
    }

    @Test
    void queryLatestFeatureSnapshotsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> snapshots = captureRepositoryLogs(() ->
                repository.queryLatestFeatureSnapshots(List.of("BTC-USDT"), "1m"));

        assertEquals(List.of(), snapshots);
    }

    @Test
    void queryFeatureSnapshotsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> snapshots = captureRepositoryLogs(() ->
                repository.queryFeatureSnapshots(List.of("BTC-USDT"), sampleTs(), sampleTs().plusMinutes(5), "1m"));

        assertEquals(List.of(), snapshots);
    }

    @Test
    void existsFeatureSnapshotShouldNotLogFailurePayloadWhenReturningFalse() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(sensitiveFailure());

        Boolean exists = captureRepositoryLogs(() ->
                repository.existsFeatureSnapshot("BTC-USDT", "1m", sampleTs()));

        assertFalse(exists);
    }

    @Test
    void existsModelSignalShouldNotLogFailurePayloadWhenReturningFalse() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(sensitiveFailure());

        Boolean exists = captureRepositoryLogs(() ->
                repository.existsModelSignal("BTC-USDT", "1m", "model-v1", sampleTs()));

        assertFalse(exists);
    }

    @Test
    void queryLatestActiveModelSignalShouldNotLogFailurePayloadWhenReturningEmptyMap() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        Map<String, Object> row = captureRepositoryLogs(() ->
                repository.queryLatestActiveModelSignal("BTC-USDT", "1m", sampleTs()));

        assertEquals(Map.of(), row);
    }

    @Test
    void existsModelDriftShouldNotLogFailurePayloadWhenReturningFalse() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(sensitiveFailure());

        Boolean exists = captureRepositoryLogs(() ->
                repository.existsModelDrift("BTC-USDT", "model-v1", sampleTs()));

        assertFalse(exists);
    }

    @Test
    void querySignalsForOutcomeEvaluationShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> signals = captureRepositoryLogs(() ->
                repository.querySignalsForOutcomeEvaluation(
                        List.of("BTC-USDT"), sampleTs(), sampleTs().plusMinutes(5), 99));

        assertEquals(List.of(), signals);
    }

    @Test
    void existsSignalOutcomeShouldNotLogFailurePayloadWhenReturningFalse() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(sensitiveFailure());

        Boolean exists = captureRepositoryLogs(() ->
                repository.existsSignalOutcome("BTC-USDT", "1m", "model-v1", sampleTs(), 15));

        assertFalse(exists);
    }

    @Test
    void queryModelSignalsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> signals = captureRepositoryLogs(() ->
                repository.queryModelSignals("BTC-USDT", "model-v1", "1m", 99));

        assertEquals(List.of(), signals);
    }

    @Test
    void queryActiveModelSignalsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> signals = captureRepositoryLogs(() ->
                repository.queryActiveModelSignals("BTC-USDT", "1m", 99));

        assertEquals(List.of(), signals);
    }

    @Test
    void queryModelDriftsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> drifts = captureRepositoryLogs(() ->
                repository.queryModelDrifts("BTC-USDT", "model-v1", 99));

        assertEquals(List.of(), drifts);
    }

    @Test
    void querySignalOutcomeEvaluationsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> outcomes = captureRepositoryLogs(() ->
                repository.querySignalOutcomeEvaluations("BTC-USDT", "model-v1", 15, 99));

        assertEquals(List.of(), outcomes);
    }

    @Test
    void queryActiveSignalOutcomeEvaluationsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> outcomes = captureRepositoryLogs(() ->
                repository.queryActiveSignalOutcomeEvaluations("BTC-USDT", 15, 99));

        assertEquals(List.of(), outcomes);
    }

    @Test
    void querySignalOutcomeScorecardsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> scorecards = captureRepositoryLogs(() ->
                repository.querySignalOutcomeScorecards("BTC-USDT", "model-v1", 72, 99));

        assertEquals(List.of(), scorecards);
    }

    @Test
    void queryActiveSignalOutcomeScorecardsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        FeatureModelRepository repository = new FeatureModelRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenThrow(sensitiveFailure());

        List<Map<String, Object>> scorecards = captureRepositoryLogs(() ->
                repository.queryActiveSignalOutcomeScorecards("BTC-USDT", 72, 99));

        assertEquals(List.of(), scorecards);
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
