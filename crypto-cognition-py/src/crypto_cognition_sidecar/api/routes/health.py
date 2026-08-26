"""Health / Ready / Metrics 路由"""

from __future__ import annotations

import asyncio
import logging
import os

import asyncpg
import httpx
import redis.asyncio as redis
from fastapi import APIRouter
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from crypto_cognition_sidecar.config import get_settings

logger = logging.getLogger("crypto_cognition_sidecar.api.routes.health")
router = APIRouter(tags=["health"])


@router.get("/health")
async def health() -> dict:
    """Liveness probe — 进程存活即返回 UP"""
    return {"status": "UP", "engine": "python", "service": "crypto-cognition-py"}


@router.get("/ready")
async def ready() -> dict:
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
    forced_local = os.getenv("COGNITION_LOCAL_NO_LLM", "").lower() in {"1", "true", "yes"}
    llm_configured = (not forced_local) and bool(
        s.llm.primary_api_key and s.llm.primary_base_url and s.llm.primary_model
    )
    llm_required = s.service.env == "prod"
    checks = {
        "config_loaded": True,
        "llm_configured": llm_configured,
        "redis_reachable": redis_reachable,
        "postgres_reachable": postgres_reachable,
        "clickhouse_reachable": clickhouse_reachable,
    }
    dependencies_ready = redis_reachable and postgres_reachable and clickhouse_reachable
    all_ok = dependencies_ready and (llm_configured or not llm_required)
    return {
        "ready": all_ok,
        "degraded": not llm_configured,
        "inferenceMode": "llm" if llm_configured else "deterministic",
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
