"""LLM Gateway: 统一调用入口 + 有界降级链 + 预算 + 日志

降级链顺序：
1. Primary client     → 配置的 OpenAI-compatible 主 provider/model
2. Secondary client   → 配置的 OpenAI-compatible 备用 provider/model
3. Template fallback  → 由调用方提供的 fallback_text（不是 None 时启用）

预算超限直接走模板降级（不消费 LLM）。
"""

from __future__ import annotations

import asyncio
import logging
import threading
from collections.abc import Callable

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.budget import BudgetReservation, get_budget_controller
from crypto_cognition_sidecar.llm.call_logger import get_llm_call_logger
from crypto_cognition_sidecar.llm.clients import LlmClient, primary_client, secondary_client
from crypto_cognition_sidecar.llm.configuration import llm_configured, llm_forced_off
from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.schemas import FallbackStrategy, LlmRequest, LlmResponse
from crypto_cognition_sidecar.request_budget import RequestBudgetExpiredError, remaining_budget

logger = logging.getLogger("crypto_cognition_sidecar.llm.gateway")


def _client_model(client: LlmClient | None) -> str:
    """返回客户端声明的模型标识，避免失败审计记录成无意义的 unknown。"""
    if client is None:
        return "unknown"
    return str(getattr(client, "model_id", None) or getattr(client, "model", None) or "unknown")


class LlmGateway:
    """统一 LLM 调用入口（生产级降级链 + 可观测）。"""

    def __init__(self) -> None:
        self._primary: LlmClient | None = None
        self._secondary: LlmClient | None = None
        self._budget = get_budget_controller()
        self._logger = get_llm_call_logger()
        self._client_init_lock = threading.Lock()
        self._pending_audit_tasks: set[asyncio.Task] = set()

    def _ensure_primary(self) -> LlmClient:
        if self._primary is None:
            with self._client_init_lock:
                if self._primary is None:
                    self._primary = primary_client()
        return self._primary

    def _ensure_secondary(self) -> LlmClient | None:
        if self._secondary is None:
            with self._client_init_lock:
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
        remaining_budget()
        settings = get_settings()
        if llm_forced_off() or (
            not llm_configured(settings) and self._primary is None and self._secondary is None
        ):
            if template_fallback is not None:
                return self._template(req, template_fallback, "llm_not_configured")
            raise LlmUnavailableError("llm_not_configured")

        # 第二步：为本次可能的主/备调用一次性原子预留预算。
        attempts = 2 if req.fallback_strategy == FallbackStrategy.PRIMARY_THEN_SECONDARY else 1
        estimated_input_tokens = _estimate_input_tokens(req)
        reservation: BudgetReservation = await self._budget.reserve(
            (req.budget_tokens + estimated_input_tokens) * attempts, req.purpose
        )
        if not reservation.allowed:
            logger.warning(
                "Budget exceeded for correlation_id=%s; using template fallback", req.correlation_id
            )
            return self._template(req, template_fallback, "budget_exceeded")

        # 第三步：调用主模型。
        if req.fallback_strategy != FallbackStrategy.SECONDARY_ONLY:
            primary: LlmClient | None = None
            remaining_budget()
            try:
                primary = self._ensure_primary()
                resp = await primary.complete(req)
            except RequestBudgetExpiredError:
                raise
            except Exception as primary_err:
                await self._logger.record_failure(
                    purpose=req.purpose,
                    correlation_id=req.correlation_id,
                    provider="primary",
                    model=_client_model(primary),
                    reason=type(primary_err).__name__,
                )
                if req.fallback_strategy == FallbackStrategy.PRIMARY_ONLY:
                    await self._budget.settle(reservation, 0, req.purpose)
                    raise
                logger.warning(
                    "Primary LLM failed (corr_id=%s, error_type=%s); trying secondary",
                    req.correlation_id,
                    type(primary_err).__name__,
                )
            else:
                await self._budget.settle(reservation, resp.total_tokens, resp.purpose)
                await self._logger.record(resp)
                return resp

        # 第四步：主模型失败后调用备用模型。
        if req.fallback_strategy in (
            FallbackStrategy.PRIMARY_THEN_SECONDARY,
            FallbackStrategy.SECONDARY_ONLY,
        ):
            remaining_budget()
            try:
                secondary = self._ensure_secondary()
            except Exception as secondary_init_error:
                await self._logger.record_failure(
                    purpose=req.purpose,
                    correlation_id=req.correlation_id,
                    provider="secondary",
                    model="unknown",
                    reason=type(secondary_init_error).__name__,
                )
                logger.warning(
                    "Secondary LLM initialization failed (corr_id=%s, error_type=%s); trying template",
                    req.correlation_id,
                    type(secondary_init_error).__name__,
                )
                secondary = None
            if secondary is not None:
                remaining_budget()
                try:
                    resp = await secondary.complete(req)
                except RequestBudgetExpiredError:
                    raise
                except Exception as secondary_err:
                    await self._logger.record_failure(
                        purpose=req.purpose,
                        correlation_id=req.correlation_id,
                        provider="secondary",
                        model=_client_model(secondary),
                        reason=type(secondary_err).__name__,
                    )
                    logger.warning(
                        "Secondary LLM failed (corr_id=%s, error_type=%s); trying template",
                        req.correlation_id,
                        type(secondary_err).__name__,
                    )
                else:
                    # 显式选择备用模型没有尝试主模型，不得记录虚构的主模型失败。
                    used_fallback = req.fallback_strategy == FallbackStrategy.PRIMARY_THEN_SECONDARY
                    resp.fallback_used = used_fallback
                    resp.fallback_reason = "primary_failure" if used_fallback else None
                    await self._budget.settle(reservation, resp.total_tokens, resp.purpose)
                    await self._logger.record(resp)
                    return resp

        remaining_budget()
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
        task = asyncio.create_task(self._logger.record(resp))
        self._pending_audit_tasks.add(task)
        task.add_done_callback(self._pending_audit_tasks.discard)
        return resp

    async def close(self) -> None:
        if self._pending_audit_tasks:
            await asyncio.gather(*self._pending_audit_tasks, return_exceptions=True)
        await self._budget.close()
        await self._logger.close()


def _estimate_input_tokens(req: LlmRequest) -> int:
    """保守估算输入 token，防止仅按输出上限预留而低估预算。"""
    if req.messages is not None:
        payload = {
            "messages": req.messages,
            "tools": req.tools or [],
            "tool_choice": req.tool_choice,
        }
    else:
        payload = {
            "messages": [{"system": req.system_prompt or "", "prompt": req.prompt}],
            "tools": req.tools or [],
            "tool_choice": req.tool_choice,
        }
    import json

    serialized = json.dumps(payload, ensure_ascii=False, default=str).encode("utf-8")
    # 经验上一个 token 不会覆盖超过两个 UTF-8 字节；向上取整以避免多字节文本被低估。
    return max(1, (len(serialized) + 1) // 2)


_singleton: LlmGateway | None = None


def get_llm_gateway() -> LlmGateway:
    global _singleton
    if _singleton is None:
        _singleton = LlmGateway()
    return _singleton
