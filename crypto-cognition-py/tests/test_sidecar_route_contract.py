from __future__ import annotations

import json

import pytest
from fastapi import HTTPException

from crypto_cognition_sidecar.api.contracts import (
    CepCompileRequest,
    MonthlyReviewRequest,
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


@pytest.mark.asyncio
async def test_report_aggregate_preserves_java_camel_case_contract(monkeypatch) -> None:
    class FakeAggregator:
        async def aggregate(self, report_type, analyses, severity_distribution_json):
            assert report_type == "DAILY"
            assert analyses == []
            assert severity_distribution_json == '{"HIGH":1}'
            return {
                "markdownContent": "# Daily report",
                "executiveSummary": "One high-severity event",
            }

    monkeypatch.setattr(cognition, "_report_aggregator", FakeAggregator())

    response = await cognition.aggregate_report(
        ReportAggregateRequest(
            reportType="DAILY",
            analyses=[],
            severityDistributionJson='{"HIGH":1}',
        )
    )

    assert response.model_dump(by_alias=True) == {
        "markdownContent": "# Daily report",
        "executiveSummary": "One high-severity event",
    }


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
            return "# No-sample review"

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

    assert response.model_dump(by_alias=True) == {"reportMarkdown": "# No-sample review"}
