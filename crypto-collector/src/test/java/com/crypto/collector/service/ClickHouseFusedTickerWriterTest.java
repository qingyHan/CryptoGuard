package com.crypto.collector.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ClickHouseFusedTickerWriterTest {

    @Test
    void writeShouldInsertFusedTickerSnapshot() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ClickHouseFusedTickerWriter writer = new ClickHouseFusedTickerWriter(jdbcTemplate, 1_000L);

        writer.write(snapshot());

        verify(jdbcTemplate).update(contains("INSERT INTO dws_fused_ticker_1s"));
    }

    @Test
    void writeShouldSwallowClickHouseFailure() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        doThrow(new RuntimeException("clickhouse down")).when(jdbcTemplate).update(contains("INSERT INTO dws_fused_ticker_1s"));
        ClickHouseFusedTickerWriter writer = new ClickHouseFusedTickerWriter(jdbcTemplate, 1_000L);

        assertDoesNotThrow(() -> writer.write(snapshot()));
    }

    @Test
    void buildInsertSqlShouldUseDwsTableAndSortedMaps() {
        ClickHouseFusedTickerWriter writer = new ClickHouseFusedTickerWriter(mock(JdbcTemplate.class), 1_000L);

        String sql = writer.buildInsertSql(snapshot());

        assertTrue(sql.contains("INSERT INTO dws_fused_ticker_1s"));
        assertTrue(sql.contains("'binance', toDecimal128(101.00000000, 8), 'okx', toDecimal128(100.00000000, 8)"));
        assertTrue(sql.contains("toDateTime(1704067200, 'UTC')"));
    }

    private FusedTickerClickHouseWriter.FusedTickerSnapshot snapshot() {
        return new FusedTickerClickHouseWriter.FusedTickerSnapshot(
                "BTC-USDT",
                new BigDecimal("100.123456789"),
                Map.of("okx", new BigDecimal("100"), "binance", new BigDecimal("101")),
                Map.of("okx", new BigDecimal("1.0"), "binance", new BigDecimal("0.9")),
                new BigDecimal("0.95"),
                Instant.parse("2024-01-01T00:00:00Z"));
    }
}
