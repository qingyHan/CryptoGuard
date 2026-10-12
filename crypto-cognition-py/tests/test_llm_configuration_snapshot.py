from types import SimpleNamespace

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from crypto_cognition_sidecar.api import security
from crypto_cognition_sidecar.api.routes import health
from crypto_cognition_sidecar.llm.configuration import configuration_snapshot, llm_configured


def settings(primary=True, secondary=False):
    values = {"llm_timeout_seconds": 30, "llm_max_retries": 2}
    for slot, complete in (("primary", primary), ("secondary", secondary)):
        values.update(
            {
                f"{slot}_base_url": "https://user:password@private.invalid/api?key=secret"
                if complete
                else " ",
                f"{slot}_model": "private-model" if complete else "",
                f"{slot}_api_key": "private-key" if complete else "",
            }
        )
    return SimpleNamespace(llm=SimpleNamespace(**values))


@pytest.mark.parametrize("primary,secondary", [(True, False), (False, True), (False, False)])
@pytest.mark.parametrize("forced", [True, False])
def test_snapshot_matches_runtime_and_never_discloses_credentials(
    monkeypatch, primary, secondary, forced
):
    monkeypatch.setenv("COGNITION_LOCAL_NO_LLM", str(forced))
    config = settings(primary, secondary)
    result = configuration_snapshot(config)
    assert (
        result["canAttemptLlm"] == llm_configured(config) == ((primary or secondary) and not forced)
    )
    assert result["forcedOff"] is forced
    assert [p["configured"] for p in result["providers"]] == [primary, secondary]
    assert result["connectivity"] == result["evidenceValidation"] == "NOT_TESTED"
    for private in ("password", "private.invalid", "private-model", "private-key", "secret"):
        assert private not in str(result)


def test_partial_provider_does_not_count_as_configured(monkeypatch):
    monkeypatch.delenv("COGNITION_LOCAL_NO_LLM", raising=False)
    config = settings()
    config.llm.primary_api_key = " "
    provider = configuration_snapshot(config)["providers"][0]
    assert provider == {
        "slot": "primary",
        "hasEndpoint": True,
        "hasModel": True,
        "hasKey": False,
        "configured": False,
    }
    assert not llm_configured(config)


def test_internal_route_rejects_unauthenticated_access_and_returns_safe_snapshot(monkeypatch):
    config = settings()
    config.security = SimpleNamespace(
        internal_token="internal-test-token", internal_token_rotation=""
    )
    monkeypatch.setattr(security, "get_settings", lambda: config)
    monkeypatch.setattr(health, "get_settings", lambda: config)
    app = FastAPI()
    app.include_router(health.router)
    security.install_internal_auth_middleware(app)
    client = TestClient(app)
    url = "/internal/configuration/llm"
    assert client.get(url).status_code == 401
    assert client.get(url, headers={"X-Internal-Token": "invalid"}).status_code == 401
    response = client.get(url, headers={"X-Internal-Token": "internal-test-token"})
    assert response.status_code == 200
    assert response.json()["providers"][0]["hasKey"] is True
    assert "private-key" not in response.text
