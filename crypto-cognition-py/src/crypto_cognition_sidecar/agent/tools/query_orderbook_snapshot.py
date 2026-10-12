"""query_orderbook_snapshot - 读取 Java canonical 盘口快照。"""

from __future__ import annotations

from datetime import UTC, datetime
from math import isfinite
from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class QueryOrderbookSnapshotTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="query_orderbook_snapshot",
            description=(
                "Get the latest real top-N orderbook snapshot. Historical snapshots are not "
                "available; missing or rejected snapshots include an explicit availability reason. "
                "Received time is not exchange event time or historical availability time."
            ),
            input_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string", "description": "e.g. BTC-USDT"},
                },
                "required": ["symbol"],
                "additionalProperties": False,
            },
            output_schema={
                "type": "object",
                "properties": {
                    "symbol": {"type": "string"},
                    "requested_at": {"type": "string"},
                    "bids": {"type": "array"},
                    "asks": {"type": "array"},
                    "base_price": {"type": ["number", "null"]},
                    "exchange": {"type": ["string", "null"]},
                    "timestamp": {"type": ["integer", "number", "string", "null"]},
                    "as_of": {"type": ["integer", "number", "string", "null"]},
                    "staleness_ms": {"type": ["integer", "number", "null"]},
                    "liquidity": {
                        "anyOf": [
                            {"type": "null"},
                            {"type": "object", "additionalProperties": True},
                        ],
                        "additionalProperties": True,
                    },
                    "synthetic": {"type": "boolean"},
                    "source": {"type": "string"},
                    "provenance": {"type": "string", "enum": ["OBSERVED", "SYNTHETIC"]},
                },
                "required": ["symbol", "requested_at", "synthetic", "provenance"],
                "additionalProperties": True,
            },
            cost_tokens_estimate=0,
            latency_p95_ms=80,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        symbol = str(args.get("symbol") or "").strip().upper()
        if not symbol:
            raise ValueError("symbol is required")
        if "ts" in args:
            raise ValueError("historical orderbook snapshots are not available")
        requested_at = datetime.now(UTC).isoformat().replace("+00:00", "Z")
        snapshot = await get_java_client().get_orderbook_snapshot(symbol)
        if not isinstance(snapshot, dict) or not snapshot:
            raise ValueError("orderbook snapshot is unavailable")

        actual_symbol = str(snapshot.get("symbol") or "").strip().upper()
        if actual_symbol != symbol:
            raise ValueError("orderbook snapshot symbol does not match request")
        provenance = str(snapshot.get("provenance") or "").strip().upper()
        synthetic = snapshot.get("synthetic")
        if provenance not in {"OBSERVED", "SYNTHETIC"} or not isinstance(synthetic, bool):
            raise ValueError("orderbook snapshot provenance is invalid")
        if synthetic != (provenance == "SYNTHETIC"):
            raise ValueError("orderbook snapshot provenance is inconsistent")

        # 来源拥有不可用原因和质量/时间元信息；不把缺失盘口补成可用结果。
        if snapshot.get("available") is False:
            return {**snapshot, "requested_at": requested_at}

        bids = _levels(snapshot.get("bids"), "bids")
        asks = _levels(snapshot.get("asks"), "asks")
        if not bids or not asks:
            raise ValueError("orderbook snapshot has no usable levels")

        return {
            **snapshot,
            "symbol": actual_symbol,
            "requested_at": requested_at,
            "bids": bids,
            "asks": asks,
            "base_price": _optional_number(snapshot.get("basePrice")),
            "exchange": snapshot.get("exchange"),
            "timestamp": snapshot.get("timestamp"),
            "as_of": snapshot.get("asOf"),
            "staleness_ms": snapshot.get("staleness"),
            "liquidity": snapshot.get("liquidity") if not synthetic else None,
            "synthetic": synthetic,
            "provenance": provenance,
            "source": snapshot.get("source", "UNKNOWN"),
        }


def _levels(value: Any, name: str) -> list[list[float]]:
    if not isinstance(value, list):
        raise ValueError(f"orderbook snapshot {name} are invalid")
    if len(value) > 50:
        raise ValueError(f"orderbook snapshot {name} exceed the supported depth")
    levels: list[list[float]] = []
    for level in value:
        if not isinstance(level, (list, tuple)) or len(level) != 2:
            raise ValueError(f"orderbook snapshot {name} contain an invalid level")
        price = _required_positive_number(level[0], name)
        quantity = _required_positive_number(level[1], name)
        levels.append([price, quantity])
    return levels


def _required_positive_number(value: Any, name: str) -> float:
    if isinstance(value, bool):
        raise ValueError(f"orderbook snapshot {name} contain a boolean level")
    try:
        number = float(value)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"orderbook snapshot {name} contain a non-numeric level") from exc
    if not isfinite(number) or number <= 0:
        raise ValueError(f"orderbook snapshot {name} contain a non-positive level")
    return number


def _optional_number(value: Any) -> float | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    return number if isfinite(number) and number > 0 else None
