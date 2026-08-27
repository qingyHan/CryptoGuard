import json
from datetime import datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator
from pydantic.alias_generators import to_camel


class BaseSchema(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, from_attributes=True)


class MarketEventSchema(BaseSchema):
    event_id: str = Field(min_length=1, max_length=128)
    event_type: str = Field(min_length=1, max_length=64)
    symbol: str = Field(min_length=1, max_length=64)
    trigger_time: datetime
    message: str = Field(max_length=8_000)
    payload_json: str = Field(max_length=16_000)


class EvidenceNodeSchema(BaseSchema):
    graph_id: str = Field(min_length=1, max_length=128)
    node_id: str = Field(min_length=1, max_length=128)
    node_type: str = Field(min_length=1, max_length=64)
    payload: str = Field(max_length=16_000)
    relevance_score: float = Field(ge=0.0, le=1.0)
    created_at: datetime


# Why-Engine 契约
class WhyRequest(BaseSchema):
    trigger: MarketEventSchema
    ranked_nodes: list[EvidenceNodeSchema] = Field(max_length=100)
    correlation_id: str | None = Field(default=None, max_length=128)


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
    natural_language: str = Field(min_length=1, max_length=4_000)
    default_symbol: str = Field(min_length=1, max_length=64)


class CepCompileResponse(BaseSchema):
    compiled_rule_json: str


# 月度复盘契约
class MonthlyReviewRequest(BaseSchema):
    user_id: int
    year: int = Field(ge=2000, le=2200)
    month: int = Field(ge=1, le=12)
    feedback_metric_status: str = Field(min_length=1, max_length=32)
    feedback_sample_count: int = Field(ge=0)
    recommendation_acceptance_rate: float = Field(ge=0.0, le=1.0)
    decision_history_json: str = Field(max_length=16_000)


class MonthlyReviewResponse(BaseSchema):
    report_markdown: str


# 叙事报告聚合契约
class ReportAggregateRequest(BaseSchema):
    report_type: str = Field(min_length=1, max_length=64)
    analyses: list[WhyResponse] = Field(max_length=100)
    severity_distribution_json: str = Field(max_length=8_000)


class ReportAggregateResponse(BaseSchema):
    markdown_content: str
    executive_summary: str


# 数据质量诊断契约
class DqDiagnoseRequest(BaseSchema):
    symbol: str = Field(min_length=1, max_length=64)
    source: str = Field(min_length=1, max_length=64)
    event_time: int
    total_count: int = Field(ge=0)
    clock_skew_count: int = Field(ge=0)
    latency_spike_count: int = Field(ge=0)
    seq_gap_count: int = Field(ge=0)
    low_dq_score_count: int = Field(default=0, ge=0)
    invalid_payload_count: int = Field(default=0, ge=0)
    unknown_reason_count: int = Field(default=0, ge=0)
    avg_dq_score: float = Field(ge=0.0, le=1.0)
    reason_codes: list[str] | None = Field(default=None, max_length=100)
    reason_details: list[str] | None = Field(default=None, max_length=100)

    @field_validator("reason_codes")
    @classmethod
    def validate_reason_codes(cls, values: list[str] | None) -> list[str] | None:
        if values is not None and any(len(value) > 128 for value in values):
            raise ValueError("reason_codes item exceeds maximum length")
        return values

    @field_validator("reason_details")
    @classmethod
    def validate_reason_details(cls, values: list[str] | None) -> list[str] | None:
        if values is not None and any(len(value) > 512 for value in values):
            raise ValueError("reason_details item exceeds maximum length")
        return values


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
    runtime_evidence: dict[str, Any] = Field(default_factory=dict, max_length=100)

    @field_validator("runtime_evidence")
    @classmethod
    def validate_runtime_evidence_size(cls, value: dict[str, Any]) -> dict[str, Any]:
        if len(json.dumps(value, ensure_ascii=False, default=str)) > 16_000:
            raise ValueError("runtime_evidence exceeds maximum serialized length")
        return value


class OpsDiagnoseResponse(BaseSchema):
    cause: str = Field(min_length=1, max_length=2000)
    confidence: float = Field(ge=0.0, le=1.0)
    suggested_action: str = Field(min_length=1, max_length=120)
    remediation_steps: list[str] = Field(default_factory=list, max_length=12)
