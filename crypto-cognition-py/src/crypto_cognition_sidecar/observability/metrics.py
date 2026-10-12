"""Agent 与评测护栏使用的 Prometheus 指标。"""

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


def record_agent_tool_invocation(
    tool: str, outcome: str, allowed_tools: set[str] | frozenset[str] | None = None
) -> None:
    safe_tool = (tool or "unknown").strip() or "unknown"
    # 标签只能来自静态注册表；未知/模型伪造名称统一聚合，避免无界 cardinality。
    if allowed_tools is not None and safe_tool not in allowed_tools:
        safe_tool = "__unknown__"
    safe_outcome = (outcome or "unknown").strip() or "unknown"
    if safe_outcome not in {"success", "failure"}:
        safe_outcome = "unknown"
    AGENT_TOOL_INVOCATIONS.labels(tool=safe_tool, outcome=safe_outcome).inc()


def record_agent_citation_lint_rejection() -> None:
    AGENT_CITATION_LINT_REJECTIONS.inc()
