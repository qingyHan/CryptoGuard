package com.crypto.api.repository;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void queryKlineDataShouldApplyDefaultLimitWhenLimitIsMissing() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                eq(10_000)))
                .thenReturn(List.of());

        List<KlineData> rows = repository.queryKlineData("BTC-USDT", "1m", null, null, null);

        assertTrue(rows.isEmpty());
        verify(clickHouseJdbcTemplate).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                eq(10_000));
    }

    @Test
    void queryKlineDataShouldCapOversizedLimit() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                eq(50_000)))
                .thenReturn(List.of());

        List<KlineData> rows = repository.queryKlineData("BTC-USDT", "1m", null, null, 100_000);

        assertTrue(rows.isEmpty());
        verify(clickHouseJdbcTemplate).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                eq(50_000));
    }

    @Test
    void queryCanonicalKlineDataShouldUseFiveMinuteCanonicalTable() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM dws_kline_5m"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq(25)))
                .thenReturn(List.of());

        List<KlineData> rows = repository.queryCanonicalKlineData("BTC-USDT", "5m", null, null, 25);

        assertTrue(rows.isEmpty());
        verify(clickHouseJdbcTemplate).query(
                contains("FROM dws_kline_5m"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq(25));
    }

    @Test
    void queryCanonicalKlineDataShouldFallbackToLegacyWhenCanonicalQueryFails() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate);
        LocalDateTime start = LocalDateTime.of(2026, 4, 21, 10, 0);
        when(clickHouseJdbcTemplate.query(
                startsWith("SELECT std_symbol AS symbol"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("2026-04-21 10:00:00"),
                eq(10)))
                .thenThrow(new RuntimeException("canonical unavailable"));
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                eq("2026-04-21 10:00:00"),
                eq(10)))
                .thenReturn(List.of());

        List<KlineData> rows = repository.queryCanonicalKlineData("BTC-USDT", "1m", start, null, 10);

        assertTrue(rows.isEmpty());
        verify(clickHouseJdbcTemplate).query(
                startsWith("SELECT std_symbol AS symbol"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("2026-04-21 10:00:00"),
                eq(10));
        verify(clickHouseJdbcTemplate).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                eq("2026-04-21 10:00:00"),
                eq(10));
    }

    @Test
    void queryLatestCanonicalKlineShouldFallbackToLegacyWhenIntervalHasNoCanonicalTable() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate);
        when(clickHouseJdbcTemplate.query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("2h")))
                .thenReturn(List.of());

        KlineData row = repository.queryLatestCanonicalKline("BTC-USDT", "2h");

        assertNull(row);
        verify(clickHouseJdbcTemplate).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("2h"));
    }
}
