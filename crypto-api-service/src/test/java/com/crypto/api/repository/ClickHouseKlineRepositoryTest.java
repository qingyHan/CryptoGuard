package com.crypto.api.repository;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
                contains("FROM dws_kline_1m"),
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

    private static KlineData kline(String symbol) {
        return KlineData.builder().symbol(symbol).build();
    }
}
