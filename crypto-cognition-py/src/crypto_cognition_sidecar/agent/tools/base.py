"""Tool 抽象基类与契约"""

from __future__ import annotations

import time
from abc import ABC, abstractmethod
from typing import Any

from pydantic import BaseModel, Field

_TOOL_EXECUTION_FAILED = "tool_execution_failed"
_SENSITIVE_ERROR_MARKERS = (
    "/api/internal",
    "java api",
    "select ",
    "insert ",
    "update ",
    "delete ",
    "token",
    "payload",
    "secret",
    "password",
    "authorization",
    "x-internal-token",
)


def _safe_error_prefix(text: str) -> str:
    prefix = text.split(":", 1)[0].strip()
    if not prefix or len(prefix) > 80:
        return ""
    if all(ch.isalnum() or ch in "._-" for ch in prefix):
        return prefix
    return ""


def sanitize_tool_error(error: Any) -> str:
    text = "" if error is None else str(error)
    if not text.strip():
        return _TOOL_EXECUTION_FAILED
    lower = text.lower()
    if len(text) > 160 or any(marker in lower for marker in _SENSITIVE_ERROR_MARKERS):
        prefix = _safe_error_prefix(text)
        return f"{prefix}: {_TOOL_EXECUTION_FAILED}" if prefix else _TOOL_EXECUTION_FAILED
    return text


def tool_exception_error(exc: Exception) -> str:
    prefix = type(exc).__name__ or "Exception"
    return f"{prefix}: {_TOOL_EXECUTION_FAILED}"


class ToolSchema(BaseModel):
    """工具元数据（暴露给 LLM 让其知道何时调用）"""

    name: str
    description: str
    input_schema: dict[str, Any] = Field(
        default_factory=dict,
        description="JSON Schema (subset). Used for LLM tool-use prompting.",
    )
    output_schema: dict[str, Any] = Field(default_factory=dict)
    cost_tokens_estimate: int = Field(
        default=0, description="0 = 不消费 LLM token；纯数据查询型工具"
    )
    latency_p95_ms: int = 100


class Observation(BaseModel):
    """工具执行结果"""

    tool_name: str
    success: bool
    result: Any = None
    error: str | None = None
    latency_ms: int = 0


def collection_evidence_schema(collection: str) -> dict[str, Any]:
    """集合工具保留事实端信封，校验核心字段并透传来源专属描述。"""
    return {
        "type": "object",
        "properties": {
            collection: {"type": "array", "items": {"type": "object"}},
            "count": {"type": "integer", "minimum": 0},
            "source": {"type": "string", "minLength": 1},
            "provenance": {
                "type": "string",
                "enum": ["OBSERVED", "DERIVED", "SYNTHETIC", "UNKNOWN"],
            },
        },
        "required": [collection, "count", "source", "provenance"],
        # representation、时间窗口等由 Java 定义，不能因工具重组结果而丢失。
        "additionalProperties": True,
    }


class AbstractTool(ABC):
    """所有 Tool 必须继承此基类"""

    @abstractmethod
    def schema(self) -> ToolSchema: ...

    @abstractmethod
    async def invoke(self, args: dict[str, Any]) -> Any:
        """实际执行；抛异常会被 ToolRegistry 包成 Observation(success=False)"""
        ...

    async def execute(self, args: dict[str, Any]) -> Observation:
        """带计时与异常包装的安全执行入口"""
        start = time.perf_counter()
        s = self.schema()
        try:
            result = await self.invoke(args or {})
            latency = int((time.perf_counter() - start) * 1000)
            return Observation(
                tool_name=s.name,
                success=True,
                result=result,
                latency_ms=latency,
            )
        except Exception as e:
            latency = int((time.perf_counter() - start) * 1000)
            return Observation(
                tool_name=s.name,
                success=False,
                error=tool_exception_error(e),
                latency_ms=latency,
            )
