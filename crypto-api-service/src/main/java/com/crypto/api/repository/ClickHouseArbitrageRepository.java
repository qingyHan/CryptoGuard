package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
class ClickHouseArbitrageRepository {

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    ClickHouseArbitrageRepository(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    Map<String, Object> queryArbitrageSummary(int recentHours) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        LocalDateTime last24HoursCutoff = utcHoursAgo(24);
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT count() AS total_alerts, " +
                "countIf(detected_at >= toDateTime(?)) AS alerts_last_24h, " +
                "uniqExact(symbol) AS active_symbols, " +
                "max(detected_at) AS latest_detected_at, " +
                "avg(spread_pct) * 100 AS avg_spread_pct, " +
                "max(spread_pct) * 100 AS max_spread_pct, " +
                "avg(duration_ms) AS avg_duration_ms, " +
                "max(duration_ms) AS max_duration_ms " +
                "FROM ads_arbitrage_alerts FINAL " +
                "WHERE detected_at >= toDateTime(?)";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(last24HoursCutoff), toClickHouseDateTime(recentCutoff));
            return rows.isEmpty() ? Map.of() : rows.getFirst();
        } catch (Exception e) {
            log.warn("查询套利摘要失败: {}", failureReason(e));
            throw new ClickHouseQueryException("queryArbitrageSummary", e);
        }
    }

    List<Map<String, Object>> queryArbitrageSymbolSummary(int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT symbol, count() AS alert_count, " +
                "avg(spread_pct) * 100 AS avg_spread_pct, " +
                "max(spread_pct) * 100 AS max_spread_pct, " +
                "max(detected_at) AS latest_detected_at " +
                "FROM ads_arbitrage_alerts FINAL " +
                "WHERE detected_at >= toDateTime(?) " +
                "GROUP BY symbol " +
                "ORDER BY alert_count DESC, max_spread_pct DESC, symbol ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (Exception e) {
            log.warn("查询套利活跃交易对摘要失败: {}", failureReason(e));
            throw new ClickHouseQueryException("queryArbitrageSymbolSummary", e);
        }
    }

    List<Map<String, Object>> queryArbitrageRouteSummary(int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT concat(low_exchange, ' -> ', high_exchange) AS route, " +
                "low_exchange, high_exchange, count() AS alert_count, " +
                "avg(spread_pct) * 100 AS avg_spread_pct, " +
                "max(spread_pct) * 100 AS max_spread_pct, " +
                "max(detected_at) AS latest_detected_at " +
                "FROM ads_arbitrage_alerts FINAL " +
                "WHERE detected_at >= toDateTime(?) " +
                "GROUP BY low_exchange, high_exchange " +
                "ORDER BY alert_count DESC, max_spread_pct DESC, route ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (Exception e) {
            log.warn("查询套利路线摘要失败: {}", failureReason(e));
            throw new ClickHouseQueryException("queryArbitrageRouteSummary", e);
        }
    }

    List<Map<String, Object>> queryArbitrageAlerts(
            String symbol,
            String exchange,
            Double minSpreadPct,
            int recentHours,
            int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 500));
        double safeMinSpreadPct = minSpreadPct == null ? 0.0d : Math.max(minSpreadPct, 0.0d);
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);

        StringBuilder sql = new StringBuilder("SELECT symbol, detected_at, " +
                "concat(low_exchange, ' -> ', high_exchange) AS route, " +
                "high_exchange, high_price, low_exchange, low_price, spread, " +
                "spread_pct * 100 AS spread_pct, duration_ms, exchange_count " +
                "FROM ads_arbitrage_alerts FINAL WHERE detected_at >= toDateTime(?) ");
        List<Object> params = new ArrayList<>();
        params.add(toClickHouseDateTime(recentCutoff));

        String normalizedSymbol = normalizeNullableSymbol(symbol);
        if (normalizedSymbol != null) {
            sql.append("AND symbol = ? ");
            params.add(normalizedSymbol);
        }
        if (exchange != null && !exchange.isBlank()) {
            // FR-40：采集端写小写交易所，筛选大小写不敏感
            sql.append("AND (lower(high_exchange) = lower(?) OR lower(low_exchange) = lower(?)) ");
            params.add(exchange.trim());
            params.add(exchange.trim());
        }
        if (safeMinSpreadPct > 0.0d) {
            sql.append("AND spread_pct >= ? ");
            params.add(safeMinSpreadPct / 100.0d);
        }

        sql.append("ORDER BY detected_at DESC, spread_pct DESC LIMIT ?");
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (Exception e) {
            log.warn("查询套利明细失败: {}", failureReason(e));
            throw new ClickHouseQueryException("queryArbitrageAlerts", e);
        }
    }

    private static String failureReason(Throwable cause) {
        return cause == null ? "UnknownCause" : cause.getClass().getSimpleName();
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

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }
}
