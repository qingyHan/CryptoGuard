package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Repository;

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

/**
 * ClickHouse查询Repository
 * <p>
 * 用于查询ClickHouse中的K线数据和交易数据。
 * 使用JdbcTemplate执行SQL查询，将结果映射为Java对象。
 * <p>
 * <b>主要功能：</b>
 * <ul>
 * <li><b>K线数据查询：</b>支持按交易对、时间周期、时间范围查询K线数据</li>
 * <li><b>最新K线查询：</b>获取指定交易对和周期的最新K线数据</li>
 * <li><b>24小时统计：</b>计算24小时内的最高价、最低价、成交量等统计信息</li>
 * <li><b>交易对列表：</b>查询数据库中所有交易对列表</li>
 * <li><b>数据统计：</b>统计K线数据总数和按交易对统计</li>
 * </ul>
 * <p>
 * <b>数据来源：</b>
 * 从ClickHouse数据库的{@code kline_data}表查询数据，该表由Flink作业定期写入。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Repository
public class ClickHouseRepository {

    private static final String CANONICAL_KLINE_1M_TABLE = "dws_kline_1m";
    private static final String CANONICAL_KLINE_5M_TABLE = "dws_kline_5m";
    private static final String CANONICAL_KLINE_15M_TABLE = "dws_kline_15m";
    private static final String CANONICAL_KLINE_1H_TABLE = "dws_kline_1h";
    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** [H-A3] 大查询硬上限：调用方未传或 0 时默认 10k，最大 50k，杜绝全表扫描 OOM。 */
    private static final int DEFAULT_QUERY_LIMIT = 10_000;
    private static final int MAX_QUERY_LIMIT = 50_000;

    private static int safeLimit(Integer limit) {
        int v = (limit == null || limit <= 0) ? DEFAULT_QUERY_LIMIT : limit;
        return Math.min(v, MAX_QUERY_LIMIT);
    }

    private final JdbcTemplate clickHouseJdbcTemplate;

    public ClickHouseRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * [P2-2 FIX] 委托给 SymbolUtils.normalizeSymbol()，统一全局归一化逻辑
     */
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

    private LocalDateTime utcHoursAgo(int hours) {
        // 截到秒级精度：clickhouse-jdbc 0.7.x 将 LocalDateTime 带纳秒序列化为
        // "2026-05-25 14:52:01.123456789" 字符串；当目标列是 DateTime（秒级）时
        // CH 会拒绝（Code: 53 TYPE_MISMATCH）。统一截断到秒，根除所有时间比较 BadSqlGrammar。
        return DateTimeUtil.nowUtc().minusHours(Math.max(0, hours)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }

    private LocalDateTime utcMinutesAgo(int minutes) {
        // 截到秒级精度，与 utcHoursAgo 同理；防止 nanos 触发 DateTime 列 TYPE_MISMATCH。
        return DateTimeUtil.nowUtc().minusMinutes(Math.max(0, minutes)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }

    public boolean supportsCanonicalKlineInterval(String interval) {
        return resolveCanonicalKlineSpec(interval) != null;
    }

    /**
     * 查询K线数据
     * <p>
     * 根据交易对符号、时间周期、时间范围等条件查询K线数据。
     * 支持可选的时间范围和数量限制，按开盘时间倒序排列。
     *
     * @param symbol    交易对符号，如"BTCUSDT"、"ETHUSDT"
     * @param interval  时间周期，如"1m"、"1h"、"1d"
     * @param startTime 开始时间，可选，格式：LocalDateTime
     * @param endTime   结束时间，可选，格式：LocalDateTime
     * @param limit     限制数量，可选，如果指定则限制返回数量
     * @return K线数据列表，按开盘时间倒序排列
     * @throws RuntimeException 如果查询失败
     */
    public List<KlineData> queryKlineData(String symbol, String interval,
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

        // [H-A3] 始终带 LIMIT 兜底，避免调用方传 null 时全表 ORDER BY 触发 OOM
        int effectiveLimit = safeLimit(limit);
        sql.append("LIMIT ?");

        try {
            List<Object> paramList = new ArrayList<>();
            paramList.add(dbSymbol);
            paramList.add(interval);
            if (startTime != null) paramList.add(toClickHouseDateTime(startTime));
            if (endTime != null) paramList.add(toClickHouseDateTime(endTime));
            paramList.add(effectiveLimit);
            Object[] params = paramList.toArray();

            @SuppressWarnings("null")
            List<KlineData> result = clickHouseJdbcTemplate.query(sql.toString(), new KlineDataRowMapper(), params);
            log.debug("查询K线数据：交易对={}，周期={}，返回{}条 (effectiveLimit={})",
                    dbSymbol, interval, result.size(), effectiveLimit);
            return result;

        } catch (Exception e) {
            // [H-A4] 保留 sqlKey 与原始堆栈，便于上层 handler 按异常类型分发
            throw new ClickHouseQueryException("queryKlineData", e);
        }
    }

    /**
     * 查询 canonical K 线数据。
     *
     * <p>优先读取 `dws_kline_*`，若 interval 当前没有 canonical 表或查询失败，
     * 自动回退到 legacy `kline_data`，保证迁移期间服务路径稳定。</p>
     */
    public List<KlineData> queryCanonicalKlineData(String symbol, String interval,
            LocalDateTime startTime, LocalDateTime endTime, Integer limit) {
        CanonicalKlineSpec spec = resolveCanonicalKlineSpec(interval);
        if (spec == null) {
            return queryKlineData(symbol, interval, startTime, endTime, limit);
        }

        String dbSymbol = normalizeSymbol(symbol);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT std_symbol AS symbol, open_time, close_time, open, high, low, close, ")
                .append("volume, quote_volume, trades, close_time AS insert_time ")
                .append("FROM ").append(spec.tableName()).append(" ")
                .append("WHERE std_symbol = ? ");

        if (startTime != null) {
            sql.append("AND open_time >= toDateTime(?) ");
        }
        if (endTime != null) {
            sql.append("AND open_time <= toDateTime(?) ");
        }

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
            log.warn("查询canonical K线数据失败，回退legacy表：symbol={}, interval={}, err={}",
                    dbSymbol, spec.interval(), e.getMessage());
            return queryKlineData(symbol, interval, startTime, endTime, limit);
        }
    }

    /**
     * 查询最新的K线数据
     *
     * @param symbol   交易对符号
     * @param interval 时间周期
     * @return 最新的K线数据
     */
    public KlineData queryLatestKline(String symbol, String interval) {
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
            log.error("从ClickHouse查询最新K线数据失败：{}", e.getMessage(), e);
            return null;
        }
    }

    public KlineData queryLatestCanonicalKline(String symbol, String interval) {
        CanonicalKlineSpec spec = resolveCanonicalKlineSpec(interval);
        if (spec == null) {
            return queryLatestKline(symbol, interval);
        }

        String dbSymbol = normalizeSymbol(symbol);
        String sql = "SELECT std_symbol AS symbol, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, close_time AS insert_time " +
                "FROM " + spec.tableName() + " " +
                "WHERE std_symbol = ? " +
                "ORDER BY open_time DESC LIMIT 1";

        try {
            List<KlineData> result = clickHouseJdbcTemplate.query(
                    sql,
                    new CanonicalKlineDataRowMapper(spec.interval()),
                    dbSymbol);
            return result.isEmpty() ? null : result.get(0);
        } catch (Exception e) {
            log.warn("查询canonical最新K线失败，回退legacy表：symbol={}, interval={}, err={}",
                    dbSymbol, spec.interval(), e.getMessage());
            return queryLatestKline(symbol, interval);
        }
    }

    /**
     * 批量查询最新的K线数据
     *
     * @param symbols   交易对列表
     * @param interval  时间周期
     * @return key=symbol, value=最新K线
     */
    public Map<String, KlineData> queryLatestKlinesBatch(List<String> symbols, String interval) {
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

            Map<String, KlineData> ordered = new LinkedHashMap<>();
            for (String symbol : normalizedSymbols) {
                KlineData latest = rows.get(symbol);
                if (latest != null) {
                    ordered.put(symbol, latest);
                }
            }
            return ordered;
        } catch (Exception e) {
            log.warn("从ClickHouse批量查询最新K线数据失败：interval={}, err={}", interval, e.getMessage());
            return Map.of();
        }
    }

    public Map<String, KlineData> queryLatestCanonicalKlinesBatch(List<String> symbols, String interval) {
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
                "FROM " + spec.tableName() + " " +
                "WHERE std_symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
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

            Map<String, KlineData> ordered = new LinkedHashMap<>();
            for (String symbol : normalizedSymbols) {
                KlineData latest = rows.get(symbol);
                if (latest != null) {
                    ordered.put(symbol, latest);
                }
            }
            return ordered;
        } catch (Exception e) {
            log.warn("批量查询canonical最新K线失败，回退legacy表：interval={}, err={}", spec.interval(), e.getMessage());
            return queryLatestKlinesBatch(normalizedSymbols, interval);
        }
    }

    /**
     * 查询指定分钟前的K线数据
     * 用于计算涨跌幅
     *
     * @param symbol        交易对符号
     * @param interval      时间周期
     * @param minutesOffset 分钟偏移量（如5表示5分钟前）
     * @return 指定时间前的K线数据
     */
    public KlineData queryKlineByTimeOffset(String symbol, String interval, int minutesOffset) {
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
            log.error("查询{}分钟前K线数据失败：symbol={}, error={}", minutesOffset, symbol, e.getMessage());
            return null;
        }
    }

    /**
     * 获取N分钟前的开盘价
     * @param symbol 交易对
     * @param minutes 分钟数
     * @return 开盘价
     */
    public java.math.BigDecimal getOpenPriceBefore(String symbol, int minutes) {
        String dbSymbol = normalizeSymbol(symbol);
        LocalDateTime cutoff = utcMinutesAgo(minutes);
        String sql = "SELECT argMin(open, open_time) as open_price " +
                "FROM kline_data " +
                "WHERE symbol = ? AND `interval` = '1m' " +
                "AND open_time >= toDateTime(?)";

        try {
            return clickHouseJdbcTemplate.queryForObject(
                    sql, java.math.BigDecimal.class, dbSymbol, toClickHouseDateTime(cutoff));
        } catch (Exception e) {
            log.warn("获取{}分钟前价格失败: symbol={}, err={}", minutes, symbol, e.getMessage());
            return null;
        }
    }

    public java.math.BigDecimal getCanonicalOpenPriceBefore(String symbol, int minutes) {
        String normalizedSymbol = normalizeSymbol(symbol);
        return getCanonicalOpenPriceBeforeBatch(List.of(normalizedSymbol), minutes).get(normalizedSymbol);
    }

    /**
     * 查询24小时统计数据
     * 使用数据库中最新24小时的数据而非当前时间计算
     *
     * @param symbol 交易对符号
     * @return 统计数据(Map格式)
     */
    public java.util.Map<String, Object> query24hStatistics(String symbol) {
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
            log.error("从ClickHouse查询24小时统计数据失败：{}", e.getMessage(), e);
            return java.util.Map.of();
        }
    }

    /**
     * 批量查询24小时统计数据
     *
     * @param symbols 交易对列表
     * @return key=symbol, value=统计数据
     */
    public Map<String, Map<String, Object>> query24hStatisticsBatch(List<String> symbols) {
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
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("high_24h", rs.getBigDecimal("high_24h"));
                    row.put("low_24h", rs.getBigDecimal("low_24h"));
                    row.put("volume_24h", rs.getBigDecimal("volume_24h"));
                    row.put("quote_volume_24h", rs.getBigDecimal("quote_volume_24h"));
                    row.put("open_24h", rs.getBigDecimal("open_24h"));
                    row.put("kline_count", rs.getLong("kline_count"));
                    result.put(rs.getString("symbol"), row);
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            log.error("从ClickHouse批量查询24小时统计数据失败：{}", e.getMessage(), e);
            return Map.of();
        }
    }

    public Map<String, Map<String, Object>> queryCanonical24hStatisticsBatch(List<String> symbols) {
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
                "FROM " + CANONICAL_KLINE_1M_TABLE + " " +
                "WHERE std_symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                "AND open_time >= toDateTime(?) " +
                "GROUP BY std_symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(toClickHouseDateTime(cutoff));
            return clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, Map<String, Object>> result = new LinkedHashMap<>();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("high_24h", rs.getBigDecimal("high_24h"));
                    row.put("low_24h", rs.getBigDecimal("low_24h"));
                    row.put("volume_24h", rs.getBigDecimal("volume_24h"));
                    row.put("quote_volume_24h", rs.getBigDecimal("quote_volume_24h"));
                    row.put("open_24h", rs.getBigDecimal("open_24h"));
                    row.put("kline_count", rs.getLong("kline_count"));
                    result.put(rs.getString("symbol"), row);
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            log.warn("查询canonical 24h统计失败，回退legacy表：err={}", e.getMessage());
            return query24hStatisticsBatch(normalizedSymbols);
        }
    }

    /**
     * 批量获取N分钟前的开盘价
     *
     * @param symbols 交易对列表
     * @param minutes 分钟数
     * @return key=symbol, value=open price
     */
    public Map<String, java.math.BigDecimal> getOpenPriceBeforeBatch(List<String> symbols, int minutes) {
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
                Map<String, java.math.BigDecimal> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString("symbol"), rs.getBigDecimal("open_price"));
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            log.warn("批量获取{}分钟前价格失败: err={}", minutes, e.getMessage(), e);
            return Map.of();
        }
    }

    public Map<String, java.math.BigDecimal> getCanonicalOpenPriceBeforeBatch(List<String> symbols, int minutes) {
        List<String> normalizedSymbols = normalizeSymbols(symbols);
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        LocalDateTime cutoff = utcMinutesAgo(minutes);

        String sql = "SELECT " +
                "std_symbol AS symbol, " +
                "argMin(open, open_time) as open_price " +
                "FROM " + CANONICAL_KLINE_1M_TABLE + " " +
                "WHERE std_symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                "AND open_time >= toDateTime(?) " +
                "GROUP BY std_symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(toClickHouseDateTime(cutoff));
            return clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, java.math.BigDecimal> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString("symbol"), rs.getBigDecimal("open_price"));
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            log.warn("批量获取canonical {}分钟前价格失败，回退legacy表：err={}", minutes, e.getMessage(), e);
            return getOpenPriceBeforeBatch(normalizedSymbols, minutes);
        }
    }

    /**
     * 查询交易对列表
     *
     * @return 交易对列表
     */
    public List<String> querySymbolList() {
        String sql = "SELECT DISTINCT symbol FROM kline_data ORDER BY symbol LIMIT 500";

        try {
            List<String> result = clickHouseJdbcTemplate.queryForList(sql, String.class);
            return result != null ? result : List.of();
        } catch (Exception e) {
            log.error("从ClickHouse查询交易对列表失败：{}", e.getMessage(), e);
            return List.of();
        }
    }

    /**
     * 查询数据库中K线数据总数
     *
     * @return 总数
     */
    public Long countKlineData() {
        String sql = "SELECT COUNT(*) FROM kline_data";

        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class);
            return count != null ? count : 0L;
        } catch (Exception e) {
            log.error("从ClickHouse统计K线数据总数失败：{}", e.getMessage(), e);
            return 0L;
        }
    }

    /**
     * 查询某个交易对的K线数据数量
     *
     * @param symbol 交易对符号
     * @return 数量
     */
    public Long countKlineBySymbol(String symbol) {
        String dbSymbol = normalizeSymbol(symbol);
        String sql = "SELECT COUNT(*) FROM kline_data WHERE symbol = ?";

        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class, dbSymbol);
            return count != null ? count : 0L;
        } catch (Exception e) {
            log.error("从ClickHouse统计交易对K线数据数量失败：{}", e.getMessage(), e);
            return 0L;
        }
    }

    /**
     * 查询DQ指标趋势
     *
     * @param limit 返回条数
     * @return 指标列表
     */
    public List<java.util.Map<String, Object>> queryDqMetrics(int limit) {
        String sql = "SELECT ts, avg_score, missing_rate, outlier_rate, coverage, total_events, outliers " +
                "FROM ads_dq_metrics_1m ORDER BY ts DESC LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, limit);
        } catch (Exception e) {
            log.warn("查询DQ指标失败: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询源健康指标趋势
     *
     * @param limit 返回条数
     * @return 指标列表
     */
    public List<java.util.Map<String, Object>> querySourceHealthMetrics(int limit) {
        String sql = "SELECT ts, global_coverage, healthy_symbols, degraded_symbols, active_symbols, " +
                "tracked_symbols, source_okx_active, source_binance_active, source_bybit_active, status " +
                "FROM ads_source_health_1m ORDER BY ts DESC LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, limit);
        } catch (Exception e) {
            log.warn("查询源健康指标失败: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询套利机会摘要。
     */
    public java.util.Map<String, Object> queryArbitrageSummary(int recentHours) {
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
                "FROM ads_arbitrage_alerts " +
                "WHERE detected_at >= toDateTime(?)";
        try {
            List<java.util.Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(last24HoursCutoff), toClickHouseDateTime(recentCutoff));
            return rows.isEmpty() ? java.util.Map.of() : rows.getFirst();
        } catch (Exception e) {
            log.warn("查询套利摘要失败: {}", e.getMessage());
            return java.util.Map.of();
        }
    }

    /**
     * 查询套利活跃交易对 TopN。
     */
    public List<java.util.Map<String, Object>> queryArbitrageSymbolSummary(int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT symbol, count() AS alert_count, " +
                "avg(spread_pct) * 100 AS avg_spread_pct, " +
                "max(spread_pct) * 100 AS max_spread_pct, " +
                "max(detected_at) AS latest_detected_at " +
                "FROM ads_arbitrage_alerts " +
                "WHERE detected_at >= toDateTime(?) " +
                "GROUP BY symbol " +
                "ORDER BY alert_count DESC, max_spread_pct DESC, symbol ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (Exception e) {
            log.warn("查询套利活跃交易对摘要失败: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询套利交易所路线 TopN。
     */
    public List<java.util.Map<String, Object>> queryArbitrageRouteSummary(int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);
        String sql = "SELECT concat(low_exchange, ' -> ', high_exchange) AS route, " +
                "low_exchange, high_exchange, count() AS alert_count, " +
                "avg(spread_pct) * 100 AS avg_spread_pct, " +
                "max(spread_pct) * 100 AS max_spread_pct, " +
                "max(detected_at) AS latest_detected_at " +
                "FROM ads_arbitrage_alerts " +
                "WHERE detected_at >= toDateTime(?) " +
                "GROUP BY low_exchange, high_exchange " +
                "ORDER BY alert_count DESC, max_spread_pct DESC, route ASC " +
                "LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, toClickHouseDateTime(recentCutoff), safeLimit);
        } catch (Exception e) {
            log.warn("查询套利路线摘要失败: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询套利明细。
     */
    public List<java.util.Map<String, Object>> queryArbitrageAlerts(String symbol, String exchange, Double minSpreadPct, int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(1, Math.min(limit, 500));
        double safeMinSpreadPct = minSpreadPct == null ? 0.0d : Math.max(minSpreadPct, 0.0d);
        LocalDateTime recentCutoff = utcHoursAgo(safeHours);

        StringBuilder sql = new StringBuilder("SELECT symbol, detected_at, " +
                "concat(low_exchange, ' -> ', high_exchange) AS route, " +
                "high_exchange, high_price, low_exchange, low_price, spread, " +
                "spread_pct * 100 AS spread_pct, duration_ms, exchange_count " +
                "FROM ads_arbitrage_alerts WHERE detected_at >= toDateTime(?) ");
        List<Object> params = new ArrayList<>();
        params.add(toClickHouseDateTime(recentCutoff));

        String normalizedSymbol = normalizeNullableSymbol(symbol);
        if (normalizedSymbol != null) {
            sql.append("AND symbol = ? ");
            params.add(normalizedSymbol);
        }
        if (exchange != null && !exchange.isBlank()) {
            sql.append("AND (high_exchange = ? OR low_exchange = ?) ");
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
            log.warn("查询套利明细失败: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询 DQ 隔离事件摘要
     */
    public java.util.Map<String, Object> queryDqQuarantineSummary(int recentHours) {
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
            List<java.util.Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(last24HoursCutoff), toClickHouseDateTime(recentCutoff));
            return rows.isEmpty() ? java.util.Map.of() : sanitizeDqAggregateRow(rows.getFirst(), "total_quarantined");
        } catch (Exception e) {
            log.warn("查询DQ隔离摘要失败: {}", e.getMessage());
            return java.util.Map.of();
        }
    }

    /**
     * 查询 DQ 隔离原因 TopN
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineReasonSummary(int recentHours, int limit) {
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
            log.warn("查询DQ隔离原因摘要失败: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询最近 N 分钟的 DQ 隔离摘要。
     */
    public java.util.Map<String, Object> queryDqQuarantineSummaryByRecentMinutes(int recentMinutes) {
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
            List<java.util.Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, toClickHouseDateTime(recentCutoff));
            return rows.isEmpty() ? java.util.Map.of() : sanitizeDqAggregateRow(rows.getFirst(), "recent_quarantined");
        } catch (Exception e) {
            log.warn("查询最近{}分钟DQ隔离摘要失败: {}", safeMinutes, e.getMessage());
            return java.util.Map.of();
        }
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

    /**
     * 查询最近 N 分钟的 DQ 隔离原因 TopN。
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineReasonSummaryByRecentMinutes(int recentMinutes, int limit) {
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
            log.warn("查询最近{}分钟DQ隔离原因摘要失败: {}", safeMinutes, e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询最近 N 分钟的 DQ 隔离来源交易所 TopN。
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineExchangeSummary(int recentMinutes, int limit) {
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
            log.warn("查询最近{}分钟DQ隔离来源摘要失败: {}", safeMinutes, e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询最近 N 分钟某交易所的 DQ 隔离交易对 TopN。
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineSymbolSummaryByRecentMinutes(
            int recentMinutes,
            String exchange,
            int limit) {
        int safeMinutes = Math.max(1, Math.min(recentMinutes, 24 * 60));
        int safeLimit = Math.max(1, Math.min(limit, 20));
        LocalDateTime recentCutoff = utcMinutesAgo(safeMinutes);
        if (exchange == null || exchange.isBlank()) {
            return java.util.List.of();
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
            log.warn("查询最近{}分钟DQ隔离交易对摘要失败: exchange={}, err={}",
                    safeMinutes, exchange, e.getMessage());
            return java.util.List.of();
        }
    }

    /**
     * 查询 DQ 隔离事件明细
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineEvents(String symbol, String exchange, String reasonCode, int limit) {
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
            log.warn("查询DQ隔离事件明细失败: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    private String normalizeNullableSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        return normalizeSymbol(symbol);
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



    /**
     * K线数据RowMapper
     */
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
