"""compute_feature_snapshot - 计算某时刻的技术特征快照"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class ComputeFeatureSnapshotTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="compute_feature_snapshot",
            description="Compute or fetch the technical feature snapshot (RSI/MACD/regime/trust) at a given timestamp.",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string"},
                    "ts": {"type": "string"},
                },
                "required": ["symbol", "ts"],
            },
            cost_tokens_estimate=0,
            latency_p95_ms=100,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        snap = await get_java_client().get_feature_snapshot(args["symbol"], args["ts"])
        return snap or {"available": False}
