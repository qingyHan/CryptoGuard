"""query_funding_rate — 资金费率 + 期现基差（Binance USDⓈ-M 期货公开 REST）

为什么有价值：资金费率是加密永续市场杠杆/情绪最强的单一信号，期现基差（永续
mark 相对现货 index 的溢价）反映多空拥挤度。二者是判断"为什么暴涨/暴跌"的关键
证据。工具优先读取 Java/ClickHouse 小时历史，历史链路不可用时才降级到 Binance
公共 REST 即时查询。

数据口径（GET /fapi/v1/premiumIndex?symbol=...）：
  - lastFundingRate：上一结算周期资金费率（小数，如 0.0001 = 0.01%/8h）
  - markPrice / indexPrice：永续标记价 / 现货指数价 → basis = (mark-index)/index
  - nextFundingTime：下次结算时间（epoch ms）
本工具只读、纯数据，cost_tokens_estimate=0。
"""

from __future__ import annotations

import logging
from typing import Any

import httpx

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.integrations.java_api import get_java_client

logger = logging.getLogger("crypto_cognition_sidecar.agent.tools.query_funding_rate")


def to_futures_symbol(symbol: str) -> str:
    """BASE-QUOTE(BTC-USDT) / BTC_USDT → Binance 期货 BTCUSDT。"""
    if not symbol:
        return ""
    return symbol.replace("-", "").replace("_", "").replace("/", "").upper()


class QueryFundingRateTool(AbstractTool):
    """可注入 transport 便于单测（不打真实外网）。"""

    def __init__(self, transport: httpx.AsyncBaseTransport | None = None) -> None:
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

        # 注入 transport 表示测试或显式公共接口路径，不触碰 Java 客户端单例。
        fallback_reason: str | None = None
        if self._transport is None:
            try:
                history = await get_java_client().get_funding_rate_history(
                    symbol=symbol, hours=168, limit=168
                )
                latest = history.get("latest") if isinstance(history, dict) else None
                if isinstance(latest, dict) and latest:
                    return self._shape_history(symbol, history, latest)
                fallback_reason = "JAVA_HISTORY_NO_SAMPLE"
            except Exception as exc:  # noqa: BLE001 - 这里是明确的跨运行时降级边界
                fallback_reason = "JAVA_HISTORY_UNAVAILABLE"
                logger.warning(
                    "Java funding history unavailable; fallback to public source: %s",
                    type(exc).__name__,
                )

        result = await self._fetch_public(symbol, fut_symbol)
        result["fallback_reason"] = fallback_reason
        return result

    async def _fetch_public(self, symbol: str, fut_symbol: str) -> dict[str, Any]:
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

        result = self._shape(symbol, fut_symbol, data, s.interval_hours)
        result["provenance"] = "OBSERVED"
        result["history"] = []
        result["history_count"] = 0
        return result

    @staticmethod
    def _shape_history(
        symbol: str, history_payload: dict[str, Any], latest: dict[str, Any]
    ) -> dict[str, Any]:
        def _number(value: Any) -> float | None:
            try:
                return None if value is None or value == "" else float(value)
            except (TypeError, ValueError):
                return None

        funding_rate = _number(latest.get("fundingRate"))
        annualized_rate = _number(latest.get("annualizedRate"))
        mark_price = _number(latest.get("markPrice"))
        index_price = _number(latest.get("indexPrice"))
        basis = _number(latest.get("basis"))
        basis_rate = _number(latest.get("basisRate"))
        interval_hours = latest.get("fundingIntervalHours")
        if (
            funding_rate is None
            or annualized_rate is None
            or mark_price is None
            or index_price is None
            or index_price <= 0
            or mark_price <= 0
            or basis is None
            or basis_rate is None
            or not isinstance(interval_hours, int)
            or not 1 <= interval_hours <= 24
            or not latest.get("observedAt")
        ):
            raise ValueError("Java funding history returned an invalid latest snapshot")
        rows = history_payload.get("history")
        safe_rows = rows if isinstance(rows, list) else []
        return {
            "symbol": symbol,
            "exchange_symbol": latest.get("exchangeSymbol"),
            "funding_rate": funding_rate,
            "funding_interval_hours": interval_hours,
            "funding_rate_pct": funding_rate * 100 if funding_rate is not None else None,
            "funding_rate_annualized_pct": (
                annualized_rate * 100 if annualized_rate is not None else None
            ),
            "mark_price": mark_price,
            "index_price": index_price,
            "basis": basis,
            "basis_pct": basis_rate * 100 if basis_rate is not None else None,
            "next_funding_time": latest.get("nextFundingTime"),
            "as_of": latest.get("observedAt"),
            "source": "java-clickhouse/dws_funding_rate_1h",
            "provenance": history_payload.get("provenance", "OBSERVED"),
            "history": safe_rows,
            "history_count": len(safe_rows),
            "fallback_reason": None,
        }

    @staticmethod
    def _shape(
        symbol: str, fut_symbol: str, data: dict[str, Any], interval_hours: int
    ) -> dict[str, Any]:
        def _required_num(key: str, *, positive: bool = False) -> float:
            v = data.get(key)
            if v is None or v == "":
                raise ValueError(f"funding source missing required field: {key}")
            try:
                parsed = float(v)
            except (TypeError, ValueError):
                raise ValueError(f"funding source field is not numeric: {key}") from None
            if positive and parsed <= 0:
                raise ValueError(f"funding source field must be positive: {key}")
            return parsed

        funding_rate = _required_num("lastFundingRate")
        mark = _required_num("markPrice", positive=True)
        index = _required_num("indexPrice", positive=True)
        if str(data.get("symbol", "")).strip().upper() != fut_symbol:
            raise ValueError("funding source symbol does not match request")
        observed_at = data.get("time")
        if not isinstance(observed_at, int) or observed_at <= 0:
            raise ValueError("funding source missing valid observation time")
        basis_abs = mark - index
        basis_pct = basis_abs / index
        periods_per_year = 24 * 365 / interval_hours

        return {
            "symbol": symbol,
            "exchange_symbol": fut_symbol,
            "funding_rate": funding_rate,
            "funding_interval_hours": interval_hours,
            "funding_rate_pct": funding_rate * 100,
            "funding_rate_annualized_pct": funding_rate * periods_per_year * 100,
            "mark_price": mark,
            "index_price": index,
            "basis": basis_abs,  # 标记价格减指数价格
            "basis_pct": basis_pct * 100,
            "next_funding_time": data.get("nextFundingTime"),
            "as_of": observed_at,
            "source": "binance-fapi/premiumIndex",
        }
