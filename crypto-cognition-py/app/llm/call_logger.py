"""LLM 调用日志记录（结构化 + ClickHouse 入库）。

写入表：cog_llm_call_log（DDL 见 docker/clickhouse/init/20-layered-schema.sql）
失败时降级为本地结构化日志，不阻断主流程。
"""
from __future__ import annotations

import logging
from datetime import datetime
from typing import Optional

import clickhouse_connect

from app.llm.schemas import LlmResponse
from app.settings import get_settings

logger = logging.getLogger("app.llm.call_logger")


class LlmCallLogger:
    def __init__(self) -> None:
        self._client: Optional[clickhouse_connect.driver.AsyncClient] = None

    async def _c(self):
        if self._client is None:
            s = get_settings().clickhouse
            self._client = await clickhouse_connect.get_async_client(
                host=s.clickhouse_host,
                port=s.clickhouse_port,
                username=s.clickhouse_user,
                password=s.clickhouse_password,
                database=s.clickhouse_database,
            )
        return self._client

    async def record(self, resp: LlmResponse, cost_usd: float = 0.0) -> None:
        """异步写入；失败仅 debug 日志。"""
        try:
            c = await self._c()
            await c.insert(
                "cog_llm_call_log",
                [
                    [
                        datetime.utcnow(),
                        resp.purpose.value,
                        resp.correlation_id,
                        resp.model,
                        resp.provider,
                        resp.tokens_in,
                        resp.tokens_out,
                        resp.latency_ms,
                        "ok" if not resp.is_template else "template_fallback",
                        cost_usd,
                        resp.cached,
                        resp.fallback_used,
                        resp.fallback_reason or "",
                    ]
                ],
                column_names=[
                    "created_at",
                    "purpose",
                    "correlation_id",
                    "model",
                    "provider",
                    "tokens_in",
                    "tokens_out",
                    "latency_ms",
                    "status",
                    "cost_usd",
                    "cached",
                    "fallback_used",
                    "fallback_reason",
                ],
            )
        except Exception as e:
            logger.debug("LLM call log write failed: %s", e)
        # 结构化日志兜底
        logger.info(
            "llm_call purpose=%s provider=%s model=%s tokens=%d+%d latency=%dms cached=%s fallback=%s",
            resp.purpose.value,
            resp.provider,
            resp.model,
            resp.tokens_in,
            resp.tokens_out,
            resp.latency_ms,
            resp.cached,
            resp.fallback_used,
        )

    async def close(self) -> None:
        if self._client is not None:
            await self._client.close()
            self._client = None


_singleton: Optional[LlmCallLogger] = None


def get_llm_call_logger() -> LlmCallLogger:
    global _singleton
    if _singleton is None:
        _singleton = LlmCallLogger()
    return _singleton
