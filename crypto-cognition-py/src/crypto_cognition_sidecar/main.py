"""Crypto Cognition Python Sidecar 应用装配入口。

本模块只负责路由装配、生命周期和全局异常翻译；能力实现位于各自领域包。
"""

from __future__ import annotations

import logging
import os
from contextlib import asynccontextmanager

import uvicorn
from fastapi import FastAPI, Request, status
from fastapi.responses import JSONResponse

from crypto_cognition_sidecar import __version__
from crypto_cognition_sidecar.api.routes import agent as router_agent
from crypto_cognition_sidecar.api.routes import brief as router_brief
from crypto_cognition_sidecar.api.routes import cognition as cognition_routes
from crypto_cognition_sidecar.api.routes import health as router_health
from crypto_cognition_sidecar.api.security import install_internal_auth_middleware
from crypto_cognition_sidecar.config import get_settings

# 日志格式在组合根统一配置。
logging.basicConfig(
    level=os.environ.get("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)-5s %(name)s - %(message)s",
)
logger = logging.getLogger(__name__)


@asynccontextmanager
async def lifespan(app: FastAPI):
    # 启动阶段先读取并验证配置，再完成会话存储迁移和过期数据清理。
    s = get_settings()
    logger.info(
        "Cognition-py starting: env=%s host=%s port=%s workers=%s",
        s.service.env,
        s.service.host,
        s.service.port,
        s.service.workers,
    )
    # 对话账本是 Sidecar 的强依赖；schema/index 迁移必须在开始接收请求前完成。
    from crypto_cognition_sidecar.agent.session_store import get_session_store

    session_store = get_session_store()
    await session_store.initialize()
    try:
        purged = await session_store.purge_expired_sessions(s.agent.agent_session_retention_days)
        if purged:
            logger.info("清理过期认知会话: count=%s", purged)
    except Exception:
        logger.warning("清理过期认知会话失败，保留现有数据继续启动", exc_info=True)
    try:
        yield
    finally:
        # shutdown — 优雅释放持久化池、LLM 网关与 Java 客户端连接
        from crypto_cognition_sidecar.integrations.java_api import get_java_client
        from crypto_cognition_sidecar.llm import get_llm_gateway

        try:
            await session_store.close()
        except Exception:
            logger.warning("关闭 chat session store 失败", exc_info=True)
        try:
            await get_llm_gateway().close()
        except Exception:
            logger.warning("关闭 LLM 网关失败", exc_info=True)
        try:
            await get_java_client().close()
        except Exception:
            logger.warning("关闭 Java API 客户端失败", exc_info=True)
        logger.info("Cognition-py 已完成关闭")


app = FastAPI(
    title="Crypto Cognition Python Engine",
    description=(
        "Python AI Sidecar — LLM Gateway, Why-Engine, Agent ReAct, "
        "NL→CEP Compiler, DQ/Ops diagnosis, Narrative Reports"
    ),
    version=__version__,
    lifespan=lifespan,
)

install_internal_auth_middleware(app)

# 全部端点在各自路由模块声明，组合根仅负责注册。
app.include_router(router_health.router)
app.include_router(router_agent.router)
app.include_router(router_brief.router)
app.include_router(cognition_routes.router)


@app.exception_handler(Exception)
async def global_exception_handler(request: Request, exc: Exception) -> JSONResponse:
    logger.error("Global exception: %s", exc, exc_info=True)
    return JSONResponse(
        status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
        content={"detail": "Internal Server Error"},
    )


if __name__ == "__main__":
    s = get_settings()
    uvicorn.run(
        "crypto_cognition_sidecar.main:app",
        host=s.service.host,
        port=s.service.port,
        reload=(s.service.env == "dev"),
        log_level=s.service.log_level.lower(),
    )
