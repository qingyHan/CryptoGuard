-- 旧行保留原时间语义；新版推断只追加带决策身份的事实。
ALTER TABLE ads_model_signal_1m
    ADD COLUMN IF NOT EXISTS decision_id String,
    ADD COLUMN IF NOT EXISTS decision_context_hash String,
    ADD COLUMN IF NOT EXISTS decision_context_json String CODEC(ZSTD(3)),
    ADD COLUMN IF NOT EXISTS decided_at DateTime64(3, 'UTC') DEFAULT ts,
    ADD COLUMN IF NOT EXISTS evaluation_ts DateTime('UTC') DEFAULT ts,
    ADD COLUMN IF NOT EXISTS snapshot_digest String,
    ADD COLUMN IF NOT EXISTS input_json String CODEC(ZSTD(3)),
    ADD COLUMN IF NOT EXISTS active_path UInt8,
    ADD COLUMN IF NOT EXISTS gate_status String,
    ADD COLUMN IF NOT EXISTS gate_action String,
    ADD COLUMN IF NOT EXISTS recommendation_status String,
    MODIFY ORDER BY (std_symbol, timeframe, ts, model_name, model_version, feature_version, decision_id);

ALTER TABLE ads_signal_outcome_eval_1m
    ADD COLUMN IF NOT EXISTS decision_id String,
    ADD COLUMN IF NOT EXISTS decided_at DateTime64(3, 'UTC') DEFAULT signal_ts,
    ADD COLUMN IF NOT EXISTS evaluation_ts DateTime('UTC') DEFAULT signal_ts,
    MODIFY ORDER BY (std_symbol, timeframe, model_name, signal_ts, horizon_minutes, model_version, feature_version, decision_id);

-- 新线上路径直接投影同一次写入的原始事实，消除 raw / active 双写分叉。
CREATE OR REPLACE VIEW ads_model_active_decision AS
SELECT std_symbol, timeframe, ts, model_name, signal, score,
       gate_status, gate_action, recommendation_status, updated_at,
       model_version, feature_version, feature_ts, training_window,
       decision_id, decision_context_hash, decided_at, evaluation_ts, snapshot_digest, input_json
FROM ads_model_signal_1m FINAL
WHERE active_path = 1 AND decision_id != ''
UNION ALL
SELECT std_symbol, timeframe, ts, model_name, signal, score,
       gate_status, gate_action, recommendation_status, updated_at,
       model_version, feature_version, feature_ts, training_window,
       '' AS decision_id, '' AS decision_context_hash, toDateTime64(updated_at, 3, 'UTC') AS decided_at,
       ts AS evaluation_ts, '' AS snapshot_digest, '' AS input_json
FROM ads_model_signal_active_1m FINAL;

CREATE OR REPLACE VIEW ads_decision_trace_event AS
SELECT
    event_time,
    event_type,
    multiIf(
        JSONExtractString(extra_json, 'decisionTraceId') != '',
        JSONExtractString(extra_json, 'decisionTraceId'),
        JSONExtractString(extra_json, 'traceId') != '',
        JSONExtractString(extra_json, 'traceId'),
        alert_id != '',
        concat('alert:', alert_id),
        ''
    ) AS decision_trace_id,
    multiIf(
        event_type IN ('agent_chat_response', 'agent_chat_feedback'),
        'AGENT_CHAT',
        event_type = 'paper_trading_signal',
        'PAPER_TRADING',
        event_type IN ('alert_action', 'alert_view_duration', 'evidence_drilldown', 'alert_brief_generated'),
        'ALERT_WHY',
        'UNKNOWN'
    ) AS decision_source,
    multiIf(
        event_type IN ('agent_chat_response', 'paper_trading_signal', 'alert_brief_generated'),
        'SUGGESTION',
        event_type = 'agent_chat_feedback',
        'FEEDBACK',
        event_type = 'alert_action' AND (
            JSONExtractString(extra_json, 'verdict') != ''
            OR JSONExtractString(extra_json, 'feedback') != ''
        ),
        'FEEDBACK',
        event_type IN ('alert_view_duration', 'evidence_drilldown', 'alert_action'),
        'EVIDENCE_INTERACTION',
        'UNKNOWN'
    ) AS event_role,
    alert_id,
    symbol,
    if(
        JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0,
        JSONExtractInt(extra_json, 'decisionTriggerTimestamp'),
        ifNull(client_ts, toUnixTimestamp64Milli(event_time))
    ) AS decision_trigger_ts_ms,
    multiIf(
        JSONExtractString(extra_json, 'feedback') != '',
        JSONExtractString(extra_json, 'feedback'),
        JSONExtractString(extra_json, 'verdict') != '',
        JSONExtractString(extra_json, 'verdict'),
        ''
    ) AS feedback_action,
    multiIf(
        JSONExtractString(extra_json, 'outcomeMode') != '',
        JSONExtractString(extra_json, 'outcomeMode'),
        JSONHas(extra_json, 'outcomeHorizonMinutes')
            OR JSONHas(extra_json, 'outcomeReturnBps')
            OR JSONHas(extra_json, 'outcomeAlignedReturnBps')
            OR JSONHas(extra_json, 'outcomeMaxAdverseExcursionBps'),
        'FIXED_HORIZON',
        JSONHas(extra_json, 'resultTotalReturnPct'),
        'CUMULATIVE_SNAPSHOT',
        ''
    ) AS outcome_mode,
    multiIf(
        JSONExtractString(extra_json, 'riskMetricType') != '',
        JSONExtractString(extra_json, 'riskMetricType'),
        JSONHas(extra_json, 'outcomeMaxAdverseExcursionBps'),
        'MAX_ADVERSE_EXCURSION',
        JSONHas(extra_json, 'resultMaxDrawdownPct'),
        'SNAPSHOT_MAX_DRAWDOWN',
        ''
    ) AS risk_metric_type,
    multiIf(
        JSONExtractString(extra_json, 'outcomeProvenance') != '',
        JSONExtractString(extra_json, 'outcomeProvenance'),
        JSONExtractString(extra_json, 'provenance') != '',
        JSONExtractString(extra_json, 'provenance'),
        event_type = 'paper_trading_signal',
        'SYNTHETIC',
        ''
    ) AS outcome_provenance,
    multiIf(
        JSONHas(extra_json, 'advisoryOnly'),
        JSONExtractBool(extra_json, 'advisoryOnly'),
        JSONHas(extra_json, 'isAdvisoryOnly'),
        JSONExtractBool(extra_json, 'isAdvisoryOnly'),
        event_type IN ('paper_trading_signal', 'alert_brief_generated'),
        1,
        0
    ) AS advisory_only,
    JSONExtractString(extra_json, 'accountId') AS account_id,
    JSONExtractString(extra_json, 'feedMode') AS feed_mode,
    JSONExtractString(extra_json, 'dataSource') AS data_source,
    if(JSONHas(extra_json, 'dataFreshnessMs'), JSONExtractInt(extra_json, 'dataFreshnessMs'), NULL) AS data_freshness_ms,
    if(JSONHas(extra_json, 'lastBarTimestamp'), JSONExtractInt(extra_json, 'lastBarTimestamp'), NULL) AS last_bar_ts_ms,
    JSONExtractString(extra_json, 'signal') AS signal,
    JSONExtractString(extra_json, 'signalSource') AS signal_source,
    JSONExtractString(extra_json, 'strategyType') AS strategy_type,
    JSONExtractString(extra_json, 'interval') AS timeframe,
    if(JSONHas(extra_json, 'resultTotalReturnPct'), JSONExtractFloat(extra_json, 'resultTotalReturnPct'), NULL) AS outcome_return_pct,
    if(JSONHas(extra_json, 'resultMaxDrawdownPct'), JSONExtractFloat(extra_json, 'resultMaxDrawdownPct'), NULL) AS outcome_max_drawdown_pct,
    if(JSONHas(extra_json, 'resultWinRatePct'), JSONExtractFloat(extra_json, 'resultWinRatePct'), NULL) AS outcome_win_rate_pct,
    if(JSONHas(extra_json, 'resultTotalTrades'), JSONExtractInt(extra_json, 'resultTotalTrades'), NULL) AS outcome_trade_count,
    if(JSONHas(extra_json, 'resultFinalCapital'), JSONExtractFloat(extra_json, 'resultFinalCapital'), NULL) AS outcome_final_capital,
    if(JSONHas(extra_json, 'outcomeHorizonMinutes'), JSONExtractInt(extra_json, 'outcomeHorizonMinutes'), NULL) AS outcome_horizon_minutes,
    if(JSONHas(extra_json, 'outcomeReturnBps'), JSONExtractFloat(extra_json, 'outcomeReturnBps'), NULL) AS outcome_return_bps,
    if(JSONHas(extra_json, 'outcomeAlignedReturnBps'), JSONExtractFloat(extra_json, 'outcomeAlignedReturnBps'), NULL) AS outcome_aligned_return_bps,
    if(JSONHas(extra_json, 'outcomeMaxAdverseExcursionBps'), JSONExtractFloat(extra_json, 'outcomeMaxAdverseExcursionBps'), NULL) AS outcome_max_adverse_excursion_bps,
    JSONExtractString(extra_json, 'outcomeLabel') AS outcome_label,
    if(JSONHas(extra_json, 'outcomeEvaluatedAt'), JSONExtractInt(extra_json, 'outcomeEvaluatedAt'), NULL) AS outcome_evaluated_at_ms
FROM cog_kpi_event
WHERE (event_origin = 'SERVER' AND event_type IN (
    'agent_chat_response', 'paper_trading_signal', 'alert_brief_generated'
))
OR (event_origin = 'CLIENT' AND event_type IN (
    'agent_chat_feedback', 'alert_action', 'alert_view_duration', 'evidence_drilldown'
))
UNION ALL
SELECT
    model_signal.decided_at AS event_time,
    'model_signal' AS event_type,
    concat(concat('model:', hex(SHA256(toJSONString(tuple(
        model_signal.std_symbol, model_signal.timeframe, model_signal.model_name,
        toUnixTimestamp(model_signal.ts), model_signal.model_version, model_signal.feature_version
    ))))), if(model_signal.decision_id = '', '', concat(':', model_signal.decision_id))) AS decision_trace_id,
    'MODEL_SIGNAL' AS decision_source,
    'SUGGESTION' AS event_role,
    '' AS alert_id,
    model_signal.std_symbol AS symbol,
    toUnixTimestamp64Milli(model_signal.decided_at) AS decision_trigger_ts_ms,
    '' AS feedback_action,
    '' AS outcome_mode,
    '' AS risk_metric_type,
    '' AS outcome_provenance,
    1 AS advisory_only,
    '' AS account_id,
    '' AS feed_mode,
    '' AS data_source,
    CAST(NULL, 'Nullable(Int64)') AS data_freshness_ms,
    CAST(NULL, 'Nullable(Int64)') AS last_bar_ts_ms,
    model_signal.signal AS signal,
    model_signal.model_name AS signal_source,
    'MODEL_SIGNAL' AS strategy_type,
    model_signal.timeframe AS timeframe,
    CAST(NULL, 'Nullable(Float64)') AS outcome_return_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_max_drawdown_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_win_rate_pct,
    CAST(NULL, 'Nullable(Int64)') AS outcome_trade_count,
    CAST(NULL, 'Nullable(Float64)') AS outcome_final_capital,
    CAST(NULL, 'Nullable(Int64)') AS outcome_horizon_minutes,
    CAST(NULL, 'Nullable(Float64)') AS outcome_return_bps,
    CAST(NULL, 'Nullable(Float64)') AS outcome_aligned_return_bps,
    CAST(NULL, 'Nullable(Float64)') AS outcome_max_adverse_excursion_bps,
    '' AS outcome_label,
    CAST(NULL, 'Nullable(Int64)') AS outcome_evaluated_at_ms
FROM ads_model_signal_1m AS model_signal FINAL
WHERE model_signal.model_version != '' AND model_signal.feature_version != ''
UNION ALL
SELECT
    model_outcome.evaluated_at AS event_time,
    'model_signal_outcome' AS event_type,
    concat(concat('model:', hex(SHA256(toJSONString(tuple(
        model_outcome.std_symbol, model_outcome.timeframe, model_outcome.model_name,
        toUnixTimestamp(model_outcome.signal_ts), model_outcome.model_version, model_outcome.feature_version
    ))))), if(model_outcome.decision_id = '', '', concat(':', model_outcome.decision_id))) AS decision_trace_id,
    'MODEL_SIGNAL' AS decision_source,
    'OUTCOME' AS event_role,
    '' AS alert_id,
    model_outcome.std_symbol AS symbol,
    toUnixTimestamp64Milli(model_outcome.decided_at) AS decision_trigger_ts_ms,
    '' AS feedback_action,
    'FIXED_HORIZON' AS outcome_mode,
    'MAX_ADVERSE_EXCURSION' AS risk_metric_type,
    'DERIVED' AS outcome_provenance,
    1 AS advisory_only,
    '' AS account_id,
    '' AS feed_mode,
    '' AS data_source,
    CAST(NULL, 'Nullable(Int64)') AS data_freshness_ms,
    CAST(NULL, 'Nullable(Int64)') AS last_bar_ts_ms,
    model_outcome.signal AS signal,
    model_outcome.model_name AS signal_source,
    'MODEL_SIGNAL' AS strategy_type,
    model_outcome.timeframe AS timeframe,
    CAST(NULL, 'Nullable(Float64)') AS outcome_return_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_max_drawdown_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_win_rate_pct,
    CAST(NULL, 'Nullable(Int64)') AS outcome_trade_count,
    CAST(NULL, 'Nullable(Float64)') AS outcome_final_capital,
    toInt64(model_outcome.horizon_minutes) AS outcome_horizon_minutes,
    toFloat64(model_outcome.return_bps) AS outcome_return_bps,
    toFloat64(model_outcome.aligned_return_bps) AS outcome_aligned_return_bps,
    toFloat64(model_outcome.max_adverse_excursion_bps) AS outcome_max_adverse_excursion_bps,
    model_outcome.outcome AS outcome_label,
    toInt64(toUnixTimestamp(model_outcome.evaluated_at) * 1000) AS outcome_evaluated_at_ms
FROM ads_signal_outcome_eval_1m AS model_outcome FINAL
WHERE model_outcome.model_version != '' AND model_outcome.feature_version != '';
