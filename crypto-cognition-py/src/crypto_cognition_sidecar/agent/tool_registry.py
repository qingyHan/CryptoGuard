"""ToolRegistry - 工具注册中心

职责：
- 注册全部可用工具
- 给 LLM 暴露工具签名（OpenAI / Anthropic tool-use 兼容格式）
- 路由 dispatch：name + args -> Observation
- 提供 schema 校验，挡住非法工具/参数
"""

from __future__ import annotations

import logging
import math
import re
from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, Observation
from crypto_cognition_sidecar.agent.tools.fetch_onchain import FetchOnChainNearTool
from crypto_cognition_sidecar.agent.tools.get_event_evidence import GetEventEvidenceTool
from crypto_cognition_sidecar.agent.tools.get_feature_snapshot import GetFeatureSnapshotTool
from crypto_cognition_sidecar.agent.tools.get_model_prediction import GetModelPredictionTool
from crypto_cognition_sidecar.agent.tools.query_alerts import QueryAlertsTool
from crypto_cognition_sidecar.agent.tools.query_arbitrage import QueryArbitrageEventsTool
from crypto_cognition_sidecar.agent.tools.query_dq_suspect_events import QueryDqSuspectEventsTool
from crypto_cognition_sidecar.agent.tools.query_funding_rate import QueryFundingRateTool
from crypto_cognition_sidecar.agent.tools.query_kline import QueryKlineTool
from crypto_cognition_sidecar.agent.tools.query_ops_runtime import QueryOpsRuntimeTool
from crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot import QueryOrderbookSnapshotTool
from crypto_cognition_sidecar.agent.tools.recall_cases import RecallSimilarCasesTool
from crypto_cognition_sidecar.agent.tools.search_knowledge import SearchKnowledgeTool
from crypto_cognition_sidecar.observability.metrics import record_agent_tool_invocation

logger = logging.getLogger("crypto_cognition_sidecar.agent.tool_registry")


def _validate_tool_args(schema: dict[str, Any], args: Any) -> str | None:
    """校验工具 JSON Schema，拒绝未知字段、非法数组项和越界值。

    工具 schema 是代码拥有的安全边界，不能把模型传入的未知字段静默放行。
    返回值只包含字段名和约束类型，不回显用户或模型参数内容。
    """
    return _validate_schema_value(schema, args, "")


def _validate_schema_value(schema: dict[str, Any], value: Any, path: str) -> str | None:
    if not isinstance(schema, dict):
        return "invalid_schema"
    for candidate in schema.get("allOf", []):
        error = _validate_schema_value(candidate, value, path)
        if error:
            return error
    any_of = schema.get("anyOf") or schema.get("oneOf")
    if any_of and not any(
        _validate_schema_value(candidate, value, path) is None for candidate in any_of
    ):
        return f"invalid_union:{path or 'value'}"
    if "const" in schema and value != schema["const"]:
        return f"invalid_const:{path or 'value'}"
    if "enum" in schema and value not in schema["enum"]:
        return f"invalid_enum:{path or 'value'}"
    expected = schema.get("type")
    if expected and not _matches_json_type(value, expected):
        return f"invalid_type:{path or 'value'}"

    if isinstance(value, dict):
        properties = schema.get("properties") or {}
        for name in schema.get("required", []):
            if name not in value:
                return f"missing_required:{_join_path(path, name)}"
        # 工具 schema 由服务端维护；未显式声明动态字段时也拒绝未知参数。
        if schema.get("additionalProperties", False) is False:
            unknown = next((name for name in value if name not in properties), None)
            if unknown is not None:
                return f"unknown_argument:{_join_path(path, unknown)}"
        for name, item in value.items():
            rule = properties.get(name)
            if isinstance(rule, dict):
                error = _validate_schema_value(rule, item, _join_path(path, name))
                if error:
                    return error
        return None

    if isinstance(value, list):
        if "minItems" in schema and len(value) < schema["minItems"]:
            return f"below_min_items:{path or 'value'}"
        if "maxItems" in schema and len(value) > schema["maxItems"]:
            return f"above_max_items:{path or 'value'}"
        item_schema = schema.get("items")
        if isinstance(item_schema, dict):
            for index, item in enumerate(value):
                error = _validate_schema_value(item_schema, item, f"{path}[{index}]")
                if error:
                    return error
        return None

    if isinstance(value, str):
        if "minLength" in schema and len(value) < schema["minLength"]:
            return f"below_min_length:{path or 'value'}"
        if "maxLength" in schema and len(value) > schema["maxLength"]:
            return f"above_max_length:{path or 'value'}"
        pattern = schema.get("pattern")
        if pattern:
            try:
                matched = re.fullmatch(pattern, value)
            except re.error:
                return "invalid_schema"
            if matched is None:
                return f"invalid_format:{path or 'value'}"
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        if isinstance(value, float) and not math.isfinite(value):
            return f"invalid_number:{path or 'value'}"
        if "minimum" in schema and value < schema["minimum"]:
            return f"below_minimum:{path or 'value'}"
        if "maximum" in schema and value > schema["maximum"]:
            return f"above_maximum:{path or 'value'}"
    return None


def _join_path(parent: str, name: str) -> str:
    return f"{parent}.{name}" if parent else name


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
            GetEventEvidenceTool(),
            GetModelPredictionTool(),
            GetFeatureSnapshotTool(),
            SearchKnowledgeTool(),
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
        """为调查 prompt 生成简洁的工具说明字符串（保留：兜底/调试用）。"""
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
        if observation.success:
            output_schema = tool.schema().output_schema
            if output_schema:
                output_error = _validate_schema_value(output_schema, observation.result, "result")
                if output_error:
                    record_agent_tool_invocation(tool_name, "failure")
                    return Observation(
                        tool_name=tool_name,
                        success=False,
                        error=f"invalid_tool_output:{output_error}",
                        latency_ms=observation.latency_ms,
                    )
        record_agent_tool_invocation(tool_name, "success" if observation.success else "failure")
        return observation


_singleton: ToolRegistry | None = None


def get_tool_registry() -> ToolRegistry:
    global _singleton
    if _singleton is None:
        _singleton = ToolRegistry()
    return _singleton
