"""ToolRegistry + 工具单元测试"""

from __future__ import annotations

import pytest

from crypto_cognition_sidecar.agent.tool_registry import ToolRegistry
from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema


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
        "get_event_evidence",
        "get_model_prediction",
        "get_feature_snapshot",
        "search_knowledge",
    }
    missing = expected - set(names)
    assert not missing, f"Missing tools: {missing}"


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


class InvalidOutputTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="invalid_output_tool",
            description="Return a structured value for contract testing.",
            input_schema={"type": "object", "properties": {}},
            output_schema={
                "type": "object",
                "properties": {"count": {"type": "integer", "minimum": 0}},
                "required": ["count"],
                "additionalProperties": False,
            },
        )

    async def invoke(self, args: dict) -> object:
        return {"count": "not-an-integer"}


@pytest.mark.asyncio
async def test_tool_execute_sanitizes_exception_payload():
    obs = await SensitiveFailingTool().execute({})

    assert obs.success is False
    assert obs.error == "RuntimeError: tool_execution_failed"
    assert "must-not-log" not in (obs.error or "")
    assert "payload" not in (obs.error or "")
    assert "SELECT *" not in (obs.error or "")


@pytest.mark.asyncio
async def test_dispatch_unknown_tool():
    reg = ToolRegistry()
    obs = await reg.dispatch("nonexistent_tool", {})
    assert obs.success is False
    assert "tool_not_registered" in obs.error


@pytest.mark.asyncio
async def test_dispatch_rejects_declared_output_contract_violation():
    reg = ToolRegistry()
    reg.register(InvalidOutputTool())

    obs = await reg.dispatch("invalid_output_tool", {})

    assert obs.success is False
    assert obs.error == "invalid_tool_output:invalid_type:result.count"


@pytest.mark.asyncio
async def test_dispatch_accepts_kline_tool_output_contract(monkeypatch):
    class FakeClient:
        async def get_kline(self, **kwargs):
            return [{"close": 100.0}]

    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_kline.get_java_client",
        lambda: FakeClient(),
    )

    obs = await ToolRegistry().dispatch("query_kline", {"symbol": "BTC-USDT"})

    assert obs.success is True
    assert obs.result == {"klines": [{"close": 100.0}], "count": 1}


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
async def test_dispatch_rejects_unknown_argument():
    obs = await ToolRegistry().dispatch("query_kline", {"symbol": "BTC-USDT", "future": True})

    assert obs.success is False
    assert obs.error == "invalid_tool_arguments:unknown_argument:future"


@pytest.mark.asyncio
async def test_dispatch_validates_array_items():
    obs = await ToolRegistry().dispatch("recall_similar_cases", {"event_id": 42})

    assert obs.success is False
    assert obs.error == "invalid_tool_arguments:invalid_type:event_id"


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


def test_all_tool_inputs_explicitly_reject_unknown_fields():
    reg = ToolRegistry()

    for name in reg.list_names():
        schema = reg.get(name).schema().input_schema
        assert schema.get("additionalProperties") is False, name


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
