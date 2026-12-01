package com.crypto.api.cognition.sidecar;

import com.crypto.common.constants.MarketDataTables;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OrderbookSource;
import com.crypto.cognition.evidence.source.ModelPredictionSource;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;
import com.crypto.cognition.caselib.PgvectorClient;

/**
 * Internal Data API — Python AI Sidecar 回调专用
 * <p>
 * 当 Python 端的受限工具/证据源需要读取 Java 业务数据库时，
 * 通过本 Controller 暴露的 /api/internal/* 接口拉取。
 * </p>
 * <p>
 * 鉴权：通过 {@code X-Internal-Token} 头校验（与 Python 端 JAVA_API_INTERNAL_TOKEN 一致）。
 * </p>
 * <p>
 * <b>注意</b>：本接口不对外暴露，应通过 nginx / k8s NetworkPolicy 限制只允许内部容器访问。
 * </p>
 *
 */
@Slf4j
@RestController
@RequestMapping("/api/internal")
public class InternalDataController {

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ClickHouseRepository clickHouseRepository;
    private final JdbcTemplate pgJdbcTemplate;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final ReleaseGateService releaseGateService;
    private final DataFlowMonitorService dataFlowMonitorService;
    private final LatencyMonitorService latencyMonitorService;
    private final SourceHealthEvidenceService sourceHealthEvidenceService;
    private final OrderbookSource orderbookSource;
    private final DqDiagnosisService dqDiagnosisService;
    private final ModelPredictionSource modelPredictionSource;

    // X-Internal-Token 鉴权已统一移交 InternalApiAuthInterceptor。
    // （集中拦截 /api/internal/**，常量时间比较，fail-closed），本类不再逐方法手写校验。
    public InternalDataController(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            ClickHouseRepository clickHouseRepository,
            @Qualifier("pgJdbcTemplate") JdbcTemplate pgJdbcTemplate,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            ReleaseGateService releaseGateService,
            DataFlowMonitorService dataFlowMonitorService,
            LatencyMonitorService latencyMonitorService,
            SourceHealthEvidenceService sourceHealthEvidenceService,
            OrderbookSource orderbookSource,
            DqDiagnosisService dqDiagnosisService,
            ModelPredictionSource modelPredictionSource) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.clickHouseRepository = clickHouseRepository;
        this.pgJdbcTemplate = pgJdbcTemplate;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.releaseGateService = releaseGateService;
        this.dataFlowMonitorService = dataFlowMonitorService;
        this.latencyMonitorService = latencyMonitorService;
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
        this.orderbookSource = orderbookSource;
        this.dqDiagnosisService = dqDiagnosisService;
        this.modelPredictionSource = modelPredictionSource;
    }

    /** Flink DQ 作业使用内部令牌调用，避免伪造最终用户 JWT。 */
    @PostMapping("/dq/diagnose")
    public DqDiagnoseResponse diagnoseDq(@Valid @RequestBody DqDiagnoseRequest request) {
        return dqDiagnosisService.diagnose(request);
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
        response.put("pipeline", readRuntimeSignal("pipeline", dataFlowMonitorService::getDataFlowOverview));
        response.put("scheduler", readRuntimeSignal("scheduler", dataFlowMonitorService::getSchedulerStats));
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
            LocalDateTime startTime = start == null || start.isBlank() ? null : parseTs(start);
            LocalDateTime endTime = end == null || end.isBlank() ? null : parseTs(end);
            List<Map<String, Object>> rows = clickHouseRepository.queryCanonicalKlineData(
                    symbol, tf, startTime, endTime, Math.max(1, Math.min(limit, 5000))).stream()
                    .map(InternalDataController::toKlineRow)
                    .toList();
            return Map.of("klines", rows, "count", rows.size(),
                    "source", "canonical-kline", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowInvalidParameter(e);
            log.warn("internal/kline failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "klines", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    private static Map<String, Object> toKlineRow(KlineData kline) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("symbol", kline.getSymbol());
        row.put("interval", kline.getInterval());
        row.put("open_time", kline.getOpenTime());
        row.put("close_time", kline.getCloseTime());
        row.put("open", kline.getOpen());
        row.put("high", kline.getHigh());
        row.put("low", kline.getLow());
        row.put("close", kline.getClose());
        row.put("volume", kline.getVolume());
        row.put("quote_volume", kline.getQuoteVolume());
        row.put("trades", kline.getTrades());
        row.put("insert_time", kline.getInsertTime());
        return row;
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
        var principal = CurrentUserContext.get();
        if (principal == null || principal.getUserId() == null || principal.getTenantId() == null) {
            return missingAlertPrincipal();
        }
        try {
            LambdaQueryWrapper<AlertRecordPO> q = new LambdaQueryWrapper<>();
            if (symbol != null && !symbol.isBlank()) q.eq(AlertRecordPO::getSymbol, symbol);
            if (start != null && !start.isBlank()) q.ge(AlertRecordPO::getTriggerTime, parseTs(start));
            if (end != null && !end.isBlank()) q.le(AlertRecordPO::getTriggerTime, parseTs(end));
            q.orderByDesc(AlertRecordPO::getTriggerTime);
            q.last("LIMIT " + Math.max(1, Math.min(limit, 500)));
            // Sidecar 只允许读取当前主体可见的告警；内部 token 本身不代表最终用户授权。
            q.eq(AlertRecordPO::getTenantId, principal.getTenantId());
            if (!principal.hasRole("ADMIN")) {
                q.and(scope -> scope.isNull(AlertRecordPO::getUserId)
                        .or().eq(AlertRecordPO::getUserId, principal.getUserId()));
            }
            List<AlertRecordPO> rows = alertRecordMapper.selectList(q);
            return Map.of("alerts", rows.stream().map(AlertRecordPO::toDTO).toList(), "count", rows.size(),
                    "source", "mysql/alert_record", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowInvalidParameter(e);
            log.warn("internal/alerts failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "alerts", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    @GetMapping("/alert/{alertId}")
    public Object getAlertById(@PathVariable String alertId) {
        var principal = CurrentUserContext.get();
        if (principal == null || principal.getUserId() == null || principal.getTenantId() == null) {
            return missingAlertPrincipal();
        }
        try {
            AlertRecord alert;
            try {
                Long id = Long.parseLong(alertId);
                alert = alertService.getAlertById(id);
            } catch (NumberFormatException nfe) {
                alert = alertService.getAlertByExternalId(alertId);
            }
            if (alert == null || !principal.getTenantId().equals(alert.getTenantId())) {
                return ResponseEntity.status(404).body(Map.of("error", "alert_not_found"));
            }
            return alert;
        } catch (Exception e) {
            log.warn("internal/alert failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    private static ResponseEntity<Map<String, String>> missingAlertPrincipal() {
        return ResponseEntity.status(401).body(Map.of("error", "principal_context_required"));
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
                    "FROM ads_arbitrage_alerts FINAL WHERE symbol = ?");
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
            return Map.of("events", rows, "count", rows.size(),
                    "source", "clickhouse/ads_arbitrage_alerts", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowInvalidParameter(e);
            log.warn("internal/arbitrage failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "events", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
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
            int boundedWindow = Math.max(1, Math.min(windowSec, 86_400));
            LocalDateTime lo = center.minusSeconds(boundedWindow);
            LocalDateTime hi = center.plusSeconds(boundedWindow);
            String sql = "SELECT std_symbol AS symbol, tx_hash, from_address AS from_addr, " +
                    "to_address AS to_addr, amount_usd AS value_usd, block_time AS event_time, " +
                    "asset, direction, confidence, source " +
                    "FROM dwd_onchain_transfer_norm FINAL " +
                    "WHERE std_symbol = ? AND block_time BETWEEN ? AND ? " +
                    "ORDER BY amount_usd DESC LIMIT 100";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, lo, hi);
            return Map.of("events", rows, "count", rows.size(),
                    "source", "clickhouse/dwd_onchain_transfer_norm", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowInvalidParameter(e);
            log.warn("internal/onchain failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "events", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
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
            // Why 与 Agent 复用同一事实读取，不再维护两份 SQL 与不同时间/分数含义。
            Map<String, Object> prediction = modelPredictionSource.predictionAt(MarketEvent.builder()
                    .symbol(symbol).triggerTime(parseTs(ts)).build());
            if (prediction.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_prediction"));
            Map<String, Object> response = new LinkedHashMap<>(prediction);
            // 保留既有内部客户端字段，值只来自规范字段，禁止独立填充默认值。
            response.put("signal_time", prediction.get("ts"));
            response.put("prediction_score", prediction.get("score"));
            response.put("label", prediction.get("signal"));
            return response;
        } catch (Exception e) {
            rethrowInvalidParameter(e);
            log.warn("internal/model/prediction failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    @GetMapping("/model/outcome/hit-rate")
    public Object getModelOutcomeHitRate(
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
                "FROM ads_signal_outcome_eval_1m FINAL " +
                "WHERE std_symbol = ? AND timeframe = '1m' AND horizon_minutes = ? AND signal = ? " +
                "AND model_version != '' AND feature_version != ''";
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
            long hitCount = Math.max(0L, Math.min(toLong(row.get("hit_count")), sampleCount));
            double avgAlignedReturnBps = toDouble(row.get("avg_aligned_return_bps"));
            if (!Double.isFinite(avgAlignedReturnBps)) {
                avgAlignedReturnBps = 0.0d;
            }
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
            return ResponseEntity.status(503).body(response);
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
            String sql = "SELECT std_symbol AS symbol, timeframe, ts AS snapshot_time, rsi, " +
                    "macd_ratio, realized_volatility_20, trend AS regime, vol AS volume, " +
                    "feature_version, source_window_start, source_window_end, lookback_bars, feature_set_hash, " +
                    "closed_at, available_at, feature_spec_digest, fact_id " +
                    "FROM " + MarketDataTables.FEATURE_AS_OF + "(observed_at = toDateTime64(?, 3, 'UTC')) WHERE std_symbol = ? " +
                    "ORDER BY ts DESC, updated_at DESC, timeframe, feature_version DESC LIMIT 1";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql,
                    parseTs(ts).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")), symbol);
            if (rows.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_snapshot"));
            // ADS 特征由 Flink/调度任务计算后落库，不是交易所直接观测值。
            Map<String, Object> response = new LinkedHashMap<>(rows.get(0));
            response.put("provenance", "DERIVED");
            response.put("source", "clickhouse/ads_feature_snapshot_1m");
            return response;
        } catch (Exception e) {
            rethrowInvalidParameter(e);
            log.warn("internal/feature/snapshot failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 盘口快照
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/orderbook")
    public Object getOrderbookSnapshot(@RequestParam String symbol) {
        try {
            Map<String, Object> snapshot = orderbookSource.latestNear(MarketEvent.builder()
                    .eventType("INTERNAL_ORDERBOOK_LATEST_QUERY")
                    .symbol(symbol)
                    // latest 查询由来源在读取完成后冻结时刻；Why 仍传真实事件锚点。
                    .build());
            if (snapshot == null || snapshot.isEmpty()) {
                return ResponseEntity.status(404).body(Map.of("error", "no_orderbook"));
            }
            return snapshot;
        } catch (Exception e) {
            log.warn("internal/orderbook failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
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
                    "FROM ads_dq_suspect_events FINAL WHERE symbol = ?");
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
            return Map.of("events", rows, "count", rows.size(),
                    "source", "clickhouse/ads_dq_suspect_events", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowInvalidParameter(e);
            log.warn("internal/suspect failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "events", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 案例库召回：查询事件必须由 Java 解析，模型不得提交任意向量。
    // ─────────────────────────────────────────────────────────────────
    @PostMapping("/cases/recall")
    public Object recallCases(
            @RequestBody Map<String, Object> body) {
        try {
            Object eventIdValue = body.get("eventId");
            if (!(eventIdValue instanceof String eventId)
                    || eventId.isBlank()
                    || eventId.length() > 128
                    || !eventId.matches("[A-Za-z0-9][A-Za-z0-9._:-]*")) {
                return ResponseEntity.status(400).body(Map.of("error", "event_id_is_invalid"));
            }
            Object kObj = body.getOrDefault("k", 5);
            if (!(kObj instanceof Number)) {
                return ResponseEntity.status(400).body(Map.of("error", "k_must_be_numeric"));
            }
            int k = Math.max(1, Math.min(((Number) kObj).intValue(), 20));
            Map<String, Object> representation = pgJdbcTemplate.queryForMap(
                    "SELECT representation_vector::text AS vector, representation_digest "
                            + "FROM cog_case_library WHERE case_id = ? "
                            + "AND status IN ('PENDING', 'COMPLETED') LIMIT 1",
                    eventId);
            String pgVec = String.valueOf(representation.get("vector"));
            String digest = String.valueOf(representation.get("representation_digest"));
            if (pgVec == null || pgVec.isBlank() || "null".equalsIgnoreCase(pgVec)
                    || !PgvectorClient.REPRESENTATION_DIGEST.equalsIgnoreCase(digest)) {
                return Map.of(
                        "cases", List.of(),
                        "count", 0,
                        "available", false,
                        "error", "case_representation_unavailable",
                        "representation", "case-technical-30d-l2");
            }
            String sql = "SELECT case_id, symbol, trigger_time, event_type, message, " +
                    "post_return_30m, post_return_2h, max_drawdown_30m, max_drawdown_2h, " +
                    "status, outcome_version, created_at, 1.0 / (1.0 + (representation_vector <-> ?::vector)) AS similarity " +
                    "FROM cog_case_library WHERE status = 'COMPLETED' " +
                    "AND outcome_version = '" + PgvectorClient.OUTCOME_VERSION + "' " +
                    "AND representation_vector IS NOT NULL " +
                    "AND representation_digest = ? AND case_id <> ? " +
                    "ORDER BY representation_vector <-> ?::vector LIMIT ?";
            List<Map<String, Object>> cases = pgJdbcTemplate.queryForList(
                    sql, pgVec, PgvectorClient.REPRESENTATION_DIGEST,
                    eventId, pgVec, k);
            return Map.of(
                    "cases", cases,
                    "count", cases.size(),
                    "available", true,
                    "representation", "case-technical-30d-l2",
                    "provenance", "DERIVED",
                    "source", "postgres/cog_case_library");
        } catch (Exception e) {
            log.warn("internal/cases/recall failed: reason={}", failureReason(e));
            return ResponseEntity.status(503).body(Map.of(
                    "cases", List.of(),
                    "count", 0,
                    "error", "internal_data_unavailable",
                    "errorType", failureReason(e)));
        }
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
            LocalDateTime parsed = DateTimeUtil.parseUtcDateTimeFlexible(s);
            if (parsed == null) {
                throw new IllegalArgumentException("时间参数不能为空");
            }
            return parsed;
        } catch (Exception e) {
            throw new IllegalArgumentException("时间参数格式错误", e);
        }
    }

    private static void rethrowInvalidParameter(Exception e) {
        if (e instanceof IllegalArgumentException invalidParameter) {
            throw invalidParameter;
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
