from __future__ import annotations

import json
from datetime import UTC, datetime
from pathlib import Path

import pytest
from fastapi import HTTPException

from crypto_cognition_sidecar.api.contracts import (
    CepCompileRequest,
    MonthlyReviewRequest,
    MonthlyReviewResponse,
    ReportAggregateRequest,
)
from crypto_cognition_sidecar.api.routes import cognition
from crypto_cognition_sidecar.cep.compiler import CepCompilerUnavailableError
from crypto_cognition_sidecar.main import app

JAVA_REQUIRED_SIDECAR_PATHS = {
    "/api/cognition/agent/chat",
    "/api/cognition/agent/chat/stream",
    "/api/cognition/agent/sessions",
    "/api/cognition/agent/sessions/{session_id}/messages",
    "/api/cognition/agent/sessions/{session_id}",
    "/api/cognition/brief/generate",
    "/api/cognition/why/analyze",
    "/api/cognition/cep/compile",
    "/api/cognition/review/monthly",
    "/api/cognition/report/aggregate",
    "/api/cognition/dq/diagnose",
    "/api/cognition/ops/diagnose",
}


@pytest.mark.asyncio
async def test_cep_uses_optional_default_and_safely_distinguishes_invalid_input_from_unavailable(
    monkeypatch,
):
    response = await cognition.compile_cep(CepCompileRequest(natural_language="SOL 1小时成交量3倍"))
    rule = json.loads(response.compiled_rule_json)
    assert rule["symbol"] == "SOL-USDT"
    assert rule["steps"][0]["conditions"][0]["observationWindowMinutes"] == 60
    with pytest.raises(HTTPException) as rejected:
        await cognition.compile_cep(CepCompileRequest(natural_language="BTC 48小时上涨1%"))
    assert rejected.value.status_code == 400
    assert rejected.value.detail == "cep_rule_invalid"

    async def unavailable(**_kwargs):
        raise CepCompilerUnavailableError("synthetic-private-upstream")

    monkeypatch.setattr(cognition._cep_compiler, "compile", unavailable)
    with pytest.raises(HTTPException) as failure:
        await cognition.compile_cep(CepCompileRequest(natural_language="近期显著上涨"))
    assert failure.value.status_code == 503
    assert failure.value.detail == "cep_compiler_unavailable"


def test_every_java_consumed_sidecar_path_is_registered() -> None:
    registered_paths = set(app.openapi()["paths"])

    assert JAVA_REQUIRED_SIDECAR_PATHS <= registered_paths
    assert not any(path.startswith("/api/cognition/caselib") for path in registered_paths)


@pytest.fixture
def narrative_report_fixture():
    return json.loads(
        (Path(__file__).resolve().parents[2] / "tests/fixtures/narrative-report.json").read_text(
            encoding="utf-8"
        )
    )


@pytest.mark.asyncio
async def test_report_aggregate_preserves_java_camel_case_contract(
    monkeypatch, narrative_report_fixture
) -> None:
    fixture = narrative_report_fixture

    class FakeAggregator:
        async def aggregate(
            self,
            report_type,
            analyses,
            severity_distribution_json,
            window_start,
            window_end,
            truncated,
        ):
            assert report_type == "DAILY"
            assert len(analyses) == 1
            assert severity_distribution_json == fixture["request"]["severityDistributionJson"]
            assert window_start == datetime(2026, 12, 1, 12, tzinfo=UTC)
            assert window_end == datetime(2026, 12, 2, 12, tzinfo=UTC)
            assert truncated is False
            return fixture["response"]

    monkeypatch.setattr(cognition, "_report_aggregator", FakeAggregator())

    response = await cognition.aggregate_report(
        ReportAggregateRequest.model_validate(fixture["request"])
    )

    assert response.model_dump(by_alias=True) == fixture["response"]


@pytest.mark.asyncio
async def test_monthly_review_preserves_truthful_feedback_metric_contract(monkeypatch) -> None:
    class FakeReviewer:
        async def generate_review(self, **kwargs):
            assert kwargs == {
                "user_id": 42,
                "year": 2026,
                "month": 7,
                "feedback_metric_status": "NO_SAMPLE",
                "feedback_sample_count": 0,
                "recommendation_acceptance_rate": 0.0,
                "decision_history_json": "[]",
            }
            return MonthlyReviewResponse(report_markdown="# No-sample review", execution_path="SIDECAR")

    monkeypatch.setattr(cognition, "_monthly_reviewer", FakeReviewer())

    response = await cognition.generate_monthly_review(
        MonthlyReviewRequest.model_validate(
            {
                "userId": 42,
                "year": 2026,
                "month": 7,
                "feedbackMetricStatus": "NO_SAMPLE",
                "feedbackSampleCount": 0,
                "recommendationAcceptanceRate": 0.0,
                "decisionHistoryJson": "[]",
            }
        )
    )

    assert response.model_dump(by_alias=True) == {
        "reportMarkdown": "# No-sample review", "executionPath": "SIDECAR",
    }
