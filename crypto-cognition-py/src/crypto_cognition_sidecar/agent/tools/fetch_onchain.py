"""fetch_onchain_near - 取触发时刻附近的链上活动"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class FetchOnChainNearTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="fetch_onchain_near",
            description="Fetch on-chain whale activity near a given timestamp.",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string"},
                    "ts": {"type": "string", "description": "ISO8601 anchor time"},
                    "window_seconds": {"type": "integer", "default": 300, "maximum": 3600},
                },
                "required": ["symbol", "ts"],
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
            latency_p95_ms=200,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        events = await get_java_client().get_onchain_events(
            symbol=args["symbol"],
            ts=args["ts"],
            window_seconds=args.get("window_seconds", 300),
        )
        return {"events": events, "count": len(events)}
