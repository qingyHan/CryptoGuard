package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.lang.NonNull;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
class ClickHouseKlineRepository {

    private static final String CANONICAL_KLINE_1M_TABLE = "dws_kline_1m";
    private static final String CANONICAL_KLINE_5M_TABLE = "dws_kline_5m";
    private static final String CANONICAL_KLINE_15M_TABLE = "dws_kline_15m";
    private static final String CANONICAL_KLINE_1H_TABLE = "dws_kline_1h";
    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final int DEFAULT_QUERY_LIMIT = 10_000;
    private static final int MAX_QUERY_LIMIT = 50_000;

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final boolean canonicalStrictMode;

    ClickHouseKlineRepository(JdbcTemplate clickHouseJdbcTemplate) {
        this(clickHouseJdbcTemplate, false);
    }

    ClickHouseKlineRepository(JdbcTemplate clickHouseJdbcTemplate, boolean canonicalStrictMode) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.canonicalStrictMode = canonicalStrictMode;
    }

    boolean supportsCanonicalKlineInterval(String interval) {
        return resolveCanonicalKlineSpec(interval) != null;
    }

    List<KlineData> queryKlineData(String symbol, String interval,
            LocalDateTime startTime, LocalDateTime endTime, Integer limit) {
        String dbSymbol = normalizeSymbol(symbol);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT symbol, `interval`, open_time, close_time, open, high, low, close, ")
                .append("volume, quote_volume, trades, insert_time ")
                .append("FROM kline_data ")
                .append("WHERE symbol = ? AND `interval` = ? ");

        if (startTime != null) {
            sql.append("AND open_time >= toDateTime(?) ");
        }
        if (endTime != null) {
            sql.append("AND open_time <= toDateTime(?) ");
        }

        sql.append("ORDER BY open_time DESC ");

        int effectiveLimit = safeLimit(limit);
        sql.append("LIMIT ?");

        try {
            List<Object> paramList = new ArrayList<>();
            paramList.add(dbSymbol);
            paramList.add(interval);
            if (startTime != null) paramList.add(toClickHouseDateTime(startTime));
            if (endTime != null) paramList.add(toClickHouseDateTime(endTime));
            paramList.add(effectiveLimit);

            @SuppressWarnings("null")
            List<KlineData> result = clickHouseJdbcTemplate.query(
                    sql.toString(),
                    new KlineDataRowMapper(),
                    paramList.toArray());
            log.debug("查询K线数据：交易对={}，周期={}，返回{}条 (effectiveLimit={})",
                    dbSymbol, interval, result.size(), effectiveLimit);
            return result;
        } catch (Exception e) {
            throw new ClickHouseQueryException("queryKlineData", e);
        }
    }

    List<KlineData> queryCanonicalKlineData(String symbol, String interval,
            LocalDateTime startTime, LocalDateTime endTime, Integer limit) {
        CanonicalKlineSpec spec = resolveCanonicalKlineSpec(interval);
        if (spec == null) {
            return queryKlineData(symbol, interval, startTime, endTime, limit);
        }

        String dbSymbol = normalizeSymbol(symbol);
        StringBuilder where = new StringBuilder("WHERE std_symbol = ? ");

        if (startTime != null) {
            where.append("AND open_time >= toDateTime(?) ");
        }
        if (endTime != null) {
            where.append("AND open_time <= toDateTime(?) ");
        }

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT std_symbol AS symbol, open_time, close_time, open, high, low, close, ")
                .append("volume, quote_volume, trades, close_time AS insert_time ")
                .append("FROM (")
                .append(canonicalLatestVersionSubquery(spec.tableName(), where.toString()))
                .append(") ");

        sql.append("ORDER BY open_time DESC ");
        if (limit != null && limit > 0) {
            sql.append("LIMIT ?");
        }

        try {
            List<Object> paramList = new ArrayList<>();
            paramList.add(dbSymbol);
            if (startTime != null) paramList.add(toClickHouseDateTime(startTime));
            if (endTime != null) paramList.add(toClickHouseDateTime(endTime));
            if (limit != null && limit > 0) paramList.add(limit);

            @SuppressWarnings("null")
            List<KlineData> result = clickHouseJdbcTemplate.query(
                    sql.toString(),
                    new CanonicalKlineDataRowMapper(spec.interval()),
                    paramList.toArray());
            log.debug("查询canonical K线数据：交易对={}，周期={}，返回{}条", dbSymbol, spec.interval(), result.size());
            return result;
        } catch (Exception e) {
            failIfCanonicalStrict("canonical.kline.range", e);
            log.warn("查询canonical K线数据失败，回退legacy表：symbol={}, interval={}, err={}",
                    dbSymbol, spec.interval(), failureReason(e));
            return queryKlineData(symbol, interval, startTime, endTime, limit);
        }
    }

    KlineData queryLatestKline(String symbol, String interval) {
        String dbSymbol = normalizeSymbol(symbol);
        String sql = "SELECT symbol, `interval`, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, insert_time " +
                "FROM kline_data " +
                "WHERE symbol = ? AND `interval` = ? " +
                "ORDER BY open_time DESC LIMIT 1";

        try {
            List<KlineData> result = clickHouseJdbcTemplate.query(sql, new KlineDataRowMapper(),
                    dbSymbol, interval);
            return result.isEmpty() ? null : result.get(0);
        } catch (Exception e) {
            log.error("从ClickHouse查询最新K线数据失败：err={}", failureReason(e));
            return null;
        }
    }

    KlineData queryLatestCanonicalKline(String symbol, String interval) {
        CanonicalKlineSpec spec = resolveCanonicalKlineSpec(interval);
        if (spec == null) {
            return queryLatestKline(symbol, interval);
        }

        String dbSymbol = normalizeSymbol(symbol);
        String sql = "SELECT std_symbol AS symbol, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, close_time AS insert_time " +
                "FROM (" + canonicalLatestVersionSubquery(
                        spec.tableName(), "WHERE std_symbol = ?") + ") " +
                "ORDER BY open_time DESC LIMIT 1";

        try {
            List<KlineData> result = clickHouseJdbcTemplate.query(
                    sql,
                    new CanonicalKlineDataRowMapper(spec.interval()),
                    dbSymbol);
            return result.isEmpty() ? null : result.get(0);
        } catch (Exception e) {
            failIfCanonicalStrict("canonical.kline.latest", e);
            log.warn("查询canonical最新K线失败，回退legacy表：symbol={}, interval={}, err={}",
                    dbSymbol, spec.interval(), failureReason(e));
            return queryLatestKline(symbol, interval);
        }
    }

    Map<String, KlineData> queryLatestKlinesBatch(List<String> symbols, String interval) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        if (normalizedSymbols.isEmpty() || interval == null || interval.isBlank()) {
            return Map.of();
        }

        String sql = "SELECT " +
                "symbol, " +
                "any(`interval`) as interval, " +
                "max(open_time) as open_time, " +
                "argMax(close_time, open_time) as close_time, " +
                "argMax(open, open_time) as open, " +
                "argMax(high, open_time) as high, " +
                "argMax(low, open_time) as low, " +
                "argMax(close, open_time) as close, " +
                "argMax(volume, open_time) as volume, " +
                "argMax(quote_volume, open_time) as quote_volume, " +
                "argMax(trades, open_time) as trades, " +
                "argMax(insert_time, open_time) as insert_time " +
                "FROM kline_data " +
                "WHERE symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                "AND `interval` = ? " +
                "GROUP BY symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(interval);
            Map<String, KlineData> rows = clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, KlineData> result = new LinkedHashMap<>();
                KlineDataRowMapper rowMapper = new KlineDataRowMapper();
                while (rs.next()) {
                    KlineData kline = rowMapper.mapRow(rs, rs.getRow());
                    result.put(kline.getSymbol(), kline);
                }
                return result;
            }, params.toArray());

            return orderByRequestedSymbols(normalizedSymbols, rows);
        } catch (Exception e) {
            log.warn("从ClickHouse批量查询最新K线数据失败：interval={}, err={}", interval, failureReason(e));
            return Map.of();
        }
    }

    Map<String, KlineData> queryLatestCanonicalKlinesBatch(List<String> symbols, String interval) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        CanonicalKlineSpec spec = resolveCanonicalKlineSpec(interval);
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        if (spec == null) {
            return queryLatestKlinesBatch(normalizedSymbols, interval);
        }

        String sql = "SELECT " +
                "std_symbol AS symbol, " +
                "max(open_time) as open_time, " +
                "argMax(close_time, open_time) as close_time, " +
                "argMax(open, open_time) as open, " +
                "argMax(high, open_time) as high, " +
                "argMax(low, open_time) as low, " +
                "argMax(close, open_time) as close, " +
                "argMax(volume, open_time) as volume, " +
                "argMax(quote_volume, open_time) as quote_volume, " +
                "argMax(trades, open_time) as trades, " +
                "argMax(close_time, open_time) as insert_time " +
                "FROM (" + canonicalLatestVersionSubquery(
                        spec.tableName(),
                        "WHERE std_symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ")") + ") " +
                "GROUP BY std_symbol";

        try {
            Map<String, KlineData> rows = clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, KlineData> result = new LinkedHashMap<>();
                CanonicalKlineDataRowMapper rowMapper = new CanonicalKlineDataRowMapper(spec.interval());
                while (rs.next()) {
                    KlineData kline = rowMapper.mapRow(rs, rs.getRow());
                    result.put(kline.getSymbol(), kline);
                }
                return result;
            }, normalizedSymbols.toArray());

            return orderByRequestedSymbols(normalizedSymbols, rows);
        } catch (Exception e) {
            failIfCanonicalStrict("canonical.kline.latestBatch", e);
            log.warn("批量查询canonical最新K线失败，回退legacy表：interval={}, err={}",
                    spec.interval(), failureReason(e));
            return queryLatestKlinesBatch(normalizedSymbols, interval);
        }
    }

    KlineData queryKlineByTimeOffset(String symbol, String interval, int minutesOffset) {
        String dbSymbol = normalizeSymbol(symbol);
        LocalDateTime cutoff = utcMinutesAgo(minutesOffset);
        String sql = "SELECT symbol, `interval`, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, insert_time " +
                "FROM kline_data " +
                "WHERE symbol = ? AND `interval` = ? " +
                "AND open_time <= toDateTime(?) " +
                "ORDER BY open_time DESC LIMIT 1";

        try {
            List<KlineData> result = clickHouseJdbcTemplate.query(sql, new KlineDataRowMapper(),
                    dbSymbol, interval, toClickHouseDateTime(cutoff));
            return result.isEmpty() ? null : result.get(0);
        } catch (Exception e) {
            log.error("查询{}分钟前K线数据失败：symbol={}, err={}", minutesOffset, dbSymbol, failureReason(e));
            return null;
        }
    }

    BigDecimal getOpenPriceBefore(String symbol, int minutes) {
        String dbSymbol = normalizeSymbol(symbol);
        LocalDateTime cutoff = utcMinutesAgo(minutes);
        String sql = "SELECT argMin(open, open_time) as open_price " +
                "FROM kline_data " +
                "WHERE symbol = ? AND `interval` = '1m' " +
                "AND open_time >= toDateTime(?)";

        try {
            return clickHouseJdbcTemplate.queryForObject(
                    sql, BigDecimal.class, dbSymbol, toClickHouseDateTime(cutoff));
        } catch (Exception e) {
            log.warn("获取{}分钟前价格失败: symbol={}, err={}", minutes, dbSymbol, failureReason(e));
            return null;
        }
    }

    BigDecimal getCanonicalOpenPriceBefore(String symbol, int minutes) {
        String normalizedSymbol = normalizeSymbol(symbol);
        return getCanonicalOpenPriceBeforeBatch(List.of(normalizedSymbol), minutes).get(normalizedSymbol);
    }

    Map<String, Object> query24hStatistics(String symbol) {
        String dbSymbol = normalizeSymbol(symbol);
        LocalDateTime cutoff = utcHoursAgo(24);
        String sql = "SELECT " +
                "max(high) as high_24h, " +
                "min(low) as low_24h, " +
                "sum(volume) as volume_24h, " +
                "sum(quote_volume) as quote_volume_24h, " +
                "argMin(open, open_time) as open_24h, " +
                "count(*) as kline_count " +
                "FROM kline_data " +
                "WHERE symbol = ? AND `interval` = '1m' " +
                "AND open_time >= toDateTime(?)";

        try {
            return clickHouseJdbcTemplate.queryForMap(sql, dbSymbol, toClickHouseDateTime(cutoff));
        } catch (Exception e) {
            log.error("从ClickHouse查询24小时统计数据失败：err={}", failureReason(e));
            return Map.of();
        }
    }

    Map<String, Map<String, Object>> query24hStatisticsBatch(List<String> symbols) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        LocalDateTime cutoff = utcHoursAgo(24);

        String sql = "SELECT " +
                "symbol, " +
                "max(high) as high_24h, " +
                "min(low) as low_24h, " +
                "sum(volume) as volume_24h, " +
                "sum(quote_volume) as quote_volume_24h, " +
                "argMin(open, open_time) as open_24h, " +
                "count(*) as kline_count " +
                "FROM kline_data " +
                "WHERE symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                "AND `interval` = '1m' " +
                "AND open_time >= toDateTime(?) " +
                "GROUP BY symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(toClickHouseDateTime(cutoff));
            return clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, Map<String, Object>> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString("symbol"), read24hStatisticsRow(rs));
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            log.error("从ClickHouse批量查询24小时统计数据失败：err={}", failureReason(e));
            return Map.of();
        }
    }

    Map<String, Map<String, Object>> queryCanonical24hStatisticsBatch(List<String> symbols) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        LocalDateTime cutoff = utcHoursAgo(24);

        String sql = "SELECT " +
                "std_symbol AS symbol, " +
                "max(high) as high_24h, " +
                "min(low) as low_24h, " +
                "sum(volume) as volume_24h, " +
                "sum(quote_volume) as quote_volume_24h, " +
                "argMin(open, open_time) as open_24h, " +
                "count(*) as kline_count " +
                "FROM (" + canonicalLatestVersionSubquery(
                        CANONICAL_KLINE_1M_TABLE,
                        "WHERE std_symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                                "AND open_time >= toDateTime(?)") + ") " +
                "GROUP BY std_symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(toClickHouseDateTime(cutoff));
            return clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, Map<String, Object>> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString("symbol"), read24hStatisticsRow(rs));
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            failIfCanonicalStrict("canonical.kline.statistics24h", e);
            log.warn("查询canonical 24h统计失败，回退legacy表：err={}", failureReason(e));
            return query24hStatisticsBatch(normalizedSymbols);
        }
    }

    Map<String, BigDecimal> getOpenPriceBeforeBatch(List<String> symbols, int minutes) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        LocalDateTime cutoff = utcMinutesAgo(minutes);

        String sql = "SELECT " +
                "symbol, " +
                "argMin(open, open_time) as open_price " +
                "FROM kline_data " +
                "WHERE symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                "AND `interval` = '1m' " +
                "AND open_time >= toDateTime(?) " +
                "GROUP BY symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(toClickHouseDateTime(cutoff));
            return clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, BigDecimal> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString("symbol"), rs.getBigDecimal("open_price"));
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            log.warn("批量获取{}分钟前价格失败: err={}", minutes, failureReason(e));
            return Map.of();
        }
    }

    Map<String, BigDecimal> getCanonicalOpenPriceBeforeBatch(List<String> symbols, int minutes) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        LocalDateTime cutoff = utcMinutesAgo(minutes);

        String sql = "SELECT " +
                "std_symbol AS symbol, " +
                "argMin(open, open_time) as open_price " +
                "FROM (" + canonicalLatestVersionSubquery(
                        CANONICAL_KLINE_1M_TABLE,
                        "WHERE std_symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                                "AND open_time >= toDateTime(?)") + ") " +
                "GROUP BY std_symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(toClickHouseDateTime(cutoff));
            return clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, BigDecimal> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString("symbol"), rs.getBigDecimal("open_price"));
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            failIfCanonicalStrict("canonical.kline.openBefore", e);
            log.warn("批量获取canonical {}分钟前价格失败，回退legacy表：err={}", minutes, failureReason(e));
            return getOpenPriceBeforeBatch(normalizedSymbols, minutes);
        }
    }

    private void failIfCanonicalStrict(String operation, Exception failure) {
        if (canonicalStrictMode) {
            throw new ClickHouseQueryException(operation,
                    "Canonical Kline strict mode rejected legacy fallback", failure);
        }
    }

    private static String failureReason(Throwable cause) {
        return cause == null ? "UnknownCause" : cause.getClass().getSimpleName();
    }

    private static int safeLimit(Integer limit) {
        int value = (limit == null || limit <= 0) ? DEFAULT_QUERY_LIMIT : limit;
        return Math.min(value, MAX_QUERY_LIMIT);
    }

    private static Map<String, KlineData> orderByRequestedSymbols(
            List<String> normalizedSymbols,
            Map<String, KlineData> rows) {
        Map<String, KlineData> ordered = new LinkedHashMap<>();
        for (String symbol : normalizedSymbols) {
            KlineData latest = rows.get(symbol);
            if (latest != null) {
                ordered.put(symbol, latest);
            }
        }
        return ordered;
    }

    private String normalizeSymbol(String symbol) {
        return SymbolUtils.normalizeSymbol(symbol);
    }

    private List<String> normalizeSymbols(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        return symbols.stream()
                .map(this::normalizeSymbol)
                .filter(Objects::nonNull)
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .toList();
    }

    private String buildInClausePlaceholders(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }

    /**
     * ReplacingMergeTree 的后台合并是异步的。查询先按业务键和 updated_at 取最新版本，
     * 避免重放产生的旧行进入 latest、24h 聚合和开盘价计算；同时避免对大范围查询使用 FINAL。
     */
    private static String canonicalLatestVersionSubquery(String tableName, String whereClause) {
        return "SELECT std_symbol, open_time, " +
                "argMax(close_time, updated_at) AS close_time, " +
                "argMax(open, updated_at) AS open, " +
                "argMax(high, updated_at) AS high, " +
                "argMax(low, updated_at) AS low, " +
                "argMax(close, updated_at) AS close, " +
                "argMax(volume, updated_at) AS volume, " +
                "argMax(quote_volume, updated_at) AS quote_volume, " +
                "argMax(trades, updated_at) AS trades " +
                "FROM " + tableName + " " + whereClause + " " +
                "GROUP BY std_symbol, open_time";
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }

    private LocalDateTime utcHoursAgo(int hours) {
        return DateTimeUtil.nowUtc().minusHours(Math.max(0, hours)).truncatedTo(ChronoUnit.SECONDS);
    }

    private LocalDateTime utcMinutesAgo(int minutes) {
        return DateTimeUtil.nowUtc().minusMinutes(Math.max(0, minutes)).truncatedTo(ChronoUnit.SECONDS);
    }

    private static Map<String, Object> read24hStatisticsRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("high_24h", rs.getBigDecimal("high_24h"));
        row.put("low_24h", rs.getBigDecimal("low_24h"));
        row.put("volume_24h", rs.getBigDecimal("volume_24h"));
        row.put("quote_volume_24h", rs.getBigDecimal("quote_volume_24h"));
        row.put("open_24h", rs.getBigDecimal("open_24h"));
        row.put("kline_count", rs.getLong("kline_count"));
        return row;
    }

    private CanonicalKlineSpec resolveCanonicalKlineSpec(String interval) {
        if (interval == null || interval.isBlank()) {
            return null;
        }
        return switch (interval.trim()) {
            case "1m" -> new CanonicalKlineSpec(CANONICAL_KLINE_1M_TABLE, "1m");
            case "5m" -> new CanonicalKlineSpec(CANONICAL_KLINE_5M_TABLE, "5m");
            case "15m" -> new CanonicalKlineSpec(CANONICAL_KLINE_15M_TABLE, "15m");
            case "1h" -> new CanonicalKlineSpec(CANONICAL_KLINE_1H_TABLE, "1h");
            default -> null;
        };
    }

    private static class KlineDataRowMapper implements RowMapper<KlineData> {
        @Override
        public KlineData mapRow(@NonNull ResultSet rs, int rowNum) throws SQLException {
            return KlineData.builder()
                    .symbol(rs.getString("symbol"))
                    .interval(rs.getString("interval"))
                    .openTime(rs.getObject("open_time", LocalDateTime.class))
                    .closeTime(rs.getObject("close_time", LocalDateTime.class))
                    .open(rs.getBigDecimal("open"))
                    .high(rs.getBigDecimal("high"))
                    .low(rs.getBigDecimal("low"))
                    .close(rs.getBigDecimal("close"))
                    .volume(rs.getBigDecimal("volume"))
                    .quoteVolume(rs.getBigDecimal("quote_volume"))
                    .trades(rs.getInt("trades"))
                    .insertTime(rs.getObject("insert_time", LocalDateTime.class))
                    .build();
        }
    }

    private static class CanonicalKlineDataRowMapper implements RowMapper<KlineData> {
        private final String interval;

        private CanonicalKlineDataRowMapper(String interval) {
            this.interval = interval;
        }

        @Override
        public KlineData mapRow(@NonNull ResultSet rs, int rowNum) throws SQLException {
            return KlineData.builder()
                    .symbol(rs.getString("symbol"))
                    .interval(interval)
                    .openTime(rs.getObject("open_time", LocalDateTime.class))
                    .closeTime(rs.getObject("close_time", LocalDateTime.class))
                    .open(rs.getBigDecimal("open"))
                    .high(rs.getBigDecimal("high"))
                    .low(rs.getBigDecimal("low"))
                    .close(rs.getBigDecimal("close"))
                    .volume(rs.getBigDecimal("volume"))
                    .quoteVolume(rs.getBigDecimal("quote_volume"))
                    .trades(rs.getInt("trades"))
                    .insertTime(rs.getObject("insert_time", LocalDateTime.class))
                    .build();
        }
    }

    private record CanonicalKlineSpec(String tableName, String interval) {}
}
