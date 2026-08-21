"""Sidecar 测试不得继承开发者或仓库中的 LLM 凭据。"""

from __future__ import annotations

import pytest

from crypto_cognition_sidecar.config import get_settings

_ISOLATED_ENV_NAMES = (
    "ENV",
    "COGNITION_LLM_PRIMARY_BASE_URL",
    "COGNITION_LLM_PRIMARY_MODEL",
    "COGNITION_LLM_PRIMARY_KEY",
    "COGNITION_LLM_SECONDARY_BASE_URL",
    "COGNITION_LLM_SECONDARY_MODEL",
    "COGNITION_LLM_SECONDARY_KEY",
    "LLM_PRIMARY_BASE_URL",
    "LLM_PRIMARY_MODEL",
    "LLM_PRIMARY_API_KEY",
    "LLM_SECONDARY_BASE_URL",
    "LLM_SECONDARY_MODEL",
    "LLM_SECONDARY_API_KEY",
    "OPENAI_BASE_URL",
    "OPENAI_MODEL",
    "OPENAI_API_KEY",
    "COGNITION_LLM_PRICE_INPUT_PER_1M_USD",
    "COGNITION_LLM_PRICE_OUTPUT_PER_1M_USD",
    "LLM_PRICE_INPUT_PER_1M_USD",
    "LLM_PRICE_OUTPUT_PER_1M_USD",
    "COGNITION_PY_INTERNAL_TOKEN",
    "COGNITION_PY_INTERNAL_TOKEN_ROTATION",
    "PY_SIDECAR_INTERNAL_TOKEN",
    "PY_SIDECAR_INTERNAL_TOKEN_ROTATION",
    "JAVA_API_INTERNAL_TOKEN",
    "JAVA_API_INTERNAL_TOKEN_ROTATION",
)


@pytest.fixture(autouse=True)
def isolate_llm_environment(monkeypatch):
    monkeypatch.setenv("COGNITION_ENV_FILE", "")
    for name in _ISOLATED_ENV_NAMES:
        monkeypatch.delenv(name, raising=False)
    get_settings.cache_clear()
    yield
    get_settings.cache_clear()
