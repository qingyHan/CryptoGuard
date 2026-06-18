from datetime import datetime

from pydantic import BaseModel, ConfigDict
from pydantic.alias_generators import to_camel


class BaseSchema(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        from_attributes=True
    )

class MarketEventSchema(BaseSchema):
    event_id: str
    event_type: str
    symbol: str
    trigger_time: datetime
    message: str
    payload_json: str

class EvidenceNodeSchema(BaseSchema):
    graph_id: str
    node_id: str
    node_type: str
    payload: str
    relevance_score: float
    created_at: datetime

class EvidenceEdgeSchema(BaseSchema):
    graph_id: str
    src_node_id: str
    dst_node_id: str
    edge_type: str
    weight: float
    created_at: datetime

class EvidenceGraphSchema(BaseSchema):
    graph_id: str
    trigger_id: str
    trigger_type: str
    symbol: str
    nodes: list[EvidenceNodeSchema]
    edges: list[EvidenceEdgeSchema]
    created_at: datetime

# Why-Engine Schemas
class WhyRequest(BaseSchema):
    trigger: MarketEventSchema
    ranked_nodes: list[EvidenceNodeSchema]
    correlation_id: str | None = None

class DriverSchema(BaseSchema):
    claim: str
    evidence_ids: list[str]
    confidence: float

class CounterEvidenceSchema(BaseSchema):
    claim: str
    evidence_ids: list[str]

class AnalogySchema(BaseSchema):
    case_id: str
    post_outcome_pct: float
    similarity: float

class WhyResponse(BaseSchema):
    summary: str
    drivers: list[DriverSchema]
    counter_evidence: list[CounterEvidenceSchema]
    analogies: list[AnalogySchema]
    nodes: list[EvidenceNodeSchema] | None = None
    model: str | None = None
    tokens_in: int | None = 0
    tokens_out: int | None = 0
    latency_ms: int | None = 0
    correlation_id: str | None = None

class CaseRecordSchema(BaseSchema):
    case_id: str
    symbol: str
    trigger_time: datetime | None = None
    event_type: str | None = None
    message: str | None = None
    feature_vector: list[float] | None = None
    post_return_30m: float | None = None
    post_return_2h: float | None = None
    max_drawdown_30m: float | None = None
    max_drawdown_2h: float | None = None
    status: str | None = None
    error_message: str | None = None
    created_at: datetime | None = None
    updated_at: datetime | None = None
    similarity: float | None = 0.0

# CEP Compiler Schemas
class CepCompileRequest(BaseSchema):
    natural_language: str
    default_symbol: str

class CepCompileResponse(BaseSchema):
    compiled_rule_json: str

# Monthly Review Schemas
class MonthlyReviewRequest(BaseSchema):
    user_id: int
    year: int
    month: int
    verdict_win_rate: float
    decision_history_json: str

class MonthlyReviewResponse(BaseSchema):
    report_markdown: str

# Ops Diagnose Schemas
class OpsDiagnoseRequest(BaseSchema):
    jvm_metrics_json: str
    git_log_json: str

class OpsDiagnoseResponse(BaseSchema):
    diagnosis_markdown: str

# Report Aggregation Schemas
class ReportAggregateRequest(BaseSchema):
    report_type: str
    analyses: list[WhyResponse]
    severity_distribution_json: str

class ReportAggregateResponse(BaseSchema):
    markdown_content: str
    executive_summary: str

# General LLM Schemas
class LlmRequestSchema(BaseSchema):
    purpose: str
    system_prompt: str
    user_message: str
    budget_tokens: int
    temperature: float
    cache_key: str | None = None
    fallback_strategy: str | None = None
    correlation_id: str | None = None

class LlmResponseSchema(BaseSchema):
    content: str
    model: str
    tokens_in: int
    tokens_out: int
    latency_ms: int
    correlation_id: str | None = None
    from_cache: bool = False
    fallback_used: bool = False

# DQ Diagnose Schemas
class DqDiagnoseRequest(BaseSchema):
    symbol: str
    source: str
    event_time: int
    total_count: int
    clock_skew_count: int
    latency_spike_count: int
    seq_gap_count: int
    avg_dq_score: float
    reason_codes: list[str] | None = None
    reason_details: list[str] | None = None

class DqDiagnoseResponse(BaseSchema):
    cause: str
    confidence: float
    suggested_action: str
    reason: str
