"""Cognition 核心路由 — Why / CEP / 月度复盘 / Ops 诊断

[3.1.0] 端点定义收敛：原先这些端点直挂在 main.py（@app.post），与 agent/caselib/
sandbox/health 的 APIRouter 风格不一致。此处统一收敛为 APIRouter，main.py 仅负责装配。
路径行为不变（Java api-service 网关依赖这些 /api/cognition/* 路径）。

[版本号收敛] 项目已彻底去除接口版本号前缀（v1、v2）；本模块前缀统一为 /api/cognition。

[2026-06-08] 退役孤儿的多智能体 federate 链路（前端无消费者、operator/risk 带 mock
兜底值）：删除 /agent/federate 端点与 coordinating/operator/risk/analyst 四智能体，
对话推理统一由 agent.py 的单循环 ReAct orchestrator 承载。
"""
from __future__ import annotations

import logging

from fastapi import APIRouter, HTTPException, status

from app.cep.cep_compiler import CepRuleCompiler
from app.ops.ops_diagnoser import OpsDiagnoser
from app.report.monthly_reviewer import MonthlyReviewer
from app.schemas import (
    CepCompileRequest,
    CepCompileResponse,
    MonthlyReviewRequest,
    MonthlyReviewResponse,
    OpsDiagnoseRequest,
    OpsDiagnoseResponse,
    WhyRequest,
    WhyResponse,
)
from app.why_engine.why_service import get_why_engine_service

logger = logging.getLogger("app.routers.cognition_core")
router = APIRouter(prefix="/api/cognition", tags=["cognition"])

# 模块级单例（与原 main.py 行为一致）
_why_service = get_why_engine_service()
_cep_compiler = CepRuleCompiler()
_monthly_reviewer = MonthlyReviewer()
_ops_diagnoser = OpsDiagnoser()


@router.post("/why/analyze", response_model=WhyResponse)
async def analyze_why(request: WhyRequest):
    return await _why_service.analyze(request)


@router.post("/cep/compile", response_model=CepCompileResponse)
async def compile_cep(request: CepCompileRequest):
    try:
        compiled = await _cep_compiler.compile(
            natural_language=request.natural_language,
            default_symbol=request.default_symbol,
        )
        return CepCompileResponse(compiled_rule_json=compiled)
    except ValueError as e:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(e)) from e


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
