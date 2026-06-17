"""Prometheus metrics used by the Agent and evaluation guardrails."""
from __future__ import annotations

from prometheus_client import Counter


AGENT_TOOL_INVOCATIONS = Counter(
    "agent_tool_invocations",
    "Agent tool invocations by tool name and outcome.",
    ("tool", "outcome"),
)

AGENT_CITATION_LINT_REJECTIONS = Counter(
    "agent_citation_lint_rejections",
    "CitationLinter failed validations.",
)


def record_agent_tool_invocation(tool: str, outcome: str) -> None:
    safe_tool = (tool or "unknown").strip() or "unknown"
    safe_outcome = (outcome or "unknown").strip() or "unknown"
    AGENT_TOOL_INVOCATIONS.labels(tool=safe_tool, outcome=safe_outcome).inc()


def record_agent_citation_lint_rejection() -> None:
    AGENT_CITATION_LINT_REJECTIONS.inc()
