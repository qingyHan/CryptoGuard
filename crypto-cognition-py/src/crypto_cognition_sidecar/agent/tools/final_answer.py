"""final_answer - ReAct 终止信号"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema


class FinalAnswerTool(AbstractTool):
    """LLM 用这个工具告知 orchestrator 推理已完成，无需更多步骤。"""

    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="final_answer",
            description=(
                "Terminate the reasoning loop and provide the final answer to the user. "
                "MUST be called when you have enough information to answer."
            ),
            input_schema={
                "type": "object",
                "properties": {
                    "answer": {"type": "string", "description": "Final answer text"},
                    "citations": {
                        "type": "array",
                        "items": {"type": "string"},
                        "description": "Optional [node_id] citations supporting the answer",
                    },
                },
                "required": ["answer"],
            },
            cost_tokens_estimate=0,
            latency_p95_ms=1,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        return {
            "answer": args.get("answer", ""),
            "citations": args.get("citations", []),
            "is_final": True,
        }
