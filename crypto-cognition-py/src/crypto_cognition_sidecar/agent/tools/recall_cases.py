"""通过 Java 数据端口召回历史相似案例。"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import (
    AbstractTool,
    ToolSchema,
    collection_evidence_schema,
)
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class RecallSimilarCasesTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="recall_similar_cases",
            description="按已授权告警事实版本召回相似案例；先读 get_event_evidence，使用返回的 alertId 与 dedupCount，不能猜测版本。",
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
                    "event_revision": {"type": "integer", "minimum": 1},
                },
                "required": ["event_id", "event_revision"],
                "additionalProperties": False,
            },
            output_schema=collection_evidence_schema("cases"),
            cost_tokens_estimate=0,
            latency_p95_ms=150,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        cases = await get_java_client().recall_similar_cases(
            event_id=args["event_id"], event_revision=args["event_revision"], k=args.get("k", 5)
        )
        return cases
