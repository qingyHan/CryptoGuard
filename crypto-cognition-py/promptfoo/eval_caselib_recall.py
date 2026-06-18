#!/usr/bin/env python3
"""Evaluate Case Library recall@K against a JSONL label set.

Default backend calls the real Python CaseLibraryService (pgvector). The
`oracle` backend is only a deterministic smoke backend for CI/offline checks.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import time
from collections import Counter
from collections.abc import Awaitable, Callable
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_LABELS_PATH = ROOT / "promptfoo" / "golden_set" / "caselib_recall_labels.jsonl"
FEATURE_VECTOR_DIM = 30
RecallFn = Callable[[dict[str, Any], int], Awaitable[list[dict[str, Any]]]]


def _validate_label(label: dict[str, Any], line_no: int) -> dict[str, Any]:
    if not isinstance(label.get("query_event"), dict):
        raise ValueError(f"line {line_no}: query_event must be an object")
    if not isinstance(label.get("relevant_case_ids"), list) or not label["relevant_case_ids"]:
        raise ValueError(f"line {line_no}: relevant_case_ids must be a non-empty list")

    query_event = label["query_event"]
    for field in ("event_id", "event_type", "symbol"):
        if not query_event.get(field):
            raise ValueError(f"line {line_no}: query_event.{field} is required")

    feature_vector = query_event.get("feature_vector")
    if not isinstance(feature_vector, list) or len(feature_vector) != FEATURE_VECTOR_DIM:
        raise ValueError(
            f"line {line_no}: query_event.feature_vector must have {FEATURE_VECTOR_DIM} dimensions"
        )
    for idx, value in enumerate(feature_vector):
        if not isinstance(value, (int, float)):
            raise ValueError(f"line {line_no}: feature_vector[{idx}] must be numeric")

    return label


def load_labels(path: str | Path = DEFAULT_LABELS_PATH) -> list[dict[str, Any]]:
    labels: list[dict[str, Any]] = []
    with Path(path).open(encoding="utf-8") as f:
        for line_no, line in enumerate(f, start=1):
            line = line.strip()
            if not line:
                continue
            labels.append(_validate_label(json.loads(line), line_no))
    if not labels:
        raise ValueError(f"no labels loaded from {path}")
    return labels


def extract_case_id(result: dict[str, Any]) -> str | None:
    for key in ("case_id", "caseId", "id"):
        value = result.get(key)
        if value:
            return str(value)
    return None


def calculate_recall_at_k(
    retrieved_case_ids: list[str],
    relevant_case_ids: list[str],
    k: int = 5,
) -> float:
    if not relevant_case_ids:
        return 0.0
    top_k = retrieved_case_ids[:k]
    hits = set(top_k) & set(relevant_case_ids)
    return len(hits) / len(set(relevant_case_ids))


async def real_caselib_recall(query_event: dict[str, Any], k: int) -> list[dict[str, Any]]:
    from app.caselib import get_case_library_service

    return await get_case_library_service().recall(
        feature_vec=query_event["feature_vector"],
        k=k,
    )


def build_oracle_recall(labels: list[dict[str, Any]]) -> RecallFn:
    by_event_id = {
        label["query_event"]["event_id"]: label["relevant_case_ids"]
        for label in labels
    }

    async def oracle_recall(query_event: dict[str, Any], k: int) -> list[dict[str, Any]]:
        return [{"case_id": case_id} for case_id in by_event_id[query_event["event_id"]][:k]]

    return oracle_recall


async def evaluate_labels(
    labels: list[dict[str, Any]],
    recall_fn: RecallFn = real_caselib_recall,
    k: int = 5,
) -> dict[str, Any]:
    details: list[dict[str, Any]] = []
    label_sources = Counter(label.get("label_source", "UNKNOWN") for label in labels)
    start = time.perf_counter()

    for label in labels:
        query_event = label["query_event"]
        raw_results = await recall_fn(query_event, k)
        retrieved_case_ids = [
            case_id for case_id in (extract_case_id(item) for item in raw_results) if case_id
        ]
        recall = calculate_recall_at_k(retrieved_case_ids, label["relevant_case_ids"], k=k)
        details.append({
            "labelId": label.get("label_id"),
            "eventId": query_event.get("event_id"),
            "eventType": query_event.get("event_type"),
            "symbol": query_event.get("symbol"),
            f"recallAt{k}": round(recall, 6),
            "recallAt5": round(recall, 6) if k == 5 else None,
            "relevantCaseIds": label["relevant_case_ids"],
            "retrievedCaseIds": retrieved_case_ids[:k],
            "hits": sorted(set(retrieved_case_ids[:k]) & set(label["relevant_case_ids"])),
        })

    overall = sum(item[f"recallAt{k}"] for item in details) / len(details)
    report = {
        "metric": f"recall@{k}",
        "k": k,
        "queryCount": len(labels),
        f"overallRecallAt{k}": round(overall, 6),
        "labelSourceCounts": dict(label_sources),
        "latencyMs": int((time.perf_counter() - start) * 1000),
        "details": details,
    }
    if k == 5:
        report["overallRecallAt5"] = report[f"overallRecallAt{k}"]
    return report


def _parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Evaluate Case Library recall@K")
    parser.add_argument("--labels", default=str(DEFAULT_LABELS_PATH), help="JSONL label file")
    parser.add_argument("--k", type=int, default=5, help="recall@K")
    parser.add_argument(
        "--backend",
        choices=("caselib", "oracle"),
        default="caselib",
        help="caselib calls pgvector; oracle is offline smoke only",
    )
    parser.add_argument("--output", help="Optional report JSON path")
    return parser.parse_args()


async def _main() -> None:
    args = _parse_args()
    labels = load_labels(args.labels)
    recall_fn = build_oracle_recall(labels) if args.backend == "oracle" else real_caselib_recall
    report = await evaluate_labels(labels, recall_fn=recall_fn, k=args.k)
    payload = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        await asyncio.to_thread(Path(args.output).write_text, payload + "\n", encoding="utf-8")
    print(payload)


if __name__ == "__main__":
    asyncio.run(_main())
