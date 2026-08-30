"""通过 Java 数据端口召回历史相似案例。"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class RecallSimilarCasesTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="recall_similar_cases",
            description="按已授权事件 ID 从 Java 案例库召回 Top-K 历史相似行情。",
            input_schema={
                "type": "object",
                "properties": {
                    "event_id": {
                        "type": "string",
                        "minLength": 1,
                        "maxLength": 128,
                        "pattern": "[A-Za-z0-9][A-Za-z0-9._:-]*",
                    },
                    "k": {"type": "integer", "default": 5, "maximum": 20},
                },
                "required": ["event_id"],
                "additionalProperties": False,
            },
            output_schema={
                "type": "object",
                "properties": {
                    "cases": {"type": "array"},
                    "count": {"type": "integer", "minimum": 0},
                },
                "required": ["cases", "count"],
                "additionalProperties": False,
            },
            cost_tokens_estimate=0,
            latency_p95_ms=150,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        cases = await get_java_client().recall_similar_cases(
            event_id=args["event_id"], k=args.get("k", 5)
        )
        return {"cases": cases, "count": len(cases)}
