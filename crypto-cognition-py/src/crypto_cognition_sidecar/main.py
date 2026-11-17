"""Crypto Cognition Python Sidecar 应用装配入口。

本模块只负责路由装配、生命周期和全局异常翻译；能力实现位于各自领域包。
"""

from __future__ import annotations

import asyncio
import logging
import os
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, status
from fastapi.responses import JSONResponse

from crypto_cognition_sidecar import __version__
from crypto_cognition_sidecar.api.routes import agent as router_agent
from crypto_cognition_sidecar.api.routes import brief as router_brief
from crypto_cognition_sidecar.api.routes import cognition as cognition_routes
from crypto_cognition_sidecar.api.routes import health as router_health
from crypto_cognition_sidecar.api.routes import models as router_models
from crypto_cognition_sidecar.api.security import (
    close_internal_auth_resources,
    install_internal_auth_middleware,
)
from crypto_cognition_sidecar.config import get_settings

# 日志格式在组合根统一配置。
logging.basicConfig(
    level=os.environ.get("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)-5s %(name)s - %(message)s",
)
logger = logging.getLogger(__name__)

_STARTUP_RETRY_ATTEMPTS = 5
_STARTUP_RETRY_BASE_DELAY_SECONDS = 1.0


async def _initialize_with_retry(label: str, initializer) -> None:
    """对启动期外部依赖做有限重试，最终失败交给 readiness 暴露。"""
    last_error: Exception | None = None
    for attempt in range(1, _STARTUP_RETRY_ATTEMPTS + 1):
        try:
            await initializer()
            if attempt > 1:
                logger.info("%s 初始化成功: attempt=%s", label, attempt)
            return
        except Exception as exc:
            last_error = exc
            if attempt == _STARTUP_RETRY_ATTEMPTS:
                break
            delay = min(_STARTUP_RETRY_BASE_DELAY_SECONDS * (2 ** (attempt - 1)), 15.0)
            logger.warning(
                "%s 初始化失败，将在 %.1fs 后重试 (%s/%s): %s",
                label,
                delay,
                attempt,
                _STARTUP_RETRY_ATTEMPTS,
                type(exc).__name__,
            )
            await asyncio.sleep(delay)
    assert last_error is not None
    raise last_error


@asynccontextmanager
async def lifespan(app: FastAPI):
    # 先绑定 HTTP/健康探针，再在后台完成 PostgreSQL 会话表迁移；
    # 数据库暂时不可达不应阻塞 liveness 和 facts-only 能力。
    s = get_settings()
    logger.info(
        "Cognition-py starting: env=%s budget_redis_policy=%s host=%s port=%s workers=%s",
        s.service.env,
        "fail-closed" if s.budget_fail_closed else "fail-open",
        s.service.host,
        s.service.port,
        s.service.workers,
    )
    from crypto_cognition_sidecar.agent.checkpoint import get_agent_checkpoint_manager
    from crypto_cognition_sidecar.agent.session_store import get_session_store

    session_store = get_session_store()
    app.state.session_store_ready = False
    app.state.session_store_error = None
    checkpoint_manager = get_agent_checkpoint_manager()
    app.state.agent_checkpoint_ready = False
    app.state.agent_checkpoint_error = None

    async def initialize_store() -> None:
        while not app.state.session_store_ready:
            try:
                await _initialize_with_retry("PostgreSQL 会话存储", session_store.initialize)
                app.state.session_store_ready = True
                try:
                    purged = await session_store.purge_expired_sessions(
                        s.agent.agent_session_retention_days
                    )
                    if purged:
                        logger.info("清理过期认知会话: count=%s", purged)
                except Exception:
                    logger.warning("清理过期认知会话失败，保留现有数据继续启动", exc_info=True)
            except Exception as exc:
                app.state.session_store_error = type(exc).__name__
                logger.warning(
                    "PostgreSQL 会话存储尚未就绪，chat 将返回 503；30 秒后继续重试: %s",
                    type(exc).__name__,
                )
                await asyncio.sleep(30)

    store_task = asyncio.create_task(initialize_store(), name="cognition-session-store-init")

    async def initialize_checkpoint() -> None:
        if not s.agent.agent_checkpoint_enabled:
            return
        while not app.state.agent_checkpoint_ready:
            try:
                await _initialize_with_retry(
                    "LangGraph PostgreSQL checkpointer", checkpoint_manager.initialize
                )
                app.state.agent_checkpoint_ready = True
            except Exception as exc:
                app.state.agent_checkpoint_error = type(exc).__name__
                logger.warning(
                    "LangGraph PostgreSQL checkpointer 尚未就绪，Agent 将返回 503；30 秒后继续重试: %s",
                    type(exc).__name__,
                )
                await asyncio.sleep(30)

    checkpoint_task = asyncio.create_task(
        initialize_checkpoint(), name="cognition-agent-checkpoint-init"
    )
    try:
        yield
    finally:
        if not store_task.done():
            store_task.cancel()
            await asyncio.gather(store_task, return_exceptions=True)
        if not checkpoint_task.done():
            checkpoint_task.cancel()
            await asyncio.gather(checkpoint_task, return_exceptions=True)
        # shutdown — 优雅释放持久化池、LLM 网关与 Java 客户端连接
        from crypto_cognition_sidecar.integrations.java_api import get_java_client
        from crypto_cognition_sidecar.llm import get_llm_gateway

        try:
            await session_store.close()
        except Exception:
            logger.warning("关闭 chat session store 失败", exc_info=True)
        try:
            await checkpoint_manager.close()
        except Exception:
            logger.warning("关闭 Agent checkpointer 失败", exc_info=True)
        try:
            await get_llm_gateway().close()
        except Exception:
            logger.warning("关闭 LLM 网关失败", exc_info=True)
        try:
            await get_java_client().close()
        except Exception:
            logger.warning("关闭 Java API 客户端失败", exc_info=True)
        try:
            await close_internal_auth_resources()
        except Exception:
            logger.warning("关闭内部鉴权 replay store 失败", exc_info=True)
        logger.info("Cognition-py 已完成关闭")


app = FastAPI(
    title="Crypto Cognition Python Engine",
    description=(
        "Python AI Sidecar — LLM Gateway, Why-Engine, 受限调查工作流, "
        "NL→CEP Compiler, DQ/Ops diagnosis, Narrative Reports"
    ),
    version=__version__,
    lifespan=lifespan,
)

install_internal_auth_middleware(app)

# 全部端点在各自路由模块声明，组合根仅负责注册。
app.include_router(router_health.router)
app.include_router(router_models.router)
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
