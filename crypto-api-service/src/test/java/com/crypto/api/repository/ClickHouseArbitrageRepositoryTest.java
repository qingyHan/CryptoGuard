package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
