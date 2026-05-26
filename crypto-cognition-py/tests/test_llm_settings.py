"""LLM settings should stay provider-neutral and OpenAI-compatible."""
from __future__ import annotations

from app.settings import get_settings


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
