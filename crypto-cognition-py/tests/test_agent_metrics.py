from __future__ import annotations

import pytest
from prometheus_client import REGISTRY

from crypto_cognition_sidecar.agent.tool_registry import ToolRegistry
from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.api.contracts import DriverSchema, WhyResponse
from crypto_cognition_sidecar.why_engine.linter import CitationLinter


def _sample_value(sample_name: str, labels: dict[str, str]) -> float:
    for metric in REGISTRY.collect():
        for sample in metric.samples:
            if sample.name != sample_name:
                continue
            if all(sample.labels.get(key) == value for key, value in labels.items()):
                return float(sample.value)
    return 0.0


def test_tool_invocation_metric_helper_increments_by_outcome():
    from crypto_cognition_sidecar.observability.metrics import record_agent_tool_invocation

    labels = {"tool": "unit_tool", "outcome": "success"}
    before = _sample_value("agent_tool_invocations_total", labels)

    record_agent_tool_invocation("unit_tool", "success")

    assert _sample_value("agent_tool_invocations_total", labels) == before + 1


@pytest.mark.asyncio
async def test_tool_registry_dispatch_records_success_metric():
    class LocalTool(AbstractTool):
        def schema(self) -> ToolSchema:
            return ToolSchema(
                name="local_metric_tool",
                description="Test-only deterministic tool",
                input_schema={"type": "object", "properties": {}, "additionalProperties": False},
            )

        async def invoke(self, args):
            return {"ok": True}

    labels = {"tool": "local_metric_tool", "outcome": "success"}
    before = _sample_value("agent_tool_invocations_total", labels)

    registry = ToolRegistry()
    registry.register(LocalTool())
    obs = await registry.dispatch("local_metric_tool", {})

    assert obs.success is True
    assert _sample_value("agent_tool_invocations_total", labels) == before + 1


def test_citation_linter_rejection_metric_increments_once_per_failed_verify():
    labels = {}
    before = _sample_value("agent_citation_lint_rejections_total", labels)
    response = WhyResponse(
        summary="Missing citation.",
        drivers=[DriverSchema(claim="Driver [n1]", evidence_ids=["n1"], confidence=0.7)],
        counter_evidence=[],
        analogies=[],
    )

    assert CitationLinter().verify(response, {"n1"}) is False

    assert _sample_value("agent_citation_lint_rejections_total", labels) == before + 1
