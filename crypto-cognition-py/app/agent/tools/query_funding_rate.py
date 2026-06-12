"""query_funding_rate — 资金费率 + 期现基差（Binance USDⓈ-M 期货公开 REST）

为什么有价值：资金费率是加密永续市场杠杆/情绪最强的单一信号，期现基差（永续
mark 相对现货 index 的溢价）反映多空拥挤度。二者是判断"为什么暴涨/暴跌"的关键
证据，且 8h 结算、REST 拉取即可，无需流式管道。

数据口径（GET /fapi/v1/premiumIndex?symbol=...）：
  - lastFundingRate：上一结算周期资金费率（小数，如 0.0001 = 0.01%/8h）
  - markPrice / indexPrice：永续标记价 / 现货指数价 → basis = (mark-index)/index
  - nextFundingTime：下次结算时间（epoch ms）
本工具只读、纯数据，cost_tokens_estimate=0。
"""
from __future__ import annotations

import logging
from typing import Any, Optional

import httpx

from app.agent.tools.base import AbstractTool, ToolSchema
from app.settings import get_settings

logger = logging.getLogger("app.agent.tools.query_funding_rate")

# 一天 3 个 8h 资金周期；年化 = rate * 3 * 365
_FUNDING_PERIODS_PER_YEAR = 3 * 365


def to_futures_symbol(symbol: str) -> str:
    """BASE-QUOTE(BTC-USDT) / BTC_USDT → Binance 期货 BTCUSDT。"""
    if not symbol:
        return ""
    return symbol.replace("-", "").replace("_", "").replace("/", "").upper()


class QueryFundingRateTool(AbstractTool):
    """可注入 transport 便于单测（不打真实外网）。"""

    def __init__(self, transport: Optional[httpx.AsyncBaseTransport] = None) -> None:
        self._transport = transport

    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="query_funding_rate",
            description=(
                "Get current perpetual funding rate and futures-spot basis for a symbol "
                "(Binance USDⓈ-M). Use to judge leverage/sentiment crowding behind a move."
            ),
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {
                        "type": "string",
                        "description": "Normalized symbol, e.g. BTC-USDT",
                    }
                },
                "required": ["symbol"],
            },
            cost_tokens_estimate=0,
            latency_p95_ms=300,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        symbol = args.get("symbol", "")
        fut_symbol = to_futures_symbol(symbol)
        if not fut_symbol:
            raise ValueError("symbol is required")

        s = get_settings().funding
        client_kwargs: dict[str, Any] = {
            "base_url": s.base_url.rstrip("/"),
            "timeout": httpx.Timeout(s.timeout_seconds),
        }
        if self._transport is not None:
            client_kwargs["transport"] = self._transport

        async with httpx.AsyncClient(**client_kwargs) as client:
            resp = await client.get("/fapi/v1/premiumIndex", params={"symbol": fut_symbol})
            resp.raise_for_status()
            data = resp.json()

        return self._shape(symbol, fut_symbol, data)

    @staticmethod
    def _shape(symbol: str, fut_symbol: str, data: dict[str, Any]) -> dict[str, Any]:
        def _num(key: str) -> Optional[float]:
            v = data.get(key)
            if v is None or v == "":
                return None
            try:
                return float(v)
            except (TypeError, ValueError):
                return None

        funding_rate = _num("lastFundingRate")
        mark = _num("markPrice")
        index = _num("indexPrice")
        basis_abs = (mark - index) if (mark is not None and index is not None) else None
        basis_pct = (basis_abs / index) if (basis_abs is not None and index and index > 0) else None

        return {
            "symbol": symbol,
            "exchange_symbol": fut_symbol,
            "funding_rate": funding_rate,                       # 小数/8h
            "funding_rate_pct": funding_rate * 100 if funding_rate is not None else None,
            "funding_rate_annualized_pct": (
                funding_rate * _FUNDING_PERIODS_PER_YEAR * 100 if funding_rate is not None else None
            ),
            "mark_price": mark,
            "index_price": index,
            "basis": basis_abs,                                 # mark - index
            "basis_pct": basis_pct * 100 if basis_pct is not None else None,
            "next_funding_time": data.get("nextFundingTime"),
            "as_of": data.get("time"),
            "source": "binance-fapi/premiumIndex",
        }
