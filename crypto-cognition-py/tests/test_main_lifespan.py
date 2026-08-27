from __future__ import annotations

import pytest

from crypto_cognition_sidecar import llm, main
from crypto_cognition_sidecar.agent import session_store as session_store_module
from crypto_cognition_sidecar.integrations import java_api


class _Closeable:
    def __init__(self) -> None:
        self.closed = False

    async def close(self) -> None:
        self.closed = True


class _Store(_Closeable):
    def __init__(self, *, fail_initialize: bool = False) -> None:
        super().__init__()
        self.initialized = False
        self.fail_initialize = fail_initialize

    async def initialize(self) -> None:
        if self.fail_initialize:
            raise RuntimeError("postgres migration failed")
        self.initialized = True

    async def purge_expired_sessions(self, retention_days: int) -> int:
        assert retention_days > 0
        return 0


@pytest.mark.asyncio
async def test_lifespan_initializes_session_store_before_serving_and_closes_resources(monkeypatch):
    store = _Store()
    gateway = _Closeable()
    client = _Closeable()
    monkeypatch.setattr(session_store_module, "get_session_store", lambda: store)
    monkeypatch.setattr(llm, "get_llm_gateway", lambda: gateway)
    monkeypatch.setattr(java_api, "get_java_client", lambda: client)

    async with main.lifespan(main.app):
        assert store.initialized is True
        assert store.closed is False

    assert store.closed is True
    assert gateway.closed is True
    assert client.closed is True


@pytest.mark.asyncio
async def test_lifespan_fails_startup_when_session_schema_migration_fails(monkeypatch):
    store = _Store(fail_initialize=True)
    monkeypatch.setattr(session_store_module, "get_session_store", lambda: store)

    with pytest.raises(RuntimeError, match="postgres migration failed"):
        async with main.lifespan(main.app):
            pytest.fail("application must not serve before session schema is ready")

    assert store.closed is False
