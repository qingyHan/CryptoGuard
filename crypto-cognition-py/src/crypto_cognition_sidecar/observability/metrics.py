"""Agent 与评测护栏使用的 Prometheus 指标。"""

from __future__ import annotations

from collections.abc import Set
from enum import StrEnum

from prometheus_client import Counter

from crypto_cognition_sidecar.briefing.models import BriefHistoryStatus

BRIEF_HISTORY_READS = Counter(
    "cognition_brief_history_reads",
    "Historical outcome evidence used by automatic alert briefs.",
    ("status",),
)
for _status in BriefHistoryStatus:
    BRIEF_HISTORY_READS.labels(status=_status.value)


def record_brief_history(status: BriefHistoryStatus) -> None:
    BRIEF_HISTORY_READS.labels(status=status.value).inc()


class CepCompilationPath(StrEnum):
    DETERMINISTIC = "deterministic"
    MODEL = "model"
    FAILED = "failed"


class CepCompilationReason(StrEnum):
    NONE = "none"
    INPUT_INVALID = "input_invalid"
    MODEL_UNAVAILABLE = "model_unavailable"
    INVALID_MODEL_RULE = "invalid_model_rule"
    CALL_FAILED = "call_failed"


CEP_COMPILATIONS = Counter(
    "cognition_cep_compilations", "Final CEP compilation path and outcome.", ("path", "reason")
)


def record_cep_compilation(path: CepCompilationPath, reason: CepCompilationReason) -> None:
    CEP_COMPILATIONS.labels(path=path.value, reason=reason.value).inc()


AGENT_TOOL_INVOCATIONS = Counter(
    "agent_tool_invocations",
    "Agent tool invocations by tool name and outcome.",
    ("tool", "outcome"),
)

AGENT_CITATION_LINT_REJECTIONS = Counter(
    "agent_citation_lint_rejections",
    "CitationLinter failed validations.",
)

# kind 只取 call / failure 两个值（成功调用记录、失败尝试记录）。
LLM_CALL_LOG_WRITE_FAILURES = Counter(
    "cognition_llm_call_log_write_failures",
    "Failed writes of the LLM call audit row to ClickHouse cog_llm_call_log.",
    ("kind",),
)


def record_agent_tool_invocation(
    tool: str, outcome: str, allowed_tools: Set[str] | None = None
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


def record_llm_call_log_write_failure(kind: str) -> None:
    LLM_CALL_LOG_WRITE_FAILURES.labels(kind=kind).inc()
