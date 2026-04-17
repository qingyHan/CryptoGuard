package com.crypto.api.repository;

import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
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

    private final JdbcTemplate clickHouseJdbcTemplate;

    public ClickHouseRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 将 symbol 转换为数据库格式（如 BTCUSDT -> BTC-USDT）
     */
    private String normalizeSymbol(String symbol) {
        if (symbol == null)
            return null;
        if (symbol.contains("-"))
            return symbol;
        if (symbol.endsWith("USDT"))
            return symbol.replace("USDT", "-USDT");
        if (symbol.endsWith("BTC"))
            return symbol.replace("BTC", "-BTC");
        if (symbol.endsWith("ETH"))
            return symbol.replace("ETH", "-ETH");
        return symbol;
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
        sql.append("SELECT symbol, interval, open_time, close_time, open, high, low, close, ")
                .append("volume, quote_volume, trades, insert_time ")
                .append("FROM kline_data ")
                .append("WHERE symbol = ? AND interval = ? ");

        if (startTime != null) {
            sql.append("AND open_time >= ? ");
        }
        if (endTime != null) {
            sql.append("AND open_time <= ? ");
        }

        sql.append("ORDER BY open_time DESC ");

        if (limit != null && limit > 0) {
            sql.append("LIMIT ?");
        }

        try {
            Object[] params;
            if (startTime != null && endTime != null && limit != null) {
                params = new Object[] { dbSymbol, interval, startTime, endTime, limit };
            } else if (startTime != null && endTime != null) {
                params = new Object[] { dbSymbol, interval, startTime, endTime };
            } else if (limit != null) {
                params = new Object[] { dbSymbol, interval, limit };
            } else {
                params = new Object[] { dbSymbol, interval };
            }

            @SuppressWarnings("null")
            List<KlineData> result = clickHouseJdbcTemplate.query(sql.toString(), new KlineDataRowMapper(), params);
            log.debug("查询K线数据：交易对={}，周期={}，返回{}条", dbSymbol, interval, result.size());
            return result;

        } catch (Exception e) {
            log.error("从ClickHouse查询K线数据失败：{}", e.getMessage(), e);
            throw new RuntimeException("Failed to query kline data", e);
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
        String sql = "SELECT symbol, interval, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, insert_time " +
                "FROM kline_data " +
                "WHERE symbol = ? AND interval = ? " +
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
                "AND interval = ? " +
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
        // 查询数据库中最新时间往前偏移指定分钟的K线
        String sql = "SELECT symbol, interval, open_time, close_time, open, high, low, close, " +
                "volume, quote_volume, trades, insert_time " +
                "FROM kline_data " +
                "WHERE symbol = ? AND interval = ? " +
                "AND open_time <= (SELECT max(open_time) - INTERVAL ? MINUTE FROM kline_data WHERE symbol = ? AND interval = ?) "
                +
                "ORDER BY open_time DESC LIMIT 1";

        try {
            List<KlineData> result = clickHouseJdbcTemplate.query(sql, new KlineDataRowMapper(),
                    dbSymbol, interval, minutesOffset, dbSymbol, interval);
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
        String sql = "SELECT argMin(open, open_time) as open_price " +
                "FROM kline_data " +
                "WHERE symbol = ? AND interval = '1m' " +
                "AND open_time >= subtractMinutes(now(), ?)";

        try {
            return clickHouseJdbcTemplate.queryForObject(sql, java.math.BigDecimal.class, dbSymbol, minutes);
        } catch (Exception e) {
            log.warn("获取{}分钟前价格失败: symbol={}, err={}", minutes, symbol, e.getMessage());
            return null;
        }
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
        // 使用 argMin 获取最近24小时窗口内（或系统启动以来）最早的开盘价
        // 使用 now() - 24h 替代 max()，确保冷启动时也能查到数据
        String sql = "SELECT " +
                "max(high) as high_24h, " +
                "min(low) as low_24h, " +
                "sum(volume) as volume_24h, " +
                "sum(quote_volume) as quote_volume_24h, " +
                "argMin(open, open_time) as open_24h, " +
                "count(*) as kline_count " +
                "FROM kline_data " +
                "WHERE symbol = ? AND interval = '1m' " +
                "AND open_time >= subtractHours(now(), 24)";

        try {
            return clickHouseJdbcTemplate.queryForMap(sql, dbSymbol);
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
                "AND interval = '1m' " +
                "AND open_time >= subtractHours(now(), 24) " +
                "GROUP BY symbol";

        try {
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
            }, normalizedSymbols.toArray());
        } catch (Exception e) {
            log.error("从ClickHouse批量查询24小时统计数据失败：{}", e.getMessage(), e);
            return Map.of();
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

        String sql = "SELECT " +
                "symbol, " +
                "argMin(open, open_time) as open_price " +
                "FROM kline_data " +
                "WHERE symbol IN (" + buildInClausePlaceholders(normalizedSymbols.size()) + ") " +
                "AND interval = '1m' " +
                "AND open_time >= subtractMinutes(now(), ?) " +
                "GROUP BY symbol";

        try {
            List<Object> params = new ArrayList<>(normalizedSymbols);
            params.add(minutes);
            return clickHouseJdbcTemplate.query(sql, rs -> {
                Map<String, java.math.BigDecimal> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString("symbol"), rs.getBigDecimal("open_price"));
                }
                return result;
            }, params.toArray());
        } catch (Exception e) {
            log.warn("批量获取{}分钟前价格失败: err={}", minutes, e.getMessage());
            return Map.of();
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
}
