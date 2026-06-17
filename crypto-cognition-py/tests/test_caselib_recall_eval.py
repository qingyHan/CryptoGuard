from __future__ import annotations

import importlib.util
from pathlib import Path

import pytest


ROOT = Path(__file__).resolve().parent.parent
EVAL_PATH = ROOT / "promptfoo" / "eval_caselib_recall.py"
LABELS_PATH = ROOT / "promptfoo" / "golden_set" / "caselib_recall_labels.jsonl"


def _load_eval_module():
    spec = importlib.util.spec_from_file_location("eval_caselib_recall", EVAL_PATH)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def test_caselib_recall_labels_schema():
    mod = _load_eval_module()
    labels = mod.load_labels(LABELS_PATH)

    assert len(labels) == 50
    for label in labels:
        assert label["query_event"]["event_id"]
        assert label["query_event"]["event_type"]
        assert label["query_event"]["symbol"]
        assert label["query_event"]["provenance"] == "SYNTHETIC"
        assert label["label_source"] == "SEMI_AUTOMATED_GOLDEN_SYNTHETIC"
        assert len(label["query_event"]["feature_vector"]) == 30
        assert label["relevant_case_ids"]


def test_calculate_recall_at_k():
    mod = _load_eval_module()

    assert mod.calculate_recall_at_k(["case-a", "case-b", "case-c"], ["case-b", "case-d"], 3) == 0.5
    assert mod.calculate_recall_at_k(["case-a", "case-b"], ["case-b", "case-d"], 1) == 0.0
    assert mod.calculate_recall_at_k(["case-d", "case-b"], ["case-b", "case-d"], 5) == 1.0


@pytest.mark.asyncio
async def test_evaluate_recall_with_mock_retriever():
    mod = _load_eval_module()
    labels = [
        {
            "label_id": "l1",
            "query_event": {"event_id": "q1", "feature_vector": [0.0] * 30},
            "relevant_case_ids": ["case-a", "case-b"],
        },
        {
            "label_id": "l2",
            "query_event": {"event_id": "q2", "feature_vector": [0.1] * 30},
            "relevant_case_ids": ["case-z"],
        },
    ]

    async def recall_fn(query_event, k):
        if query_event["event_id"] == "q1":
            return [{"case_id": "case-b"}, {"case_id": "case-c"}]
        return [{"caseId": "case-z"}]

    report = await mod.evaluate_labels(labels, recall_fn=recall_fn, k=5)

    assert report["queryCount"] == 2
    assert report["overallRecallAt5"] == 0.75
    assert report["details"][0]["recallAt5"] == 0.5
    assert report["details"][1]["retrievedCaseIds"] == ["case-z"]
