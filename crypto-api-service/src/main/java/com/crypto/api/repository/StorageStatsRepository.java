package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.MonitoringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.EmptyResultDataAccessException;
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
 */
@Slf4j
@Repository
public class StorageStatsRepository {

    private final JdbcTemplate clickHouseJdbcTemplate;

    private static final List<String> MONITORING_TABLES = List.of(
            "trade_details",
            "kline_data",
            "ods_trade_raw",
            "dwd_trade_norm",
            "dws_fused_ticker_1s",
            "dws_depth_liquidity_1m",
            "dws_funding_rate_1h",
            "dws_kline_1m",
            "dws_kline_5m",
            "dws_kline_15m",
            "dws_kline_1h",
            "ads_feature_snapshot_1m",
            MarketDataTables.FEATURE_PUBLICATIONS,
            "ads_model_signal_1m",
            "ads_model_decision_publication",
            "ads_model_signal_active_1m",
            "ads_model_drift_1h",
            "ads_signal_outcome_eval_1m",
            "ads_dq_event_quarantine",
            "ads_dq_metrics_1m",
            "ads_source_health_1m",
            "ads_arbitrage_alerts",
            "ods_onchain_transfer_raw",
            "dwd_onchain_transfer_norm",
            "dws_onchain_exchange_flow_1h",
            "ads_onchain_exchange_flow_1h");

    private static final Set<String> ALLOWED_TABLES = Set.of(
            MarketDataTables.FEATURE_PUBLICATIONS,
            "ads_model_decision_publication",
            MarketDataTables.SOURCE_BINDING,
            MarketDataTables.FEATURE_CURRENT,
            "v_dws_kline_5m_current", "v_dws_kline_15m_current", "v_dws_kline_1h_current",
            "ads_model_active_decision",
            "trade_details",
            "kline_data",
            "ods_trade_raw",
            "dwd_trade_norm",
            "dws_fused_ticker_1s",
            "dws_depth_liquidity_1m",
            "dws_funding_rate_1h",
            "dws_kline_1m",
            "dws_kline_5m",
            "dws_kline_15m",
            "dws_kline_1h",
            "ads_feature_snapshot_1m",
            "ads_model_signal_1m",
            "ads_model_signal_active_1m",
            "ads_model_drift_1h",
            "ads_signal_outcome_eval_1m",
            "ads_dq_event_quarantine",
            "ads_dq_metrics_1m",
            "ads_source_health_1m",
            "ads_arbitrage_alerts",
            "ods_onchain_transfer_raw",
            "dwd_onchain_transfer_norm",
            "dws_onchain_exchange_flow_1h",
            "ads_onchain_exchange_flow_1h",
            "ads_decision_trace_event",
            "ads_paper_trading_fixed_horizon_outcome_1m",
            "ads_decision_quality_fact");

    private static final Set<String> ALLOWED_TIME_COLUMNS = Set.of(
            "insert_time",
            "event_time",
            "open_time",
            "close_time",
            "ts",
            "detected_at",
            "signal_ts",
            "evaluated_at",
            "quarantined_at");

    public StorageStatsRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    public static List<String> monitoringTables() {
        return List.copyOf(MONITORING_TABLES);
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
            return validateStorageStats(clickHouseJdbcTemplate.queryForList(sql, safeTables.toArray()));
        } catch (Exception e) {
            // 使用相同事实的逐表查询恢复批量查询；不能将部分结果当作完整统计。
            log.warn("批量存储统计失败，降级逐表查询: reason={}", failureReason(e));
            return queryTableStorageStatsPerTable(safeTables);
        }
    }

    /** 逐表查询仍有失败时明确失败，避免把缺失表的容量与行数计为零。 */
    private List<Map<String, Object>> queryTableStorageStatsPerTable(List<String> safeTables) {
        List<Map<String, Object>> results = new java.util.ArrayList<>();
        String perTableSql = "SELECT table, sum(bytes_on_disk) AS bytes_on_disk, sum(rows) AS rows, " +
                "max(modification_time) AS last_write_time " +
                "FROM system.parts " +
                "WHERE active = 1 AND database = currentDatabase() AND table = ? " +
                "GROUP BY table";
        for (String table : safeTables) {
            try {
                results.addAll(validateStorageStats(clickHouseJdbcTemplate.queryForList(perTableSql, table)));
            } catch (Exception ex) {
                log.warn("表 {} 存储统计查询失败: reason={}", table, failureReason(ex));
                throw new ClickHouseQueryException("queryTableStorageStats", ex);
            }
        }
        return results;
    }

    /**
     * 统计指定表最近N秒写入行数
     */
    public long countRowsLastSeconds(String table, String timeColumn, int seconds) {
        if (!isAllowedTable(table) || !isAllowedTimeColumn(table, timeColumn) || seconds <= 0) {
            return 0L;
        }
        LocalDateTime cutoff = DateTimeUtil.nowUtc().minusSeconds(seconds).withNano(0);
        String sql = "SELECT count() FROM " + table +
                " WHERE " + timeColumn + " >= ?";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class, cutoff);
            return requireCount(count);
        } catch (Exception e) {
            log.debug("统计{}最近{}秒写入失败: reason={}", table, seconds, failureReason(e));
            throw new ClickHouseQueryException("countRowsLastSeconds", e);
        }
    }

    /**
     * 查询指定表最大时间戳
     */
    public LocalDateTime queryMaxTime(String table, String timeColumn) {
        if (!isAllowedTable(table) || !isAllowedTimeColumn(table, timeColumn)) {
            return null;
        }
        String readTable = MarketDataTables.currentView(table).orElse(table);
        String sql = "SELECT max(" + timeColumn + ") FROM " + readTable;
        try {
            LocalDateTime maxTime = clickHouseJdbcTemplate.queryForObject(sql, LocalDateTime.class);
            // ClickHouse DateTime 的空表聚合值是 Unix epoch，而不是 SQL NULL。
            // 将该哨兵值转换为 null，避免把空表误报成数十年延迟的 STALE 数据。
            if (maxTime == null || maxTime.equals(LocalDateTime.of(1970, 1, 1, 0, 0))) {
                return null;
            }
            return maxTime;
        } catch (Exception e) {
            log.debug("查询{}最大时间失败: reason={}", table, failureReason(e));
            throw new ClickHouseQueryException("queryMaxTime", e);
        }
    }

    /**
     * 查询指定表是否已存在精确时间桶记录。
     */
    public boolean existsRowAtTimestamp(String table, String timeColumn, LocalDateTime timestamp) {
        if (!isAllowedTable(table) || !isAllowedTimeColumn(table, timeColumn) || timestamp == null) {
            return false;
        }
        String sql = "SELECT count() FROM " + table + " WHERE " + timeColumn + " = ?";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class, timestamp);
            return requireCount(count) > 0L;
        } catch (Exception e) {
            log.debug("查询{}时间桶{}是否存在失败: reason={}", table, timestamp, failureReason(e));
            throw new ClickHouseQueryException("existsRowAtTimestamp", e);
        }
    }

    /**
     * 查询指定表当前实际列名，用于发布门禁中的 schema 一致性校验。
     */
    public List<String> queryTableColumns(String table) {
        if (!isAllowedTable(table)) {
            return List.of();
        }
        String sql = "SELECT name FROM system.columns "
                + "WHERE database = currentDatabase() AND table = ? "
                + "ORDER BY position";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, String.class, table);
        } catch (Exception e) {
            log.warn("查询{}列信息失败: reason={}", table, failureReason(e));
            throw new ClickHouseQueryException("queryTableColumns", e);
        }
    }

    /**
     * 查询指定表的 ClickHouse 引擎，用于发布门禁检查 replay 幂等能力。
     */
    public String queryTableEngine(String table) {
        if (!isAllowedTable(table)) {
            return "";
        }
        String sql = "SELECT engine FROM system.tables "
                + "WHERE database = currentDatabase() AND name = ?";
        try {
            String engine = clickHouseJdbcTemplate.queryForObject(sql, String.class, table);
            return engine == null ? "" : engine;
        } catch (EmptyResultDataAccessException e) {
            return "";
        } catch (Exception e) {
            log.warn("查询{}表引擎失败: reason={}", table, failureReason(e));
            throw new ClickHouseQueryException("queryTableEngine", e);
        }
    }

    private static long requireCount(Long count) {
        if (count == null || count < 0L) {
            throw new DataRetrievalFailureException("Invalid ClickHouse count result");
        }
        return count;
    }

    private static List<Map<String, Object>> validateStorageStats(List<Map<String, Object>> rows) {
        for (Map<String, Object> row : rows) {
            requireCount(MonitoringUtils.toNullableLong(row.get("rows")));
            requireCount(MonitoringUtils.toNullableLong(row.get("bytes_on_disk")));
        }
        return rows;
    }

    private boolean isAllowedTable(String table) {
        return table != null && ALLOWED_TABLES.contains(table);
    }

    private boolean isAllowedTimeColumn(String table, String column) {
        if ("ads_model_active_decision".equals(table)) {
            return "decided_at".equals(column);
        }
        if ("ads_model_signal_1m".equals(table) && "decided_at".equals(column)) {
            return true;
        }
        if ("dws_depth_liquidity_1m".equals(table)) {
            return "window_end".equals(column);
        }
        if ("dws_funding_rate_1h".equals(table)) {
            return "bucket_time".equals(column);
        }
        return column != null && ALLOWED_TIME_COLUMNS.contains(column);
    }

    private static String failureReason(Throwable error) {
        String simpleName = error == null ? "" : error.getClass().getSimpleName();
        return simpleName.isBlank() ? "UnknownFailure" : simpleName;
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
