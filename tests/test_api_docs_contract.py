import json
import re
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
API_DOC = ROOT / "crypto-api-service" / "API.md"
BASELINE_DIR = ROOT / "crypto-api-service" / "api-baseline"


BASELINE_FILES = [
    "openapi-market-baseline.json",
    "openapi-analysis-baseline.json",
    "openapi-backtests-baseline.json",
    "openapi-paper-trading-baseline.json",
    "openapi-cognition-baseline.json",
    "openapi-monitor-baseline.json",
]

FRONTEND_API_LITERAL_ROOTS = [
    ROOT / "crypto-frontend" / "src",
    ROOT / "crypto-frontend" / "tests",
]

VERSIONED_API_PATTERN = re.compile(r"/api/v\d+/")


def test_api_md_covers_openapi_baseline_paths():
    api_doc = API_DOC.read_text(encoding="utf-8")
    missing = []

    for filename in BASELINE_FILES:
        baseline = json.loads((BASELINE_DIR / filename).read_text(encoding="utf-8"))
        for path in sorted(baseline.get("paths", {})):
            if path not in api_doc:
                missing.append(f"{filename}: {path}")

    assert not missing, "API.md is missing OpenAPI baseline paths:\n" + "\n".join(missing)


def test_api_md_does_not_document_versioned_api_prefixes():
    api_doc = API_DOC.read_text(encoding="utf-8")

    assert "/api/v1/" not in api_doc
    assert "/api/v2/" not in api_doc


def test_frontend_sources_and_tests_do_not_use_versioned_api_paths():
    offenders = []

    for root in FRONTEND_API_LITERAL_ROOTS:
        for path in sorted(root.rglob("*")):
            if path.is_dir() or path.suffix not in {".js", ".vue", ".ts"}:
                continue
            content = path.read_text(encoding="utf-8")
            if VERSIONED_API_PATTERN.search(content):
                offenders.append(str(path.relative_to(ROOT)))

    assert not offenders, "Frontend files must use unversioned /api paths:\n" + "\n".join(offenders)
