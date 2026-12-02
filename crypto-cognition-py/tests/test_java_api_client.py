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


@pytest.fixture
def outcome_envelope():
    fixture = (
        Path(__file__).resolve().parents[2]
        / "crypto-api-service/src/test/resources/contracts/model-outcome-statistics.json"
    )
    return json.loads(fixture.read_text(encoding="utf-8"))


@pytest.fixture
def feature_envelope():
    fixture = (
        Path(__file__).resolve().parents[2]
        / "crypto-api-service/src/test/resources/contracts/feature-snapshot.json"
    )
    return json.loads(fixture.read_text(encoding="utf-8"))


@pytest.fixture
def saved_case_envelope():
    path = Path(__file__).resolve().parents[2] / "tests/fixtures/case-recall.json"
    return json.loads(path.read_text(encoding="utf-8"))


@pytest.mark.asyncio
async def test_saved_case_contract_reaches_the_tool_without_recomputing_its_facts(
    monkeypatch, saved_case_envelope
):
    def respond(request):
        assert request.method == "POST"
        assert request.url.path == "/api/internal/cases/recall"
        assert json.loads(request.content) == {"eventId": "anchor-1", "eventRevision": 1, "k": 5}
        return httpx.Response(200, json=saved_case_envelope)

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test", transport=httpx.MockTransport(respond)
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.recall_cases.get_java_client", lambda: client
    )
    try:
        observation = await ToolRegistry().dispatch(
            "recall_similar_cases", {"event_id": "anchor-1", "event_revision": 1, "k": 5}
        )
        assert observation.success, observation.error
        assert observation.result == saved_case_envelope
        assert (
            AgentOrchestrator._observation_payload(observation)["cases"]
            == saved_case_envelope["cases"]
        )
    finally:
        await client.close()


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "mismatch",
    [
        "legacy",
        "contract",
        "without_event_time_qualification",
        "event",
        "revision",
        "boolean_revision",
        "not_object",
    ],
)
async def test_case_recall_rejects_a_downgraded_or_different_query_reference(
    saved_case_envelope, mismatch
):
    payload = dict(saved_case_envelope)
    if mismatch == "legacy":
        for key in ("contract_version", "event_id", "event_revision"):
            payload.pop(key)
    elif mismatch == "contract":
        payload["contract_version"] = "case-recall-v1"
    elif mismatch == "without_event_time_qualification":
        payload["contract_version"] = "case-recall-v2"
    elif mismatch == "event":
        payload["event_id"] = "another-event"
    elif mismatch == "revision":
        payload["event_revision"] = 2
    elif mismatch == "boolean_revision":
        payload["event_revision"] = True
    else:
        payload = []
    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(lambda request: httpx.Response(200, json=payload)),
    )
    try:
        with pytest.raises(JavaApiError) as rejected:
            await client.recall_similar_cases("anchor-1", 1)
        assert rejected.value.status == 502
        assert "case_reference_mismatch" in str(rejected.value)
    finally:
        await client.close()


@pytest.fixture
def market_window_envelopes():
    fixture = (
        Path(__file__).resolve().parents[2]
        / "crypto-api-service/src/test/resources/contracts/market-window-evidence.json"
    )
    return json.loads(fixture.read_text(encoding="utf-8"))


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "kind,tool,module,args,params",
    [
        (
            "onchain",
            "fetch_onchain_near",
            "fetch_onchain",
            {"symbol": "BTC-USDT", "ts": "2026-09-17T00:00:00Z", "window_seconds": 300},
            {"symbol": "BTC-USDT", "ts": "2026-09-17T00:00:00Z", "windowSec": "300"},
        ),
        (
            "suspect",
            "query_dq_suspect_events",
            "query_dq_suspect_events",
            {"symbol": "BTC-USDT", "start_ts": "2026-09-17T00:00:00Z"},
            {"symbol": "BTC-USDT", "start": "2026-09-17T00:00:00Z"},
        ),
    ],
)
async def test_market_window_contract_reaches_the_agent_without_unit_or_field_reconstruction(
    monkeypatch, market_window_envelopes, kind, tool, module, args, params
):
    envelope = market_window_envelopes[kind]

    def respond(request):
        assert request.url.path == f"/api/internal/{kind}"
        assert dict(request.url.params) == params
        return httpx.Response(200, json=envelope)

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test", transport=httpx.MockTransport(respond)
    )
    monkeypatch.setattr(
        f"crypto_cognition_sidecar.agent.tools.{module}.get_java_client", lambda: client
    )
    try:
        observation = await ToolRegistry().dispatch(tool, args)
        assert observation.success, observation.error
        assert observation.result == envelope
        assert AgentOrchestrator._observation_payload(observation)["events"] == envelope["events"]
    finally:
        await client.close()


@pytest.mark.asyncio
async def test_feature_snapshot_preserves_java_fact_identity_and_http_aliases(feature_envelope):
    envelope = feature_envelope

    def respond(request):
        assert request.url.path == "/api/internal/feature/snapshot"
        assert dict(request.url.params) == {
            "symbol": "BTC-USDT",
            "ts": "2026-09-16T08:00:00.456Z",
        }
        return httpx.Response(200, json=envelope)

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test", transport=httpx.MockTransport(respond)
    )
    try:
        snapshot = await client.get_feature_snapshot("BTC-USDT", "2026-09-16T08:00:00.456Z")
        assert snapshot == envelope
        assert snapshot["volume"] == 0.0
        assert snapshot["realized_volatility_20"] == 0.0
    finally:
        await client.close()


@pytest.mark.asyncio
@pytest.mark.parametrize("status", [404, 503])
async def test_feature_snapshot_only_treats_missing_fact_as_empty(status):
    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(
            lambda request: httpx.Response(status, json={"error": "unavailable"})
        ),
    )
    try:
        if status == 404:
            assert await client.get_feature_snapshot("BTC-USDT", "2026-09-16T08:00:00Z") is None
        else:
            with pytest.raises(JavaApiError) as rejected:
                await client.get_feature_snapshot("BTC-USDT", "2026-09-16T08:00:00Z")
            assert rejected.value.status == 503
    finally:
        await client.close()


@pytest.mark.asyncio
async def test_java_statistics_serialization_contract_reaches_the_typed_client(outcome_envelope):
    envelope = outcome_envelope
    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(lambda request: httpx.Response(200, json=envelope)),
    )
    try:
        statistics = await client.get_historical_hit_rate("BTC-USDT", "BUY", 30)
        assert statistics is not None
        assert statistics.model_dump(by_alias=True) == envelope["historicalHitRate"]
    finally:
        await client.close()


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "method,error_type,attempts",
    [
        ("GET", httpx.ReadError, 1),
        ("GET", httpx.ReadTimeout, 3),
        ("POST", httpx.ReadError, 1),
        ("POST", httpx.ConnectError, 2),
    ],
)
async def test_java_transport_has_one_failure_contract_and_keeps_its_retry_budget(
    method, error_type, attempts
):
    called = 0

    def fail(request):
        nonlocal called
        called += 1
        raise error_type("synthetic-sensitive-transport-detail", request=request)

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test", transport=httpx.MockTransport(fail)
    )
    try:
        with pytest.raises(JavaApiError) as rejected:
            if method == "GET":
                await client._get("/api/internal/kline")
            else:
                await client._post(
                    "/api/internal/cases/recall", {"eventId": "event-1", "eventRevision": 1, "k": 1}
                )
        assert called == attempts
        assert rejected.value.status == 0
        assert rejected.value.detail == "transport_unavailable"
        assert "synthetic-sensitive-transport-detail" not in str(rejected.value)
    finally:
        await client.close()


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
    "envelope,horizon,expected",
    [
        ({"historicalHitRate": None}, 30, "empty"),
        (
            {
                "historicalHitRate": {
                    "horizonMinutes": 30,
                    "sampleCount": 2,
                    "winRate": 0.0,
                    "averageAlignedReturn": 0.0,
                }
            },
            30,
            "available",
        ),
        (
            {
                "historicalHitRate": {
                    "horizonMinutes": 60,
                    "sampleCount": 2,
                    "winRate": 0.5,
                    "averageAlignedReturn": 0.008,
                }
            },
            60,
            "available",
        ),
        (
            {
                "historicalHitRate": {
                    "horizonMinutes": 60,
                    "sampleCount": 2,
                    "winRate": 0.5,
                    "averageAlignedReturn": 0.008,
                }
            },
            30,
            "invalid",
        ),
        ({}, 30, "invalid"),
        (
            {
                "historicalHitRate": {
                    "horizonMinutes": 30,
                    "sampleCount": 0,
                    "winRate": 0.5,
                    "averageAlignedReturn": 0.0,
                }
            },
            30,
            "invalid",
        ),
        (
            {
                "historicalHitRate": {
                    "horizonMinutes": 30,
                    "sampleCount": 2,
                    "winRate": 2.0,
                    "averageAlignedReturn": 0.0,
                }
            },
            30,
            "invalid",
        ),
        (
            {
                "historicalHitRate": {
                    "horizonMinutes": 30,
                    "sampleCount": 2,
                    "winRate": 0.5,
                    "averageAlignedReturn": "not-a-number",
                }
            },
            30,
            "invalid",
        ),
    ],
)
async def test_history_statistics_http_boundary_preserves_qualification(
    envelope, horizon, expected
):
    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(lambda request: httpx.Response(200, json=envelope)),
    )
    try:
        if expected == "invalid":
            with pytest.raises(JavaApiError) as rejected:
                await client.get_historical_hit_rate("BTC-USDT", "BUY", horizon)
            assert rejected.value.status == 502
        else:
            result = await client.get_historical_hit_rate("BTC-USDT", "BUY", horizon)
            if expected == "empty":
                assert result is None
            else:
                assert result is not None
                assert result.horizon_minutes == horizon
                assert result.sample_count == 2
                assert result.win_rate == envelope["historicalHitRate"]["winRate"]
                assert (
                    result.average_aligned_return
                    == envelope["historicalHitRate"]["averageAlignedReturn"]
                )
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
        (
            "recall_cases",
            "recall_similar_cases",
            {"event_id": "case-1", "event_revision": 1},
            "cases",
        ),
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
    if module == "recall_cases":
        envelope.update(
            contract_version="case-recall-v3",
            event_id=args["event_id"],
            event_revision=args["event_revision"],
        )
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
