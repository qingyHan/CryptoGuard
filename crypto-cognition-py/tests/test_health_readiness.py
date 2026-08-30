from __future__ import annotations

from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest

from crypto_cognition_sidecar.api.routes import health


def _settings(*, env: str = "dev", llm_configured: bool = False):
    value = "configured" if llm_configured else ""
    return SimpleNamespace(
        service=SimpleNamespace(env=env),
        llm=SimpleNamespace(
            primary_api_key=value,
            primary_base_url=value,
            primary_model=value,
        ),
        redis=SimpleNamespace(),
        postgres=SimpleNamespace(),
        clickhouse=SimpleNamespace(),
    )


@pytest.mark.asyncio
async def test_dev_readiness_allows_deterministic_mode_when_dependencies_are_reachable(
    monkeypatch,
):
    monkeypatch.setattr(health, "get_settings", lambda: _settings())
    monkeypatch.setattr(health, "_probe_redis", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_postgres", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_clickhouse", AsyncMock(return_value=True))

    result = await health.ready()

    assert result["ready"] is True
    assert result["degraded"] is True
    assert result["inferenceMode"] == "deterministic"


@pytest.mark.asyncio
async def test_readiness_fails_when_a_required_dependency_is_unreachable(monkeypatch):
    monkeypatch.setattr(health, "get_settings", lambda: _settings(llm_configured=True))
    monkeypatch.setattr(health, "_probe_redis", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_postgres", AsyncMock(return_value=False))
    monkeypatch.setattr(health, "_probe_clickhouse", AsyncMock(return_value=True))

    result = await health.ready()

    assert result["ready"] is False
    assert result["checks"]["postgres_reachable"] is False


@pytest.mark.asyncio
async def test_readiness_fails_until_session_store_migration_is_ready(monkeypatch):
    monkeypatch.setattr(health, "get_settings", lambda: _settings(llm_configured=True))
    monkeypatch.setattr(health, "_probe_redis", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_postgres", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_clickhouse", AsyncMock(return_value=True))

    request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(session_store_ready=False)))
    result = await health.ready(request)

    assert result["ready"] is False
    assert result["checks"]["session_store_ready"] is False


@pytest.mark.asyncio
async def test_production_readiness_requires_llm_configuration(monkeypatch):
    monkeypatch.setattr(health, "get_settings", lambda: _settings(env="prod"))
    monkeypatch.setattr(health, "_probe_redis", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_postgres", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_clickhouse", AsyncMock(return_value=True))

    result = await health.ready()

    assert result["ready"] is False
    assert result["checks"]["llm_configured"] is False


@pytest.mark.asyncio
async def test_local_no_llm_flag_overrides_dotenv_configuration(monkeypatch):
    monkeypatch.setenv("COGNITION_LOCAL_NO_LLM", "true")
    monkeypatch.setattr(health, "get_settings", lambda: _settings(llm_configured=True))
    monkeypatch.setattr(health, "_probe_redis", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_postgres", AsyncMock(return_value=True))
    monkeypatch.setattr(health, "_probe_clickhouse", AsyncMock(return_value=True))

    result = await health.ready()

    assert result["ready"] is True
    assert result["degraded"] is True
    assert result["inferenceMode"] == "deterministic"
    assert result["checks"]["llm_configured"] is False


@pytest.mark.asyncio
async def test_capabilities_reports_each_ai_boundary_without_hiding_llm_absence(monkeypatch):
    monkeypatch.setattr(health, "get_settings", lambda: _settings(llm_configured=False))
    monkeypatch.setattr(
        health,
        "inspect_configured_artifact",
        lambda: (False, "model_artifact_not_configured", None),
    )

    result = await health.capabilities()

    assert result["factsOnly"]["status"] == "AVAILABLE"
    assert result["agent"] == {
        "status": "UNAVAILABLE",
        "reason": "LLM_NOT_CONFIGURED",
    }
    assert result["knowledge"] == {
        "status": "AVAILABLE",
        "reason": None,
        "source": "approved-project-knowledge",
    }
    assert result["prediction"] == {
        "status": "UNAVAILABLE",
        "reason": "model_artifact_not_configured",
        "artifactDigest": None,
    }
