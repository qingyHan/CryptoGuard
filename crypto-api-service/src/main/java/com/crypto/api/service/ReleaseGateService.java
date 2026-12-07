package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.BacktestRunSchemaSupport;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.MonitoringUtils;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 发布门禁聚合服务。
 *
 * <p>把运行态最关键的条件收口成单一结果：
 * canonical schema、回测结果持久化列、Flink checkpoint 活性、
 * WebSocket 传输可用性、Collector 入口保护以及核心表新鲜度。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReleaseGateService {

    static final long MAX_CHECKPOINT_AGE_MS = 10 * 60 * 1000L;

    private static final ParameterizedTypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private static final Map<String, List<String>> REQUIRED_SCHEMA = Map.ofEntries(
            Map.entry("dws_fused_ticker_1s", List.of(
                    "std_symbol", "fused_price", "source_prices", "source_weights", "confidence", "ts")),
            Map.entry("dws_kline_1m", List.of(
                    "std_symbol", "open_time", "close_time", "open", "high",
                    "low", "close", "volume", "quote_volume", "trades", "version", "source_times", "source_revisions")),
            Map.entry("ads_feature_snapshot_1m", List.of(
                    "std_symbol", "timeframe", "ts", "rsi", "macd", "vol", "trend",
                    "feature_version", "source_window_start", "source_window_end",
                    "lookback_bars", "feature_set_hash", "closed_at", "available_at", "feature_spec_digest", "source_revisions", "fact_id")),
            Map.entry(MarketDataTables.FEATURE_PUBLICATIONS, List.of("fact_id", "feature_ts", "acknowledged_at")),
            Map.entry(MarketDataTables.SOURCE_BINDING, List.of("pipeline", "topic", "topic_id", "partitions", "contract_version")),
            Map.entry("ads_model_signal_1m", List.of(
                    "std_symbol", "timeframe", "ts", "model_name", "signal", "score",
                    "model_version", "feature_version", "feature_ts", "training_window", "decision_id", "decided_at", "evaluation_ts",
                    "snapshot_digest", "input_json", "publication_required")),
            Map.entry("ads_model_decision_publication", List.of("std_symbol", "decision_id", "decision_ts", "acknowledged_at")),
            Map.entry("ads_model_active_decision", List.of(
                    "std_symbol", "timeframe", "ts", "model_name", "signal", "score",
                    "gate_status", "gate_action", "recommendation_status",
                    "model_version", "feature_version", "feature_ts", "training_window")),
            Map.entry("ads_signal_outcome_eval_1m", List.of(
                    "std_symbol", "timeframe", "signal_ts", "model_name", "signal", "score",
                    "horizon_minutes", "evaluated_at", "entry_price", "exit_price",
                    "return_bps", "aligned_return_bps", "max_adverse_excursion_bps", "outcome",
                    "model_version", "feature_version", "decision_id", "decided_at", "evaluation_ts")),
            Map.entry("ads_decision_trace_event", List.of(
                    "tenant_id", "event_time", "event_type", "decision_trace_id", "decision_source",
                    "event_role", "alert_id", "symbol", "decision_trigger_ts_ms",
                    "feedback_action", "outcome_mode", "risk_metric_type",
                    "outcome_provenance", "advisory_only",
                    "account_id", "feed_mode", "data_source", "data_freshness_ms",
                    "last_bar_ts_ms",
                    "signal", "signal_source", "strategy_type", "timeframe",
                    "outcome_return_pct", "outcome_max_drawdown_pct", "outcome_win_rate_pct",
                    "outcome_trade_count", "outcome_final_capital",
                    "outcome_horizon_minutes", "outcome_return_bps", "outcome_aligned_return_bps",
                    "outcome_max_adverse_excursion_bps", "outcome_label", "outcome_evaluated_at_ms")),
            Map.entry("ads_decision_quality_fact", List.of(
                    "tenant_id", "decision_trace_id", "decision_source", "symbol", "alert_id",
                    "first_event_time", "last_event_time", "decision_trigger_ts_ms",
                    "suggestion_event_count", "feedback_event_count", "evidence_interaction_count",
                    "has_suggestion", "has_feedback", "has_evidence_interaction", "has_outcome",
                    "feedback_action", "outcome_mode", "risk_metric_type",
                    "outcome_provenance", "advisory_only",
                    "account_id", "feed_mode", "data_source", "data_freshness_ms",
                    "last_bar_ts_ms",
                    "signal", "signal_source", "strategy_type", "timeframe",
                    "outcome_return_pct", "outcome_max_drawdown_pct", "outcome_win_rate_pct",
                    "outcome_trade_count", "outcome_final_capital",
                    "outcome_horizon_minutes", "outcome_return_bps", "outcome_aligned_return_bps",
                    "outcome_max_adverse_excursion_bps", "outcome_label", "outcome_evaluated_at_ms")),
            Map.entry("ads_decision_quality_horizon_fact", List.of(
                    "tenant_id", "decision_trace_id", "decision_source", "symbol", "decision_trigger_ts_ms",
                    "account_id", "feed_mode", "signal", "signal_source", "strategy_type", "timeframe",
                    "outcome_horizon_minutes", "outcome_return_bps", "outcome_aligned_return_bps",
                    "outcome_max_adverse_excursion_bps", "outcome_label", "outcome_mode",
                    "risk_metric_type", "outcome_provenance", "outcome_evaluated_at_ms")),
            Map.entry("ads_paper_trading_fixed_horizon_outcome_1m", List.of(
                    "tenant_id", "decision_trace_id", "symbol", "account_id", "feed_mode",
                    "signal", "signal_source", "strategy_type", "timeframe",
                    "horizon_minutes", "decision_trigger_ts_ms", "entry_time", "exit_time",
                    "entry_price", "exit_price", "return_bps", "aligned_return_bps",
                    "max_adverse_excursion_bps", "outcome_label", "outcome_mode",
                    "risk_metric_type", "outcome_provenance", "evaluated_at")),
            Map.entry("ods_onchain_transfer_raw", List.of(
                    "chain", "tx_hash", "log_index", "asset", "block_time", "ingest_time",
                    "from_address", "to_address", "amount", "amount_usd", "source", "raw_json")),
            Map.entry("dwd_onchain_transfer_norm", List.of(
                    "chain", "tx_hash", "log_index", "asset", "std_symbol", "block_time", "ingest_time",
                    "from_address", "to_address", "from_label", "to_label", "direction",
                    "amount", "amount_usd", "confidence", "source")),
            Map.entry("dws_onchain_exchange_flow_1h", List.of(
                    "std_symbol", "chain", "window_start", "inflow_usd", "outflow_usd", "netflow_usd",
                    "transfer_count", "whale_count", "source_count")),
            Map.entry("ads_onchain_exchange_flow_1h", List.of(
                    "std_symbol", "window_start", "inflow_usd", "outflow_usd", "netflow_usd",
                    "netflow_signal", "whale_count", "transfer_count", "top_chain", "confidence"))
    );

    private static final Map<String, List<String>> LEGACY_SCHEMA_COLUMNS = Map.of(
            "dws_kline_1m", List.of("symbol", "interval", "insert_time"),
            "ads_feature_snapshot_1m", List.of(
                    "symbol", "snapshot_time", "window_end", "rsi_14",
                    "macd_line", "volume_ratio", "trend_strength")
    );
    private static final List<String> REQUIRED_FRESHNESS_TABLES = List.of(
            "trade_details",
            "ods_trade_raw",
            "dwd_trade_norm",
            "kline_data",
            "dws_kline_1m",
            "dws_fused_ticker_1s",
            "ads_feature_snapshot_1m"
    );
    private static final List<String> REQUIRED_IDEMPOTENT_TABLES = List.of(
            "dws_kline_1m",
            "dws_kline_5m",
            "dws_kline_15m",
            "dws_kline_1h",
            "ads_feature_snapshot_1m",
            "ads_model_signal_1m",
            "ads_model_active_decision",
            "ads_signal_outcome_eval_1m",
            "dwd_onchain_transfer_norm",
            "dws_onchain_exchange_flow_1h",
            "ads_onchain_exchange_flow_1h"
    );
    private static final List<String> DEPTH_LIQUIDITY_SCHEMA = List.of(
            "exchange", "std_symbol", "window_start", "window_end",
            "avg_relative_spread", "max_relative_spread", "avg_imbalance", "max_abs_imbalance",
            "avg_bid_depth_base_qty", "avg_ask_depth_base_qty", "min_total_depth_base_qty",
            "avg_total_depth_base_qty", "last_total_depth_base_qty", "depth_drop_ratio",
            "sample_count", "latest_event_time", "latest_update_id", "max_event_lag_ms",
            "latest_mid_price", "processed_at");
    private static final String DEPTH_LIQUIDITY_TABLE = "dws_depth_liquidity_1m";
    private static final List<String> FUNDING_HISTORY_SCHEMA = List.of(
            "exchange", "std_symbol", "exchange_symbol", "bucket_time", "observed_at",
            "funding_interval_hours", "funding_rate", "annualized_rate", "mark_price", "index_price",
            "basis", "basis_rate",
            "next_funding_time", "source", "processed_at");
    private static final String FUNDING_HISTORY_TABLE = "dws_funding_rate_1h";

    private final StorageStatsRepository storageStatsRepository;
    private final BacktestRunSchemaSupport backtestRunSchemaSupport;
    private final FlinkMonitorService flinkMonitorService;
    private final LatencyMonitorService latencyMonitorService;
    private final KafkaTopicMonitorService kafkaTopicMonitorService;
    private final SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService;
    private final ModelVersionRegistry modelVersionRegistry;
    private final DqIncidentMonitorService dqIncidentMonitorService;
    private final RestTemplate restTemplate;

    @Value("${release-gate.websocket-info-url:http://127.0.0.1:${server.port:8080}/ws/info}")
    private String websocketInfoUrl;

    @Value("${release-gate.collector-status-url:http://crypto-collector:8081/collector/status}")
    private String collectorStatusUrl;

    @Value("${release-gate.collector-require-leader:false}")
    private boolean collectorRequireLeader = false;

    @Value("${release-gate.dq-quarantine-window-seconds:300}")
    private int dqQuarantineWindowSeconds = 300;

    @Value("${release-gate.dq-quarantine-max-events:50}")
    private long dqQuarantineMaxEvents = 50L;

    @Value("${release-gate.pipeline-output-window-seconds:300}")
    private int pipelineOutputWindowSeconds = 300;

    @Value("${release-gate.pipeline-output-max-aggregation-lag-seconds:180}")
    private long pipelineOutputMaxAggregationLagSeconds = 180L;

    @Value("${release-gate.depth-liquidity-required:false}")
    private boolean depthLiquidityRequired = false;

    @Value("${release-gate.funding-history-required:false}")
    private boolean fundingHistoryRequired = false;

    public ReleaseGateSnapshot evaluate() {
        Map<String, SchemaTableCheck> schemaTables = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        boolean schemaReady = true;

        for (Map.Entry<String, List<String>> entry : requiredSchema().entrySet()) {
            String table = entry.getKey();
            List<String> expectedColumns = entry.getValue();
            List<String> actualColumns = storageStatsRepository.queryTableColumns(table);
            List<String> missingColumns = expectedColumns.stream()
                    .filter(column -> !actualColumns.contains(column))
                    .toList();
            List<String> legacyColumns = LEGACY_SCHEMA_COLUMNS.getOrDefault(table, List.of()).stream()
                    .filter(actualColumns::contains)
                    .toList();
            boolean ready = missingColumns.isEmpty() && legacyColumns.isEmpty();
            schemaReady &= ready;
            if (!ready) {
                failures.add("schema:" + table);
            }
            schemaTables.put(table, new SchemaTableCheck(
                    ready,
                    expectedColumns,
                    actualColumns,
                    missingColumns,
                    legacyColumns));
        }

        boolean backtestReady = backtestRunSchemaSupport.isResultJsonColumnAvailable();
        BacktestPersistenceCheck backtestCheck = new BacktestPersistenceCheck(
                backtestReady,
                backtestReady ? "PASS" : "FAIL",
                backtestReady
                        ? "backtest_runs.result_json available"
                        : "backtest_runs.result_json unavailable");
        if (!backtestReady) {
            failures.add("backtest_runs.result_json");
        }

        Map<String, Object> flinkStats = flinkMonitorService.getJobStats();
        String flinkStatus = String.valueOf(flinkStats.getOrDefault("status", "UNKNOWN"));
        long checkpointEvaluatedAt = System.currentTimeMillis();
        Long checkpointCount = FlinkMonitorService.checkpointCount(flinkStats.get("checkpointCount"));
        Long lastCheckpointTime = checkpointCount != null && checkpointCount > 0L
                ? FlinkMonitorService.checkpointTime(flinkStats.get("lastCheckpointTime"), checkpointEvaluatedAt) : null;
        Long checkpointAgeMs = lastCheckpointTime == null ? null : checkpointEvaluatedAt - lastCheckpointTime;
        Set<String> requiredJobs = toStringSet(flinkStats.get("requiredJobs"));
        Set<String> runningRequiredJobs = toStringSet(flinkStats.get("runningRequiredJobs"));
        Map<?, ?> requiredJobCheckpointCounts = flinkStats.get("requiredJobCheckpointCounts") instanceof Map<?, ?> counts
                ? counts : Map.of();
        Map<?, ?> requiredJobLastCheckpointTimes = flinkStats.get("requiredJobLastCheckpointTimes") instanceof Map<?, ?> times
                ? times : Map.of();
        List<String> missingRequiredJobs = new ArrayList<>();
        List<String> checkpointCountUnknownJobs = new ArrayList<>();
        List<String> checkpointMissingJobs = new ArrayList<>();
        List<String> checkpointTimeUnknownJobs = new ArrayList<>();
        List<String> checkpointStaleJobs = new ArrayList<>();
        for (String job : requiredJobs.stream().sorted().toList()) {
            if (!runningRequiredJobs.contains(job)) {
                missingRequiredJobs.add(job);
            } else {
                Long count = FlinkMonitorService.checkpointCount(requiredJobCheckpointCounts.get(job));
                Long completedAt = FlinkMonitorService.checkpointTime(
                        requiredJobLastCheckpointTimes.get(job), checkpointEvaluatedAt);
                if (count == null) {
                    checkpointCountUnknownJobs.add(job);
                } else if (count == 0L) {
                    checkpointMissingJobs.add(job);
                } else if (completedAt == null) {
                    checkpointTimeUnknownJobs.add(job);
                } else if (checkpointEvaluatedAt - completedAt > MAX_CHECKPOINT_AGE_MS) {
                    checkpointStaleJobs.add(job);
                }
            }
        }

        List<String> flinkReasons = new ArrayList<>();
        if (!"RUNNING".equalsIgnoreCase(flinkStatus)) {
            flinkReasons.add("status=" + flinkStatus);
        }
        if (checkpointCount == null) {
            flinkReasons.add("checkpointCount=UNKNOWN");
        } else if (checkpointCount == 0L) {
            flinkReasons.add("checkpointCount=0");
        } else if (checkpointAgeMs == null) {
            flinkReasons.add("checkpointTime=UNKNOWN");
        } else if (checkpointAgeMs > MAX_CHECKPOINT_AGE_MS) {
            flinkReasons.add("checkpointAgeMs=" + checkpointAgeMs);
        }
        if (!missingRequiredJobs.isEmpty()) {
            flinkReasons.add("missingRequiredJobs=" + String.join(",", missingRequiredJobs));
        }
        if (!checkpointCountUnknownJobs.isEmpty()) {
            flinkReasons.add("requiredJobsWithoutCheckpointCountEvidence=" + String.join(",", checkpointCountUnknownJobs));
        }
        if (!checkpointMissingJobs.isEmpty()) {
            flinkReasons.add("requiredJobsWithoutCheckpoint=" + String.join(",", checkpointMissingJobs));
        }
        if (!checkpointTimeUnknownJobs.isEmpty()) {
            flinkReasons.add("requiredJobsWithoutCheckpointTimeEvidence=" + String.join(",", checkpointTimeUnknownJobs));
        }
        if (!checkpointStaleJobs.isEmpty()) {
            flinkReasons.add("requiredJobsWithStaleCheckpoint=" + String.join(",", checkpointStaleJobs));
        }

        boolean flinkReady = flinkReasons.isEmpty();
        FlinkCheckpointCheck flinkCheck = new FlinkCheckpointCheck(
                flinkReady,
                flinkReady ? "PASS" : "FAIL",
                flinkStatus,
                checkpointCount,
                lastCheckpointTime,
                checkpointAgeMs,
                List.copyOf(requiredJobs),
                List.copyOf(runningRequiredJobs),
                missingRequiredJobs,
                flinkReasons);
        if (!flinkReady) {
            failures.add("flink.checkpoint");
        }

        WebSocketTransportCheck webSocketCheck = evaluateWebSocketTransport();
        if (!webSocketCheck.ready()) {
            failures.add("websocket.transport");
        }

        CollectorIngressCheck collectorCheck = evaluateCollectorIngress();
        if (!collectorCheck.ready()) {
            failures.add("collector.ingress");
        }

        FreshnessCheck freshnessCheck = evaluateFreshness();
        if (!freshnessCheck.ready()) {
            failures.add("freshness");
        }

        DqQuarantineCheck dqQuarantineCheck = evaluateDqQuarantine();
        if (!dqQuarantineCheck.ready()) {
            failures.add("dq.quarantine");
        }

        PipelineOutputCheck pipelineOutputCheck = evaluatePipelineOutput();
        if (!pipelineOutputCheck.ready()) {
            failures.add("pipeline.output");
        }

        KafkaTopicMonitorService.TopicHealthSnapshot kafkaTopicCheck = kafkaTopicMonitorService.evaluate();
        if (!kafkaTopicCheck.ready()) {
            failures.add("kafka.topics");
        }

        KafkaTopicContractCheck kafkaTopicContractCheck = evaluateKafkaTopicContracts();
        if (!kafkaTopicContractCheck.ready()) {
            failures.add("kafka.topic-contract");
        }

        StorageIdempotenceCheck storageIdempotenceCheck = evaluateStorageIdempotence();
        if (!storageIdempotenceCheck.ready()) {
            failures.add("storage.idempotence");
        }

        ModelVersionRegistry.RegistryReadiness modelRegistryCheck = modelVersionRegistry.evaluateReadiness();
        if (!modelRegistryCheck.ready()) {
            failures.add("model.registry");
        }

        SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot schedulerCoordinatorCheck =
                schedulerCoordinatorMonitorService.evaluate();
        if (!schedulerCoordinatorCheck.ready()) {
            failures.add("scheduler.coordinator");
        }

        boolean ready = schemaReady && backtestReady && flinkReady
                && webSocketCheck.ready() && collectorCheck.ready()
                && freshnessCheck.ready()
                && dqQuarantineCheck.ready()
                && pipelineOutputCheck.ready()
                && kafkaTopicCheck.ready()
                && kafkaTopicContractCheck.ready()
                && storageIdempotenceCheck.ready()
                && modelRegistryCheck.ready()
                && schedulerCoordinatorCheck.ready();
        return new ReleaseGateSnapshot(
                ready ? "PASS" : "FAIL",
                ready,
                System.currentTimeMillis(),
                schemaReady,
                schemaTables,
                backtestCheck,
                flinkCheck,
                webSocketCheck,
                collectorCheck,
                freshnessCheck,
                dqQuarantineCheck,
                pipelineOutputCheck,
                kafkaTopicCheck,
                kafkaTopicContractCheck,
                storageIdempotenceCheck,
                modelRegistryCheck,
                schedulerCoordinatorCheck,
                failures);
    }

    private WebSocketTransportCheck evaluateWebSocketTransport() {
        try {
            ResponseEntity<String> response = restTemplate.getForEntity(websocketInfoUrl, String.class);
            boolean ready = response.getStatusCode().is2xxSuccessful();
            String body = response.getBody();
            boolean sockJsAdvertised = body != null && body.contains("\"websocket\":true");
            List<String> reasons = new ArrayList<>();
            if (!ready) {
                reasons.add("httpStatus=" + response.getStatusCode().value());
            }
            if (ready && !sockJsAdvertised) {
                reasons.add("sockjs-info-missing-websocket-flag");
            }
            return new WebSocketTransportCheck(
                    ready && sockJsAdvertised,
                    ready && sockJsAdvertised ? "PASS" : "FAIL",
                    response.getStatusCode().value(),
                    sockJsAdvertised,
                    reasons);
        } catch (Exception ex) {
            return new WebSocketTransportCheck(
                    false,
                    "FAIL",
                    -1,
                    false,
                    List.of(ex.getMessage()));
        }
    }

    private CollectorIngressCheck evaluateCollectorIngress() {
        try {
            ResponseEntity<Map<String, Object>> response =
                    restTemplate.exchange(collectorStatusUrl, HttpMethod.GET, null, STRING_OBJECT_MAP_TYPE);
            Map<String, Object> body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null) {
                log.warn("Collector status response unavailable: httpStatus={}", response.getStatusCode().value());
                return collectorStatusUnavailable();
            }

            String leadershipStatus = stringValue(body.get("leadershipStatus"), "UNKNOWN");
            String collectorRole = stringValue(body.get("collectorRole"), leadershipStatus);
            String healthStatus = stringValue(body.get("status"), "");
            boolean leadershipEnabled = toBoolean(body.get("leadershipEnabled"));
            boolean collectorRuntimeActive = toBoolean(body.get("collectorRuntimeActive"));
            boolean isLeader = toBoolean(body.get("isLeader"))
                    || "LEADER".equalsIgnoreCase(collectorRole)
                    || (!leadershipEnabled && "STANDALONE".equalsIgnoreCase(collectorRole));
            boolean standby = !collectorRuntimeActive && (
                    "STANDBY".equalsIgnoreCase(collectorRole)
                            || "STANDBY".equalsIgnoreCase(leadershipStatus)
                            || "UP_STANDBY".equalsIgnoreCase(healthStatus));
            Boolean loadSheddingEnabled = observedBoolean(body.get("loadSheddingEnabled")).orElse(null);
            Boolean loadSheddingActive = observedBoolean(body.get("loadSheddingActive")).orElse(null);
            Boolean ingressPressureMode = observedBoolean(body.get("ingressPressureMode")).orElse(null);
            Long connectionCount = nonnegativeCount(body.containsKey("totalConnections")
                    ? body.get("totalConnections") : body.get("connections"));
            Integer totalConnections = connectionCount != null && connectionCount <= Integer.MAX_VALUE
                    ? connectionCount.intValue() : null;
            Double pressureRatio = MonitoringUtils.toNullableDouble(body.get("ingressPressureRatio"));
            Double ingressPressureRatio = pressureRatio != null && pressureRatio >= 0.0d && pressureRatio <= 1.0d
                    ? pressureRatio : null;
            Long throttledEvents = nonnegativeCount(body.get("throttledEvents"));
            Long coalescedEvents = nonnegativeCount(body.get("coalescedEvents"));
            Long droppedEvents = nonnegativeCount(body.get("droppedEvents"));
            CollectorLoadProfileCheck loadProfile = evaluateCollectorLoadProfile(body.get("loadProfileApply"));

            List<String> reasons = new ArrayList<>();
            if (collectorRequireLeader && !isLeader) {
                reasons.add("collectorRole=" + collectorRole + ":leader_required");
            }
            if (!collectorRequireLeader && standby) {
                return new CollectorIngressCheck(
                        true,
                        "PASS_STANDBY",
                        collectorRole,
                        leadershipStatus,
                        collectorRuntimeActive,
                        collectorRequireLeader,
                        loadSheddingEnabled,
                        loadSheddingActive,
                        ingressPressureMode,
                        totalConnections,
                        ingressPressureRatio,
                        throttledEvents,
                        coalescedEvents,
                        droppedEvents,
                        loadProfile,
                        reasons);
            }
            if (totalConnections == null) {
                reasons.add("connection_count_unavailable");
            } else if (totalConnections == 0) {
                reasons.add("totalConnections=0");
            }
            if (loadSheddingEnabled == null) {
                reasons.add("load_shedding_enabled_unavailable");
            } else if (!loadSheddingEnabled) {
                reasons.add("loadSheddingEnabled=false");
            }
            if (ingressPressureMode == null) {
                reasons.add("ingress_pressure_mode_unavailable");
            } else if (ingressPressureMode && !Boolean.TRUE.equals(loadSheddingActive)) {
                reasons.add(loadSheddingActive == null ? "pressure_guard_unavailable" : "pressure_without_guard");
            }
            if (droppedEvents == null) {
                reasons.add("ingress_drop_count_unavailable");
            } else if (droppedEvents > 0L) {
                // 丢弃的是离散成交事实，不是可接受的压力保护状态；发布门禁必须阻断。
                reasons.add("ingress_dropped_events=" + droppedEvents);
            }
            if (!loadProfile.runtimeConsistent()) {
                reasons.add("load_profile_runtime_inconsistent:" + loadProfile.rollbackFailureStage());
            }
            if (!loadProfile.desiredApplied()) reasons.add("load_profile_target_not_applied");
            if (!Boolean.TRUE.equals(body.get("loadProfileObservationCurrent"))) reasons.add("load_profile_observation_unconfirmed");

            boolean ready = reasons.isEmpty();
            return new CollectorIngressCheck(
                    ready,
                    ready ? "PASS_LEADER" : "FAIL",
                    collectorRole,
                    leadershipStatus,
                    collectorRuntimeActive,
                    collectorRequireLeader,
                    loadSheddingEnabled,
                    loadSheddingActive,
                    ingressPressureMode,
                    totalConnections,
                    ingressPressureRatio,
                    throttledEvents,
                    coalescedEvents,
                    droppedEvents,
                    loadProfile,
                    reasons);
        } catch (RestClientException ex) {
            log.warn("Collector status request failed: errorType={}", ex.getClass().getSimpleName());
            return collectorStatusUnavailable();
        }
    }

    private CollectorIngressCheck collectorStatusUnavailable() {
        return new CollectorIngressCheck(
                false, "FAIL", "UNKNOWN", "UNKNOWN", false, collectorRequireLeader,
                null, null, null, null, null, null, null, null,
                CollectorLoadProfileCheck.unknown(), List.of("collector_status_unavailable"));
    }

    private CollectorLoadProfileCheck evaluateCollectorLoadProfile(Object value) {
        var observation = CollectorLoadProfileObservation.read(value);
        return new CollectorLoadProfileCheck(
                observation.outcome().wireValue(), observation.runtimeConsistent(),
                observation.originalFailureStage(), observation.rollbackFailureStage(), observation.observedAt(),
                observation.confirms(System.currentTimeMillis(), 0L));
    }

    private FreshnessCheck evaluateFreshness() {
        latencyMonitorService.measurePipelineLatency();
        Map<String, LatencyMonitorService.LatencySnapshot> snapshots = latencyMonitorService.getLatencySnapshots();
        Map<String, FreshnessTableCheck> tableChecks = new LinkedHashMap<>();
        List<String> staleTables = new ArrayList<>();
        List<String> reasons = new ArrayList<>();

        for (String table : requiredFreshnessTables()) {
            LatencyMonitorService.LatencySnapshot snapshot = snapshots.get(table);
            if (snapshot == null) {
                staleTables.add(table);
                reasons.add("missingSnapshot=" + table);
                tableChecks.put(table, new FreshnessTableCheck(false, "MISSING", null));
                continue;
            }

            boolean ready = "HEALTHY".equalsIgnoreCase(snapshot.status());
            if (!ready) {
                staleTables.add(table);
                reasons.add(table + "=" + snapshot.status());
            }
            tableChecks.put(table, new FreshnessTableCheck(ready, snapshot.status(), snapshot.lagSeconds()));
        }

        boolean ready = staleTables.isEmpty();
        return new FreshnessCheck(
                ready,
                ready ? "PASS" : "FAIL",
                tableChecks,
                staleTables,
                reasons
        );
    }

    private DqQuarantineCheck evaluateDqQuarantine() {
        int safeWindowSeconds = Math.max(60, dqQuarantineWindowSeconds);
        long safeMaxEvents = Math.max(0L, dqQuarantineMaxEvents);
        long recentQuarantinedEvents = storageStatsRepository.countRowsLastSeconds(
                "ads_dq_event_quarantine",
                "quarantined_at",
                safeWindowSeconds);
        java.time.LocalDateTime latestQuarantinedAt = storageStatsRepository.queryMaxTime(
                "ads_dq_event_quarantine",
                "quarantined_at");

        List<String> reasons = new ArrayList<>();
        if (recentQuarantinedEvents > safeMaxEvents) {
            reasons.add("recentQuarantineBurst=" + recentQuarantinedEvents + "/" + safeMaxEvents);
        }
        DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot = dqIncidentMonitorService.getCurrentSnapshot();
        String incidentStatus = incidentSnapshot == null ? "UNKNOWN" : stringValue(incidentSnapshot.status(), "UNKNOWN");
        String incidentReason = incidentSnapshot == null
                ? "missing-current-state"
                : stringValue(incidentSnapshot.statusReason(), "");
        if ("UNKNOWN".equalsIgnoreCase(incidentStatus)) {
            reasons.add("incidentStatus=UNKNOWN");
            if (!incidentReason.isBlank()) {
                reasons.add("incidentReason=" + incidentReason);
            }
        }

        boolean ready = reasons.isEmpty();
        return new DqQuarantineCheck(
                ready,
                ready ? "PASS" : "FAIL",
                safeWindowSeconds,
                safeMaxEvents,
                recentQuarantinedEvents,
                latestQuarantinedAt == null ? null : DateTimeUtil.utcDateTimeToInstant(latestQuarantinedAt),
                incidentStatus,
                incidentReason,
                reasons);
    }

    private PipelineOutputCheck evaluatePipelineOutput() {
        int safeWindowSeconds = Math.max(60, pipelineOutputWindowSeconds);
        long safeMaxAggregationLagSeconds = Math.max(0L, pipelineOutputMaxAggregationLagSeconds);
        long dwdTradeRows = storageStatsRepository.countRowsLastSeconds(
                "dwd_trade_norm",
                "event_time",
                safeWindowSeconds);
        long kline1mRows = storageStatsRepository.countRowsLastSeconds(
                "dws_kline_1m",
                "close_time",
                safeWindowSeconds);
        LocalDateTime latestDwdTradeAt = storageStatsRepository.queryMaxTime(
                "dwd_trade_norm",
                "event_time");
        LocalDateTime latestKlineCloseAt = storageStatsRepository.queryMaxTime(
                "dws_kline_1m",
                "close_time");

        List<String> reasons = new ArrayList<>();
        if (dwdTradeRows <= 0L) {
            reasons.add("dwd_trade_norm.noRecentRows");
        }
        if (kline1mRows <= 0L) {
            reasons.add("dws_kline_1m.noRecentRows");
        }
        if (latestDwdTradeAt == null) {
            reasons.add("dwd_trade_norm.missingLatestEventTime");
        }
        if (latestKlineCloseAt == null) {
            reasons.add("dws_kline_1m.missingLatestCloseTime");
        }

        long aggregationLagSeconds = -1L;
        if (latestDwdTradeAt != null && latestKlineCloseAt != null) {
            aggregationLagSeconds = Math.max(Duration.between(latestKlineCloseAt, latestDwdTradeAt).getSeconds(), 0L);
            if (aggregationLagSeconds > safeMaxAggregationLagSeconds) {
                reasons.add("aggregationLagSeconds=" + aggregationLagSeconds + "/" + safeMaxAggregationLagSeconds);
            }
        }

        boolean ready = reasons.isEmpty();
        return new PipelineOutputCheck(
                ready,
                ready ? "PASS" : "FAIL",
                safeWindowSeconds,
                safeMaxAggregationLagSeconds,
                dwdTradeRows,
                kline1mRows,
                latestDwdTradeAt == null ? null : DateTimeUtil.utcDateTimeToInstant(latestDwdTradeAt),
                latestKlineCloseAt == null ? null : DateTimeUtil.utcDateTimeToInstant(latestKlineCloseAt),
                aggregationLagSeconds,
                reasons);
    }

    private KafkaTopicContractCheck evaluateKafkaTopicContracts() {
        List<TopicContractItem> topics = new ArrayList<>();
        List<String> incompleteTopics = new ArrayList<>();
        List<String> reservedTopics = new ArrayList<>();
        List<String> reasons = new ArrayList<>();

        for (KafkaTopics.TopicContract contract : KafkaTopics.contracts()) {
            List<String> topicReasons = new ArrayList<>();
            if (isBlank(contract.topic())) {
                topicReasons.add("missingTopicName");
            }
            if (isBlank(contract.owner())) {
                topicReasons.add("missingOwner");
            }
            if (isBlank(contract.schemaVersion())) {
                topicReasons.add("missingSchemaVersion");
            }
            if (isBlank(contract.payload())) {
                topicReasons.add("missingPayload");
            }
            if (contract.requiresProducer() && (contract.producers() == null || contract.producers().isEmpty())) {
                topicReasons.add("missingProducer");
            }
            if (contract.requiresConsumer() && (contract.consumers() == null || contract.consumers().isEmpty())) {
                topicReasons.add("missingConsumer");
            }
            if (contract.lifecycle() == KafkaTopics.TopicLifecycle.RESERVED) {
                reservedTopics.add(contract.topic());
            }
            List<String> displayReasons = new ArrayList<>(topicReasons);
            if (contract.lifecycle() == KafkaTopics.TopicLifecycle.EXTERNAL_ACCEPTANCE) {
                displayReasons.add("runtimeFlowNotEnforced=externalAcceptance");
            }
            if (contract.lifecycle() == KafkaTopics.TopicLifecycle.PRODUCER_ONLY) {
                // 让快照读者知道"没有消费者"是设计如此，而不是漏登记。
                displayReasons.add("consumerNotEnforced=producerOnly;downstreamReadsSinkTable");
            }
            if (contract.lifecycle() == KafkaTopics.TopicLifecycle.MANUAL_REPLAY) {
                displayReasons.add("consumerNotEnforced=manualReplay;operatorTriggered");
            }
            boolean ready = topicReasons.isEmpty();
            if (!ready) {
                incompleteTopics.add(contract.topic());
                reasons.add(contract.topic() + "=" + String.join("|", topicReasons));
            }
            topics.add(new TopicContractItem(
                    contract.topic(),
                    contract.schemaVersion(),
                    contract.payload(),
                    contract.owner(),
                    contract.producers() == null ? List.of() : List.copyOf(contract.producers()),
                    contract.consumers() == null ? List.of() : List.copyOf(contract.consumers()),
                    contract.lifecycle().name(),
                    ready,
                    displayReasons));
        }

        boolean ready = incompleteTopics.isEmpty();
        return new KafkaTopicContractCheck(
                ready,
                ready ? "PASS" : "FAIL",
                topics,
                incompleteTopics,
                reservedTopics,
                reasons);
    }

    private StorageIdempotenceCheck evaluateStorageIdempotence() {
        Map<String, StorageEngineCheck> tables = new LinkedHashMap<>();
        List<String> nonIdempotentTables = new ArrayList<>();
        List<String> reasons = new ArrayList<>();

        for (String table : requiredIdempotentTables()) {
            String engine = stringValue(storageStatsRepository.queryTableEngine(table), "");
            var convergenceView = MarketDataTables.currentView(table);
            boolean ready = convergenceView.map(view -> ("MergeTree".equals(engine) || "ReplicatedMergeTree".equals(engine))
                    && "View".equals(storageStatsRepository.queryTableEngine(view)))
                    .orElseGet(() -> "ReplacingMergeTree".equals(engine) || "ReplicatedReplacingMergeTree".equals(engine));
            if (!ready) {
                nonIdempotentTables.add(table);
                reasons.add(table + "=" + (engine.isBlank() ? "UNKNOWN" : engine));
            }
            tables.put(table, new StorageEngineCheck(table, engine, ready));
        }

        boolean ready = nonIdempotentTables.isEmpty();
        return new StorageIdempotenceCheck(
                ready,
                ready ? "PASS" : "FAIL",
                tables,
                nonIdempotentTables,
                reasons);
    }

    private Map<String, List<String>> requiredSchema() {
        if (!depthLiquidityRequired && !fundingHistoryRequired) {
            return REQUIRED_SCHEMA;
        }
        Map<String, List<String>> schema = new LinkedHashMap<>(REQUIRED_SCHEMA);
        if (depthLiquidityRequired) {
            schema.put(DEPTH_LIQUIDITY_TABLE, DEPTH_LIQUIDITY_SCHEMA);
        }
        if (fundingHistoryRequired) {
            schema.put(FUNDING_HISTORY_TABLE, FUNDING_HISTORY_SCHEMA);
        }
        return Map.copyOf(schema);
    }

    private List<String> requiredFreshnessTables() {
        if (!depthLiquidityRequired && !fundingHistoryRequired) {
            return REQUIRED_FRESHNESS_TABLES;
        }
        List<String> tables = new ArrayList<>(REQUIRED_FRESHNESS_TABLES);
        if (depthLiquidityRequired) {
            tables.add(DEPTH_LIQUIDITY_TABLE);
        }
        if (fundingHistoryRequired) {
            tables.add(FUNDING_HISTORY_TABLE);
        }
        return List.copyOf(tables);
    }

    private List<String> requiredIdempotentTables() {
        if (!depthLiquidityRequired && !fundingHistoryRequired) {
            return REQUIRED_IDEMPOTENT_TABLES;
        }
        List<String> tables = new ArrayList<>(REQUIRED_IDEMPOTENT_TABLES);
        if (depthLiquidityRequired) {
            tables.add(DEPTH_LIQUIDITY_TABLE);
        }
        if (fundingHistoryRequired) {
            tables.add(FUNDING_HISTORY_TABLE);
        }
        return List.copyOf(tables);
    }

    private Set<String> toStringSet(Object value) {
        if (value == null) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
            return Set.copyOf(result);
        }
        if (value.getClass().isArray()) {
            Object[] array = (Object[]) value;
            for (Object item : array) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
            return Set.copyOf(result);
        }
        result.add(String.valueOf(value));
        return Set.copyOf(result);
    }

    private boolean toBoolean(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private static Optional<Boolean> observedBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return Optional.of(bool);
        }
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) return Optional.of(Boolean.TRUE);
            if ("false".equalsIgnoreCase(text)) return Optional.of(Boolean.FALSE);
        }
        return Optional.empty();
    }

    private static Long nonnegativeCount(Object value) {
        Long count = MonitoringUtils.toNullableLong(value);
        return count != null && count >= 0L ? count : null;
    }

    private String stringValue(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public record ReleaseGateSnapshot(
            String status,
            boolean ready,
            long evaluatedAt,
            boolean schemaReady,
            Map<String, SchemaTableCheck> schemaTables,
            BacktestPersistenceCheck backtestPersistence,
            FlinkCheckpointCheck flinkCheckpoint,
            WebSocketTransportCheck websocketTransport,
            CollectorIngressCheck collectorIngress,
            FreshnessCheck freshness,
            DqQuarantineCheck dqQuarantine,
            PipelineOutputCheck pipelineOutput,
            KafkaTopicMonitorService.TopicHealthSnapshot kafkaTopics,
            KafkaTopicContractCheck kafkaTopicContract,
            StorageIdempotenceCheck storageIdempotence,
            ModelVersionRegistry.RegistryReadiness modelRegistry,
            SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot schedulerCoordinator,
            List<String> failures
    ) {
        public ReleaseGateSnapshot {
            schemaTables = schemaTables == null ? null : Map.copyOf(schemaTables);
            failures = failures == null ? null : List.copyOf(failures);
        }
    }

    public record SchemaTableCheck(
            boolean ready,
            List<String> expectedColumns,
            List<String> actualColumns,
            List<String> missingColumns,
            List<String> legacyColumns
    ) {
        public SchemaTableCheck {
            expectedColumns = expectedColumns == null ? null : List.copyOf(expectedColumns);
            actualColumns = actualColumns == null ? null : List.copyOf(actualColumns);
            missingColumns = missingColumns == null ? null : List.copyOf(missingColumns);
            legacyColumns = legacyColumns == null ? null : List.copyOf(legacyColumns);
        }
    }

    public record BacktestPersistenceCheck(
            boolean ready,
            String status,
            String reason
    ) {}

    public record FlinkCheckpointCheck(
            boolean ready,
            String status,
            String flinkStatus,
            Long checkpointCount,
            Long lastCheckpointTime,
            Long checkpointAgeMs,
            List<String> requiredJobs,
            List<String> runningRequiredJobs,
            List<String> missingRequiredJobs,
            List<String> reasons
    ) {
        public FlinkCheckpointCheck {
            requiredJobs = requiredJobs == null ? null : List.copyOf(requiredJobs);
            runningRequiredJobs = runningRequiredJobs == null ? null : List.copyOf(runningRequiredJobs);
            missingRequiredJobs = missingRequiredJobs == null ? null : List.copyOf(missingRequiredJobs);
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record WebSocketTransportCheck(
            boolean ready,
            String status,
            int httpStatus,
            boolean sockJsAdvertised,
            List<String> reasons
    ) {
        public WebSocketTransportCheck {
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record CollectorIngressCheck(
            boolean ready,
            String status,
            String collectorRole,
            String leadershipStatus,
            boolean collectorRuntimeActive,
            boolean collectorLeaderRequired,
            Boolean loadSheddingEnabled,
            Boolean loadSheddingActive,
            Boolean ingressPressureMode,
            Integer totalConnections,
            Double ingressPressureRatio,
            Long throttledEvents,
            Long coalescedEvents,
            Long droppedEvents,
            CollectorLoadProfileCheck loadProfile,
            List<String> reasons
    ) {
        public CollectorIngressCheck {
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record CollectorLoadProfileCheck(
            String outcome,
            boolean runtimeConsistent,
            String originalFailureStage,
            String rollbackFailureStage,
            long observedAt,
            boolean desiredApplied
    ) {
        private static CollectorLoadProfileCheck unknown() {
            return new CollectorLoadProfileCheck("unknown", false, "", "", 0L, false);
        }
    }

    public record FreshnessCheck(
            boolean ready,
            String status,
            Map<String, FreshnessTableCheck> tables,
            List<String> staleTables,
            List<String> reasons
    ) {
        public FreshnessCheck {
            tables = tables == null ? null : Map.copyOf(tables);
            staleTables = staleTables == null ? null : List.copyOf(staleTables);
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record DqQuarantineCheck(
            boolean ready,
            String status,
            int windowSeconds,
            long maxAllowedEvents,
            long recentQuarantinedEvents,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            java.time.Instant latestQuarantinedAt,
            String incidentStatus,
            String incidentReason,
            List<String> reasons
    ) {
        public DqQuarantineCheck {
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record PipelineOutputCheck(
            boolean ready,
            String status,
            int windowSeconds,
            long maxAggregationLagSeconds,
            long dwdTradeRows,
            long kline1mRows,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            java.time.Instant latestDwdTradeAt,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            java.time.Instant latestKlineCloseAt,
            long aggregationLagSeconds,
            List<String> reasons
    ) {
        public PipelineOutputCheck {
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record KafkaTopicContractCheck(
            boolean ready,
            String status,
            List<TopicContractItem> topics,
            List<String> incompleteTopics,
            List<String> reservedTopics,
            List<String> reasons
    ) {
        public KafkaTopicContractCheck {
            topics = topics == null ? null : List.copyOf(topics);
            incompleteTopics = incompleteTopics == null ? null : List.copyOf(incompleteTopics);
            reservedTopics = reservedTopics == null ? null : List.copyOf(reservedTopics);
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record TopicContractItem(
            String topic,
            String schemaVersion,
            String payload,
            String owner,
            List<String> producers,
            List<String> consumers,
            String lifecycle,
            boolean ready,
            List<String> reasons
    ) {
        public TopicContractItem {
            producers = producers == null ? null : List.copyOf(producers);
            consumers = consumers == null ? null : List.copyOf(consumers);
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record StorageIdempotenceCheck(
            boolean ready,
            String status,
            Map<String, StorageEngineCheck> tables,
            List<String> nonIdempotentTables,
            List<String> reasons
    ) {
        public StorageIdempotenceCheck {
            tables = tables == null ? null : Map.copyOf(tables);
            nonIdempotentTables = nonIdempotentTables == null ? null : List.copyOf(nonIdempotentTables);
            reasons = reasons == null ? null : List.copyOf(reasons);
        }
    }

    public record StorageEngineCheck(
            String table,
            String engine,
            boolean ready
    ) {}

    public record FreshnessTableCheck(
            boolean ready,
            String status,
            Long lagSeconds
    ) {}
}
