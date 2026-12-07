package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.crypto.api.exception.ClickHouseQueryException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

class StorageStatsRepositoryTest {

    @ParameterizedTest
    @ValueSource(strings = {"ads_feature_snapshot_1m", "dws_kline_5m", "dws_kline_15m", "dws_kline_1h"})
    void marketFreshnessUsesQualifiedFactsWhileWriteRateRemainsPhysical(String table) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String view = com.crypto.common.constants.MarketDataTables.currentView(table).orElseThrow();
        String timeColumn = table.startsWith("ads_") ? "ts" : "open_time";
        LocalDateTime latest = LocalDateTime.of(2026, 12, 1, 0, 0);
        when(jdbc.queryForObject("SELECT max(" + timeColumn + ") FROM " + view, LocalDateTime.class)).thenReturn(latest);
        when(jdbc.queryForObject(eq("SELECT count() FROM " + table + " WHERE " + timeColumn + " >= ?"),
                eq(Long.class), org.mockito.ArgumentMatchers.any(LocalDateTime.class))).thenReturn(2L);
        var repository = new StorageStatsRepository(jdbc);

        assertEquals(latest, repository.queryMaxTime(table, timeColumn));
        assertEquals(2L, repository.countRowsLastSeconds(table, timeColumn, 60));
    }

    @ParameterizedTest
    @ValueSource(strings = {"countRowsLastSeconds", "queryMaxTime", "existsRowAtTimestamp",
            "queryTableColumns", "queryTableEngine", "queryTableStorageStats"})
    void storageFailureIsNeverAnEmptyOrZeroResult(String operation) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class, invocation -> {
            if (invocation.getMethod().getName().startsWith("query")) {
                throw new DataAccessResourceFailureException("private-query-payload");
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        StorageStatsRepository repository = new StorageStatsRepository(jdbc);

        ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class, () -> {
            switch (operation) {
                case "countRowsLastSeconds" -> repository.countRowsLastSeconds("kline_data", "insert_time", 60);
                case "queryMaxTime" -> repository.queryMaxTime("kline_data", "insert_time");
                case "existsRowAtTimestamp" -> repository.existsRowAtTimestamp("kline_data", "insert_time", LocalDateTime.now());
                case "queryTableColumns" -> repository.queryTableColumns("kline_data");
                case "queryTableEngine" -> repository.queryTableEngine("kline_data");
                case "queryTableStorageStats" -> repository.queryTableStorageStats(List.of("kline_data"));
                default -> throw new AssertionError("Unrecognized test operation");
            }
        });

        assertEquals(operation, failure.getSqlKey());
        assertEquals(ClickHouseQueryException.FailureKind.UNAVAILABLE, failure.failureKind());
        assertFalse(failure.getMessage().contains("private-query-payload"));
    }

    @Test
    void missingTableEngineIsAbsenceRatherThanAStorageFailure() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(String.class), eq("kline_data")))
                .thenThrow(new EmptyResultDataAccessException(1));

        assertEquals("", new StorageStatsRepository(jdbc).queryTableEngine("kline_data"));
    }

    @Test
    void partialPerTableRecoveryMustNotBecomeACompleteStorageTotal() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("bulk unavailable"));
        doReturn(List.of(java.util.Map.of("table", "kline_data", "rows", 4L, "bytes_on_disk", 256L)))
                .when(jdbc).queryForList(anyString(), eq("kline_data"));
        doThrow(new DataAccessResourceFailureException("table unavailable"))
                .when(jdbc).queryForList(anyString(), eq("trade_details"));

        assertThrows(ClickHouseQueryException.class,
                () -> new StorageStatsRepository(jdbc).queryTableStorageStats(List.of("kline_data", "trade_details")));
    }

    @Test
    void queryMaxTimeShouldUseCanonicalAdsTimeColumn() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        LocalDateTime expected = LocalDateTime.of(2026, 4, 16, 12, 30);

        when(jdbcTemplate.queryForObject(
                "SELECT max(ts) FROM v_ads_feature_snapshot_current",
                LocalDateTime.class)).thenReturn(expected);

        LocalDateTime actual = repository.queryMaxTime("ads_feature_snapshot_1m", "ts");

        assertEquals(expected, actual);
        verify(jdbcTemplate).queryForObject("SELECT max(ts) FROM v_ads_feature_snapshot_current", LocalDateTime.class);
    }

    @Test
    void queryMaxTimeShouldTreatClickHouseEpochAsEmptyTable() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);

        when(jdbcTemplate.queryForObject(
                "SELECT max(window_end) FROM dws_depth_liquidity_1m",
                LocalDateTime.class)).thenReturn(LocalDateTime.of(1970, 1, 1, 0, 0));

        assertNull(repository.queryMaxTime("dws_depth_liquidity_1m", "window_end"));
    }

    @Test
    void queryMaxTimeShouldAllowDepthLiquidityWindowEndOnlyForItsTable() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        LocalDateTime expected = LocalDateTime.of(2026, 7, 30, 8, 15);
        when(jdbcTemplate.queryForObject(
                "SELECT max(window_end) FROM dws_depth_liquidity_1m",
                LocalDateTime.class)).thenReturn(expected);

        assertEquals(expected, repository.queryMaxTime("dws_depth_liquidity_1m", "window_end"));
        assertNull(repository.queryMaxTime("dws_kline_1m", "window_end"));

        verify(jdbcTemplate).queryForObject(
                "SELECT max(window_end) FROM dws_depth_liquidity_1m", LocalDateTime.class);
    }

    @Test
    void queryMaxTimeShouldAllowFundingBucketOnlyForItsTable() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        LocalDateTime expected = LocalDateTime.of(2026, 7, 30, 8, 0);
        when(jdbcTemplate.queryForObject(
                "SELECT max(bucket_time) FROM dws_funding_rate_1h",
                LocalDateTime.class)).thenReturn(expected);

        assertEquals(expected, repository.queryMaxTime("dws_funding_rate_1h", "bucket_time"));
        assertNull(repository.queryMaxTime("dws_kline_1m", "bucket_time"));
    }

    @Test
    void queryMaxTimeShouldRejectLegacyTimeColumns() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);

        assertNull(repository.queryMaxTime("ads_feature_snapshot_1m", "snapshot_time"));
        assertNull(repository.queryMaxTime("dws_kline_1m", "window_end"));

        verify(jdbcTemplate, never()).queryForObject(org.mockito.ArgumentMatchers.anyString(), eq(LocalDateTime.class));
    }

    @Test
    void queryTableColumnsShouldUseSystemColumnsQuery() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        List<String> expected = List.of("std_symbol", "ts", "rsi", "macd", "vol", "trend");

        when(jdbcTemplate.queryForList(
                "SELECT name FROM system.columns WHERE database = currentDatabase() AND table = ? ORDER BY position",
                String.class,
                "ads_feature_snapshot_1m")).thenReturn(expected);

        List<String> actual = repository.queryTableColumns("ads_feature_snapshot_1m");

        assertIterableEquals(expected, actual);
        verify(jdbcTemplate).queryForList(
                "SELECT name FROM system.columns WHERE database = currentDatabase() AND table = ? ORDER BY position",
                String.class,
                "ads_feature_snapshot_1m");
    }

    @Test
    void queryTableEngineShouldUseSystemTablesQuery() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);

        when(jdbcTemplate.queryForObject(
                "SELECT engine FROM system.tables WHERE database = currentDatabase() AND name = ?",
                String.class,
                "dws_kline_1m")).thenReturn("ReplacingMergeTree");

        String actual = repository.queryTableEngine("dws_kline_1m");

        assertEquals("ReplacingMergeTree", actual);
        verify(jdbcTemplate).queryForObject(
                "SELECT engine FROM system.tables WHERE database = currentDatabase() AND name = ?",
                String.class,
                "dws_kline_1m");
    }

    @Test
    void queryMaxTimeShouldAllowArbitrageDetectedAtColumn() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        LocalDateTime expected = LocalDateTime.of(2026, 4, 18, 8, 15);

        when(jdbcTemplate.queryForObject(
                "SELECT max(detected_at) FROM ads_arbitrage_alerts",
                LocalDateTime.class)).thenReturn(expected);

        LocalDateTime actual = repository.queryMaxTime("ads_arbitrage_alerts", "detected_at");

        assertEquals(expected, actual);
        verify(jdbcTemplate).queryForObject("SELECT max(detected_at) FROM ads_arbitrage_alerts", LocalDateTime.class);
    }

    @Test
    void queryMaxTimeShouldAllowQuarantineTimestampColumn() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        LocalDateTime expected = LocalDateTime.of(2026, 4, 20, 9, 45);

        when(jdbcTemplate.queryForObject(
                "SELECT max(quarantined_at) FROM ads_dq_event_quarantine",
                LocalDateTime.class)).thenReturn(expected);

        LocalDateTime actual = repository.queryMaxTime("ads_dq_event_quarantine", "quarantined_at");

        assertEquals(expected, actual);
        verify(jdbcTemplate).queryForObject("SELECT max(quarantined_at) FROM ads_dq_event_quarantine", LocalDateTime.class);
    }

    @Test
    void countRowsLastSecondsShouldBindUtcCutoffInsteadOfDatabaseNow() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);

        when(jdbcTemplate.queryForObject(
                eq("SELECT count() FROM ads_dq_event_quarantine WHERE quarantined_at >= ?"),
                eq(Long.class),
                org.mockito.ArgumentMatchers.<LocalDateTime>any())).thenReturn(7L);

        long count = repository.countRowsLastSeconds("ads_dq_event_quarantine", "quarantined_at", 300);

        assertEquals(7L, count);
        ArgumentCaptor<LocalDateTime> cutoffCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(jdbcTemplate).queryForObject(
                eq("SELECT count() FROM ads_dq_event_quarantine WHERE quarantined_at >= ?"),
                eq(Long.class),
                cutoffCaptor.capture());
        assertEquals(0, cutoffCaptor.getValue().getNano());
    }

    @Test
    void releaseGateMetadataTablesShouldPassTheRepositoryAllowlist() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        List<String> expectedColumns = List.of("decision_trace_id", "decision_source");

        when(jdbcTemplate.queryForList(
                "SELECT name FROM system.columns WHERE database = currentDatabase() AND table = ? ORDER BY position",
                String.class,
                "ads_decision_quality_fact")).thenReturn(expectedColumns);
        when(jdbcTemplate.queryForObject(
                "SELECT engine FROM system.tables WHERE database = currentDatabase() AND name = ?",
                String.class,
                "dwd_onchain_transfer_norm")).thenReturn("ReplacingMergeTree");

        assertIterableEquals(expectedColumns, repository.queryTableColumns("ads_decision_quality_fact"));
        assertEquals("ReplacingMergeTree", repository.queryTableEngine("dwd_onchain_transfer_norm"));
    }

    @Test
    void monitoringTablesShouldExposeExtendedCoverage() {
        List<String> tables = StorageStatsRepository.monitoringTables();

        assertTrue(tables.contains("dws_kline_5m"));
        assertTrue(tables.contains("dws_kline_15m"));
        assertTrue(tables.contains("dws_kline_1h"));
        assertTrue(tables.contains("ads_dq_event_quarantine"));
        assertTrue(tables.contains("ads_arbitrage_alerts"));
        assertTrue(tables.contains("ads_model_signal_active_1m"));
        assertTrue(tables.contains("ods_onchain_transfer_raw"));
        assertTrue(tables.contains("dwd_onchain_transfer_norm"));
        assertTrue(tables.contains("dws_onchain_exchange_flow_1h"));
        assertTrue(tables.contains("ads_onchain_exchange_flow_1h"));
    }
}
