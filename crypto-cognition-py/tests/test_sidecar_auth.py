from __future__ import annotations

import importlib

from fastapi.testclient import TestClient

from crypto_cognition_sidecar.config import get_settings


def _client(
    monkeypatch,
    *,
    token: str | None = "test-internal-token",
    rotation_token: str | None = None,
) -> TestClient:
    if token is None:
        monkeypatch.delenv("COGNITION_PY_INTERNAL_TOKEN", raising=False)
        monkeypatch.delenv("JAVA_API_INTERNAL_TOKEN", raising=False)
    else:
        monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", token)
        monkeypatch.delenv("JAVA_API_INTERNAL_TOKEN", raising=False)
    if rotation_token is None:
        monkeypatch.delenv("COGNITION_PY_INTERNAL_TOKEN_ROTATION", raising=False)
    else:
        monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN_ROTATION", rotation_token)
    get_settings.cache_clear()

    import crypto_cognition_sidecar.main as main

    return TestClient(importlib.reload(main).app)


def test_health_and_metrics_remain_public_when_internal_token_is_configured(monkeypatch):
    client = _client(monkeypatch, token="secret")

    assert client.get("/health").status_code == 200
    assert client.get("/metrics").status_code == 200


def test_protected_sidecar_routes_fail_closed_when_internal_token_is_not_configured(monkeypatch):
    client = _client(monkeypatch, token=None)

    response = client.get("/ready")

    assert response.status_code == 401
    assert response.json()["error"] == "internal_token_not_configured"


def test_ready_rejects_missing_or_invalid_internal_token(monkeypatch):
    client = _client(monkeypatch, token="secret")

    missing = client.get("/ready")
    invalid = client.get("/ready", headers={"X-Internal-Token": "wrong"})

    assert missing.status_code == 401
    assert missing.json()["error"] == "internal_token_missing"
    assert invalid.status_code == 401
    assert invalid.json()["error"] == "internal_token_invalid"


def test_ready_accepts_valid_internal_token(monkeypatch):
    client = _client(monkeypatch, token="secret")

    response = client.get("/ready", headers={"X-Internal-Token": "secret"})

    assert response.status_code == 200
    assert response.json()["env"] in {"dev", "test", "prod"}


def test_ready_accepts_active_and_rotation_internal_tokens(monkeypatch):
    client = _client(monkeypatch, token="active-secret", rotation_token="rotation-secret")

    active = client.get("/ready", headers={"X-Internal-Token": "active-secret"})
    rotation = client.get("/ready", headers={"X-Internal-Token": "rotation-secret"})

    assert active.status_code == 200
    assert rotation.status_code == 200


def test_cognition_api_routes_require_internal_token(monkeypatch):
    client = _client(monkeypatch, token="secret")

    missing = client.get("/api/cognition/agent/tools")
    allowed = client.get("/api/cognition/agent/tools", headers={"X-Internal-Token": "secret"})

    assert missing.status_code == 401
    assert missing.json()["error"] == "internal_token_missing"
    assert allowed.status_code == 200


def test_java_api_outbound_token_cannot_authenticate_sidecar_ingress(monkeypatch):
    monkeypatch.delenv("COGNITION_PY_INTERNAL_TOKEN", raising=False)
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", "shared-dev-token")
    get_settings.cache_clear()

    import crypto_cognition_sidecar.main as main

    client = TestClient(importlib.reload(main).app)

    response = client.get("/ready", headers={"X-Internal-Token": "shared-dev-token"})

    assert response.status_code == 401
    assert response.json()["error"] == "internal_token_not_configured"
