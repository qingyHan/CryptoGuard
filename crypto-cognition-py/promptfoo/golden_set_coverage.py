#!/usr/bin/env python3
"""比较 Why Golden Set 与生产告警类型分布的覆盖情况。"""

from __future__ import annotations

import argparse
import json
from collections import Counter
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_GOLDEN_PATH = ROOT / "promptfoo" / "golden_set" / "cases.jsonl"


def _load_jsonl(path: Path) -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    with path.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


def load_golden_cases(path: str | Path = DEFAULT_GOLDEN_PATH) -> list[dict[str, Any]]:
    return _load_jsonl(Path(path))


def _extract_alert_type(row: dict[str, Any]) -> str | None:
    for key in ("alertType", "alert_type", "eventType", "event_type", "type"):
        value = row.get(key)
        if value:
            return str(value)
    return None


def load_production_counts(path: str | Path) -> dict[str, int]:
    path = Path(path)
    text = path.read_text(encoding="utf-8").strip()
    if not text:
        return {}

    try:
        payload = json.loads(text)
    except json.JSONDecodeError:
        payload = _load_jsonl(path)

    if isinstance(payload, dict):
        if all(isinstance(value, int) for value in payload.values()):
            return {str(key): int(value) for key, value in payload.items() if int(value) > 0}
        if "alerts" in payload and isinstance(payload["alerts"], list):
            payload = payload["alerts"]
        else:
            alert_type = _extract_alert_type(payload)
            return {alert_type: 1} if alert_type else {}

    counts: Counter[str] = Counter()
    if isinstance(payload, list):
        for row in payload:
            if not isinstance(row, dict):
                continue
            alert_type = _extract_alert_type(row)
            if alert_type:
                counts[alert_type] += 1
    return dict(counts)


def compare_coverage(
    golden_cases: list[dict[str, Any]],
    production_counts: dict[str, int],
) -> dict[str, Any]:
    golden_counts: Counter[str] = Counter()
    for case in golden_cases:
        trigger = case.get("trigger", {})
        event_type = trigger.get("event_type") or trigger.get("eventType")
        if event_type:
            golden_counts[str(event_type)] += 1

    production_types = set(production_counts)
    golden_types = set(golden_counts)
    covered_production_types = production_types & golden_types
    production_total = sum(production_counts.values())
    golden_total = sum(golden_counts.values())

    def share(count: int, total: int) -> float:
        return count / total if total else 0.0

    underrepresented = []
    for alert_type in sorted(covered_production_types):
        production_share = share(production_counts[alert_type], production_total)
        golden_share = share(golden_counts[alert_type], golden_total)
        gap = production_share - golden_share
        if gap > 0:
            underrepresented.append(
                {
                    "alertType": alert_type,
                    "productionShare": round(production_share, 6),
                    "goldenShare": round(golden_share, 6),
                    "gap": round(gap, 6),
                }
            )

    return {
        "goldenCaseCount": golden_total,
        "productionAlertCount": production_total,
        "goldenEventTypeCounts": dict(sorted(golden_counts.items())),
        "productionAlertTypeCounts": dict(sorted(production_counts.items())),
        "coverageRatio": (
            len(covered_production_types) / len(production_types) if production_types else 0.0
        ),
        "missingInGolden": sorted(production_types - golden_types),
        "goldenOnly": sorted(golden_types - production_types),
        "underrepresented": underrepresented,
    }


def _parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Compare golden-set and production alert coverage")
    parser.add_argument("--golden", default=str(DEFAULT_GOLDEN_PATH), help="Golden cases JSONL")
    parser.add_argument(
        "--production-counts",
        required=True,
        help="JSON object, JSON array, or JSONL export containing production alert types",
    )
    parser.add_argument("--output", help="Optional report JSON path")
    return parser.parse_args()


def main() -> None:
    args = _parse_args()
    report = compare_coverage(
        load_golden_cases(args.golden), load_production_counts(args.production_counts)
    )
    payload = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        Path(args.output).write_text(payload + "\n", encoding="utf-8")
    print(payload)


if __name__ == "__main__":
    main()
