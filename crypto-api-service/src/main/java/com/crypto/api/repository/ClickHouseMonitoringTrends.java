package com.crypto.api.repository;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/** 监控趋势共用交互式读取预算，避免占用后台任务的连接。 */
public final class ClickHouseMonitoringTrends implements AutoCloseable {

    private final ClickHouseDqRepository dq;
    private final ClickHouseSourceHealthRepository sourceHealth;
    private final BoundedClickHouseRead reads;

    public ClickHouseMonitoringTrends(JdbcTemplate jdbc, int concurrency, Duration timeout) {
        dq = new ClickHouseDqRepository(jdbc);
        sourceHealth = new ClickHouseSourceHealthRepository(jdbc);
        reads = new BoundedClickHouseRead("clickhouse-monitoring-trend-", concurrency, timeout);
    }

    List<Map<String, Object>> queryDqMetrics(int limit) {
        return reads.query("queryDqMetrics", () -> dq.queryDqMetrics(limit));
    }

    List<Map<String, Object>> querySourceHealthMetrics(int limit) {
        return reads.query("querySourceHealthMetrics", () -> sourceHealth.querySourceHealthMetrics(limit));
    }

    @Override
    public void close() {
        reads.close();
    }
}
