"""build_evidence_graph - 读取 Java 端 Evidence Graph 相关上下文"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class BuildEvidenceGraphTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="build_evidence_graph",
            description="Read evidence graph context for a given event id from Java evidence services.",
            input_schema={
                "type": "object",
                "properties": {
                    "event_id": {"type": "string"},
                    "symbol": {"type": "string"},
                    "trigger_time": {"type": "string"},
                },
                "required": ["event_id"],
            },
            cost_tokens_estimate=0,
            latency_p95_ms=800,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        client = get_java_client()
        alert = await client.get_alert_by_id(args["event_id"])
        if not alert:
            return {"error": "event_not_found", "event_id": args["event_id"]}
        return {"event": alert, "note": "Read-only evidence context returned by Java services"}
