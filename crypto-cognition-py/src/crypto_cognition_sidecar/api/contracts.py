from datetime import datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel


class BaseSchema(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, from_attributes=True)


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


# Why-Engine 契约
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


# CEP 编译契约
class CepCompileRequest(BaseSchema):
    natural_language: str
    default_symbol: str


class CepCompileResponse(BaseSchema):
    compiled_rule_json: str


# 月度复盘契约
class MonthlyReviewRequest(BaseSchema):
    user_id: int
    year: int
    month: int
    feedback_metric_status: str
    feedback_sample_count: int
    recommendation_acceptance_rate: float
    decision_history_json: str


class MonthlyReviewResponse(BaseSchema):
    report_markdown: str


# 叙事报告聚合契约
class ReportAggregateRequest(BaseSchema):
    report_type: str
    analyses: list[WhyResponse]
    severity_distribution_json: str


class ReportAggregateResponse(BaseSchema):
    markdown_content: str
    executive_summary: str


# 数据质量诊断契约
class DqDiagnoseRequest(BaseSchema):
    symbol: str
    source: str
    event_time: int
    total_count: int
    clock_skew_count: int
    latency_spike_count: int
    seq_gap_count: int
    low_dq_score_count: int = 0
    invalid_payload_count: int = 0
    unknown_reason_count: int = 0
    avg_dq_score: float
    reason_codes: list[str] | None = None
    reason_details: list[str] | None = None


class DqDiagnoseResponse(BaseSchema):
    cause: Literal[
        "clock_skew",
        "latency_spike",
        "seq_gap",
        "low_dq_score",
        "invalid_payload",
        "unknown",
    ]
    confidence: float = Field(ge=0.0, le=1.0)
    suggested_action: Literal["quarantine", "throttle", "warn", "ignore"]
    reason: str = Field(min_length=1, max_length=1000)


# 运行故障诊断契约
class OpsDiagnoseRequest(BaseSchema):
    service_name: str = Field(min_length=1, max_length=120)
    error_message: str = Field(default="", max_length=2000)
    stack_trace: str = Field(default="", max_length=12000)
    cpu_usage: float = Field(ge=0.0, le=100.0)
    physical_memory_usage: float = Field(ge=0.0, le=100.0)
    jvm_heap_usage: float = Field(ge=0.0, le=100.0)
    runtime_evidence: dict[str, Any] = Field(default_factory=dict)


class OpsDiagnoseResponse(BaseSchema):
    cause: str = Field(min_length=1, max_length=2000)
    confidence: float = Field(ge=0.0, le=1.0)
    suggested_action: str = Field(min_length=1, max_length=120)
    remediation_steps: list[str] = Field(default_factory=list, max_length=12)
