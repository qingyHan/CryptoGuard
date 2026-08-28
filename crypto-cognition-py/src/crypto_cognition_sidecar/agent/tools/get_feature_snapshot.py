"""读取 Java 端定义的技术指标快照。"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class GetFeatureSnapshotTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="get_feature_snapshot",
            description="读取指定标的和时间点的已定义技术指标快照，不接受自定义公式。",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {
                        "type": "string",
                        "minLength": 1,
                        "maxLength": 32,
                        "pattern": "[A-Za-z0-9][A-Za-z0-9._-]*",
                    },
                    "ts": {"type": "string", "minLength": 1, "maxLength": 64},
                },
                "required": ["symbol", "ts"],
                "additionalProperties": False,
            },
            output_schema={"type": "object", "additionalProperties": True},
            cost_tokens_estimate=0,
            latency_p95_ms=100,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        snapshot = await get_java_client().get_feature_snapshot(args["symbol"], args["ts"])
        if snapshot is None:
            return {"available": False, "data_missing_reason": "feature_snapshot_not_found"}
        return snapshot
