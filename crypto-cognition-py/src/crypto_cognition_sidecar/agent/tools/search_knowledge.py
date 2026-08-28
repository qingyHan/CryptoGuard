"""搜索经过批准的项目知识，不返回市场事实。"""

from __future__ import annotations

from datetime import datetime
from typing import Any

from crypto_cognition_sidecar.agent.knowledge import get_knowledge_catalog
from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema


class SearchKnowledgeTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="search_knowledge",
            description=(
                "Search approved project definitions, rule semantics, and operating boundaries. "
                "Results are reference knowledge, not market evidence."
            ),
            input_schema={
                "type": "object",
                "properties": {
                    "query": {"type": "string", "minLength": 1, "maxLength": 512},
                    "knowledge_cutoff": {
                        "type": "string",
                        "maxLength": 64,
                        "pattern": r"^[0-9]{4}-[0-9]{2}-[0-9]{2}T.+",
                    },
                    "limit": {"type": "integer", "default": 5, "minimum": 1, "maximum": 5},
                },
                "required": ["query"],
                "additionalProperties": False,
            },
            output_schema={"type": "object", "additionalProperties": True},
            cost_tokens_estimate=0,
            latency_p95_ms=5,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        cutoff_text = args.get("knowledge_cutoff")
        cutoff = datetime.fromisoformat(cutoff_text) if cutoff_text else None
        return get_knowledge_catalog().search(
            args["query"], knowledge_cutoff=cutoff, limit=args.get("limit", 5)
        )
