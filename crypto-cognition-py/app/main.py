"""Crypto Cognition Python Sidecar — Entry Point

启动方式：
    本地  : uvicorn app.main:app --reload --port 8090
    容器  : 见 Dockerfile CMD

[3.1.0] main.py 仅负责 app 装配（router 注册 + 生命周期 + 全局异常）。
具体端点定义全部下沉到 app/routers/*（health / agent / caselib / sandbox / cognition_core）。
"""
from __future__ import annotations

import logging
import os
from contextlib import asynccontextmanager

import uvicorn
from fastapi import FastAPI, status
from fastapi.responses import JSONResponse

from app.routers import agent as router_agent
from app.routers import brief as router_brief
from app.routers import caselib as router_caselib
from app.routers import health as router_health
from app.routers import cognition_core as router_cognition_core
from app.routers import sandbox as router_sandbox
from app.security import install_internal_auth_middleware
from app.settings import get_settings

# Logging config
logging.basicConfig(
    level=os.environ.get("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)-5s %(name)s - %(message)s",
)
logger = logging.getLogger("app.main")


@asynccontextmanager
async def lifespan(app: FastAPI):
    # startup
    s = get_settings()
    logger.info(
        "Cognition-py starting: env=%s host=%s port=%s workers=%s",
        s.service.env,
        s.service.host,
        s.service.port,
        s.service.workers,
    )
    yield
    # shutdown — 优雅释放 LLM 网关与 Java 客户端连接
    from app.data_access import get_java_client
    from app.llm import get_llm_gateway

    try:
        await get_llm_gateway().close()
    except Exception:
        logger.warning("LLM gateway close failed during shutdown", exc_info=True)
    try:
        await get_java_client().close()
    except Exception:
        logger.warning("Java client close failed during shutdown", exc_info=True)
    logger.info("Cognition-py shutdown complete")


app = FastAPI(
    title="Crypto Cognition Python Engine",
    description=(
        "Python AI Sidecar — LLM Gateway, Why-Engine, Agent ReAct, Multi-Agent, "
        "Counterfactual Replay, NL→CEP Compiler, Case Library, Narrative Reports"
    ),
    version="3.1.0",
    lifespan=lifespan,
)

install_internal_auth_middleware(app)

# Register routers — 全部端点定义在各自 router 模块
app.include_router(router_health.router)
app.include_router(router_agent.router)
app.include_router(router_brief.router)
app.include_router(router_caselib.router)
app.include_router(router_sandbox.router)
app.include_router(router_cognition_core.router)  # cognition 核心端点（why/cep/review/ops）


@app.exception_handler(Exception)
async def global_exception_handler(request, exc):
    logger.error("Global exception: %s", exc, exc_info=True)
    return JSONResponse(
        status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
        content={"detail": f"Internal Server Error: {exc}"},
    )


if __name__ == "__main__":
    s = get_settings()
    uvicorn.run(
        "app.main:app",
        host=s.service.host,
        port=s.service.port,
        reload=(s.service.env == "dev"),
        log_level=s.service.log_level.lower(),
    )
