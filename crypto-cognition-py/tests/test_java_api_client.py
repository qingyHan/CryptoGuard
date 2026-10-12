"""验证 Python→Java HTTP 边界的路径与协议失败语义。"""

from __future__ import annotations

import json
from pathlib import Path

import httpx
import pytest

from crypto_cognition_sidecar.agent.contracts import ChatStep
from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator
from crypto_cognition_sidecar.agent.tool_registry import ToolRegistry
from crypto_cognition_sidecar.integrations.java_api.client import JavaApiClient, JavaApiError


@pytest.fixture
def arbitrage_envelope():
    fixture = (
        Path(__file__).resolve().parents[2]
        / "crypto-api-service/src/test/resources/contracts/arbitrage-evidence.json"
    )
    return json.loads(fixture.read_text(encoding="utf-8"))


@pytest.mark.asyncio
async def test_shared_java_arbitrage_contract_reaches_the_agent_without_reconstruction(
    monkeypatch, arbitrage_envelope
):
    envelope = arbitrage_envelope
    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(lambda request: httpx.Response(200, json=envelope)),
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_arbitrage.get_java_client", lambda: client
    )
    try:
        observation = await ToolRegistry().dispatch(
            "query_arbitrage_events", {"symbol": "BTC-USDT"}
        )
        assert observation.success, observation.error
        assert observation.result == envelope
        step = ChatStep(
            step_index=0,
            action_name=observation.tool_name,
            action_input={"symbol": "BTC-USDT"},
            observation=AgentOrchestrator._observation_payload(observation),
        )
        assert AgentOrchestrator._has_project_evidence([step], "BTC-USDT", "套利")
        assert step.observation["events"] == envelope["events"]
        assert step.observation["source"] == envelope["source"]
    finally:
        await client.close()


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "module,tool,args,collection",
    [
        ("query_kline", "query_kline", {"symbol": "BTC-USDT"}, "klines"),
        ("query_alerts", "query_alerts", {"symbol": "BTC-USDT"}, "alerts"),
        ("query_arbitrage", "query_arbitrage_events", {"symbol": "BTC-USDT"}, "events"),
        ("query_dq_suspect_events", "query_dq_suspect_events", {"symbol": "BTC-USDT"}, "events"),
        (
            "fetch_onchain",
            "fetch_onchain_near",
            {"symbol": "BTC-USDT", "ts": "2026-09-17T00:00:00Z"},
            "events",
        ),
        ("recall_cases", "recall_similar_cases", {"event_id": "case-1"}, "cases"),
    ],
)
async def test_collection_tools_preserve_the_http_evidence_envelope(
    monkeypatch, module, tool, args, collection
):
    envelope = {
        collection: [{"symbol": "BTC-USDT", "value": 0}],
        "count": 1,
        "source": "contract-test",
        "provenance": "DERIVED",
        "observedAt": "2026-09-17T00:00:00Z",
        "availableAt": None,
        "quality": "NOT_ASSESSED",
        "representation": "source-owned-v1",
    }
    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(lambda request: httpx.Response(200, json=envelope)),
    )
    monkeypatch.setattr(
        f"crypto_cognition_sidecar.agent.tools.{module}.get_java_client", lambda: client
    )
    try:
        observation = await ToolRegistry().dispatch(tool, args)
        assert observation.success, observation.error
        assert observation.result == envelope
    finally:
        await client.close()


@pytest.mark.asyncio
async def test_internal_callback_does_not_use_system_proxy(monkeypatch):
    original = httpx.AsyncClient
    options = {}

    def create_client(**kwargs):
        options.update(kwargs)
        return original(**kwargs)

    monkeypatch.setattr(httpx, "AsyncClient", create_client)
    client = JavaApiClient()
    try:
        await client._ensure()
        assert options["trust_env"] is False
    finally:
        await client.close()


@pytest.mark.asyncio
async def test_alert_id_is_encoded_as_one_path_segment():
    observed_raw_paths: list[bytes] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        observed_raw_paths.append(request.url.raw_path)
        return httpx.Response(404, json={"detail": "missing"})

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    try:
        result = await client.get_alert_by_id("../../ops/runtime")
    finally:
        await client.close()

    assert result is None
    assert observed_raw_paths == [b"/api/internal/alert/..%2F..%2Fops%2Fruntime"]


@pytest.mark.asyncio
async def test_invalid_java_json_is_translated_to_boundary_error():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200, content=b"not-json", headers={"content-type": "application/json"}
        )

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    try:
        with pytest.raises(JavaApiError) as error:
            await client.get_ops_runtime()
    finally:
        await client.close()

    assert error.value.status == 502
    assert error.value.detail == "invalid JSON response"


@pytest.mark.asyncio
async def test_success_http_status_with_unavailable_envelope_is_boundary_error():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "klines": [],
                "count": 0,
                "error": "internal_data_unavailable",
                "errorType": "CLICKHOUSE_UNAVAILABLE",
            },
        )

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    try:
        with pytest.raises(JavaApiError) as error:
            await client.get_kline("BTC-USDT")
    finally:
        await client.close()

    assert error.value.status == 503
    assert error.value.detail == "internal_data_unavailable:CLICKHOUSE_UNAVAILABLE"
