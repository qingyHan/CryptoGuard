package com.crypto.api.repository;

import com.crypto.api.dto.HistoricalOutcomeStatistics;
import com.crypto.api.dto.ModelDecisionRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalOutcomeRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.support.JdbcTimes;
import com.crypto.common.analytics.TechnicalFeatureSnapshot;
import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.lineage.MarketDataJdbc;
import com.crypto.common.utils.DateTimeUtil;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.ConnectionCallback;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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
    private static final DateTimeFormatter CLICKHOUSE_DATETIME64_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final DateTimeFormatter MODEL_OBSERVATION_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS");
    private static final int DECISION_RECOVERY_BATCH_SIZE = 100;
    private static final String INSERT_DECISION_PUBLICATION = """
            INSERT INTO ads_model_decision_publication (std_symbol, decision_id, decision_ts, acknowledged_at)
            SETTINGS async_insert = 0
            SELECT std_symbol, decision_id, ts, now64(6, 'UTC')
            FROM ads_model_signal_1m FINAL
            WHERE active_path = 1 AND publication_required = 1 AND decision_id != ''
            """;
    private static final Pattern SAFE_SYMBOL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,40}$");
    private static final Pattern SAFE_MODEL_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-:]{1,64}$");
    private static final Pattern SAFE_TIMEFRAME_PATTERN = Pattern.compile("^(1m|5m|15m|1h)$");

    public FeatureModelRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /** 查询事件时点已确认发布的特征；空结果与存储失败保持不同结果。 */
    public Map<String, Object> queryFeatureSnapshotAt(String symbol, LocalDateTime observedAt) {
        String sql = "SELECT std_symbol AS symbol, timeframe, ts, rsi, macd, vol, macd_ratio, "
                + "realized_volatility_20, trend, feature_version, source_window_start, source_window_end, "
                + "lookback_bars, feature_set_hash, closed_at, available_at, feature_spec_digest, fact_id "
                + "FROM " + MarketDataTables.FEATURE_AS_OF + "(observed_at = toDateTime64(?, 3, 'UTC')) "
                + "WHERE std_symbol = ? "
                + "ORDER BY ts DESC, updated_at DESC, timeframe, feature_version DESC LIMIT 1";
        List<Map<String, Object>> rows = clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            for (String field : List.of("symbol", "timeframe", "trend", "feature_version", "feature_set_hash",
                    "feature_spec_digest", "fact_id")) {
                row.put(field, rs.getString(field));
            }
            for (String field : List.of("rsi", "macd", "vol", "macd_ratio", "realized_volatility_20")) {
                row.put(field, rs.getBigDecimal(field));
            }
            for (String field : List.of("ts", "source_window_start", "source_window_end", "closed_at", "available_at")) {
                row.put(field, JdbcTimes.utcDateTime(rs, field));
            }
            row.put("lookback_bars", rs.getObject("lookback_bars"));
            return row;
        }, observedAt.truncatedTo(ChronoUnit.MILLIS).format(CLICKHOUSE_DATETIME64_FORMATTER), symbol);
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    /** 先按事件时点筛选已确认的决策，再按实际决策时间选取。 */
    public Map<String, Object> queryModelPredictionAt(String symbol, LocalDateTime observedAt) {
        String sql = "SELECT model_name, signal, score, gate_status, gate_action, recommendation_status, "
                + "model_version, feature_version, decided_at AS ts, timeframe "
                + "FROM ads_model_active_decision WHERE std_symbol = ? "
                + "AND decided_at <= toDateTime64(?, 6, 'UTC') "
                + "AND decision_id IN (SELECT decision_id FROM ads_model_decision_publication "
                + "WHERE std_symbol = ? AND acknowledged_at <= toDateTime64(?, 6, 'UTC')) "
                + "ORDER BY decided_at DESC, decision_id DESC LIMIT 1";
        String cutoff = observedAt.format(MODEL_OBSERVATION_FORMATTER);
        List<Map<String, Object>> rows = clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("symbol", symbol);
            for (String field : List.of("model_name", "signal", "gate_status", "gate_action",
                    "recommendation_status", "model_version", "feature_version", "timeframe")) {
                row.put(field, rs.getString(field));
            }
            row.put("score", rs.getBigDecimal("score"));
            row.put("ts", JdbcTimes.utcDateTime(rs, "ts"));
            return row;
        }, symbol, cutoff, symbol, cutoff);
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    /**
     * 同一交易对、方向和期限内的已回标样本；仅实测零样本为空，坏聚合不改成合法统计。
     * 统计集合包含所有非空模型/特征版本，不声称它代表当前单一模型的表现。
     */
    public Optional<HistoricalOutcomeStatistics> queryHistoricalOutcomeStatistics(
            String symbol, String signal, int horizonMinutes) {
        String sql = "SELECT count() AS sample_count, countIf(outcome = 'HIT') AS hit_count, "
                + "avg(aligned_return_bps) AS avg_aligned_return_bps "
                + "FROM ads_signal_outcome_eval_1m FINAL "
                + "WHERE std_symbol = ? AND timeframe = '1m' AND horizon_minutes = ? AND signal = ? "
                + "AND model_version != '' AND feature_version != ''";
        List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, horizonMinutes, signal);
        if (rows.size() != 1) {
            throw new DataRetrievalFailureException("Historical outcome aggregate must contain one row");
        }
        Map<String, Object> row = rows.getFirst();
        long samples = outcomeCount(row.get("sample_count"));
        long hits = outcomeCount(row.get("hit_count"));
        if (samples < 0 || hits < 0 || hits > samples) {
            throw new DataRetrievalFailureException("Historical outcome counts are inconsistent");
        }
        // ClickHouse 的空集合 avg 可为 NaN，只有确认样本为零时才将其判为 EMPTY。
        if (samples == 0) {
            return Optional.empty();
        }
        Object average = row.get("avg_aligned_return_bps");
        if (!(average instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new DataRetrievalFailureException("Historical outcome average is missing or non-finite");
        }
        return Optional.of(new HistoricalOutcomeStatistics(
                horizonMinutes, samples, (double) hits / samples, number.doubleValue() / 10_000d));
    }

    private static long outcomeCount(Object value) {
        if (!(value instanceof Number number)) {
            throw new DataRetrievalFailureException("Historical outcome count is missing or non-numeric");
        }
        try {
            return new BigDecimal(number.toString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new DataRetrievalFailureException("Historical outcome count is not a supported integer", invalid);
        }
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
                "source_window_end, lookback_bars, feature_set_hash, fact_id, closed_at, available_at, ts AS latest_ts " +
                "FROM " + MarketDataTables.FEATURE_CURRENT + " " +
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
            throw new ClickHouseQueryException("queryLatestFeatureSnapshots", e);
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
                "feature_set_hash, fact_id, closed_at, available_at, feature_spec_digest " +
                "FROM " + MarketDataTables.FEATURE_CURRENT + " " +
                "WHERE ts >= toDateTime64(?, 9, 'UTC') " +
                "AND ts < toDateTime64(?, 9, 'UTC') " +
                "AND timeframe = ? " +
                "AND std_symbol IN (" + placeholders + ") " +
                "ORDER BY std_symbol, timeframe, ts, feature_version " +
                "LIMIT " + safeLimit;
        List<Object> params = new ArrayList<>();
        params.add(JdbcTimes.clickHouseDateTime64(start));
        params.add(JdbcTimes.clickHouseDateTime64(end));
        params.add(safeTimeframe);
        params.addAll(safeSymbols);
        try {
            return clickHouseJdbcTemplate.queryForList(sql, params.toArray());
        } catch (Exception e) {
            log.warn("查询特征快照区间失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryFeatureSnapshots", e);
        }
    }

    /** 事实与写入成功后的发布确认共用同一写入合同。 */
    public void insertFeatureSnapshots(List<TechnicalFeatureSnapshot> records) {
        if (records == null || records.isEmpty()) return;
        clickHouseJdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            MarketDataJdbc.writeFeatures(connection, records);
            return null;
        });
    }

    /** 按完整事实身份查询确认，避免未确认的修订阻断自身补偿。 */
    public boolean isFeaturePublished(TechnicalFeatureSnapshot snapshot) {
        String factId = TechnicalFeatureSnapshotFactory.publicationId(snapshot);
        String sql = "SELECT count() FROM (SELECT 1 FROM " + MarketDataTables.FEATURE_FACTS
                + " WHERE std_symbol = ? AND timeframe = ? AND ts = toDateTime(?) AND feature_version = ? AND fact_id = ?"
                + " AND fact_id IN (SELECT fact_id FROM " + MarketDataTables.FEATURE_PUBLICATIONS
                + " WHERE fact_id = ?) LIMIT 1)";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class, snapshot.stdSymbol(), snapshot.timeframe(),
                    toClickHouseDateTime(snapshot.ts()), snapshot.featureVersion(), factId, factId);
            return requireCount(count) > 0;
        } catch (Exception failure) {
            log.warn("Feature publication lookup failed: type={}", failureReason(failure));
            throw new ClickHouseQueryException("isFeaturePublished", failure);
        }
    }

    /** 读失败向调度器传播，不能把数据源故障解释成首次决策。 */
    public String queryLatestDecisionContext(String symbol, String timeframe) {
        List<String> contexts = clickHouseJdbcTemplate.queryForList(
                "SELECT decision_context_hash FROM ads_model_signal_1m FINAL WHERE std_symbol = ? "
                        + "AND timeframe = ? AND active_path = 1 AND decision_id != '' "
                        + "ORDER BY ts DESC, decided_at DESC, decision_id DESC LIMIT 1",
                String.class, symbol, timeframe);
        return contexts.isEmpty() ? "" : contexts.getFirst();
    }

    /** 一次 INSERT 的所有模型行同属一分区，成功返回后才记录服务端确认。 */
    public void insertModelDecision(ModelDecisionRecord decision) {
        String row = "(" + String.join(",", Collections.nCopies(22, "?")) + ")";
        String sql = "INSERT INTO ads_model_signal_1m "
                + "(std_symbol, timeframe, ts, model_name, signal, score, model_version, feature_version, feature_ts, training_window, "
                + "decision_id, decision_context_hash, decision_context_json, decided_at, evaluation_ts, snapshot_digest, input_json, active_path, "
                + "gate_status, gate_action, recommendation_status, publication_required) SETTINGS async_insert = 0 VALUES "
                + String.join(",", Collections.nCopies(decision.signals().size(), row));
        List<Object> params = new ArrayList<>();
        for (ModelSignalRecord signal : decision.signals()) {
            Collections.addAll(params, signal.stdSymbol(), signal.timeframe(), signal.ts(), signal.modelName(), signal.signal(),
                    signal.score(), signal.modelVersion(), signal.featureVersion(), signal.featureTs(), signal.trainingWindow(),
                    decision.decisionId(), decision.contextHash(), decision.contextJson(), decision.decidedAt(), decision.evaluationTs(),
                    decision.snapshotDigest(), decision.inputJson(), decision.selectedModel().equals(signal.modelName()) ? 1 : 0,
                    decision.gateStatus(), decision.gateAction(), decision.recommendationStatus(), 1);
        }
        clickHouseJdbcTemplate.update(sql, params.toArray());
        ModelSignalRecord signal = decision.signals().getFirst();
        acknowledgeModelDecision(new ModelDecisionIdentity(signal.stdSymbol(), signal.timeframe(), signal.ts(), decision.decisionId()));
    }

    /** 确认新合同下已落库的决策。取满一个批次时继续检查积压。 */
    public boolean acknowledgePendingModelDecisions() {
        List<ModelDecisionIdentity> pending = clickHouseJdbcTemplate.query("""
                SELECT std_symbol, timeframe, ts, decision_id
                FROM ads_model_signal_1m FINAL
                WHERE active_path = 1 AND publication_required = 1 AND decision_id != ''
                AND ts + INTERVAL 180 DAY > now()
                AND (std_symbol, decision_id) NOT IN (SELECT std_symbol, decision_id FROM ads_model_decision_publication)
                ORDER BY ts, std_symbol, decision_id
                LIMIT ?
                """, (rs, rowNum) -> new ModelDecisionIdentity(rs.getString("std_symbol"), rs.getString("timeframe"),
                JdbcTimes.utcDateTime(rs, "ts"), rs.getString("decision_id")), DECISION_RECOVERY_BATCH_SIZE);
        pending.forEach(this::acknowledgeModelDecision);
        return pending.size() == DECISION_RECOVERY_BATCH_SIZE;
    }

    private void acknowledgeModelDecision(ModelDecisionIdentity decision) {
        clickHouseJdbcTemplate.update(INSERT_DECISION_PUBLICATION + """
                AND std_symbol = ? AND timeframe = ? AND ts = toDateTime(?, 'UTC') AND decision_id = ?
                AND NOT EXISTS (SELECT 1 FROM ads_model_decision_publication WHERE std_symbol = ? AND decision_id = ?)
                """, decision.symbol(), decision.timeframe(), toClickHouseDateTime(decision.ts()), decision.id(),
                decision.symbol(), decision.id());
    }

    private record ModelDecisionIdentity(String symbol, String timeframe, LocalDateTime ts, String id) {}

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
            return requireCount(count) > 0L;
        } catch (Exception e) {
            log.debug("查询模型漂移是否存在失败: symbol={}, model={}, ts={}, reason={}",
                    safeSymbol, modelName, ts, failureReason(e));
            throw new ClickHouseQueryException("existsModelDrift", e);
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
        StringBuilder sql = new StringBuilder("SELECT std_symbol, timeframe, ts, model_name, signal, score, model_version, feature_version, decision_id, decided_at, evaluation_ts " +
                "FROM ads_model_signal_1m FINAL " +
                "WHERE std_symbol IN (" + placeholders + ") " +
                "AND ts >= toDateTime64(?, 9, 'UTC') AND ts <= toDateTime64(?, 9, 'UTC') " +
                "AND model_version != '' AND feature_version != '' ");
        List<Object> params = new ArrayList<>(safeSymbols);
        params.add(JdbcTimes.clickHouseDateTime64(start));
        params.add(JdbcTimes.clickHouseDateTime64(end));
        List<Integer> requiredHorizons = horizons == null ? List.of() : horizons.stream()
                .filter(Objects::nonNull).filter(value -> value > 0).distinct().sorted().toList();
        if (!requiredHorizons.isEmpty()) {
            String horizonList = requiredHorizons.stream().map(String::valueOf).collect(Collectors.joining(","));
            sql.append("AND arrayExists(h -> evaluation_ts + toIntervalMinute(h) <= now() AND ")
                    .append("(std_symbol, timeframe, ts, model_name, model_version, feature_version, decision_id, h) NOT IN ")
                    .append("(SELECT std_symbol, timeframe, signal_ts, model_name, model_version, feature_version, decision_id, horizon_minutes ")
                    .append("FROM ads_signal_outcome_eval_1m FINAL WHERE std_symbol IN (").append(placeholders).append(") ")
                    .append("AND signal_ts >= toDateTime64(?, 9, 'UTC') AND signal_ts <= toDateTime64(?, 9, 'UTC')), [")
                    .append(horizonList).append("]) ");
            params.addAll(safeSymbols);
            params.add(JdbcTimes.clickHouseDateTime64(start));
            params.add(JdbcTimes.clickHouseDateTime64(end));
        }
        sql.append("ORDER BY decided_at DESC, std_symbol, model_name, model_version, feature_version, decision_id LIMIT ?");
        params.add(safeLimit);
        try {
            return clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
        } catch (Exception e) {
            log.warn("查询待评估模型信号失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("querySignalsForOutcomeEvaluation", e);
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
        return existsSignalOutcome(stdSymbol, timeframe, modelName, signalTs, horizonMinutes, modelVersion, featureVersion, "");
    }

    public boolean existsSignalOutcome(String stdSymbol, String timeframe, String modelName,
            LocalDateTime signalTs, int horizonMinutes, String modelVersion, String featureVersion, String decisionId) {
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
                "AND horizon_minutes = ? AND model_version = ? AND feature_version = ? AND decision_id = ?";
        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class,
                    safeSymbol, safeTimeframe, modelName, toClickHouseDateTime(signalTs), horizonMinutes,
                    modelVersion, featureVersion, decisionId);
            return requireCount(count) > 0L;
        } catch (Exception e) {
            log.debug("查询信号后验评估是否存在失败: symbol={}, model={}, ts={}, horizon={}, reason={}",
                    safeSymbol, modelName, signalTs, horizonMinutes, failureReason(e));
            throw new ClickHouseQueryException("existsSignalOutcome", e);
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
                "model_version, feature_version, decision_id, decided_at, evaluation_ts) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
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
                ps.setString(17, record.decisionId());
                ps.setObject(18, record.decidedAt());
                ps.setObject(19, record.evaluationTs());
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
                "model_version, feature_version, feature_ts, training_window, decision_id, decided_at, evaluation_ts, snapshot_digest " +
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
            var signalResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return signalResult;
        } catch (Exception e) {
            log.warn("查询模型信号失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryModelSignals", e);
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
        StringBuilder sql = new StringBuilder("SELECT *, updated_at AS latest_updated_at " +
                "FROM ads_model_active_decision WHERE std_symbol = ? ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        if (timeframe != null && !timeframe.isBlank()) {
            sql.append("AND timeframe = ? ");
            params.add(sanitizeTimeframe(timeframe));
        }
        sql.append("ORDER BY decided_at DESC, decision_id DESC LIMIT ?");
        params.add(safeLimit);
        try {
            var signalResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return signalResult;
        } catch (Exception e) {
            log.warn("查询 active 模型信号失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryActiveModelSignals", e);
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
            var driftResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return driftResult;
        } catch (Exception e) {
            log.warn("查询模型漂移失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryModelDrifts", e);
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
                "max_adverse_excursion_bps, outcome, model_version, feature_version, decision_id, decided_at, evaluation_ts, " +
                "if(decision_id = '', 'LEGACY_CLOSE', 'NEXT_OPEN') AS price_basis " +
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
            var outcomeResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return outcomeResult;
        } catch (Exception e) {
            log.warn("查询信号后验评估失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("querySignalOutcomeEvaluations", e);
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
                "o.return_bps, o.aligned_return_bps, o.max_adverse_excursion_bps, o.outcome, o.model_version, o.feature_version, o.decision_id, o.decided_at, o.evaluation_ts, " +
                "if(o.decision_id = '', 'LEGACY_CLOSE', 'NEXT_OPEN') AS price_basis, " +
                "a.gate_status, a.gate_action, a.recommendation_status, a.latest_updated_at AS active_updated_at, " +
                "1 AS active_path " +
                "FROM ads_signal_outcome_eval_1m AS o FINAL " +
                "INNER JOIN (" + latestActiveSignalSubquery() + ") a " +
                "ON o.std_symbol = a.std_symbol AND o.timeframe = a.timeframe AND o.signal_ts = a.ts " +
                "AND o.model_name = a.model_name AND o.model_version = a.model_version " +
                "AND o.feature_version = a.feature_version AND o.decision_id = a.decision_id " +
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
            var outcomeResult = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return outcomeResult;
        } catch (Exception e) {
            log.warn("查询 active-path 信号后验评估失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryActiveSignalOutcomeEvaluations", e);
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
                "if(decision_id = '', 'LEGACY_CLOSE', 'NEXT_OPEN') AS price_basis, count() AS sample_count, " +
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
            sql.append("AND decision_id != '' AND (model_name, timeframe, model_version, feature_version) IN (")
                    .append(String.join(",", Collections.nCopies(versions.size(), "(?,?,?,?)"))).append(") ");
            for (SignalVersion version : versions) {
                Collections.addAll(params, version.modelName(), version.timeframe(),
                        version.modelVersion(), version.featureVersion());
            }
        }
        sql.append("GROUP BY std_symbol, timeframe, model_name, model_version, feature_version, horizon_minutes, price_basis " +
                "ORDER BY hit_rate DESC, avg_aligned_return_bps DESC, sample_count DESC LIMIT ?");
        params.add(safeLimit);
        try {
            var scorecards = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return scorecards;
        } catch (Exception e) {
            log.warn("查询信号后验评分卡失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("querySignalOutcomeScorecards", e);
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
                "if(o.decision_id = '', 'LEGACY_CLOSE', 'NEXT_OPEN') AS price_basis, count() AS sample_count, " +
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
                "AND o.feature_version = a.feature_version AND o.decision_id = a.decision_id " +
                "WHERE o.std_symbol = ? AND o.model_version != '' AND o.feature_version != '' AND o.signal_ts >= toDateTime(?) ");
        List<Object> params = new ArrayList<>();
        params.add(symbol);
        params.add(symbol);
        params.add(toClickHouseDateTime(recentCutoff));
        sql.append("GROUP BY o.std_symbol, o.timeframe, o.model_name, o.model_version, o.feature_version, o.horizon_minutes, price_basis " +
                "ORDER BY hit_rate DESC, avg_aligned_return_bps DESC, sample_count DESC LIMIT ?");
        params.add(safeLimit);
        try {
            var scorecards = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return scorecards;
        } catch (Exception e) {
            log.warn("查询 active-path 信号后验评分卡失败: reason={}", failureReason(e));
            throw new ClickHouseQueryException("queryActiveSignalOutcomeScorecards", e);
        }
    }

    private static long requireCount(Long count) {
        if (count == null || count < 0L) {
            throw new DataRetrievalFailureException("Invalid ClickHouse count result");
        }
        return count;
    }

    private static String failureReason(Exception e) {
        return e == null ? "UnknownException" : e.getClass().getSimpleName();
    }

    private String latestActiveSignalSubquery() {
        return "SELECT *, updated_at AS latest_updated_at FROM ads_model_active_decision WHERE std_symbol = ?";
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
