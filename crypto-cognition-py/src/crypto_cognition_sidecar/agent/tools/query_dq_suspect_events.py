"""query_dq_suspect_events - 取跨源数据质量可疑事件"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class QueryDqSuspectEventsTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="query_dq_suspect_events",
            description="Get project data-quality suspect events for a symbol from internal DQ evidence.",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string"},
                    "start_ts": {"type": "string"},
                    "end_ts": {"type": "string"},
                },
                "required": ["symbol"],
                "additionalProperties": False,
            },
            output_schema={
                "type": "object",
                "properties": {
                    "events": {"type": "array"},
                    "count": {"type": "integer", "minimum": 0},
                },
                "required": ["events", "count"],
                "additionalProperties": False,
            },
            cost_tokens_estimate=0,
            latency_p95_ms=100,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        events = await get_java_client().get_suspect_events(
            symbol=args["symbol"],
            start_ts=args.get("start_ts"),
            end_ts=args.get("end_ts"),
        )
        return {"events": events, "count": len(events)}
