package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.common.entity.KlineData;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseKlineRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @ParameterizedTest
    @ValueSource(strings = {"range", "latest", "latestBatch"})
    void canonicalQueriesRejectUnsupportedIntervalsWithoutReadingLegacy(String operation) {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        assertThrows(IllegalArgumentException.class, () -> {
            switch (operation) {
                case "range" -> repository.queryCanonicalKlineData("BTC-USDT", "unsupported", null, null, 10);
                case "latest" -> repository.queryLatestCanonicalKline("BTC-USDT", "unsupported");
                case "latestBatch" -> repository.queryLatestCanonicalKlinesBatch(List.of("BTC-USDT"), "unsupported");
                default -> throw new AssertionError("Unrecognized test operation");
            }
        });
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void canonicalRangeAndLatestProjectRecordTimeFromTheWinningRevision(boolean latestOnly) {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                anyString(), org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), eq("BTC-USDT")))
                .thenReturn(List.of());

        if (latestOnly) {
            repository.queryLatestCanonicalKline("BTC-USDT", "1m");
        } else {
            repository.queryCanonicalKlineData("BTC-USDT", "1m", null, null, null);
        }

        verify(clickHouseJdbcTemplate).query(
                org.mockito.ArgumentMatchers.argThat(sql ->
                        sql.contains("updated_at AS insert_time") &&
                                sql.contains("tupleElement(latest, 11) AS updated_at") &&
                                sql.contains("source_times, source_revisions, updated_at), version)")),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), eq("BTC-USDT"));
    }

    @Test
    void queryLatestCanonicalKlinesBatchShouldUseCanonicalTableAndPreserveRequestedOrder() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        Map<String, KlineData> databaseRows = new LinkedHashMap<>();
        databaseRows.put("ETH-USDT", kline("ETH-USDT"));
        databaseRows.put("BTC-USDT", kline("BTC-USDT"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("ETH-USDT")))
                .thenReturn(databaseRows);

        Map<String, KlineData> rows = repository.queryLatestCanonicalKlinesBatch(
                List.of("BTCUSDT", "ETH-USDT"), "1m");

        assertEquals(List.of("BTC-USDT", "ETH-USDT"), new ArrayList<>(rows.keySet()));
        verify(clickHouseJdbcTemplate).query(
                org.mockito.ArgumentMatchers.argThat(sql ->
                        sql.contains("FROM dws_kline_1m") &&
                                sql.contains("argMax(tuple(close_time, open, high, low, close, volume, quote_volume, trades, source_times, source_revisions, updated_at), version)") &&
                                sql.contains("tupleElement(latest, 11) AS updated_at") &&
                                sql.contains("quote_volume, trades, updated_at, source_version, source_times, source_revisions), open_time)") &&
                                sql.contains("tupleElement(latest, 10) AS insert_time") &&
                                sql.contains("GROUP BY std_symbol, open_time")),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("ETH-USDT"));
    }

    @Test
    void queryLatestCanonicalKlinesBatchShouldPropagateCanonicalFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT")))
                .thenThrow(new RuntimeException("canonical unavailable"));

        ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryLatestCanonicalKlinesBatch(List.of("BTCUSDT"), "1m"));

        assertEquals("canonical.kline.latestBatch", failure.getSqlKey());
        verify(clickHouseJdbcTemplate, never()).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("1m"));
    }

    @Test
    void queryLatestKlineShouldNotLogLegacyFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m")))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryLatestKline("BTCUSDT", "1m"));

            assertEquals("queryLatestKline", failure.getSqlKey());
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
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void queryLatestKlinesBatchShouldNotLogLegacyFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("1m")))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryLatestKlinesBatch(List.of("BTCUSDT"), "1m"));

            assertEquals("queryLatestKlinesBatch", failure.getSqlKey());
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            String logText = logs.toString();
            assertFalse(logText.contains("must-not-log"));
            assertFalse(logText.contains("payload"));
            assertFalse(logText.contains("SELECT *"));
            assertTrue(logText.contains("RuntimeException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void queryLatestCanonicalKlinesBatchShouldNotLogFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT")))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM dws_kline_1m WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryLatestCanonicalKlinesBatch(List.of("BTCUSDT"), "1m"));

            assertEquals("canonical.kline.latestBatch", failure.getSqlKey());
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            String logText = logs.toString();
            assertFalse(logText.contains("must-not-log"));
            assertFalse(logText.contains("payload"));
            assertFalse(logText.contains("SELECT *"));
            assertTrue(logText.contains("RuntimeException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void queryCanonical24hStatisticsBatchShouldPropagateCanonicalFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException("canonical unavailable"));

        ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryCanonical24hStatisticsBatch(List.of("BTCUSDT")));

        assertEquals("canonical.kline.statistics24h", failure.getSqlKey());
        verify(clickHouseJdbcTemplate, never()).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString());
    }

    @Test
    void queryCanonical24hStatisticsBatchShouldAggregateOnlyLatestKlineVersions() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                anyString(),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenReturn(Map.of());

        repository.queryCanonical24hStatisticsBatch(List.of("BTCUSDT"));

        verify(clickHouseJdbcTemplate).query(
                org.mockito.ArgumentMatchers.argThat(sql ->
                        sql.contains("FROM dws_kline_1m") &&
                                sql.contains("argMax(tuple(close_time, open, high, low, close, volume, quote_volume, trades, source_times, source_revisions, updated_at), version)") &&
                                sql.contains("GROUP BY std_symbol, open_time") &&
                                sql.contains("sum(volume) as volume_24h")),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString());
    }

    @Test
    void query24hStatisticsShouldNotLogFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForMap(
                contains("FROM kline_data"),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.query24hStatistics("BTCUSDT"));

            assertEquals("query24hStatistics", failure.getSqlKey());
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
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void query24hStatisticsBatchShouldNotLogFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.query24hStatisticsBatch(List.of("BTCUSDT")));

            assertEquals("query24hStatisticsBatch", failure.getSqlKey());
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
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void getCanonicalOpenPriceBeforeBatchShouldPropagateCanonicalFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, BigDecimal>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException("canonical unavailable"));

        ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.getCanonicalOpenPriceBeforeBatch(List.of("BTCUSDT"), 60));

        assertEquals("canonical.kline.openBefore", failure.getSqlKey());
        verify(clickHouseJdbcTemplate, never()).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, BigDecimal>>>any(),
                eq("BTC-USDT"),
                anyString());
    }

    @Test
    void queryKlineByTimeOffsetShouldNotLogFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                anyString()))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryKlineByTimeOffset("BTCUSDT", "1m", 15));

            assertEquals("queryKlineByTimeOffset", failure.getSqlKey());
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            String logText = logs.toString();
            assertFalse(logText.contains("must-not-log"));
            assertFalse(logText.contains("payload"));
            assertFalse(logText.contains("SELECT *"));
            assertTrue(logText.contains("RuntimeException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void getOpenPriceBeforeShouldNotLogFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(
                contains("FROM kline_data"),
                eq(BigDecimal.class),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.getOpenPriceBefore("BTCUSDT", 15));

            assertEquals("getOpenPriceBefore", failure.getSqlKey());
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            String logText = logs.toString();
            assertFalse(logText.contains("must-not-log"));
            assertFalse(logText.contains("payload"));
            assertFalse(logText.contains("SELECT *"));
            assertTrue(logText.contains("RuntimeException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void getOpenPriceBeforeBatchShouldNotLogFailurePayloadWhenPropagatingFailure() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, BigDecimal>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.getOpenPriceBeforeBatch(List.of("BTCUSDT"), 15));

            assertEquals("getOpenPriceBeforeBatch", failure.getSqlKey());
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            String logText = logs.toString();
            assertFalse(logText.contains("must-not-log"));
            assertFalse(logText.contains("payload"));
            assertFalse(logText.contains("SELECT *"));
            assertTrue(logText.contains("RuntimeException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static KlineData kline(String symbol) {
        return KlineData.builder().symbol(symbol).build();
    }
}
