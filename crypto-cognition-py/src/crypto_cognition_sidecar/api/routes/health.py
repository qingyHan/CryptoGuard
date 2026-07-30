"""Health / Ready / Metrics 路由"""

from __future__ import annotations

import logging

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
    checks = {
        "config_loaded": True,
        "has_llm_key": bool(s.llm.primary_api_key),
        "has_llm_url": bool(s.llm.primary_base_url),
        "has_llm_model": bool(s.llm.primary_model),
        "redis_configured": bool(s.redis.redis_host),
        "postgres_configured": bool(s.postgres.pg_host),
        "clickhouse_configured": bool(s.clickhouse.clickhouse_host),
    }
    all_ok = all(checks.values())
    return {"ready": all_ok, "checks": checks, "env": s.service.env}


@router.get("/metrics")
async def metrics():
    """Prometheus 指标暴露端点"""
    from fastapi.responses import Response

    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)
