"""Tool 抽象基类与契约"""
from __future__ import annotations

import time
from abc import ABC, abstractmethod
from typing import Any, Optional

from pydantic import BaseModel, Field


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
    error: Optional[str] = None
    latency_ms: int = 0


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
                error=f"{type(e).__name__}: {e}",
                latency_ms=latency,
            )
