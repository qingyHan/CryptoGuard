"""Health / Ready / Metrics 路由"""

from __future__ import annotations

import asyncio
import logging

import asyncpg
import httpx
import redis.asyncio as redis
from fastapi import APIRouter, Request
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.configuration import configuration_snapshot, llm_configured
from crypto_cognition_sidecar.models.inference import inspect_configured_artifact

logger = logging.getLogger("crypto_cognition_sidecar.api.routes.health")
router = APIRouter(tags=["health"])


@router.get("/internal/configuration/llm")
async def llm_configuration() -> dict:
    """内部鉴权保护的配置存在性快照；外部访问仍需 Java 管理员鉴权。"""
    return configuration_snapshot(get_settings())


@router.get("/health")
async def health() -> dict:
    """Liveness probe — 进程存活即返回 UP"""
    return {"status": "UP", "engine": "python", "service": "crypto-cognition-py"}


@router.get("/capabilities")
async def capabilities(request: Request = None) -> dict:  # type: ignore[assignment]
    """返回能力状态，不把依赖缺失包装成整体服务故障。"""
    settings = get_settings()
    app = getattr(request, "app", None) if request is not None else None
    state = getattr(app, "state", None)
    agent_settings = getattr(settings, "agent", None)
    checkpoint_enabled = bool(getattr(agent_settings, "agent_checkpoint_enabled", False))
    checkpoint_ready = bool(getattr(state, "agent_checkpoint_ready", False)) if state else False
    session_ready = bool(getattr(state, "session_store_ready", False)) if state else False
    has_llm = llm_configured(settings)
    prediction_available, prediction_reason, prediction_digest = inspect_configured_artifact()
    java_settings = getattr(settings, "java_api", None)
    case_recall_configured = bool(
        str(getattr(java_settings, "java_api_base_url", "")).strip()
        and str(getattr(java_settings, "java_api_internal_token", "")).strip()
    )
    session_store_status = "AVAILABLE" if session_ready else "UNAVAILABLE"
    return {
        "service": "crypto-cognition-py",
        # facts-only 只依赖 Java 事实工具和本地确定性汇总，不应因持久会话库
        # 暂时不可用而被错误标记为不可用。
        "factsOnly": {"status": "AVAILABLE", "reason": None},
        "sessionStore": {
            "status": session_store_status,
            "reason": None if session_ready else "postgres_session_store_unavailable",
        },
        "agent": {
            "status": "AVAILABLE"
            if has_llm and (not checkpoint_enabled or checkpoint_ready)
            else "UNAVAILABLE",
            "reason": (
                "LLM_NOT_CONFIGURED"
                if not has_llm
                else "AGENT_CHECKPOINT_UNAVAILABLE"
                if checkpoint_enabled and not checkpoint_ready
                else None
            ),
        },
        "prediction": {
            "status": "AVAILABLE" if prediction_available else "UNAVAILABLE",
            "reason": prediction_reason,
            "artifactDigest": prediction_digest,
        },
        "knowledge": {
            "status": "AVAILABLE",
            "reason": None,
            "source": "approved-project-knowledge",
        },
        "caseRecall": {
            "status": "CONFIGURED" if case_recall_configured else "UNAVAILABLE",
            "reason": None if case_recall_configured else "JAVA_API_AUTH_NOT_CONFIGURED",
        },
        "checkpoint": {
            "status": "AVAILABLE"
            if checkpoint_enabled and checkpoint_ready
            else "DISABLED"
            if not checkpoint_enabled
            else "UNAVAILABLE",
            "reason": None
            if checkpoint_ready or not checkpoint_enabled
            else "POSTGRES_CHECKPOINTER_UNAVAILABLE",
        },
        "llmConfigured": has_llm,
        "environment": settings.service.env,
    }


@router.get("/ready")
async def ready(request: Request = None) -> dict:  # type: ignore[assignment]
    """Readiness probe — 检查关键依赖（LLM keys / Redis / PG / CH 可达性）

    生产环境推荐 Java 侧通过本端点判定是否流量切入。
    """
    s = get_settings()
    probe_results = await asyncio.gather(
        _probe_redis(s.redis),
        _probe_postgres(s.postgres),
        _probe_clickhouse(s.clickhouse),
        return_exceptions=True,
    )
    redis_reachable, postgres_reachable, clickhouse_reachable = (
        result is True for result in probe_results
    )
    has_llm = llm_configured(s)
    llm_required = s.service.env == "prod"
    checkpoint_enabled = bool(getattr(getattr(s, "agent", None), "agent_checkpoint_enabled", False))
    checkpoint_ready = bool(
        getattr(getattr(request, "app", None), "state", None)
        and getattr(request.app.state, "agent_checkpoint_ready", False)
    )
    session_store_ready = bool(
        getattr(getattr(request, "app", None), "state", None)
        and getattr(request.app.state, "session_store_ready", False)
    )
    # 没有应用状态的单元调用代表 lifespan 之前的本地路径；生产请求必须经过
    # FastAPI 生命周期并明确返回就绪状态。直接调用测试路径保持依赖探针语义，
    # 不把不存在的 app state 误判成迁移失败。
    if not checkpoint_enabled and request is None:
        checkpoint_ready = True
    if request is None:
        session_store_ready = True
    checks = {
        "config_loaded": True,
        "llm_configured": has_llm,
        "redis_reachable": redis_reachable,
        "postgres_reachable": postgres_reachable,
        "clickhouse_reachable": clickhouse_reachable,
        "session_store_ready": session_store_ready,
        "agent_checkpoint_ready": checkpoint_ready if checkpoint_enabled else True,
    }
    dependencies_ready = (
        redis_reachable
        and postgres_reachable
        and clickhouse_reachable
        and session_store_ready
        and (checkpoint_ready if checkpoint_enabled else True)
    )
    all_ok = dependencies_ready and (has_llm or not llm_required)
    return {
        "ready": all_ok,
        "degraded": not has_llm,
        "inferenceMode": "llm" if has_llm else "deterministic",
        "capabilities": {
            "factsOnly": dependencies_ready,
            "llmAssisted": has_llm,
            "agent": has_llm,
        },
        "checks": checks,
        "env": s.service.env,
    }


async def _probe_redis(settings) -> bool:
    client = redis.Redis.from_url(
        settings.url,
        socket_connect_timeout=0.75,
        socket_timeout=0.75,
    )
    try:
        return bool(await asyncio.wait_for(client.ping(), timeout=1.0))
    except Exception as exc:  # noqa: BLE001 - readiness 必须把依赖异常折叠为 false
        logger.debug("Redis readiness probe failed: %s", type(exc).__name__)
        return False
    finally:
        try:
            await client.aclose()
        except Exception as exc:  # noqa: BLE001 - 关闭失败不能覆盖真实探针结果
            logger.debug("Redis readiness client close failed: %s", type(exc).__name__)


async def _probe_postgres(settings) -> bool:
    connection = None
    try:
        connection = await asyncpg.connect(
            host=settings.pg_host,
            port=settings.pg_port,
            database=settings.pg_database,
            user=settings.pg_user,
            password=settings.pg_password or None,
            ssl=False if settings.pg_sslmode == "disable" else settings.pg_sslmode,
            timeout=1.0,
        )
        return await connection.fetchval("SELECT 1") == 1
    except Exception as exc:  # noqa: BLE001 - readiness 必须把依赖异常折叠为 false
        logger.debug("PostgreSQL readiness probe failed: %s", type(exc).__name__)
        return False
    finally:
        if connection is not None:
            try:
                await connection.close(timeout=1.0)
            except Exception as exc:  # noqa: BLE001 - 关闭失败不能把 ready 端点变成 500
                logger.debug("PostgreSQL readiness connection close failed: %s", type(exc).__name__)


async def _probe_clickhouse(settings) -> bool:
    scheme = "https" if settings.clickhouse_secure else "http"
    auth = None
    if settings.clickhouse_user:
        auth = httpx.BasicAuth(settings.clickhouse_user, settings.clickhouse_password)
    try:
        # 这是本地依赖探针。Windows 下 httpx 可能读取机器级代理，即使进程环境未设置
        # HTTP(S)_PROXY；该代理可能对回环地址返回 502。关闭环境代理继承，确保
        # ready 结果只反映 ClickHouse 本身。
        async with httpx.AsyncClient(timeout=1.0, auth=auth, trust_env=False) as client:
            response = await client.get(
                f"{scheme}://{settings.clickhouse_host}:{settings.clickhouse_port}/ping"
            )
            return response.status_code == 200 and response.text.strip() == "Ok."
    except Exception as exc:  # noqa: BLE001 - readiness 必须把依赖异常折叠为 false
        logger.debug("ClickHouse readiness probe failed: %s", type(exc).__name__)
        return False


@router.get("/metrics")
async def metrics():
    """Prometheus 指标暴露端点"""
    from fastapi.responses import Response

    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)
