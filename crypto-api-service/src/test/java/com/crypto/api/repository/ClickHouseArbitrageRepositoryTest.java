package com.crypto.api.repository;

import ch.qos.logback.classic.Logger;
import com.crypto.api.exception.ClickHouseQueryException;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseArbitrageRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void queryArbitrageAlertsShouldNormalizeFiltersConvertMinSpreadPctAndCapLimit() {
        ClickHouseArbitrageRepository repository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("symbol", "BTC-USDT"));
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_arbitrage_alerts"),
                anyString(),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("OKX"),
                eq(0.003d),
                eq(500)))
                .thenReturn(rows);

        List<Map<String, Object>> alerts = repository.queryArbitrageAlerts(
                "btcusdt", "OKX", 0.30d, 999, 999);

        assertEquals(rows, alerts);
        verify(clickHouseJdbcTemplate).queryForList(
                contains("FROM ads_arbitrage_alerts"),
                anyString(),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("OKX"),
                eq(0.003d),
                eq(500));
    }

    @Test
    void queryArbitrageSymbolSummaryShouldCapLimit() {
        ClickHouseArbitrageRepository repository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("symbol", "ETH-USDT"));
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY symbol"),
                anyString(),
                eq(20)))
                .thenReturn(rows);

        List<Map<String, Object>> summary = repository.queryArbitrageSymbolSummary(999, 99);

        assertEquals(rows, summary);
        verify(clickHouseJdbcTemplate).queryForList(
                contains("GROUP BY symbol"),
                anyString(),
                eq(20));
    }

    @Test
    void queryArbitrageSummaryShouldPropagateSanitizedFailure() {
        ClickHouseArbitrageRepository repository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_arbitrage_alerts"),
                anyString(),
                anyString()))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM ads_arbitrage_alerts WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseArbitrageRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ClickHouseQueryException failure = assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryArbitrageSummary(24));
            assertEquals("queryArbitrageSummary", failure.getSqlKey());
            assertSanitizedFailureLog(appender);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void queryArbitrageSymbolSummaryShouldPropagateSanitizedFailure() {
        ClickHouseArbitrageRepository repository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY symbol"),
                anyString(),
                eq(20)))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM ads_arbitrage_alerts WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseArbitrageRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryArbitrageSymbolSummary(999, 99));
            assertSanitizedFailureLog(appender);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void queryArbitrageRouteSummaryShouldPropagateSanitizedFailure() {
        ClickHouseArbitrageRepository repository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("GROUP BY low_exchange, high_exchange"),
                anyString(),
                eq(20)))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM ads_arbitrage_alerts WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseArbitrageRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryArbitrageRouteSummary(999, 99));
            assertSanitizedFailureLog(appender);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void queryArbitrageAlertsShouldPropagateSanitizedFailure() {
        ClickHouseArbitrageRepository repository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_arbitrage_alerts"),
                anyString(),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("OKX"),
                eq(0.003d),
                eq(500)))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM ads_arbitrage_alerts WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseArbitrageRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertThrows(ClickHouseQueryException.class,
                    () -> repository.queryArbitrageAlerts("btcusdt", "OKX", 0.30d, 999, 999));
            assertSanitizedFailureLog(appender);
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
    void exchangeFilterIgnoresCase() {
        // FR-40：采集端写入小写交易所（okx），按 OKX 筛选曾得到空结果
        ClickHouseArbitrageRepository repository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        repository.queryArbitrageAlerts(null, "OKX", 0d, 24, 10);

        String sql = org.mockito.Mockito.mockingDetails(clickHouseJdbcTemplate).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("queryForList"))
                .map(invocation -> (String) invocation.getArgument(0))
                .findFirst()
                .orElseThrow();

        org.junit.jupiter.api.Assertions.assertTrue(
                sql.contains("(lower(high_exchange) = lower(?) OR lower(low_exchange) = lower(?))"),
                sql);
    }
}
