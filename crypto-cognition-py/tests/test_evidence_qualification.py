"""证据资格回归：非空返回不等于可用于当前请求的项目事实。"""

from copy import deepcopy

import pytest

from crypto_cognition_sidecar.agent.contracts import ChatStep
from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator
from crypto_cognition_sidecar.agent.tools.base import Observation


def kline_step(**overrides):
    payload = {
        "symbol": "BTC-USDT",
        "source": "canonical-kline",
        "provenance": "DERIVED",
        "klines": [
            {
                "symbol": "BTC-USDT",
                "interval": "1m",
                "open_time": "2026-09-17T00:00:00",
                "open": 99,
                "high": 101,
                "low": 98,
                "close": 100,
                "volume": 0,
            }
        ],
        "count": 1,
        "retrievedAt": "2026-09-17T00:02:00Z",
    }
    payload.update(overrides)
    return ChatStep(
        step_index=0,
        action_name="query_kline",
        action_input={"symbol": "BTC-USDT"},
        observation=payload,
    )


def test_unavailable_source_health_does_not_ground_runtime_claims():
    step = ChatStep(
        step_index=0,
        action_name="query_ops_runtime",
        action_input={},
        observation={
            "source": "internal-api",
            "provenance": "OBSERVED",
            "sourceHealth": {
                "available": False,
                "qualityStatus": "STALE",
                "status": "UNKNOWN",
                "activeSymbols": 10,
                "globalCoverage": 1.0,
            },
        },
    )
    assert not AgentOrchestrator._has_project_evidence([step], "BTC-USDT")


@pytest.mark.parametrize(
    "rejected",
    [
        {"available": False},
        {"available": "false"},
        {"available": 0},
        {"available": None},
        {"synthetic": "true"},
        {"synthetic": 1},
        {"synthetic": None},
        {"error": "offline"},
        {"synthetic": True},
        {"provenance": "UNKNOWN"},
        {"child": {"available": False}},
    ],
)
def test_mixed_runtime_does_not_promote_rejected_siblings_to_facts(rejected):
    payload = {
        "source": "java-monitor-internal",
        "provenance": "OBSERVED",
        "releaseGate": {"status": "PASS"},
        "sourceHealth": {"status": "HEALTHY", "globalCoverage": 1.0, **rejected},
    }
    original = deepcopy(payload)
    step = ChatStep(
        step_index=0, action_name="query_ops_runtime", action_input={}, observation=payload
    )
    assert AgentOrchestrator._has_project_evidence([step], "BTC-USDT")
    assert "sourceHealth=HEALTHY" not in AgentOrchestrator._summarize_evidence([step])
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_ops_runtime", success=True, result=payload)
    )
    assert normalized["releaseGate"] == {"status": "PASS"}
    assert normalized["sourceHealth"]["available"] is False
    assert "globalCoverage" not in normalized["sourceHealth"]
    assert normalized["sourceHealth"]["status"] == "UNKNOWN"
    assert "globalCoverage" not in AgentOrchestrator._observation_message(normalized)
    assert payload == original


@pytest.mark.parametrize(
    "overrides",
    [
        {"provenance": "SYNTHETIC"},
        {"provenance": "UNKNOWN"},
        {"provenance": None},
        {"provenance": ["OBSERVED"]},
        {"source": ""},
        {"synthetic": True},
        {"available": False},
        {"error": "source_unavailable"},
        {"count": True},
        {"count": 2},
        {"count": 1, "klines": []},
        {"klines": [{}]},
        {"klines": [{"symbol": "BTC-USDT", "observedAt": "2026-09-17T00:00:00Z"}]},
        {"klines": [{"close": True}]},
        {"klines": [{"close": float("nan")}]},
        {"klines": [{"close": float("inf")}]},
        {"klines": [{"close": "1_000"}]},
        {"klines": [{"symbol": "ETH-USDT", "close": 100}]},
        {"klines": [{"symbol": "BTC-USDT", "close": 100, "provenance": "SYNTHETIC"}]},
        {"klines": [{"symbol": "BTC-USDT", "close": 100, "error": "invalid"}]},
    ],
)
def test_ineligible_payload_cannot_ground_or_render(overrides):
    step = kline_step(**overrides)
    assert not AgentOrchestrator._has_project_evidence([step], "BTC-USDT")
    assert AgentOrchestrator._project_evidence_count([step], "BTC-USDT") == 0
    assert AgentOrchestrator._synthesize_view_spec([step], "BTC-USDT") is None


def test_provenance_is_owned_by_the_source_not_inferred_from_tool_name():
    source = {"klines": [{"close": 100}], "count": 1}
    original = deepcopy(source)
    result = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=source)
    )
    assert result["provenance"] == "UNKNOWN"
    assert result.get("source") in (None, "UNKNOWN")
    assert result["retrievedAt"]
    assert source == original


def test_qualified_payload_is_preserved_and_can_render():
    step = kline_step()
    assert AgentOrchestrator._has_project_evidence([step], "BTC-USDT")
    assert (
        AgentOrchestrator._synthesize_view_spec([step], "BTC-USDT")["data"]["klines"]
        == step.observation["klines"]
    )


@pytest.mark.parametrize("field", ["available", "synthetic"])
@pytest.mark.parametrize("value", ["false", "true", 0, 1, None, [], {}])
def test_malformed_flags_do_not_ground_render_or_reach_model(field, value):
    step = kline_step(**{field: value})
    assert not AgentOrchestrator._has_project_evidence([step], "BTC-USDT")
    assert AgentOrchestrator._synthesize_view_spec([step], "BTC-USDT") is None
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=step.observation), "BTC-USDT"
    )
    assert normalized["reason"] == "invalid_flags"
    assert "klines" not in normalized


def test_explicit_valid_boolean_flags_preserve_facts():
    step = kline_step(available=True, synthetic=False)
    assert AgentOrchestrator._has_project_evidence([step], "BTC-USDT")


@pytest.mark.parametrize("tool", sorted(AgentOrchestrator.PROJECT_EVIDENCE_ACTIONS))
def test_rejected_project_tools_never_expose_raw_values_to_model(tool):
    raw = {
        "source": "test-source",
        "provenance": "SYNTHETIC",
        "score": 0.99,
        "funding_rate": 123,
        "secret_measurement": "must-not-reach-model",
    }
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name=tool, success=True, result=raw), "BTC-USDT"
    )
    assert "error" in normalized
    assert "must-not-reach-model" not in AgentOrchestrator._observation_message(normalized)
    assert "score" not in normalized
    assert raw["secret_measurement"] == "must-not-reach-model"


@pytest.mark.parametrize("payload", [[], [123], "unexpected", 123])
def test_non_object_project_payload_is_rejected_before_model_context(payload):
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_alerts", success=True, result=payload), "BTC-USDT"
    )
    assert isinstance(normalized, dict)
    assert normalized["error"] == "unqualified_project_evidence"


def test_runtime_envelope_with_malformed_availability_cannot_expose_healthy_children():
    payload = {
        "available": "false",
        "source": "java-monitor-internal",
        "provenance": "OBSERVED",
        "releaseGate": {"status": "PASS"},
    }
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_ops_runtime", success=True, result=payload)
    )
    assert normalized["available"] is False
    assert normalized["missingReason"] == "invalid_flags"
    assert "releaseGate" not in normalized
    assert payload["releaseGate"] == {"status": "PASS"}


@pytest.mark.parametrize(
    "changes",
    [
        {"open": None},
        {"high": 99},
        {"low": 100},
        {"volume": -1},
        {"volume": None},
        {"open_time": None},
        {"open_time": "2026-02-30T00:00:00"},
        {"open_time": "2026-09-18T00:00:00"},
        {"open_time": "2026-09-17"},
        {"interval": None},
        {"interval": "4h"},
        {"interval": ["1m"]},
    ],
)
def test_invalid_kline_cannot_ground_render_or_reach_model(changes):
    step = kline_step()
    step.observation["klines"][0].update(changes)
    assert not AgentOrchestrator._has_project_evidence([step], "BTC-USDT")
    assert AgentOrchestrator._synthesize_view_spec([step], "BTC-USDT") is None
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=step.observation)
    )
    assert normalized["error"] == "unqualified_kline_evidence"
    assert "klines" not in normalized


def test_duplicate_and_offset_equivalent_kline_times_are_rejected():
    step = kline_step()
    row = deepcopy(step.observation["klines"][0])
    row["open_time"] = "2026-09-17T08:00:00+08:00"
    step.observation["klines"].append(row)
    step.observation["count"] = 2
    assert not AgentOrchestrator._has_project_evidence([step], "BTC-USDT")


def test_explicit_empty_kline_is_preserved_without_becoming_a_tool_error():
    source = kline_step(klines=[], count=0).observation
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=source)
    )
    assert normalized == source
    assert "error" not in normalized


def test_wrong_symbol_kline_is_removed_before_model_context():
    source = kline_step().observation
    source["klines"][0]["symbol"] = "ETH-USDT"
    normalized = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=source), "BTC-USDT"
    )
    assert normalized["reason"] == "invalid_scope_or_payload"
    assert "klines" not in normalized


@pytest.mark.parametrize("retrieved", [None, "2026-09-17T00:02:00", "invalid"])
def test_missing_or_ambiguous_read_time_cannot_qualify_kline(retrieved):
    assert not AgentOrchestrator._has_project_evidence(
        [kline_step(retrievedAt=retrieved)], "BTC-USDT"
    )


@pytest.mark.parametrize(
    ("interval", "stored_close", "just_before_end", "bucket_end"),
    [
        ("1m", "00:00:59", "00:00:59.999", "00:01:00"),
        ("5m", "00:04:59", "00:04:59.999", "00:05:00"),
    ],
)
def test_kline_requires_the_exclusive_bucket_end_at_retrieval(
    interval, stored_close, just_before_end, bucket_end
):
    step = kline_step()
    row = step.observation["klines"][0]
    row.update(interval=interval, close_time=f"2026-09-17T{stored_close}")
    for too_early in (stored_close, just_before_end):
        step.observation["retrievedAt"] = f"2026-09-17T{too_early}Z"
        rejected = AgentOrchestrator._observation_payload(
            Observation(tool_name="query_kline", success=True, result=step.observation)
        )
        assert rejected["reason"] == "unqualified_time"
        assert "klines" not in rejected
    step.observation["retrievedAt"] = f"2026-09-17T{bucket_end}Z"
    assert AgentOrchestrator._has_project_evidence([step], "BTC-USDT")


def test_kline_without_interval_cannot_be_qualified():
    step = kline_step()
    del step.observation["klines"][0]["interval"]
    assert not AgentOrchestrator._has_project_evidence([step], "BTC-USDT")


def test_unqualified_data_is_not_presented_as_observed_facts():
    step = kline_step(provenance="SYNTHETIC")
    summary = AgentOrchestrator._summarize_evidence([step])
    assert "K线 1 条" not in summary
    assert "证据未通过" in summary
    assert "仅返回项目工具已观测数据" not in AgentOrchestrator._facts_only_answer(
        "行情", "BTC-USDT", [step]
    )


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "overrides", [{"provenance": "SYNTHETIC"}, {"klines": [{"symbol": "ETH-USDT", "close": 100}]}]
)
async def test_stream_and_facts_mode_share_the_same_qualification(overrides):
    class Registry:
        def as_openai_tools(self):
            return []

        async def dispatch(self, name, args):
            return Observation(
                tool_name=name, success=True, result=kline_step(**overrides).observation
            )

    events = []

    async def emit(name, payload):
        events.append((name, payload))

    response = await AgentOrchestrator(registry=Registry()).run(
        "s", "BTC-USDT", "行情", mode="facts_only", on_event=emit
    )
    assert not response.grounded
    assert response.evidence_count == 0
    assert response.view_spec is None
    assert response.data_missing_reason == "project_evidence_unqualified"
    assert not any(name == "evidence" for name, _ in events)


@pytest.mark.parametrize("value", [True, False, float("inf"), float("nan"), "Infinity"])
def test_funding_and_orderbook_do_not_turn_invalid_numbers_into_facts(value):
    from crypto_cognition_sidecar.agent.tools.query_funding_rate import QueryFundingRateTool
    from crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot import _levels

    with pytest.raises(ValueError):
        _levels([[value, 1]], "bids")
    latest = {
        "fundingRate": value,
        "annualizedRate": 0,
        "markPrice": 100,
        "indexPrice": 100,
        "basis": 0,
        "basisRate": 0,
        "fundingIntervalHours": 8,
        "observedAt": "2026-09-17T00:00:00Z",
    }
    with pytest.raises(ValueError):
        QueryFundingRateTool._shape_history("BTC-USDT", {}, latest)
