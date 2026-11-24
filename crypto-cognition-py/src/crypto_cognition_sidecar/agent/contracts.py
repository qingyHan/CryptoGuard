"""Agent 数据契约"""

from __future__ import annotations

import uuid
from datetime import UTC, datetime
from enum import StrEnum
from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel


class _BaseSchema(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        from_attributes=True,
    )


def _utc_now_naive() -> datetime:
    return datetime.now(UTC).replace(tzinfo=None)


class AgentPrincipalScope(StrEnum):
    CHAT = "agent.chat"
    SESSIONS = "agent.sessions"


class ChatRole(StrEnum):
    USER = "user"
    ASSISTANT = "assistant"
    SYSTEM = "system"
    TOOL = "tool"


class ChatMessage(_BaseSchema):
    message_id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    role: ChatRole
    content: str
    created_at: datetime = Field(default_factory=_utc_now_naive)
    correlation_id: str | None = None
    extras: dict[str, Any] = Field(default_factory=dict)


class ChatSession(_BaseSchema):
    session_id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    user_id: int | None = None
    symbol: str | None = None
    title: str | None = None
    created_at: datetime = Field(default_factory=_utc_now_naive)
    updated_at: datetime = Field(default_factory=_utc_now_naive)
    message_count: int = 0


class ChatStep(_BaseSchema):
    """受限调查工作流的一步（工具调用、观察或最终草案）。"""

    step_index: int
    thought: str | None = None
    action_name: str | None = None
    action_input: dict[str, Any] | None = None
    observation: Any | None = None
    is_final: bool = False
    latency_ms: int = 0


_CONTEXT_ID = r"^[A-Za-z0-9][A-Za-z0-9._:-]*$"


class ChatContext(_BaseSchema):
    """FR-02：本轮问题所针对的对象（从哪类页面发起、哪条预警、哪些证据节点），作为上下文交给调查。"""

    kind: (
        Literal["GENERAL", "ALERT", "MARKET", "ARBITRAGE", "DATA_QUALITY", "OPERATIONS", "ANALYSIS"]
        | None
    ) = None
    alert_id: str | None = Field(default=None, max_length=64, pattern=_CONTEXT_ID)
    evidence_node_ids: list[Annotated[str, Field(max_length=128, pattern=_CONTEXT_ID)]] = Field(
        default_factory=list, max_length=20
    )

    def describe(self) -> str:
        """给模型看的一段上下文：只列给了的项。"""
        parts = []
        if self.kind is not None:
            parts.append(f"context: {self.kind}")
        if self.alert_id is not None:
            parts.append(f"alert: {self.alert_id}")
        if self.evidence_node_ids:
            parts.append("evidence: " + ", ".join(self.evidence_node_ids))
        return "; ".join(parts)


class AgentResponse(_BaseSchema):
    """Agent 完整工作流输出。"""

    session_id: str
    mode: str = Field(default="agent", pattern=r"^(agent|facts_only)$")
    answer: str
    steps: list[ChatStep] = Field(default_factory=list)
    # 分别记录 prompt/completion 用量；total_tokens 保留为兼容聚合字段。
    tokens_in: int = Field(default=0, ge=0)
    tokens_out: int = Field(default=0, ge=0)
    total_tokens: int = 0
    total_latency_ms: int = 0
    correlation_id: str
    is_template_fallback: bool = False
    fallback_reason: str | None = None
    grounded: bool = False
    evidence_count: int = 0
    data_missing_reason: str | None = None
    truncated: bool = False
    # 由 orchestrator 从项目证据（query_kline 等）合成的动态视图规格，
    # 前端 DynamicViewRenderer 直接据此渲染图表（{type,title,data}）。无可视化证据时为 None。
    view_spec: dict[str, Any] | None = None
