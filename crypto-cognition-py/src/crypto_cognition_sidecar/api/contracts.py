import json
from datetime import UTC, datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from pydantic.alias_generators import to_camel


class BaseSchema(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, from_attributes=True)


def normalize_utc(value: datetime) -> datetime:
    """所有跨服务事实时间必须携带时区，并在边界统一为 UTC。"""
    if value.tzinfo is None or value.utcoffset() is None:
        raise ValueError("timestamp must include timezone")
    return value.astimezone(UTC)


class MarketEventSchema(BaseSchema):
    event_id: str = Field(min_length=1, max_length=128)
    event_type: str = Field(min_length=1, max_length=64)
    symbol: str = Field(min_length=1, max_length=64)
    trigger_time: datetime
    message: str = Field(max_length=8_000)
    payload_json: str = Field(max_length=16_000)
    provenance: Literal["OBSERVED", "DERIVED", "SYNTHETIC", "UNKNOWN"] = "UNKNOWN"

    @field_validator("trigger_time")
    @classmethod
    def require_aware_trigger_time(cls, value: datetime) -> datetime:
        return normalize_utc(value)


class EvidenceNodeSchema(BaseSchema):
    graph_id: str = Field(min_length=1, max_length=128)
    node_id: str = Field(min_length=1, max_length=128)
    node_type: str = Field(min_length=1, max_length=64)
    payload: str = Field(max_length=16_000)
    relevance_score: float = Field(ge=0.0, le=1.0)
    # 缺少来源不能被当作观测事实；UNKNOWN 只允许进入降级叙事，不得提高证据可信度。
    provenance: Literal["OBSERVED", "DERIVED", "SYNTHETIC", "UNKNOWN"] = "UNKNOWN"
    created_at: datetime

    @field_validator("created_at")
    @classmethod
    def require_aware_created_at(cls, value: datetime) -> datetime:
        return normalize_utc(value)


# Why-Engine 契约
class WhyRequest(BaseSchema):
    trigger: MarketEventSchema
    ranked_nodes: list[EvidenceNodeSchema] = Field(max_length=100)
    correlation_id: str | None = Field(default=None, max_length=128)
    # 查询完成不代表证据有效；旧请求未提供时保持未知，不补全为成功。
    collection_status: dict[
        Literal[
            "KLINE_SNAPSHOT",
            "ORDERBOOK_SNAPSHOT",
            "TRADE_BURST",
            "ON_CHAIN_EVENT",
            "FEATURE",
            "CASE_HISTORY",
            "MODEL_PREDICTION",
            "PRICE_ANOMALY",
        ],
        Literal["RETURNED", "EMPTY", "UNAVAILABLE", "TIMEOUT", "BUSY"],
    ] = Field(default_factory=dict)


class DriverSchema(BaseSchema):
    claim: str = Field(min_length=1, max_length=4_000)
    evidence_ids: list[str] = Field(min_length=1, max_length=32)
    confidence: float = Field(ge=0.0, le=1.0)


class CounterEvidenceSchema(BaseSchema):
    claim: str = Field(min_length=1, max_length=4_000)
    evidence_ids: list[str] = Field(min_length=1, max_length=32)


class AnalogySchema(BaseSchema):
    case_id: str = Field(min_length=1, max_length=128)
    post_outcome_pct: float | None = Field(default=None, ge=-1.0, le=1.0, allow_inf_nan=False)
    outcome_status: Literal["MATURED", "WAITING_DATA", "UNAVAILABLE"] = "MATURED"
    similarity: float = Field(ge=0.0, le=1.0, allow_inf_nan=False)

    @model_validator(mode="after")
    def validate_outcome(self) -> "AnalogySchema":
        if self.outcome_status == "MATURED" and self.post_outcome_pct is None:
            raise ValueError("matured analogy must include post_outcome_pct")
        if self.outcome_status != "MATURED" and self.post_outcome_pct is not None:
            raise ValueError("unmatured analogy must not include post_outcome_pct")
        return self


class WhyResponse(BaseSchema):
    summary: str
    drivers: list[DriverSchema]
    counter_evidence: list[CounterEvidenceSchema]
    analogies: list[AnalogySchema]
    nodes: list[EvidenceNodeSchema] | None = None
    # 运行路径是服务端审计结果，不接受模型自行声明；Why-Engine 在返回前覆盖它。
    execution_path: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"] | None = None
    degraded_reason: str | None = Field(default=None, max_length=256)
    model: str | None = None
    tokens_in: int | None = 0
    tokens_out: int | None = 0
    latency_ms: int | None = 0
    correlation_id: str | None = None


# CEP 编译契约
class CepCompileRequest(BaseSchema):
    natural_language: str = Field(min_length=1, max_length=4_000)
    default_symbol: str | None = Field(default=None, min_length=1, max_length=64)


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
    execution_path: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"]


# 叙事报告聚合契约
class ReportAggregateRequest(BaseSchema):
    contract_version: Literal["narrative-report-v2"]
    report_type: Literal["DAILY", "WEEKLY"]
    analyses: list[WhyResponse] = Field(min_length=1, max_length=200)
    severity_distribution_json: str = Field(max_length=8_000)
    window_start: datetime
    window_end: datetime
    truncated: bool

    @field_validator("window_start", "window_end")
    @classmethod
    def require_aware_window(cls, value: datetime) -> datetime:
        return normalize_utc(value)

    @model_validator(mode="after")
    def require_ordered_window(self) -> "ReportAggregateRequest":
        if self.window_start >= self.window_end:
            raise ValueError("report window must be ordered")
        return self


class ReportAggregateResponse(BaseSchema):
    contract_version: Literal["narrative-report-v2"]
    markdown_content: str = Field(min_length=1)
    executive_summary: str = Field(min_length=1)
    aggregation_mode: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"]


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
    avg_dq_score: float = Field(ge=0.0, le=1.0, allow_inf_nan=False)
    reason_codes: list[str] | None = Field(default=None, max_length=100)
    reason_details: list[str] | None = Field(default=None, max_length=100)

    @model_validator(mode="after")
    def validate_event_time_and_counts(self) -> "DqDiagnoseRequest":
        # 统一使用 epoch 毫秒；小于 1e11 的秒级或测试占位值一律拒绝。
        if self.event_time < 100_000_000_000:
            raise ValueError("event_time must be epoch milliseconds")
        classified = sum(
            (
                self.clock_skew_count,
                self.latency_spike_count,
                self.seq_gap_count,
                self.low_dq_score_count,
                self.invalid_payload_count,
                self.unknown_reason_count,
            )
        )
        if classified > self.total_count:
            raise ValueError("diagnostic reason counts exceed total_count")
        return self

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


DqCause = Literal[
    "clock_skew",
    "latency_spike",
    "seq_gap",
    "low_dq_score",
    "invalid_payload",
    "unknown",
]
DqAction = Literal["quarantine", "throttle", "warn", "ignore"]


class DqDiagnoseResponse(BaseSchema):
    cause: DqCause
    confidence: float = Field(ge=0.0, le=1.0)
    suggested_action: DqAction
    reason: str = Field(min_length=1, max_length=1000)
    execution_path: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"] = "SIDECAR"
    degraded_reason: str | None = Field(default=None, max_length=256)


# 运行故障诊断契约
class OpsDiagnoseRequest(BaseSchema):
    service_name: str = Field(min_length=1, max_length=120)
    error_message: str = Field(default="", max_length=2000)
    stack_trace: str = Field(default="", max_length=12000)
    cpu_usage: float | None = Field(default=None, ge=0.0, le=100.0, allow_inf_nan=False)
    physical_memory_usage: float | None = Field(default=None, ge=0.0, le=100.0, allow_inf_nan=False)
    jvm_heap_usage: float | None = Field(default=None, ge=0.0, le=100.0, allow_inf_nan=False)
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
    execution_path: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"] = "SIDECAR"
    degraded_reason: str | None = Field(default=None, max_length=256)
