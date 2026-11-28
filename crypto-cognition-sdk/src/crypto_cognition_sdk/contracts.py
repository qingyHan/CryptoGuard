"""公开 Java Cognition API 的类型化数据契约。"""

from __future__ import annotations

from datetime import datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator
from pydantic.alias_generators import to_camel


class ApiModel(BaseModel):
    """兼容 Java camelCase 与领域模型 snake_case 字段。"""

    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        extra="ignore",
    )


class EvidenceNode(ApiModel):
    node_id: str
    node_type: str
    payload: str
    relevance_score: float = 0.0
    created_at: datetime | None = None
    graph_id: str | None = None


class Driver(ApiModel):
    claim: str
    evidence_ids: list[str] = Field(default_factory=list)
    confidence: float = 0.0


class CounterEvidence(ApiModel):
    claim: str
    evidence_ids: list[str] = Field(default_factory=list)


class Analogy(ApiModel):
    case_id: str
    # 缺少后市数据不是 0 收益；保留 None 并显式暴露成熟状态。
    post_outcome_pct: float | None = Field(default=None, ge=-1.0, le=1.0, allow_inf_nan=False)
    outcome_status: Literal["MATURED", "WAITING_DATA", "UNAVAILABLE"] = "MATURED"
    similarity: float = Field(default=0.0, ge=0.0, le=1.0, allow_inf_nan=False)

    @model_validator(mode="after")
    def validate_outcome(self) -> Analogy:
        if self.outcome_status == "MATURED" and self.post_outcome_pct is None:
            raise ValueError("matured analogy must include post_outcome_pct")
        if self.outcome_status != "MATURED" and self.post_outcome_pct is not None:
            raise ValueError("unmatured analogy must not include post_outcome_pct")
        return self


class WhyResponse(ApiModel):
    summary: str
    drivers: list[Driver] = Field(default_factory=list)
    counter_evidence: list[CounterEvidence] = Field(default_factory=list)
    analogies: list[Analogy] = Field(default_factory=list)
    nodes: list[EvidenceNode] = Field(default_factory=list)
    model: str | None = None
    execution_path: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"] | None = None
    degraded_reason: str | None = Field(default=None, max_length=256)
    tokens_in: int | None = 0
    tokens_out: int | None = 0
    latency_ms: int | None = 0
    correlation_id: str | None = None


class AgentStep(ApiModel):
    step_index: int
    thought: str | None = None
    action_name: str | None = None
    action_input: dict[str, Any] | None = None
    observation: Any | None = None
    is_final: bool = False
    latency_ms: int = 0


class AgentResponse(ApiModel):
    session_id: str
    mode: Literal["agent", "facts_only"] = "agent"
    answer: str
    steps: list[AgentStep] = Field(default_factory=list)
    total_tokens: int = 0
    tokens_in: int = 0
    tokens_out: int = 0
    total_latency_ms: int = 0
    correlation_id: str
    is_template_fallback: bool = False
    fallback_reason: str | None = None
    grounded: bool = False
    evidence_count: int = 0
    data_missing_reason: str | None = None
    truncated: bool = False
    view_spec: dict[str, Any] | None = None


class ChatSession(ApiModel):
    session_id: str
    user_id: int | None = None
    symbol: str | None = None
    title: str | None = None
    created_at: datetime | None = None
    updated_at: datetime | None = None
    message_count: int = 0


class StoredChatMessage(ApiModel):
    message_id: str
    session_id: str
    role: str
    content: str
    steps: list[AgentStep] = Field(default_factory=list)
    view_spec: dict[str, Any] | None = None
    grounded: bool | None = None
    evidence_count: int | None = None
    data_missing_reason: str | None = None
    created_at: datetime | None = None


class DataQualityDiagnosis(ApiModel):
    cause: Literal[
        "clock_skew", "latency_spike", "seq_gap", "low_dq_score", "invalid_payload", "unknown"
    ]
    confidence: float = Field(ge=0.0, le=1.0)
    suggested_action: Literal["quarantine", "throttle", "warn", "ignore"]
    reason: str
    execution_path: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"] | None = None
    degraded_reason: str | None = None


class OperationsDiagnosis(ApiModel):
    cause: str
    confidence: float = Field(ge=0.0, le=1.0)
    suggested_action: str
    remediation_steps: list[str] = Field(default_factory=list)
    execution_path: Literal["SIDECAR", "DETERMINISTIC_FALLBACK"] | None = None
    degraded_reason: str | None = None
