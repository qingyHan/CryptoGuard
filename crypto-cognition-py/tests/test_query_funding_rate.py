"""query_funding_rate 工具单测：只允许读取 Java 归属的历史事实。"""

from __future__ import annotations

import pytest

from crypto_cognition_sidecar.agent.tools.query_funding_rate import (
    QueryFundingRateTool,
    to_futures_symbol,
)


def test_to_futures_symbol_normalizes():
    assert to_futures_symbol("BTC-USDT") == "BTCUSDT"
    assert to_futures_symbol("eth_usdt") == "ETHUSDT"
    assert to_futures_symbol("SOL/USDT") == "SOLUSDT"
    assert to_futures_symbol("") == ""


@pytest.mark.asyncio
async def test_production_path_reads_java_hourly_history(monkeypatch):
    class FakeJavaClient:
        async def get_funding_rate_history(self, symbol, hours, limit):
            assert (symbol, hours, limit) == ("BTC-USDT", 168, 168)
            return {
                "provenance": "OBSERVED",
                "latest": {
                    "exchangeSymbol": "BTCUSDT",
                    "fundingIntervalHours": 8,
                    "fundingRate": 0.0001,
                    "annualizedRate": 0.1095,
                    "markPrice": 60100,
                    "indexPrice": 60000,
                    "basis": 100,
                    "basisRate": 0.001666666667,
                    "nextFundingTime": "2026-07-30T16:00:00",
                    "observedAt": "2026-07-30T08:01:00",
                },
                "history": [{"bucketTime": "2026-07-30T08:00:00"}],
            }

    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_funding_rate.get_java_client",
        lambda: FakeJavaClient(),
    )

    result = await QueryFundingRateTool().invoke({"symbol": "BTC-USDT"})

    assert result["source"] == "java-clickhouse/dws_funding_rate_1h"
    assert result["history_count"] == 1
    assert result["funding_interval_hours"] == 8
    assert result["funding_rate_annualized_pct"] == pytest.approx(10.95)
    assert result["basis_pct"] == pytest.approx(0.1666666667)
    assert result["fallback_reason"] is None


@pytest.mark.asyncio
async def test_missing_java_history_is_unavailable_without_external_fallback(monkeypatch):
    class EmptyJavaClient:
        async def get_funding_rate_history(self, symbol, hours, limit):
            return {"provenance": "NO_SAMPLE", "latest": None, "history": []}

    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_funding_rate.get_java_client",
        lambda: EmptyJavaClient(),
    )

    result = await QueryFundingRateTool().invoke({"symbol": "BTC-USDT"})

    assert result["available"] is False
    assert result["fallback_reason"] == "JAVA_HISTORY_NO_SAMPLE"
    assert result["source"] == "java-clickhouse/dws_funding_rate_1h"


@pytest.mark.asyncio
async def test_java_failure_is_unavailable_and_does_not_leak_error(monkeypatch):
    class FailingJavaClient:
        async def get_funding_rate_history(self, symbol, hours, limit):
            raise RuntimeError("secret URL and token must not escape")

    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_funding_rate.get_java_client",
        lambda: FailingJavaClient(),
    )

    result = await QueryFundingRateTool().invoke({"symbol": "BTC-USDT"})

    assert result["available"] is False
    assert result["fallback_reason"] == "JAVA_HISTORY_UNAVAILABLE"
    assert "secret" not in str(result)


@pytest.mark.asyncio
async def test_empty_symbol_raises():
    with pytest.raises(ValueError):
        await QueryFundingRateTool().invoke({"symbol": ""})
