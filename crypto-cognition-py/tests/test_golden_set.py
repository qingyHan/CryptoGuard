"""Golden Set 评测回归（§17 L2/L3）

两种运行模式：

1. **离线模式（默认 / CI 跑）**：不调 LLM。
   - 用 CitationLinter / 断言库纯逻辑校验"任何合规 LLM 输出"必须满足的硬约束
   - 用 mock LLM 输出（人工写的 reference skeleton）验证 linter 永远通过
   - 验证 200 案例本身的数据结构 + 引用关系自洽性
   - 验证 reference yaml 中每个 case_id 在 cases.jsonl 中存在

2. **在线模式（需 LLM_PRIMARY_BASE_URL / LLM_PRIMARY_MODEL / LLM_PRIMARY_API_KEY）**：调真 LLM。
   - 跑 200 案例（或 sample N，靠 ENV `GOLDEN_SAMPLE_SIZE` 控制）
   - 对每个 LLM 输出执行：CitationLinter + 断言库 + reference 概念召回率
   - 输出报告 `promptfoo/golden_set/last_run_report.json` 供人工抽样

启动：
    pytest tests/test_golden_set.py -v                      # 离线
    GOLDEN_RUN_LIVE=1 GOLDEN_SAMPLE_SIZE=20 pytest tests/test_golden_set.py::test_live_llm -v
"""
from __future__ import annotations

import json
import os
import re
from pathlib import Path
from typing import Any

import pytest
import yaml

from app.schemas import EvidenceNodeSchema, MarketEventSchema, WhyResponse
from app.why_engine.linter import CitationLinter

ROOT = Path(__file__).resolve().parent.parent
CASES_PATH = ROOT / "promptfoo" / "golden_set" / "cases.jsonl"
REFERENCE_PATH = ROOT / "promptfoo" / "golden_set" / "reference" / "why_engine_reference.yaml"


# ────────────────────────────────────────────────────────────────────────────
# 加载工具
# ────────────────────────────────────────────────────────────────────────────


def _load_cases() -> list[dict[str, Any]]:
    if not CASES_PATH.exists():
        pytest.skip(
            "cases.jsonl missing — run `python promptfoo/golden_set/generators/case_factory.py` first"
        )
    cases: list[dict[str, Any]] = []
    with CASES_PATH.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                cases.append(json.loads(line))
    return cases


def _load_references() -> list[dict[str, Any]]:
    if not REFERENCE_PATH.exists():
        return []
    with REFERENCE_PATH.open(encoding="utf-8") as f:
        return yaml.safe_load(f).get("references", [])


# ────────────────────────────────────────────────────────────────────────────
# 共享 fixture
# ────────────────────────────────────────────────────────────────────────────


@pytest.fixture(scope="module")
def cases() -> list[dict[str, Any]]:
    return _load_cases()


@pytest.fixture(scope="module")
def references() -> list[dict[str, Any]]:
    return _load_references()


@pytest.fixture(scope="module")
def linter() -> CitationLinter:
    return CitationLinter()


# ────────────────────────────────────────────────────────────────────────────
# L1 — cases.jsonl 自洽性
# ────────────────────────────────────────────────────────────────────────────


def test_cases_count_at_least_200(cases):
    assert len(cases) >= 200, f"need ≥200 cases, got {len(cases)}"


def test_cases_event_type_distribution(cases):
    """每个 event_type 至少 20 条；分布合理"""
    counts: dict[str, int] = {}
    for c in cases:
        et = c["trigger"]["event_type"]
        counts[et] = counts.get(et, 0) + 1
    assert len(counts) >= 8, f"too few event types: {counts}"
    for et, n in counts.items():
        assert n >= 20, f"event_type {et} only {n} cases"


def test_cases_schema_valid(cases):
    """每条案例的 trigger / ranked_nodes / assertions 结构合规"""
    for c in cases:
        # trigger 字段
        for required in ("event_id", "event_type", "symbol", "trigger_time", "message"):
            assert required in c["trigger"], f"{c['case_id']} missing trigger.{required}"
        # 至少 1 个 ranked_node
        assert len(c["ranked_nodes"]) >= 1, f"{c['case_id']} has no ranked_nodes"
        # assertions 字段
        for required in ("min_drivers", "must_cite_any", "banned_phrases"):
            assert required in c["assertions"], f"{c['case_id']} missing assertions.{required}"


def test_cases_ranked_nodes_descending(cases):
    """relevance_score 应降序"""
    for c in cases:
        scores = [n["relevance_score"] for n in c["ranked_nodes"]]
        for i in range(1, len(scores)):
            assert scores[i] <= scores[i - 1] + 1e-6, (
                f"{c['case_id']} ranked_nodes not descending: {scores}"
            )


def test_cases_must_cite_subset_of_nodes(cases):
    """assertions.must_cite_any 中的 node_id 必须存在于 ranked_nodes"""
    for c in cases:
        node_ids = {n["node_id"] for n in c["ranked_nodes"]}
        for nid in c["assertions"]["must_cite_any"]:
            assert nid in node_ids, f"{c['case_id']} must_cite_any:{nid} not in nodes"


def test_reference_case_ids_exist_in_cases(cases, references):
    """reference.yaml 中所有 case_id 都能在 cases.jsonl 找到"""
    if not references:
        pytest.skip("no reference entries")
    case_ids = {c["case_id"] for c in cases}
    for r in references:
        assert r["case_id"] in case_ids, f"reference case_id missing: {r['case_id']}"


def test_reference_cited_nodes_exist(cases, references):
    """reference.yaml 的 must_cite_node_ids 必须在该 case 的 ranked_nodes 里"""
    if not references:
        pytest.skip("no reference entries")
    by_cid = {c["case_id"]: c for c in cases}
    for r in references:
        case = by_cid[r["case_id"]]
        node_ids = {n["node_id"] for n in case["ranked_nodes"]}
        for nid in r.get("must_cite_node_ids", []):
            assert nid in node_ids, f"{r['case_id']} reference cites missing node {nid}"


# ────────────────────────────────────────────────────────────────────────────
# L2 — CitationLinter 对人工 skeleton 永远放行
# ────────────────────────────────────────────────────────────────────────────


def _build_mock_response_from_skeleton(case: dict[str, Any], skeleton: str) -> WhyResponse:
    """根据人工 skeleton 构造一个最小合规 WhyResponse"""
    nodes = [EvidenceNodeSchema(**n) for n in case["ranked_nodes"]]
    cited = re.findall(r"\[([\w\-:]+)\]", skeleton)
    # 兜底：若骨架无引用，挑首个高相关节点引一次
    if not cited and nodes:
        cited = [nodes[0].node_id]
    first_id = cited[0]
    # driver.claim 必须含 [node_id] 引用（CitationLinter 强约束）
    driver_claim = f"Primary driver derived from skeleton [{first_id}]"
    return WhyResponse(
        summary=skeleton.strip() if skeleton.strip() else f"Synthetic summary [{first_id}]",
        drivers=[{"claim": driver_claim, "evidence_ids": cited[:2], "confidence": 0.75}],
        counter_evidence=[],
        analogies=[],
    )


def test_reference_skeletons_pass_linter(cases, references, linter):
    """所有 verdict=must_pass 的 reference skeleton 必须通过 CitationLinter。
    edge_case 标注用于"证据不足"等边界叙事，不强制走严格 linter。
    """
    if not references:
        pytest.skip("no reference entries")
    by_cid = {c["case_id"]: c for c in cases}
    failures: list[str] = []
    for r in references:
        if r.get("verdict") not in ("must_pass", "should_pass"):
            continue
        case = by_cid[r["case_id"]]
        skeleton = r.get("ideal_skeleton", "")
        if not skeleton.strip():
            continue
        valid_ids = {n["node_id"] for n in case["ranked_nodes"]}
        resp = _build_mock_response_from_skeleton(case, skeleton)
        ok = linter.verify(resp, valid_ids)
        if not ok:
            failures.append(r["case_id"])
    assert not failures, f"reference skeletons rejected by linter: {failures}"


def test_reference_forbidden_concepts_absent(cases, references):
    """reference skeleton 不得包含 forbidden_concepts（自检）"""
    if not references:
        pytest.skip("no reference entries")
    failures: list[str] = []
    for r in references:
        skel = (r.get("ideal_skeleton") or "").lower()
        for bad in r.get("forbidden_concepts", []):
            if bad.lower() in skel:
                failures.append(f"{r['case_id']} contains forbidden '{bad}'")
    assert not failures, failures


# ────────────────────────────────────────────────────────────────────────────
# L3 — 在线模式：真 LLM 调用 + 抽样统计
# ────────────────────────────────────────────────────────────────────────────


def _is_live_mode() -> bool:
    return os.getenv("GOLDEN_RUN_LIVE") == "1" and all(
        os.getenv(name)
        for name in ("LLM_PRIMARY_BASE_URL", "LLM_PRIMARY_MODEL", "LLM_PRIMARY_API_KEY")
    )


@pytest.mark.skipif(
    not _is_live_mode(),
    reason="set GOLDEN_RUN_LIVE=1 + LLM_PRIMARY_BASE_URL + LLM_PRIMARY_MODEL + LLM_PRIMARY_API_KEY to enable",
)
@pytest.mark.asyncio
async def test_live_llm(cases, linter):
    """跑真 LLM 抽样评测，输出报告 promptfoo/golden_set/last_run_report.json"""
    from app.schemas import WhyRequest
    from app.why_engine.why_service import get_why_engine_service

    sample_size = int(os.getenv("GOLDEN_SAMPLE_SIZE", "20"))
    chosen = cases[:sample_size]
    svc = get_why_engine_service()

    results = []
    pass_count = 0
    for c in chosen:
        req = WhyRequest(
            trigger=MarketEventSchema(**c["trigger"]),
            ranked_nodes=[EvidenceNodeSchema(**n) for n in c["ranked_nodes"]],
            correlation_id=f"golden-{c['case_id']}",
        )
        resp = await svc.analyze(req)
        valid_ids = {n["node_id"] for n in c["ranked_nodes"]}
        linter_ok = linter.verify(resp, valid_ids)
        any_cited = any(
            nid in resp.model_dump_json() for nid in c["assertions"].get("must_cite_any", [])
        ) or not c["assertions"].get("must_cite_any")
        banned = [bp for bp in c["assertions"]["banned_phrases"] if bp.lower() in resp.summary.lower()]
        passed = linter_ok and any_cited and not banned
        if passed:
            pass_count += 1
        results.append({
            "case_id": c["case_id"],
            "linter_ok": linter_ok,
            "must_cite_any_hit": any_cited,
            "banned_hit": banned,
            "tokens": (resp.tokens_in or 0) + (resp.tokens_out or 0),
            "latency_ms": resp.latency_ms,
            "passed": passed,
        })

    report_path = ROOT / "promptfoo" / "golden_set" / "last_run_report.json"
    report_path.write_text(json.dumps({
        "sample_size": sample_size,
        "pass_count": pass_count,
        "pass_rate": pass_count / max(1, sample_size),
        "results": results,
    }, indent=2, ensure_ascii=False))

    # 阶段 1 Exit Gate: ≥ 80%
    assert pass_count / max(1, sample_size) >= 0.80, (
        f"pass_rate={pass_count}/{sample_size} below 80% gate"
    )
