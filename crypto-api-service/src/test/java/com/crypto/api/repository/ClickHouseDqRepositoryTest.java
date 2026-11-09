package com.crypto.api.repository;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseDqRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void queryDqQuarantineSummaryByRecentMinutesShouldSanitizeEmptyAggregateValues() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recent_quarantined", 0L);
        row.put("latest_quarantined_at", LocalDateTime.of(2026, 4, 21, 10, 0));
        row.put("avg_rejected_dq_score", Double.NaN);
        row.put("min_rejected_dq_score", Double.POSITIVE_INFINITY);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_event_quarantine"),
                org.mockito.ArgumentMatchers.<Object>any()))
                .thenReturn(List.of(row));

        Map<String, Object> summary = repository.queryDqQuarantineSummaryByRecentMinutes(15);

        assertEquals(0L, summary.get("recent_quarantined"));
        assertNull(summary.get("latest_quarantined_at"));
        assertNull(summary.get("avg_rejected_dq_score"));
        assertNull(summary.get("min_rejected_dq_score"));
    }

    @Test
    void queryDqQuarantineEventsShouldNormalizeFiltersAndCapLimit() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("trade_id", "t-1"));
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_event_quarantine"),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("LOW_DQ_SCORE"),
                eq(500)))
                .thenReturn(rows);

        List<Map<String, Object>> events = repository.queryDqQuarantineEvents(
                "btcusdt", "OKX", "LOW_DQ_SCORE", 999);

        assertEquals(rows, events);
        verify(clickHouseJdbcTemplate).queryForList(
                contains("FROM ads_dq_event_quarantine"),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("LOW_DQ_SCORE"),
                eq(500));
    }

    @Test
    void queryDqMetricsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_metrics_1m"),
                eq(25)))
                .thenThrow(sensitiveFailure());

        List<Map<String, Object>> metrics = captureRepositoryLogs(() -> repository.queryDqMetrics(25));

        assertEquals(List.of(), metrics);
    }

    @Test
    void queryDqQuarantineSummaryShouldNotLogFailurePayloadWhenReturningEmptyMap() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("total_quarantined"),
                anyString(),
                anyString()))
                .thenThrow(sensitiveFailure());

        Map<String, Object> summary = captureRepositoryLogs(() -> repository.queryDqQuarantineSummary(999));

        assertEquals(Map.of(), summary);
    }

    @Test
    void queryDqQuarantineReasonSummaryShouldNotLogFailurePayloadWhenReturningEmptyList() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY reason_code"),
                anyString(),
                eq(20)))
                .thenThrow(sensitiveFailure());

        List<Map<String, Object>> summary = captureRepositoryLogs(() ->
                repository.queryDqQuarantineReasonSummary(999, 99));

        assertEquals(List.of(), summary);
    }

    @Test
    void queryDqQuarantineSummaryByRecentMinutesShouldNotLogFailurePayloadWhenReturningEmptyMap() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("recent_quarantined"),
                anyString()))
                .thenThrow(sensitiveFailure());

        Map<String, Object> summary = captureRepositoryLogs(() ->
                repository.queryDqQuarantineSummaryByRecentMinutes(9999));

        assertEquals(Map.of(), summary);
    }

    @Test
    void queryDqQuarantineReasonSummaryByRecentMinutesShouldNotLogFailurePayloadWhenReturningEmptyList() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY reason_code"),
                anyString(),
                eq(20)))
                .thenThrow(sensitiveFailure());

        List<Map<String, Object>> summary = captureRepositoryLogs(() ->
                repository.queryDqQuarantineReasonSummaryByRecentMinutes(9999, 99));

        assertEquals(List.of(), summary);
    }

    @Test
    void queryDqQuarantineExchangeSummaryShouldNotLogFailurePayloadWhenReturningEmptyList() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY exchange"),
                anyString(),
                eq(20)))
                .thenThrow(sensitiveFailure());

        List<Map<String, Object>> summary = captureRepositoryLogs(() ->
                repository.queryDqQuarantineExchangeSummary(9999, 99));

        assertEquals(List.of(), summary);
    }

    @Test
    void queryDqQuarantineSymbolSummaryShouldNotLogFailurePayloadWhenReturningEmptyList() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY std_symbol"),
                anyString(),
                eq("OKX"),
                eq(20)))
                .thenThrow(sensitiveFailure());

        List<Map<String, Object>> summary = captureRepositoryLogs(() ->
                repository.queryDqQuarantineSymbolSummaryByRecentMinutes(9999, "OKX", 99));

        assertEquals(List.of(), summary);
    }

    @Test
    void queryDqQuarantineEventsShouldNotLogFailurePayloadWhenReturningEmptyList() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_event_quarantine"),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("LOW_DQ_SCORE"),
                eq(500)))
                .thenThrow(sensitiveFailure());

        List<Map<String, Object>> events = captureRepositoryLogs(() ->
                repository.queryDqQuarantineEvents("btcusdt", "OKX", "LOW_DQ_SCORE", 999));

        assertEquals(List.of(), events);
    }

    @Test
    void querySuspectEventsShouldNormalizeFiltersClampBoundsAndDedupeByEventId() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("event_id", "e-1"));
        java.util.concurrent.atomic.AtomicReference<Object[]> invoked = new java.util.concurrent.atomic.AtomicReference<>();
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_suspect_events"),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenAnswer(invocation -> {
                    invoked.set(invocation.getArguments());
                    return rows;
                });

        List<Map<String, Object>> events = repository.querySuspectEvents(
                "btcusdt", "binance", -1.0, 999, 9999);

        assertEquals(rows, events);
        Object[] args = invoked.get();
        String sql = (String) args[0];
        assertTrue(sql.contains("LIMIT 1 BY event_id"), "ReplacingMergeTree 合并前重复行必须去重");
        assertTrue(sql.contains("upper(suspect_source) = upper(?)"), "源过滤必须大小写不敏感");
        assertEquals(0.0, args[2], "minSigma 负数钳为 0");
        assertEquals("BTC-USDT", args[3], "symbol 必须归一化");
        assertEquals("binance", args[4]);
        assertEquals(500, args[args.length - 1], "limit 钳为 500");
    }

    @Test
    void querySuspectSummaryShouldUseUniqExactAndReturnEmptyMapOnFailure() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_suspect_events"),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(sensitiveFailure());

        Map<String, Object> summary = captureRepositoryLogs(() ->
                repository.querySuspectSummary("BTC-USDT", null, 3.0, 24));

        assertEquals(Map.of(), summary);
    }

    @Test
    void querySuspectSourceSummaryShouldReturnEmptyListOnFailureWithoutLeakingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_suspect_events"),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(sensitiveFailure());

        List<Map<String, Object>> bySource = captureRepositoryLogs(() ->
                repository.querySuspectSourceSummary(null, 0.0, 24, 10));

        assertEquals(List.of(), bySource);
    }

    private static RuntimeException sensitiveFailure() {
        return new RuntimeException(
                "SELECT * FROM ads_dq_event_quarantine WHERE token='must-not-log' AND payload='{secret}'"
        );
    }

    private static <T> T captureRepositoryLogs(SupplierWithResult<T> action) {
        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseDqRepository.class);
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

    @Test
    void quarantineExchangeFilterIgnoresCase() {
        // FR-45：隔离事件的交易所为小写，按 OKX 筛选曾得到空结果
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        repository.queryDqQuarantineEvents(null, "OKX", null, 50);

        String sql = org.mockito.Mockito.mockingDetails(clickHouseJdbcTemplate).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("queryForList"))
                .map(invocation -> (String) invocation.getArgument(0))
                .findFirst()
                .orElseThrow();

        assertTrue(sql.contains("AND lower(exchange) = lower(?)"), sql);
    }
}
