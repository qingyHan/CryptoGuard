"""fetch_onchain_near - 取触发时刻附近的链上事件"""
from __future__ import annotations
from typing import Any
from app.agent.tools.base import AbstractTool, ToolSchema
from app.data_access import get_java_client


class FetchOnChainNearTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="fetch_onchain_near",
            description="Fetch on-chain transfer/whale events near a given timestamp.",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string"},
                    "ts": {"type": "string", "description": "ISO8601 anchor time"},
                    "window_seconds": {"type": "integer", "default": 300, "maximum": 3600},
                },
                "required": ["symbol", "ts"],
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
