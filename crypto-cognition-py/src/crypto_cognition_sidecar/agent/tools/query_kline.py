"""query_kline - 取 K 线数据"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class QueryKlineTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="query_kline",
            description="Get OHLCV kline data for a symbol and timeframe within a time range.",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string", "description": "e.g. BTC-USDT"},
                    "timeframe": {
                        "type": "string",
                        "enum": ["1m", "5m", "15m", "1h"],
                        "description": "candle granularity",
                    },
                    "start_ts": {"type": "string", "description": "ISO8601 inclusive"},
                    "end_ts": {"type": "string", "description": "ISO8601 inclusive"},
                    "limit": {"type": "integer", "minimum": 1, "maximum": 5000, "default": 200},
                },
                "required": ["symbol"],
                "additionalProperties": False,
            },
            output_schema={
                "type": "object",
                "properties": {
                    "klines": {"type": "array"},
                    "count": {"type": "integer", "minimum": 0},
                },
                "required": ["klines", "count"],
                "additionalProperties": False,
            },
            cost_tokens_estimate=0,
            latency_p95_ms=80,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        client = get_java_client()
        klines = await client.get_kline(
            symbol=args["symbol"],
            timeframe=args.get("timeframe", "1m"),
            start_ts=args.get("start_ts"),
            end_ts=args.get("end_ts"),
            limit=args.get("limit", 200),
        )
        return {"klines": klines, "count": len(klines)}
