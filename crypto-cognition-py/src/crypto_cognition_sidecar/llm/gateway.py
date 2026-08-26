"""LLM Gateway: 统一调用入口 + 三级降级链 + 缓存 + 预算 + 日志

降级链顺序：
1. Cache hit          → 直接返回
2. Primary client     → 配置的 OpenAI-compatible 主 provider/model
3. Secondary client   → 配置的 OpenAI-compatible 备用 provider/model
4. Template fallback  → 由调用方提供的 fallback_text（不是 None 时启用）

预算超限直接走 4（不消费 LLM）。
"""

from __future__ import annotations

import logging
from collections.abc import Callable

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.budget import BudgetReservation, get_budget_controller
from crypto_cognition_sidecar.llm.cache import compute_cache_key, get_response_cache
from crypto_cognition_sidecar.llm.call_logger import get_llm_call_logger
from crypto_cognition_sidecar.llm.clients import LlmClient, primary_client, secondary_client
from crypto_cognition_sidecar.llm.schemas import FallbackStrategy, LlmRequest, LlmResponse

logger = logging.getLogger("crypto_cognition_sidecar.llm.gateway")


class LlmGateway:
    """统一 LLM 调用入口（生产级降级链 + 可观测）。"""

    def __init__(self) -> None:
        self._primary: LlmClient | None = None
        self._secondary: LlmClient | None = None
        self._budget = get_budget_controller()
        self._cache = get_response_cache()
        self._logger = get_llm_call_logger()

    def _ensure_primary(self) -> LlmClient:
        if self._primary is None:
            self._primary = primary_client()
        return self._primary

    def _ensure_secondary(self) -> LlmClient | None:
        if self._secondary is None:
            self._secondary = secondary_client()
        return self._secondary

    async def complete(
        self,
        req: LlmRequest,
        template_fallback: Callable[[], str] | None = None,
    ) -> LlmResponse:
        """主调用入口。

        Args:
            req: LlmRequest
            template_fallback: 可选；返回模板文本的 callable。若 LLM 全失败且提供了此函数，
                               则用其作最终降级（不消费 LLM token）。
        """
        # 第一步：查询缓存。
        llm_settings = get_settings().llm
        model_hint = (
            llm_settings.secondary_model
            if req.fallback_strategy == FallbackStrategy.SECONDARY_ONLY
            else llm_settings.primary_model
        ) or "unconfigured-model"
        key = compute_cache_key(req, model_hint=model_hint)
        cached = await self._cache.get(key)
        if cached:
            cached.cached = True
            await self._logger.record(cached)
            return cached

        # 第二步：为本次可能的主/备调用一次性原子预留预算。
        attempts = 2 if req.fallback_strategy == FallbackStrategy.PRIMARY_THEN_SECONDARY else 1
        reservation: BudgetReservation = await self._budget.reserve(
            req.budget_tokens * attempts, req.purpose
        )
        if not reservation.allowed:
            logger.warning(
                "Budget exceeded for correlation_id=%s; using template fallback", req.correlation_id
            )
            return self._template(req, template_fallback, "budget_exceeded")

        # 第三步：调用主模型。
        if req.fallback_strategy != FallbackStrategy.SECONDARY_ONLY:
            try:
                primary = self._ensure_primary()
                resp = await primary.complete(req)
            except Exception as primary_err:
                if req.fallback_strategy == FallbackStrategy.PRIMARY_ONLY:
                    await self._budget.settle(reservation, 0, req.purpose)
                    raise
                logger.warning(
                    "Primary LLM failed (corr_id=%s): %s; trying secondary",
                    req.correlation_id,
                    primary_err,
                )
            else:
                await self._budget.settle(reservation, resp.total_tokens, resp.purpose)
                await self._cache.put(key, resp, ttl_seconds=req.cache_ttl_seconds)
                await self._logger.record(resp)
                return resp

        # 第四步：主模型失败后调用备用模型。
        if req.fallback_strategy in (
            FallbackStrategy.PRIMARY_THEN_SECONDARY,
            FallbackStrategy.SECONDARY_ONLY,
        ):
            try:
                secondary = self._ensure_secondary()
            except Exception as secondary_init_error:
                logger.warning(
                    "Secondary LLM initialization failed (corr_id=%s): %s; trying template",
                    req.correlation_id,
                    secondary_init_error,
                )
                secondary = None
            if secondary is not None:
                try:
                    resp = await secondary.complete(req)
                except Exception as secondary_err:
                    logger.warning(
                        "Secondary LLM failed (corr_id=%s): %s; trying template",
                        req.correlation_id,
                        secondary_err,
                    )
                else:
                    resp.fallback_used = True
                    resp.fallback_reason = "primary_failure"
                    await self._budget.settle(reservation, resp.total_tokens, resp.purpose)
                    await self._cache.put(key, resp, ttl_seconds=req.cache_ttl_seconds)
                    await self._logger.record(resp)
                    return resp

        # 所有模型不可用时释放预留并使用本地模板。
        await self._budget.settle(reservation, 0, req.purpose)
        return self._template(req, template_fallback, "all_llm_failed")

    def _template(
        self,
        req: LlmRequest,
        template_fallback: Callable[[], str] | None,
        reason: str,
    ) -> LlmResponse:
        text = template_fallback() if template_fallback else "[fallback] LLM unavailable"
        resp = LlmResponse(
            text=text,
            model="local-template",
            provider="template",
            purpose=req.purpose,
            correlation_id=req.correlation_id,
            tokens_in=0,
            tokens_out=0,
            latency_ms=0,
            cached=False,
            fallback_used=True,
            fallback_reason=reason,
            is_template=True,
        )
        # 模板降级不消费 token，但仍记录调用用于审计
        # noinspection PyAsyncCall：审计写入由后台任务完成。
        import asyncio

        asyncio.create_task(self._logger.record(resp))
        return resp

    async def close(self) -> None:
        await self._budget.close()
        await self._cache.close()
        await self._logger.close()


_singleton: LlmGateway | None = None


def get_llm_gateway() -> LlmGateway:
    global _singleton
    if _singleton is None:
        _singleton = LlmGateway()
    return _singleton
