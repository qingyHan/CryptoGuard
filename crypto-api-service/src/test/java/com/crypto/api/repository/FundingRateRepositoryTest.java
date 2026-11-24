package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class FundingRateRepositoryTest {
    @Test
    void historyUsesSecondPrecisionForClickHouseDateTime() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        new FundingRateRepository(jdbc).findHistory("binance", "BTC-USDT",
                LocalDateTime.of(2026, 9, 3, 1, 2, 3, 987654321), 720);

        verify(jdbc).query(contains("bucket_time >= ?"), ArgumentMatchers.<RowMapper<?>>any(),
                eq("binance"), eq("BTC-USDT"), eq("2026-09-03 01:02:03"));
    }
}
