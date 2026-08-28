"""query_ops_runtime - 取项目运行态证据"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class QueryOpsRuntimeTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="query_ops_runtime",
            description=(
                "Get project runtime evidence: release gate, pipeline, scheduler, "
                "freshness, and source health."
            ),
            input_schema={
                "type": "object",
                "properties": {},
                "additionalProperties": False,
            },
            output_schema={"type": "object", "additionalProperties": True},
            cost_tokens_estimate=0,
            latency_p95_ms=120,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        return await get_java_client().get_ops_runtime()
