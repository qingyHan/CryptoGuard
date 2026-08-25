"""ToolRegistry + 工具单元测试"""

from __future__ import annotations

import pytest

from crypto_cognition_sidecar.agent.tool_registry import ToolRegistry
from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.agent.tools.final_answer import FinalAnswerTool
from crypto_cognition_sidecar.agent.tools.get_now import GetNowTool


@pytest.mark.asyncio
async def test_registry_has_all_default_tools():
    reg = ToolRegistry()
    names = reg.list_names()
    expected = {
        "query_kline",
        "query_alerts",
        "query_arbitrage_events",
        "query_ops_runtime",
        "query_dq_suspect_events",
        "query_funding_rate",
        "query_orderbook_snapshot",
        "fetch_onchain_near",
        "recall_similar_cases",
        "build_evidence_graph",
        "get_model_prediction",
        "compute_feature_snapshot",
        "get_now",
        "final_answer",
    }
    missing = expected - set(names)
    assert not missing, f"Missing tools: {missing}"


@pytest.mark.asyncio
async def test_get_now_tool():
    """get_now 应返回 iso + epoch_ms"""
    tool = GetNowTool()
    obs = await tool.execute({})
    assert obs.success
    result = obs.result
    assert "iso" in result
    assert "epoch_ms" in result
    assert isinstance(result["epoch_ms"], int)


class SensitiveFailingTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="sensitive_failing_tool",
            description="Read internal evidence for test purposes.",
            input_schema={"type": "object", "properties": {}},
        )

    async def invoke(self, args: dict) -> object:
        raise RuntimeError(
            "SELECT * FROM tool_payload WHERE token='must-not-log' AND payload='{secret}'"
        )


@pytest.mark.asyncio
async def test_tool_execute_sanitizes_exception_payload():
    obs = await SensitiveFailingTool().execute({})

    assert obs.success is False
    assert obs.error == "RuntimeError: tool_execution_failed"
    assert "must-not-log" not in (obs.error or "")
    assert "payload" not in (obs.error or "")
    assert "SELECT *" not in (obs.error or "")


@pytest.mark.asyncio
async def test_final_answer_tool_is_terminal():
    tool = FinalAnswerTool()
    obs = await tool.execute({"answer": "BTC dropped due to whale dump"})
    assert obs.success
    assert obs.result["answer"] == "BTC dropped due to whale dump"
    assert obs.result["is_final"] is True


@pytest.mark.asyncio
async def test_dispatch_unknown_tool():
    reg = ToolRegistry()
    obs = await reg.dispatch("nonexistent_tool", {})
    assert obs.success is False
    assert "tool_not_registered" in obs.error


@pytest.mark.asyncio
async def test_dispatch_rejects_missing_required_argument_before_execution():
    reg = ToolRegistry()

    obs = await reg.dispatch("query_kline", {})

    assert obs.success is False
    assert obs.error == "invalid_tool_arguments:missing_required:symbol"


@pytest.mark.asyncio
async def test_dispatch_rejects_wrong_argument_type_before_execution():
    reg = ToolRegistry()

    obs = await reg.dispatch("query_kline", {"symbol": 42})

    assert obs.success is False
    assert obs.error == "invalid_tool_arguments:invalid_type:symbol"


@pytest.mark.asyncio
async def test_describe_for_prompt_contains_all_tools():
    reg = ToolRegistry()
    desc = reg.describe_for_prompt()
    for name in reg.list_names():
        assert name in desc


def test_all_schemas_have_required_fields():
    reg = ToolRegistry()
    schemas = reg.all_schemas()
    for s in schemas:
        assert "name" in s
        assert "description" in s
        assert "input_schema" in s
        assert isinstance(s["input_schema"], dict)


def test_tools_are_read_only():
    reg = ToolRegistry()
    forbidden_verbs = {
        "create",
        "update",
        "delete",
        "execute",
        "place",
        "send",
        "transfer",
        "trigger",
        "modify",
        "mutate",
        "write",
        "persist",
        "publish",
        "notify",
    }

    violations = []
    for schema in reg.all_schemas():
        text = f"{schema['name']} {schema['description']}".lower()
        matched = sorted(verb for verb in forbidden_verbs if verb in text)
        if matched:
            violations.append(f"{schema['name']}: {matched}")

    assert not violations, "Agent tools must stay read-only: " + "; ".join(violations)
