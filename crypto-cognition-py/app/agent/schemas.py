"""Agent 数据契约"""
from __future__ import annotations

import time
import uuid
from datetime import datetime
from enum import Enum
from typing import Any, Optional

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel


class _BaseSchema(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        from_attributes=True,
    )


class ChatRole(str, Enum):
    USER = "user"
    ASSISTANT = "assistant"
    SYSTEM = "system"
    TOOL = "tool"


class ChatMessage(_BaseSchema):
    message_id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    role: ChatRole
    content: str
    created_at: datetime = Field(default_factory=datetime.utcnow)
    correlation_id: Optional[str] = None
    extras: dict[str, Any] = Field(default_factory=dict)


class ChatSession(_BaseSchema):
    session_id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    user_id: Optional[int] = None
    symbol: Optional[str] = None
    title: Optional[str] = None
    created_at: datetime = Field(default_factory=datetime.utcnow)
    updated_at: datetime = Field(default_factory=datetime.utcnow)
    message_count: int = 0


class ChatStep(_BaseSchema):
    """ReAct 单步推理结果（Thought / Action / Observation / Answer）"""

    step_index: int
    thought: Optional[str] = None
    action_name: Optional[str] = None
    action_input: Optional[dict[str, Any]] = None
    observation: Optional[Any] = None
    is_final: bool = False
    latency_ms: int = 0


class AgentResponse(_BaseSchema):
    """Agent 完整推理输出"""

    session_id: str
    answer: str
    steps: list[ChatStep] = Field(default_factory=list)
    total_tokens: int = 0
    total_latency_ms: int = 0
    correlation_id: str
    is_template_fallback: bool = False
    fallback_reason: Optional[str] = None
    truncated: bool = False
    # 由 orchestrator 从 ReAct 证据(query_kline 等)合成的动态视图规格，
    # 前端 DynamicViewRenderer 直接据此渲染图表（{type,title,data}）。无可视化证据时为 None。
    view_spec: Optional[dict[str, Any]] = None
