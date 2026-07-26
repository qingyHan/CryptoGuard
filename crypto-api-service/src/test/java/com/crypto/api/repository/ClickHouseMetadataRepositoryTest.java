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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseMetadataRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void querySymbolListShouldReturnSymbolsFromKlineData() {
        ClickHouseMetadataRepository repository = new ClickHouseMetadataRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                startsWith("SELECT DISTINCT symbol"),
                eq(String.class)))
                .thenReturn(List.of("BTC-USDT", "ETH-USDT"));

        List<String> symbols = repository.querySymbolList();

        assertEquals(List.of("BTC-USDT", "ETH-USDT"), symbols);
        verify(clickHouseJdbcTemplate).queryForList(
                startsWith("SELECT DISTINCT symbol"),
                eq(String.class));
    }

    @Test
    void countKlineBySymbolShouldNormalizeSymbol() {
        ClickHouseMetadataRepository repository = new ClickHouseMetadataRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(
                contains("WHERE symbol = ?"),
                eq(Long.class),
                eq("BTC-USDT")))
                .thenReturn(12L);

        Long count = repository.countKlineBySymbol("btcusdt");

        assertEquals(12L, count);
        verify(clickHouseJdbcTemplate).queryForObject(
                contains("WHERE symbol = ?"),
                eq(Long.class),
                eq("BTC-USDT"));
    }

    @Test
    void querySymbolListShouldNotLogFailurePayloadWhenReturningEmptyList() {
        ClickHouseMetadataRepository repository = new ClickHouseMetadataRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForList(
                startsWith("SELECT DISTINCT symbol"),
                eq(String.class)))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseMetadataRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            List<String> symbols = repository.querySymbolList();

            assertEquals(List.of(), symbols);
            assertSanitizedFailureLog(appender);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void countKlineDataShouldNotLogFailurePayloadWhenReturningZero() {
        ClickHouseMetadataRepository repository = new ClickHouseMetadataRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM kline_data"),
                eq(Long.class)))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseMetadataRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            Long count = repository.countKlineData();

            assertEquals(0L, count);
            assertSanitizedFailureLog(appender);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void countKlineBySymbolShouldNotLogFailurePayloadWhenReturningZero() {
        ClickHouseMetadataRepository repository = new ClickHouseMetadataRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.queryForObject(
                contains("WHERE symbol = ?"),
                eq(Long.class),
                eq("BTC-USDT")))
                .thenThrow(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                ));

        Logger logger = (Logger) LoggerFactory.getLogger(ClickHouseMetadataRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            Long count = repository.countKlineBySymbol("btcusdt");

            assertEquals(0L, count);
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
}
