package com.crypto.api.repository;

import com.crypto.api.dto.ActiveModelSignalRecord;
import com.crypto.api.dto.FeatureSnapshotRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.api.dto.ModelSignalOutcomeRecord;
import com.crypto.common.utils.DateTimeUtil;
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
     * 查询当前时间桶对外生效的最新 active 模型信号版本。
     *
     * <p>{@code ads_model_signal_active_1m} 使用 ReplacingMergeTree(updated_at)，
     * 因此读取时必须按 updated_at 聚合出最新版本，不能裸查表内历史版本。</p>
     */
    public Map<String, Object> queryLatestActiveModelSignal(String stdSymbol, LocalDateTime ts) {
        if (stdSymbol == null || stdSymbol.isBlank() || ts == null) {
            return Map.of();
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty()) {
            return Map.of();
        }
        String safeSymbol = safeSymbols.get(0);
        String time = ts.format(CLICKHOUSE_DT_FORMATTER);
        String sql = "SELECT std_symbol, ts, " +
                "argMax(model_name, updated_at) AS model_name, " +
                "argMax(signal, updated_at) AS signal, " +
                "argMax(score, updated_at) AS score, " +
                "argMax(gate_status, updated_at) AS gate_status, " +
                "argMax(gate_action, updated_at) AS gate_action, " +
                "argMax(recommendation_status, updated_at) AS recommendation_status, " +
                "max(updated_at) AS updated_at " +
                "FROM ads_model_signal_active_1m " +
                "WHERE std_symbol = ? AND ts = toDateTime(?) " +
                "GROUP BY std_symbol, ts LIMIT 1";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, safeSymbol, time);
            return rows.isEmpty() ? Map.of() : rows.get(0);
        } catch (Exception e) {
            log.debug("查询 latest active 模型信号失败: symbol={}, ts={}, err={}", stdSymbol, ts, e.getMessage());
            return Map.of();
        }
    }

    /**
     * 写入当前生效模型信号。
     */
    public void insertActiveModelSignals(List<ActiveModelSignalRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        String sql = "INSERT INTO ads_model_signal_active_1m " +
                "(std_symbol, ts, model_name, signal, score, gate_status, gate_action, recommendation_status, updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                ActiveModelSignalRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setObject(2, record.ts());
                ps.setString(3, record.modelName());
                ps.setString(4, record.signal());
                ps.setBigDecimal(5, record.score() == null ? BigDecimal.ZERO : record.score());
                ps.setString(6, record.gateStatus());
                ps.setString(7, record.gateAction());
                ps.setString(8, record.recommendationStatus());
                ps.setObject(9, record.updatedAt());
            }

            @Override
            public int getBatchSize() {
                return records.size();
            }
        });
    }

    /**
     * 判断模型漂移记录是否已存在（用于避免同一时间桶重复写入）
     */
    public boolean existsModelDrift(String stdSymbol, String modelName, LocalDateTime ts) {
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
        String sql = "SELECT count() FROM ads_model_drift_1h " +
                "WHERE std_symbol = '" + safeSymbol + "' " +
                "AND model_name = '" + safeModel + "' " +
                "AND ts = toDateTime('" + time + "')";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class);
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询模型漂移是否存在失败: symbol={}, model={}, ts={}, err={}",
                    stdSymbol, modelName, ts, e.getMessage());
            return false;
        }
    }

    /**
     * 查询待评估的模型信号
     */
    public List<Map<String, Object>> querySignalsForOutcomeEvaluation(List<String> symbols,
            LocalDateTime start, LocalDateTime end, int limit) {
        if (symbols == null || symbols.isEmpty() || start == null || end == null) {
            return List.of();
        }
        List<String> safeSymbols = sanitizeSymbols(symbols);
        if (safeSymbols.isEmpty()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        String placeholders = String.join(",", Collections.nCopies(safeSymbols.size(), "?"));
        String sql = "SELECT std_symbol, ts, model_name, signal, score " +
                "FROM ads_model_signal_1m " +
                "WHERE std_symbol IN (" + placeholders + ") " +
                "AND ts >= ? AND ts <= ? " +
                "ORDER BY ts DESC LIMIT ?";
        List<Object> params = new ArrayList<>(safeSymbols);
        params.add(start);
        params.add(end);
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql, params.toArray());
        } catch (Exception e) {
            log.warn("查询待评估模型信号失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 判断信号后验评估是否已存在
     */
    public boolean existsSignalOutcome(String stdSymbol, String modelName, LocalDateTime signalTs, int horizonMinutes) {
        if (stdSymbol == null || stdSymbol.isBlank() || modelName == null || modelName.isBlank()
                || signalTs == null || horizonMinutes <= 0) {
            return false;
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty() || !SAFE_MODEL_PATTERN.matcher(modelName).matches()) {
            return false;
        }
        String safeSymbol = safeSymbols.get(0).replace("'", "''");
        String safeModel = modelName.replace("'", "''");
        String time = signalTs.format(CLICKHOUSE_DT_FORMATTER);
        String sql = "SELECT count() FROM ads_signal_outcome_eval_1m " +
                "WHERE std_symbol = '" + safeSymbol + "' " +
                "AND model_name = '" + safeModel + "' " +
                "AND signal_ts = toDateTime('" + time + "') " +
                "AND horizon_minutes = " + horizonMinutes;
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class);
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询信号后验评估是否存在失败: symbol={}, model={}, ts={}, horizon={}, err={}",
                    stdSymbol, modelName, signalTs, horizonMinutes, e.getMessage());
            return false;
        }
    }

    /**
     * 写入信号后验评估结果
     */
    public void insertSignalOutcomeEvaluations(List<ModelSignalOutcomeRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        String sql = "INSERT INTO ads_signal_outcome_eval_1m " +
                "(std_symbol, signal_ts, model_name, signal, score, horizon_minutes, evaluated_at, " +
                "entry_price, exit_price, return_bps, aligned_return_bps, outcome) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                ModelSignalOutcomeRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setObject(2, record.signalTs());
                ps.setString(3, record.modelName());
                ps.setString(4, record.signal());
                ps.setBigDecimal(5, record.score() == null ? BigDecimal.ZERO : record.score());
                ps.setInt(6, record.horizonMinutes() == null ? 0 : record.horizonMinutes());
                ps.setObject(7, record.evaluatedAt());
                ps.setBigDecimal(8, record.entryPrice() == null ? BigDecimal.ZERO : record.entryPrice());
                ps.setBigDecimal(9, record.exitPrice() == null ? BigDecimal.ZERO : record.exitPrice());
                ps.setBigDecimal(10, record.returnBps() == null ? BigDecimal.ZERO : record.returnBps());
                ps.setBigDecimal(11, record.alignedReturnBps() == null ? BigDecimal.ZERO : record.alignedReturnBps());
                ps.setString(12, record.outcome());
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
     * 查询当前生效模型信号。
     */
    public List<Map<String, Object>> queryActiveModelSignals(String symbol, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String sql = "SELECT std_symbol, ts, " +
                "argMax(model_name, updated_at) AS model_name, " +
                "argMax(signal, updated_at) AS signal, " +
                "argMax(score, updated_at) AS score, " +
                "argMax(gate_status, updated_at) AS gate_status, " +
                "argMax(gate_action, updated_at) AS gate_action, " +
                "argMax(recommendation_status, updated_at) AS recommendation_status, " +
                "max(updated_at) AS updated_at " +
                "FROM ads_model_signal_active_1m WHERE std_symbol = ? " +
                "GROUP BY std_symbol, ts " +
                "ORDER BY ts DESC LIMIT ?";
        try {
            @SuppressWarnings("null")
            var signalResult = clickHouseJdbcTemplate.queryForList(sql, symbol, safeLimit);
            return signalResult;
        } catch (Exception e) {
            log.warn("查询 active 模型信号失败: {}", e.getMessage());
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

    /**
     * 查询信号后验评估结果
     */
    public List<Map<String, Object>> querySignalOutcomeEvaluations(String symbol, String modelName,
            Integer horizonMinutes, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT std_symbol, signal_ts, model_name, signal, score, " +
                "horizon_minutes, evaluated_at, entry_price, exit_price, return_bps, aligned_return_bps, outcome " +
                "FROM ads_signal_outcome_eval_1m WHERE std_symbol = ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        if (modelName != null && !modelName.isBlank()) {
            sql.append("AND model_name = ? ");
            params.add(modelName);
        }
        if (horizonMinutes != null && horizonMinutes > 0) {
            sql.append("AND horizon_minutes = ? ");
            params.add(horizonMinutes);
        }
        sql.append("ORDER BY signal_ts DESC, horizon_minutes ASC LIMIT ?");
        params.add(safeLimit);
        try {
            @SuppressWarnings("null")
            var outcomeResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return outcomeResult;
        } catch (Exception e) {
            log.warn("查询信号后验评估失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 查询线上生效路径的信号后验评估结果。
     *
     * <p>这里不新增物理事实表，而是把 outcome 竞争层结果与 active signal 最新版本做投影关联：
     * compare-path 继续回答“哪个模型更好”，active-path 回答“线上真正生效的模型表现如何”。</p>
     */
    public List<Map<String, Object>> queryActiveSignalOutcomeEvaluations(String symbol,
            Integer horizonMinutes, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT o.std_symbol, o.signal_ts, o.model_name, o.signal, o.score, " +
                "o.horizon_minutes, o.evaluated_at, o.entry_price, o.exit_price, " +
                "o.return_bps, o.aligned_return_bps, o.outcome, " +
                "a.gate_status, a.gate_action, a.recommendation_status, a.updated_at AS active_updated_at, " +
                "1 AS active_path " +
                "FROM ads_signal_outcome_eval_1m o " +
                "INNER JOIN (" + latestActiveSignalSubquery() + ") a " +
                "ON o.std_symbol = a.std_symbol AND o.signal_ts = a.ts AND o.model_name = a.model_name " +
                "WHERE o.std_symbol = ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        params.add(symbol);
        if (horizonMinutes != null && horizonMinutes > 0) {
            sql.append("AND o.horizon_minutes = ? ");
            params.add(horizonMinutes);
        }
        sql.append("ORDER BY o.signal_ts DESC, o.horizon_minutes ASC LIMIT ?");
        params.add(safeLimit);
        try {
            @SuppressWarnings("null")
            var outcomeResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return outcomeResult;
        } catch (Exception e) {
            log.warn("查询 active-path 信号后验评估失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 查询信号后验聚合评分卡
     */
    public List<Map<String, Object>> querySignalOutcomeScorecards(String symbol, String modelName,
            Integer recentHours, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        int safeRecentHours = recentHours == null || recentHours <= 0
                ? 72
                : Math.min(recentHours, 24 * 30);
        LocalDateTime recentCutoff = DateTimeUtil.nowUtc().minusHours(safeRecentHours);
        StringBuilder sql = new StringBuilder("SELECT std_symbol, model_name, horizon_minutes, " +
                "count() AS sample_count, " +
                "countIf(outcome = 'HIT') AS hit_count, " +
                "countIf(outcome = 'MISS') AS miss_count, " +
                "countIf(outcome = 'NEUTRAL') AS neutral_count, " +
                "round(if(count() = 0, 0, countIf(outcome = 'HIT') / count() * 100), 2) AS hit_rate, " +
                "round(avg(return_bps), 2) AS avg_return_bps, " +
                "round(avg(aligned_return_bps), 2) AS avg_aligned_return_bps, " +
                "max(signal_ts) AS latest_signal_ts, " +
                "max(evaluated_at) AS latest_evaluated_at " +
                "FROM ads_signal_outcome_eval_1m WHERE std_symbol = ? " +
                "AND signal_ts >= ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        params.add(recentCutoff);
        if (modelName != null && !modelName.isBlank()) {
            sql.append("AND model_name = ? ");
            params.add(modelName);
        }
        sql.append("GROUP BY std_symbol, model_name, horizon_minutes " +
                "ORDER BY hit_rate DESC, avg_aligned_return_bps DESC, sample_count DESC LIMIT ?");
        params.add(safeLimit);
        try {
            @SuppressWarnings("null")
            var scorecards = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return scorecards;
        } catch (Exception e) {
            log.warn("查询信号后验评分卡失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 查询线上生效路径的后验聚合评分卡。
     */
    public List<Map<String, Object>> queryActiveSignalOutcomeScorecards(String symbol,
            Integer recentHours, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        int safeRecentHours = recentHours == null || recentHours <= 0
                ? 72
                : Math.min(recentHours, 24 * 30);
        LocalDateTime recentCutoff = DateTimeUtil.nowUtc().minusHours(safeRecentHours);
        StringBuilder sql = new StringBuilder("SELECT o.std_symbol, o.model_name, o.horizon_minutes, " +
                "count() AS sample_count, " +
                "countIf(o.outcome = 'HIT') AS hit_count, " +
                "countIf(o.outcome = 'MISS') AS miss_count, " +
                "countIf(o.outcome = 'NEUTRAL') AS neutral_count, " +
                "round(if(count() = 0, 0, countIf(o.outcome = 'HIT') / count() * 100), 2) AS hit_rate, " +
                "round(avg(o.return_bps), 2) AS avg_return_bps, " +
                "round(avg(o.aligned_return_bps), 2) AS avg_aligned_return_bps, " +
                "max(o.signal_ts) AS latest_signal_ts, " +
                "max(o.evaluated_at) AS latest_evaluated_at, " +
                "argMax(a.gate_status, a.updated_at) AS gate_status, " +
                "argMax(a.gate_action, a.updated_at) AS gate_action, " +
                "argMax(a.recommendation_status, a.updated_at) AS recommendation_status, " +
                "1 AS active_path " +
                "FROM ads_signal_outcome_eval_1m o " +
                "INNER JOIN (" + latestActiveSignalSubquery() + ") a " +
                "ON o.std_symbol = a.std_symbol AND o.signal_ts = a.ts AND o.model_name = a.model_name " +
                "WHERE o.std_symbol = ? AND o.signal_ts >= ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        params.add(symbol);
        params.add(recentCutoff);
        sql.append("GROUP BY o.std_symbol, o.model_name, o.horizon_minutes " +
                "ORDER BY hit_rate DESC, avg_aligned_return_bps DESC, sample_count DESC LIMIT ?");
        params.add(safeLimit);
        try {
            @SuppressWarnings("null")
            var scorecards = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return scorecards;
        } catch (Exception e) {
            log.warn("查询 active-path 信号后验评分卡失败: {}", e.getMessage());
            return List.of();
        }
    }

    private String latestActiveSignalSubquery() {
        return "SELECT std_symbol, ts, " +
                "argMax(model_name, updated_at) AS model_name, " +
                "argMax(gate_status, updated_at) AS gate_status, " +
                "argMax(gate_action, updated_at) AS gate_action, " +
                "argMax(recommendation_status, updated_at) AS recommendation_status, " +
                "max(updated_at) AS updated_at " +
                "FROM ads_model_signal_active_1m WHERE std_symbol = ? " +
                "GROUP BY std_symbol, ts";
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
