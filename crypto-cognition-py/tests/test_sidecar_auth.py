from __future__ import annotations

import base64
import hashlib
import hmac
import importlib
import json
import time
from types import SimpleNamespace

from fastapi.testclient import TestClient

from crypto_cognition_sidecar.config import get_settings


class _NonceStore:
    def __init__(self) -> None:
        self.keys: set[str] = set()

    async def set(self, key: str, _value: str, **_kwargs) -> bool:
        if key in self.keys:
            return False
        self.keys.add(key)
        return True


def _client(
    monkeypatch,
    *,
    token: str | None = "test-internal-token",
    rotation_token: str | None = None,
    principal_secret: str | None = None,
    principal_rotation_secret: str | None = None,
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
    if principal_secret is None:
        monkeypatch.delenv("COGNITION_PRINCIPAL_SIGNING_SECRET", raising=False)
    else:
        monkeypatch.setenv("COGNITION_PRINCIPAL_SIGNING_SECRET", principal_secret)
    if principal_rotation_secret is None:
        monkeypatch.delenv("COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION", raising=False)
    else:
        monkeypatch.setenv("COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION", principal_rotation_secret)
    get_settings.cache_clear()

    import crypto_cognition_sidecar.main as main

    return TestClient(importlib.reload(main).app)


def _principal_header(
    secret: str, *, user_id: int | None, scope: str, tenant_id: int | None = 8
) -> str:
    now = int(time.time())
    payload = {
        "expiresAt": now + 90,
        "issuedAt": now,
        "principalType": "USER" if user_id is not None else "SERVICE",
        "requestId": "request-auth-0001",
        "scope": scope,
        "tenantId": tenant_id if user_id is not None else None,
        "userId": user_id,
    }
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode()
    encoded = base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")
    signature = hmac.new(secret.encode(), encoded.encode(), hashlib.sha256).digest()
    return f"{encoded}.{base64.urlsafe_b64encode(signature).rstrip(b'=').decode('ascii')}"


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


def test_model_internal_routes_require_internal_token(monkeypatch):
    client = _client(monkeypatch, token="secret")

    missing = client.post("/internal/models/predict", json={})
    assert missing.status_code == 401
    assert missing.json()["error"] == "internal_token_missing"
    # 已通过鉴权的请求应继续进入 Pydantic 契约校验，而不是被 middleware 拦截。
    allowed = client.post(
        "/internal/models/predict", json={}, headers={"X-Internal-Token": "secret"}
    )
    assert allowed.status_code == 422


def test_java_api_outbound_token_cannot_authenticate_sidecar_ingress(monkeypatch):
    monkeypatch.delenv("COGNITION_PY_INTERNAL_TOKEN", raising=False)
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", "shared-dev-token")
    get_settings.cache_clear()

    import crypto_cognition_sidecar.main as main

    client = TestClient(importlib.reload(main).app)

    response = client.get("/ready", headers={"X-Internal-Token": "shared-dev-token"})

    assert response.status_code == 401
    assert response.json()["error"] == "internal_token_not_configured"


def test_user_scoped_routes_require_signed_principal_context(monkeypatch):
    secret = "QwErTyUiOpAsDfGhJkLzXcVbNm1234567890_-QwErTyUi"
    client = _client(monkeypatch, token="secret", principal_secret=secret)
    common = {"X-Internal-Token": "secret"}

    missing = client.get("/api/cognition/agent/sessions", headers=common)
    assert missing.status_code == 401
    assert missing.json()["error"] == "principal_context_invalid"

    valid_headers = {
        **common,
        "X-Cognition-Principal": _principal_header(secret, user_id=7, scope="agent.sessions"),
    }
    valid = client.get("/api/cognition/agent/sessions", headers=valid_headers)
    assert valid.status_code == 503

    unscoped = client.get(
        "/api/cognition/agent/sessions",
        headers={
            **common,
            "X-Cognition-Principal": _principal_header(
                secret, user_id=7, tenant_id=None, scope="agent.sessions"
            ),
        },
    )
    assert unscoped.status_code == 401
    assert unscoped.json()["error"] == "principal_context_invalid"

    tampered = valid_headers.copy()
    token = tampered["X-Cognition-Principal"]
    signature = token.rsplit(".", 1)[1]
    encoded = token.split(".")[0]
    raw = base64.urlsafe_b64decode(encoded + "==").replace(b'"tenantId":8', b'"tenantId":9')
    tampered["X-Cognition-Principal"] = (
        f"{base64.urlsafe_b64encode(raw).rstrip(b'=').decode()}.{signature}"
    )
    rejected = client.get("/api/cognition/agent/sessions", headers=tampered)
    assert rejected.status_code == 401
    assert rejected.json()["error"] == "principal_context_invalid"


def test_user_scoped_routes_accept_principal_rotation_secret(monkeypatch):
    active = "QwErTyUiOpAsDfGhJkLzXcVbNm1234567890_-QwErTyUi"
    rotation = "AsDfGhJkLzXcVbNmQwErTyUiOp1234567890_-AsDfGh"
    client = _client(
        monkeypatch,
        token="secret",
        principal_secret=active,
        principal_rotation_secret=rotation,
    )

    response = client.get(
        "/api/cognition/agent/sessions",
        headers={
            "X-Internal-Token": "secret",
            "X-Cognition-Principal": _principal_header(rotation, user_id=7, scope="agent.sessions"),
        },
    )

    assert response.status_code == 503


def test_user_scoped_routes_reject_service_principal(monkeypatch):
    secret = "QwErTyUiOpAsDfGhJkLzXcVbNm1234567890_-QwErTyUi"
    client = _client(monkeypatch, token="secret", principal_secret=secret)

    response = client.get(
        "/api/cognition/agent/sessions",
        headers={
            "X-Internal-Token": "secret",
            "X-Cognition-Principal": _principal_header(
                secret, user_id=None, scope="agent.sessions"
            ),
        },
    )

    assert response.status_code == 403
    assert response.json()["detail"] == "principal_user_required"


def test_chat_rejects_principal_for_a_different_request_id(monkeypatch):
    secret = "QwErTyUiOpAsDfGhJkLzXcVbNm1234567890_-QwErTyUi"
    client = _client(monkeypatch, token="secret", principal_secret=secret)

    response = client.post(
        "/api/cognition/agent/chat",
        headers={
            "X-Internal-Token": "secret",
            "X-Cognition-Principal": _principal_header(secret, user_id=7, scope="agent.chat"),
        },
        json={
            "sessionId": "session-auth-0001",
            "symbol": "BTC-USDT",
            "query": "status",
            "requestId": "request-auth-0002",
        },
    )

    assert response.status_code == 403
    assert response.json()["detail"] == "principal_request_mismatch"


async def test_destructive_principal_nonce_is_scoped_to_target_path(monkeypatch):
    from crypto_cognition_sidecar.api import security

    store = _NonceStore()
    monkeypatch.setattr(security, "_principal_nonce_store", store)
    first = SimpleNamespace(url=SimpleNamespace(path="/api/cognition/agent/sessions/session-a"))
    second = SimpleNamespace(url=SimpleNamespace(path="/api/cognition/agent/sessions/session-b"))

    assert await security._consume_principal_nonce(first, "signed-principal") is True
    assert await security._consume_principal_nonce(first, "signed-principal") is False
    assert await security._consume_principal_nonce(second, "signed-principal") is True
    assert len(store.keys) == 2
