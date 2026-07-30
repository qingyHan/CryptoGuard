"""complete_llm 必须经 LlmGateway，而不是自建第二条 LLM 通道。

背景：cep_compiler / ops_diagnoser / dq_diagnoser / monthly_reviewer / report_aggregator
五个模块都调用 complete_llm。历史实现直接用 httpx 打模型接口，绕过了 LlmGateway，
因此这些调用没有响应缓存、不计入预算、也不写 ClickHouse `cog_llm_call_log` 审计表——
Grafana 的 LLM 成本面板会漏掉它们。
"""

from __future__ import annotations

import pytest

import crypto_cognition_sidecar.llm.completion as llm_client
from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.schemas import LlmPurpose
from crypto_cognition_sidecar.llm.schemas import LlmResponse as GatewayLlmResponse


class _RecordingGateway:
    """记录 complete() 入参的假网关。"""

    def __init__(self, response: GatewayLlmResponse):
        self._response = response
        self.requests = []
        self.template_fallbacks = []

    async def complete(self, req, template_fallback=None):
        self.requests.append(req)
        self.template_fallbacks.append(template_fallback)
        return self._response


def _configure_llm(monkeypatch):
    monkeypatch.setenv("ENV", "dev")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_BASE_URL", "http://llm.local/v1")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_MODEL", "test-model")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_KEY", "test-key")
    get_settings.cache_clear()


@pytest.mark.asyncio
async def test_complete_llm_delegates_to_gateway(monkeypatch):
    _configure_llm(monkeypatch)
    gateway = _RecordingGateway(
        GatewayLlmResponse(
            text="gateway answer",
            model="test-model",
            purpose=LlmPurpose.OPS_DIAGNOSE,
            correlation_id="corr-1",
            tokens_in=11,
            tokens_out=22,
            latency_ms=33,
        )
    )
    monkeypatch.setattr(llm_client, "get_llm_gateway", lambda: gateway)

    response = await llm_client.complete_llm(
        system_prompt="sys",
        user_message="hello",
        max_tokens=1234,
        temperature=0.7,
        correlation_id="corr-1",
        purpose=LlmPurpose.OPS_DIAGNOSE,
    )

    assert len(gateway.requests) == 1, "complete_llm 必须经 LlmGateway，不得自建 LLM 通道"
    sent = gateway.requests[0]
    assert sent.purpose == LlmPurpose.OPS_DIAGNOSE, "purpose 必须透传，否则预算与成本无法按用途分桶"
    assert sent.system_prompt == "sys"
    assert sent.prompt == "hello"
    assert sent.max_tokens == 1234
    assert sent.temperature == pytest.approx(0.7)
    assert sent.correlation_id == "corr-1"

    # 兼容既有 5 个调用点的 `.content` 读法
    assert response.content == "gateway answer"
    assert response.model == "test-model"
    assert response.tokens_in == 11
    assert response.tokens_out == 22

    get_settings.cache_clear()


@pytest.mark.asyncio
async def test_template_degradation_raises_so_callers_run_their_own_fallback(monkeypatch):
    """配置了 LLM 却全部失败时，必须抛错让调用方跑各自的领域降级文案。

    如果这里直接把 Gateway 的 "[fallback] LLM unavailable" 当正常结果返回，
    调用方的 except 分支永远不会触发，用户会看到一句无意义的占位符
    而不是带真实指标的降级报告。
    """
    _configure_llm(monkeypatch)
    gateway = _RecordingGateway(
        GatewayLlmResponse(
            text="[fallback] LLM unavailable",
            model="local-template",
            provider="template",
            purpose=LlmPurpose.GENERIC,
            correlation_id="corr-2",
            is_template=True,
            fallback_used=True,
            fallback_reason="all_llm_failed",
        )
    )
    monkeypatch.setattr(llm_client, "get_llm_gateway", lambda: gateway)

    with pytest.raises(RuntimeError, match="all_llm_failed"):
        await llm_client.complete_llm(system_prompt="sys", user_message="hello")

    get_settings.cache_clear()


@pytest.mark.asyncio
async def test_dev_without_credentials_still_returns_domain_mock(monkeypatch):
    """本地未配置密钥时保留 mock，避免本地开发与测试被降级占位符卡住。"""
    monkeypatch.setenv("ENV", "dev")
    for name in (
        "COGNITION_LLM_PRIMARY_BASE_URL",
        "COGNITION_LLM_PRIMARY_MODEL",
        "COGNITION_LLM_PRIMARY_KEY",
        "COGNITION_LLM_SECONDARY_BASE_URL",
        "COGNITION_LLM_SECONDARY_MODEL",
        "COGNITION_LLM_SECONDARY_KEY",
    ):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(llm_client, "PRIMARY_API_URL", "")
    monkeypatch.setattr(llm_client, "PRIMARY_MODEL", "")
    monkeypatch.setattr(llm_client, "PRIMARY_KEY", "")
    monkeypatch.setattr(llm_client, "SECONDARY_API_URL", "")
    monkeypatch.setattr(llm_client, "SECONDARY_MODEL", "")
    monkeypatch.setattr(llm_client, "SECONDARY_KEY", "")
    get_settings.cache_clear()

    response = await llm_client.complete_llm(
        system_prompt="You are a Flink CEP compiler. Return ruleName ...",
        user_message="BTC 5 分钟涨超 3%",
        purpose=LlmPurpose.NL_TO_RULE,
    )

    assert "ruleName" in response.content
    assert response.model == "local-dev-mock"
    assert response.fallback_used is True
    assert response.tokens_in == 0
    assert response.tokens_out == 0
    assert response.latency_ms == 0

    get_settings.cache_clear()
