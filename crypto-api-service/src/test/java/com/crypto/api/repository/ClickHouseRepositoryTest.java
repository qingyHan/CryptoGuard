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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ExtendWith(MockitoExtension.class)
class ClickHouseRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private ClickHouseMonitoringTrends monitoringTrends;

    @Test
    void queryKlineDataShouldApplyDefaultLimitWhenLimitIsMissing() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate, monitoringTrends);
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
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate, monitoringTrends);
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
    void queryCanonicalKlineDataShouldUseQualifiedFiveMinuteView() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate, monitoringTrends);
        when(clickHouseJdbcTemplate.query(
                contains("FROM v_dws_kline_5m_current"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq(25)))
                .thenReturn(List.of());

        List<KlineData> rows = repository.queryCanonicalKlineData("BTC-USDT", "5m", null, null, 25);

        assertTrue(rows.isEmpty());
        verify(clickHouseJdbcTemplate).query(
                contains("FROM v_dws_kline_5m_current"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq(25));
    }

    @Test
    void queryCanonicalKlineDataShouldPropagateFailureWithoutReadingLegacy() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate, monitoringTrends);
        LocalDateTime start = LocalDateTime.of(2026, 4, 21, 10, 0);
        when(clickHouseJdbcTemplate.query(
                startsWith("SELECT std_symbol AS symbol"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("2026-04-21 10:00:00.000000000"),
                eq(10)))
                .thenThrow(new RuntimeException("canonical unavailable"));
        assertThrows(com.crypto.api.exception.ClickHouseQueryException.class,
                () -> repository.queryCanonicalKlineData("BTC-USDT", "1m", start, null, 10));
        verify(clickHouseJdbcTemplate).query(
                startsWith("SELECT std_symbol AS symbol"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("2026-04-21 10:00:00.000000000"),
                eq(10));
        verify(clickHouseJdbcTemplate, never()).query(
                contains("FROM kline_data"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                eq("BTC-USDT"),
                eq("1m"),
                eq("2026-04-21 10:00:00.000000000"),
                eq(10));
    }

    @Test
    void queryLatestCanonicalKlineShouldRejectAnUnsupportedCanonicalInterval() {
        ClickHouseRepository repository = new ClickHouseRepository(clickHouseJdbcTemplate, monitoringTrends);
        assertThrows(IllegalArgumentException.class, () -> repository.queryLatestCanonicalKline("BTC-USDT", "2h"));
        verifyNoInteractions(clickHouseJdbcTemplate);
    }
}
