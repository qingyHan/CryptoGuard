package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
        assertTrue(sql.contains("FROM ads_signal_outcome_eval_1m o"));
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
        assertTrue(sql.contains("FROM ads_signal_outcome_eval_1m o"));
        assertTrue(sql.contains("INNER JOIN (SELECT std_symbol, timeframe, ts"));
        assertTrue(sql.contains("FROM ads_model_signal_active_1m WHERE std_symbol = ?"));
        assertTrue(sql.contains("countIf(o.outcome = 'HIT') AS hit_count"));
        assertTrue(sql.contains("argMax(a.gate_status, a.latest_updated_at) AS gate_status"));
        assertTrue(sql.contains("o.signal_ts >= toDateTime(?)"));
        assertTrue(sql.contains("o.timeframe = a.timeframe"));
        assertTrue(sql.contains("GROUP BY o.std_symbol, o.timeframe, o.model_name, o.horizon_minutes"));
        assertTrue(sql.contains("1 AS active_path"));
    }
}
