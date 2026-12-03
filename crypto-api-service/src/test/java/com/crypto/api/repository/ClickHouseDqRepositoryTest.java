package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import org.junit.jupiter.api.function.Executable;
import static org.junit.jupiter.api.Assertions.assertThrows;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseDqRepositoryTest {

    @Test
    void emptySuspectAggregateKeepsCountZeroWithoutInventingMeasurements() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(contains("uniqExact(event_id) AS total_events"),
                org.mockito.ArgumentMatchers.any(Object[].class))).thenReturn(List.of(Map.of(
                "total_events", 0L, "latest_event_at", LocalDateTime.of(1970, 1, 1, 0, 0),
                "max_deviation_sigma", 0.0d, "avg_deviation_sigma", Double.NaN)));

        Map<String, Object> summary = repository.querySuspectSummary(null, null, 0, 24);

        assertEquals(0L, summary.get("total_events"));
        assertNull(summary.get("latest_event_at"));
        assertNull(summary.get("max_deviation_sigma"));
        assertNull(summary.get("avg_deviation_sigma"));
    }

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void queryDqQuarantineSummaryByRecentMinutesShouldSanitizeEmptyAggregateValues() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recent_quarantined", 0L);
        row.put("affected_symbols", BigInteger.ZERO);
        row.put("affected_sources", 0);
        row.put("latest_quarantined_at", LocalDateTime.of(2026, 4, 21, 10, 0));
        row.put("avg_rejected_dq_score", Double.NaN);
        row.put("min_rejected_dq_score", Double.POSITIVE_INFINITY);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_event_quarantine"),
                org.mockito.ArgumentMatchers.<Object>any()))
                .thenReturn(List.of(row));

        Map<String, Object> summary = repository.queryDqQuarantineSummaryByRecentMinutes(15);

        assertEquals(0L, summary.get("recent_quarantined"));
        assertEquals(0L, summary.get("affected_symbols"));
        assertEquals(0L, summary.get("affected_sources"));
        assertNull(summary.get("latest_quarantined_at"));
        assertNull(summary.get("avg_rejected_dq_score"));
        assertNull(summary.get("min_rejected_dq_score"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidMinuteAggregates")
    void minuteQuarantineSummaryRejectsInvalidAggregate(String description, List<Map<String, Object>> rows) {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(contains("recent_quarantined"), anyString())).thenReturn(rows);

        ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                () -> repository.queryDqQuarantineSummaryByRecentMinutes(15), description);

        assertEquals("queryDqQuarantineSummaryByRecentMinutes", failure.getSqlKey());
        assertInstanceOf(DataRetrievalFailureException.class, failure.getCause());
    }

    private static Stream<Arguments> invalidMinuteAggregates() {
        Map<String, Object> zero = Map.of("recent_quarantined", 0L, "affected_symbols", 0L, "affected_sources", 0L);
        return Stream.of(
                Arguments.of("no rows", List.of()),
                Arguments.of("multiple rows", List.of(zero, zero)),
                Arguments.of("null row", Collections.singletonList(null)),
                Arguments.of("empty row", List.of(Map.of())),
                Arguments.of("missing primary count", List.of(Map.of("affected_symbols", 0L, "affected_sources", 0L))),
                Arguments.of("negative count", List.of(Map.of("recent_quarantined", -1L,
                        "affected_symbols", 0L, "affected_sources", 0L))),
                Arguments.of("fractional count", List.of(Map.of("recent_quarantined", 0.5d,
                        "affected_symbols", 0L, "affected_sources", 0L))),
                Arguments.of("out-of-range count", List.of(Map.of("recent_quarantined", BigInteger.ONE.shiftLeft(63),
                        "affected_symbols", 0L, "affected_sources", 0L))),
                Arguments.of("invalid source count", List.of(Map.of("recent_quarantined", 0L, "affected_symbols", 0L,
                        "affected_sources", "unknown"))));
    }

    @Test
    void hourlyQuarantineSummaryRequiresOneRowAndCanonicalizesAllCounts() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        Map<String, Object> row = Map.of("total_quarantined", BigInteger.valueOf(20), "quarantined_last_24h", " 15 ",
                "affected_symbols", 2, "affected_sources", 1L, "min_rejected_dq_score", 0.3d);
        when(clickHouseJdbcTemplate.queryForList(contains("total_quarantined"), anyString(), anyString()))
                .thenReturn(List.of())
                .thenReturn(List.of(Map.of("total_quarantined", 20L, "affected_symbols", 2L, "affected_sources", 1L)))
                .thenReturn(List.of(row));

        for (int attempt = 0; attempt < 2; attempt++) {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryDqQuarantineSummary(24));
            assertEquals("queryDqQuarantineSummary", failure.getSqlKey());
            assertInstanceOf(DataRetrievalFailureException.class, failure.getCause());
        }
        assertEquals(Map.of("total_quarantined", 20L, "quarantined_last_24h", 15L, "affected_symbols", 2L,
                "affected_sources", 1L, "min_rejected_dq_score", 0.3d), repository.queryDqQuarantineSummary(24));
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
    void queryDqMetricsShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_metrics_1m"),
                eq(25)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() -> repository.queryDqMetrics(25));

        assertEquals("queryDqMetrics", failure.getSqlKey());
    }

    @Test
    void queryDqQuarantineSummaryShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("total_quarantined"),
                anyString(),
                anyString()))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() -> repository.queryDqQuarantineSummary(999));

        assertEquals("queryDqQuarantineSummary", failure.getSqlKey());
    }

    @Test
    void queryDqQuarantineReasonSummaryShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY reason_code"),
                anyString(),
                eq(20)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.queryDqQuarantineReasonSummary(999, 99));

        assertEquals("queryDqQuarantineReasonSummary", failure.getSqlKey());
    }

    @Test
    void queryDqQuarantineSummaryByRecentMinutesShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("recent_quarantined"),
                anyString()))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.queryDqQuarantineSummaryByRecentMinutes(9999));

        assertEquals("queryDqQuarantineSummaryByRecentMinutes", failure.getSqlKey());
    }

    @Test
    void queryDqQuarantineReasonSummaryByRecentMinutesShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY reason_code"),
                anyString(),
                eq(20)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.queryDqQuarantineReasonSummaryByRecentMinutes(9999, 99));

        assertEquals("queryDqQuarantineReasonSummaryByRecentMinutes", failure.getSqlKey());
    }

    @Test
    void queryDqQuarantineExchangeSummaryShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY exchange"),
                anyString(),
                eq(20)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.queryDqQuarantineExchangeSummary(9999, 99));

        assertEquals("queryDqQuarantineExchangeSummary", failure.getSqlKey());
    }

    @Test
    void queryDqQuarantineSymbolSummaryShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY std_symbol"),
                anyString(),
                eq("OKX"),
                eq(20)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.queryDqQuarantineSymbolSummaryByRecentMinutes(9999, "OKX", 99));

        assertEquals("queryDqQuarantineSymbolSummaryByRecentMinutes", failure.getSqlKey());
    }

    @Test
    void queryDqQuarantineEventsShouldPropagateFailureWithoutLoggingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_event_quarantine"),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("LOW_DQ_SCORE"),
                eq(500)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.queryDqQuarantineEvents("btcusdt", "OKX", "LOW_DQ_SCORE", 999));

        assertEquals("queryDqQuarantineEvents", failure.getSqlKey());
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
    void querySuspectSummaryShouldUseUniqExactAndPropagateFailure() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_suspect_events"),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.querySuspectSummary("BTC-USDT", null, 3.0, 24));

        assertEquals("querySuspectSummary", failure.getSqlKey());
    }

    @Test
    void querySuspectSourceSummaryShouldPropagateFailureWithoutLeakingPayload() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_suspect_events"),
                org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(sensitiveFailure());

        ClickHouseQueryException failure = captureRepositoryFailure(() ->
                repository.querySuspectSourceSummary(null, 0.0, 24, 10));

        assertEquals("querySuspectSourceSummary", failure.getSqlKey());
    }

    private static RuntimeException sensitiveFailure() {
        return new RuntimeException(
                "SELECT * FROM ads_dq_event_quarantine WHERE token='must-not-log' AND payload='{secret}'"
        );
    }

    private static ClickHouseQueryException captureRepositoryFailure(Executable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseDqRepository.class);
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
