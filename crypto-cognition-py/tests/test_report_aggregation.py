"""叙事报告聚合器的事实透传与降级契约。"""

from __future__ import annotations

import pytest

from crypto_cognition_sidecar.api.contracts import DriverSchema, WhyResponse
from crypto_cognition_sidecar.llm.completion import LlmResponse
from crypto_cognition_sidecar.llm.schemas import LlmPurpose
from crypto_cognition_sidecar.reporting import report_aggregation


def _analysis() -> WhyResponse:
    return WhyResponse(
        summary="价格与成交量同步放大。",
        drivers=[DriverSchema(claim="主动卖单增加。", evidence_ids=["node-1"], confidence=0.8)],
        counter_evidence=[],
        analogies=[],
        correlation_id="corr-1",
    )


@pytest.mark.asyncio
async def test_severity_distribution_is_included_in_llm_facts(monkeypatch):
    captured: dict[str, str] = {}

    async def fake_complete_llm(**kwargs):
        captured["prompt"] = kwargs["user_message"]
        return LlmResponse(
            text="# 报告\n\n正文",
            model="fake",
            purpose=LlmPurpose.REPORT_DAILY,
            correlation_id="test-correlation",
        )

    monkeypatch.setattr(report_aggregation, "complete_llm", fake_complete_llm)

    result = await report_aggregation.ReportAggregator().aggregate(
        "DAILY", [_analysis()], '{"CRITICAL":2,"WARNING":5}'
    )

    assert '"CRITICAL":2' in captured["prompt"]
    assert '"WARNING":5' in captured["prompt"]
    assert result["markdownContent"].startswith("# 报告")


@pytest.mark.asyncio
async def test_invalid_severity_distribution_is_explicit_in_fallback(monkeypatch):
    async def failing_complete_llm(**kwargs):
        raise RuntimeError("网关不可用")

    monkeypatch.setattr(report_aggregation, "complete_llm", failing_complete_llm)

    result = await report_aggregation.ReportAggregator().aggregate("WEEKLY", [_analysis()], "oops")

    assert '"reason":"INVALID_JSON"' in result["markdownContent"]
    assert '"status":"UNAVAILABLE"' in result["markdownContent"]
