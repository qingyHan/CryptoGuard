"""叙事报告聚合器的事实透传与降级契约。"""

from __future__ import annotations

import json
from datetime import UTC, datetime
from pathlib import Path

import pytest
from pydantic import ValidationError

from crypto_cognition_sidecar.api.contracts import (
    DriverSchema,
    ReportAggregateRequest,
    ReportAggregateResponse,
    WhyResponse,
)
from crypto_cognition_sidecar.llm.completion import LlmResponse
from crypto_cognition_sidecar.llm.schemas import LlmPurpose
from crypto_cognition_sidecar.reporting import report_aggregation

WINDOW_START = datetime(2026, 12, 1, 12, tzinfo=UTC)
WINDOW_END = datetime(2026, 12, 2, 12, tzinfo=UTC)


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
        "DAILY", [_analysis()], '{"CRITICAL":2,"HIGH":5}', WINDOW_START, WINDOW_END, True
    )

    assert '"CRITICAL":2' in captured["prompt"]
    assert '"HIGH":5' in captured["prompt"]
    assert "查询是否截断：是" in captured["prompt"]
    assert "2026-12-01T12:00:00+00:00" in captured["prompt"]
    assert "结论仅限本次输入告警" in captured["prompt"]
    assert result["markdownContent"].startswith("# 报告")
    assert result["aggregationMode"] == "SIDECAR"
    assert result["contractVersion"] == "narrative-report-v2"


@pytest.mark.asyncio
async def test_invalid_severity_distribution_is_explicit_in_fallback(monkeypatch):
    async def failing_complete_llm(**kwargs):
        raise RuntimeError("网关不可用")

    monkeypatch.setattr(report_aggregation, "complete_llm", failing_complete_llm)

    result = await report_aggregation.ReportAggregator().aggregate(
        "WEEKLY", [_analysis()], "oops", WINDOW_START, WINDOW_END, False
    )

    assert '"reason":"INVALID_JSON"' in result["markdownContent"]
    assert '"status":"UNAVAILABLE"' in result["markdownContent"]
    assert result["aggregationMode"] == "DETERMINISTIC_FALLBACK"
    assert "模型聚合不可用" in result["executiveSummary"]


def test_shared_report_contract_preserves_two_hundred_analyses_and_qualified_windows():
    fixture = json.loads(
        (Path(__file__).resolve().parents[2] / "tests/fixtures/narrative-report.json").read_text(
            encoding="utf-8"
        )
    )
    request = ReportAggregateRequest.model_validate(fixture["request"])
    assert request.window_start == WINDOW_START
    assert request.window_end == WINDOW_END
    assert ReportAggregateResponse.model_validate(fixture["response"]).aggregation_mode == "SIDECAR"
    payload = fixture["request"] | {"analyses": [fixture["request"]["analyses"][0]] * 200}
    assert len(ReportAggregateRequest.model_validate(payload).analyses) == 200
    for bad in (
        payload | {"analyses": payload["analyses"] + [payload["analyses"][0]]},
        payload | {"contractVersion": "legacy"},
        payload | {"windowStart": "2026-12-01T12:00:00"},
        payload | {"windowEnd": payload["windowStart"]},
    ):
        with pytest.raises(ValidationError):
            ReportAggregateRequest.model_validate(bad)


@pytest.mark.asyncio
async def test_empty_model_content_has_a_qualified_fallback_instead_of_a_calm_market_claim(
    monkeypatch,
):
    async def empty_complete_llm(**kwargs):
        return LlmResponse(
            text=" ", model="fake", purpose=LlmPurpose.REPORT_DAILY, correlation_id="empty"
        )

    monkeypatch.setattr(report_aggregation, "complete_llm", empty_complete_llm)
    result = await report_aggregation.ReportAggregator().aggregate(
        "DAILY", [_analysis()], '{"HIGH":1}', WINDOW_START, WINDOW_END, False
    )
    assert result["aggregationMode"] == "DETERMINISTIC_FALLBACK"
    assert "当前订阅范围" in result["executiveSummary"]
