"""v1 兼容路由 — Why / Multi-Agent Federate / CEP / 月度复盘 / Ops 诊断

[3.1.0] 端点定义收敛：原先这 5 个端点直挂在 main.py（@app.post），与 agent/caselib/
sandbox/health 的 APIRouter 风格不一致。此处统一收敛为 APIRouter，main.py 仅负责装配。
路径与行为保持完全不变（Java api-service 网关依赖这些 /api/v1/cognition/* 路径）。
"""
from __future__ import annotations

import logging

from fastapi import APIRouter, HTTPException, status

from app.agents.coordinating_agent import CoordinatingAgent
from app.cep.cep_compiler import CepRuleCompiler
from app.ops.ops_diagnoser import OpsDiagnoser
from app.report.monthly_reviewer import MonthlyReviewer
from app.schemas import (
    CepCompileRequest,
    CepCompileResponse,
    FederatedAgentRequest,
    FederatedAgentResponse,
    MonthlyReviewRequest,
    MonthlyReviewResponse,
    OpsDiagnoseRequest,
    OpsDiagnoseResponse,
    WhyRequest,
    WhyResponse,
)
from app.why_engine.why_service import get_why_engine_service

logger = logging.getLogger("app.routers.legacy_v1")
router = APIRouter(prefix="/api/v1/cognition", tags=["v1-compat"])

# 模块级单例（与原 main.py 行为一致）
_why_service = get_why_engine_service()
_coordinating_agent = CoordinatingAgent()
_cep_compiler = CepRuleCompiler()
_monthly_reviewer = MonthlyReviewer()
_ops_diagnoser = OpsDiagnoser()


@router.post("/why/analyze", response_model=WhyResponse)
async def analyze_why(request: WhyRequest):
    return await _why_service.analyze(request)


@router.post("/agent/federate", response_model=FederatedAgentResponse)
async def federate_agents(request: FederatedAgentRequest):
    result = await _coordinating_agent.federate(
        user_id=request.user_id,
        symbol=request.symbol,
        query=request.query,
        position_size=request.position_size,
        similar_cases=request.similar_cases,
    )
    return FederatedAgentResponse.model_validate(result)


@router.post("/cep/compile", response_model=CepCompileResponse)
async def compile_cep(request: CepCompileRequest):
    try:
        compiled = await _cep_compiler.compile(
            natural_language=request.natural_language,
            default_symbol=request.default_symbol,
        )
        return CepCompileResponse(compiled_rule_json=compiled)
    except ValueError as e:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(e))


@router.post("/review/monthly", response_model=MonthlyReviewResponse)
async def generate_monthly_review(request: MonthlyReviewRequest):
    report_md = await _monthly_reviewer.generate_review(
        user_id=request.user_id,
        year=request.year,
        month=request.month,
        verdict_win_rate=request.verdict_win_rate,
        decision_history_json=request.decision_history_json,
    )
    return MonthlyReviewResponse(report_markdown=report_md)


@router.post("/ops/diagnose", response_model=OpsDiagnoseResponse)
async def diagnose_ops(request: OpsDiagnoseRequest):
    diagnosis_md = await _ops_diagnoser.diagnose(
        jvm_metrics_json=request.jvm_metrics_json,
        git_log_json=request.git_log_json,
    )
    return OpsDiagnoseResponse(diagnosis_markdown=diagnosis_md)
