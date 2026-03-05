package com.crypto.api.repository;

import com.crypto.api.dto.FeatureSnapshotRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 特征快照与模型信号/漂移 Repository
 * <p>
 * 负责 ads_feature_snapshot_1m、ads_model_signal_1m、ads_model_drift_1h 表的读写操作。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Repository
public class FeatureModelRepository {

    private final JdbcTemplate clickHouseJdbcTemplate;

    private static final Pattern SAFE_SYMBOL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,40}$");
    private static final Pattern SAFE_MODEL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,64}$");
    private static final DateTimeFormatter CLICKHOUSE_DT_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public FeatureModelRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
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
            @SuppressWarnings("null")
            var signalResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return signalResult;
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
            @SuppressWarnings("null")
            var driftResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return driftResult;
        } catch (Exception e) {
            log.warn("查询模型漂移失败: {}", e.getMessage());
            return List.of();
        }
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
}
