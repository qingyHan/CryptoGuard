"""get_model_prediction - 获取某时刻的模型推理结果"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class GetModelPredictionTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="get_model_prediction",
            description="Get the ML model's prediction score for a symbol at a specific timestamp.",
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string"},
                    "ts": {"type": "string", "description": "ISO8601"},
                },
                "required": ["symbol", "ts"],
                "additionalProperties": False,
            },
            output_schema={"type": "object", "additionalProperties": True},
            cost_tokens_estimate=0,
            latency_p95_ms=30,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        pred = await get_java_client().get_model_prediction(args["symbol"], args["ts"])
        return pred or {"available": False, "message": "no prediction at requested timestamp"}
