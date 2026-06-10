"""LLM 调用契约：Request / Response / Purpose / FallbackStrategy"""
from __future__ import annotations

import time
import uuid
from enum import Enum
from typing import Any, Optional

from pydantic import BaseModel, Field


class LlmPurpose(str, Enum):
    """LLM 调用目的。用于分桶统计成本、限制配额、控制降级策略。"""

    WHY_ENGINE = "why_engine"
    AGENT_PLANNER = "agent_planner"
    AGENT_REASONER = "agent_reasoner"
    REPORT_DAILY = "report_daily"
    REPORT_MONTHLY = "report_monthly"
    NL_TO_RULE = "nl_to_rule"
    OPS_DIAGNOSE = "ops_diagnose"
    MULTI_AGENT_COORDINATOR = "multi_agent_coordinator"
    MULTI_AGENT_RISK = "multi_agent_risk"
    MULTI_AGENT_OPERATOR = "multi_agent_operator"
    MULTI_AGENT_ANALYST = "multi_agent_analyst"
    CITATION_REPAIR = "citation_repair"
    GENERIC = "generic"


class FallbackStrategy(str, Enum):
    """降级策略。primary 失败时下一步走哪。"""

    PRIMARY_THEN_SECONDARY = "primary_then_secondary"  # 主→次→模板
    PRIMARY_THEN_TEMPLATE = "primary_then_template"  # 主→直接模板
    PRIMARY_ONLY = "primary_only"  # 主失败即抛错
    SECONDARY_ONLY = "secondary_only"  # 跳过主直接用次


class ToolCall(BaseModel):
    """模型发起的一次原生工具调用（OpenAI function-calling）。"""

    id: str
    name: str
    arguments: dict[str, Any] = Field(default_factory=dict)


class LlmRequest(BaseModel):
    """统一 LLM 调用请求。"""

    purpose: LlmPurpose
    prompt: str = ""
    system_prompt: Optional[str] = None
    # 原生 messages 数组：提供时覆盖 prompt/system_prompt 拼装，用于多轮 / 工具调用场景，
    # 避免每步把整段 prompt 重渲染（增量追加 assistant/tool 消息即可）。
    messages: Optional[list[dict[str, Any]]] = None
    # 原生 function-calling 工具定义（OpenAI 格式：{"type":"function","function":{...}}）。
    tools: Optional[list[dict[str, Any]]] = None
    # "auto" / "none" / "required" 或具体工具名；缺省 None（提供 tools 时客户端默认 auto）。
    tool_choice: Optional[str] = None
    max_tokens: int = Field(default=2000, ge=1, le=200_000)
    temperature: float = Field(default=0.3, ge=0.0, le=2.0)
    response_format: Optional[str] = Field(default=None, description='可设置 "json"')
    correlation_id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    fallback_strategy: FallbackStrategy = FallbackStrategy.PRIMARY_THEN_SECONDARY
    cache_key_override: Optional[str] = None
    cache_ttl_seconds: Optional[int] = None
    budget_tokens: int = Field(default=3000, description="本次调用允许消耗的上限")
    metadata: dict[str, Any] = Field(default_factory=dict)


class LlmResponse(BaseModel):
    """统一 LLM 调用响应。"""

    text: str
    model: str
    provider: str = Field(default="openai-compatible", description="openai-compatible / template")
    purpose: LlmPurpose
    correlation_id: str
    tokens_in: int = 0
    tokens_out: int = 0
    latency_ms: int = 0
    cached: bool = False
    fallback_used: bool = False
    fallback_reason: Optional[str] = None
    request_ts: float = Field(default_factory=lambda: time.time())
    is_template: bool = False
    # 模型本轮发起的原生工具调用（空表示模型直接用 text 作答）。
    tool_calls: list[ToolCall] = Field(default_factory=list)

    @property
    def total_tokens(self) -> int:
        return self.tokens_in + self.tokens_out
