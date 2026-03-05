package com.crypto.api.repository;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 存储统计与管理 Repository
 * <p>
 * 负责 ClickHouse 表存储统计、写入行数统计、最大时间戳查询等管理操作。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Repository
public class StorageStatsRepository {

    private final JdbcTemplate clickHouseJdbcTemplate;

    private static final Set<String> ALLOWED_TABLES = Set.of(
            "trade_details",
            "kline_data",
            "ods_trade_raw",
            "dwd_trade_norm",
            "dws_fused_ticker_1s",
            "dws_kline_1m",
            "ads_feature_snapshot_1m",
            "ads_model_signal_1m",
            "ads_model_drift_1h",
            "ads_dq_metrics_1m",
            "ads_source_health_1m");

    private static final Set<String> ALLOWED_TIME_COLUMNS = Set.of(
            "insert_time",
            "event_time",
            "open_time",
            "close_time",
            "window_end",
            "snapshot_time",
            "ts");

    public StorageStatsRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 查询ClickHouse表存储统计
     *
     * @param tables 表名列表
     * @return 表统计列表（table, bytes_on_disk, rows, last_write_time）
     */
    public List<Map<String, Object>> queryTableStorageStats(List<String> tables) {
        List<String> safeTables = filterAllowedTables(tables);
        if (safeTables.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", safeTables.stream().map(t -> "?").toList());
        String sql = "SELECT table, sum(bytes_on_disk) AS bytes_on_disk, sum(rows) AS rows, " +
                "max(modification_time) AS last_write_time " +
                "FROM system.parts " +
                "WHERE active = 1 AND database = currentDatabase() AND table IN (" + placeholders + ") " +
                "GROUP BY table";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, safeTables.toArray());
        } catch (Exception e) {
            log.warn("查询ClickHouse表存储统计失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 统计指定表最近N秒写入行数
     */
    public long countRowsLastSeconds(String table, String timeColumn, int seconds) {
        if (!isAllowedTable(table) || !isAllowedTimeColumn(timeColumn) || seconds <= 0) {
            return 0L;
        }
        String sql = "SELECT count() FROM " + table +
                " WHERE " + timeColumn + " >= subtractSeconds(now(), ?)";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class, seconds);
            return count == null ? 0L : count;
        } catch (Exception e) {
            log.debug("统计{}最近{}秒写入失败: {}", table, seconds, e.getMessage());
            return 0L;
        }
    }

    /**
     * 查询指定表最大时间戳
     */
    public LocalDateTime queryMaxTime(String table, String timeColumn) {
        if (!isAllowedTable(table) || !isAllowedTimeColumn(timeColumn)) {
            return null;
        }
        String sql = "SELECT max(" + timeColumn + ") FROM " + table;
        try {
            return clickHouseJdbcTemplate.queryForObject(sql, LocalDateTime.class);
        } catch (Exception e) {
            log.debug("查询{}最大时间失败: {}", table, e.getMessage());
            return null;
        }
    }

    private boolean isAllowedTable(String table) {
        return table != null && ALLOWED_TABLES.contains(table);
    }

    private boolean isAllowedTimeColumn(String column) {
        return column != null && ALLOWED_TIME_COLUMNS.contains(column);
    }

    private List<String> filterAllowedTables(List<String> tables) {
        if (tables == null || tables.isEmpty()) {
            return List.of();
        }
        List<String> safe = new ArrayList<>();
        for (String table : tables) {
            if (isAllowedTable(table)) {
                safe.add(table);
            }
        }
        return safe;
    }
}
