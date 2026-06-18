"""recall_similar_cases - 案例库召回"""
from __future__ import annotations

from typing import Any

from app.agent.tools.base import AbstractTool, ToolSchema
from app.caselib.service import get_case_library_service


class RecallSimilarCasesTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="recall_similar_cases",
            description="Recall top-K historically similar market events from the Case Library.",
            input_schema={
                "type": "object",
                "properties": {
                    "feature_vector": {
                        "type": "array",
                        "items": {"type": "number"},
                        "description": "30-dim normalized feature vector",
                    },
                    "k": {"type": "integer", "default": 5, "maximum": 20},
                },
                "required": ["feature_vector"],
            },
            cost_tokens_estimate=0,
            latency_p95_ms=150,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        cases = await get_case_library_service().recall(
            feature_vec=args["feature_vector"], k=args.get("k", 5)
        )
        return {"cases": cases, "count": len(cases)}
