"""query_funding_rate 工具单测 — 用 httpx.MockTransport 拦截，不打真实外网。"""

from __future__ import annotations

import json

import httpx
import pytest

from crypto_cognition_sidecar.agent.tools.query_funding_rate import (
    QueryFundingRateTool,
    to_futures_symbol,
)


def _mock_transport(captured: dict):
    def handler(request: httpx.Request) -> httpx.Response:
        captured["url"] = str(request.url)
        captured["symbol_param"] = request.url.params.get("symbol")
        body = {
            "symbol": "BTCUSDT",
            "markPrice": "60100.0",
            "indexPrice": "60000.0",
            "lastFundingRate": "0.0001",  # 每 8 小时 0.01%。
            "nextFundingTime": 1717000000000,
            "time": 1716999000000,
        }
        return httpx.Response(200, content=json.dumps(body))

    return httpx.MockTransport(handler)


def test_to_futures_symbol_normalizes():
    assert to_futures_symbol("BTC-USDT") == "BTCUSDT"
    assert to_futures_symbol("eth_usdt") == "ETHUSDT"
    assert to_futures_symbol("SOL/USDT") == "SOLUSDT"
    assert to_futures_symbol("") == ""


@pytest.mark.asyncio
async def test_funding_rate_and_basis_computed():
    captured: dict = {}
    tool = QueryFundingRateTool(transport=_mock_transport(captured))

    result = await tool.invoke({"symbol": "BTC-USDT"})

    # 请求用归一化后的期货 symbol
    assert captured["symbol_param"] == "BTCUSDT"
    assert "/fapi/v1/premiumIndex" in captured["url"]

    assert result["symbol"] == "BTC-USDT"
    assert result["exchange_symbol"] == "BTCUSDT"
    assert result["funding_rate"] == pytest.approx(0.0001)
    assert result["funding_rate_pct"] == pytest.approx(0.01)
    # 年化 = 0.0001 * 3 * 365 * 100 = 10.95%
    assert result["funding_rate_annualized_pct"] == pytest.approx(10.95)
    # 基差 = 60100 - 60000 = 100；基差比例 = 100/60000*100 ≈ 0.16667%。
    assert result["basis"] == pytest.approx(100.0)
    assert result["basis_pct"] == pytest.approx(0.1666667, rel=1e-4)
    assert result["next_funding_time"] == 1717000000000


@pytest.mark.asyncio
async def test_missing_required_fields_fail_closed():
    def handler(_request):
        return httpx.Response(200, content=json.dumps({"symbol": "BTCUSDT"}))

    tool = QueryFundingRateTool(transport=httpx.MockTransport(handler))
    with pytest.raises(ValueError, match="lastFundingRate"):
        await tool.invoke({"symbol": "BTC-USDT"})


@pytest.mark.asyncio
async def test_empty_symbol_raises():
    tool = QueryFundingRateTool(
        transport=httpx.MockTransport(lambda r: httpx.Response(200, content="{}"))
    )
    with pytest.raises(ValueError):
        await tool.invoke({"symbol": ""})


@pytest.mark.asyncio
async def test_execute_wraps_http_error_as_failed_observation():
    def handler(_request):
        return httpx.Response(500, content="boom")

    tool = QueryFundingRateTool(transport=httpx.MockTransport(handler))
    obs = await tool.execute({"symbol": "BTC-USDT"})  # execute = 带异常包装的安全入口
    assert obs.success is False
    assert obs.tool_name == "query_funding_rate"


@pytest.mark.asyncio
async def test_production_path_prefers_java_hourly_history(monkeypatch):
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
async def test_empty_java_history_falls_back_with_truthful_reason(monkeypatch):
    class EmptyJavaClient:
        async def get_funding_rate_history(self, symbol, hours, limit):
            return {"provenance": "NO_SAMPLE", "latest": None, "history": []}

    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.tools.query_funding_rate.get_java_client",
        lambda: EmptyJavaClient(),
    )
    tool = QueryFundingRateTool()

    class FakeClient:
        async def __aenter__(self):
            return self

        async def __aexit__(self, *_args):
            return None

        async def get(self, _path, params):
            return httpx.Response(
                200,
                request=httpx.Request("GET", "https://funding.test"),
                json={
                    "symbol": "BTCUSDT",
                    "markPrice": "60100",
                    "indexPrice": "60000",
                    "lastFundingRate": "0.0001",
                    "time": 1716999000000,
                },
            )

    monkeypatch.setattr(httpx, "AsyncClient", lambda **_kwargs: FakeClient())

    result = await tool.invoke({"symbol": "BTC-USDT"})

    assert result["fallback_reason"] == "JAVA_HISTORY_NO_SAMPLE"


@pytest.mark.asyncio
async def test_public_source_symbol_mismatch_fails_closed():
    def handler(_request):
        return httpx.Response(
            200,
            json={
                "symbol": "ETHUSDT",
                "markPrice": "60100",
                "indexPrice": "60000",
                "lastFundingRate": "0.0001",
                "time": 1716999000000,
            },
        )

    tool = QueryFundingRateTool(transport=httpx.MockTransport(handler))

    with pytest.raises(ValueError, match="symbol"):
        await tool.invoke({"symbol": "BTC-USDT"})
