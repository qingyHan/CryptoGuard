"""读取 Java 归属的资金费率与期现基差事实。

生产路径只访问 Java 的 ClickHouse 历史端点。交易所连接器、重试和来源鉴别属于
Java 采集边界；Sidecar 在没有历史样本时返回明确的不可用状态，不偷偷改查当前行情。
"""

from __future__ import annotations

from math import isfinite
from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


def to_futures_symbol(symbol: str) -> str:
    """将业务标的标准化为交易所连接器使用的紧凑形式。"""
    if not symbol:
        return ""
    return symbol.replace("-", "").replace("_", "").replace("/", "").upper()


class QueryFundingRateTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="query_funding_rate",
            description=(
                "Read the canonical funding-rate and futures-spot basis history for a symbol "
                "from the Java data service. Missing history is reported as unavailable."
            ),
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {
                        "type": "string",
                        "minLength": 1,
                        "maxLength": 32,
                        "pattern": "[A-Za-z0-9][A-Za-z0-9._-]*",
                        "description": "Normalized symbol, e.g. BTC-USDT",
                    }
                },
                "required": ["symbol"],
                "additionalProperties": False,
            },
            output_schema={"type": "object", "additionalProperties": True},
            cost_tokens_estimate=0,
            latency_p95_ms=300,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        symbol = str(args.get("symbol") or "").strip().upper()
        if not symbol:
            raise ValueError("symbol is required")
        exchange_symbol = to_futures_symbol(symbol)
        try:
            history = await get_java_client().get_funding_rate_history(
                symbol=symbol, hours=168, limit=168
            )
            latest = history.get("latest") if isinstance(history, dict) else None
            if isinstance(latest, dict) and latest:
                return self._shape_history(symbol, history, latest)
            reason = "JAVA_HISTORY_NO_SAMPLE"
        except ValueError:
            reason = "JAVA_HISTORY_INVALID"
        except Exception as exc:  # noqa: BLE001 - 事实工具只返回安全的不可用状态
            reason = "JAVA_HISTORY_UNAVAILABLE"
            # 不向模型暴露 Java 地址、SQL、凭据或异常原文。
            del exc

        return {
            "symbol": symbol,
            "exchange_symbol": exchange_symbol,
            "available": False,
            "source": "java-clickhouse/dws_funding_rate_1h",
            "provenance": "UNKNOWN",
            "history": [],
            "history_count": 0,
            "fallback_reason": reason,
            "data_missing_reason": "funding_history_unavailable",
        }

    @staticmethod
    def _shape_history(
        symbol: str, history_payload: dict[str, Any], latest: dict[str, Any]
    ) -> dict[str, Any]:
        def number(value: Any) -> float | None:
            if isinstance(value, bool):
                return None
            try:
                parsed = float(value)
                return parsed if isfinite(parsed) else None
            except (TypeError, ValueError, OverflowError):
                return None

        funding_rate = number(latest.get("fundingRate"))
        annualized_rate = number(latest.get("annualizedRate"))
        mark_price = number(latest.get("markPrice"))
        index_price = number(latest.get("indexPrice"))
        basis = number(latest.get("basis"))
        basis_rate = number(latest.get("basisRate"))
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
            or type(interval_hours) is not int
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
            "funding_rate_pct": funding_rate * 100,
            "funding_rate_annualized_pct": annualized_rate * 100,
            "mark_price": mark_price,
            "index_price": index_price,
            "basis": basis,
            "basis_pct": basis_rate * 100,
            "next_funding_time": latest.get("nextFundingTime"),
            "as_of": latest.get("observedAt"),
            "source": "java-clickhouse/dws_funding_rate_1h",
            # Java 必须声明来源；缺少声明时保持 UNKNOWN，不能把历史快照升级为观测事实。
            "provenance": history_payload.get("provenance", "UNKNOWN"),
            "history": safe_rows,
            "history_count": len(safe_rows),
            "fallback_reason": None,
        }
