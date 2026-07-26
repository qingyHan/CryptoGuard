package com.crypto.api.repository;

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

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    ClickHouseDqRepository(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    List<Map<String, Object>> queryDqMetrics(int limit) {
        String sql = "SELECT ts, avg_score, missing_rate, outlier_rate, coverage, total_events, outliers " +
                "FROM ads_dq_metrics_1m ORDER BY ts DESC LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, limit);
        } catch (Exception e) {
            log.warn("查询DQ指标失败: reason={}", failureReason(e));
            return List.of();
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
                "FROM ads_dq_event_quarantine " +
                "WHERE quarantined_at >= toDateTime(?)";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(last24HoursCutoff), toClickHouseDateTime(recentCutoff));
            return rows.isEmpty() ? Map.of() : sanitizeDqAggregateRow(rows.getFirst(), "total_quarantined");
        } catch (Exception e) {
            log.warn("查询DQ隔离摘要失败: reason={}", failureReason(e));
            return Map.of();
        }
    }

    List<Map<String, Object>> queryDqQuarantineReasonSummary(int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT reason_code, count() AS rejected_count, " +
                "uniqExact(std_symbol) AS affected_symbols, " +
                "max(quarantined_at) AS latest_quarantined_at " +
                "FROM ads_dq_event_quarantine " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "GROUP BY reason_code " +
                "ORDER BY rejected_count DESC, reason_code ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (Exception e) {
            log.warn("查询DQ隔离原因摘要失败: reason={}", failureReason(e));
            return List.of();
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
                "FROM ads_dq_event_quarantine " +
                "WHERE quarantined_at >= toDateTime(?)";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(recentCutoff));
            return rows.isEmpty() ? Map.of() : sanitizeDqAggregateRow(rows.getFirst(), "recent_quarantined");
        } catch (Exception e) {
            log.warn("查询最近{}分钟DQ隔离摘要失败: reason={}", safeMinutes, failureReason(e));
            return Map.of();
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
                "FROM ads_dq_event_quarantine " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "GROUP BY reason_code " +
                "ORDER BY rejected_count DESC, reason_code ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (Exception e) {
            log.warn("查询最近{}分钟DQ隔离原因摘要失败: reason={}", safeMinutes, failureReason(e));
            return List.of();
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
                "FROM ads_dq_event_quarantine " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "GROUP BY exchange " +
                "ORDER BY rejected_count DESC, exchange ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (Exception e) {
            log.warn("查询最近{}分钟DQ隔离来源摘要失败: reason={}", safeMinutes, failureReason(e));
            return List.of();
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
                "FROM ads_dq_event_quarantine " +
                "WHERE quarantined_at >= toDateTime(?) " +
                "AND upper(exchange) = upper(?) " +
                "GROUP BY std_symbol " +
                "ORDER BY rejected_count DESC, avg_rejected_dq_score ASC, std_symbol ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(recentCutoff), exchange.trim(), safeLimit);
        } catch (Exception e) {
            log.warn("查询最近{}分钟DQ隔离交易对摘要失败: exchange={}, reason={}",
                    safeMinutes, exchange, failureReason(e));
            return List.of();
        }
    }

    List<Map<String, Object>> queryDqQuarantineEvents(String symbol, String exchange, String reasonCode, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT exchange, source_symbol, std_symbol, event_time, quarantined_at, " +
                "trade_id, side, price, qty, quote_qty, latency_ms, dq_score, reason_code, reason_detail, stage " +
                "FROM ads_dq_event_quarantine WHERE 1=1 ");
        List<Object> params = new ArrayList<>();

        String normalizedSymbol = normalizeNullableSymbol(symbol);
        if (normalizedSymbol != null) {
            sql.append("AND std_symbol = ? ");
            params.add(normalizedSymbol);
        }
        if (exchange != null && !exchange.isBlank()) {
            sql.append("AND exchange = ? ");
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
        } catch (Exception e) {
            log.warn("查询DQ隔离事件明细失败: reason={}", failureReason(e));
            return List.of();
        }
    }

    private String failureReason(Exception e) {
        return e == null ? "UnknownException" : e.getClass().getSimpleName();
    }

    private Map<String, Object> sanitizeDqAggregateRow(Map<String, Object> row, String countKey) {
        if (row == null || row.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> sanitized = new LinkedHashMap<>(row);
        long count = toLongValue(sanitized.get(countKey));
        if (count <= 0) {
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
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0L;
        }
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
