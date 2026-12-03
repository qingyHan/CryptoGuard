package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.support.JdbcTimes;
import com.crypto.common.utils.MonitoringUtils;
import org.springframework.dao.DataRetrievalFailureException;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
class ClickHouseDqRepository {

    // 阈值必须筛选胜出版本，不能被 PREWHERE 提前应用到旧版本。
    private static final String FINAL_FILTER_SETTINGS = " SETTINGS optimize_move_to_prewhere_if_final = 0";

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    ClickHouseDqRepository(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /** 内部回调和事件证据共用绝对时间窗口，不借用公开列表的最近小时筛选。 */
    List<Map<String, Object>> querySuspectEventsBetween(String symbol, LocalDateTime start, LocalDateTime end) {
        StringBuilder sql = new StringBuilder("SELECT event_id, timestamp, symbol, suspect_source, source_median, "
                + "consensus_median, deviation, stddev, deviation_sigma, created_at "
                + "FROM ads_dq_suspect_events FINAL WHERE symbol = ?");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        if (start != null) {
            sql.append(" AND timestamp >= toDateTime64(?, 9, 'UTC')");
            params.add(JdbcTimes.clickHouseDateTime64(start));
        }
        if (end != null) {
            sql.append(" AND timestamp <= toDateTime64(?, 9, 'UTC')");
            params.add(JdbcTimes.clickHouseDateTime64(end));
        }
        sql.append(" ORDER BY timestamp DESC LIMIT 100").append(FINAL_FILTER_SETTINGS);
        return clickHouseJdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            for (String field : List.of("event_id", "symbol", "suspect_source")) {
                row.put(field, rs.getString(field));
            }
            for (String field : List.of("source_median", "consensus_median", "deviation", "stddev", "deviation_sigma")) {
                row.put(field, rs.getBigDecimal(field));
            }
            row.put("timestamp", JdbcTimes.utcDateTime(rs, "timestamp"));
            row.put("created_at", JdbcTimes.utcDateTime(rs, "created_at"));
            return row;
        }, params.toArray());
    }

    List<Map<String, Object>> queryDqMetrics(int limit) {
        String sql = "SELECT ts, avg_score, missing_rate, outlier_rate, coverage, total_events, outliers " +
                "FROM ads_dq_metrics_1m FINAL ORDER BY ts DESC LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, limit);
        } catch (RuntimeException e) {
            log.warn("查询DQ指标失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryDqMetrics", e);
        }
    }

    Map<String, Object> queryDqQuarantineSummary(int recentHours) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        LocalDateTime last24HoursCutoff = utcHoursAgo(24);
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT count() AS total_quarantined, " +
                "countIf(quarantined_at >= toDateTime(?)) AS quarantined_last_24h, " +
                "uniqExact(std_symbol) AS affected_symbols, " +
                "uniqExact(exchange) AS affected_sources, " +
                "max(quarantined_at) AS latest_quarantined_at, " +
                "avg(dq_score) AS avg_rejected_dq_score, " +
                "min(dq_score) AS min_rejected_dq_score " +
                "FROM ads_dq_event_quarantine FINAL " +
                "WHERE quarantined_at >= toDateTime(?)";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(last24HoursCutoff), toClickHouseDateTime(recentCutoff));
            return sanitizeDqAggregateRow(rows, "total_quarantined",
                    List.of("quarantined_last_24h", "affected_symbols", "affected_sources"));
        } catch (RuntimeException e) {
            log.warn("查询DQ隔离摘要失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryDqQuarantineSummary", e);
        }
    }

    List<Map<String, Object>> queryDqQuarantineReasonSummary(int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT reason_code, count() AS rejected_count, " +
                "uniqExact(std_symbol) AS affected_symbols, " +
                "max(quarantined_at) AS latest_quarantined_at " +
                "FROM ads_dq_event_quarantine FINAL " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "GROUP BY reason_code " +
                "ORDER BY rejected_count DESC, reason_code ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (RuntimeException e) {
            log.warn("查询DQ隔离原因摘要失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryDqQuarantineReasonSummary", e);
        }
    }

    Map<String, Object> queryDqQuarantineSummaryByRecentMinutes(int recentMinutes) {
        int safeMinutes = Math.max(1, Math.min(recentMinutes, 24 * 60));
        LocalDateTime recentCutoff = utcMinutesAgo(safeMinutes);
        String sql = "SELECT count() AS recent_quarantined, " +
                "uniqExact(std_symbol) AS affected_symbols, " +
                "uniqExact(exchange) AS affected_sources, " +
                "max(quarantined_at) AS latest_quarantined_at, " +
                "avg(dq_score) AS avg_rejected_dq_score, " +
                "min(dq_score) AS min_rejected_dq_score " +
                "FROM ads_dq_event_quarantine FINAL " +
                "WHERE quarantined_at >= toDateTime(?)";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(recentCutoff));
            return sanitizeDqAggregateRow(rows, "recent_quarantined", List.of("affected_symbols", "affected_sources"));
        } catch (RuntimeException e) {
            log.warn("查询最近{}分钟DQ隔离摘要失败: reason={}", safeMinutes, failureReason(e));
            throw new ClickHouseQueryException("queryDqQuarantineSummaryByRecentMinutes", e);
        }
    }

    List<Map<String, Object>> queryDqQuarantineReasonSummaryByRecentMinutes(int recentMinutes, int limit) {
        int safeMinutes = Math.max(1, Math.min(recentMinutes, 24 * 60));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcMinutesAgo(safeMinutes);
        String sql = "SELECT reason_code, count() AS rejected_count, " +
                "uniqExact(std_symbol) AS affected_symbols, " +
                "uniqExact(exchange) AS affected_sources, " +
                "max(quarantined_at) AS latest_quarantined_at " +
                "FROM ads_dq_event_quarantine FINAL " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "GROUP BY reason_code " +
                "ORDER BY rejected_count DESC, reason_code ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (RuntimeException e) {
            log.warn("查询最近{}分钟DQ隔离原因摘要失败: reason={}", safeMinutes, failureReason(e));
            throw new ClickHouseQueryException("queryDqQuarantineReasonSummaryByRecentMinutes", e);
        }
    }

    List<Map<String, Object>> queryDqQuarantineExchangeSummary(int recentMinutes, int limit) {
        int safeMinutes = Math.max(1, Math.min(recentMinutes, 24 * 60));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcMinutesAgo(safeMinutes);
        String sql = "SELECT exchange, count() AS rejected_count, " +
                "uniqExact(std_symbol) AS affected_symbols, " +
                "avg(dq_score) AS avg_rejected_dq_score, " +
                "max(quarantined_at) AS latest_quarantined_at " +
                "FROM ads_dq_event_quarantine FINAL " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "GROUP BY exchange " +
                "ORDER BY rejected_count DESC, exchange ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (RuntimeException e) {
            log.warn("查询最近{}分钟DQ隔离来源摘要失败: reason={}", safeMinutes, failureReason(e));
            throw new ClickHouseQueryException("queryDqQuarantineExchangeSummary", e);
        }
    }

    List<Map<String, Object>> queryDqQuarantineSymbolSummaryByRecentMinutes(
            int recentMinutes,
            String exchange,
            int limit) {
        int safeMinutes = Math.max(1, Math.min(recentMinutes, 24 * 60));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcMinutesAgo(safeMinutes);
        if (exchange == null || exchange.isBlank()) {
            return List.of();
        }
        String sql = "SELECT std_symbol, count() AS rejected_count, " +
                "avg(dq_score) AS avg_rejected_dq_score, " +
                "min(dq_score) AS min_rejected_dq_score, " +
                "max(quarantined_at) AS latest_quarantined_at " +
                "FROM ads_dq_event_quarantine FINAL " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "AND upper(exchange) = upper(?) " +
                "GROUP BY std_symbol " +
                "ORDER BY rejected_count DESC, avg_rejected_dq_score ASC, std_symbol ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(recentCutoff), exchange.trim(), safeLimit);
        } catch (RuntimeException e) {
            log.warn("查询最近{}分钟DQ隔离交易对摘要失败: exchange={}, reason={}",
                    safeMinutes, exchange, failureReason(e));
            throw new ClickHouseQueryException("queryDqQuarantineSymbolSummaryByRecentMinutes", e);
        }
    }

    List<Map<String, Object>> queryDqQuarantineEvents(String symbol, String exchange, String reasonCode, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT exchange, source_symbol, std_symbol, event_time, quarantined_at, " +
                "trade_id, side, price, qty, quote_qty, latency_ms, dq_score, reason_code, reason_detail, stage " +
                "FROM ads_dq_event_quarantine FINAL WHERE 1=1 ");
        List<Object> params = new ArrayList<>();

        String normalizedSymbol = normalizeNullableSymbol(symbol);
        if (normalizedSymbol != null) {
            sql.append("AND std_symbol = ? ");
            params.add(normalizedSymbol);
        }
        if (exchange != null && !exchange.isBlank()) {
            // 隔离事件的交易所为小写，筛选大小写不敏感
            sql.append("AND lower(exchange) = lower(?) ");
            params.add(exchange.trim());
        }
        if (reasonCode != null && !reasonCode.isBlank()) {
            sql.append("AND reason_code = ? ");
            params.add(reasonCode.trim());
        }
        sql.append("ORDER BY quarantined_at DESC LIMIT ?");
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (RuntimeException e) {
            log.warn("查询DQ隔离事件明细失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryDqQuarantineEvents", e);
        }
    }

    /**
     * 跨源可疑事件明细。
     * <p>ReplacingMergeTree 合并异步，用 {@code LIMIT 1 BY event_id} 去合并前重复行；
     * suspect_source 存原始大小写（如 'Binance'），过滤用 upper() 双侧匹配。</p>
     */
    List<Map<String, Object>> querySuspectEvents(String symbol, String source,
            double minSigma, int recentHours, int limit) {
        int safeLimit = Math.max(10, Math.min(limit, 500));
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        double safeMinSigma = Math.max(0.0, Math.min(minSigma, 100.0));
        LocalDateTime cutoff = utcMinutesAgo(safeHours * 60);

        StringBuilder sql = new StringBuilder(
                "SELECT event_id, timestamp AS event_time, symbol, suspect_source AS source, " +
                "source_median, consensus_median, deviation, stddev, deviation_sigma " +
                "FROM ads_dq_suspect_events FINAL WHERE timestamp >= toDateTime(?) " +
                "AND deviation_sigma >= ? ");
        List<Object> params = new ArrayList<>();
        params.add(toClickHouseDateTime(cutoff));
        params.add(safeMinSigma);

        String normalizedSymbol = normalizeNullableSymbol(symbol);
        if (normalizedSymbol != null) {
            sql.append("AND symbol = ? ");
            params.add(normalizedSymbol);
        }
        if (source != null && !source.isBlank()) {
            sql.append("AND upper(suspect_source) = upper(?) ");
            params.add(source.trim());
        }
        sql.append("ORDER BY timestamp DESC LIMIT 1 BY event_id LIMIT ?").append(FINAL_FILTER_SETTINGS);
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (RuntimeException e) {
            log.warn("查询跨源可疑事件明细失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("querySuspectEvents", e);
        }
    }

    /** 跨源可疑事件总览（uniqExact 防 ReplacingMergeTree 重复计数）。 */
    Map<String, Object> querySuspectSummary(String symbol, String source, double minSigma, int recentHours) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        double safeMinSigma = Math.max(0.0, Math.min(minSigma, 100.0));
        LocalDateTime cutoff = utcMinutesAgo(safeHours * 60);

        StringBuilder sql = new StringBuilder(
                "SELECT uniqExact(event_id) AS total_events, " +
                "uniqExact(symbol) AS affected_symbols, " +
                "uniqExact(suspect_source) AS affected_sources, " +
                "max(deviation_sigma) AS max_deviation_sigma, " +
                "avg(deviation_sigma) AS avg_deviation_sigma, " +
                "max(timestamp) AS latest_event_at " +
                "FROM ads_dq_suspect_events FINAL WHERE timestamp >= toDateTime(?) " +
                "AND deviation_sigma >= ? ");
        List<Object> params = new ArrayList<>();
        params.add(toClickHouseDateTime(cutoff));
        params.add(safeMinSigma);

        String normalizedSymbol = normalizeNullableSymbol(symbol);
        if (normalizedSymbol != null) {
            sql.append("AND symbol = ? ");
            params.add(normalizedSymbol);
        }
        if (source != null && !source.isBlank()) {
            sql.append("AND upper(suspect_source) = upper(?) ");
            params.add(source.trim());
        }
        sql.append(FINAL_FILTER_SETTINGS);
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            if (rows.isEmpty()) return Map.of();
            Map<String, Object> row = new LinkedHashMap<>(rows.getFirst());
            if (toLongValue(row.get("total_events")) == 0) {
                row.put("latest_event_at", null);
                row.put("max_deviation_sigma", null);
                row.put("avg_deviation_sigma", null);
            } else {
                sanitizeFiniteDouble(row, "max_deviation_sigma");
                sanitizeFiniteDouble(row, "avg_deviation_sigma");
            }
            return row;
        } catch (RuntimeException e) {
            log.warn("查询跨源可疑事件总览失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("querySuspectSummary", e);
        }
    }

    /** 按可疑源聚合（供工作台芯片行）。 */
    List<Map<String, Object>> querySuspectSourceSummary(String symbol, double minSigma, int recentHours, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 20));
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        double safeMinSigma = Math.max(0.0, Math.min(minSigma, 100.0));
        LocalDateTime cutoff = utcMinutesAgo(safeHours * 60);

        StringBuilder sql = new StringBuilder(
                "SELECT suspect_source, uniqExact(event_id) AS event_count, " +
                "uniqExact(symbol) AS affected_symbols, " +
                "max(deviation_sigma) AS max_deviation_sigma, " +
                "avg(deviation_sigma) AS avg_deviation_sigma, " +
                "max(timestamp) AS latest_event_at " +
                "FROM ads_dq_suspect_events FINAL WHERE timestamp >= toDateTime(?) " +
                "AND deviation_sigma >= ? ");
        List<Object> params = new ArrayList<>();
        params.add(toClickHouseDateTime(cutoff));
        params.add(safeMinSigma);

        String normalizedSymbol = normalizeNullableSymbol(symbol);
        if (normalizedSymbol != null) {
            sql.append("AND symbol = ? ");
            params.add(normalizedSymbol);
        }
        sql.append("GROUP BY suspect_source ORDER BY event_count DESC, suspect_source ASC LIMIT ?")
                .append(FINAL_FILTER_SETTINGS);
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (RuntimeException e) {
            log.warn("查询跨源可疑事件按源聚合失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("querySuspectSourceSummary", e);
        }
    }

    private String failureReason(Exception e) {
        return e == null ? "UnknownException" : e.getClass().getSimpleName();
    }

    private Map<String, Object> sanitizeDqAggregateRow(
            List<Map<String, Object>> rows, String countKey, List<String> otherCountKeys) {
        if (rows.size() != 1 || rows.getFirst() == null) {
            throw new DataRetrievalFailureException("DQ quarantine aggregate must contain one row");
        }
        Map<String, Object> sanitized = new LinkedHashMap<>(rows.getFirst());
        long count = toLongValue(sanitized.get(countKey));
        sanitized.put(countKey, count);
        for (String key : otherCountKeys) {
            sanitized.put(key, toLongValue(sanitized.get(key)));
        }
        if (count == 0) {
            sanitized.put("latest_quarantined_at", null);
            sanitized.put("avg_rejected_dq_score", null);
            sanitized.put("min_rejected_dq_score", null);
        } else {
            sanitizeFiniteDouble(sanitized, "avg_rejected_dq_score");
            sanitizeFiniteDouble(sanitized, "min_rejected_dq_score");
        }
        return sanitized;
    }

    private void sanitizeFiniteDouble(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value == null) {
            return;
        }
        double numeric;
        if (value instanceof Number number) {
            numeric = number.doubleValue();
        } else {
            try {
                numeric = Double.parseDouble(String.valueOf(value));
            } catch (NumberFormatException e) {
                row.put(key, null);
                return;
            }
        }
        if (!Double.isFinite(numeric)) {
            row.put(key, null);
        }
    }

    private long toLongValue(Object value) {
        Long parsed = MonitoringUtils.toNullableLong(value);
        if (parsed == null || parsed < 0) {
            throw new DataRetrievalFailureException("DQ aggregate count is missing or invalid");
        }
        return parsed;
    }

    private String normalizeNullableSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        return SymbolUtils.normalizeSymbol(symbol);
    }

    private LocalDateTime utcHoursAgo(int hours) {
        return DateTimeUtil.nowUtc().minusHours(Math.max(0, hours)).truncatedTo(ChronoUnit.SECONDS);
    }

    private LocalDateTime utcMinutesAgo(int minutes) {
        return DateTimeUtil.nowUtc().minusMinutes(Math.max(0, minutes)).truncatedTo(ChronoUnit.SECONDS);
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }
}
