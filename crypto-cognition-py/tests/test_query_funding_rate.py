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
async def test_missing_fields_tolerated():
    def handler(_request):
        return httpx.Response(200, content=json.dumps({"symbol": "BTCUSDT"}))

    tool = QueryFundingRateTool(transport=httpx.MockTransport(handler))
    result = await tool.invoke({"symbol": "BTC-USDT"})

    assert result["funding_rate"] is None
    assert result["funding_rate_pct"] is None
    assert result["basis"] is None
    assert result["basis_pct"] is None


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
