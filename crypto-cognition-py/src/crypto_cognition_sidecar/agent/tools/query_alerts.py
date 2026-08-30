"""query_alerts - 取告警列表"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class QueryAlertsTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="query_alerts",
            description="Get alerts list filtered by symbol and time range.",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string"},
                    "start_ts": {"type": "string"},
                    "end_ts": {"type": "string"},
                    "limit": {"type": "integer", "default": 50, "maximum": 200},
                },
                "additionalProperties": False,
            },
            output_schema={
                "type": "object",
                "properties": {
                    "alerts": {"type": "array"},
                    "count": {"type": "integer", "minimum": 0},
                },
                "required": ["alerts", "count"],
                "additionalProperties": False,
            },
            cost_tokens_estimate=0,
            latency_p95_ms=80,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        client = get_java_client()
        alerts = await client.get_alerts(
            symbol=args.get("symbol"),
            start_ts=args.get("start_ts"),
            end_ts=args.get("end_ts"),
            limit=args.get("limit", 50),
        )
        return {"alerts": alerts, "count": len(alerts)}
