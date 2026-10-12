from __future__ import annotations

import json
from pathlib import Path

import pytest

from crypto_cognition_sidecar.agent.tool_registry import ToolRegistry
from crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot import (
    QueryOrderbookSnapshotTool,
)


class FakeJavaClient:
    def __init__(self, snapshot):
        self.snapshot = snapshot
        self.calls = []

    async def get_orderbook_snapshot(self, symbol: str):
        self.calls.append(symbol)
        return self.snapshot


@pytest.mark.asyncio
async def test_orderbook_tool_returns_observed_snapshot_with_liquidity(monkeypatch):
    client = FakeJavaClient(
        {
            "symbol": "BTC-USDT",
            "bids": [[60_000, 1.5]],
            "asks": [[60_010, 2.0]],
            "basePrice": 60_005,
            "exchange": "binance",
            "timestamp": 1_786_000_000_000,
            "asOf": 1_786_000_000_000,
            "staleness": 120,
            "synthetic": False,
            "provenance": "OBSERVED",
            "liquidity": {"relativeSpread": 0.000166},
            "source": "redis/depth-snapshot/binance",
            "available": True,
            "qualityStatus": "PASSED",
            "qualityScope": "TOP_N_STRUCTURE_AND_REQUEST_TIME",
            "timeSource": "RECEIVED",
            "observedAt": None,
            "receivedAt": "2026-09-19T00:00:00Z",
            "retrievedAt": "2026-09-19T00:00:00.120Z",
            "availableAt": None,
        }
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot.get_java_client",
        lambda: client,
    )

    result = await QueryOrderbookSnapshotTool().invoke({"symbol": "btc-usdt"})

    assert client.calls == ["BTC-USDT"]
    assert result["provenance"] == "OBSERVED"
    assert result["synthetic"] is False
    assert result["liquidity"] == {"relativeSpread": 0.000166}
    assert result["bids"] == [[60_000.0, 1.5]]
    for key in (
        "available",
        "qualityStatus",
        "qualityScope",
        "timeSource",
        "observedAt",
        "receivedAt",
        "retrievedAt",
        "availableAt",
    ):
        assert key in result
        assert result[key] == client.snapshot[key]


@pytest.mark.asyncio
async def test_registry_accepts_complete_orderbook_output(monkeypatch):
    client = FakeJavaClient(
        {
            "symbol": "BTC-USDT",
            "bids": [[60_000, 1.5]],
            "asks": [[60_010, 2.0]],
            "basePrice": 60_005,
            "exchange": "binance",
            "timestamp": 1_786_000_000_000,
            "asOf": 1_786_000_000_000,
            "staleness": 120,
            "synthetic": False,
            "provenance": "OBSERVED",
            "liquidity": {"relativeSpread": 0.000166},
        }
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot.get_java_client",
        lambda: client,
    )

    observation = await ToolRegistry().dispatch("query_orderbook_snapshot", {"symbol": "BTC-USDT"})

    assert observation.success is True
    assert observation.result["provenance"] == "OBSERVED"


@pytest.mark.asyncio
async def test_orderbook_tool_preserves_synthetic_disclosure_and_hides_liquidity(monkeypatch):
    client = FakeJavaClient(
        {
            "symbol": "ETH-USDT",
            "bids": [[3_000, 1]],
            "asks": [[3_001, 1]],
            "synthetic": True,
            "provenance": "SYNTHETIC",
            "liquidity": {"imbalance1pct": 0.9},
        }
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot.get_java_client",
        lambda: client,
    )

    result = await QueryOrderbookSnapshotTool().invoke({"symbol": "ETH-USDT"})

    assert result["provenance"] == "SYNTHETIC"
    assert result["synthetic"] is True
    assert result["liquidity"] is None
    assert result["requested_at"].endswith("Z")


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "snapshot",
    [
        None,
        {
            "symbol": "ETH-USDT",
            "bids": [[1, 1]],
            "asks": [[2, 1]],
            "synthetic": False,
            "provenance": "OBSERVED",
        },
        {
            "symbol": "BTC-USDT",
            "bids": [],
            "asks": [[2, 1]],
            "synthetic": False,
            "provenance": "OBSERVED",
        },
        {
            "symbol": "BTC-USDT",
            "bids": [[1, -1]],
            "asks": [[2, 1]],
            "synthetic": False,
            "provenance": "OBSERVED",
        },
        {
            "symbol": "BTC-USDT",
            "bids": [[1, 1]],
            "asks": [[2, 1]],
            "synthetic": True,
            "provenance": "OBSERVED",
        },
    ],
)
async def test_orderbook_tool_fails_closed_for_invalid_snapshot(monkeypatch, snapshot):
    client = FakeJavaClient(snapshot)
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot.get_java_client",
        lambda: client,
    )

    observation = await QueryOrderbookSnapshotTool().execute({"symbol": "BTC-USDT"})

    assert observation.success is False
    assert observation.error == "ValueError: tool_execution_failed"


@pytest.mark.asyncio
async def test_orderbook_tool_rejects_historical_timestamp_before_java_call(monkeypatch):
    client = FakeJavaClient({})
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot.get_java_client",
        lambda: client,
    )

    observation = await QueryOrderbookSnapshotTool().execute(
        {"symbol": "BTC-USDT", "ts": "2026-08-13T08:00:00Z"}
    )

    assert observation.success is False
    assert client.calls == []


def test_orderbook_tool_schema_is_explicitly_latest_only():
    schema = QueryOrderbookSnapshotTool().schema()

    assert "latest" in schema.description.lower()
    assert "historical snapshots are not available" in schema.description.lower()
    assert "ts" not in schema.input_schema["properties"]
    assert schema.input_schema["additionalProperties"] is False


@pytest.fixture
def orderbook_contract():
    fixture = (
        Path(__file__).resolve().parents[2]
        / "crypto-api-service/src/test/resources/contracts/orderbook-evidence.json"
    )
    return json.loads(fixture.read_text(encoding="utf-8"))


@pytest.mark.asyncio
async def test_java_serialized_contract_survives_registry_and_shared_qualification(
    monkeypatch, orderbook_contract
):
    from crypto_cognition_sidecar.agent.evidence import qualification_reason

    snapshot = orderbook_contract
    client = FakeJavaClient(snapshot)
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot.get_java_client",
        lambda: client,
    )
    observation = await ToolRegistry().dispatch("query_orderbook_snapshot", {"symbol": "BTC-USDT"})
    assert observation.success
    assert all(observation.result[key] == value for key, value in snapshot.items())
    assert qualification_reason("query_orderbook_snapshot", observation.result, "BTC-USDT") is None
    from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator

    frozen = AgentOrchestrator._observation_payload(observation)
    assert frozen["retrievedAt"] == snapshot["retrievedAt"]
    assert qualification_reason("query_orderbook_snapshot", frozen, "BTC-USDT") is None
    for change in (
        {"qualityStatus": "UNKNOWN"},
        {"qualityStatus": "REJECTED"},
        {"timeSource": "UNKNOWN"},
        {"observedAt": None},
        {"available": False},
        {"receivedAt": "2026-09-19T00:00:02Z"},
        {"retrievedAt": "2026-09-19T00:01:00Z"},
        {"anchorAt": "2026-09-18T23:59:59Z"},
        {"availableAt": snapshot["receivedAt"]},
        {"bids": [[102, 1]]},
        {"asks": [[102, 1], [101, 2]]},
        {"timestamp": True},
    ):
        assert (
            qualification_reason(
                "query_orderbook_snapshot", {**observation.result, **change}, "BTC-USDT"
            )
            is not None
        )


@pytest.mark.asyncio
async def test_unavailable_snapshot_preserves_reason_without_levels(monkeypatch):
    snapshot = {
        "symbol": "BTC-USDT",
        "source": "redis/depth-snapshot/binance",
        "provenance": "OBSERVED",
        "synthetic": False,
        "available": False,
        "qualityStatus": "REJECTED",
        "missingReason": "snapshot_after_anchor",
    }
    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot.get_java_client",
        lambda: FakeJavaClient(snapshot),
    )
    observation = await ToolRegistry().dispatch("query_orderbook_snapshot", {"symbol": "BTC-USDT"})
    assert observation.success
    assert observation.result["missingReason"] == "snapshot_after_anchor"
    assert "bids" not in observation.result


def test_oversized_snapshot_is_rejected_not_truncated():
    from crypto_cognition_sidecar.agent.tools.query_orderbook_snapshot import _levels

    with pytest.raises(ValueError):
        _levels([[100, 1]] * 50 + [[False, 1]], "bids")
