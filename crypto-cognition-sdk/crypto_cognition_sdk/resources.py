"""Resource 层 — 每个子领域一个类，对应 FastAPI router

  WhyResource     → /api/v1/cognition/why/*
  AgentResource   → /api/v1/cognition/agent/*
  CaseLibResource → /api/v1/cognition/caselib/*
  CepResource     → /api/v1/cognition/cep/*
  OpsResource     → /api/v1/cognition/ops/*
  SandboxResource → /api/v1/cognition/sandbox/*
  ReviewResource  → /api/v1/cognition/review/*
"""
from __future__ import annotations

from typing import Any, Optional

from crypto_cognition_sdk.models import (
    AgentMessage,
    CaseRecord,
    EvidenceNode,
    FederatedAgentResponse,
    WhyResponse,
)
from crypto_cognition_sdk.transport import HttpTransport


class _BaseResource:
    def __init__(self, transport: HttpTransport) -> None:
        self._t = transport


# ─────────────────────────────────────────────────────────────────
class WhyResource(_BaseResource):
    """Why-Engine 因果分析"""

    async def analyze(
        self,
        trigger: dict[str, Any],
        ranked_nodes: list[dict[str, Any]] | None = None,
        correlation_id: Optional[str] = None,
    ) -> WhyResponse:
        """对一条 MarketEvent 触发因果分析。

        :param trigger: MarketEvent dict（event_id / event_type / symbol / trigger_time / message / payload_json）
        :param ranked_nodes: 可选；若为空则由服务端 EvidenceGraphBuilder 自行构图
        :param correlation_id: 追踪 ID
        """
        body = {"trigger": trigger, "ranked_nodes": ranked_nodes or [], "correlation_id": correlation_id}
        data = await self._t.request("POST", "/api/v1/cognition/why/analyze", json_body=body)
        return WhyResponse.model_validate(data)


# ─────────────────────────────────────────────────────────────────
class AgentResource(_BaseResource):
    """ReAct Agent + Multi-Agent 联邦"""

    async def chat(
        self,
        symbol: str,
        message: str,
        session_id: Optional[str] = None,
        max_steps: int = 8,
        token_budget: int = 30000,
    ) -> AgentMessage:
        body = {
            "symbol": symbol,
            "message": message,
            "sessionId": session_id,
            "maxSteps": max_steps,
            "tokenBudget": token_budget,
        }
        data = await self._t.request("POST", "/api/v1/cognition/agent/run", json_body=body)
        return AgentMessage.model_validate(data)

    async def federate(
        self,
        user_id: int,
        symbol: str,
        query: str,
        position_size: float,
    ) -> FederatedAgentResponse:
        body = {
            "userId": user_id,
            "symbol": symbol,
            "query": query,
            "positionSize": position_size,
        }
        data = await self._t.request("POST", "/api/v1/cognition/agent/federate", json_body=body)
        return FederatedAgentResponse.model_validate(data)

    async def list_tools(self) -> list[dict[str, Any]]:
        data = await self._t.request("GET", "/api/v1/cognition/agent/tools")
        return data if isinstance(data, list) else data.get("tools", [])


# ─────────────────────────────────────────────────────────────────
class CaseLibResource(_BaseResource):
    """Case Library — 向量召回 + 索引 + 回标"""

    async def index(
        self,
        symbol: str,
        event_type: str,
        feature_dict: dict[str, Any],
        message: Optional[str] = None,
        trigger_time: Optional[str] = None,
    ) -> str:
        body = {
            "symbol": symbol,
            "eventType": event_type,
            "featureDict": feature_dict,
            "message": message,
            "triggerTime": trigger_time,
        }
        data = await self._t.request("POST", "/api/v1/cognition/caselib/index", json_body=body)
        return data.get("case_id") or data.get("caseId") or ""

    async def recall(
        self,
        feature_dict: Optional[dict[str, Any]] = None,
        feature_vec: Optional[list[float]] = None,
        k: int = 5,
        symbol_filter: Optional[str] = None,
    ) -> list[CaseRecord]:
        body = {
            "featureDict": feature_dict,
            "featureVec": feature_vec,
            "k": k,
            "symbolFilter": symbol_filter,
        }
        data = await self._t.request("POST", "/api/v1/cognition/caselib/recall", json_body=body)
        rows = data.get("cases", []) if isinstance(data, dict) else data
        return [CaseRecord.model_validate(r) for r in rows]

    async def backfill(
        self,
        case_id: str,
        post_return_30m: Optional[float] = None,
        post_return_2h: Optional[float] = None,
        max_drawdown_30m: Optional[float] = None,
        max_drawdown_2h: Optional[float] = None,
        new_status: str = "COMPLETED",
    ) -> bool:
        body = {
            "caseId": case_id,
            "postReturn30m": post_return_30m,
            "postReturn2h": post_return_2h,
            "maxDrawdown30m": max_drawdown_30m,
            "maxDrawdown2h": max_drawdown_2h,
            "newStatus": new_status,
        }
        data = await self._t.request("POST", "/api/v1/cognition/caselib/backfill", json_body=body)
        return bool(data.get("updated", False))


# ─────────────────────────────────────────────────────────────────
class CepResource(_BaseResource):
    """自然语言 → Flink CEP 编译"""

    async def compile(self, natural_language: str, default_symbol: str = "BTCUSDT") -> str:
        body = {"naturalLanguage": natural_language, "defaultSymbol": default_symbol}
        data = await self._t.request("POST", "/api/v1/cognition/cep/compile", json_body=body)
        return data.get("compiled_rule_json") or data.get("compiledRuleJson") or ""


# ─────────────────────────────────────────────────────────────────
class OpsResource(_BaseResource):
    """Ops Copilot 故障归因"""

    async def diagnose(self, jvm_metrics_json: str, git_log_json: str) -> str:
        body = {"jvmMetricsJson": jvm_metrics_json, "gitLogJson": git_log_json}
        data = await self._t.request("POST", "/api/v1/cognition/ops/diagnose", json_body=body)
        return data.get("diagnosis_markdown") or data.get("diagnosisMarkdown") or ""


# ─────────────────────────────────────────────────────────────────
class SandboxResource(_BaseResource):
    """Counterfactual Replay 沙箱"""

    async def replay(
        self,
        symbol: str,
        target_time: str,
        exclude_whale_tx_hash: Optional[str] = None,
    ) -> dict[str, Any]:
        body = {
            "symbol": symbol,
            "targetTime": target_time,
            "excludeWhaleTxHash": exclude_whale_tx_hash,
        }
        return await self._t.request("POST", "/api/v1/cognition/sandbox/replay", json_body=body)


# ─────────────────────────────────────────────────────────────────
class ReviewResource(_BaseResource):
    """月度个人决策复盘"""

    async def monthly(
        self,
        user_id: int,
        year: int,
        month: int,
        verdict_win_rate: float,
        decision_history_json: str,
    ) -> str:
        body = {
            "userId": user_id,
            "year": year,
            "month": month,
            "verdictWinRate": verdict_win_rate,
            "decisionHistoryJson": decision_history_json,
        }
        data = await self._t.request("POST", "/api/v1/cognition/review/monthly", json_body=body)
        return data.get("report_markdown") or data.get("reportMarkdown") or ""
