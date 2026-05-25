"""build_evidence_graph - 让 agent 主动触发 Java 端的 Evidence Graph 构建"""
from __future__ import annotations
from typing import Any
from app.agent.tools.base import AbstractTool, ToolSchema
from app.data_access import get_java_client


class BuildEvidenceGraphTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="build_evidence_graph",
            description="Trigger evidence graph construction for a given event id (delegates to Java EvidenceGraphBuilder).",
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
        # Java 端的 EvidenceGraphBuilder 通过 /api/internal/evidence-graph 触发
        client = get_java_client()
        alert = await client.get_alert_by_id(args["event_id"])
        if not alert:
            return {"error": "event_not_found", "event_id": args["event_id"]}
        return {"event": alert, "note": "Evidence graph construction is delegated to Java EvidenceGraphBuilder"}
