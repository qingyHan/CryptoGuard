package com.crypto.api.repository;

import com.crypto.api.dto.FeatureSnapshotRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.format.DateTimeFormatter;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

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
            "ts");
    private static final Pattern SAFE_SYMBOL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,40}$");
    private static final Pattern SAFE_MODEL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,64}$");
    private static final DateTimeFormatter CLICKHOUSE_DT_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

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
     * 查询交易对列表
     *
     * @return 交易对列表
     */
    public List<String> querySymbolList() {
        String sql = "SELECT DISTINCT symbol FROM kline_data ORDER BY symbol";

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
     * 查询最新的特征快照
     */
    public List<Map<String, Object>> queryLatestFeatureSnapshots(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(symbols.size(), "?"));
        String sql = "SELECT std_symbol, " +
                "argMax(rsi, ts) AS rsi, " +
                "argMax(macd, ts) AS macd, " +
                "argMax(vol, ts) AS vol, " +
                "argMax(trend, ts) AS trend, " +
                "max(ts) AS latest_ts " +
                "FROM ads_feature_snapshot_1m " +
                "WHERE std_symbol IN (" + placeholders + ") " +
                "GROUP BY std_symbol";
        try {
            return clickHouseJdbcTemplate.queryForList(sql, symbols.toArray());
        } catch (Exception e) {
            log.warn("查询特征快照失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 查询特征快照区间
     */
    public List<Map<String, Object>> queryFeatureSnapshots(List<String> symbols, LocalDateTime start,
            LocalDateTime end) {
        if (symbols == null || symbols.isEmpty() || start == null || end == null) {
            return List.of();
        }
        List<String> safeSymbols = sanitizeSymbols(symbols);
        if (safeSymbols.isEmpty()) {
            return List.of();
        }
        String symbolsClause = String.join(",", safeSymbols.stream()
                .map(symbol -> "'" + symbol.replace("'", "''") + "'")
                .toList());
        String startTime = start.format(CLICKHOUSE_DT_FORMATTER);
        String endTime = end.format(CLICKHOUSE_DT_FORMATTER);
        String sql = "SELECT std_symbol, ts, rsi, macd, vol " +
                "FROM ads_feature_snapshot_1m " +
                "WHERE ts >= toDateTime('" + startTime + "') " +
                "AND ts < toDateTime('" + endTime + "') " +
                "AND std_symbol IN (" + symbolsClause + ") " +
                "ORDER BY std_symbol, ts";
        try {
            return clickHouseJdbcTemplate.queryForList(sql);
        } catch (Exception e) {
            log.warn("查询特征快照区间失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 写入特征快照
     */
    public void insertFeatureSnapshots(List<FeatureSnapshotRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        String sql = "INSERT INTO ads_feature_snapshot_1m (std_symbol, ts, rsi, macd, vol, trend) " +
                "VALUES (?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                FeatureSnapshotRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setObject(2, record.ts());
                ps.setBigDecimal(3, record.rsi() == null ? BigDecimal.ZERO : record.rsi());
                ps.setBigDecimal(4, record.macd() == null ? BigDecimal.ZERO : record.macd());
                ps.setBigDecimal(5, record.vol() == null ? BigDecimal.ZERO : record.vol());
                ps.setString(6, record.trend() == null ? "FLAT" : record.trend());
            }

            @Override
            public int getBatchSize() {
                return records.size();
            }
        });
    }

    /**
     * 判断指定时间点特征快照是否已存在（用于避免重复写入）
     */
    public boolean existsFeatureSnapshot(String stdSymbol, LocalDateTime ts) {
        if (stdSymbol == null || stdSymbol.isBlank() || ts == null) {
            return false;
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty()) {
            return false;
        }
        String safeSymbol = safeSymbols.get(0).replace("'", "''");
        String time = ts.format(CLICKHOUSE_DT_FORMATTER);
        String sql = "SELECT count() FROM ads_feature_snapshot_1m " +
                "WHERE std_symbol = '" + safeSymbol + "' " +
                "AND ts = toDateTime('" + time + "')";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class);
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询特征快照是否存在失败: symbol={}, ts={}, err={}", stdSymbol, ts, e.getMessage());
            return false;
        }
    }

    /**
     * 判断模型信号是否已存在（用于避免重复写入）
     */
    public boolean existsModelSignal(String stdSymbol, String modelName, LocalDateTime ts) {
        if (stdSymbol == null || stdSymbol.isBlank() || modelName == null || modelName.isBlank() || ts == null) {
            return false;
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty() || !SAFE_MODEL_PATTERN.matcher(modelName).matches()) {
            return false;
        }
        String safeSymbol = safeSymbols.get(0).replace("'", "''");
        String safeModel = modelName.replace("'", "''");
        String time = ts.format(CLICKHOUSE_DT_FORMATTER);
        String sql = "SELECT count() FROM ads_model_signal_1m " +
                "WHERE std_symbol = '" + safeSymbol + "' " +
                "AND model_name = '" + safeModel + "' " +
                "AND ts = toDateTime('" + time + "')";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class);
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询模型信号是否存在失败: symbol={}, model={}, ts={}, err={}", stdSymbol, modelName, ts, e.getMessage());
            return false;
        }
    }

    /**
     * 写入模型信号
     */
    public void insertModelSignals(List<ModelSignalRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        String sql = "INSERT INTO ads_model_signal_1m (std_symbol, ts, model_name, signal, score) " +
                "VALUES (?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                ModelSignalRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setObject(2, record.ts());
                ps.setString(3, record.modelName());
                ps.setString(4, record.signal());
                ps.setBigDecimal(5, record.score() == null ? BigDecimal.ZERO : record.score());
            }

            @Override
            public int getBatchSize() {
                return records.size();
            }
        });
    }

    /**
     * 写入模型漂移记录
     */
    public void insertModelDrifts(List<ModelDriftRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        String sql = "INSERT INTO ads_model_drift_1h " +
                "(std_symbol, ts, model_name, drift_score, rsi_shift, macd_shift, vol_shift, status) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                ModelDriftRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setObject(2, record.ts());
                ps.setString(3, record.modelName());
                ps.setBigDecimal(4, record.driftScore() == null ? BigDecimal.ZERO : record.driftScore());
                ps.setBigDecimal(5, record.rsiShift() == null ? BigDecimal.ZERO : record.rsiShift());
                ps.setBigDecimal(6, record.macdShift() == null ? BigDecimal.ZERO : record.macdShift());
                ps.setBigDecimal(7, record.volShift() == null ? BigDecimal.ZERO : record.volShift());
                ps.setString(8, record.status());
            }

            @Override
            public int getBatchSize() {
                return records.size();
            }
        });
    }

    /**
     * 查询模型信号
     */
    public List<Map<String, Object>> queryModelSignals(String symbol, String modelName, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT std_symbol, ts, model_name, signal, score " +
                "FROM ads_model_signal_1m WHERE std_symbol = ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        if (modelName != null && !modelName.isBlank()) {
            sql.append("AND model_name = ? ");
            params.add(modelName);
        }
        sql.append("ORDER BY ts DESC LIMIT ?");
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (Exception e) {
            log.warn("查询模型信号失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 查询模型漂移
     */
    public List<Map<String, Object>> queryModelDrifts(String symbol, String modelName, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT std_symbol, ts, model_name, drift_score, " +
                "rsi_shift, macd_shift, vol_shift, status " +
                "FROM ads_model_drift_1h WHERE std_symbol = ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        if (modelName != null && !modelName.isBlank()) {
            sql.append("AND model_name = ? ");
            params.add(modelName);
        }
        sql.append("ORDER BY ts DESC LIMIT ?");
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (Exception e) {
            log.warn("查询模型漂移失败: {}", e.getMessage());
            return List.of();
        }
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

    private List<String> sanitizeSymbols(List<String> symbols) {
        List<String> safe = new ArrayList<>();
        for (String symbol : symbols) {
            if (symbol != null && SAFE_SYMBOL_PATTERN.matcher(symbol).matches()) {
                safe.add(symbol);
            }
        }
        return safe;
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
