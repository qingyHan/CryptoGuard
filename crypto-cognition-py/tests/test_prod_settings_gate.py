from __future__ import annotations

import pytest

from crypto_cognition_sidecar.config import get_settings

SIDECAR_ACTIVE = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-ABcdefgh"
JAVA_ACTIVE = "ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210_-ZYXwvuts"
SIDECAR_ROTATION = "MnOpQrStUvWxYz0123456789_-AbCdEfGhIjKlMnOpQrSt"
PRINCIPAL_ACTIVE = "QwErTyUiOpAsDfGhJkLzXcVbNm1234567890_-QwErTyUi"

REQUIRED_PROD_ENV = {
    "ENV": "prod",
    "COGNITION_PY_INTERNAL_TOKEN": SIDECAR_ACTIVE,
    "JAVA_API_INTERNAL_TOKEN": JAVA_ACTIVE,
    "COGNITION_LLM_PRIMARY_BASE_URL": "https://llm.example.com/v1",
    "COGNITION_LLM_PRIMARY_MODEL": "prod-model",
    "COGNITION_LLM_PRIMARY_KEY": "prod-api-key",
    "COGNITION_PRINCIPAL_SIGNING_SECRET": PRINCIPAL_ACTIVE,
    "PG_SSLMODE": "require",
}


def _set_required_prod_env(monkeypatch):
    for key, value in REQUIRED_PROD_ENV.items():
        monkeypatch.setenv(key, value)
    get_settings.cache_clear()


def test_configured_env_file_must_exist(monkeypatch, tmp_path):
    missing = tmp_path / "missing.env"
    monkeypatch.setenv("COGNITION_ENV_FILE", str(missing))
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="configured cognition env file is unavailable"):
        get_settings()


def test_prod_settings_accepts_explicit_tokens_and_llm(monkeypatch):
    _set_required_prod_env(monkeypatch)

    settings = get_settings()

    assert settings.is_prod
    assert settings.security.internal_token == SIDECAR_ACTIVE
    assert settings.java_api.java_api_internal_token == JAVA_ACTIVE
    assert settings.llm.primary_model == "prod-model"


def test_prod_settings_accepts_documented_llm_aliases(monkeypatch):
    monkeypatch.setenv("ENV", "prod")
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", SIDECAR_ACTIVE)
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", JAVA_ACTIVE)
    monkeypatch.setenv("LLM_PRIMARY_BASE_URL", "https://llm.example.com/v1")
    monkeypatch.setenv("LLM_PRIMARY_MODEL", "prod-model")
    monkeypatch.setenv("LLM_PRIMARY_API_KEY", "prod-api-key")
    monkeypatch.setenv("COGNITION_PRINCIPAL_SIGNING_SECRET", PRINCIPAL_ACTIVE)
    monkeypatch.setenv("PG_SSLMODE", "require")
    get_settings.cache_clear()

    settings = get_settings()

    assert settings.is_prod
    assert settings.llm.primary_base_url == "https://llm.example.com/v1"
    assert settings.llm.primary_model == "prod-model"
    assert settings.llm.primary_api_key == "prod-api-key"


def test_prod_settings_accepts_documented_sidecar_token_alias(monkeypatch):
    monkeypatch.setenv("ENV", "prod")
    monkeypatch.setenv("PY_SIDECAR_INTERNAL_TOKEN", SIDECAR_ACTIVE)
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", JAVA_ACTIVE)
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_BASE_URL", "https://llm.example.com/v1")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_MODEL", "prod-model")
    monkeypatch.setenv("COGNITION_LLM_PRIMARY_KEY", "prod-api-key")
    monkeypatch.setenv("COGNITION_PRINCIPAL_SIGNING_SECRET", PRINCIPAL_ACTIVE)
    monkeypatch.setenv("PG_SSLMODE", "require")
    get_settings.cache_clear()

    settings = get_settings()

    assert settings.is_prod
    assert settings.security.internal_token == SIDECAR_ACTIVE


def test_prod_settings_accepts_distinct_ingress_rotation_token(monkeypatch):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN_ROTATION", SIDECAR_ROTATION)
    get_settings.cache_clear()

    settings = get_settings()

    assert settings.security.internal_token_rotation == SIDECAR_ROTATION
    assert not hasattr(settings.java_api, "java_api_internal_token_rotation")


def test_prod_settings_rejects_duplicate_ingress_rotation_token(monkeypatch):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN_ROTATION", SIDECAR_ACTIVE)
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="active and rotation ingress tokens must differ"):
        get_settings()


def test_prod_settings_rejects_rotation_without_active_ingress_token(monkeypatch):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", "")
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN_ROTATION", SIDECAR_ROTATION)
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="COGNITION_PY_INTERNAL_TOKEN"):
        get_settings()


def test_prod_settings_rejects_short_internal_tokens(monkeypatch):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", "short-token")
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="COGNITION_PY_INTERNAL_TOKEN"):
        get_settings()


@pytest.mark.parametrize(
    "bad_token",
    [
        "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789+/AbCdefgh",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    ],
)
def test_prod_settings_rejects_noncanonical_or_repetitive_tokens(monkeypatch, bad_token):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", bad_token)
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="COGNITION_PY_INTERNAL_TOKEN"):
        get_settings()


@pytest.mark.parametrize(
    ("env_key", "token"),
    [
        ("COGNITION_PY_INTERNAL_TOKEN", f" {SIDECAR_ACTIVE}"),
        ("JAVA_API_INTERNAL_TOKEN", f"{JAVA_ACTIVE} "),
        ("COGNITION_PY_INTERNAL_TOKEN_ROTATION", f" {SIDECAR_ROTATION} "),
    ],
)
def test_prod_settings_rejects_surrounding_token_whitespace(monkeypatch, env_key, token):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv(env_key, token)
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="surrounding whitespace"):
        get_settings()


@pytest.mark.parametrize("weak_fragment", ["default", "test-secret", "test_secret"])
def test_prod_settings_rejects_java_aligned_weak_token_patterns(monkeypatch, weak_fragment):
    _set_required_prod_env(monkeypatch)
    token = f"AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_{weak_fragment}_X"
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", token)
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="known weak development pattern"):
        get_settings()


def test_prod_settings_rejects_equal_directional_internal_tokens(monkeypatch):
    _set_required_prod_env(monkeypatch)
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", SIDECAR_ACTIVE)
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="directional internal tokens must be distinct"):
        get_settings()


@pytest.mark.parametrize(
    ("env_key", "message_fragment"),
    [
        ("COGNITION_PY_INTERNAL_TOKEN", "COGNITION_PY_INTERNAL_TOKEN"),
        ("JAVA_API_INTERNAL_TOKEN", "JAVA_API_INTERNAL_TOKEN"),
        ("COGNITION_LLM_PRIMARY_BASE_URL", "COGNITION_LLM_PRIMARY_BASE_URL"),
        ("COGNITION_LLM_PRIMARY_MODEL", "COGNITION_LLM_PRIMARY_MODEL"),
        ("COGNITION_LLM_PRIMARY_KEY", "COGNITION_LLM_PRIMARY_KEY"),
        ("COGNITION_PRINCIPAL_SIGNING_SECRET", "COGNITION_PRINCIPAL_SIGNING_SECRET"),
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
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", SIDECAR_ACTIVE)
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", JAVA_ACTIVE)
    monkeypatch.setenv("LLM_PRIMARY_BASE_URL", "https://llm.example.com/v1")
    monkeypatch.setenv("LLM_PRIMARY_MODEL", "local-placeholder")
    monkeypatch.setenv("LLM_PRIMARY_API_KEY", "prod-api-key")
    monkeypatch.setenv("COGNITION_PRINCIPAL_SIGNING_SECRET", PRINCIPAL_ACTIVE)
    monkeypatch.setenv("PG_SSLMODE", "require")
    get_settings.cache_clear()

    with pytest.raises(RuntimeError, match="LLM_PRIMARY_MODEL"):
        get_settings()
