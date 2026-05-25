"""Crypto Cognition Python Sidecar — Entry Point

启动方式：
    本地  : uvicorn app.main:app --reload --port 8090
    容器  : 见 Dockerfile CMD
"""
from __future__ import annotations

import logging
import os

import uvicorn
from fastapi import FastAPI, HTTPException, status
from fastapi.responses import JSONResponse

from app.agents.coordinating_agent import CoordinatingAgent
from app.cep.cep_compiler import CepRuleCompiler
from app.ops.ops_diagnoser import OpsDiagnoser
from app.report.monthly_reviewer import MonthlyReviewer
from app.routers import agent as router_agent
from app.routers import caselib as router_caselib
from app.routers import health as router_health
from app.routers import sandbox as router_sandbox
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
from app.settings import get_settings
from app.why_engine.why_service import get_why_engine_service

# Logging config
logging.basicConfig(
    level=os.environ.get("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)-5s %(name)s - %(message)s",
)
logger = logging.getLogger("app.main")


app = FastAPI(
    title="Crypto Cognition Python Engine",
    description=(
        "Python AI Sidecar — LLM Gateway, Why-Engine, Agent ReAct, Multi-Agent, "
        "Counterfactual Replay, NL→CEP Compiler, Case Library, Narrative Reports"
    ),
    version="2.0.0",
)

# Register routers
app.include_router(router_health.router)
app.include_router(router_agent.router)
app.include_router(router_caselib.router)
app.include_router(router_sandbox.router)


# 历史 v1 服务（保留兼容）：多 agent、CEP、月度、ops、why
why_service = get_why_engine_service()
coordinating_agent = CoordinatingAgent()
cep_compiler = CepRuleCompiler()
monthly_reviewer = MonthlyReviewer()
ops_diagnoser = OpsDiagnoser()


@app.exception_handler(Exception)
async def global_exception_handler(request, exc):
    logger.error("Global exception: %s", exc, exc_info=True)
    return JSONResponse(
        status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
        content={"detail": f"Internal Server Error: {exc}"},
    )


# ────────────────────────────────────────────────────────────────────────
# v1 兼容路由（保留旧客户端可调）
# ────────────────────────────────────────────────────────────────────────
@app.post("/api/v1/cognition/why/analyze", response_model=WhyResponse)
async def analyze_why(request: WhyRequest):
    return await why_service.analyze(request)


@app.post("/api/v1/cognition/agent/federate", response_model=FederatedAgentResponse)
async def federate_agents(request: FederatedAgentRequest):
    result = await coordinating_agent.federate(
        user_id=request.user_id,
        symbol=request.symbol,
        query=request.query,
        position_size=request.position_size,
        similar_cases=request.similar_cases,
    )
    return FederatedAgentResponse.model_validate(result)


@app.post("/api/v1/cognition/cep/compile", response_model=CepCompileResponse)
async def compile_cep(request: CepCompileRequest):
    try:
        compiled = await cep_compiler.compile(
            natural_language=request.natural_language,
            default_symbol=request.default_symbol,
        )
        return CepCompileResponse(compiled_rule_json=compiled)
    except ValueError as e:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(e))


@app.post("/api/v1/cognition/review/monthly", response_model=MonthlyReviewResponse)
async def generate_monthly_review(request: MonthlyReviewRequest):
    report_md = await monthly_reviewer.generate_review(
        user_id=request.user_id,
        year=request.year,
        month=request.month,
        verdict_win_rate=request.verdict_win_rate,
        decision_history_json=request.decision_history_json,
    )
    return MonthlyReviewResponse(report_markdown=report_md)


@app.post("/api/v1/cognition/ops/diagnose", response_model=OpsDiagnoseResponse)
async def diagnose_ops(request: OpsDiagnoseRequest):
    diagnosis_md = await ops_diagnoser.diagnose(
        jvm_metrics_json=request.jvm_metrics_json,
        git_log_json=request.git_log_json,
    )
    return OpsDiagnoseResponse(diagnosis_markdown=diagnosis_md)


@app.on_event("startup")
async def on_startup():
    s = get_settings()
    logger.info(
        "Cognition-py starting: env=%s host=%s port=%s workers=%s",
        s.service.env,
        s.service.host,
        s.service.port,
        s.service.workers,
    )


@app.on_event("shutdown")
async def on_shutdown():
    from app.data_access import get_java_client
    from app.llm import get_llm_gateway

    try:
        await get_llm_gateway().close()
    except Exception:
        pass
    try:
        await get_java_client().close()
    except Exception:
        pass
    logger.info("Cognition-py shutdown complete")


if __name__ == "__main__":
    s = get_settings()
    uvicorn.run(
        "app.main:app",
        host=s.service.host,
        port=s.service.port,
        reload=(s.service.env == "dev"),
        log_level=s.service.log_level.lower(),
    )
