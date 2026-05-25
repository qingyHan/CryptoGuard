from pydantic import BaseModel, Field, ConfigDict
from pydantic.alias_generators import to_camel, to_snake
from typing import List, Optional
from datetime import datetime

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
    nodes: List[EvidenceNodeSchema]
    edges: List[EvidenceEdgeSchema]
    created_at: datetime

# Why-Engine Schemas
class WhyRequest(BaseSchema):
    trigger: MarketEventSchema
    ranked_nodes: List[EvidenceNodeSchema]
    correlation_id: Optional[str] = None

class DriverSchema(BaseSchema):
    claim: str
    evidence_ids: List[str]
    confidence: float

class CounterEvidenceSchema(BaseSchema):
    claim: str
    evidence_ids: List[str]

class AnalogySchema(BaseSchema):
    case_id: str
    post_outcome_pct: float
    similarity: float

class WhyResponse(BaseSchema):
    summary: str
    drivers: List[DriverSchema]
    counter_evidence: List[CounterEvidenceSchema]
    analogies: List[AnalogySchema]
    nodes: Optional[List[EvidenceNodeSchema]] = None
    model: Optional[str] = None
    tokens_in: Optional[int] = 0
    tokens_out: Optional[int] = 0
    latency_ms: Optional[int] = 0
    correlation_id: Optional[str] = None

class CaseRecordSchema(BaseSchema):
    case_id: str
    symbol: str
    trigger_time: Optional[datetime] = None
    event_type: Optional[str] = None
    message: Optional[str] = None
    feature_vector: Optional[List[float]] = None
    post_return_30m: Optional[float] = None
    post_return_2h: Optional[float] = None
    max_drawdown_30m: Optional[float] = None
    max_drawdown_2h: Optional[float] = None
    status: Optional[str] = None
    error_message: Optional[str] = None
    created_at: Optional[datetime] = None
    updated_at: Optional[datetime] = None
    similarity: Optional[float] = 0.0

# Multi-Agent Schemas
class FederatedAgentRequest(BaseSchema):
    user_id: int
    symbol: str
    query: str
    position_size: float
    similar_cases: Optional[List[CaseRecordSchema]] = None

class FederatedAgentResponse(BaseSchema):
    symbol: str
    market_trend: str
    confidence: float
    current_exposure: float
    value_at_risk_5pct: float
    max_historical_drawdown: float
    risk_verdict: str
    action_type: str
    signature: str
    timestamp: int
    consolidated_analysis_markdown: str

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
    analyses: List[WhyResponse]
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
    cache_key: Optional[str] = None
    fallback_strategy: Optional[str] = None
    correlation_id: Optional[str] = None

class LlmResponseSchema(BaseSchema):
    content: str
    model: str
    tokens_in: int
    tokens_out: int
    latency_ms: int
    correlation_id: Optional[str] = None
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
    reason_codes: Optional[List[str]] = None
    reason_details: Optional[List[str]] = None

class DqDiagnoseResponse(BaseSchema):
    cause: str
    confidence: float
    suggested_action: str
    reason: str
