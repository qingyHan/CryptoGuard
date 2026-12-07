"""底层 LLM 客户端封装。

每个 provider 实现统一 `complete(req) -> LlmResponse` 接口。
不在此处做降级或缓存，仅做调用本身（含超时、重试、tokens 统计）。
"""

from __future__ import annotations

import json
import logging
import math
import re
import time
from typing import Protocol

import openai
from tenacity import (
    AsyncRetrying,
    retry_if_exception_type,
    stop_after_attempt,
    wait_exponential,
)

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.schemas import LlmRequest, LlmResponse, ToolCall
from crypto_cognition_sidecar.request_budget import remaining_budget, retry_sleep

logger = logging.getLogger("crypto_cognition_sidecar.llm.clients")


def _estimate_tokens(value: object) -> int:
    """为不返回 usage 的兼容 provider 提供保守的 UTF-8 字节估算。"""
    serialized = json.dumps(value, ensure_ascii=False, default=str).encode("utf-8")
    return max(1, math.ceil(len(serialized) / 2))


_SENSITIVE_KEY = re.compile(
    r"(?:api[_-]?key|authorization|cookie|credential|password|private[_-]?key|secret|token|dsn|connection[_-]?string)$",
    re.IGNORECASE,
)
_SENSITIVE_VALUE = (
    re.compile(r"(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+"),
    re.compile(r"(?i)\b(?:api[_-]?key|password|secret|token)\b\s*[:=]\s*[^\s,;]+"),
    re.compile(r"(?i)\bpostgres(?:ql)?://[^\s]+"),
)


def redact_provider_payload(value):
    """发送到外部模型前移除凭据、连接串和授权头。"""
    if isinstance(value, dict):
        return {
            key: "[REDACTED]" if _SENSITIVE_KEY.search(str(key)) else redact_provider_payload(item)
            for key, item in value.items()
        }
    if isinstance(value, list):
        return [redact_provider_payload(item) for item in value]
    if isinstance(value, tuple):
        return tuple(redact_provider_payload(item) for item in value)
    if isinstance(value, str):
        redacted = value
        for pattern in _SENSITIVE_VALUE:
            redacted = pattern.sub("[REDACTED]", redacted)
        return redacted
    return value


class LlmClient(Protocol):
    provider_name: str
    model_id: str

    async def complete(self, req: LlmRequest) -> LlmResponse: ...


# OpenAI 兼容的 Chat Completions 客户端
class OpenAICompatibleClient:
    """OpenAI 兼容的 Chat Completions 客户端。"""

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
            # 重试由下方统一控制；关闭 SDK 默认重试，避免两层次数相乘。
            max_retries=0,
        )

    async def complete(self, req: LlmRequest) -> LlmResponse:
        s = get_settings()
        start = time.perf_counter()

        # 原生 messages 优先：提供时直接使用（多轮 / 工具调用增量数组），
        # 否则退回到 system_prompt + prompt 的两段式拼装（向后兼容旧调用方）。
        if req.messages is not None:
            messages = redact_provider_payload(req.messages)
        else:
            messages = []
            if req.system_prompt:
                messages.append(
                    {"role": "system", "content": redact_provider_payload(req.system_prompt)}
                )
            messages.append({"role": "user", "content": redact_provider_payload(req.prompt)})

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
            sleep=retry_sleep,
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
                remaining = remaining_budget()
                if remaining is not None:
                    create_kwargs["timeout"] = min(s.llm.llm_timeout_seconds, remaining)
                completion = await self._client.chat.completions.create(**create_kwargs)

        if completion is None:
            raise RuntimeError("OpenAI returned None unexpectedly")

        message = completion.choices[0].message
        text = message.content or ""
        tool_calls = _parse_tool_calls(message)
        latency_ms = int((time.perf_counter() - start) * 1000)
        usage = completion.usage
        if usage is not None:
            tokens_in = max(0, int(getattr(usage, "prompt_tokens", 0) or 0))
            tokens_out = max(0, int(getattr(usage, "completion_tokens", 0) or 0))
        else:
            # 部分 OpenAI-compatible provider 不返回 usage；按 0 结算会绕过预算并把成本记成免费。
            # 输入按完整 messages 估算，输出按文本/工具调用估算，至少保留一个实际样本。
            tokens_in = _estimate_tokens(messages)
            output_payload = text or [call.model_dump() for call in tool_calls]
            tokens_out = _estimate_tokens(output_payload) if output_payload else 0
            logger.warning(
                "LLM provider omitted usage; token accounting is estimated: model=%s",
                self.model_id,
            )
        return LlmResponse(
            text=text,
            model=self.model_id,
            provider=self.provider_name,
            purpose=req.purpose,
            correlation_id=req.correlation_id,
            tokens_in=tokens_in,
            tokens_out=tokens_out,
            latency_ms=latency_ms,
            tool_calls=tool_calls,
        )


# 客户端工厂
def primary_client() -> LlmClient:
    """根据显式配置构造主 OpenAI 兼容客户端。"""
    s = get_settings()
    return OpenAICompatibleClient(
        base_url=s.llm.primary_base_url,
        model_id=s.llm.primary_model,
        api_key=s.llm.primary_api_key,
    )


def secondary_client() -> LlmClient | None:
    """仅在配置完整时构造备用 OpenAI 兼容客户端。"""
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
