"""验证 Python 独占的诊断策略与结构化输出约束。"""

from __future__ import annotations

import json
from pathlib import Path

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
async def test_data_quality_deterministic_fallback_uses_dominant_count_and_actions(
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
            "schemaVersion": "ops-runtime-evidence-v2",
            "source": "test-runtime",
            "provenance": "OBSERVED",
            "observedAt": 1_700_000_000_000,
            "serviceName": "crypto-api-service",
        },
    )

    response = await OperationsDiagnoser().diagnose(request)

    assert response.suggested_action == "CAPTURE_HEAP_DUMP"
    assert "test-runtime" in captured["user_message"]
    assert "Git" not in captured["user_message"]


_CASES = json.loads(
    (Path(__file__).parent / "fixtures" / "diagnostic_cases.json").read_text(encoding="utf-8")
)


@pytest.mark.parametrize("case", _CASES, ids=lambda case: case["id"])
@pytest.mark.asyncio
async def test_single_owner_rules_fix_diagnostic_behaviour(case, monkeypatch):
    from crypto_cognition_sidecar.llm.errors import LlmUnavailableError

    async def unavailable(**_kwargs):
        raise LlmUnavailableError("synthetic provider outage")

    module = "data_quality" if case["kind"] == "dq" else "operations"
    monkeypatch.setattr(f"crypto_cognition_sidecar.diagnostics.{module}.complete_llm", unavailable)
    if case["kind"] == "dq":
        result = await DataQualityDiagnoser().diagnose(
            DqDiagnoseRequest.model_validate(case["input"])
        )
    else:
        result = await OperationsDiagnoser().diagnose(
            OpsDiagnoseRequest.model_validate(case["input"])
        )
    actual = result.model_dump(by_alias=True)
    for field, expected in case["expected"].items():
        if isinstance(expected, float):
            assert actual[field] == pytest.approx(expected)
        else:
            assert actual[field] == expected
    assert result.execution_path == "DETERMINISTIC_FALLBACK"
    assert result.degraded_reason == "LlmUnavailableError"


@pytest.mark.parametrize(
    "target,observed", [("kafka", "crypto-api-service"), ("crypto-api-service", "kafka")]
)
@pytest.mark.asyncio
async def test_foreign_runtime_metrics_cannot_drive_target_diagnosis(target, observed, monkeypatch):
    async def forbidden(**_kwargs):
        pytest.fail("Unrelated runtime evidence must not be sent to the LLM")

    monkeypatch.setattr("crypto_cognition_sidecar.diagnostics.operations.complete_llm", forbidden)
    result = await OperationsDiagnoser().diagnose(
        OpsDiagnoseRequest(
            serviceName=target,
            cpuUsage=100,
            physicalMemoryUsage=100,
            jvmHeapUsage=100,
            runtimeEvidence={
                "schemaVersion": "ops-runtime-evidence-v2",
                "source": "test-runtime",
                "provenance": "OBSERVED",
                "observedAt": 1710000000000,
                "serviceName": observed,
            },
        )
    )
    assert result.suggested_action == "COLLECT_EVIDENCE"
    assert result.confidence == 0.0
    assert result.degraded_reason == "unverified_runtime_evidence"


@pytest.mark.asyncio
async def test_unobserved_metrics_remain_unknown_with_valid_runtime_identity(monkeypatch):
    captured = {}

    async def unavailable(**kwargs):
        from crypto_cognition_sidecar.llm.errors import LlmUnavailableError

        captured.update(kwargs)
        raise LlmUnavailableError("synthetic provider outage")

    monkeypatch.setattr("crypto_cognition_sidecar.diagnostics.operations.complete_llm", unavailable)
    request = OpsDiagnoseRequest(
        serviceName="crypto-api-service",
        runtimeEvidence={
            "schemaVersion": "ops-runtime-evidence-v2",
            "source": "test-runtime",
            "provenance": "OBSERVED",
            "observedAt": 1710000000000,
            "serviceName": "crypto-api-service",
        },
    )
    assert request.cpu_usage is None and request.jvm_heap_usage is None
    result = await OperationsDiagnoser().diagnose(request)
    assert "CPU=None" in captured["user_message"]
    assert result.suggested_action == "COLLECT_EVIDENCE"
    assert result.confidence == 0.0
