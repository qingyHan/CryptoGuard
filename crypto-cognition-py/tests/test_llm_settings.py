"""LLM 设置应保持供应商中立，并兼容 OpenAI 协议。"""

from __future__ import annotations

import pytest
from pydantic import ValidationError

from crypto_cognition_sidecar.config import (
    AgentSettings,
    BudgetSettings,
    PostgresSettings,
    WhyEngineSettings,
    get_settings,
)
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmRequest


def test_llm_settings_accept_openai_compatible_aliases(monkeypatch):
    monkeypatch.setenv("OPENAI_BASE_URL", "https://llm.example.com/v1")
    monkeypatch.setenv("OPENAI_MODEL", "provider-chat-model")
    monkeypatch.setenv("OPENAI_API_KEY", "test-key")
    get_settings.cache_clear()

    settings = get_settings()

    assert settings.llm.primary_base_url == "https://llm.example.com/v1"
    assert settings.llm.primary_model == "provider-chat-model"
    assert settings.llm.primary_api_key == "test-key"

    get_settings.cache_clear()


def test_agent_and_budget_settings_reject_invalid_resource_limits():
    with pytest.raises(ValidationError):
        AgentSettings(agent_max_steps=0)
    with pytest.raises(ValidationError):
        AgentSettings(agent_token_budget_per_session=200_001)
    with pytest.raises(ValidationError):
        BudgetSettings(budget_hard_limit=1.1)

    with pytest.raises(ValidationError):
        PostgresSettings(pg_pool_min=3, pg_pool_max=2)
    with pytest.raises(ValidationError):
        WhyEngineSettings(why_engine_rank_top_k=0)
    with pytest.raises(ValidationError):
        WhyEngineSettings(why_engine_build_timeout_ms=0)


def test_llm_request_rejects_oversized_prompt_context():
    with pytest.raises(ValidationError):
        LlmRequest(purpose=LlmPurpose.GENERIC, messages=[{"role": "user", "content": "x" * 32_001}])

    with pytest.raises(ValidationError):
        LlmRequest(purpose=LlmPurpose.GENERIC, metadata={"payload": "x" * 64_001})
