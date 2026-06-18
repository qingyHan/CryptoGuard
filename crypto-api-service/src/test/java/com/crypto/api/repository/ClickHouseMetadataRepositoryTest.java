package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
