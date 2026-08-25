"""ToolRegistry - 工具注册中心

职责：
- 注册全部可用工具
- 给 LLM 暴露工具签名（OpenAI / Anthropic tool-use 兼容格式）
- 路由 dispatch：name + args -> Observation
- 提供 schema 校验，挡住非法工具/参数
"""

from __future__ import annotations

import logging
from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, Observation
from crypto_cognition_sidecar.agent.tools.build_evidence_graph import BuildEvidenceGraphTool
from crypto_cognition_sidecar.agent.tools.compute_feature import ComputeFeatureSnapshotTool
from crypto_cognition_sidecar.agent.tools.fetch_onchain import FetchOnChainNearTool
from crypto_cognition_sidecar.agent.tools.final_answer import FinalAnswerTool
from crypto_cognition_sidecar.agent.tools.get_model_prediction import GetModelPredictionTool
from crypto_cognition_sidecar.agent.tools.get_now import GetNowTool
from crypto_cognition_sidecar.agent.tools.query_alerts import QueryAlertsTool
from crypto_cognition_sidecar.agent.tools.query_arbitrage import QueryArbitrageEventsTool
from crypto_cognition_sidecar.agent.tools.query_dq_suspect_events import QueryDqSuspectEventsTool
from crypto_cognition_sidecar.agent.tools.query_funding_rate import QueryFundingRateTool
from crypto_cognition_sidecar.agent.tools.query_kline import QueryKlineTool
from crypto_cognition_sidecar.agent.tools.query_ops_runtime import QueryOpsRuntimeTool
from crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot import QueryOrderbookSnapshotTool
from crypto_cognition_sidecar.agent.tools.recall_cases import RecallSimilarCasesTool
from crypto_cognition_sidecar.observability.metrics import record_agent_tool_invocation

logger = logging.getLogger("crypto_cognition_sidecar.agent.tool_registry")


def _validate_tool_args(schema: dict[str, Any], args: Any) -> str | None:
    """校验工具使用的 JSON Schema 子集，返回稳定且不泄露参数值的错误码。"""
    if not isinstance(args, dict):
        return "expected_object"
    required = schema.get("required", [])
    for name in required:
        if name not in args:
            return f"missing_required:{name}"

    properties = schema.get("properties", {})
    for name, value in args.items():
        rule = properties.get(name)
        if not isinstance(rule, dict):
            continue
        expected = rule.get("type")
        if expected and not _matches_json_type(value, expected):
            return f"invalid_type:{name}"
        if "enum" in rule and value not in rule["enum"]:
            return f"invalid_enum:{name}"
        if isinstance(value, str) and "minLength" in rule and len(value) < rule["minLength"]:
            return f"below_min_length:{name}"
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            if "minimum" in rule and value < rule["minimum"]:
                return f"below_minimum:{name}"
            if "maximum" in rule and value > rule["maximum"]:
                return f"above_maximum:{name}"
    return None


def _matches_json_type(value: Any, expected: str | list[str]) -> bool:
    expected_types = [expected] if isinstance(expected, str) else expected
    checks = {
        "object": lambda item: isinstance(item, dict),
        "array": lambda item: isinstance(item, list),
        "string": lambda item: isinstance(item, str),
        "integer": lambda item: isinstance(item, int) and not isinstance(item, bool),
        "number": lambda item: isinstance(item, (int, float)) and not isinstance(item, bool),
        "boolean": lambda item: isinstance(item, bool),
        "null": lambda item: item is None,
    }
    return any(checks.get(kind, lambda _: True)(value) for kind in expected_types)


class ToolRegistry:
    """工具注册中心（单例）。"""

    def __init__(self) -> None:
        self._tools: dict[str, AbstractTool] = {}
        self._register_defaults()

    def _register_defaults(self) -> None:
        for tool in (
            QueryKlineTool(),
            QueryAlertsTool(),
            QueryArbitrageEventsTool(),
            QueryOpsRuntimeTool(),
            QueryDqSuspectEventsTool(),
            QueryFundingRateTool(),
            QueryOrderbookSnapshotTool(),
            FetchOnChainNearTool(),
            RecallSimilarCasesTool(),
            BuildEvidenceGraphTool(),
            GetModelPredictionTool(),
            ComputeFeatureSnapshotTool(),
            GetNowTool(),
            FinalAnswerTool(),
        ):
            self.register(tool)

    def register(self, tool: AbstractTool) -> None:
        name = tool.schema().name
        if name in self._tools:
            logger.warning("Tool already registered, overwriting: %s", name)
        self._tools[name] = tool

    def list_names(self) -> list[str]:
        return sorted(self._tools.keys())

    def get(self, name: str) -> AbstractTool | None:
        return self._tools.get(name)

    def all_schemas(self) -> list[dict[str, Any]]:
        """以 OpenAI/Anthropic tool-use 兼容格式返回所有工具签名"""
        out = []
        for name in self.list_names():
            s = self._tools[name].schema()
            out.append(
                {
                    "name": s.name,
                    "description": s.description,
                    "input_schema": s.input_schema,
                }
            )
        return out

    def as_openai_tools(self) -> list[dict[str, Any]]:
        """以 OpenAI function-calling 格式返回工具定义（tools 参数）。

        每个工具形如 {"type":"function","function":{"name","description","parameters"}}，
        parameters 直接复用工具自带的 input_schema（JSON Schema）。
        """
        out: list[dict[str, Any]] = []
        for name in self.list_names():
            s = self._tools[name].schema()
            out.append(
                {
                    "type": "function",
                    "function": {
                        "name": s.name,
                        "description": s.description,
                        "parameters": s.input_schema or {"type": "object", "properties": {}},
                    },
                }
            )
        return out

    def describe_for_prompt(self) -> str:
        """为 ReAct prompt 生成简洁的工具说明字符串（保留：兜底/调试用）"""
        lines = []
        for name in self.list_names():
            s = self._tools[name].schema()
            props = list(s.input_schema.get("properties", {}).keys())
            sig = ", ".join(props) if props else ""
            lines.append(f"- {s.name}({sig}): {s.description}")
        return "\n".join(lines)

    async def dispatch(self, tool_name: str, args: dict[str, Any]) -> Observation:
        tool = self._tools.get(tool_name)
        if tool is None:
            record_agent_tool_invocation(tool_name, "failure")
            return Observation(
                tool_name=tool_name,
                success=False,
                error=f"tool_not_registered: {tool_name}",
            )
        validation_error = _validate_tool_args(tool.schema().input_schema, args)
        if validation_error:
            record_agent_tool_invocation(tool_name, "failure")
            return Observation(
                tool_name=tool_name,
                success=False,
                error=f"invalid_tool_arguments:{validation_error}",
            )
        observation = await tool.execute(args)
        record_agent_tool_invocation(tool_name, "success" if observation.success else "failure")
        return observation


_singleton: ToolRegistry | None = None


def get_tool_registry() -> ToolRegistry:
    global _singleton
    if _singleton is None:
        _singleton = ToolRegistry()
    return _singleton
