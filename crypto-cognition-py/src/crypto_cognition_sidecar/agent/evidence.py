"""项目事实的结构/来源及盘口读取时刻资格；不替代全局历史时点或逐主张校验。"""

from __future__ import annotations

import math
import re
from datetime import UTC, datetime
from typing import Any, TypeGuard

_COLLECTIONS = {
    "query_kline": "klines",
    "query_alerts": "alerts",
    "query_arbitrage_events": "events",
    "query_dq_suspect_events": "events",
    "fetch_onchain_near": "events",
    "recall_similar_cases": "cases",
}
KLINE_INTERVAL_MINUTES = {"1m": 1, "5m": 5, "15m": 15, "1h": 60}
RUNTIME_SIGNALS = ("releaseGate", "pipeline", "scheduler", "freshness", "sourceHealth")


def qualified_runtime_signal(value: Any) -> bool:
    """子系统独立取得证据资格，不能借用同一次响应中其他系统的成功状态。"""
    return (
        isinstance(value, dict)
        and not _invalid_boundary(value, None)
        and _has_runtime_status(value)
    )


def runtime_evidence_payload(payload: dict) -> dict:
    """保留有效探针；拒绝的子树不再进入模型上下文、持久化观察或最终摘要。"""
    if _invalid_flags(payload):
        return {
            "available": False,
            "status": "UNKNOWN",
            "missingReason": "invalid_flags",
            **{
                key: payload[key]
                for key in ("source", "provenance", "retrievedAt")
                if key in payload
            },
        }
    result = dict(payload)
    for key in RUNTIME_SIGNALS:
        if key in result and not qualified_runtime_signal(result[key]):
            result[key] = {
                "available": False,
                "status": "UNKNOWN",
                "missingReason": "unqualified_runtime_signal",
            }
    return result


def finite_number(value: object) -> TypeGuard[int | float | str]:
    """JSON 数值或十进制字符串可表示事实，布尔值和非有限值不可。"""
    if isinstance(value, bool) or not isinstance(value, (int, float, str)):
        return False
    if isinstance(value, str) and not re.fullmatch(
        r"[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?", value.strip()
    ):
        return False
    try:
        return math.isfinite(float(value))
    except (ValueError, OverflowError):
        return False


def _has_number(payload: dict, *keys: str) -> bool:
    return any(finite_number(payload.get(key)) for key in keys)


def _has_text(payload: dict, *keys: str) -> bool:
    return any(isinstance(payload.get(key), str) and payload[key].strip() for key in keys)


def _invalid_flags(value: dict) -> bool:
    """可选标记一旦出现必须为真实布尔值，不把字符串、数字或未知值当作许可。"""
    return ("available" in value and type(value["available"]) is not bool) or (
        "synthetic" in value and type(value["synthetic"]) is not bool
    )


def _invalid_boundary(value: Any, symbol: str | None, depth: int = 0) -> bool:
    if depth > 16:
        return True
    if isinstance(value, list):
        return any(_invalid_boundary(item, symbol, depth + 1) for item in value)
    if not isinstance(value, dict):
        return isinstance(value, float) and not math.isfinite(value)
    if _invalid_flags(value):
        return True
    if "error" in value or value.get("available") is False or value.get("synthetic") is True:
        return True
    if "provenance" in value and value["provenance"] not in ("OBSERVED", "DERIVED"):
        return True
    if symbol:
        for key in ("symbol", "stdSymbol", "std_symbol"):
            if key in value and (
                not isinstance(value[key], str) or value[key].strip().upper() != symbol
            ):
                return True
    return any(_invalid_boundary(item, symbol, depth + 1) for item in value.values())


def _record_has_fact(tool: str, row: Any) -> bool:
    if not isinstance(row, dict):
        return False
    if tool == "query_kline":
        prices: list[float] = []
        for key in ("open", "high", "low", "close"):
            value = row.get(key)
            if finite_number(value) and (price := float(value)) > 0:
                prices.append(price)
            else:
                return False
        opened, high, low, closed = prices
        volume = row.get("volume")
        interval = row.get("interval")
        return (
            low <= min(opened, closed) <= max(opened, closed) <= high
            and finite_number(volume)
            and float(volume) >= 0
            and _kline_open_ms(row.get("open_time")) is not None
            and isinstance(interval, str)
            and interval in KLINE_INTERVAL_MINUTES
        )
    if tool in {"query_alerts", "get_event_evidence"}:
        return _has_text(row, "alertType", "alert_type", "type", "eventType", "event_type")
    if tool == "query_arbitrage_events":
        return _has_number(row, "spread_pct", "spread")
    if tool == "query_dq_suspect_events":
        return _has_text(row, "cause") or _has_number(row, "deviation_bps", "deviation", "robust_z")
    if tool == "fetch_onchain_near":
        return _has_text(row, "tx_hash") and _has_number(row, "value_usd")
    if tool == "recall_similar_cases":
        return _has_text(row, "case_id", "caseId") and _has_number(row, "similarity")
    return False


def qualification_reason(tool: str, payload: Any, symbol: str | None = None) -> str | None:
    """返回稳定的失败原因；不修改输入或把不完整元信息补成可信来源。"""
    if not isinstance(payload, dict) or not payload:
        return "empty"
    if _invalid_flags(payload):
        return "invalid_flags"
    if "error" in payload or payload.get("available") is False:
        return "unavailable"
    if payload.get("provenance") not in ("OBSERVED", "DERIVED") or payload.get("synthetic") is True:
        return "unqualified_provenance"
    if not _has_text(payload, "source") or payload["source"].strip().upper() == "UNKNOWN":
        return "unknown_source"
    expected = symbol.strip().upper() if symbol else None
    # 相似案例允许跨标的比较；案例本身不是当前交易对的行情事实。
    checked = {key: value for key, value in payload.items() if key != "cases"}
    if tool != "query_ops_runtime" and _invalid_boundary(checked, expected):
        return "invalid_scope_or_payload"
    collection = _COLLECTIONS.get(tool)
    if collection:
        rows = payload.get(collection)
        count = payload.get("count")
        if not isinstance(rows, list) or type(count) is not int or count != len(rows):
            return "invalid_count"
        if not rows:
            return "empty"
        if any(
            _invalid_boundary(row, None if tool == "recall_similar_cases" else expected)
            or not _record_has_fact(tool, row)
            for row in rows
        ):
            return "invalid_records"
        if tool == "query_kline":
            retrieved = _epoch_ms(payload.get("retrievedAt"))
            if retrieved is None:
                return "unqualified_time"
            times = []
            for row in rows:
                opened = _kline_open_ms(row.get("open_time"))
                # Flink records an inclusive close, truncated to seconds in ClickHouse.
                # The first eligible instant is the bucket end implied by open and interval.
                duration_ms = KLINE_INTERVAL_MINUTES[row["interval"]] * 60_000
                if opened is None or opened + duration_ms > retrieved:
                    return "unqualified_time"
                times.append(opened)
            if len(set(times)) != len(times):
                return "duplicate_kline_time"
        return None
    if tool == "query_orderbook_snapshot":
        reason = _orderbook_time_quality_reason(payload)
        if reason:
            return reason
        bids, asks = payload.get("bids"), payload.get("asks")
        if (
            isinstance(bids, list)
            and isinstance(asks, list)
            and all(
                side
                and all(
                    isinstance(level, list)
                    and len(level) == 2
                    and all(finite_number(value) and float(value) > 0 for value in level)
                    for level in side
                )
                for side in (bids, asks)
            )
        ):
            if any(float(bids[i][0]) <= float(bids[i + 1][0]) for i in range(len(bids) - 1)):
                return "invalid_orderbook"
            if any(float(asks[i][0]) >= float(asks[i + 1][0]) for i in range(len(asks) - 1)):
                return "invalid_orderbook"
            return None if float(bids[0][0]) < float(asks[0][0]) else "invalid_orderbook"
    elif tool == "query_funding_rate" and _has_number(payload, "funding_rate"):
        return None
    elif tool == "get_model_prediction" and _has_number(payload, "score"):
        return None
    elif tool == "get_feature_snapshot" and _has_number(
        payload, "rsi", "macd_ratio", "realized_volatility_20"
    ):
        return None
    elif tool == "get_event_evidence" and _record_has_fact(tool, payload.get("event")):
        return None
    elif tool == "query_ops_runtime":
        # 一个探针失败不抹掉其他已返回的运行态；失败子树不得独自满足门禁。
        for key in RUNTIME_SIGNALS:
            value = payload.get(key)
            if qualified_runtime_signal(value):
                return None
    return "no_measurement"


def _kline_open_ms(value: Any) -> int | None:
    """Java 内部合同的无偏移 LocalDateTime 明确为 UTC，不能使用主机时区。"""
    if not isinstance(value, str) or not re.match(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:", value):
        return None
    try:
        parsed = datetime.fromisoformat(value)
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=UTC)
        timestamp = int(parsed.timestamp() * 1000)
        return timestamp if timestamp > 0 else None
    except (ValueError, OverflowError, OSError):
        return None


def _epoch_ms(value: Any) -> int | None:
    if not isinstance(value, str):
        return None
    try:
        parsed = datetime.fromisoformat(value)
        return int(parsed.timestamp() * 1000) if parsed.tzinfo is not None else None
    except (ValueError, OverflowError, OSError):
        return None


def _orderbook_time_quality_reason(payload: dict) -> str | None:
    """检查来源冻结的读取时刻资格；不把最新快照宣称为历史 AS_OF 证据。"""
    if (
        payload.get("available") is not True
        or payload.get("qualityStatus") != "PASSED"
        or payload.get("qualityScope") != "TOP_N_STRUCTURE_AND_REQUEST_TIME"
    ):
        return "unqualified_quality"
    source = payload.get("timeSource")
    retrieved = _epoch_ms(payload.get("retrievedAt"))
    received = _epoch_ms(payload.get("receivedAt"))
    anchor = _epoch_ms(payload.get("anchorAt"))
    snapshot = payload.get("timestamp")
    limit = payload.get("freshnessLimitMs")
    if (
        source not in ("EXCHANGE", "RECEIVED")
        or retrieved is None
        or received is None
        or anchor is None
        or type(snapshot) is not int
        or snapshot <= 0
        or type(limit) is not int
        or limit <= 0
        or not snapshot <= received <= anchor <= retrieved
        or retrieved - snapshot > limit
    ):
        return "unqualified_time"
    observed = payload.get("observedAt")
    if source == "EXCHANGE" and _epoch_ms(observed) != snapshot:
        return "unqualified_time"
    if source == "RECEIVED" and (observed is not None or snapshot != received):
        return "unqualified_time"
    # 此来源未存储历史可见时刻，不能从 eventTime/ingestTime 冒造 availableAt。
    if payload.get("availableAt") is not None:
        return "unqualified_time"
    return None


def _has_runtime_status(value: dict) -> bool:
    status = value.get("status")
    if isinstance(status, str) and status.upper() in {
        "PASS",
        "FAIL",
        "HEALTHY",
        "DEGRADED",
        "UNHEALTHY",
        "RUNNING",
        "STOPPED",
        "READY",
        "NOT_READY",
        "BLOCKED",
        "WARNING",
        "WARN",
        "OK",
        "STALE",
        "DOWN",
        "UP",
    }:
        return True
    return any(_has_runtime_status(child) for child in value.values() if isinstance(child, dict))
