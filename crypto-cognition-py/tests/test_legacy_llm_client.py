"""Legacy complete_llm safety checks."""
from __future__ import annotations

import pytest

import app.llm_client as llm_client
from app.settings import get_settings


@pytest.mark.asyncio
async def test_complete_llm_respects_prod_settings_gate(monkeypatch):
    monkeypatch.setenv("ENV", "prod")
    monkeypatch.delenv("COGNITION_LLM_PRIMARY_BASE_URL", raising=False)
    monkeypatch.delenv("COGNITION_LLM_PRIMARY_MODEL", raising=False)
    monkeypatch.delenv("COGNITION_LLM_PRIMARY_KEY", raising=False)
    monkeypatch.delenv("COGNITION_LLM_SECONDARY_BASE_URL", raising=False)
    monkeypatch.delenv("COGNITION_LLM_SECONDARY_MODEL", raising=False)
    monkeypatch.delenv("COGNITION_LLM_SECONDARY_KEY", raising=False)
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)
    monkeypatch.setattr(llm_client, "PRIMARY_API_URL", "")
    monkeypatch.setattr(llm_client, "PRIMARY_MODEL", "")
    monkeypatch.setattr(llm_client, "PRIMARY_KEY", "")
    monkeypatch.setattr(llm_client, "SECONDARY_API_URL", "")
    monkeypatch.setattr(llm_client, "SECONDARY_MODEL", "")
    monkeypatch.setattr(llm_client, "SECONDARY_KEY", "")
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="Production cognition sidecar settings missing required env"):
        await llm_client.complete_llm(None, "hello")

    get_settings.cache_clear()
