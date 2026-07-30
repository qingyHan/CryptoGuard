"""通过 Java 数据端口召回历史相似案例。"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class RecallSimilarCasesTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="recall_similar_cases",
            description="从 Java 拥有的案例库召回 Top-K 历史相似行情。",
            input_schema={
                "type": "object",
                "properties": {
                    "feature_vector": {
                        "type": "array",
                        "items": {"type": "number"},
                        "description": "30 维归一化特征向量",
                    },
                    "k": {"type": "integer", "default": 5, "maximum": 20},
                },
                "required": ["feature_vector"],
            },
            cost_tokens_estimate=0,
            latency_p95_ms=150,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        cases = await get_java_client().recall_similar_cases(
            feature_vec=args["feature_vector"], k=args.get("k", 5)
        )
        return {"cases": cases, "count": len(cases)}
