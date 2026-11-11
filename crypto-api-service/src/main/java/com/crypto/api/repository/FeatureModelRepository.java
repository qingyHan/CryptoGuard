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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 特征快照与模型信号/漂移 Repository
 * <p>
 * 负责 ads_feature_snapshot_1m、ads_model_signal_1m、ads_model_drift_1h 表的读写操作。
 */
@Slf4j
@Repository
public class FeatureModelRepository {

    private final JdbcTemplate clickHouseJdbcTemplate;

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern SAFE_SYMBOL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,40}$");
    private static final Pattern SAFE_MODEL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,64}$");
    private static final Pattern SAFE_TIMEFRAME_PATTERN = Pattern.compile("^(1m|5m|15m|1h)$");

    public FeatureModelRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 查询最新的特征快照
     */
    public List<Map<String, Object>> queryLatestFeatureSnapshots(List<String> symbols) {
        return queryLatestFeatureSnapshots(symbols, null);
    }

    /**
     * 查询最新的特征快照，可按周期过滤。
     */
    public List<Map<String, Object>> queryLatestFeatureSnapshots(List<String> symbols, String timeframe) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        List<String> safeSymbols = sanitizeSymbols(symbols);
        if (safeSymbols.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(safeSymbols.size(), "?"));
        StringBuilder sql = new StringBuilder("SELECT std_symbol, timeframe, rsi, macd, vol, macd_ratio, " +
                "realized_volatility_20, trend, feature_version, feature_spec_digest, source_window_start, " +
                "source_window_end, lookback_bars, feature_set_hash, closed_at, available_at, ts AS latest_ts " +
                "FROM ads_feature_snapshot_1m FINAL " +
                "WHERE std_symbol IN (" + placeholders + ") ");
        List<Object> params = new ArrayList<>(safeSymbols);
        if (timeframe != null && !timeframe.isBlank()) {
            sql.append("AND timeframe = ? ");
            params.add(sanitizeTimeframe(timeframe));
        }
        sql.append("ORDER BY std_symbol, timeframe, ts DESC, updated_at DESC, feature_version DESC " +
                "LIMIT 1 BY std_symbol, timeframe");
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (Exception e) {
            log.warn("查询特征快照失败: reason={}", failureReason(e));
            return List.of();
        }
    }

    /**
     * 查询特征快照区间
     */
    public List<Map<String, Object>> queryFeatureSnapshots(List<String> symbols, LocalDateTime start,
            LocalDateTime end) {
        return queryFeatureSnapshots(symbols, start, end, "1m");
    }

    public List<Map<String, Object>> queryFeatureSnapshots(List<String> symbols, LocalDateTime start,
            LocalDateTime end, String timeframe) {
        return queryFeatureSnapshots(symbols, start, end, timeframe, 100_000);
    }

    /**
     * 查询受限数量的特征快照区间，供只读审计场景使用。
     */
    public List<Map<String, Object>> queryFeatureSnapshots(List<String> symbols, LocalDateTime start,
            LocalDateTime end, String timeframe, int limit) {
        if (symbols == null || symbols.isEmpty() || start == null || end == null) {
            return List.of();
        }
        List<String> safeSymbols = sanitizeSymbols(symbols);
        if (safeSymbols.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(safeSymbols.size(), "?"));
        String safeTimeframe = sanitizeTimeframe(timeframe);
        int safeLimit = Math.max(1, Math.min(limit, 100_000));
        String sql = "SELECT std_symbol, timeframe, ts, rsi, macd, vol, macd_ratio, realized_volatility_20, " +
                "trend, feature_version, source_window_start, source_window_end, lookback_bars, " +
                "feature_set_hash, closed_at, available_at, feature_spec_digest " +
                "FROM ads_feature_snapshot_1m FINAL " +
                "WHERE ts >= toDateTime(?) " +
                "AND ts < toDateTime(?) " +
                "AND timeframe = ? " +
                "AND std_symbol IN (" + placeholders + ") " +
                "ORDER BY std_symbol, timeframe, ts, feature_version " +
                "LIMIT " + safeLimit;
        List<Object> params = new ArrayList<>();
        params.add(toClickHouseDateTime(start));
        params.add(toClickHouseDateTime(end));
        params.add(safeTimeframe);
        params.addAll(safeSymbols);
        try {
            return clickHouseJdbcTemplate.queryForList(sql, params.toArray());
        } catch (Exception e) {
            log.warn("查询特征快照区间失败: reason={}", failureReason(e));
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
        String sql = "INSERT INTO ads_feature_snapshot_1m " +
                "(std_symbol, timeframe, ts, rsi, macd, vol, macd_ratio, realized_volatility_20, trend, " +
                "feature_version, source_window_start, source_window_end, lookback_bars, feature_set_hash, " +
                "closed_at, available_at, feature_spec_digest) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                FeatureSnapshotRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setString(2, record.timeframe() == null ? "1m" : record.timeframe());
                ps.setObject(3, record.ts());
                ps.setBigDecimal(4, record.rsi() == null ? BigDecimal.ZERO : record.rsi());
                ps.setBigDecimal(5, record.macd() == null ? BigDecimal.ZERO : record.macd());
                ps.setBigDecimal(6, record.vol() == null ? BigDecimal.ZERO : record.vol());
                if (record.macdRatio() == null) {
                    ps.setNull(7, java.sql.Types.DECIMAL);
                } else {
                    ps.setBigDecimal(7, record.macdRatio());
                }
                if (record.realizedVolatility20() == null) {
                    ps.setNull(8, java.sql.Types.DECIMAL);
                } else {
                    ps.setBigDecimal(8, record.realizedVolatility20());
                }
                ps.setString(9, record.trend() == null ? "FLAT" : record.trend());
                ps.setString(10, record.featureVersion() == null ? "technical-1m" : record.featureVersion());
                ps.setObject(11, record.sourceWindowStart());
                ps.setObject(12, record.sourceWindowEnd() == null ? record.ts() : record.sourceWindowEnd());
                ps.setInt(13, Math.max(0, record.lookbackBars()));
                ps.setString(14, record.featureSetHash() == null ? "" : record.featureSetHash());
                ps.setObject(15, record.closedAt());
                ps.setObject(16, record.availableAt());
                ps.setString(17, record.featureSpecDigest() == null ? "" : record.featureSpecDigest());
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
        return existsFeatureSnapshot(stdSymbol, "1m", ts);
    }

    public boolean existsFeatureSnapshot(String stdSymbol, String timeframe, LocalDateTime ts) {
        if (stdSymbol == null || stdSymbol.isBlank() || ts == null) {
            return false;
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty()) {
            return false;
        }
        String safeSymbol = safeSymbols.get(0);
        String safeTimeframe = sanitizeTimeframe(timeframe);
        String sql = "SELECT count() FROM ads_feature_snapshot_1m " +
                "WHERE std_symbol = ? " +
                "AND timeframe = ? " +
                "AND ts = toDateTime(?)";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(
                    sql, Long.class, safeSymbol, safeTimeframe, toClickHouseDateTime(ts));
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询特征快照是否存在失败: symbol={}, ts={}, reason={}",
                    safeSymbol, ts, failureReason(e));
            return false;
        }
    }

    /**
     * 判断模型信号是否已存在（用于避免重复写入）
     */
    public boolean existsModelSignal(String stdSymbol, String modelName, LocalDateTime ts) {
        return existsModelSignal(stdSymbol, "1m", modelName, ts);
    }

    public boolean existsModelSignal(String stdSymbol, String timeframe, String modelName, LocalDateTime ts) {
        return existsModelSignal(stdSymbol, timeframe, modelName, ts, null, null);
    }

    public boolean existsModelSignal(String stdSymbol, String timeframe, String modelName, LocalDateTime ts,
            String modelVersion, String featureVersion) {
        if (stdSymbol == null || stdSymbol.isBlank() || modelName == null || modelName.isBlank() || ts == null) {
            return false;
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty() || !SAFE_MODEL_PATTERN.matcher(modelName).matches()) {
            return false;
        }
        String safeSymbol = safeSymbols.get(0);
        String safeTimeframe = sanitizeTimeframe(timeframe);
        StringBuilder sql = new StringBuilder("SELECT count() FROM ads_model_signal_1m " +
                "WHERE std_symbol = ? " +
                "AND timeframe = ? " +
                "AND model_name = ? " +
                "AND ts = toDateTime(?)");
        List<Object> params = new ArrayList<>(List.of(safeSymbol, safeTimeframe, modelName, toClickHouseDateTime(ts)));
        if (modelVersion != null && featureVersion != null) {
            sql.append(" AND model_version = ? AND feature_version = ?");
            params.add(modelVersion);
            params.add(featureVersion);
        }
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(
                    sql.toString(), Long.class, params.toArray());
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询模型信号是否存在失败: symbol={}, model={}, ts={}, reason={}",
                    safeSymbol, modelName, ts, failureReason(e));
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
        String sql = "INSERT INTO ads_model_signal_1m " +
                "(std_symbol, timeframe, ts, model_name, signal, score, model_version, feature_version, feature_ts, training_window) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                ModelSignalRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setString(2, record.timeframe() == null ? "1m" : record.timeframe());
                ps.setObject(3, record.ts());
                ps.setString(4, record.modelName());
                ps.setString(5, record.signal());
                ps.setBigDecimal(6, record.score() == null ? BigDecimal.ZERO : record.score());
                ps.setString(7, record.modelVersion() == null ? "" : record.modelVersion());
                ps.setString(8, record.featureVersion() == null ? "" : record.featureVersion());
                ps.setObject(9, record.featureTs() == null ? record.ts() : record.featureTs());
                ps.setString(10, record.trainingWindow() == null ? "" : record.trainingWindow());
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
        return queryLatestActiveModelSignal(stdSymbol, "1m", ts);
    }

    public Map<String, Object> queryLatestActiveModelSignal(String stdSymbol, String timeframe, LocalDateTime ts) {
        if (stdSymbol == null || stdSymbol.isBlank() || ts == null) {
            return Map.of();
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty()) {
            return Map.of();
        }
        String safeSymbol = safeSymbols.get(0);
        String safeTimeframe = sanitizeTimeframe(timeframe);
        String sql = "SELECT std_symbol, timeframe, ts, " +
                "argMax(model_name, updated_at) AS model_name, " +
                "argMax(signal, updated_at) AS signal, " +
                "argMax(score, updated_at) AS score, " +
                "argMax(gate_status, updated_at) AS gate_status, " +
                "argMax(gate_action, updated_at) AS gate_action, " +
                "argMax(recommendation_status, updated_at) AS recommendation_status, " +
                "argMax(model_version, updated_at) AS model_version, " +
                "argMax(feature_version, updated_at) AS feature_version, " +
                "argMax(feature_ts, updated_at) AS feature_ts, " +
                "argMax(training_window, updated_at) AS training_window, " +
                "max(updated_at) AS latest_updated_at " +
                "FROM ads_model_signal_active_1m " +
                "WHERE std_symbol = ? AND timeframe = ? AND ts = toDateTime(?) " +
                "GROUP BY std_symbol, timeframe, ts LIMIT 1";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, safeSymbol, safeTimeframe, toClickHouseDateTime(ts));
            return rows.isEmpty() ? Map.of() : rows.get(0);
        } catch (Exception e) {
            log.debug("查询 latest active 模型信号失败: symbol={}, ts={}, reason={}",
                    safeSymbol, ts, failureReason(e));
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
                "(std_symbol, timeframe, ts, model_name, signal, score, gate_status, gate_action, recommendation_status, updated_at, " +
                "model_version, feature_version, feature_ts, training_window) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                ActiveModelSignalRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setString(2, record.timeframe() == null ? "1m" : record.timeframe());
                ps.setObject(3, record.ts());
                ps.setString(4, record.modelName());
                ps.setString(5, record.signal());
                ps.setBigDecimal(6, record.score() == null ? BigDecimal.ZERO : record.score());
                ps.setString(7, record.gateStatus());
                ps.setString(8, record.gateAction());
                ps.setString(9, record.recommendationStatus());
                ps.setObject(10, record.updatedAt());
                ps.setString(11, record.modelVersion() == null ? "" : record.modelVersion());
                ps.setString(12, record.featureVersion() == null ? "" : record.featureVersion());
                ps.setObject(13, record.featureTs() == null ? record.ts() : record.featureTs());
                ps.setString(14, record.trainingWindow() == null ? "" : record.trainingWindow());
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
        String safeSymbol = safeSymbols.get(0);
        String sql = "SELECT count() FROM ads_model_drift_1h " +
                "WHERE std_symbol = ? " +
                "AND model_name = ? " +
                "AND ts = ?";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class, safeSymbol, modelName, ts);
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询模型漂移是否存在失败: symbol={}, model={}, ts={}, reason={}",
                    safeSymbol, modelName, ts, failureReason(e));
            return false;
        }
    }

    /**
     * 查询待评估的模型信号
     */
    public List<Map<String, Object>> querySignalsForOutcomeEvaluation(List<String> symbols,
            LocalDateTime start, LocalDateTime end, int limit) {
        return querySignalsForOutcomeEvaluation(symbols, start, end, limit, List.of());
    }

    public List<Map<String, Object>> querySignalsForOutcomeEvaluation(List<String> symbols,
            LocalDateTime start, LocalDateTime end, int limit, List<Integer> horizons) {
        if (symbols == null || symbols.isEmpty() || start == null || end == null) {
            return List.of();
        }
        List<String> safeSymbols = sanitizeSymbols(symbols);
        if (safeSymbols.isEmpty()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        String placeholders = String.join(",", Collections.nCopies(safeSymbols.size(), "?"));
        StringBuilder sql = new StringBuilder("SELECT std_symbol, timeframe, ts, model_name, signal, score, model_version, feature_version " +
                "FROM ads_model_signal_1m FINAL " +
                "WHERE std_symbol IN (" + placeholders + ") " +
                "AND ts >= toDateTime(?, 'UTC') AND ts <= toDateTime(?, 'UTC') " +
                "AND model_version != '' AND feature_version != '' ");
        List<Object> params = new ArrayList<>(safeSymbols);
        params.add(toClickHouseDateTime(start));
        params.add(toClickHouseDateTime(end));
        List<Integer> requiredHorizons = horizons == null ? List.of() : horizons.stream()
                .filter(Objects::nonNull).filter(value -> value > 0).distinct().sorted().toList();
        if (!requiredHorizons.isEmpty()) {
            String horizonList = requiredHorizons.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
            sql.append("AND arrayExists(h -> ts + toIntervalMinute(h) <= now() AND ")
                    .append("(std_symbol, timeframe, ts, model_name, model_version, feature_version, h) NOT IN ")
                    .append("(SELECT std_symbol, timeframe, signal_ts, model_name, model_version, feature_version, horizon_minutes ")
                    .append("FROM ads_signal_outcome_eval_1m FINAL WHERE std_symbol IN (").append(placeholders).append(") ")
                    .append("AND signal_ts >= toDateTime(?, 'UTC') AND signal_ts <= toDateTime(?, 'UTC')), [")
                    .append(horizonList).append("]) ");
            params.addAll(safeSymbols);
            params.add(toClickHouseDateTime(start));
            params.add(toClickHouseDateTime(end));
        }
        sql.append("ORDER BY ts DESC, std_symbol, model_name, model_version, feature_version LIMIT ?");
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (Exception e) {
            log.warn("查询待评估模型信号失败: reason={}", failureReason(e));
            return List.of();
        }
    }

    /**
     * 判断信号后验评估是否已存在
     */
    public boolean existsSignalOutcome(String stdSymbol, String modelName, LocalDateTime signalTs, int horizonMinutes) {
        return existsSignalOutcome(stdSymbol, "1m", modelName, signalTs, horizonMinutes);
    }

    public boolean existsSignalOutcome(String stdSymbol, String timeframe, String modelName,
            LocalDateTime signalTs, int horizonMinutes) {
        return existsSignalOutcome(stdSymbol, timeframe, modelName, signalTs, horizonMinutes, "", "");
    }

    public boolean existsSignalOutcome(String stdSymbol, String timeframe, String modelName,
            LocalDateTime signalTs, int horizonMinutes, String modelVersion, String featureVersion) {
        if (stdSymbol == null || stdSymbol.isBlank() || modelName == null || modelName.isBlank()
                || signalTs == null || horizonMinutes <= 0) {
            return false;
        }
        List<String> safeSymbols = sanitizeSymbols(List.of(stdSymbol));
        if (safeSymbols.isEmpty() || !SAFE_MODEL_PATTERN.matcher(modelName).matches()) {
            return false;
        }
        String safeSymbol = safeSymbols.get(0);
        String safeTimeframe = sanitizeTimeframe(timeframe);
        String sql = "SELECT count() FROM ads_signal_outcome_eval_1m " +
                "WHERE std_symbol = ? " +
                "AND timeframe = ? " +
                "AND model_name = ? " +
                "AND signal_ts = toDateTime(?) " +
                "AND horizon_minutes = ? AND model_version = ? AND feature_version = ?";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class,
                    safeSymbol, safeTimeframe, modelName, toClickHouseDateTime(signalTs), horizonMinutes,
                    modelVersion, featureVersion);
            return count != null && count > 0;
        } catch (Exception e) {
            log.debug("查询信号后验评估是否存在失败: symbol={}, model={}, ts={}, horizon={}, reason={}",
                    safeSymbol, modelName, signalTs, horizonMinutes, failureReason(e));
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
                "(std_symbol, timeframe, signal_ts, model_name, signal, score, horizon_minutes, evaluated_at, " +
                "entry_price, exit_price, return_bps, aligned_return_bps, max_adverse_excursion_bps, outcome, " +
                "model_version, feature_version) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(@NonNull PreparedStatement ps, int i) throws SQLException {
                ModelSignalOutcomeRecord record = records.get(i);
                ps.setString(1, record.stdSymbol());
                ps.setString(2, record.timeframe() == null ? "1m" : sanitizeTimeframe(record.timeframe()));
                ps.setObject(3, record.signalTs());
                ps.setString(4, record.modelName());
                ps.setString(5, record.signal());
                ps.setBigDecimal(6, record.score() == null ? BigDecimal.ZERO : record.score());
                ps.setInt(7, record.horizonMinutes() == null ? 0 : record.horizonMinutes());
                ps.setObject(8, record.evaluatedAt());
                ps.setBigDecimal(9, record.entryPrice() == null ? BigDecimal.ZERO : record.entryPrice());
                ps.setBigDecimal(10, record.exitPrice() == null ? BigDecimal.ZERO : record.exitPrice());
                ps.setBigDecimal(11, record.returnBps() == null ? BigDecimal.ZERO : record.returnBps());
                ps.setBigDecimal(12, record.alignedReturnBps() == null ? BigDecimal.ZERO : record.alignedReturnBps());
                ps.setBigDecimal(13, record.maxAdverseExcursionBps() == null
                        ? BigDecimal.ZERO : record.maxAdverseExcursionBps());
                ps.setString(14, record.outcome());
                ps.setString(15, record.modelVersion());
                ps.setString(16, record.featureVersion());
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
        return queryModelSignals(symbol, modelName, null, limit);
    }

    public List<Map<String, Object>> queryModelSignals(String symbol, String modelName, String timeframe, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT std_symbol, timeframe, ts, model_name, signal, score, " +
                "model_version, feature_version, feature_ts, training_window " +
                "FROM ads_model_signal_1m FINAL WHERE std_symbol = ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        if (timeframe != null && !timeframe.isBlank()) {
            sql.append("AND timeframe = ? ");
            params.add(sanitizeTimeframe(timeframe));
        }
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
            log.warn("查询模型信号失败: reason={}", failureReason(e));
            return List.of();
        }
    }

    /**
     * 查询当前生效模型信号。
     */
    public List<Map<String, Object>> queryActiveModelSignals(String symbol, int limit) {
        return queryActiveModelSignals(symbol, null, limit);
    }

    public List<Map<String, Object>> queryActiveModelSignals(String symbol, String timeframe, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT std_symbol, timeframe, ts, " +
                "argMax(model_name, updated_at) AS model_name, " +
                "argMax(signal, updated_at) AS signal, " +
                "argMax(score, updated_at) AS score, " +
                "argMax(gate_status, updated_at) AS gate_status, " +
                "argMax(gate_action, updated_at) AS gate_action, " +
                "argMax(recommendation_status, updated_at) AS recommendation_status, " +
                "argMax(model_version, updated_at) AS model_version, " +
                "argMax(feature_version, updated_at) AS feature_version, " +
                "argMax(feature_ts, updated_at) AS feature_ts, " +
                "argMax(training_window, updated_at) AS training_window, " +
                "max(updated_at) AS latest_updated_at " +
                "FROM ads_model_signal_active_1m WHERE std_symbol = ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        if (timeframe != null && !timeframe.isBlank()) {
            sql.append("AND timeframe = ? ");
            params.add(sanitizeTimeframe(timeframe));
        }
        sql.append("GROUP BY std_symbol, timeframe, ts " +
                "ORDER BY ts DESC LIMIT ?");
        params.add(safeLimit);
        try {
            @SuppressWarnings("null")
            var signalResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return signalResult;
        } catch (Exception e) {
            log.warn("查询 active 模型信号失败: reason={}", failureReason(e));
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
                "FROM ads_model_drift_1h FINAL WHERE std_symbol = ? ");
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
            log.warn("查询模型漂移失败: reason={}", failureReason(e));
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
        StringBuilder sql = new StringBuilder("SELECT std_symbol, timeframe, signal_ts, model_name, signal, score, " +
                "horizon_minutes, evaluated_at, entry_price, exit_price, return_bps, aligned_return_bps, " +
                "max_adverse_excursion_bps, outcome, model_version, feature_version " +
                "FROM ads_signal_outcome_eval_1m FINAL WHERE std_symbol = ? AND model_version != '' AND feature_version != '' ");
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
            log.warn("查询信号后验评估失败: reason={}", failureReason(e));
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
        StringBuilder sql = new StringBuilder("SELECT o.std_symbol, o.timeframe, o.signal_ts, o.model_name, o.signal, o.score, " +
                "o.horizon_minutes, o.evaluated_at, o.entry_price, o.exit_price, " +
                "o.return_bps, o.aligned_return_bps, o.max_adverse_excursion_bps, o.outcome, o.model_version, o.feature_version, " +
                "a.gate_status, a.gate_action, a.recommendation_status, a.latest_updated_at AS active_updated_at, " +
                "1 AS active_path " +
                "FROM ads_signal_outcome_eval_1m AS o FINAL " +
                "INNER JOIN (" + latestActiveSignalSubquery() + ") a " +
                "ON o.std_symbol = a.std_symbol AND o.timeframe = a.timeframe AND o.signal_ts = a.ts " +
                "AND o.model_name = a.model_name AND o.model_version = a.model_version " +
                "AND o.feature_version = a.feature_version " +
                "WHERE o.std_symbol = ? AND o.model_version != '' AND o.feature_version != '' ");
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
            log.warn("查询 active-path 信号后验评估失败: reason={}", failureReason(e));
            return List.of();
        }
    }

    /**
     * 查询信号后验聚合评分卡
     */
    public List<Map<String, Object>> querySignalOutcomeScorecards(String symbol, String modelName,
            Integer recentHours, int limit) {
        return querySignalOutcomeScorecards(symbol, modelName, recentHours, limit, null);
    }

    public record SignalVersion(String modelName, String timeframe, String modelVersion, String featureVersion) {}

    public List<Map<String, Object>> querySignalOutcomeScorecards(String symbol, String modelName,
            Integer recentHours, int limit, List<SignalVersion> versions) {
        if (versions != null && versions.isEmpty()) {
            return List.of();
        }
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        int safeRecentHours = recentHours == null || recentHours <= 0
                ? 72
                : Math.min(recentHours, 24 * 30);
        LocalDateTime recentCutoff = DateTimeUtil.nowUtc().minusHours(safeRecentHours);
        StringBuilder sql = new StringBuilder("SELECT std_symbol, timeframe, model_name, model_version, feature_version, horizon_minutes, " +
                "count() AS sample_count, " +
                "countIf(outcome = 'HIT') AS hit_count, " +
                "countIf(outcome = 'MISS') AS miss_count, " +
                "countIf(outcome = 'NEUTRAL') AS neutral_count, " +
                "round(if(count() = 0, 0, countIf(outcome = 'HIT') / count() * 100), 2) AS hit_rate, " +
                "round(avg(return_bps), 2) AS avg_return_bps, " +
                "round(avg(aligned_return_bps), 2) AS avg_aligned_return_bps, " +
                "round(avg(max_adverse_excursion_bps), 2) AS avg_max_adverse_excursion_bps, " +
                "max(signal_ts) AS latest_signal_ts, " +
                "max(evaluated_at) AS latest_evaluated_at " +
                "FROM ads_signal_outcome_eval_1m FINAL WHERE std_symbol = ? AND model_version != '' AND feature_version != '' " +
                "AND signal_ts >= toDateTime(?) ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        params.add(toClickHouseDateTime(recentCutoff));
        if (modelName != null && !modelName.isBlank()) {
            sql.append("AND model_name = ? ");
            params.add(modelName);
        }
        if (versions != null) {
            sql.append("AND (model_name, timeframe, model_version, feature_version) IN (")
                    .append(String.join(",", Collections.nCopies(versions.size(), "(?,?,?,?)"))).append(") ");
            for (SignalVersion version : versions) {
                Collections.addAll(params, version.modelName(), version.timeframe(),
                        version.modelVersion(), version.featureVersion());
            }
        }
        sql.append("GROUP BY std_symbol, timeframe, model_name, model_version, feature_version, horizon_minutes " +
                "ORDER BY hit_rate DESC, avg_aligned_return_bps DESC, sample_count DESC LIMIT ?");
        params.add(safeLimit);
        try {
            @SuppressWarnings("null")
            var scorecards = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return scorecards;
        } catch (Exception e) {
            log.warn("查询信号后验评分卡失败: reason={}", failureReason(e));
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
        StringBuilder sql = new StringBuilder("SELECT o.std_symbol, o.timeframe, o.model_name, o.model_version, o.feature_version, o.horizon_minutes, " +
                "count() AS sample_count, " +
                "countIf(o.outcome = 'HIT') AS hit_count, " +
                "countIf(o.outcome = 'MISS') AS miss_count, " +
                "countIf(o.outcome = 'NEUTRAL') AS neutral_count, " +
                "round(if(count() = 0, 0, countIf(o.outcome = 'HIT') / count() * 100), 2) AS hit_rate, " +
                "round(avg(o.return_bps), 2) AS avg_return_bps, " +
                "round(avg(o.aligned_return_bps), 2) AS avg_aligned_return_bps, " +
                "round(avg(o.max_adverse_excursion_bps), 2) AS avg_max_adverse_excursion_bps, " +
                "max(o.signal_ts) AS latest_signal_ts, " +
                "max(o.evaluated_at) AS latest_evaluated_at, " +
                "argMax(a.gate_status, a.latest_updated_at) AS gate_status, " +
                "argMax(a.gate_action, a.latest_updated_at) AS gate_action, " +
                "argMax(a.recommendation_status, a.latest_updated_at) AS recommendation_status, " +
                "1 AS active_path " +
                "FROM ads_signal_outcome_eval_1m AS o FINAL " +
                "INNER JOIN (" + latestActiveSignalSubquery() + ") a " +
                "ON o.std_symbol = a.std_symbol AND o.timeframe = a.timeframe AND o.signal_ts = a.ts " +
                "AND o.model_name = a.model_name AND o.model_version = a.model_version " +
                "AND o.feature_version = a.feature_version " +
                "WHERE o.std_symbol = ? AND o.model_version != '' AND o.feature_version != '' AND o.signal_ts >= toDateTime(?) ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        params.add(symbol);
        params.add(toClickHouseDateTime(recentCutoff));
        sql.append("GROUP BY o.std_symbol, o.timeframe, o.model_name, o.model_version, o.feature_version, o.horizon_minutes " +
                "ORDER BY hit_rate DESC, avg_aligned_return_bps DESC, sample_count DESC LIMIT ?");
        params.add(safeLimit);
        try {
            @SuppressWarnings("null")
            var scorecards = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return scorecards;
        } catch (Exception e) {
            log.warn("查询 active-path 信号后验评分卡失败: reason={}", failureReason(e));
            return List.of();
        }
    }

    private static String failureReason(Exception e) {
        return e == null ? "UnknownException" : e.getClass().getSimpleName();
    }

    private String latestActiveSignalSubquery() {
        return "SELECT std_symbol, timeframe, ts, " +
                "argMax(model_name, updated_at) AS model_name, " +
                "argMax(gate_status, updated_at) AS gate_status, " +
                "argMax(gate_action, updated_at) AS gate_action, " +
                "argMax(recommendation_status, updated_at) AS recommendation_status, " +
                "argMax(model_version, updated_at) AS model_version, " +
                "argMax(feature_version, updated_at) AS feature_version, " +
                "argMax(feature_ts, updated_at) AS feature_ts, " +
                "argMax(training_window, updated_at) AS training_window, " +
                "max(updated_at) AS latest_updated_at " +
                "FROM ads_model_signal_active_1m WHERE std_symbol = ? " +
                "GROUP BY std_symbol, timeframe, ts";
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

    private String sanitizeTimeframe(String timeframe) {
        String value = timeframe == null || timeframe.isBlank() ? "1m" : timeframe.trim();
        return SAFE_TIMEFRAME_PATTERN.matcher(value).matches() ? value : "1m";
    }

    private static String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }
}
