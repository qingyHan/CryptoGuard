from __future__ import annotations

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
