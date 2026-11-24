import json
import re
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
API_DOC = ROOT / "crypto-api-service" / "API.md"
BASELINE_DIR = ROOT / "crypto-api-service" / "api-baseline"


BASELINE_FILES = [
    "openapi-market-baseline.json",
    "openapi-analysis-baseline.json",
    "openapi-backtests-baseline.json",
    "openapi-paper-trading-baseline.json",
    "openapi-cognition-baseline.json",
    "openapi-monitor-baseline.json",
]

FRONTEND_API_LITERAL_ROOTS = [
    ROOT / "crypto-frontend" / "src",
    ROOT / "crypto-frontend" / "tests",
]

VERSIONED_API_PATTERN = re.compile(r"/api/v\d+/")


def test_api_md_covers_openapi_baseline_paths():
    api_doc = API_DOC.read_text(encoding="utf-8")
    missing = []

    for filename in BASELINE_FILES:
        baseline = json.loads((BASELINE_DIR / filename).read_text(encoding="utf-8"))
        for path in sorted(baseline.get("paths", {})):
            if path not in api_doc:
                missing.append(f"{filename}: {path}")

    assert not missing, "API.md is missing OpenAPI baseline paths:\n" + "\n".join(
        missing
    )


def test_release_gate_dq_incident_fields_are_documented_in_monitor_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-monitor-baseline.json").read_text(encoding="utf-8")
    )
    dq_quarantine_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get("DqQuarantineCheck", {})
        .get("properties", {})
    )

    assert "dqQuarantine" in api_doc
    assert "incidentStatus" in api_doc
    assert "incidentReason" in api_doc
    assert "incidentStatus" in dq_quarantine_properties
    assert "incidentReason" in dq_quarantine_properties


def test_paper_trading_kpi_semantic_modes_are_documented_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    cognition_kpi_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get("CognitionKpiResponse", {})
        .get("properties", {})
    )
    expected_modes = {
        "paperTradingOutcomeMode": "CUMULATIVE_SNAPSHOT",
        "paperTradingRiskMetricType": "SNAPSHOT_MAX_DRAWDOWN",
        "paperTradingFixedHorizonOutcomeMode": "FIXED_HORIZON",
        "paperTradingFixedHorizonRiskMetricType": "MAX_ADVERSE_EXCURSION",
    }

    for field, enum_value in expected_modes.items():
        assert field in api_doc
        assert enum_value in api_doc
        assert field in cognition_kpi_properties
        assert cognition_kpi_properties[field].get("enum") == [enum_value]


def test_paper_trading_simulated_outcome_provenance_is_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "paper_trading_signal" in api_doc
    assert "outcome_provenance" in api_doc
    assert "SYNTHETIC" in api_doc
    assert "不是实盘收益" in api_doc


def test_paper_trading_advisory_only_trace_field_is_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "paper_trading_signal" in api_doc
    assert "advisoryOnly" in api_doc
    assert "advisory_only" in api_doc
    assert "只读模拟" in api_doc


def test_paper_trading_data_freshness_trace_fields_are_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "paper_trading_signal" in api_doc
    assert "dataSource" in api_doc
    assert "dataFreshnessMs" in api_doc
    assert "data_source" in api_doc
    assert "data_freshness_ms" in api_doc
    assert "数据新鲜度" in api_doc


def test_paper_trading_last_bar_trace_field_is_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "paper_trading_signal" in api_doc
    assert "lastBarTimestamp" in api_doc
    assert "last_bar_ts_ms" in api_doc
    assert "触发 K 线" in api_doc


def test_alert_brief_evidence_provenance_contract_is_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "/topic/alert-brief" in api_doc
    assert "evidenceRefs" in api_doc
    assert "OBSERVED" in api_doc
    assert "DERIVED" in api_doc
    assert "SYNTHETIC" in api_doc
    assert "INVALID_PROVENANCE_NORMALIZED" in api_doc
    assert "originalProvenance" in api_doc


def test_websocket_topic_table_is_not_broken_by_alert_brief_notes():
    api_doc = API_DOC.read_text(encoding="utf-8")
    section = api_doc.split("- 核心订阅主题：", 1)[1].split("> 前端连接前", 1)[0]
    lines = section.splitlines()
    saw_table = False
    table_closed = False
    table_rows_after_notes = []

    for line in lines:
        if line.startswith("|"):
            saw_table = True
            if table_closed:
                table_rows_after_notes.append(line)
        elif saw_table and line.strip():
            table_closed = True

    assert not table_rows_after_notes


def test_alert_brief_provenance_warning_kpi_fields_are_documented_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    cognition_kpi_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get("CognitionKpiResponse", {})
        .get("properties", {})
    )
    expected_fields = {
        "alertBriefCount": "integer",
        "alertBriefProvenanceWarningCount": "integer",
        "alertBriefProvenanceWarningRate": "number",
    }

    assert "alert_brief_generated" in api_doc
    assert "hasProvenanceWarning" in api_doc
    assert "provenanceWarningCount" in api_doc
    for field, expected_type in expected_fields.items():
        assert field in api_doc
        assert field in cognition_kpi_properties
        assert cognition_kpi_properties[field].get("type") == expected_type


def test_fixed_horizon_trace_outcome_fields_are_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "outcomeHorizonMinutes" in api_doc
    assert "outcome_return_bps" in api_doc
    assert "outcome_aligned_return_bps" in api_doc
    assert "outcome_max_adverse_excursion_bps" in api_doc
    assert "FIXED_HORIZON" in api_doc
    assert "MAX_ADVERSE_EXCURSION" in api_doc
    assert "不代表当前模拟盘 KPI 已自动完成 fixed-horizon 计算" in api_doc


def test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    cognition_kpi_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get("CognitionKpiResponse", {})
        .get("properties", {})
    )
    expected_fields = {
        "paperTradingFixedHorizonOutcomeCount": "integer",
        "paperTradingFixedHorizonHitRate": "number",
        "paperTradingFixedHorizonAvgReturnBps": "number",
        "paperTradingFixedHorizonAvgAlignedReturnBps": "number",
        "paperTradingFixedHorizonAvgMaeBps": "number",
        "paperTradingFixedHorizonReadinessStatus": "string",
        "paperTradingFixedHorizonReadinessReason": "string",
    }

    assert "ads_paper_trading_fixed_horizon_outcome_1m" in api_doc
    assert "paperTradingFixedHorizonOutcomeCount" in api_doc
    assert "只读回放" in api_doc
    assert "只纳入 `REALTIME_KLINE` / `REALTIME`" in api_doc
    assert "不会纳入 `MANUAL_DEBUG` 或 `FUSED_TICKER`" in api_doc
    assert "评估完成时间使用 exit bar close 时间" in api_doc
    assert "不是查询时刻" in api_doc
    assert "BUY: `return_bps > 0` 为 `HIT`" in api_doc
    assert "SELL: `return_bps < 0` 为 `HIT`" in api_doc
    assert "HOLD: 仅 `return_bps = 0` 为 `HIT`" in api_doc
    assert "`paperTradingFixedHorizonHitRate` 以 `outcome_label='HIT'`" in api_doc
    assert "样本数为 0 时" in api_doc
    assert "这些 0 值只表示暂无完成回放样本" in api_doc
    assert "paperTradingFixedHorizonReadinessStatus" in api_doc
    assert "READY / NO_SAMPLE / UNAVAILABLE" in api_doc
    assert "读模型不可用" in api_doc
    for field, expected_type in expected_fields.items():
        assert field in api_doc
        assert field in cognition_kpi_properties
        assert cognition_kpi_properties[field].get("type") == expected_type
    assert cognition_kpi_properties["paperTradingFixedHorizonReadinessStatus"].get(
        "enum"
    ) == [
        "READY",
        "NO_SAMPLE",
        "UNAVAILABLE",
    ]


def test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    cognition_kpi_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get("CognitionKpiResponse", {})
        .get("properties", {})
    )
    expected_fields = {
        "decisionQualityFactCount": "integer",
        "decisionQualitySuggestionCount": "integer",
        "decisionQualityFeedbackLinkedCount": "integer",
        "decisionQualityOutcomeLinkedCount": "integer",
        "decisionQualityEvidenceLinkedCount": "integer",
        "decisionQualityFeedbackLinkedRate": "number",
        "decisionQualityOutcomeLinkedRate": "number",
        "decisionQualityEvidenceLinkedRate": "number",
        "decisionQualityModelSignalSuggestionCount": "integer",
        "decisionQualityModelSignalOutcomeLinkedCount": "integer",
        "decisionQualityModelSignalOutcomeLinkedRate": "number",
        "decisionQualityReadinessStatus": "string",
        "decisionQualityReadinessReason": "string",
        "decisionQualityMinSuggestionCount": "integer",
        "decisionQualityMaxSyntheticOutcomeRate": "number",
        "decisionQualitySyntheticOutcomeRate": "number",
        "decisionQualityOutcomeEvaluatedCount": "integer",
        "decisionQualityOutcomeEvaluationCoverageRate": "number",
        "decisionQualityOutcomeEvaluationInvalidCount": "integer",
        "decisionQualityOutcomeEvaluationInvalidRate": "number",
        "decisionQualityAvgOutcomeEvaluationLagMs": "number",
        "decisionQualityLatestOutcomeEvaluatedAtMs": "integer",
        "decisionQualityScopeSymbol": "string",
        "decisionQualityScopeOutcomeHorizonMinutes": "string",
        "decisionQualityScopeLookbackHours": "string",
        "decisionQualityScopeWindowAnchor": "string",
        "decisionQualitySourceBreakdown": "array",
        "decisionQualityHorizonBreakdown": "array",
        "paperTradingScopeFeedMode": "string",
    }

    assert "ads_decision_quality_fact" in api_doc
    assert "has_suggestion" in api_doc
    assert "has_feedback" in api_doc
    assert "has_outcome" in api_doc
    assert "has_evidence_interaction" in api_doc
    assert "decision_source=MODEL_SIGNAL" in api_doc
    assert "decisionQualityScopeSymbol" in api_doc
    assert "decisionQualityOutcomeHorizonMinutes" in api_doc
    assert "decisionQualityScopeOutcomeHorizonMinutes" in api_doc
    assert "decisionQualityLookbackHours" in api_doc
    assert "decisionQualityScopeLookbackHours" in api_doc
    assert "decisionQualityScopeWindowAnchor" in api_doc
    assert "DECISION_TRIGGER_TS_MS" in api_doc
    assert "decisionQualityWindowAnchor" in api_doc
    assert "OUTCOME_EVALUATED_AT_MS" in api_doc
    assert "decision_trigger_ts_ms" in api_doc
    assert "decisionQualityReadinessStatus" in api_doc
    assert "decisionQualityMinSuggestionCount" in api_doc
    assert "decisionQualitySyntheticOutcomeRate" in api_doc
    assert "decisionQualityOutcomeEvaluatedCount" in api_doc
    assert "decisionQualityOutcomeEvaluationCoverageRate" in api_doc
    assert "decisionQualityOutcomeEvaluationInvalidCount" in api_doc
    assert "decisionQualityOutcomeEvaluationInvalidRate" in api_doc
    assert "decisionQualityAvgOutcomeEvaluationLagMs" in api_doc
    assert "decisionQualityLatestOutcomeEvaluatedAtMs" in api_doc
    assert "outcome_evaluated_at_ms" in api_doc
    assert "INSUFFICIENT_SAMPLE" in api_doc
    assert "HIGH_SYNTHETIC" in api_doc
    assert "decisionQualitySourceBreakdown" in api_doc
    assert "decisionQualityHorizonBreakdown" in api_doc
    assert "ads_decision_quality_horizon_fact" in api_doc
    assert "Wilson 95%" in api_doc
    assert "avgBuyHoldNetReturnBps" in api_doc
    assert "excludedSyntheticCount" in api_doc
    assert "GROUP BY decision_source" in api_doc
    assert "alert_brief_generated" in api_doc
    assert "alert brief 事件会作为 `ALERT_WHY` 来源的 `SUGGESTION`" in api_doc
    assert "不代表 outcome 已经闭合" in api_doc
    assert "paper_trading_fixed_horizon_outcome" in api_doc
    assert (
        "ads_paper_trading_fixed_horizon_outcome_1m` 的 fixed-horizon outcome 会汇入 `ads_decision_quality_fact`"
        in api_doc
    )
    decision_source_values = [
        "AGENT_CHAT",
        "PAPER_TRADING",
        "ALERT_WHY",
        "MODEL_SIGNAL",
        "UNKNOWN",
    ]
    for decision_source in decision_source_values:
        assert decision_source in api_doc
    cognition_kpi_parameters = {
        parameter["name"]
        for parameter in baseline["paths"]["/api/cognition/kpi"]["get"]["parameters"]
    }
    assert "decisionQualityWindowAnchor" in cognition_kpi_parameters
    assert "paperTradingFeedMode" in cognition_kpi_parameters

    horizon_schema = baseline["components"]["schemas"]["DecisionQualityHorizonKpi"]
    horizon_properties = horizon_schema["properties"]
    expected_horizon_fields = {
        "decisionSource",
        "outcomeHorizonMinutes",
        "sampleCount",
        "hitCount",
        "hitRate",
        "hitRateCiLower",
        "hitRateCiUpper",
        "avgGrossAlignedReturnBps",
        "avgNetAlignedReturnBps",
        "avgBuyHoldNetReturnBps",
        "excessNetReturnVsBuyHoldBps",
        "netReturnStddevBps",
        "meanNetReturnCiLowerBps",
        "meanNetReturnCiUpperBps",
        "p10NetReturnBps",
        "p50NetReturnBps",
        "p90NetReturnBps",
        "avgMaeBps",
        "p95MaeBps",
        "excludedSyntheticCount",
        "previousSampleCount",
        "previousAvgNetAlignedReturnBps",
        "avgNetReturnDriftBps",
        "driftStatus",
        "driftReason",
        "statisticalStatus",
        "statisticalReason",
        "minSampleCount",
        "assumedRoundTripCostBps",
        "maxMeanReturnDriftBps",
    }
    assert expected_horizon_fields <= set(horizon_properties)
    assert horizon_properties["statisticalStatus"]["enum"] == [
        "READY",
        "INSUFFICIENT_SAMPLE",
        "NO_ELIGIBLE_OUTCOME",
    ]
    assert horizon_properties["driftStatus"]["enum"] == [
        "NOT_EVALUATED",
        "STABLE",
        "WARNING",
    ]
    paper_trading_feed_mode_values = ["REALTIME", "MANUAL_DEBUG"]
    paper_trading_feed_mode_schema = next(
        parameter["schema"]
        for parameter in baseline["paths"]["/api/cognition/kpi"]["get"]["parameters"]
        if parameter["name"] == "paperTradingFeedMode"
    )
    assert paper_trading_feed_mode_schema["enum"] == paper_trading_feed_mode_values
    window_anchor_schema = next(
        parameter["schema"]
        for parameter in baseline["paths"]["/api/cognition/kpi"]["get"]["parameters"]
        if parameter["name"] == "decisionQualityWindowAnchor"
    )
    assert window_anchor_schema["enum"] == [
        "DECISION_TRIGGER_TS_MS",
        "OUTCOME_EVALUATED_AT_MS",
    ]
    assert cognition_kpi_properties["paperTradingScopeFeedMode"]["enum"] == [
        "ALL",
        *paper_trading_feed_mode_values,
    ]
    scope_window_anchor_schema = cognition_kpi_properties[
        "decisionQualityScopeWindowAnchor"
    ]
    assert scope_window_anchor_schema["enum"] == [
        "DECISION_TRIGGER_TS_MS",
        "OUTCOME_EVALUATED_AT_MS",
    ]
    readiness_status_values = [
        "READY",
        "INSUFFICIENT_SAMPLE",
        "NO_OUTCOME",
        "HIGH_SYNTHETIC",
    ]
    assert (
        cognition_kpi_properties["decisionQualityReadinessStatus"]["enum"]
        == readiness_status_values
    )
    for field, expected_type in expected_fields.items():
        assert field in api_doc
        assert field in cognition_kpi_properties
        assert cognition_kpi_properties[field].get("type") == expected_type

    breakdown_schema_ref = (
        cognition_kpi_properties.get("decisionQualitySourceBreakdown", {})
        .get("items", {})
        .get("$ref", "")
    )
    breakdown_schema_name = breakdown_schema_ref.rsplit("/", 1)[-1]
    breakdown_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get(breakdown_schema_name, {})
        .get("properties", {})
    )
    for field, expected_type in {
        "decisionSource": "string",
        "suggestionCount": "integer",
        "feedbackLinkedCount": "integer",
        "outcomeLinkedCount": "integer",
        "evidenceLinkedCount": "integer",
        "feedbackLinkedRate": "number",
        "outcomeLinkedRate": "number",
        "evidenceLinkedRate": "number",
        "previousSuggestionCount": "integer",
        "previousOutcomeLinkedCount": "integer",
        "previousOutcomeLinkedRate": "number",
        "outcomeLinkedRateDelta": "number",
        "previousOutcomeHitRate": "number",
        "outcomeHitRateDelta": "number",
        "previousAvgOutcomeAlignedReturnBps": "number",
        "avgOutcomeAlignedReturnBpsDelta": "number",
        "previousAvgOutcomeMaeBps": "number",
        "avgOutcomeMaeBpsDelta": "number",
        "previousOutcomeReturnSampleCount": "integer",
        "previousOutcomeMaeSampleCount": "integer",
        "outcomeHitRate": "number",
        "avgOutcomeAlignedReturnBps": "number",
        "avgOutcomeMaeBps": "number",
        "outcomeReturnSampleCount": "integer",
        "outcomeMaeSampleCount": "integer",
        "p10OutcomeAlignedReturnBps": "number",
        "p50OutcomeAlignedReturnBps": "number",
        "p95OutcomeMaeBps": "number",
        "observedOutcomeCount": "integer",
        "derivedOutcomeCount": "integer",
        "syntheticOutcomeCount": "integer",
        "syntheticOutcomeRate": "number",
        "readinessStatus": "string",
        "readinessReason": "string",
        "minSuggestionCount": "integer",
        "maxSyntheticOutcomeRate": "number",
    }.items():
        assert field in breakdown_properties
        assert breakdown_properties[field].get("type") == expected_type
    assert breakdown_properties["decisionSource"]["enum"] == decision_source_values
    assert breakdown_properties["readinessStatus"]["enum"] == readiness_status_values

    assert "outcomeHitRate" in api_doc
    assert "previousSuggestionCount" in api_doc
    assert "previousOutcomeLinkedCount" in api_doc
    assert "previousOutcomeLinkedRate" in api_doc
    assert "outcomeLinkedRateDelta" in api_doc
    assert "previousOutcomeHitRate" in api_doc
    assert "outcomeHitRateDelta" in api_doc
    assert "previousAvgOutcomeAlignedReturnBps" in api_doc
    assert "avgOutcomeAlignedReturnBpsDelta" in api_doc
    assert "previousAvgOutcomeMaeBps" in api_doc
    assert "avgOutcomeMaeBpsDelta" in api_doc
    assert "previousOutcomeReturnSampleCount" in api_doc
    assert "previousOutcomeMaeSampleCount" in api_doc
    assert "avgOutcomeAlignedReturnBps" in api_doc
    assert "avgOutcomeMaeBps" in api_doc
    assert "outcomeReturnSampleCount" in api_doc
    assert "outcomeMaeSampleCount" in api_doc
    assert "p10OutcomeAlignedReturnBps" in api_doc
    assert "p50OutcomeAlignedReturnBps" in api_doc
    assert "p95OutcomeMaeBps" in api_doc
    assert "observedOutcomeCount" in api_doc
    assert "derivedOutcomeCount" in api_doc
    assert "syntheticOutcomeCount" in api_doc
    assert "syntheticOutcomeRate" in api_doc
    assert "readinessStatus" in api_doc
    assert "readinessReason" in api_doc
    assert "minSuggestionCount" in api_doc
    assert "maxSyntheticOutcomeRate" in api_doc
    assert "方向对齐收益" in api_doc
    assert "MAE" in api_doc
    assert "分位数" in api_doc
    assert "尾部风险" in api_doc
    assert "分布样本" in api_doc
    assert "上一等长窗口" in api_doc
    assert "变化量" in api_doc
    assert "上一窗口结果质量" in api_doc
    assert "SYNTHETIC 暴露率" in api_doc
    assert "来源级只读状态" in api_doc


def test_model_signal_outcome_is_documented_in_decision_quality_fact_scope():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "ads_model_signal_1m" in api_doc
    assert "ads_signal_outcome_eval_1m" in api_doc
    assert "MODEL_SIGNAL" in api_doc
    assert "model_signal_outcome" in api_doc
    assert "不写回 KPI 事件" in api_doc


def test_agent_chat_request_id_is_required_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    chat_request = baseline["components"]["schemas"]["ChatRequest"]

    assert "requestId" in chat_request.get("required", [])
    assert "`requestId` 必填" in api_doc


def test_paper_trading_traceability_fields_are_documented_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    cognition_kpi_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get("CognitionKpiResponse", {})
        .get("properties", {})
    )
    expected_fields = {
        "paperTradingTraceableCount": "integer",
        "paperTradingTraceableRate": "number",
    }

    assert "decisionTraceId" in api_doc
    assert "decisionTriggerTimestamp" in api_doc
    assert "lastBarTimestamp` 表示 K 线 open time" in api_doc
    assert "dws_kline_1m.open_time" in api_doc
    for field, expected_type in expected_fields.items():
        assert field in api_doc
        assert field in cognition_kpi_properties
        assert cognition_kpi_properties[field].get("type") == expected_type


def test_decision_quality_dimension_filters_are_documented_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    operation = baseline["paths"]["/api/cognition/kpi"]["get"]
    parameter_names = {
        parameter["name"] for parameter in operation.get("parameters", [])
    }
    response_properties = baseline["components"]["schemas"]["CognitionKpiResponse"][
        "properties"
    ]
    request_parameters = {
        "decisionQualitySignalSource",
        "decisionQualityStrategyType",
        "decisionQualityInterval",
        "decisionQualityAccountId",
    }
    response_fields = {
        "decisionQualityScopeSignalSource",
        "decisionQualityScopeStrategyType",
        "decisionQualityScopeInterval",
        "decisionQualityScopeAccountId",
    }

    assert request_parameters <= parameter_names
    assert response_fields <= response_properties.keys()
    for name in request_parameters | response_fields:
        assert name in api_doc
    assert "总体 fact、来源分层与 horizon 分布" in api_doc


def test_agent_chat_traceability_fields_are_documented_in_cognition_baseline():
    api_doc = API_DOC.read_text(encoding="utf-8")
    baseline = json.loads(
        (BASELINE_DIR / "openapi-cognition-baseline.json").read_text(encoding="utf-8")
    )
    cognition_kpi_properties = (
        baseline.get("components", {})
        .get("schemas", {})
        .get("CognitionKpiResponse", {})
        .get("properties", {})
    )
    expected_fields = {
        "agentTraceableCount": "integer",
        "agentTraceableRate": "number",
    }

    assert "agent_chat_response" in api_doc
    assert "decisionTraceId" in api_doc
    assert "decisionTriggerTimestamp" in api_doc
    for field, expected_type in expected_fields.items():
        assert field in api_doc
        assert field in cognition_kpi_properties
        assert cognition_kpi_properties[field].get("type") == expected_type


def test_alert_why_traceability_event_fields_are_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "alert_view" in api_doc
    assert "alert_action" in api_doc
    assert "alert_view_duration" in api_doc
    assert "evidence_drilldown" in api_doc
    assert "DRAWER_OPEN" in api_doc
    assert "decisionTraceId=alert:{alertId}" in api_doc
    assert "traceId` 保留 Why 分析 correlation id" in api_doc
    assert "decisionTriggerTimestamp" in api_doc
    assert "不进入人工采纳率" in api_doc


def test_kpi_event_extra_json_object_contract_is_documented():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "/api/cognition/kpi/event" in api_doc
    assert "extra` 必须是 JSON 对象字符串" in api_doc
    assert "缺失、空白、非法 JSON 或非对象 JSON" in api_doc
    assert "规范化为 `{}`" in api_doc
    assert "不会阻断用户主流程" in api_doc


def test_api_md_does_not_document_versioned_api_prefixes():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "/api/v1/" not in api_doc
    assert "/api/v2/" not in api_doc


def test_frontend_sources_and_tests_do_not_use_versioned_api_paths():
    offenders = []

    for root in FRONTEND_API_LITERAL_ROOTS:
        for path in sorted(root.rglob("*")):
            if path.is_dir() or path.suffix not in {".js", ".vue", ".ts"}:
                continue
            content = path.read_text(encoding="utf-8")
            if VERSIONED_API_PATTERN.search(content):
                offenders.append(str(path.relative_to(ROOT)))

    assert not offenders, (
        "Frontend files must use unversioned /api paths:\n" + "\n".join(offenders)
    )


def test_deployment_scripts_do_not_call_retired_versioned_api_paths():
    """运行演练必须调用当前真实路由，不能只约束应用源码和前端。"""
    offenders = []
    for path in sorted((ROOT / "deploy" / "scripts").glob("*")):
        if path.is_file() and "/api/v" in path.read_text(encoding="utf-8-sig"):
            offenders.append(path.name)

    assert not offenders, (
        "Deployment scripts must use unversioned /api paths:\n" + "\n".join(offenders)
    )
