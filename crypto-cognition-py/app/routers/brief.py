from __future__ import annotations

import time
import re
from typing import Any, Optional

from fastapi import APIRouter
from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

from app.agent import get_agent_orchestrator
from app.data_access import get_java_client
from app.why_engine.linter import extract_citations

router = APIRouter(prefix="/api/cognition/brief", tags=["brief"])
MAX_SUMMARY_CHARS = 300


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class BriefGenerateRequest(_Base):
    alert_id: str
    symbol: str
    alert_type: str
    severity: str
    trigger_time: int
    metadata: dict[str, Any] = Field(default_factory=dict)
    message: Optional[str] = None
    current_price: Optional[float] = None
    change_percent: Optional[float] = None


class EvidenceRef(_Base):
    node_id: str
    type: str
    provenance: str


class HistoricalHitRate(_Base):
    sample_count: int
    win_rate: float
    avg_return30m: float = Field(alias="avgReturn30m")


class FundingContext(_Base):
    funding_rate_pct: Optional[float] = None
    basis_pct: Optional[float] = None


class BriefResponse(_Base):
    alert_id: str
    symbol: str
    severity: str
    summary: str
    evidence_refs: list[EvidenceRef] = Field(default_factory=list)
    historical_hit_rate: Optional[HistoricalHitRate] = None
    net_spread_pct: Optional[float] = None
    funding_context: Optional[FundingContext] = None
    recommendation: str
    is_advisory_only: bool = True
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
    start = time.perf_counter()
    orch = get_agent_orchestrator()
    agent_response = await orch.run(
        session_id=f"brief-{req.alert_id}",
        symbol=req.symbol,
        query=_build_agent_query(req),
        chat_history=[],
    )

    evidence_refs = _evidence_refs(agent_response.steps)
    valid_node_ids = {ref.node_id for ref in evidence_refs}
    summary = _ensure_summary_citations(_first_300_chars(agent_response.answer), valid_node_ids)
    recommendation = _sanitize_recommendation(agent_response.answer)
    historical_hit_rate = await _load_historical_hit_rate(req)

    return BriefResponse(
        alert_id=req.alert_id,
        symbol=req.symbol,
        severity=req.severity,
        summary=summary,
        evidence_refs=evidence_refs,
        historical_hit_rate=historical_hit_rate,
        net_spread_pct=_net_spread_pct(req),
        funding_context=None,
        recommendation=recommendation,
        is_advisory_only=True,
        model="agent-orchestrator",
        tokens_in=max(0, agent_response.total_tokens),
        tokens_out=0,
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


def _evidence_refs(steps: list[Any]) -> list[EvidenceRef]:
    refs: list[EvidenceRef] = []
    for step in steps:
        action = getattr(step, "action_name", None)
        if not action:
            continue
        refs.append(EvidenceRef(node_id=f"e{len(refs)}", type=str(action), provenance=_provenance(step)))
    if not refs:
        refs.append(EvidenceRef(node_id="e0", type="agent_response", provenance="DERIVED"))
    return refs


def _provenance(step: Any) -> str:
    observation = getattr(step, "observation", None)
    if isinstance(observation, dict):
        value = observation.get("provenance") or observation.get("dataProvenance")
        if str(value).upper() in {"OBSERVED", "DERIVED", "SYNTHETIC"}:
            return str(value).upper()
    return "OBSERVED"


def _ensure_summary_citations(summary: str, valid_node_ids: set[str]) -> str:
    fallback = next(iter(valid_node_ids or {"e0"}))
    parts = [p.strip() for p in summary.replace("！", "。").replace("？", "。").split("。") if p.strip()]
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


async def _load_historical_hit_rate(req: BriefGenerateRequest) -> Optional[HistoricalHitRate]:
    signal = _direction_signal(req.metadata)
    if signal is None:
        return None
    try:
        payload = await get_java_client().get_historical_hit_rate(req.symbol, signal, horizon_minutes=30)
    except Exception:
        return None
    if not payload:
        return None
    return HistoricalHitRate(**payload)


def _direction_signal(metadata: dict[str, Any]) -> Optional[str]:
    for key in ("directionSignal", "direction_signal", "modelSignal", "model_signal", "signal", "tradeDirection"):
        value = metadata.get(key)
        if value is None:
            continue
        normalized = str(value).strip().upper()
        if normalized in {"BUY", "SELL", "HOLD"}:
            return normalized
    return None


def _net_spread_pct(req: BriefGenerateRequest) -> Optional[float]:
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
