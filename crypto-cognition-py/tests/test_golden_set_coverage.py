from __future__ import annotations

import importlib.util
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
COVERAGE_PATH = ROOT / "promptfoo" / "golden_set_coverage.py"


def _load_module():
    spec = importlib.util.spec_from_file_location("golden_set_coverage", COVERAGE_PATH)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def test_compare_coverage_reports_missing_alert_types():
    mod = _load_module()
    golden_cases = [
        {"trigger": {"event_type": "PRICE_SPIKE"}},
        {"trigger": {"event_type": "PRICE_DROP"}},
        {"trigger": {"event_type": "PRICE_DROP"}},
    ]
    production_counts = {
        "PRICE_SPIKE": 10,
        "ARBITRAGE_OPPORTUNITY": 5,
        "WHALE_TRADE": 1,
    }

    report = mod.compare_coverage(golden_cases, production_counts)

    assert report["goldenCaseCount"] == 3
    assert report["productionAlertCount"] == 16
    assert report["missingInGolden"] == ["ARBITRAGE_OPPORTUNITY", "WHALE_TRADE"]
    assert report["goldenOnly"] == ["PRICE_DROP"]
    assert report["coverageRatio"] == 1 / 3


def test_load_production_counts_from_jsonl(tmp_path):
    mod = _load_module()
    path = tmp_path / "alerts.jsonl"
    path.write_text(
        '{"alertType":"PRICE_SPIKE"}\n{"alert_type":"PRICE_DROP"}\n{"event_type":"PRICE_DROP"}\n',
        encoding="utf-8",
    )

    assert mod.load_production_counts(path) == {"PRICE_SPIKE": 1, "PRICE_DROP": 2}
