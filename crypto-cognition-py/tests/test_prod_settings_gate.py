from __future__ import annotations

import pytest

from crypto_cognition_sidecar.config import get_settings

REQUIRED_PROD_ENV = {
    "ENV": "prod",
    "COGNITION_PY_INTERNAL_TOKEN": "prod-sidecar-token",
    "JAVA_API_INTERNAL_TOKEN": "prod-java-callback-token",
    "COGNITION_LLM_PRIMARY_BASE_URL": "https://llm.example.com/v1",
    "COGNITION_LLM_PRIMARY_MODEL": "prod-model",
    "COGNITION_LLM_PRIMARY_KEY": "prod-api-key",
}


def _set_required_prod_env(monkeypatch):
    for key, value in REQUIRED_PROD_ENV.items():
        monkeypatch.setenv(key, value)
    get_settings.cache_clear()


def test_prod_settings_accepts_explicit_tokens_and_llm(monkeypatch):
    _set_required_prod_env(monkeypatch)

    settings = get_settings()

    assert settings.is_prod
    assert settings.security.internal_token == "prod-sidecar-token"
    assert settings.java_api.java_api_internal_token == "prod-java-callback-token"
    assert settings.llm.primary_model == "prod-model"


def test_prod_settings_accepts_documented_llm_aliases(monkeypatch):
    monkeypatch.setenv("ENV", "prod")
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", "prod-sidecar-token")
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", "prod-java-callback-token")
    monkeypatch.setenv("LLM_PRIMARY_BASE_URL", "https://llm.example.com/v1")
    monkeypatch.setenv("LLM_PRIMARY_MODEL", "prod-model")
    monkeypatch.setenv("LLM_PRIMARY_API_KEY", "prod-api-key")
    get_settings.cache_clear()

    settings = get_settings()

    assert settings.is_prod
    assert settings.llm.primary_base_url == "https://llm.example.com/v1"
    assert settings.llm.primary_model == "prod-model"
    assert settings.llm.primary_api_key == "prod-api-key"


def test_prod_settings_accepts_documented_sidecar_token_alias(monkeypatch):
    monkeypatch.setenv("ENV", "prod")
    monkeypatch.setenv("PY_SIDECAR_INTERNAL_TOKEN", "prod-sidecar-token")
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", "prod-java-callback-token")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_BASE_URL", "https://llm.example.com/v1")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_MODEL", "prod-model")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_KEY", "prod-api-key")
    get_settings.cache_clear()

    settings = get_settings()

    assert settings.is_prod
    assert settings.security.internal_token == "prod-sidecar-token"


@pytest.mark.parametrize(
    ("env_key", "message_fragment"),
    [
        ("COGNITION_PY_INTERNAL_TOKEN", "COGNITION_PY_INTERNAL_TOKEN"),
        ("JAVA_API_INTERNAL_TOKEN", "JAVA_API_INTERNAL_TOKEN"),
        ("COGNITION_LLM_PRIMARY_BASE_URL", "COGNITION_LLM_PRIMARY_BASE_URL"),
        ("COGNITION_LLM_PRIMARY_MODEL", "COGNITION_LLM_PRIMARY_MODEL"),
        ("COGNITION_LLM_PRIMARY_KEY", "COGNITION_LLM_PRIMARY_KEY"),
    ],
)
def test_prod_settings_rejects_missing_required_runtime_secret(
    monkeypatch, env_key, message_fragment
):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv(env_key, "")
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match=message_fragment):
        get_settings()


@pytest.mark.parametrize(
    ("env_key", "bad_value"),
    [
        ("COGNITION_PY_INTERNAL_TOKEN", "admin123456"),
        ("JAVA_API_INTERNAL_TOKEN", "admin123456"),
        ("COGNITION_LLM_PRIMARY_MODEL", "local-placeholder"),
        ("COGNITION_LLM_PRIMARY_KEY", "local-dev-placeholder"),
        ("COGNITION_LLM_PRIMARY_KEY", "replace_with_real_key"),
    ],
)
def test_prod_settings_rejects_local_placeholder_values(monkeypatch, env_key, bad_value):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv(env_key, bad_value)
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match=env_key):
        get_settings()


def test_prod_settings_rejects_local_placeholder_values_from_documented_aliases(monkeypatch):
    monkeypatch.setenv("ENV", "prod")
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", "prod-sidecar-token")
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", "prod-java-callback-token")
    monkeypatch.setenv("LLM_PRIMARY_BASE_URL", "https://llm.example.com/v1")
    monkeypatch.setenv("LLM_PRIMARY_MODEL", "local-placeholder")
    monkeypatch.setenv("LLM_PRIMARY_API_KEY", "prod-api-key")
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="LLM_PRIMARY_MODEL"):
        get_settings()
