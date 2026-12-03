from __future__ import annotations

import asyncio
import time
from dataclasses import dataclass, field

import httpx
import pytest
from fastapi import FastAPI
from starlette.requests import Request
from starlette.responses import StreamingResponse

from crypto_cognition_sidecar.api.security import install_internal_auth_middleware
from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.integrations.java_api.client import JavaApiClient
from crypto_cognition_sidecar.request_budget import DEADLINE_HEADER, current_budget


@dataclass
class Probe:
    cancelled: bool = False
    entered: int = 0
    callback_attempts: int = 0
    entered_blocked: asyncio.Event = field(default_factory=asyncio.Event)
    stream_deadline: int | None = None


def deadline_after(milliseconds: int) -> str:
    return str(time.time_ns() // 1_000_000 + milliseconds)


@pytest.fixture
def api(monkeypatch):
    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", "synthetic-sidecar-token")
    monkeypatch.setenv("JAVA_API_INTERNAL_TOKEN", "synthetic-callback-token")
    monkeypatch.setenv("COGNITION_PY_TIMEOUT_MS", "140")
    monkeypatch.setenv("COGNITION_CHAT_TURN_TIMEOUT_MS", "400")
    get_settings.cache_clear()
    app = FastAPI()
    install_internal_auth_middleware(app)
    probe = Probe()

    @app.get("/api/cognition/test/budget")
    async def bound():
        probe.entered += 1
        budget = current_budget()
        assert budget is not None
        return {"deadline": budget.epoch_ms, "remaining": budget.remaining()}

    @app.post("/api/cognition/test/blocked")
    async def blocked(request: Request):
        assert await request.body() == b"payload"
        probe.entered += 1
        probe.entered_blocked.set()
        try:
            await asyncio.sleep(10)
        finally:
            probe.cancelled = True

    @app.get("/api/cognition/test/callback")
    async def callback():
        budget = current_budget()
        assert budget is not None

        def fail(request: httpx.Request):
            probe.callback_attempts += 1
            assert request.headers[DEADLINE_HEADER] == str(budget.epoch_ms)
            assert request.extensions["timeout"]["read"] <= 0.14 + 1e-9
            raise httpx.ReadTimeout("synthetic stalled callback", request=request)

        client = JavaApiClient()
        client._client = httpx.AsyncClient(
            base_url="http://in-memory-java", transport=httpx.MockTransport(fail)
        )
        try:
            await client._get("/api/internal/test")
        finally:
            await client.close()

    @app.post("/api/cognition/agent/chat/stream")
    async def stream(blocked: bool = False):
        budget = current_budget()
        assert budget is not None
        probe.stream_deadline = budget.epoch_ms
        if blocked:
            try:
                await asyncio.Event().wait()
            finally:
                probe.cancelled = True

        async def events():
            yield b"data: first\n\n"
            await asyncio.sleep(0.35)
            yield b"data: last\n\n"

        return StreamingResponse(events(), media_type="text/event-stream")

    yield app, probe
    get_settings.cache_clear()


@pytest.fixture
def auth():
    return {"X-Internal-Token": "synthetic-sidecar-token"}


async def test_clamps_wire_deadline_and_rejects_untrusted_or_invalid_values(api, auth):
    app, probe = api
    path = "/api/cognition/test/budget"
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app), base_url="http://sidecar"
    ) as c:
        assert (await c.get(path, headers={DEADLINE_HEADER: "bad"})).status_code == 401
        assert (await c.get(path, headers={**auth, DEADLINE_HEADER: "bad"})).status_code == 400
        assert (
            await c.get(path, headers={**auth, DEADLINE_HEADER: "9223372036854775808"})
        ).status_code == 400
        duplicate = [
            *auth.items(),
            (DEADLINE_HEADER, deadline_after(2_000)),
            (DEADLINE_HEADER, deadline_after(2_000)),
        ]
        assert (await c.get(path, headers=duplicate)).status_code == 400
        assert (
            await c.get(path, headers={**auth, DEADLINE_HEADER: deadline_after(-1000)})
        ).status_code == 504
        assert probe.entered == 0
        start = time.time_ns() // 1_000_000
        sup = deadline_after(2_000)
        response = await c.get(path, headers={**auth, DEADLINE_HEADER: sup})
        assert response.status_code == 200
        assert start < response.json()["deadline"] < int(sup)
        tighter = deadline_after(100)
        response = await c.get(path, headers={**auth, DEADLINE_HEADER: tighter})
        assert response.status_code == 200
        assert response.json()["deadline"] == int(tighter)
    assert current_budget() is None


async def test_rpc_expires_and_cancels_handler_after_body_read(api, auth):
    app, probe = api
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app), base_url="http://sidecar"
    ) as c:
        response = await c.post("/api/cognition/test/blocked", content=b"payload", headers=auth)
    assert response.status_code == 504
    assert response.json() == {"detail": "cognition_deadline_exceeded"}
    assert probe.entered == 1 and probe.cancelled


async def test_client_disconnect_cancels_rpc_before_deadline(api, auth, monkeypatch):
    monkeypatch.setenv("COGNITION_PY_TIMEOUT_MS", "2000")
    get_settings.cache_clear()
    app, probe = api
    path = "/api/cognition/test/blocked"
    requests = iter([{"type": "http.request", "body": b"payload", "more_body": False}])
    sent = []

    async def receive():
        request = next(requests, None)
        if request is not None:
            return request
        await probe.entered_blocked.wait()
        return {"type": "http.disconnect"}

    async def send(message):
        sent.append(message)

    scope = {
        "type": "http",
        "asgi": {"version": "3.0", "spec_version": "2.4"},
        "method": "POST",
        "scheme": "http",
        "path": path,
        "headers": [(name.lower().encode(), value.encode()) for name, value in auth.items()],
        "query_string": b"",
    }
    async with asyncio.timeout(1):
        await app(scope, receive, send)
    assert probe.entered == 1 and probe.cancelled
    assert sent == []


async def test_callback_backoff_consumes_shared_budget_with_no_second_attempt(api, auth):
    app, probe = api
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app), base_url="http://sidecar"
    ) as c:
        response = await c.get("/api/cognition/test/callback", headers=auth)
    assert response.status_code == 504
    assert probe.callback_attempts == 1


async def test_sse_budget_is_authenticated_and_bounds_response_headers(api, auth):
    app, probe = api
    path = "/api/cognition/agent/chat/stream"
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app), base_url="http://sidecar"
    ) as c:
        assert (await c.post(path, headers={DEADLINE_HEADER: "bad"})).status_code == 401
        assert (await c.post(path, headers={**auth, DEADLINE_HEADER: "bad"})).status_code == 400
        expired = await c.post(path, headers={**auth, DEADLINE_HEADER: deadline_after(-1000)})
        assert expired.status_code == 504
        assert expired.json() == {"detail": "cognition_deadline_exceeded"}
        assert probe.stream_deadline is None

        deadline = deadline_after(250)
        blocked = await c.post(f"{path}?blocked=true", headers={**auth, DEADLINE_HEADER: deadline})
    assert blocked.status_code == 504
    assert blocked.json() == {"detail": "cognition_deadline_exceeded"}
    assert probe.stream_deadline == int(deadline)
    assert probe.cancelled


async def test_sse_deadline_after_headers_is_left_to_producer(api, auth):
    app, probe = api
    deadline = deadline_after(250)
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app), base_url="http://sidecar"
    ) as c:
        response = await c.post(
            "/api/cognition/agent/chat/stream", headers={**auth, DEADLINE_HEADER: deadline}
        )
    assert response.status_code == 200
    assert response.content == b"data: first\n\ndata: last\n\n"
    assert probe.stream_deadline == int(deadline)
    assert current_budget() is None
