package com.crypto.api.cognition.sidecar;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.controller.DataFlowMonitorController;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OrderbookSource;
import com.crypto.common.entity.AlertRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;

/**
 * Internal Data API — Python AI Sidecar 回调专用
 * <p>
 * 当 Python 端的 ReAct Tool / Evidence Source 需要读取 Java 业务数据库时，
 * 通过本 Controller 暴露的 /api/internal/* 接口拉取。
 * </p>
 * <p>
     * 鉴权：通过 {@code X-Internal-Token} 头校验（与 Python 端 JAVA_API_INTERNAL_TOKEN 一致）。
 * </p>
 * <p>
 * <b>注意</b>：本接口不对外暴露，应通过 nginx / k8s NetworkPolicy 限制只允许内部容器访问。
 * </p>
 *
 * @author Qingyang Han
 * @since 3.0.0 (Python sidecar migration)
 */
@Slf4j
@RestController
@RequestMapping("/api/internal")
@SuppressWarnings("deprecation") // Internal sidecar tools still expose legacy Java replay fallback until retired.
public class InternalDataController {

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final JdbcTemplate pgJdbcTemplate;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final CounterfactualReplayService counterfactualReplayService;
    private final ReleaseGateService releaseGateService;
    private final DataFlowMonitorController dataFlowMonitorController;
    private final LatencyMonitorService latencyMonitorService;
    private final SourceHealthEvidenceService sourceHealthEvidenceService;
    private final OrderbookSource orderbookSource;

    // [3.1.0 安全加固 C4] X-Internal-Token 鉴权已统一移交 InternalApiAuthInterceptor
    // （集中拦截 /api/internal/**，常量时间比较，fail-closed），本类不再逐方法手写校验。
    public InternalDataController(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            @Qualifier("pgJdbcTemplate") JdbcTemplate pgJdbcTemplate,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            CounterfactualReplayService counterfactualReplayService,
            ReleaseGateService releaseGateService,
            DataFlowMonitorController dataFlowMonitorController,
            LatencyMonitorService latencyMonitorService,
            SourceHealthEvidenceService sourceHealthEvidenceService,
            OrderbookSource orderbookSource) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.pgJdbcTemplate = pgJdbcTemplate;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.counterfactualReplayService = counterfactualReplayService;
        this.releaseGateService = releaseGateService;
        this.dataFlowMonitorController = dataFlowMonitorController;
        this.latencyMonitorService = latencyMonitorService;
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
        this.orderbookSource = orderbookSource;
    }

    // ─────────────────────────────────────────────────────────────────
    // 运行态证据（只读；供 Python Agent 回答 DQ/运维问题时 grounding）
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/ops/runtime")
    public Map<String, Object> getOpsRuntimeEvidence() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("source", "java-monitor-internal");
        response.put("provenance", "OBSERVED");
        response.put("observedAt", System.currentTimeMillis());
        response.put("releaseGate", readRuntimeSignal("releaseGate", releaseGateService::evaluate));
        response.put("pipeline", readRuntimeSignal("pipeline", dataFlowMonitorController::getDataFlowOverview));
        response.put("scheduler", readRuntimeSignal("scheduler", dataFlowMonitorController::getSchedulerStats));
        response.put("freshness", readRuntimeSignal("freshness", latencyMonitorService::getLatencySnapshots));
        response.put("sourceHealth", readRuntimeSignal("sourceHealth", this::readSourceHealth));
        return response;
    }

    // ─────────────────────────────────────────────────────────────────
    // K线
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/kline")
    public Object getKline(
            @RequestParam String symbol,
            @RequestParam(defaultValue = "1m") String tf,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(defaultValue = "200") int limit) {
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT symbol, `interval`, open_time, close_time, open, high, low, close, " +
                    "volume, quote_volume, trades FROM kline_data " +
                    "WHERE symbol = ? AND `interval` = ?");
            List<Object> params = new ArrayList<>();
            params.add(symbol);
            params.add(tf);
            if (start != null && !start.isBlank()) {
                sql.append(" AND open_time >= ?");
                params.add(parseTs(start));
            }
            if (end != null && !end.isBlank()) {
                sql.append(" AND open_time <= ?");
                params.add(parseTs(end));
            }
            sql.append(" ORDER BY open_time DESC LIMIT ?");
            params.add(Math.min(limit, 5000));

            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return Map.of("klines", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/kline failed: reason={}", failureReason(e));
            return Map.of(
                    "klines", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 告警列表
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/alerts")
    public Object getAlerts(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(defaultValue = "50") int limit) {
        try {
            LambdaQueryWrapper<AlertRecordPO> q = new LambdaQueryWrapper<>();
            if (symbol != null && !symbol.isBlank()) q.eq(AlertRecordPO::getSymbol, symbol);
            if (start != null && !start.isBlank()) q.ge(AlertRecordPO::getTriggerTime, parseTs(start));
            if (end != null && !end.isBlank()) q.le(AlertRecordPO::getTriggerTime, parseTs(end));
            q.orderByDesc(AlertRecordPO::getTriggerTime);
            q.last("LIMIT " + Math.min(limit, 500));
            List<AlertRecordPO> rows = alertRecordMapper.selectList(q);
            return Map.of("alerts", rows.stream().map(AlertRecordPO::toDTO).toList(), "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/alerts failed: reason={}", failureReason(e));
            return Map.of(
                    "alerts", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e));
        }
    }

    @GetMapping("/alert/{alertId}")
    public Object getAlertById(@PathVariable String alertId) {
        try {
            AlertRecord alert = null;
            try {
                Long id = Long.parseLong(alertId);
                alert = alertService.getAlertById(id);
            } catch (NumberFormatException nfe) {
                AlertRecordPO po = alertRecordMapper.selectOne(
                        new LambdaQueryWrapper<AlertRecordPO>().eq(AlertRecordPO::getAlertId, alertId));
                if (po != null) alert = po.toDTO();
            }
            if (alert == null) return ResponseEntity.status(404).body(Map.of("error", "alert_not_found"));
            return alert;
        } catch (Exception e) {
            log.warn("internal/alert failed: reason={}", failureReason(e));
            return ResponseEntity.status(500).body(Map.of(
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 套利事件
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/arbitrage")
    public Object getArbitrage(
            @RequestParam String symbol,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end) {
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT symbol, low_exchange AS exchange_a, high_exchange AS exchange_b, " +
                    "spread_pct, detected_at AS alert_time, " +
                    "multiIf(spread_pct >= 0.005, 'HIGH', spread_pct >= 0.003, 'MEDIUM', 'LOW') AS severity " +
                    "FROM ads_arbitrage_alerts WHERE symbol = ?");
            List<Object> params = new ArrayList<>();
            params.add(symbol);
            if (start != null && !start.isBlank()) {
                sql.append(" AND detected_at >= ?");
                params.add(parseTs(start));
            }
            if (end != null && !end.isBlank()) {
                sql.append(" AND detected_at <= ?");
                params.add(parseTs(end));
            }
            sql.append(" ORDER BY detected_at DESC LIMIT 200");
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return Map.of("events", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/arbitrage failed: reason={}", failureReason(e));
            return Map.of(
                    "events", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 链上事件
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/onchain")
    public Object getOnchain(
            @RequestParam String symbol,
            @RequestParam String ts,
            @RequestParam(defaultValue = "300") int windowSec) {
        try {
            LocalDateTime center = parseTs(ts);
            LocalDateTime lo = center.minusSeconds(windowSec);
            LocalDateTime hi = center.plusSeconds(windowSec);
            String sql = "SELECT std_symbol AS symbol, tx_hash, from_address AS from_addr, " +
                    "to_address AS to_addr, amount_usd AS value_usd, block_time AS event_time, " +
                    "asset, direction, confidence, source " +
                    "FROM dwd_onchain_transfer_norm " +
                    "WHERE std_symbol = ? AND block_time BETWEEN ? AND ? " +
                    "ORDER BY amount_usd DESC LIMIT 100";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, lo, hi);
            return Map.of("events", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/onchain failed: reason={}", failureReason(e));
            return Map.of(
                    "events", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 模型预测
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/model/prediction")
    public Object getModelPrediction(
            @RequestParam String symbol,
            @RequestParam String ts) {
        try {
            String sql = "SELECT std_symbol AS symbol, ts AS signal_time, score AS prediction_score, " +
                    "signal AS label, model_name, model_version, timeframe, feature_version " +
                    "FROM ads_model_signal_1m WHERE std_symbol = ? AND ts <= ? " +
                    "ORDER BY ts DESC LIMIT 1";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, parseTs(ts));
            if (rows.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_prediction"));
            return rows.get(0);
        } catch (Exception e) {
            log.warn("internal/model/prediction failed: reason={}", failureReason(e));
            return ResponseEntity.status(500).body(Map.of(
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    @GetMapping("/model/outcome/hit-rate")
    public Map<String, Object> getModelOutcomeHitRate(
            @RequestParam String symbol,
            @RequestParam(required = false) String signal,
            @RequestParam(defaultValue = "30") int horizonMinutes) {
        Map<String, Object> response = new LinkedHashMap<>();
        String normalizedSignal = normalizeDirectionSignal(signal);
        if (symbol == null || symbol.isBlank() || normalizedSignal == null) {
            response.put("historicalHitRate", null);
            return response;
        }
        int horizon = horizonMinutes > 0 ? horizonMinutes : 30;
        String sql = "SELECT count() AS sample_count, " +
                "countIf(outcome = 'HIT') AS hit_count, " +
                "avg(aligned_return_bps) AS avg_aligned_return_bps " +
                "FROM ads_signal_outcome_eval_1m " +
                "WHERE std_symbol = ? AND timeframe = '1m' AND horizon_minutes = ? AND signal = ?";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, new Object[]{symbol, horizon, normalizedSignal});
            if (rows.isEmpty()) {
                response.put("historicalHitRate", null);
                return response;
            }
            Map<String, Object> row = rows.getFirst();
            long sampleCount = toLong(row.get("sample_count"));
            if (sampleCount <= 0) {
                response.put("historicalHitRate", null);
                return response;
            }
            long hitCount = toLong(row.get("hit_count"));
            double avgAlignedReturnBps = toDouble(row.get("avg_aligned_return_bps"));
            response.put("historicalHitRate", Map.of(
                    "sampleCount", sampleCount,
                    "winRate", (double) hitCount / sampleCount,
                    "avgReturn30m", avgAlignedReturnBps / 10_000.0d));
            return response;
        } catch (Exception e) {
            log.warn("internal/model/outcome/hit-rate failed: reason={}", failureReason(e));
            response.put("historicalHitRate", null);
            response.put("error", "internal_data_unavailable");
            response.put("errorType", failureReason(e));
            return response;
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 特征快照
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/feature/snapshot")
    public Object getFeatureSnapshot(
            @RequestParam String symbol,
            @RequestParam String ts) {
        try {
            String sql = "SELECT std_symbol AS symbol, ts AS snapshot_time, rsi, macd AS macd_hist, " +
                    "vol AS volatility, vol AS volume_zscore, trend AS regime, " +
                    "feature_version, source_window_start, source_window_end, lookback_bars, feature_set_hash " +
                    "FROM ads_feature_snapshot_1m WHERE std_symbol = ? AND ts <= ? " +
                    "ORDER BY ts DESC LIMIT 1";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, parseTs(ts));
            if (rows.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_snapshot"));
            return rows.get(0);
        } catch (Exception e) {
            log.warn("internal/feature/snapshot failed: reason={}", failureReason(e));
            return ResponseEntity.status(500).body(Map.of(
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 盘口快照
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/orderbook")
    public Object getOrderbookSnapshot(
            @RequestParam String symbol,
            @RequestParam String ts) {
        try {
            Map<String, Object> snapshot = orderbookSource.latestNear(MarketEvent.builder()
                    .eventType("INTERNAL_ORDERBOOK_QUERY")
                    .symbol(symbol)
                    .triggerTime(parseTs(ts))
                    .build());
            if (snapshot == null || snapshot.isEmpty()) {
                return ResponseEntity.status(404).body(Map.of("error", "no_orderbook"));
            }
            return snapshot;
        } catch (Exception e) {
            log.warn("internal/orderbook failed: reason={}", failureReason(e));
            return ResponseEntity.status(500).body(Map.of(
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 跨源可疑事件 (3-sigma 偏离信号；由 CrossSourceValidator 写入 ads_dq_suspect_events)
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/suspect")
    public Object getSuspectEvents(
            @RequestParam String symbol,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end) {
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT event_id, timestamp AS event_time, symbol, suspect_source AS source, " +
                    "'cross_disagree' AS cause, source_median, consensus_median, deviation, stddev, deviation_sigma " +
                    "FROM ads_dq_suspect_events WHERE symbol = ?");
            List<Object> params = new ArrayList<>();
            params.add(symbol);
            if (start != null && !start.isBlank()) {
                sql.append(" AND timestamp >= ?");
                params.add(parseTs(start));
            }
            if (end != null && !end.isBlank()) {
                sql.append(" AND timestamp <= ?");
                params.add(parseTs(end));
            }
            sql.append(" ORDER BY timestamp DESC LIMIT 100");
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return Map.of("events", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/suspect failed: reason={}", failureReason(e));
            return Map.of(
                    "events", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 案例库召回 (POST: 30 维特征向量 + k → pgvector)
    // ─────────────────────────────────────────────────────────────────
    @PostMapping("/cases/recall")
    public Object recallCases(
            @RequestBody Map<String, Object> body) {
        try {
            Object vec = body.get("vector");
            Object kObj = body.getOrDefault("k", 5);
            int k = (kObj instanceof Number) ? ((Number) kObj).intValue() : 5;
            if (!(vec instanceof List<?> list) || list.size() != 30) {
                return ResponseEntity.status(400).body(Map.of("error", "vector_must_be_30_dim"));
            }
            String pgVec = "[" + String.join(",", list.stream()
                    .map(o -> String.format("%.6f", ((Number) o).doubleValue())).toList()) + "]";
            String sql = "SELECT case_id, symbol, trigger_time, event_type, message, " +
                    "post_return_30m, post_return_2h, max_drawdown_30m, max_drawdown_2h, " +
                    "status, created_at, 1.0 - (feature_vector <=> ?::vector) AS similarity " +
                    "FROM cog_case_library WHERE status = 'COMPLETED' " +
                    "ORDER BY feature_vector <=> ?::vector LIMIT ?";
            List<Map<String, Object>> cases = pgJdbcTemplate.queryForList(sql, pgVec, pgVec, Math.min(k, 20));
            return Map.of("cases", cases, "count", cases.size());
        } catch (Exception e) {
            log.warn("internal/cases/recall failed: reason={}", failureReason(e));
            return Map.of(
                    "cases", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 反事实回放（Counterfactual Replay）— 调 Java CounterfactualReplayService
    // ─────────────────────────────────────────────────────────────────
    @PostMapping("/replay/run")
    public Object runReplay(
            @RequestBody Map<String, Object> body) {
        long start = System.currentTimeMillis();
        String symbol = Objects.toString(body.getOrDefault("symbol", "BTCUSDT"));
        String targetTime = Objects.toString(body.get("targetTime"), null);
        String txHash = extractReplayTxHash(body);
        if (targetTime == null || targetTime.isBlank()) {
            return ResponseEntity.status(400).body(Map.of("error", "targetTime_required"));
        }
        CounterfactualReplayService.ReplayResult replay =
                counterfactualReplayService.replay(symbol, targetTime, txHash);
        int last = replay.getRealPrices() == null ? -1 : replay.getRealPrices().size() - 1;
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("timestamps", replay.getTimestamps());
        baseline.put("prices", replay.getRealPrices());
        baseline.put("rsi", replay.getRealRsi());
        Map<String, Object> counterfactual = new LinkedHashMap<>();
        counterfactual.put("prices", replay.getCounterfactualPrices());
        counterfactual.put("rsi", replay.getCounterfactualRsi());
        counterfactual.put("excludedTxHash", replay.getExcludedTxHash());
        counterfactual.put("excludedVolumeUsd", replay.getExcludedVolumeUsd());
        Map<String, Object> diff = new LinkedHashMap<>();
        if (last >= 0) {
            double real = replay.getRealPrices().get(last);
            double cf = replay.getCounterfactualPrices().get(last);
            diff.put("lastPriceDiff", real - cf);
            diff.put("lastPriceDiffPct", cf == 0.0 ? 0.0 : (real - cf) / cf);
        }
        diff.put("narrative", replay.getNarrative());
        return Map.of(
                "baseline", baseline,
                "counterfactual", counterfactual,
                "diff", diff,
                "elapsedMs", System.currentTimeMillis() - start
        );
    }

    private static String extractReplayTxHash(Map<String, Object> body) {
        Object direct = body.get("excludeWhaleTxHash");
        if (direct != null) {
            return direct.toString();
        }
        Object tradeIds = body.get("tradeIds");
        if (tradeIds instanceof List<?> list && !list.isEmpty() && list.get(0) != null) {
            return list.get(0).toString();
        }
        Object extra = body.get("extra");
        if (extra instanceof Map<?, ?> map) {
            Object nested = map.get("excludeWhaleTxHash");
            if (nested != null) {
                return nested.toString();
            }
        }
        return "";
    }

    // ─────────────────────────────────────────────────────────────────
    // 帮助方法
    // ─────────────────────────────────────────────────────────────────
    private Object readRuntimeSignal(String signalName, Supplier<?> supplier) {
        try {
            return supplier.get();
        } catch (Exception e) {
            log.warn("internal/ops/runtime {} failed: reason={}", signalName, failureReason(e));
            return Map.of(
                    "status", "UNAVAILABLE",
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e));
        }
    }

    private Map<String, Object> readSourceHealth() {
        return sourceHealthEvidenceService.getSourceHealth(null);
    }

    private static String failureReason(Exception e) {
        return e == null ? "UnknownException" : e.getClass().getSimpleName();
    }

    private static LocalDateTime parseTs(String s) {
        try {
            if (s.contains("T")) {
                return LocalDateTime.parse(s.replace("Z", ""), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            }
            return LocalDateTime.parse(s, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        } catch (Exception e) {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
    }

    private static String normalizeDirectionSignal(String signal) {
        if (signal == null || signal.isBlank()) {
            return null;
        }
        String normalized = signal.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "BUY", "SELL", "HOLD" -> normalized;
            default -> null;
        };
    }

    private static long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(value.toString());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static double toDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value != null) {
            try {
                return Double.parseDouble(value.toString());
            } catch (NumberFormatException ignored) {
                return 0.0d;
            }
        }
        return 0.0d;
    }
}
