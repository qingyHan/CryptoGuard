"""底层兼容客户端的计费边界测试。"""

from __future__ import annotations

from types import SimpleNamespace

import httpx
import pytest
from tenacity import wait_none

import crypto_cognition_sidecar.llm.clients as clients
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmRequest


@pytest.mark.asyncio
@pytest.mark.parametrize("retries", [0, 2])
async def test_retry_limit_counts_actual_http_attempts(monkeypatch, retries):
    """使用真实 SDK 与本地传输替身验证总请求数，不产生供应商调用。"""
    calls = []

    def unavailable(request):
        calls.append(request)
        return httpx.Response(
            503,
            json={"error": {"message": "local test unavailable", "type": "server_error"}},
            headers={"retry-after-ms": "1"},
        )

    monkeypatch.setattr(
        clients,
        "get_settings",
        lambda: SimpleNamespace(
            llm=SimpleNamespace(llm_max_retries=retries, llm_timeout_seconds=1)
        ),
    )
    monkeypatch.setattr(clients, "wait_exponential", lambda **kwargs: wait_none())
    sdk = clients.openai.AsyncOpenAI
    async with httpx.AsyncClient(transport=httpx.MockTransport(unavailable)) as http:
        monkeypatch.setattr(
            clients.openai, "AsyncOpenAI", lambda **kwargs: sdk(http_client=http, **kwargs)
        )
        client = clients.OpenAICompatibleClient("http://localhost/v1", "test", "test-only")
        try:
            with pytest.raises(clients.openai.InternalServerError):
                await client.complete(LlmRequest(purpose=LlmPurpose.GENERIC, prompt="local test"))
        finally:
            await client._client.close()
    assert len(calls) == retries + 1


@pytest.mark.asyncio
async def test_missing_provider_usage_is_estimated_instead_of_free(monkeypatch):
    class FakeCompletions:
        async def create(self, **_kwargs):
            return SimpleNamespace(
                choices=[
                    SimpleNamespace(
                        message=SimpleNamespace(content="estimated response", tool_calls=[])
                    )
                ],
                usage=None,
            )

    client = object.__new__(clients.OpenAICompatibleClient)
    client.model_id = "compatible-model"
    client.provider_name = "openai-compatible"
    client._client = SimpleNamespace(chat=SimpleNamespace(completions=FakeCompletions()))
    monkeypatch.setattr(
        clients,
        "get_settings",
        lambda: SimpleNamespace(llm=SimpleNamespace(llm_max_retries=0)),
    )

    response = await client.complete(
        LlmRequest(
            purpose=LlmPurpose.GENERIC,
            prompt="请解释当前市场信号",
            max_tokens=32,
            budget_tokens=32,
        )
    )

    assert response.tokens_in > 0
    assert response.tokens_out > 0
