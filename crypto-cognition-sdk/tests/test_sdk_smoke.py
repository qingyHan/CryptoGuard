"""验证 SDK 与 Java 公共 API 信封和路由契约一致。"""

from __future__ import annotations

import json

import httpx
import pytest
import respx

from crypto_cognition_sdk import CognitionAPIError, CognitionClient, CognitionConfigError

BASE = "http://test.local"


def envelope(data: object, *, code: int = 200, message: str = "success") -> dict:
    return {"code": code, "message": message, "data": data, "success": code == 200}


@pytest.fixture(autouse=True)
def isolate_proxy_environment(monkeypatch):
    for name in ("ALL_PROXY", "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY"):
        monkeypatch.delenv(name, raising=False)
        monkeypatch.delenv(name.lower(), raising=False)


def test_config_error_when_base_url_missing(monkeypatch):
    monkeypatch.delenv("CRYPTO_API_BASE_URL", raising=False)
    with pytest.raises(CognitionConfigError):
        CognitionClient()


@pytest.mark.asyncio
async def test_why_uses_public_java_route_and_unwraps_api_response():
    payload = {
        "summary": "卖压占优 [n1]。",
        "drivers": [{"claim": "证据 [n1]", "evidence_ids": ["n1"], "confidence": 0.7}],
        "counter_evidence": [],
        "analogies": [],
    }
    with respx.mock(base_url=BASE) as router:
        route = router.get("/api/cognition/why/alert-1").mock(
            return_value=httpx.Response(200, json=envelope(payload))
        )
        async with CognitionClient(base_url=BASE) as client:
            response = await client.why.explain_alert("alert-1")

    assert route.called
    assert response.summary.startswith("卖压")
    assert response.drivers[0].confidence == pytest.approx(0.7)


@pytest.mark.asyncio
async def test_chat_round_trip_uses_java_contract_and_bearer_token():
    payload = {
        "sessionId": "s1",
        "answer": "风险来自盘口变薄。",
        "steps": [],
        "correlationId": "c1",
        "grounded": True,
        "evidenceCount": 2,
    }
    with respx.mock(base_url=BASE) as router:
        route = router.post("/api/cognition/chat").mock(
            return_value=httpx.Response(200, json=envelope(payload))
        )
        async with CognitionClient(base_url=BASE, access_token="jwt-token") as client:
            response = await client.chat.send(
                "解释风险",
                request_id="sdk-request-0001",
                symbol="BTC-USDT",
            )

    request = route.calls.last.request
    assert request.headers["Authorization"] == "Bearer jwt-token"
    assert "X-Internal-Token" not in request.headers
    body = json.loads(request.read())
    assert body["message"] == "解释风险"
    assert body["symbol"] == "BTC-USDT"
    assert body["requestId"] == "sdk-request-0001"
    assert isinstance(body["sessionId"], str) and len(body["sessionId"]) >= 8
    assert response.answer == "风险来自盘口变薄。"
    assert response.grounded is True


@pytest.mark.asyncio
async def test_cep_diagnostics_sandbox_and_report_routes_match_java_api():
    with respx.mock(base_url=BASE) as router:
        compile_route = router.post("/api/cognition/cep/compile").mock(
            return_value=httpx.Response(200, json=envelope('{"ruleName":"r"}'))
        )
        router.post("/api/cognition/diagnose").mock(
            return_value=httpx.Response(
                200,
                json=envelope(
                    {
                        "cause": "clock_skew",
                        "confidence": 0.9,
                        "suggestedAction": "throttle",
                        "reason": "时钟偏移占主导。",
                        "executionPath": "DETERMINISTIC_FALLBACK",
                        "degradedReason": "LlmUnavailableError",
                    }
                ),
            )
        )
        router.post("/api/cognition/sandbox/replay").mock(
            return_value=httpx.Response(200, json=envelope({"scenarioType": "SYNTHETIC"}))
        )
        router.post("/api/cognition/report/monthly").mock(
            return_value=httpx.Response(200, json=envelope("# 月报"))
        )
        async with CognitionClient(base_url=BASE) as client:
            rule = await client.cep.compile("5 分钟上涨 3%")
            diagnosis = await client.diagnostics.diagnose_data_quality(
                symbol="BTC-USDT",
                source="BINANCE",
                eventTime=1,
                totalCount=5,
                clockSkewCount=2,
                latencySpikeCount=0,
                seqGapCount=0,
                avgDqScore=0.8,
            )
            replay = await client.sandbox.replay("BTC-USDT", "2026-07-01T00:00:00Z")
            report = await client.reports.generate_monthly(2026, 7)

    assert "ruleName" in rule
    assert json.loads(compile_route.calls[0].request.content) == {
        "rule": "5 分钟上涨 3%",
        "symbol": None,
    }
    assert diagnosis.cause == "clock_skew"
    assert diagnosis.execution_path == "DETERMINISTIC_FALLBACK"
    assert diagnosis.degraded_reason == "LlmUnavailableError"
    assert replay["scenarioType"] == "SYNTHETIC"
    assert report == "# 月报"


@pytest.mark.asyncio
async def test_business_error_in_http_200_is_not_treated_as_success():
    with respx.mock(base_url=BASE) as router:
        router.post("/api/cognition/chat").mock(
            return_value=httpx.Response(
                200, json=envelope(None, code=503, message="认知服务不可用")
            )
        )
        async with CognitionClient(base_url=BASE) as client:
            with pytest.raises(CognitionAPIError) as exc_info:
                await client.chat.send("hello", request_id="sdk-request-0002")

    assert exc_info.value.status == 503


@pytest.mark.asyncio
async def test_non_idempotent_post_is_not_retried():
    with respx.mock(base_url=BASE) as router:
        route = router.post("/api/cognition/chat").mock(
            return_value=httpx.Response(503, text="boom")
        )
        async with CognitionClient(base_url=BASE, max_retries=3) as client:
            with pytest.raises(CognitionAPIError):
                await client.chat.send("hello", request_id="sdk-request-0002")

    assert route.call_count == 1


@pytest.mark.asyncio
async def test_invalid_json_response_is_translated_to_sdk_error():
    with respx.mock(base_url=BASE) as router:
        router.get("/api/cognition/chat/sessions").mock(
            return_value=httpx.Response(
                200,
                content=b"not-json",
                headers={"content-type": "application/json"},
            )
        )
        async with CognitionClient(base_url=BASE) as client:
            with pytest.raises(CognitionAPIError) as exc_info:
                await client.chat.list_sessions()

    assert exc_info.value.status == 502


@pytest.mark.asyncio
async def test_invalid_business_code_is_translated_to_sdk_error():
    with respx.mock(base_url=BASE) as router:
        router.get("/api/cognition/chat/sessions").mock(
            return_value=httpx.Response(
                200,
                json={"code": "not-a-number", "message": "bad envelope", "data": []},
            )
        )
        async with CognitionClient(base_url=BASE) as client:
            with pytest.raises(CognitionAPIError) as exc_info:
                await client.chat.list_sessions()

    assert exc_info.value.status == 502


@pytest.mark.asyncio
@pytest.mark.parametrize("operations", [False, True])
async def test_diagnosis_unavailability_is_not_an_empty_success(operations):
    path = "/api/cognition/ops/diagnose" if operations else "/api/cognition/diagnose"
    with respx.mock(base_url=BASE) as router:
        route = router.post(path).mock(
            return_value=httpx.Response(503, json=envelope(None, code=503, message="诊断暂不可用"))
        )
        async with CognitionClient(base_url=BASE) as client:
            with pytest.raises(CognitionAPIError) as failure:
                if operations:
                    await client.diagnostics.diagnose_operations("kafka", "")
                else:
                    await client.diagnostics.diagnose_data_quality(symbol="BTC-USDT")
        assert failure.value.status == 503
        assert route.call_count == 1


def test_operations_diagnosis_keeps_execution_provenance():
    from crypto_cognition_sdk.contracts import OperationsDiagnosis

    response = OperationsDiagnosis.model_validate(
        {
            "cause": "insufficient_runtime_evidence",
            "confidence": 0,
            "suggestedAction": "COLLECT_EVIDENCE",
            "remediationSteps": ["补充目标证据"],
            "executionPath": "DETERMINISTIC_FALLBACK",
            "degradedReason": "LlmUnavailableError",
        }
    )
    assert response.execution_path == "DETERMINISTIC_FALLBACK"
    assert response.degraded_reason == "LlmUnavailableError"
    assert response.confidence == 0
    legacy = OperationsDiagnosis(cause="unknown", confidence=0, suggested_action="COLLECT_EVIDENCE")
    assert legacy.execution_path is None
