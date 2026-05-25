"""底层 LLM 客户端封装。

每个 provider 实现统一 `complete(req) -> LlmResponse` 接口。
不在此处做降级或缓存，仅做调用本身（含超时、重试、tokens 统计）。
"""
from __future__ import annotations

import logging
import time
from typing import Protocol

import anthropic
import openai
from tenacity import (
    AsyncRetrying,
    retry_if_exception_type,
    stop_after_attempt,
    wait_exponential,
)

from app.llm.schemas import LlmRequest, LlmResponse
from app.settings import get_settings

logger = logging.getLogger("app.llm.clients")


class LlmClient(Protocol):
    provider_name: str
    model_id: str

    async def complete(self, req: LlmRequest) -> LlmResponse: ...


# ────────────────────────────────────────────────────────────────────────
# Anthropic
# ────────────────────────────────────────────────────────────────────────
class AnthropicClient:
    """Anthropic Claude 客户端封装。"""

    def __init__(self, model_id: str | None = None) -> None:
        s = get_settings()
        self.provider_name = "anthropic"
        self.model_id = model_id or s.llm.anthropic_model_primary
        self._client = anthropic.AsyncAnthropic(
            api_key=s.llm.anthropic_api_key,
            base_url=s.llm.anthropic_base_url,
            timeout=s.llm.llm_timeout_seconds,
        )

    async def complete(self, req: LlmRequest) -> LlmResponse:
        s = get_settings()
        start = time.perf_counter()

        messages = [{"role": "user", "content": req.prompt}]
        system = req.system_prompt or ""

        retryer = AsyncRetrying(
            stop=stop_after_attempt(s.llm.llm_max_retries + 1),
            wait=wait_exponential(multiplier=1, min=1, max=8),
            retry=retry_if_exception_type(
                (
                    anthropic.APIConnectionError,
                    anthropic.APITimeoutError,
                    anthropic.RateLimitError,
                    anthropic.InternalServerError,
                )
            ),
            reraise=True,
        )

        msg = None
        async for attempt in retryer:
            with attempt:
                msg = await self._client.messages.create(
                    model=self.model_id,
                    max_tokens=req.max_tokens,
                    temperature=req.temperature,
                    system=system if system else anthropic.NOT_GIVEN,
                    messages=messages,
                )

        if msg is None:
            raise RuntimeError("Anthropic returned None unexpectedly")

        # 提取文本
        text = ""
        for block in msg.content:
            if getattr(block, "type", None) == "text":
                text += block.text

        latency_ms = int((time.perf_counter() - start) * 1000)
        return LlmResponse(
            text=text,
            model=self.model_id,
            provider=self.provider_name,
            purpose=req.purpose,
            correlation_id=req.correlation_id,
            tokens_in=msg.usage.input_tokens if msg.usage else 0,
            tokens_out=msg.usage.output_tokens if msg.usage else 0,
            latency_ms=latency_ms,
        )


# ────────────────────────────────────────────────────────────────────────
# OpenAI
# ────────────────────────────────────────────────────────────────────────
class OpenAIClient:
    """OpenAI 客户端封装（用作降级/容灾备用）。"""

    def __init__(self, model_id: str | None = None) -> None:
        s = get_settings()
        self.provider_name = "openai"
        self.model_id = model_id or s.llm.openai_model_primary
        self._client = openai.AsyncOpenAI(
            api_key=s.llm.openai_api_key,
            base_url=s.llm.openai_base_url,
            timeout=s.llm.llm_timeout_seconds,
        )

    async def complete(self, req: LlmRequest) -> LlmResponse:
        s = get_settings()
        start = time.perf_counter()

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

        completion = None
        async for attempt in retryer:
            with attempt:
                completion = await self._client.chat.completions.create(
                    model=self.model_id,
                    messages=messages,
                    max_tokens=req.max_tokens,
                    temperature=req.temperature,
                    response_format=response_format,
                )

        if completion is None:
            raise RuntimeError("OpenAI returned None unexpectedly")

        text = completion.choices[0].message.content or ""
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
        )


# ────────────────────────────────────────────────────────────────────────
# Factory
# ────────────────────────────────────────────────────────────────────────
def primary_client() -> LlmClient:
    """根据配置选择主链路客户端；优先 Anthropic，没 key 时退到 OpenAI。"""
    s = get_settings()
    if s.llm.anthropic_api_key:
        return AnthropicClient(model_id=s.llm.anthropic_model_primary)
    if s.llm.openai_api_key:
        return OpenAIClient(model_id=s.llm.openai_model_primary)
    raise RuntimeError("No LLM API key configured; set ANTHROPIC_API_KEY or OPENAI_API_KEY")


def secondary_client() -> LlmClient | None:
    """次链路：通常用 Haiku/GPT-4o-mini。"""
    s = get_settings()
    if s.llm.anthropic_api_key and s.llm.anthropic_model_fallback:
        return AnthropicClient(model_id=s.llm.anthropic_model_fallback)
    if s.llm.openai_api_key and s.llm.openai_model_fallback:
        return OpenAIClient(model_id=s.llm.openai_model_fallback)
    return None
