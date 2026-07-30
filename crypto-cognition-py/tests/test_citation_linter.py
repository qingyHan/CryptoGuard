"""CitationLinter 单元测试 — 验证引用合规校验"""

from __future__ import annotations

from crypto_cognition_sidecar.api.contracts import (
    CounterEvidenceSchema,
    DriverSchema,
    WhyResponse,
)
from crypto_cognition_sidecar.why_engine.linter import (
    CitationLinter,
    has_nested_or_unbalanced_brackets,
)


def _make_response(summary: str, drivers: list[DriverSchema], counter=None, analogies=None):
    return WhyResponse(
        summary=summary,
        drivers=drivers,
        counter_evidence=counter or [],
        analogies=analogies or [],
    )


def test_valid_response_passes():
    """合规响应应通过"""
    valid_ids = {"n1", "n2", "n3"}
    resp = _make_response(
        summary="Event triggered by [n1] and confirmed by [n2].",
        drivers=[
            DriverSchema(claim="Driver A based on [n1]", evidence_ids=["n1"], confidence=0.8),
            DriverSchema(claim="Driver B based on [n2]", evidence_ids=["n2"], confidence=0.6),
        ],
    )
    linter = CitationLinter()
    assert linter.verify(resp, valid_ids) is True


def test_empty_summary_fails():
    linter = CitationLinter()
    resp = _make_response("", [DriverSchema(claim="x [n1]", evidence_ids=["n1"], confidence=0.5)])
    assert linter.verify(resp, {"n1"}) is False


def test_no_drivers_fails():
    linter = CitationLinter()
    resp = _make_response("Summary [n1].", [])
    assert linter.verify(resp, {"n1"}) is False


def test_fabricated_evidence_fails():
    """引用了不存在的 node_id 必须失败"""
    linter = CitationLinter()
    resp = _make_response(
        summary="Event by [n1].",
        drivers=[
            DriverSchema(claim="Driver by [fake_id]", evidence_ids=["fake_id"], confidence=0.5)
        ],
    )
    assert linter.verify(resp, {"n1"}) is False


def test_missing_citation_in_summary_fails():
    linter = CitationLinter()
    resp = _make_response(
        summary="No citation here.",
        drivers=[DriverSchema(claim="Driver [n1]", evidence_ids=["n1"], confidence=0.5)],
    )
    assert linter.verify(resp, {"n1"}) is False


def test_nested_brackets_fails():
    """嵌套或不平衡括号必须失败"""
    assert has_nested_or_unbalanced_brackets("[[n1]") is True
    assert has_nested_or_unbalanced_brackets("[n1][[n2]") is True
    assert has_nested_or_unbalanced_brackets("[n1]") is False
    assert has_nested_or_unbalanced_brackets("[n1] and [n2]") is False
    assert has_nested_or_unbalanced_brackets("[n1") is True  # 不平衡


def test_counter_evidence_with_fake_id_fails():
    linter = CitationLinter()
    resp = _make_response(
        summary="Summary [n1].",
        drivers=[DriverSchema(claim="Driver [n1]", evidence_ids=["n1"], confidence=0.5)],
        counter=[CounterEvidenceSchema(claim="counter [fake]", evidence_ids=["fake"])],
    )
    assert linter.verify(resp, {"n1"}) is False
