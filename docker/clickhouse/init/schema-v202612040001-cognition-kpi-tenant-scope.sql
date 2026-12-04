-- 租户由认证主体或持久业务记录提供。旧行缺少归属，不能用于租户聚合。
ALTER TABLE cog_kpi_event ADD COLUMN IF NOT EXISTS tenant_id UInt64 DEFAULT 0;
ALTER TABLE cog_feedback_log ADD COLUMN IF NOT EXISTS tenant_id UInt64 DEFAULT 0;

-- 公共市场模型不属于租户。只有视图的两个模型分支显式生成该范围。
CREATE OR REPLACE VIEW ads_decision_trace_event AS
SELECT
    tenant_id,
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
WHERE tenant_id > 0 AND ((event_origin = 'SERVER' AND event_type IN (
    'agent_chat_response', 'paper_trading_signal', 'alert_brief_generated'
))
OR (event_origin = 'CLIENT' AND event_type IN (
    'agent_chat_feedback', 'alert_action', 'alert_view_duration', 'evidence_drilldown'
)))
UNION ALL
SELECT
    toUInt64(0) AS tenant_id,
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
    toUInt64(0) AS tenant_id,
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

CREATE OR REPLACE VIEW ads_paper_trading_fixed_horizon_outcome_1m AS
SELECT
    base.tenant_id,
    base.decision_trace_id,
    base.symbol,
    base.account_id,
    base.feed_mode,
    base.signal,
    base.signal_source,
    base.strategy_type,
    base.timeframe,
    base.horizon_minutes,
    base.decision_trigger_ts_ms,
    base.entry_time,
    base.exit_time,
    base.entry_price,
    base.exit_price,
    base.return_bps,
    multiIf(
        base.signal = 'BUY',
        base.return_bps,
        base.signal = 'SELL',
        -base.return_bps,
        base.signal = 'HOLD',
        -abs(base.return_bps),
        0.0
    ) AS aligned_return_bps,
    multiIf(
        base.signal = 'BUY',
        round(greatest(base.entry_price - base.path_low, 0.0) / base.entry_price * 10000, 4),
        base.signal = 'SELL',
        round(greatest(base.path_high - base.entry_price, 0.0) / base.entry_price * 10000, 4),
        base.signal = 'HOLD',
        round(greatest(abs(base.path_high - base.entry_price), abs(base.entry_price - base.path_low)) / base.entry_price * 10000, 4),
        0.0
    ) AS max_adverse_excursion_bps,
    multiIf(
        base.signal = 'BUY' AND base.return_bps > 0,
        'HIT',
        base.signal = 'BUY' AND base.return_bps < 0,
        'MISS',
        base.signal = 'SELL' AND base.return_bps < 0,
        'HIT',
        base.signal = 'SELL' AND base.return_bps > 0,
        'MISS',
        base.signal = 'HOLD' AND base.return_bps = 0,
        'HIT',
        base.signal = 'HOLD',
        'MISS',
        'NEUTRAL'
    ) AS outcome_label,
    'FIXED_HORIZON' AS outcome_mode,
    'MAX_ADVERSE_EXCURSION' AS risk_metric_type,
    'DERIVED' AS outcome_provenance,
    base.exit_time + INTERVAL 1 MINUTE AS evaluated_at
FROM (
    SELECT
        signal.tenant_id,
        signal.decision_trace_id,
        signal.symbol,
        signal.account_id,
        signal.feed_mode,
        signal.signal,
        signal.signal_source,
        signal.strategy_type,
        signal.timeframe,
        1 AS horizon_minutes,
        signal.decision_trigger_ts_ms,
        entry.open_time AS entry_time,
        exit.open_time AS exit_time,
        toFloat64(entry.close) AS entry_price,
        toFloat64(exit.close) AS exit_price,
        least(toFloat64(entry.low), toFloat64(exit.low)) AS path_low,
        greatest(toFloat64(entry.high), toFloat64(exit.high)) AS path_high,
        round((toFloat64(exit.close) - toFloat64(entry.close)) / toFloat64(entry.close) * 10000, 4) AS return_bps
    FROM ads_decision_trace_event signal
    INNER JOIN dws_kline_1m entry
        ON entry.std_symbol = signal.symbol
        AND entry.open_time = toDateTime(intDiv(signal.last_bar_ts_ms, 1000))
    INNER JOIN dws_kline_1m exit
        ON exit.std_symbol = signal.symbol
        AND exit.open_time = entry.open_time + INTERVAL 1 MINUTE
    WHERE signal.decision_source = 'PAPER_TRADING'
      AND signal.event_role = 'SUGGESTION'
      AND signal.feed_mode = 'REALTIME'
      AND signal.data_source = 'REALTIME_KLINE'
      AND signal.last_bar_ts_ms IS NOT NULL
      AND modulo(signal.last_bar_ts_ms, 60000) = 0
      AND signal.timeframe = '1m'
      AND signal.signal IN ('BUY', 'SELL', 'HOLD')
      AND entry.close > 0
      AND exit.close > 0
) base;

CREATE OR REPLACE VIEW ads_decision_quality_fact AS
SELECT
    tenant_id,
    decision_trace_id,
    argMaxIf(source_decision_source, tuple(event_time, source_decision_trigger_ts_ms), source_decision_source != '') AS decision_source,
    argMaxIf(source_symbol, tuple(event_time, source_decision_trigger_ts_ms), source_symbol != '') AS symbol,
    argMaxIf(source_alert_id, tuple(event_time, source_decision_trigger_ts_ms), source_alert_id != '') AS alert_id,
    min(event_time) AS first_event_time,
    max(event_time) AS last_event_time,
    min(source_decision_trigger_ts_ms) AS decision_trigger_ts_ms,
    countIf(source_event_role = 'SUGGESTION') AS suggestion_event_count,
    countIf(source_event_role = 'FEEDBACK') AS feedback_event_count,
    countIf(source_event_role = 'EVIDENCE_INTERACTION') AS evidence_interaction_count,
    countIf(source_event_role = 'SUGGESTION') > 0 AS has_suggestion,
    countIf(source_event_role = 'FEEDBACK') > 0 AS has_feedback,
    countIf(source_event_role = 'EVIDENCE_INTERACTION') > 0 AS has_evidence_interaction,
    countIf(source_outcome_mode != '') > 0 AS has_outcome,
    argMaxIf(source_feedback_action, tuple(event_time, source_decision_trigger_ts_ms), source_feedback_action != '') AS feedback_action,
    argMaxIf(source_outcome_mode, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_mode != '') AS outcome_mode,
    argMaxIf(source_risk_metric_type, tuple(event_time, source_decision_trigger_ts_ms), source_risk_metric_type != '') AS risk_metric_type,
    argMaxIf(source_outcome_provenance, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_provenance != '') AS outcome_provenance,
    countIf(source_event_role = 'SUGGESTION') > 0
        AND countIf(source_event_role = 'SUGGESTION' AND source_advisory_only = 0) = 0 AS advisory_only,
    argMaxIf(source_account_id, tuple(event_time, source_decision_trigger_ts_ms), source_account_id != '') AS account_id,
    argMaxIf(source_feed_mode, tuple(event_time, source_decision_trigger_ts_ms), source_feed_mode != '') AS feed_mode,
    argMaxIf(source_data_source, tuple(event_time, source_decision_trigger_ts_ms), source_data_source != '') AS data_source,
    argMaxIf(source_data_freshness_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_data_freshness_ms)) AS data_freshness_ms,
    argMaxIf(source_last_bar_ts_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_last_bar_ts_ms)) AS last_bar_ts_ms,
    argMaxIf(source_signal, tuple(event_time, source_decision_trigger_ts_ms), source_signal != '') AS signal,
    argMaxIf(source_signal_source, tuple(event_time, source_decision_trigger_ts_ms), source_signal_source != '') AS signal_source,
    argMaxIf(source_strategy_type, tuple(event_time, source_decision_trigger_ts_ms), source_strategy_type != '') AS strategy_type,
    argMaxIf(source_timeframe, tuple(event_time, source_decision_trigger_ts_ms), source_timeframe != '') AS timeframe,
    argMaxIf(source_outcome_return_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_return_pct)) AS outcome_return_pct,
    argMaxIf(source_outcome_max_drawdown_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_max_drawdown_pct)) AS outcome_max_drawdown_pct,
    argMaxIf(source_outcome_win_rate_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_win_rate_pct)) AS outcome_win_rate_pct,
    argMaxIf(source_outcome_trade_count, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_trade_count)) AS outcome_trade_count,
    argMaxIf(source_outcome_final_capital, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_final_capital)) AS outcome_final_capital,
    argMaxIf(source_outcome_horizon_minutes, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_horizon_minutes)) AS outcome_horizon_minutes,
    argMaxIf(source_outcome_return_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_return_bps)) AS outcome_return_bps,
    argMaxIf(source_outcome_aligned_return_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_aligned_return_bps)) AS outcome_aligned_return_bps,
    argMaxIf(source_outcome_max_adverse_excursion_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_max_adverse_excursion_bps)) AS outcome_max_adverse_excursion_bps,
    argMaxIf(source_outcome_label, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_label != '') AS outcome_label,
    argMaxIf(source_outcome_evaluated_at_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_evaluated_at_ms)) AS outcome_evaluated_at_ms
FROM (
    SELECT
        event_time,
        event_type,
        tenant_id,
        decision_trace_id,
        decision_source AS source_decision_source,
        event_role AS source_event_role,
        alert_id AS source_alert_id,
        symbol AS source_symbol,
        decision_trigger_ts_ms AS source_decision_trigger_ts_ms,
        feedback_action AS source_feedback_action,
        outcome_mode AS source_outcome_mode,
        risk_metric_type AS source_risk_metric_type,
        outcome_provenance AS source_outcome_provenance,
        advisory_only AS source_advisory_only,
        account_id AS source_account_id,
        feed_mode AS source_feed_mode,
        data_source AS source_data_source,
        data_freshness_ms AS source_data_freshness_ms,
        last_bar_ts_ms AS source_last_bar_ts_ms,
        signal AS source_signal,
        signal_source AS source_signal_source,
        strategy_type AS source_strategy_type,
        timeframe AS source_timeframe,
        outcome_return_pct AS source_outcome_return_pct,
        outcome_max_drawdown_pct AS source_outcome_max_drawdown_pct,
        outcome_win_rate_pct AS source_outcome_win_rate_pct,
        outcome_trade_count AS source_outcome_trade_count,
        outcome_final_capital AS source_outcome_final_capital,
        outcome_horizon_minutes AS source_outcome_horizon_minutes,
        outcome_return_bps AS source_outcome_return_bps,
        outcome_aligned_return_bps AS source_outcome_aligned_return_bps,
        outcome_max_adverse_excursion_bps AS source_outcome_max_adverse_excursion_bps,
        outcome_label AS source_outcome_label,
        outcome_evaluated_at_ms AS source_outcome_evaluated_at_ms
    FROM ads_decision_trace_event
    UNION ALL
    SELECT
        evaluated_at AS event_time,
        'paper_trading_fixed_horizon_outcome' AS event_type,
        tenant_id,
        decision_trace_id,
        'PAPER_TRADING' AS decision_source,
        'OUTCOME' AS event_role,
        '' AS alert_id,
        symbol,
        decision_trigger_ts_ms AS source_decision_trigger_ts_ms,
        '' AS feedback_action,
        outcome_mode,
        risk_metric_type,
        outcome_provenance,
        1 AS advisory_only,
        account_id,
        feed_mode,
        '' AS data_source,
        CAST(NULL, 'Nullable(Int64)') AS data_freshness_ms,
        CAST(NULL, 'Nullable(Int64)') AS last_bar_ts_ms,
        signal,
        signal_source,
        strategy_type,
        timeframe,
        CAST(NULL, 'Nullable(Float64)') AS outcome_return_pct,
        CAST(NULL, 'Nullable(Float64)') AS outcome_max_drawdown_pct,
        CAST(NULL, 'Nullable(Float64)') AS outcome_win_rate_pct,
        CAST(NULL, 'Nullable(Int64)') AS outcome_trade_count,
        CAST(NULL, 'Nullable(Float64)') AS outcome_final_capital,
        toInt64(horizon_minutes) AS outcome_horizon_minutes,
        return_bps AS outcome_return_bps,
        aligned_return_bps AS outcome_aligned_return_bps,
        max_adverse_excursion_bps AS outcome_max_adverse_excursion_bps,
        outcome_label,
        toInt64(toUnixTimestamp(evaluated_at) * 1000) AS outcome_evaluated_at_ms
    FROM ads_paper_trading_fixed_horizon_outcome_1m
) decision_events
WHERE decision_trace_id != ''
GROUP BY tenant_id, decision_trace_id;

CREATE OR REPLACE VIEW ads_decision_quality_horizon_fact AS
SELECT
    base.tenant_id,
    base.decision_trace_id,
    base.decision_source,
    base.symbol,
    base.decision_trigger_ts_ms,
    base.account_id,
    base.feed_mode,
    base.signal,
    base.signal_source,
    base.strategy_type,
    base.timeframe,
    outcome.outcome_horizon_minutes AS outcome_horizon_minutes,
    outcome.outcome_return_bps AS outcome_return_bps,
    outcome.outcome_aligned_return_bps AS outcome_aligned_return_bps,
    outcome.outcome_max_adverse_excursion_bps AS outcome_max_adverse_excursion_bps,
    outcome.outcome_label AS outcome_label,
    outcome.outcome_mode AS outcome_mode,
    outcome.risk_metric_type AS risk_metric_type,
    outcome.outcome_provenance AS outcome_provenance,
    outcome.outcome_evaluated_at_ms AS outcome_evaluated_at_ms
FROM ads_decision_quality_fact base
INNER JOIN (
    SELECT
        tenant_id,
        decision_trace_id,
        toUInt16(source_outcome_horizon_minutes) AS outcome_horizon_minutes,
        argMaxIf(source_outcome_return_bps, tuple(event_time, source_outcome_evaluated_at_ms),
            isNotNull(source_outcome_return_bps)) AS outcome_return_bps,
        argMaxIf(source_outcome_aligned_return_bps, tuple(event_time, source_outcome_evaluated_at_ms),
            isNotNull(source_outcome_aligned_return_bps)) AS outcome_aligned_return_bps,
        argMaxIf(source_outcome_max_adverse_excursion_bps, tuple(event_time, source_outcome_evaluated_at_ms),
            isNotNull(source_outcome_max_adverse_excursion_bps)) AS outcome_max_adverse_excursion_bps,
        argMaxIf(source_outcome_label, tuple(event_time, source_outcome_evaluated_at_ms),
            source_outcome_label != '') AS outcome_label,
        argMaxIf(source_outcome_mode, tuple(event_time, source_outcome_evaluated_at_ms),
            source_outcome_mode != '') AS outcome_mode,
        argMaxIf(source_risk_metric_type, tuple(event_time, source_outcome_evaluated_at_ms),
            source_risk_metric_type != '') AS risk_metric_type,
        argMaxIf(source_outcome_provenance, tuple(event_time, source_outcome_evaluated_at_ms),
            source_outcome_provenance != '') AS outcome_provenance,
        max(source_outcome_evaluated_at_ms) AS outcome_evaluated_at_ms
    FROM (
        SELECT
            event_time,
            tenant_id,
            decision_trace_id,
            outcome_horizon_minutes AS source_outcome_horizon_minutes,
            outcome_return_bps AS source_outcome_return_bps,
            outcome_aligned_return_bps AS source_outcome_aligned_return_bps,
            outcome_max_adverse_excursion_bps AS source_outcome_max_adverse_excursion_bps,
            outcome_label AS source_outcome_label,
            outcome_mode AS source_outcome_mode,
            risk_metric_type AS source_risk_metric_type,
            outcome_provenance AS source_outcome_provenance,
            coalesce(outcome_evaluated_at_ms, toInt64(0)) AS source_outcome_evaluated_at_ms
        FROM ads_decision_trace_event
        WHERE event_role = 'OUTCOME'
          AND isNotNull(outcome_horizon_minutes)
          AND outcome_horizon_minutes > 0
        UNION ALL
        SELECT
            evaluated_at AS event_time,
            tenant_id,
            decision_trace_id,
            toInt64(horizon_minutes) AS source_outcome_horizon_minutes,
            return_bps AS source_outcome_return_bps,
            aligned_return_bps AS source_outcome_aligned_return_bps,
            max_adverse_excursion_bps AS source_outcome_max_adverse_excursion_bps,
            outcome_label AS source_outcome_label,
            outcome_mode AS source_outcome_mode,
            risk_metric_type AS source_risk_metric_type,
            outcome_provenance AS source_outcome_provenance,
            -- evaluated_at is DateTime in this view under ClickHouse 24.11; the
            -- DateTime64-only helper rejects it. Keep the established second-to-ms
            -- conversion used by the sibling decision-quality view above.
            toInt64(toUnixTimestamp(evaluated_at) * 1000) AS source_outcome_evaluated_at_ms
        FROM ads_paper_trading_fixed_horizon_outcome_1m
        WHERE horizon_minutes > 0
    ) horizon_events
    WHERE decision_trace_id != ''
    GROUP BY tenant_id, decision_trace_id, source_outcome_horizon_minutes
) outcome ON outcome.tenant_id = base.tenant_id AND outcome.decision_trace_id = base.decision_trace_id
WHERE base.has_suggestion;
