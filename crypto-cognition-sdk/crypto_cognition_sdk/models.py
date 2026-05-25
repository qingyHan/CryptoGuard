"""SDK 公开 DTO

字段命名与 crypto-cognition-py / crypto-api-service 完全对齐（camelCase 入参 + snake_case 字段名，
依赖 pydantic alias_generator 自动转换）。
"""
from __future__ import annotations

from datetime import datetime
from typing import Any, Optional

from pydantic import BaseModel, ConfigDict
from pydantic.alias_generators import to_camel


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="ignore")


# ─────────────────────────────────────────────────────────────────
# Evidence Graph / Why-Engine
# ─────────────────────────────────────────────────────────────────


class EvidenceNode(_Base):
    node_id: str
    node_type: str
    payload: str
    relevance_score: float = 0.0
    created_at: Optional[datetime] = None
    graph_id: Optional[str] = None


class Driver(_Base):
    claim: str
    evidence_ids: list[str] = []
    confidence: float = 0.0


class CounterEvidence(_Base):
    claim: str
    evidence_ids: list[str] = []


class Analogy(_Base):
    case_id: str
    post_outcome_pct: float = 0.0
    similarity: float = 0.0


class WhyResponse(_Base):
    summary: str
    drivers: list[Driver] = []
    counter_evidence: list[CounterEvidence] = []
    analogies: list[Analogy] = []
    nodes: list[EvidenceNode] = []
    model: Optional[str] = None
    tokens_in: int = 0
    tokens_out: int = 0
    latency_ms: int = 0
    correlation_id: Optional[str] = None


# ─────────────────────────────────────────────────────────────────
# Agent (ReAct + Multi-Agent)
# ─────────────────────────────────────────────────────────────────


class AgentStep(_Base):
    step_index: int = 0
    intent: Optional[str] = None
    tool_name: Optional[str] = None
    tool_input: Optional[dict[str, Any]] = None
    observation: Optional[str] = None


class AgentMessage(_Base):
    message_id: str
    session_id: str
    sender: str            # "user" | "agent" | "system"
    content: str
    view_spec: Optional[str] = None
    steps: list[AgentStep] = []
    created_at: Optional[datetime] = None


class FederatedAgentResponse(_Base):
    symbol: str
    market_trend: str
    confidence: float = 0.0
    current_exposure: float = 0.0
    value_at_risk_5pct: float = 0.0
    max_historical_drawdown: float = 0.0
    risk_verdict: str = ""
    action_type: str = ""
    signature: str = ""
    timestamp: int = 0
    consolidated_analysis_markdown: str = ""


# ─────────────────────────────────────────────────────────────────
# Case Library
# ─────────────────────────────────────────────────────────────────


class CaseRecord(_Base):
    case_id: str
    symbol: str
    event_type: Optional[str] = None
    message: Optional[str] = None
    trigger_time: Optional[datetime] = None
    feature_vector: Optional[list[float]] = None
    post_return_30m: Optional[float] = None
    post_return_2h: Optional[float] = None
    max_drawdown_30m: Optional[float] = None
    max_drawdown_2h: Optional[float] = None
    status: Optional[str] = None
    similarity: Optional[float] = 0.0
