"""验证 Python 独占的诊断策略与结构化输出约束。"""

from __future__ import annotations

import pytest
from pydantic import ValidationError

from crypto_cognition_sidecar.api.contracts import DqDiagnoseRequest, OpsDiagnoseRequest
from crypto_cognition_sidecar.diagnostics import DataQualityDiagnoser, OperationsDiagnoser


@pytest.mark.asyncio
async def test_data_quality_diagnosis_returns_controlled_vocabulary(monkeypatch):
    class Response:
        content = (
            '{"cause":"seq_gap","confidence":0.8,'
            '"suggestedAction":"quarantine","reason":"序列号不连续。"}'
        )

    async def fake_complete(**kwargs):
        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.diagnostics.data_quality.complete_llm", fake_complete
    )
    request = DqDiagnoseRequest(
        symbol="BTC-USDT",
        source="BINANCE",
        eventTime=1_700_000_000_000,
        totalCount=10,
        clockSkewCount=0,
        latencySpikeCount=0,
        seqGapCount=2,
        avgDqScore=0.8,
    )

    response = await DataQualityDiagnoser().diagnose(request)

    assert response.cause == "seq_gap"
    assert response.suggested_action == "quarantine"


@pytest.mark.asyncio
async def test_data_quality_diagnosis_falls_back_for_uncontrolled_model_action(monkeypatch):
    class Response:
        content = (
            '{"cause":"restart_everything","confidence":4.2,'
            '"suggestedAction":"delete_cluster","reason":"越界输出"}'
        )

    async def fake_complete(**kwargs):
        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.diagnostics.data_quality.complete_llm", fake_complete
    )
    request = DqDiagnoseRequest(
        symbol="BTC-USDT",
        source="BINANCE",
        eventTime=1_700_000_000_000,
        totalCount=1,
        clockSkewCount=0,
        latencySpikeCount=0,
        seqGapCount=0,
        avgDqScore=1.0,
    )

    response = await DataQualityDiagnoser().diagnose(request)

    assert response.cause == "unknown"
    assert response.suggested_action == "ignore"
    assert response.confidence == 0.0
    assert response.execution_path == "DETERMINISTIC_FALLBACK"


@pytest.mark.asyncio
async def test_data_quality_deterministic_fallback_matches_java_dominant_count_and_actions(
    monkeypatch,
):
    from crypto_cognition_sidecar.llm.errors import LlmUnavailableError

    async def fail_complete(**kwargs):
        raise LlmUnavailableError("no provider")

    monkeypatch.setattr(
        "crypto_cognition_sidecar.diagnostics.data_quality.complete_llm", fail_complete
    )

    dominant_low_dq = await DataQualityDiagnoser().diagnose(
        DqDiagnoseRequest(
            symbol="BTC-USDT",
            source="BINANCE",
            eventTime=1_700_000_000_000,
            totalCount=100,
            clockSkewCount=0,
            latencySpikeCount=0,
            seqGapCount=0,
            lowDqScoreCount=99,
            invalidPayloadCount=1,
            avgDqScore=0.2,
        )
    )
    assert dominant_low_dq.cause == "low_dq_score"
    assert dominant_low_dq.suggested_action == "quarantine"
    assert dominant_low_dq.execution_path == "DETERMINISTIC_FALLBACK"
    assert dominant_low_dq.degraded_reason == "LlmUnavailableError"

    latency_only = await DataQualityDiagnoser().diagnose(
        DqDiagnoseRequest(
            symbol="BTC-USDT",
            source="BINANCE",
            eventTime=1_700_000_000_000,
            totalCount=10,
            clockSkewCount=0,
            latencySpikeCount=3,
            seqGapCount=0,
            avgDqScore=0.8,
        )
    )
    assert latency_only.cause == "latency_spike"
    assert latency_only.suggested_action == "warn"
    assert latency_only.execution_path == "DETERMINISTIC_FALLBACK"


@pytest.mark.asyncio
async def test_data_quality_diagnosis_accepts_producer_reason_categories(monkeypatch):
    captured: dict = {}

    class Response:
        content = (
            '{"cause":"invalid_payload","confidence":0.95,'
            '"suggestedAction":"quarantine","reason":"价格字段无效。"}'
        )

    async def fake_complete(**kwargs):
        captured.update(kwargs)
        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.diagnostics.data_quality.complete_llm", fake_complete
    )
    request = DqDiagnoseRequest(
        symbol="BTC-USDT",
        source="OKX",
        eventTime=1_700_000_000_000,
        totalCount=2,
        clockSkewCount=0,
        latencySpikeCount=0,
        seqGapCount=0,
        lowDqScoreCount=0,
        invalidPayloadCount=2,
        unknownReasonCount=0,
        avgDqScore=0.0,
        reasonCodes=["INVALID_PRICE"],
    )

    response = await DataQualityDiagnoser().diagnose(request)

    assert response.cause == "invalid_payload"
    assert "非法载荷=2" in captured["user_message"]


def test_data_quality_request_rejects_non_millisecond_time_and_impossible_counts():
    with pytest.raises(ValidationError, match="epoch milliseconds"):
        DqDiagnoseRequest(
            symbol="BTC-USDT",
            source="BINANCE",
            eventTime=1,
            totalCount=1,
            clockSkewCount=0,
            latencySpikeCount=0,
            seqGapCount=0,
            avgDqScore=1.0,
        )

    with pytest.raises(ValidationError, match="exceed total_count"):
        DqDiagnoseRequest(
            symbol="BTC-USDT",
            source="BINANCE",
            eventTime=1_700_000_000_000,
            totalCount=1,
            clockSkewCount=1,
            latencySpikeCount=1,
            seqGapCount=0,
            avgDqScore=1.0,
        )


@pytest.mark.asyncio
async def test_operations_diagnosis_uses_runtime_evidence(monkeypatch):
    captured: dict = {}

    class Response:
        content = (
            '{"cause":"堆使用率过高","confidence":0.9,'
            '"suggestedAction":"CAPTURE_HEAP_DUMP",'
            '"remediationSteps":["先保存堆转储"]}'
        )

    async def fake_complete(**kwargs):
        captured.update(kwargs)
        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.diagnostics.operations.complete_llm", fake_complete
    )
    request = OpsDiagnoseRequest(
        serviceName="crypto-api-service",
        errorMessage="OutOfMemoryError",
        stackTrace="at service.method",
        cpuUsage=50.0,
        physicalMemoryUsage=80.0,
        jvmHeapUsage=95.0,
        runtimeEvidence={
            "source": "test-runtime",
            "provenance": "OBSERVED",
            "observedAt": 1_700_000_000_000,
        },
    )

    response = await OperationsDiagnoser().diagnose(request)

    assert response.suggested_action == "CAPTURE_HEAP_DUMP"
    assert "test-runtime" in captured["user_message"]
    assert "Git" not in captured["user_message"]
