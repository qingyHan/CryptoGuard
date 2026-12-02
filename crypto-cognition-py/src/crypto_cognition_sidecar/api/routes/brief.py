from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import re
import time
from typing import Any, Literal

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, ConfigDict, Field, field_validator
from pydantic.alias_generators import to_camel

from crypto_cognition_sidecar.agent import get_agent_orchestrator
from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator
from crypto_cognition_sidecar.briefing.models import BriefHistoryStatus, HistoricalHitRate
from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.integrations.java_api import get_java_client
from crypto_cognition_sidecar.integrations.java_api.client import JavaApiError
from crypto_cognition_sidecar.observability.metrics import record_brief_history
from crypto_cognition_sidecar.request_budget import RequestBudgetExpiredError, remaining_budget
from crypto_cognition_sidecar.why_engine.linter import extract_citations

router = APIRouter(prefix="/api/cognition/brief", tags=["brief"])
logger = logging.getLogger(__name__)
MAX_SUMMARY_CHARS = 300
MAX_METADATA_KEYS = 100
MAX_METADATA_CHARS = 16_000
EvidenceProvenance = Literal["OBSERVED", "DERIVED", "SYNTHETIC", "UNKNOWN"]


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class BriefGenerateRequest(_Base):
    alert_id: str = Field(min_length=1, max_length=128)
    symbol: str = Field(min_length=1, max_length=64)
    alert_type: str = Field(min_length=1, max_length=64)
    severity: str = Field(min_length=1, max_length=32)
    trigger_time: int
    metadata: dict[str, Any] = Field(default_factory=dict, max_length=MAX_METADATA_KEYS)
    message: str | None = Field(default=None, max_length=8_000)
    current_price: float | None = None
    change_percent: float | None = None

    @field_validator("metadata")
    @classmethod
    def validate_metadata_size(cls, metadata: dict[str, Any]) -> dict[str, Any]:
        try:
            serialized = json.dumps(metadata, ensure_ascii=False)
        except Exception as exc:
            raise ValueError("metadata must be JSON serializable") from exc
        if len(serialized) > MAX_METADATA_CHARS:
            raise ValueError("metadata exceeds maximum serialized length")
        return metadata


class EvidenceRef(_Base):
    node_id: str
    type: str
    provenance: EvidenceProvenance
    tool_name: str | None = None
    source: str | None = None
    observed_at: int | None = None
    window_start: int | None = None
    window_end: int | None = None
    freshness_ms: int | None = None
    payload_hash: str | None = None


class FundingContext(_Base):
    funding_rate_pct: float | None = None
    basis_pct: float | None = None


class BriefResponse(_Base):
    alert_id: str
    symbol: str
    severity: str
    summary: str
    evidence_refs: list[EvidenceRef] = Field(default_factory=list)
    historical_hit_rate: HistoricalHitRate | None = None
    historical_hit_rate_status: BriefHistoryStatus
    net_spread_pct: float | None = None
    funding_context: FundingContext | None = None
    recommendation: str
    is_advisory_only: Literal[True] = True
    grounded: bool = False
    evidence_count: int = 0
    data_missing_reason: str | None = None
    model: str
    tokens_in: int = 0
    tokens_out: int = 0
    latency_ms: int = 0
    generated_at: int


FORBIDDEN_RECOMMENDATION_TERMS = (
    "下单",
    "买入",
    "卖出",
    "开仓",
    "平仓",
    "改参数",
    "修改参数",
    "发消息",
    "做多",
    "做空",
    "建仓",
    "加仓",
    "减仓",
    "挂单",
    "止损",
    "止盈",
    "交易",
)

FORBIDDEN_RECOMMENDATION_WORD_PATTERNS = (
    re.compile(r"(?<![a-z0-9_])place\s+order(?![a-z0-9_])", re.IGNORECASE),
    re.compile(r"(?<![a-z0-9_])execute(?![a-z0-9_])", re.IGNORECASE),
    re.compile(r"(?<![a-z0-9_])order(?![a-z0-9_])", re.IGNORECASE),
    re.compile(r"(?<![a-z0-9_])buy(?![a-z0-9_])", re.IGNORECASE),
    re.compile(r"(?<![a-z0-9_])sell(?![a-z0-9_])", re.IGNORECASE),
)


@router.post("/generate", response_model=BriefResponse)
async def generate_brief(req: BriefGenerateRequest) -> BriefResponse:
    remaining_budget()
    start = time.perf_counter()
    orch = get_agent_orchestrator()
    try:
        agent_response = await asyncio.wait_for(
            orch.run(
                session_id=f"brief-{req.alert_id}",
                symbol=req.symbol,
                query=_build_agent_query(req),
                chat_history=[],
            ),
            timeout=min(180.0, float(get_settings().agent.agent_turn_lease_seconds)),
        )
    except RequestBudgetExpiredError:
        raise
    except TimeoutError as exc:
        raise HTTPException(status_code=504, detail="brief_generation_timeout") from exc

    evidence_refs = _evidence_refs(req.alert_id, agent_response.steps, req.symbol)
    successful_ref_count = sum(ref.type != "evidence_unavailable" for ref in evidence_refs)
    evidence_count = min(max(0, agent_response.evidence_count), successful_ref_count)
    grounded = bool(agent_response.grounded and evidence_count > 0)
    valid_node_ids = {ref.node_id for ref in evidence_refs}
    summary = _ensure_summary_citations(_first_300_chars(agent_response.answer), valid_node_ids)
    recommendation = _sanitize_recommendation(agent_response.answer)
    remaining_budget()
    historical_hit_rate, history_status = await _load_historical_hit_rate(req)
    remaining_budget()
    record_brief_history(history_status)

    return BriefResponse(
        alert_id=req.alert_id,
        symbol=req.symbol,
        severity=req.severity,
        summary=summary,
        evidence_refs=evidence_refs,
        historical_hit_rate=historical_hit_rate,
        historical_hit_rate_status=history_status,
        net_spread_pct=_net_spread_pct(req),
        funding_context=None,
        recommendation=recommendation,
        is_advisory_only=True,
        grounded=grounded,
        evidence_count=evidence_count,
        data_missing_reason=None
        if grounded
        else (agent_response.data_missing_reason or "missing_project_evidence"),
        model="agent-orchestrator",
        tokens_in=max(0, agent_response.tokens_in),
        tokens_out=max(0, agent_response.tokens_out),
        latency_ms=int((time.perf_counter() - start) * 1000),
        generated_at=int(time.time() * 1000),
    )


def _build_agent_query(req: BriefGenerateRequest) -> str:
    return (
        "生成一份告警自动简报。必须只给建议，不执行下单、改参数、发消息等动作。"
        "请使用项目数据工具取证，并在结论中引用证据节点。"
        f"告警: id={req.alert_id}, type={req.alert_type}, severity={req.severity}, "
        f"symbol={req.symbol}, triggerTime={req.trigger_time}, metadata={req.metadata}, message={req.message or ''}"
    )


def _evidence_refs(alert_id: str, steps: list[Any], symbol: str) -> list[EvidenceRef]:
    refs: list[EvidenceRef] = []
    for step in steps:
        action = getattr(step, "action_name", None)
        if not action or action == "final_answer":
            continue
        action_input = getattr(step, "action_input", None)
        observation = getattr(step, "observation", None)
        # 简报引用必须经过与回答、流式进度和图表相同的资格判断。
        if not AgentOrchestrator._evidence_matches_request(step, symbol, None):
            continue
        refs.append(
            EvidenceRef(
                node_id=_evidence_node_id(alert_id, step, str(action), len(refs)),
                type=str(action),
                provenance=_provenance(step),
                tool_name=str(action),
                source=_source(step),
                observed_at=_observed_at(observation),
                window_start=_window_bound(action_input, observation, start=True),
                window_end=_window_bound(action_input, observation, start=False),
                freshness_ms=_freshness_ms(observation),
                payload_hash=_payload_hash(
                    {"actionInput": action_input, "observation": observation}
                ),
            )
        )
    if not refs:
        refs.append(
            EvidenceRef(
                node_id=f"brief:{_safe_node_segment(alert_id)}:0:evidence_unavailable",
                type="evidence_unavailable",
                provenance="UNKNOWN",
                tool_name=None,
                source="agent-orchestrator",
                payload_hash=_payload_hash({}),
            )
        )
    return refs


def _evidence_node_id(alert_id: str, step: Any, action: str, fallback_index: int) -> str:
    step_index = getattr(step, "step_index", None)
    if step_index is None:
        step_index = fallback_index
    return f"brief:{_safe_node_segment(alert_id)}:{step_index}:{_safe_node_segment(action)}"


def _safe_node_segment(value: Any) -> str:
    text = str(value or "unknown").strip()
    return text or "unknown"


def _provenance(step: object) -> EvidenceProvenance:
    observation = getattr(step, "observation", None)
    if isinstance(observation, dict):
        value = observation.get("provenance") or observation.get("dataProvenance")
        match str(value).upper():
            case "OBSERVED" | "DERIVED" | "SYNTHETIC" as provenance:
                return provenance
    return "UNKNOWN"


def _source(step: Any) -> str:
    observation = getattr(step, "observation", None)
    if isinstance(observation, dict):
        value = _first_present(observation, "source", "dataSource", "exchange")
        if value is not None:
            return str(value)
    action = getattr(step, "action_name", None)
    return str(action or "agent-orchestrator")


def _observed_at(observation: Any) -> int | None:
    if not isinstance(observation, dict):
        return None
    return _int_value(
        _first_present(
            observation,
            "observedAt",
            "observed_at",
            "asOf",
            "as_of",
            "eventTime",
            "event_time",
            "timestamp",
        )
    )


def _window_bound(action_input: Any, observation: Any, *, start: bool) -> int | None:
    keys = (
        ("windowStart", "window_start", "startTime", "start_time", "start")
        if start
        else ("windowEnd", "window_end", "endTime", "end_time", "end")
    )
    if isinstance(observation, dict):
        value = _first_present(observation, *keys)
        if value is not None:
            return _int_value(value)
    if isinstance(action_input, dict):
        value = _first_present(action_input, *keys)
        if value is not None:
            return _int_value(value)
    return None


def _freshness_ms(observation: Any) -> int | None:
    if not isinstance(observation, dict):
        return None
    return _int_value(
        _first_present(
            observation,
            "freshnessMs",
            "freshness_ms",
            "stalenessMs",
            "staleness_ms",
        )
    )


def _first_present(payload: dict[str, Any], *keys: str) -> Any | None:
    for key in keys:
        if key in payload and payload[key] is not None:
            return payload[key]
    return None


def _int_value(value: Any) -> int | None:
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def _payload_hash(payload: Any) -> str:
    encoded = json.dumps(
        payload, sort_keys=True, ensure_ascii=False, default=str, separators=(",", ":")
    )
    return hashlib.sha256(encoded.encode("utf-8")).hexdigest()


def _ensure_summary_citations(summary: str, valid_node_ids: set[str]) -> str:
    fallback = next(iter(valid_node_ids or {"brief:unknown:0:agent_response"}))
    parts = [
        p.strip() for p in summary.replace("！", "。").replace("？", "。").split("。") if p.strip()
    ]
    if not parts:
        return f"简报生成降级，当前仅保留可审查证据。 [{fallback}]"
    cited: list[str] = []
    for part in parts:
        citations = extract_citations(part)
        if any(c not in valid_node_ids for c in citations):
            for citation in citations:
                if citation not in valid_node_ids:
                    part = part.replace(f"[{citation}]", "").strip()
        citations = extract_citations(part)
        if not citations:
            part = f"{part} [{fallback}]"
        cited.append(part)
    return _cap_summary("。".join(cited) + "。", fallback)


def _cap_summary(summary: str, fallback: str) -> str:
    if len(summary) <= MAX_SUMMARY_CHARS:
        return summary
    suffix = f" [{fallback}]。"
    body_limit = max(0, MAX_SUMMARY_CHARS - len(suffix))
    return summary[:body_limit].rstrip(" 。") + suffix


def _sanitize_recommendation(answer: str) -> str:
    text = (answer or "").strip()
    if any(term in text for term in FORBIDDEN_RECOMMENDATION_TERMS):
        return "仅供人工复核；系统保持只读分析状态。"
    if any(pattern.search(text) for pattern in FORBIDDEN_RECOMMENDATION_WORD_PATTERNS):
        return "仅供人工复核；系统保持只读分析状态。"
    return _first_300_chars(text) or "仅供人工复核；系统保持只读分析状态。"


async def _load_historical_hit_rate(
    req: BriefGenerateRequest,
) -> tuple[HistoricalHitRate | None, BriefHistoryStatus]:
    signal = _direction_signal(req.metadata)
    if signal is None:
        return None, BriefHistoryStatus.NOT_APPLICABLE
    try:
        payload = await get_java_client().get_historical_hit_rate(
            req.symbol, signal, horizon_minutes=30
        )
    except JavaApiError:
        logger.warning("自动简报的历史统计读取不可用")
        return None, BriefHistoryStatus.UNAVAILABLE
    if payload is None:
        return None, BriefHistoryStatus.EMPTY
    return HistoricalHitRate(
        sample_count=payload.sample_count,
        win_rate=payload.win_rate,
        avgReturn30m=payload.average_aligned_return,
    ), BriefHistoryStatus.AVAILABLE


def _direction_signal(metadata: dict[str, Any]) -> str | None:
    for key in (
        "directionSignal",
        "direction_signal",
        "modelSignal",
        "model_signal",
        "signal",
        "tradeDirection",
    ):
        value = metadata.get(key)
        if value is None:
            continue
        normalized = str(value).strip().upper()
        if normalized in {"BUY", "SELL", "HOLD"}:
            return normalized
    return None


def _net_spread_pct(req: BriefGenerateRequest) -> float | None:
    if req.alert_type != "ARBITRAGE_OPPORTUNITY":
        return None
    for key in ("netSpreadPct", "net_spread_pct", "spreadPct", "spread_pct"):
        value = req.metadata.get(key)
        if value is not None:
            try:
                return float(value)
            except (TypeError, ValueError):
                return None
    return None


def _first_300_chars(text: str) -> str:
    return (text or "").strip()[:MAX_SUMMARY_CHARS]
