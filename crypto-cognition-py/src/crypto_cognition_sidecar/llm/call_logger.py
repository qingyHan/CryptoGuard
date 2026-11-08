"""LLM 调用日志记录（结构化 + ClickHouse 入库）。

写入表：cog_llm_call_log（DDL 见 docker/clickhouse/init/schema-00-layered.sql）
写入失败记 warning 并计数（cognition_llm_call_log_write_failures_total），
不阻断主流程；结构化 INFO 日志照常输出，审计内容不丢。
"""

from __future__ import annotations

import asyncio
import logging
from datetime import UTC, datetime

import clickhouse_connect

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmResponse
from crypto_cognition_sidecar.observability.metrics import record_llm_call_log_write_failure

logger = logging.getLogger("crypto_cognition_sidecar.llm.call_logger")


def compute_cost_usd(resp: LlmResponse) -> float:
    """按配置的价目表折算本次调用成本（美元）。

    价目未配置（两项单价都为 0）时返回 0.0——表示"未计价"，
    不用估算值冒充真实成本。运维需要成本看板时，
    通过 ``COGNITION_LLM_PRICE_INPUT_PER_1M_USD`` /
    ``COGNITION_LLM_PRICE_OUTPUT_PER_1M_USD`` 注入实际单价。
    """
    llm = get_settings().llm
    if not llm.price_input_per_1m_usd and not llm.price_output_per_1m_usd:
        return 0.0
    return (
        resp.tokens_in * llm.price_input_per_1m_usd + resp.tokens_out * llm.price_output_per_1m_usd
    ) / 1_000_000


class LlmCallLogger:
    def __init__(self) -> None:
        self._client: clickhouse_connect.driver.AsyncClient | None = None
        self._client_lock = asyncio.Lock()

    async def _c(self):
        if self._client is None:
            async with self._client_lock:
                if self._client is None:
                    s = get_settings().clickhouse
                    self._client = await clickhouse_connect.get_async_client(
                        host=s.clickhouse_host,
                        port=s.clickhouse_port,
                        username=s.clickhouse_user,
                        password=s.clickhouse_password,
                        database=s.clickhouse_database,
                        secure=s.clickhouse_secure,
                    )
        return self._client

    @staticmethod
    def resolve_status(resp: LlmResponse) -> str:
        """区分 ok / template_fallback / unpriced。

        ``unpriced`` 让看板能把"成本为 0 是因为没配价目"与"成本真的很低"区分开，
        避免把一张全 0 的成本趋势图误读成"开销可忽略"。
        """
        if resp.is_template:
            return "template_fallback"
        llm = get_settings().llm
        if not llm.price_input_per_1m_usd and not llm.price_output_per_1m_usd:
            return "unpriced"
        return "ok"

    async def record(self, resp: LlmResponse, cost_usd: float | None = None) -> None:
        """异步写入；失败记 warning 并计数，不向调用方抛出。

        ``cost_usd`` 缺省时按配置价目自动折算，调用方不必逐处传参——
        历史实现依赖调用方传值，而 Gateway 从未传过，导致该列恒为 0。
        """
        if cost_usd is None:
            cost_usd = compute_cost_usd(resp)
        try:
            c = await self._c()
            await c.insert(
                "cog_llm_call_log",
                [
                    [
                        datetime.now(UTC).replace(tzinfo=None),
                        resp.purpose.value,
                        resp.correlation_id,
                        resp.model,
                        resp.provider,
                        resp.tokens_in,
                        resp.tokens_out,
                        resp.latency_ms,
                        self.resolve_status(resp),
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
            record_llm_call_log_write_failure("call")
            logger.warning(
                "LLM call log write failed correlation_id=%s: %s", resp.correlation_id, e
            )
        # 结构化日志兜底
        logger.info(
            "llm_call purpose=%s provider=%s model=%s tokens=%d+%d latency=%dms cached=%s fallback=%s cost_usd=%.6f",
            resp.purpose.value,
            resp.provider,
            resp.model,
            resp.tokens_in,
            resp.tokens_out,
            resp.latency_ms,
            resp.cached,
            resp.fallback_used,
            cost_usd,
        )

    async def record_failure(
        self,
        *,
        purpose: LlmPurpose,
        correlation_id: str,
        provider: str,
        model: str,
        reason: str,
    ) -> None:
        """记录一次未产生模型响应的失败尝试，避免降级链丢失审计轨迹。"""
        bounded_reason = reason.replace("\r", " ").replace("\n", " ")[:256]
        try:
            c = await self._c()
            await c.insert(
                "cog_llm_call_log",
                [
                    [
                        correlation_id,
                        purpose.value,
                        model,
                        provider,
                        0,
                        0,
                        0,
                        "error",
                        0.0,
                        False,
                        True,
                        bounded_reason,
                    ]
                ],
                column_names=[
                    "correlation_id",
                    "purpose",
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
        except Exception as error:
            record_llm_call_log_write_failure("failure")
            logger.warning(
                "LLM failure log write failed correlation_id=%s: %s", correlation_id, error
            )
        logger.info(
            "llm_call_failed purpose=%s provider=%s model=%s correlation_id=%s reason=%s",
            purpose.value,
            provider,
            model,
            correlation_id,
            bounded_reason,
        )

    async def close(self) -> None:
        if self._client is not None:
            await self._client.close()
            self._client = None


_singleton: LlmCallLogger | None = None


def get_llm_call_logger() -> LlmCallLogger:
    global _singleton
    if _singleton is None:
        _singleton = LlmCallLogger()
    return _singleton
