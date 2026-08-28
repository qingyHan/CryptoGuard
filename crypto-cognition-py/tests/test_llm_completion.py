"""统一 LLM 补全入口的配置边界。"""

from __future__ import annotations

import pytest

import crypto_cognition_sidecar.llm.completion as llm_client
from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.clients import redact_provider_payload
from crypto_cognition_sidecar.llm.errors import LlmUnavailableError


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
        "COGNITION_LOCAL_NO_LLM",
    ):
        monkeypatch.delenv(name, raising=False)


def test_provider_payload_redacts_credentials_and_connection_strings():
    payload = {
        "messages": [
            {"role": "user", "content": "token=secret-value postgres://user:pass@db/app"},
            {"role": "tool", "content": {"apiKey": "abc", "value": 1}},
        ],
        "metadata": {"authorization": "Bearer abc"},
    }

    redacted = redact_provider_payload(payload)

    assert "secret-value" not in str(redacted)
    assert "postgres://" not in str(redacted)
    assert redacted["metadata"]["authorization"] == "[REDACTED]"
    assert redacted["messages"][1]["content"]["apiKey"] == "[REDACTED]"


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
async def test_complete_llm_without_credentials_is_explicitly_unavailable(monkeypatch):
    monkeypatch.setenv("ENV", "dev")
    _clear_llm_environment(monkeypatch)
    get_settings.cache_clear()

    with pytest.raises(LlmUnavailableError, match="llm_not_configured"):
        await llm_client.complete_llm(None, "hello")

    get_settings.cache_clear()
