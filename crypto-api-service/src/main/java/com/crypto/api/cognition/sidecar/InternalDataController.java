package com.crypto.api.cognition.sidecar;

import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.caselib.model.CaseRecall;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.FeatureSource;
import com.crypto.cognition.evidence.source.ModelPredictionSource;
import com.crypto.cognition.evidence.source.OrderbookSource;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.common.utils.DateTimeUtil;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Supplier;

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

    private final ClickHouseRepository clickHouseRepository;
    private final CaseLibraryService caseLibraryService;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final ReleaseGateService releaseGateService;
    private final DataFlowMonitorService dataFlowMonitorService;
    private final LatencyMonitorService latencyMonitorService;
    private final SourceHealthEvidenceService sourceHealthEvidenceService;
    private final OrderbookSource orderbookSource;
    private final DqDiagnosisService dqDiagnosisService;
    private final ModelPredictionSource modelPredictionSource;
    private final FeatureSource featureSource;
    private final FeatureModelRepository featureModelRepository;
    private final OnChainAnalyticsRepository onChainAnalyticsRepository;

    // X-Internal-Token 鉴权已统一移交 InternalApiAuthInterceptor。
    // （集中拦截 /api/internal/**，常量时间比较，fail-closed），本类不再逐方法手写校验。
    public InternalDataController(
            ClickHouseRepository clickHouseRepository,
            CaseLibraryService caseLibraryService,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            ReleaseGateService releaseGateService,
            DataFlowMonitorService dataFlowMonitorService,
            LatencyMonitorService latencyMonitorService,
            SourceHealthEvidenceService sourceHealthEvidenceService,
            OrderbookSource orderbookSource,
            DqDiagnosisService dqDiagnosisService,
            ModelPredictionSource modelPredictionSource,
            FeatureSource featureSource,
            FeatureModelRepository featureModelRepository,
            OnChainAnalyticsRepository onChainAnalyticsRepository) {
        this.clickHouseRepository = clickHouseRepository;
        this.caseLibraryService = caseLibraryService;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.releaseGateService = releaseGateService;
        this.dataFlowMonitorService = dataFlowMonitorService;
        this.latencyMonitorService = latencyMonitorService;
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
        this.orderbookSource = orderbookSource;
        this.dqDiagnosisService = dqDiagnosisService;
        this.modelPredictionSource = modelPredictionSource;
        this.featureSource = featureSource;
        this.featureModelRepository = featureModelRepository;
        this.onChainAnalyticsRepository = onChainAnalyticsRepository;
    }

    /** Flink DQ 作业使用内部令牌调用，避免伪造最终用户 JWT。 */
    @PostMapping("/dq/diagnose")
    public DqDiagnoseResponse diagnoseDq(@Valid @RequestBody DqDiagnoseRequest request) {
        CognitionRequestBudget.requireCurrentTime();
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
            if (!clickHouseRepository.supportsCanonicalKlineInterval(tf)) {
                throw new InvalidRequestParameterException("不支持请求的 K 线周期");
            }
            CognitionRequestBudget.requireCurrentTime();
            List<Map<String, Object>> rows = clickHouseRepository.queryCanonicalKlineData(
                    symbol, tf, startTime, endTime, Math.max(1, Math.min(limit, 5000))).stream()
                    .map(InternalDataController::toKlineRow)
                    .toList();
            return Map.of("klines", rows, "count", rows.size(),
                    "source", "canonical-kline", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowArgumentFailure(e);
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
            CognitionRequestBudget.requireCurrentTime();
            List<AlertRecordPO> rows = alertRecordMapper.selectList(q);
            return Map.of("alerts", rows.stream().map(AlertRecordPO::toDTO).toList(), "count", rows.size(),
                    "source", "mysql/alert_record", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowArgumentFailure(e);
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
            CognitionRequestBudget.requireCurrentTime();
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
            CognitionRequestBudget.requireCurrentTime();
            List<Map<String, Object>> rows = clickHouseRepository.queryArbitrageEvidence(symbol,
                    start == null || start.isBlank() ? null : parseTs(start),
                    end == null || end.isBlank() ? null : parseTs(end));
            return Map.of("events", rows, "count", rows.size(),
                    "source", "clickhouse/ads_arbitrage_alerts", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowArgumentFailure(e);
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
            CognitionRequestBudget.requireCurrentTime();
            List<Map<String, Object>> rows = onChainAnalyticsRepository.queryTransferEvents(
                    symbol, lo, hi, OnChainAnalyticsRepository.TransferOrder.LARGEST_USD, 100).stream()
                    .map(event -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("symbol", event.getStdSymbol());
                        row.put("tx_hash", event.getTxHash());
                        row.put("from_addr", event.getFromAddress());
                        row.put("to_addr", event.getToAddress());
                        row.put("value_usd", event.getAmountUsd());
                        row.put("event_time", event.getBlockTime());
                        row.put("asset", event.getAsset());
                        row.put("direction", event.getDirection());
                        row.put("confidence", event.getConfidence());
                        row.put("source", event.getSource());
                        return row;
                    }).toList();
            return Map.of("events", rows, "count", rows.size(),
                    "source", "clickhouse/dwd_onchain_transfer_norm", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowArgumentFailure(e);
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
            CognitionRequestBudget.requireCurrentTime();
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
            rethrowArgumentFailure(e);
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
        if (horizonMinutes <= 0) {
            throw new InvalidRequestParameterException("后验期限必须为正整数");
        }
        Map<String, Object> response = new LinkedHashMap<>();
        String normalizedSignal = normalizeDirectionSignal(signal);
        if (symbol == null || symbol.isBlank() || normalizedSignal == null) {
            response.put("historicalHitRate", null);
            return response;
        }
        try {
            CognitionRequestBudget.requireCurrentTime();
            response.put("historicalHitRate", featureModelRepository.queryHistoricalOutcomeStatistics(
                    symbol, normalizedSignal, horizonMinutes).orElse(null));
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
            CognitionRequestBudget.requireCurrentTime();
            Map<String, Object> snapshot = featureSource.snapshotAt(MarketEvent.builder()
                    .symbol(symbol).triggerTime(parseTs(ts)).build());
            if (snapshot.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_snapshot"));
            // 仅在 HTTP 边界保留既有别名，事实选择和时间映射由证据端口共用。
            Map<String, Object> response = new LinkedHashMap<>();
            for (String field : List.of("symbol", "timeframe", "rsi", "macd_ratio", "realized_volatility_20",
                    "feature_version", "source_window_start", "source_window_end", "lookback_bars",
                    "feature_set_hash", "closed_at", "available_at", "feature_spec_digest", "fact_id")) {
                response.put(field, snapshot.get(field));
            }
            response.put("snapshot_time", snapshot.get("ts"));
            response.put("regime", snapshot.get("trend"));
            response.put("volume", snapshot.get("vol"));
            // ADS 特征由 Flink/调度任务计算后落库，不是交易所直接观测值。
            response.put("provenance", "DERIVED");
            response.put("source", "clickhouse/ads_feature_snapshot_1m");
            return response;
        } catch (Exception e) {
            rethrowArgumentFailure(e);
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
            CognitionRequestBudget.requireCurrentTime();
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
            CognitionRequestBudget.requireCurrentTime();
            List<Map<String, Object>> rows = clickHouseRepository.querySuspectEventsBetween(symbol,
                    start == null || start.isBlank() ? null : parseTs(start),
                    end == null || end.isBlank() ? null : parseTs(end)).stream().map(event -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (String field : List.of("event_id", "symbol", "source_median", "consensus_median",
                                "deviation", "stddev", "deviation_sigma")) {
                            row.put(field, event.get(field));
                        }
                        row.put("event_time", event.get("timestamp"));
                        row.put("source", event.get("suspect_source"));
                        row.put("cause", "cross_disagree");
                        return row;
                    }).toList();
            return Map.of("events", rows, "count", rows.size(),
                    "source", "clickhouse/ads_dq_suspect_events", "provenance", "DERIVED");
        } catch (Exception e) {
            rethrowArgumentFailure(e);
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
        var principal = CurrentUserContext.get();
        if (principal == null || principal.getTenantId() == null || principal.getUserId() == null
                || principal.getTenantId() <= 0 || principal.getUserId() <= 0) {
            return missingAlertPrincipal();
        }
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
            int k;
            try {
                BigDecimal requested = new BigDecimal(kObj.toString());
                if (requested.stripTrailingZeros().scale() > 0) {
                    return ResponseEntity.status(400).body(Map.of("error", "k_must_be_integer"));
                }
                k = requested.max(BigDecimal.ONE).min(BigDecimal.valueOf(20)).intValueExact();
            } catch (ArithmeticException | NumberFormatException invalid) {
                return ResponseEntity.status(400).body(Map.of("error", "k_must_be_integer"));
            }
            Object revisionObj = body.get("eventRevision");
            if (!(revisionObj instanceof Number)) {
                return ResponseEntity.status(400).body(Map.of("error", "event_revision_is_invalid"));
            }
            long eventRevision;
            try {
                BigDecimal revision = new BigDecimal(revisionObj.toString());
                if (revision.signum() <= 0 || revision.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0
                        || revision.stripTrailingZeros().scale() > 0) {
                    return ResponseEntity.status(400).body(Map.of("error", "event_revision_is_invalid"));
                }
                eventRevision = revision.longValueExact();
            } catch (ArithmeticException | NumberFormatException invalid) {
                return ResponseEntity.status(400).body(Map.of("error", "event_revision_is_invalid"));
            }
            CaseReader reader = new CaseReader(principal.getTenantId(), principal.getUserId(), principal.hasRole("ADMIN"));
            CognitionRequestBudget.requireCurrentTime();
            CaseRecall recall = caseLibraryService.recallSaved(eventId, eventRevision, reader, k);
            if (!recall.available()) {
                return Map.of("cases", List.of(), "count", 0, "available", false,
                        "error", CaseRecall.UNAVAILABLE_ERROR, "representation", "case-technical-30d-l2",
                        "source", "postgres/cog_case_library", "provenance", "DERIVED",
                        "contract_version", CaseRecall.CONTRACT_VERSION, "event_id", eventId, "event_revision", eventRevision);
            }
            List<Map<String, Object>> cases = recall.cases();
            return Map.of(
                    "cases", cases,
                    "count", cases.size(),
                    "available", true,
                    "contract_version", CaseRecall.CONTRACT_VERSION,
                    "event_id", eventId,
                    "event_revision", eventRevision,
                    "representation", "case-technical-30d-l2",
                    "provenance", "DERIVED",
                    "source", "postgres/cog_case_library");
        } catch (CognitionRequestBudget.Expired expired) {
            throw expired;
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
            CognitionRequestBudget.requireCurrentTime();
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
        CognitionRequestBudget.requireCurrentTime();
        return e == null ? "UnknownException" : e.getClass().getSimpleName();
    }

    private static LocalDateTime parseTs(String s) {
        LocalDateTime parsed;
        try {
            parsed = DateTimeUtil.parseUtcDateTimeFlexible(s);
        } catch (DateTimeException e) {
            throw new InvalidRequestParameterException("时间参数格式错误");
        }
        if (parsed == null) {
            throw new InvalidRequestParameterException("时间参数不能为空");
        }
        return parsed;
    }

    private static void rethrowArgumentFailure(Exception e) {
        if (e instanceof IllegalArgumentException argumentFailure) {
            throw argumentFailure;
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

}
