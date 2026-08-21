package com.crypto.api.repository;

import com.crypto.common.entity.KlineData;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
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
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseKlineRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void strictCanonicalModeShouldRejectLegacyFallback() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate, true);
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT")))
                .thenThrow(new IllegalStateException("canonical unavailable"));

        assertThrows(com.crypto.api.exception.ClickHouseQueryException.class,
                () -> repository.queryLatestCanonicalKlinesBatch(List.of("BTCUSDT"), "1m"));
        verify(clickHouseJdbcTemplate).query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"));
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
                                sql.contains("argMax(close, updated_at)") &&
                                sql.contains("GROUP BY std_symbol, open_time")),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("ETH-USDT"));
    }

    @Test
    void queryLatestCanonicalKlinesBatchShouldFallbackToLegacyWhenCanonicalQueryFails() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        Map<String, KlineData> legacyRows = Map.of("BTC-USDT", kline("BTC-USDT"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT")))
                .thenThrow(new RuntimeException("canonical unavailable"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("1m")))
                .thenReturn(legacyRows);

        Map<String, KlineData> rows = repository.queryLatestCanonicalKlinesBatch(List.of("BTCUSDT"), "1m");

        assertEquals(legacyRows, rows);
        verify(clickHouseJdbcTemplate).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("1m"));
    }

    @Test
    void queryLatestKlineShouldNotLogLegacyFailurePayloadWhenReturningNull() {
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
            KlineData row = repository.queryLatestKline("BTCUSDT", "1m");

            assertNull(row);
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
    void queryLatestKlinesBatchShouldNotLogLegacyFailurePayloadWhenReturningEmptyRows() {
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
            Map<String, KlineData> rows = repository.queryLatestKlinesBatch(List.of("BTCUSDT"), "1m");

            assertEquals(Map.of(), rows);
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
    void queryLatestCanonicalKlinesBatchShouldNotLogCanonicalFailurePayloadWhenFallbackToLegacy() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        Map<String, KlineData> legacyRows = Map.of("BTC-USDT", kline("BTC-USDT"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT")))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM dws_kline_1m WHERE token='must-not-log' AND payload='{secret}'"
                ));
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, KlineData>>>any(),
                eq("BTC-USDT"),
                eq("1m")))
                .thenReturn(legacyRows);

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseKlineRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            Map<String, KlineData> rows = repository.queryLatestCanonicalKlinesBatch(List.of("BTCUSDT"), "1m");

            assertEquals(legacyRows, rows);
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
    void queryCanonical24hStatisticsBatchShouldFallbackToLegacyWhenCanonicalQueryFails() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        Map<String, Map<String, Object>> legacyRows = Map.of(
                "BTC-USDT",
                Map.of("kline_count", 1440L));
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException("canonical unavailable"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenReturn(legacyRows);

        Map<String, Map<String, Object>> rows = repository.queryCanonical24hStatisticsBatch(List.of("BTCUSDT"));

        assertEquals(legacyRows, rows);
        verify(clickHouseJdbcTemplate).query(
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
                                sql.contains("argMax(volume, updated_at)") &&
                                sql.contains("GROUP BY std_symbol, open_time") &&
                                sql.contains("sum(volume) as volume_24h")),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, Map<String, Object>>>>any(),
                eq("BTC-USDT"),
                anyString());
    }

    @Test
    void query24hStatisticsShouldNotLogFailurePayloadWhenReturningEmptyMap() {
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
            Map<String, Object> rows = repository.query24hStatistics("BTCUSDT");

            assertEquals(Map.of(), rows);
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
    void query24hStatisticsBatchShouldNotLogFailurePayloadWhenReturningEmptyMap() {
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
            Map<String, Map<String, Object>> rows = repository.query24hStatisticsBatch(List.of("BTCUSDT"));

            assertEquals(Map.of(), rows);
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
    void getCanonicalOpenPriceBeforeBatchShouldFallbackToLegacyWhenCanonicalQueryFails() {
        ClickHouseKlineRepository repository = new ClickHouseKlineRepository(clickHouseJdbcTemplate);
        Map<String, BigDecimal> legacyRows = Map.of("BTC-USDT", new BigDecimal("101.25"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, BigDecimal>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenThrow(new RuntimeException("canonical unavailable"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, BigDecimal>>>any(),
                eq("BTC-USDT"),
                anyString()))
                .thenReturn(legacyRows);

        Map<String, BigDecimal> rows = repository.getCanonicalOpenPriceBeforeBatch(List.of("BTCUSDT"), 60);

        assertEquals(legacyRows, rows);
        verify(clickHouseJdbcTemplate).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<ResultSetExtractor<Map<String, BigDecimal>>>any(),
                eq("BTC-USDT"),
                anyString());
    }

    @Test
    void queryKlineByTimeOffsetShouldNotLogFailurePayloadWhenReturningNull() {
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
            KlineData row = repository.queryKlineByTimeOffset("BTCUSDT", "1m", 15);

            assertNull(row);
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
    void getOpenPriceBeforeShouldNotLogFailurePayloadWhenReturningNull() {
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
            BigDecimal price = repository.getOpenPriceBefore("BTCUSDT", 15);

            assertNull(price);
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
    void getOpenPriceBeforeBatchShouldNotLogFailurePayloadWhenReturningEmptyMap() {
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
            Map<String, BigDecimal> rows = repository.getOpenPriceBeforeBatch(List.of("BTCUSDT"), 15);

            assertEquals(Map.of(), rows);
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
