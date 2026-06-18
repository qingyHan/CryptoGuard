package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseSourceHealthRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void querySourceHealthMetricsShouldUseRequestedLimit() {
        ClickHouseSourceHealthRepository repository = new ClickHouseSourceHealthRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("status", "healthy"));
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_source_health_1m"),
                eq(120)))
                .thenReturn(rows);

        List<Map<String, Object>> metrics = repository.querySourceHealthMetrics(120);

        assertEquals(rows, metrics);
        verify(clickHouseJdbcTemplate).queryForList(
                contains("FROM ads_source_health_1m"),
                eq(120));
    }
}
