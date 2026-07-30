"""统一 LLM 补全入口的安全与开发桩契约。"""

from __future__ import annotations

import pytest

import crypto_cognition_sidecar.llm.completion as llm_client
from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.schemas import LlmPurpose


def _clear_llm_environment(monkeypatch):
    for name in (
        "COGNITION_LLM_PRIMARY_BASE_URL",
        "COGNITION_LLM_PRIMARY_MODEL",
        "COGNITION_LLM_PRIMARY_KEY",
        "COGNITION_LLM_SECONDARY_BASE_URL",
        "COGNITION_LLM_SECONDARY_MODEL",
        "COGNITION_LLM_SECONDARY_KEY",
        "LLM_PRIMARY_API_KEY",
        "OPENAI_API_KEY",
    ):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(llm_client, "PRIMARY_API_URL", "")
    monkeypatch.setattr(llm_client, "PRIMARY_MODEL", "")
    monkeypatch.setattr(llm_client, "PRIMARY_KEY", "")
    monkeypatch.setattr(llm_client, "SECONDARY_API_URL", "")
    monkeypatch.setattr(llm_client, "SECONDARY_MODEL", "")
    monkeypatch.setattr(llm_client, "SECONDARY_KEY", "")


@pytest.mark.asyncio
async def test_complete_llm_respects_prod_settings_gate(monkeypatch):
    monkeypatch.setenv("ENV", "prod")
    _clear_llm_environment(monkeypatch)
    get_settings.cache_clear()

    with pytest.raises(
        RuntimeError, match="Production cognition sidecar settings missing required env"
    ):
        await llm_client.complete_llm(None, "hello")

    get_settings.cache_clear()


@pytest.mark.asyncio
async def test_complete_llm_marks_local_mock_as_unmetered_fallback(monkeypatch):
    monkeypatch.setenv("ENV", "dev")
    _clear_llm_environment(monkeypatch)
    get_settings.cache_clear()

    response = await llm_client.complete_llm(None, "hello")

    assert response.model == "local-dev-mock"
    assert response.fallback_used is True
    assert response.tokens_in == 0
    assert response.tokens_out == 0
    assert response.latency_ms == 0

    get_settings.cache_clear()


def test_monthly_mock_is_selected_by_explicit_purpose():
    result = llm_client._dev_mock_content(LlmPurpose.REPORT_MONTHLY)

    assert result.startswith("# 月度决策复盘（开发模式）")
    assert "损失厌恶" not in result
    assert not result.lstrip().startswith("{")
