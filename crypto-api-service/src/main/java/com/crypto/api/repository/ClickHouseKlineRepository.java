package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.support.JdbcTimes;
import com.crypto.common.entity.KlineData;
import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.lineage.CanonicalKlineContract;
import com.crypto.common.lineage.MarketDataJdbc;
import com.crypto.common.lineage.SourceRevision;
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
    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final int DEFAULT_QUERY_LIMIT = 10_000;
    // 聚合后的字段在外层投影，避免 ClickHouse 将同名别名替换进另一聚合函数。
    private static final String LATEST_KLINE_PROJECTION =
            "tupleElement(latest, 1) AS open_time, tupleElement(latest, 2) AS close_time, " +
            "tupleElement(latest, 3) AS open, tupleElement(latest, 4) AS high, " +
            "tupleElement(latest, 5) AS low, tupleElement(latest, 6) AS close, " +
            "tupleElement(latest, 7) AS volume, tupleElement(latest, 8) AS quote_volume, " +
            "tupleElement(latest, 9) AS trades, tupleElement(latest, 10) AS insert_time, " +
            "tupleElement(latest, 11) AS source_version, tupleElement(latest, 12) AS source_times, " +
            "tupleElement(latest, 13) AS source_revisions ";

    private final JdbcTemplate clickHouseJdbcTemplate;

    ClickHouseKlineRepository(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    boolean supportsCanonicalKlineInterval(String interval) {
        return resolveCanonicalKlineSpec(interval) != null;
    }

    List<KlineData> queryKlineData(String symbol, String interval,
            LocalDateTime startTime, LocalDateTime endTime, Integer limit) {
        String dbSymbol = normalizeSymbol(symbol);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT symbol, `interval`, open_time, close_time, open, high, low, close, ")
                .append("volume, quote_volume, trades, insert_time, version AS source_version ")
                .append("FROM kline_data FINAL ")
                .append("WHERE symbol = ? AND `interval` = ? ");

        if (startTime != null) {
            sql.append("AND open_time >= toDateTime64(?, 9, 'UTC') ");
        }
        if (endTime != null) {
            sql.append("AND open_time <= toDateTime64(?, 9, 'UTC') ");
        }

        sql.append("ORDER BY open_time DESC ");

        int effectiveLimit = safeLimit(limit);
        sql.append("LIMIT ?");

        try {
            List<Object> paramList = new ArrayList<>();
            paramList.add(dbSymbol);
            paramList.add(interval);
            if (startTime != null) paramList.add(JdbcTimes.clickHouseDateTime64(startTime));
            if (endTime != null) paramList.add(JdbcTimes.clickHouseDateTime64(endTime));
            paramList.add(effectiveLimit);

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
            throw new IllegalArgumentException("Unsupported canonical Kline interval");
        }

        String dbSymbol = normalizeSymbol(symbol);
        StringBuilder where = new StringBuilder("WHERE std_symbol = ? ");

        if (startTime != null) {
            where.append("AND open_time >= toDateTime64(?, 9, 'UTC') ");
        }
        if (endTime != null) {
            where.append("AND open_time <= toDateTime64(?, 9, 'UTC') ");
        }

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT std_symbol AS symbol, open_time, close_time, open, high, low, close, ")
                .append("volume, quote_volume, trades, close_time AS insert_time, source_version, source_times, source_revisions ")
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
            if (startTime != null) paramList.add(JdbcTimes.clickHouseDateTime64(startTime));
            if (endTime != null) paramList.add(JdbcTimes.clickHouseDateTime64(endTime));
            if (limit != null && limit > 0) paramList.add(limit);

            List<KlineData> result = clickHouseJdbcTemplate.query(
                    sql.toString(),
                    new CanonicalKlineDataRowMapper(spec.interval()),
                    paramList.toArray());
            log.debug("查询canonical K线数据：交易对={}，周期={}，返回{}条", dbSymbol, spec.interval(), result.size());
            return result;
        } catch (Exception e) {
            log.warn("Canonical Kline query failed: operation={}, type={}", "canonical.kline.range", failureReason(e));
            throw new ClickHouseQueryException("canonical.kline.range", e);
        }
    }

    KlineData queryLatestKline(String symbol, String interval) {
        String dbSymbol = normalizeSymbol(symbol);
        String sql = "SELECT symbol, `interval`, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, insert_time, version AS source_version " +
                "FROM kline_data FINAL " +
                "WHERE symbol = ? AND `interval` = ? " +
                "ORDER BY open_time DESC LIMIT 1";

        try {
            List<KlineData> result = clickHouseJdbcTemplate.query(sql, new KlineDataRowMapper(),
                    dbSymbol, interval);
            return result.isEmpty() ? null : result.get(0);
        } catch (RuntimeException e) {
            log.error("从ClickHouse查询最新K线数据失败：err={}", failureReason(e));
            throw new ClickHouseQueryException("queryLatestKline", e);
        }
    }

    KlineData queryLatestCanonicalKline(String symbol, String interval) {
        CanonicalKlineSpec spec = resolveCanonicalKlineSpec(interval);
        if (spec == null) {
            throw new IllegalArgumentException("Unsupported canonical Kline interval");
        }

        String dbSymbol = normalizeSymbol(symbol);
        String sql = "SELECT std_symbol AS symbol, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, close_time AS insert_time, source_version, source_times, source_revisions " +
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
            log.warn("Canonical Kline query failed: operation={}, type={}", "canonical.kline.latest", failureReason(e));
            throw new ClickHouseQueryException("canonical.kline.latest", e);
        }
    }

    Map<String, KlineData> queryLatestKlinesBatch(List<String> symbols, String interval) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        if (normalizedSymbols.isEmpty() || interval == null || interval.isBlank()) {
            return Map.of();
        }

        // 整行选取使 OHLCV 来自同一记录；同一开盘时点优先较晚写入的修订。
        String sql = "SELECT symbol, `interval`, " + LATEST_KLINE_PROJECTION +
                "FROM (SELECT symbol, `interval`, " +
                "argMax(tuple(open_time, close_time, open, high, low, close, volume, " +
                "quote_volume, trades, insert_time, version, [toInt64(toUnixTimestamp(open_time)) * 1000], [version]), tuple(open_time, version)) AS latest " +
                "FROM kline_data FINAL " +
                "WHERE symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                "AND `interval` = ? " +
                "GROUP BY symbol, `interval`)";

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
        } catch (RuntimeException e) {
            log.warn("从ClickHouse批量查询最新K线数据失败：interval={}, err={}", interval, failureReason(e));
            throw new ClickHouseQueryException("queryLatestKlinesBatch", e);
        }
    }

    Map<String, KlineData> queryLatestCanonicalKlinesBatch(List<String> symbols, String interval) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        CanonicalKlineSpec spec = resolveCanonicalKlineSpec(interval);
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        if (spec == null) {
            throw new IllegalArgumentException("Unsupported canonical Kline interval");
        }

        String sql = "SELECT std_symbol AS symbol, " + LATEST_KLINE_PROJECTION +
                "FROM (SELECT std_symbol, " +
                "argMax(tuple(open_time, close_time, open, high, low, close, volume, " +
                "quote_volume, trades, close_time, source_version, source_times, source_revisions), open_time) AS latest " +
                "FROM (" + canonicalLatestVersionSubquery(
                        spec.tableName(),
                        "WHERE std_symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ")") + ") " +
                "GROUP BY std_symbol)";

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
            log.warn("Canonical Kline query failed: operation={}, type={}", "canonical.kline.latestBatch", failureReason(e));
            throw new ClickHouseQueryException("canonical.kline.latestBatch", e);
        }
    }

    KlineData queryKlineByTimeOffset(String symbol, String interval, int minutesOffset) {
        String dbSymbol = normalizeSymbol(symbol);
        LocalDateTime cutoff = utcMinutesAgo(minutesOffset);
        String sql = "SELECT symbol, `interval`, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, insert_time, version AS source_version " +
                "FROM kline_data FINAL " +
                "WHERE symbol = ? AND `interval` = ? " +
                "AND open_time <= toDateTime(?) " +
                "ORDER BY open_time DESC LIMIT 1";

        try {
            List<KlineData> result = clickHouseJdbcTemplate.query(sql, new KlineDataRowMapper(),
                    dbSymbol, interval, toClickHouseDateTime(cutoff));
            return result.isEmpty() ? null : result.get(0);
        } catch (RuntimeException e) {
            log.error("查询{}分钟前K线数据失败：symbol={}, err={}", minutesOffset, dbSymbol, failureReason(e));
            throw new ClickHouseQueryException("queryKlineByTimeOffset", e);
        }
    }

    BigDecimal getOpenPriceBefore(String symbol, int minutes) {
        String dbSymbol = normalizeSymbol(symbol);
        LocalDateTime cutoff = utcMinutesAgo(minutes);
        String sql = "SELECT argMin(open, open_time) as open_price " +
                "FROM kline_data FINAL " +
                "WHERE symbol = ? AND `interval` = '1m' " +
                "AND open_time >= toDateTime(?)";

        try {
            return clickHouseJdbcTemplate.queryForObject(
                    sql, BigDecimal.class, dbSymbol, toClickHouseDateTime(cutoff));
        } catch (RuntimeException e) {
            log.warn("获取{}分钟前价格失败: symbol={}, err={}", minutes, dbSymbol, failureReason(e));
            throw new ClickHouseQueryException("getOpenPriceBefore", e);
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
                "FROM kline_data FINAL " +
                "WHERE symbol = ? AND `interval` = '1m' " +
                "AND open_time >= toDateTime(?)";

        try {
            return clickHouseJdbcTemplate.queryForMap(sql, dbSymbol, toClickHouseDateTime(cutoff));
        } catch (RuntimeException e) {
            log.error("从ClickHouse查询24小时统计数据失败：err={}", failureReason(e));
            throw new ClickHouseQueryException("query24hStatistics", e);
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
                "FROM kline_data FINAL " +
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
        } catch (RuntimeException e) {
            log.error("从ClickHouse批量查询24小时统计数据失败：err={}", failureReason(e));
            throw new ClickHouseQueryException("query24hStatisticsBatch", e);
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
            log.warn("Canonical Kline query failed: operation={}, type={}", "canonical.kline.statistics24h", failureReason(e));
            throw new ClickHouseQueryException("canonical.kline.statistics24h", e);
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
                "FROM kline_data FINAL " +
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
        } catch (RuntimeException e) {
            log.warn("批量获取{}分钟前价格失败: err={}", minutes, failureReason(e));
            throw new ClickHouseQueryException("getOpenPriceBeforeBatch", e);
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
            log.warn("Canonical Kline query failed: operation={}, type={}", "canonical.kline.openBefore", failureReason(e));
            throw new ClickHouseQueryException("canonical.kline.openBefore", e);
        }
    }

    private static String failureReason(Throwable cause) {
        return cause == null ? "UnknownCause" : cause.getClass().getSimpleName();
    }

    private static int safeLimit(Integer limit) {
        int value = (limit == null || limit <= 0) ? DEFAULT_QUERY_LIMIT : limit;
        return Math.min(value, ClickHouseRepository.KLINE_PAGE_SIZE);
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

    /** 分钟读按来源修订去重；级联读先进入按输入向量收敛的视图。 */
    private static String canonicalLatestVersionSubquery(String tableName, String whereClause) {
        return "SELECT std_symbol, open_time, tupleElement(latest, 1) AS close_time, "
                + "tupleElement(latest, 2) AS open, tupleElement(latest, 3) AS high, tupleElement(latest, 4) AS low, "
                + "tupleElement(latest, 5) AS close, tupleElement(latest, 6) AS volume, "
                + "tupleElement(latest, 7) AS quote_volume, tupleElement(latest, 8) AS trades, "
                + "tupleElement(latest, 9) AS source_times, tupleElement(latest, 10) AS source_revisions, source_version "
                + "FROM (SELECT std_symbol, open_time, "
                + "argMax(tuple(close_time, open, high, low, close, volume, quote_volume, trades, source_times, source_revisions), version) AS latest, "
                + "max(version) AS source_version FROM " + tableName + " " + whereClause
                + " GROUP BY std_symbol, open_time)";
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
        String normalized = interval.trim().toLowerCase(java.util.Locale.ROOT);
        return MarketDataTables.canonicalKlineReadTable(normalized)
                .map(table -> new CanonicalKlineSpec(table, normalized)).orElse(null);
    }

    private static class KlineDataRowMapper implements RowMapper<KlineData> {
        @Override
        public KlineData mapRow(@NonNull ResultSet rs, int rowNum) throws SQLException {
            KlineData bar = KlineData.builder()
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
                    .sourceVersion(SourceRevision.requirePositive(rs.getObject("source_version", Long.class)))
                    .build();
            CanonicalKlineContract.require(bar);
            return bar;
        }
    }

    private static class CanonicalKlineDataRowMapper implements RowMapper<KlineData> {
        private final String interval;

        private CanonicalKlineDataRowMapper(String interval) {
            this.interval = interval;
        }

        @Override
        public KlineData mapRow(@NonNull ResultSet rs, int rowNum) throws SQLException {
            KlineData bar = KlineData.builder()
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
                    .sourceVersion(SourceRevision.requirePositive(rs.getObject("source_version", Long.class)))
                    .sourceRevisions(MarketDataJdbc.readSourceInputs(rs))
                    .build();
            CanonicalKlineContract.require(bar);
            return bar;
        }
    }

    private record CanonicalKlineSpec(String tableName, String interval) {}
}
