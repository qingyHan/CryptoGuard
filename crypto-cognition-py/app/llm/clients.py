"""底层 LLM 客户端封装。

每个 provider 实现统一 `complete(req) -> LlmResponse` 接口。
不在此处做降级或缓存，仅做调用本身（含超时、重试、tokens 统计）。
"""
from __future__ import annotations

import json
import logging
import time
from typing import Protocol

import openai
from tenacity import (
    AsyncRetrying,
    retry_if_exception_type,
    stop_after_attempt,
    wait_exponential,
)

from app.llm.schemas import LlmRequest, LlmResponse, ToolCall
from app.settings import get_settings

logger = logging.getLogger("app.llm.clients")


class LlmClient(Protocol):
    provider_name: str
    model_id: str

    async def complete(self, req: LlmRequest) -> LlmResponse: ...


# ────────────────────────────────────────────────────────────────────────
# OpenAI-compatible Chat Completions
# ────────────────────────────────────────────────────────────────────────
class OpenAICompatibleClient:
    """OpenAI-compatible Chat Completions client."""

    def __init__(self, base_url: str, model_id: str, api_key: str) -> None:
        s = get_settings()
        if not base_url or not model_id or not api_key:
            raise RuntimeError("LLM base_url, model and api_key are required")
        self.provider_name = "openai-compatible"
        self.model_id = model_id
        self._client = openai.AsyncOpenAI(
            api_key=api_key,
            base_url=_normalize_base_url(base_url),
            timeout=s.llm.llm_timeout_seconds,
        )

    async def complete(self, req: LlmRequest) -> LlmResponse:
        s = get_settings()
        start = time.perf_counter()

        # 原生 messages 优先：提供时直接使用（多轮 / 工具调用增量数组），
        # 否则退回到 system_prompt + prompt 的两段式拼装（向后兼容旧调用方）。
        if req.messages is not None:
            messages = req.messages
        else:
            messages = []
            if req.system_prompt:
                messages.append({"role": "system", "content": req.system_prompt})
            messages.append({"role": "user", "content": req.prompt})

        retryer = AsyncRetrying(
            stop=stop_after_attempt(s.llm.llm_max_retries + 1),
            wait=wait_exponential(multiplier=1, min=1, max=8),
            retry=retry_if_exception_type(
                (
                    openai.APIConnectionError,
                    openai.APITimeoutError,
                    openai.RateLimitError,
                    openai.InternalServerError,
                )
            ),
            reraise=True,
        )

        response_format = None
        if req.response_format == "json":
            response_format = {"type": "json_object"}

        create_kwargs: dict = {
            "model": self.model_id,
            "messages": messages,
            "max_tokens": req.max_tokens,
            "temperature": req.temperature,
            "response_format": response_format,
        }
        # 原生 function-calling：仅在请求带工具定义时启用，避免影响普通文本调用。
        if req.tools:
            create_kwargs["tools"] = req.tools
            create_kwargs["tool_choice"] = req.tool_choice or "auto"

        completion = None
        async for attempt in retryer:
            with attempt:
                completion = await self._client.chat.completions.create(**create_kwargs)

        if completion is None:
            raise RuntimeError("OpenAI returned None unexpectedly")

        message = completion.choices[0].message
        text = message.content or ""
        tool_calls = _parse_tool_calls(message)
        latency_ms = int((time.perf_counter() - start) * 1000)
        return LlmResponse(
            text=text,
            model=self.model_id,
            provider=self.provider_name,
            purpose=req.purpose,
            correlation_id=req.correlation_id,
            tokens_in=completion.usage.prompt_tokens if completion.usage else 0,
            tokens_out=completion.usage.completion_tokens if completion.usage else 0,
            latency_ms=latency_ms,
            tool_calls=tool_calls,
        )


# ────────────────────────────────────────────────────────────────────────
# Factory
# ────────────────────────────────────────────────────────────────────────
def primary_client() -> LlmClient:
    """Build the primary OpenAI-compatible client from explicit config."""
    s = get_settings()
    return OpenAICompatibleClient(
        base_url=s.llm.primary_base_url,
        model_id=s.llm.primary_model,
        api_key=s.llm.primary_api_key,
    )


def secondary_client() -> LlmClient | None:
    """Build the secondary OpenAI-compatible client when fully configured."""
    s = get_settings()
    if s.llm.secondary_base_url and s.llm.secondary_model and s.llm.secondary_api_key:
        return OpenAICompatibleClient(
            base_url=s.llm.secondary_base_url,
            model_id=s.llm.secondary_model,
            api_key=s.llm.secondary_api_key,
        )
    return None


def _normalize_base_url(base_url: str) -> str:
    normalized = base_url.strip().rstrip("/")
    if normalized.endswith("/chat/completions"):
        return normalized[: -len("/chat/completions")]
    return normalized


def _parse_tool_calls(message) -> list[ToolCall]:
    """把 OpenAI message.tool_calls 解析成统一 ToolCall 列表。

    arguments 是 JSON 字符串：尽力解析为 dict；解析失败保留原文到 _raw，
    交由上层决定如何容错，而不是在客户端静默丢弃。
    """
    raw_calls = getattr(message, "tool_calls", None) or []
    parsed: list[ToolCall] = []
    for tc in raw_calls:
        fn = getattr(tc, "function", None)
        if fn is None:
            continue
        raw_args = fn.arguments or "{}"
        try:
            args = json.loads(raw_args)
        except Exception:
            args = {"_raw": raw_args}
        if not isinstance(args, dict):
            args = {"_value": args}
        parsed.append(ToolCall(id=getattr(tc, "id", "") or "", name=fn.name, arguments=args))
    return parsed
