"""LLM 调用契约：Request / Response / Purpose / FallbackStrategy"""

from __future__ import annotations

import json
import time
import uuid
from enum import StrEnum
from typing import Any

from pydantic import BaseModel, Field, field_validator


class LlmPurpose(StrEnum):
    """LLM 调用目的。用于分桶统计成本、限制配额、控制降级策略。"""

    WHY_ENGINE = "why_engine"
    AGENT_PLANNER = "agent_planner"
    AGENT_REASONER = "agent_reasoner"
    REPORT_DAILY = "report_daily"
    REPORT_MONTHLY = "report_monthly"
    NL_TO_RULE = "nl_to_rule"
    DQ_DIAGNOSE = "dq_diagnose"
    OPS_DIAGNOSE = "ops_diagnose"
    MULTI_AGENT_COORDINATOR = "multi_agent_coordinator"
    MULTI_AGENT_RISK = "multi_agent_risk"
    MULTI_AGENT_OPERATOR = "multi_agent_operator"
    MULTI_AGENT_ANALYST = "multi_agent_analyst"
    CITATION_REPAIR = "citation_repair"
    GENERIC = "generic"


class FallbackStrategy(StrEnum):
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
    prompt: str = Field(default="", max_length=128_000)
    system_prompt: str | None = Field(default=None, max_length=32_000)
    # 原生 messages 数组：提供时覆盖 prompt/system_prompt 拼装，用于多轮 / 工具调用场景，
    # 避免每步把整段 prompt 重渲染（增量追加 assistant/tool 消息即可）。
    messages: list[dict[str, Any]] | None = Field(default=None, max_length=128)
    # 原生 function-calling 工具定义（OpenAI 格式：{"type":"function","function":{...}}）。
    tools: list[dict[str, Any]] | None = Field(default=None, max_length=64)
    # "auto" / "none" / "required" 或具体工具名；缺省 None（提供 tools 时客户端默认 auto）。
    tool_choice: str | None = None
    max_tokens: int = Field(default=2000, ge=1, le=200_000)
    temperature: float = Field(default=0.3, ge=0.0, le=2.0)
    response_format: str | None = Field(default=None, description='可设置 "json"')
    correlation_id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    fallback_strategy: FallbackStrategy = FallbackStrategy.PRIMARY_THEN_SECONDARY
    cache_key_override: str | None = None
    cache_ttl_seconds: int | None = None
    # 预算必须为正数；0/负数会让 BudgetController 跳过预留，形成绕过配额的路径。
    # 上限与 max_tokens 的可接受范围一致，防止异常请求制造不受控的 Redis 计数。
    budget_tokens: int = Field(
        default=3000,
        ge=1,
        le=200_000,
        description="本次调用允许消耗的上限（必须为正数）",
    )
    metadata: dict[str, Any] = Field(default_factory=dict, max_length=100)

    @field_validator("messages")
    @classmethod
    def validate_messages_size(
        cls, value: list[dict[str, Any]] | None
    ) -> list[dict[str, Any]] | None:
        if value is None:
            return None
        for message in value:
            content = message.get("content")
            if isinstance(content, str) and len(content) > 32_000:
                raise ValueError("message content exceeds maximum length")
        if len(json.dumps(value, ensure_ascii=False, default=str)) > 128_000:
            raise ValueError("messages exceed maximum serialized length")
        return value

    @field_validator("tools", "metadata")
    @classmethod
    def validate_payload_size(cls, value: Any) -> Any:
        if value is not None and len(json.dumps(value, ensure_ascii=False, default=str)) > 64_000:
            raise ValueError("LLM request payload exceeds maximum serialized length")
        return value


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
    fallback_reason: str | None = None
    request_ts: float = Field(default_factory=lambda: time.time())
    is_template: bool = False
    # 模型本轮发起的原生工具调用（空表示模型直接用 text 作答）。
    tool_calls: list[ToolCall] = Field(default_factory=list)

    @property
    def total_tokens(self) -> int:
        return self.tokens_in + self.tokens_out
