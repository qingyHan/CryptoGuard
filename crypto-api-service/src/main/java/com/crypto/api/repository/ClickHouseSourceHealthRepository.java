package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

@Slf4j
class ClickHouseSourceHealthRepository {

    private final JdbcTemplate clickHouseJdbcTemplate;

    ClickHouseSourceHealthRepository(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    List<Map<String, Object>> querySourceHealthMetrics(int limit) {
        String sql = "SELECT ts, global_coverage, healthy_symbols, degraded_symbols, active_symbols, " +
                "tracked_symbols, source_okx_active, source_binance_active, source_bybit_active, status " +
                "FROM ads_source_health_1m FINAL ORDER BY ts DESC LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, limit);
        } catch (RuntimeException e) {
            log.warn("查询源健康指标失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("querySourceHealthMetrics", e);
        }
    }

    private static String failureReason(Exception e) {
        return e == null ? "UnknownException" : e.getClass().getSimpleName();
    }
}
