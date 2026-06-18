package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseDqRepositoryTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Test
    void queryDqQuarantineSummaryByRecentMinutesShouldSanitizeEmptyAggregateValues() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recent_quarantined", 0L);
        row.put("latest_quarantined_at", LocalDateTime.of(2026, 4, 21, 10, 0));
        row.put("avg_rejected_dq_score", Double.NaN);
        row.put("min_rejected_dq_score", Double.POSITIVE_INFINITY);
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_event_quarantine"),
                org.mockito.ArgumentMatchers.<Object>any()))
                .thenReturn(List.of(row));

        Map<String, Object> summary = repository.queryDqQuarantineSummaryByRecentMinutes(15);

        assertEquals(0L, summary.get("recent_quarantined"));
        assertNull(summary.get("latest_quarantined_at"));
        assertNull(summary.get("avg_rejected_dq_score"));
        assertNull(summary.get("min_rejected_dq_score"));
    }

    @Test
    void queryDqQuarantineEventsShouldNormalizeFiltersAndCapLimit() {
        ClickHouseDqRepository repository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        List<Map<String, Object>> rows = List.of(Map.of("trade_id", "t-1"));
        when(clickHouseJdbcTemplate.queryForList(
                contains("FROM ads_dq_event_quarantine"),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("LOW_DQ_SCORE"),
                eq(500)))
                .thenReturn(rows);

        List<Map<String, Object>> events = repository.queryDqQuarantineEvents(
                "btcusdt", "OKX", "LOW_DQ_SCORE", 999);

        assertEquals(rows, events);
        verify(clickHouseJdbcTemplate).queryForList(
                contains("FROM ads_dq_event_quarantine"),
                eq("BTC-USDT"),
                eq("OKX"),
                eq("LOW_DQ_SCORE"),
                eq(500));
    }
}
