"""get_now - 返回服务端当前 UTC 时钟"""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema


class GetNowTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="get_now",
            description="Return current UTC timestamp. Useful when user asks about 'today' / 'now'.",
            input_schema={"type": "object", "properties": {}, "required": []},
            cost_tokens_estimate=0,
            latency_p95_ms=5,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        now = datetime.now(UTC)
        return {
            "iso": now.isoformat(),
            "epoch_ms": int(now.timestamp() * 1000),
            "human": now.strftime("%Y-%m-%d %H:%M:%S UTC"),
        }
