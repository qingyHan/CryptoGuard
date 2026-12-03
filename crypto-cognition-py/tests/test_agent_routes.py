from __future__ import annotations

import asyncio
import json
import time

import httpx
import pytest
from fastapi import FastAPI, HTTPException, Request
from fastapi.testclient import TestClient

from crypto_cognition_sidecar.agent.contracts import AgentResponse, ChatStep
from crypto_cognition_sidecar.agent.session_store import (
    ChatOwner,
    RequestIdConflictError,
    SessionInvalidatedError,
    SessionTurnConflictError,
    TurnClaim,
)
from crypto_cognition_sidecar.api.routes import agent as agent_router
from crypto_cognition_sidecar.api.security import install_internal_auth_middleware
from crypto_cognition_sidecar.request_budget import DEADLINE_HEADER, current_budget

_CHAT_OWNER = ChatOwner(8, 7)


def _principal_request(scope: str, request_id: str, owner: ChatOwner = _CHAT_OWNER) -> Request:
    request = Request({"type": "http"})
    request.state.principal_context = {
        "principalType": "USER",
        "scope": scope,
        "requestId": request_id,
        "tenantId": owner.tenant_id,
        "userId": owner.user_id,
    }
    return request


async def _chat(req: agent_router.AgentChatRequest, *, user_id: int = _CHAT_OWNER.user_id):
    request = _principal_request(
        "agent.chat", req.request_id, ChatOwner(_CHAT_OWNER.tenant_id, user_id)
    )
    return await agent_router.chat(req, request)


async def _stream_chat(req: agent_router.AgentChatRequest, *, user_id: int = _CHAT_OWNER.user_id):
    request = _principal_request(
        "agent.chat", req.request_id, ChatOwner(_CHAT_OWNER.tenant_id, user_id)
    )
    return await agent_router.stream_chat(req, request)


def test_stream_view_preserves_middle_extrema_and_all_candles():
    klines = [{"high": 100, "low": 90, "volume": 1} for _ in range(120)]
    klines[60] = {"high": 200, "low": 50, "volume": 999}
    response = AgentResponse(
        session_id="session-snapshot",
        answer="事实",
        correlation_id="snapshot-test",
        view_spec={"type": "KLINE_TREND", "data": {"klines": klines}},
    )
    payload = agent_router._stream_final_payload(response)
    assert payload["viewSpec"] == response.view_spec
    assert len(payload["viewSpec"]["data"]["klines"]) == 120
    assert payload["truncated"] is False


def test_oversized_stream_view_is_explicitly_omitted_not_sampled():
    response = AgentResponse(
        session_id="session-snapshot",
        answer="事实",
        correlation_id="snapshot-test",
        view_spec={"type": "KLINE_TREND", "data": {"klines": [{"raw": "x" * 70000}]}},
    )
    payload = agent_router._stream_final_payload(response)
    assert "viewSpec" not in payload
    assert payload["truncated"] is True
    assert len(response.view_spec["data"]["klines"][0]["raw"]) == 70000


class FakeStore:
    def __init__(self) -> None:
        self.messages: list[dict] = []
        self.responses: dict[tuple[str, str], dict] = {}
        self.turns: dict[tuple[str, str], str] = {}
        self.fingerprints: dict[tuple[str, str], str] = {}
        self.owner_tokens: dict[tuple[str, str], str] = {}
        self.renew_result = True

    async def upsert_session(self, *args, **kwargs) -> bool:
        return True

    async def update_session_metadata(
        self,
        session_id,
        symbol,
        title,
        user_id,
        request_id,
        owner_token,
    ) -> None:
        assert self.owner_tokens.get((session_id, request_id)) == owner_token
        assert self.turns.get((session_id, request_id)) == "RUNNING"

    async def get_history(
        self, session_id: str, user_id: int | None = None, exclude_request_id: str | None = None
    ) -> list:
        return []

    async def begin_turn(
        self,
        session_id: str,
        request_id: str,
        request_fingerprint: str,
        user_id: int | None = None,
    ) -> TurnClaim:
        key = (session_id, request_id)
        if key in self.fingerprints and self.fingerprints[key] != request_fingerprint:
            raise RequestIdConflictError("chat_request_id_conflict")
        status = self.turns.get(key)
        if status is None:
            token = f"owner-{request_id}"
            self.turns[key] = "RUNNING"
            self.fingerprints[key] = request_fingerprint
            self.owner_tokens[key] = token
            return TurnClaim("CLAIMED", owner_token=token)
        if status == "COMPLETED":
            return TurnClaim("COMPLETED", response=self.responses.get(key))
        return TurnClaim("IN_PROGRESS", retry_after_seconds=60)

    async def renew_turn(self, session_id: str, request_id: str, owner_token: str) -> bool:
        return (
            self.renew_result
            and self.owner_tokens.get((session_id, request_id)) == owner_token
            and self.turns.get((session_id, request_id)) == "RUNNING"
        )

    async def complete_turn(
        self,
        session_id: str,
        request_id: str,
        owner_token: str,
        response: dict,
        assistant_content: str,
        **kwargs,
    ) -> None:
        key = (session_id, request_id)
        if self.owner_tokens.get(key) != owner_token:
            raise SessionInvalidatedError("chat_session_or_turn_invalid")
        self.turns[key] = "COMPLETED"
        self.responses[key] = response
        await self.add_message(
            session_id,
            "assistant",
            assistant_content,
            request_id=request_id,
            owner_token=owner_token,
            **kwargs,
        )

    async def fail_turn(self, session_id: str, request_id: str, owner_token: str) -> bool:
        key = (session_id, request_id)
        if self.owner_tokens.get(key) == owner_token and self.turns.get(key) == "RUNNING":
            self.turns[key] = "FAILED"
            self.messages = [
                message
                for message in self.messages
                if message["kwargs"].get("request_id") != request_id
            ]
            return True
        return False

    async def delete_session(self, *args, **kwargs) -> bool:
        return True

    async def add_message(self, session_id: str, role: str, content: str, **kwargs) -> None:
        self.messages.append(
            {
                "session_id": session_id,
                "role": role,
                "content": content,
                "kwargs": kwargs,
            }
        )


class FakeOrchestrator:
    async def run(self, **kwargs) -> AgentResponse:
        on_event = kwargs.get("on_event")
        if on_event is not None:
            await on_event(
                "session",
                {
                    "sessionId": kwargs["session_id"],
                    "correlationId": "corr-1",
                    "symbol": kwargs["symbol"],
                },
            )
            await on_event("step", {"stepIndex": 0, "status": "reasoning"})
        return AgentResponse(
            sessionId=kwargs["session_id"],
            answer="基于项目证据的回答",
            steps=[
                ChatStep(
                    stepIndex=0,
                    actionName="query_kline",
                    observation={"count": 1},
                )
            ],
            correlationId="corr-1",
            grounded=True,
            evidenceCount=1,
            dataMissingReason=None,
        )


@pytest.mark.asyncio
async def test_lease_guard_prefers_successful_fenced_completion_when_loss_signal_races():
    lease_lost = asyncio.Event()

    async def committed():
        return "committed"

    lease_lost.set()
    assert await agent_router._run_with_lease_guard(committed(), lease_lost) == "committed"


@pytest.mark.asyncio
async def test_chat_persists_agent_grounding_metadata(monkeypatch):
    store = FakeStore()
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    response = await _chat(
        agent_router.AgentChatRequest(
            sessionId="session-1",
            symbol="BTC-USDT",
            query="现在可以买吗",
            requestId="request-grounding-0001",
        )
    )

    assert response.grounded is True
    assistant_message = next(
        message for message in store.messages if message["role"] == "assistant"
    )
    assert assistant_message["kwargs"]["grounded"] is True
    assert assistant_message["kwargs"]["evidence_count"] == 1
    assert assistant_message["kwargs"]["data_missing_reason"] is None


@pytest.mark.asyncio
async def test_chat_hands_the_structured_context_to_the_investigation(monkeypatch):
    # FR-02：此前只接收 message/symbol，调查不知道是哪条预警、哪些证据节点
    store = FakeStore()
    seen: dict = {}

    class Recording(FakeOrchestrator):
        async def run(self, **kwargs):
            seen.update(kwargs)
            return await super().run(**kwargs)

    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: Recording())

    await _chat(
        agent_router.AgentChatRequest(
            sessionId="session-ctx-1",
            symbol="SOL-USDT",
            query="这条预警为什么触发",
            requestId="request-context-0001",
            context={
                "kind": "ALERT",
                "alertId": "alert-1792480646268-22514184",
                "evidenceNodeIds": ["kline-SOL-USDT-15", "trades-SOL-15"],
            },
        )
    )

    context = seen["context"]
    assert context.kind == "ALERT"
    assert context.alert_id == "alert-1792480646268-22514184"
    assert context.evidence_node_ids == ["kline-SOL-USDT-15", "trades-SOL-15"]
    assert seen["thread_id"] == agent_router._checkpoint_thread_id(
        _CHAT_OWNER, "session-ctx-1", "request-context-0001"
    )


def test_chat_context_is_validated():
    base = dict(
        sessionId="session-ctx-2", symbol="BTC-USDT", query="q", requestId="request-context-0002"
    )
    with pytest.raises(ValueError, match="kind"):
        agent_router.AgentChatRequest(**base, context={"kind": "SOMETHING"})
    with pytest.raises(ValueError, match="alertId"):
        agent_router.AgentChatRequest(**base, context={"kind": "ALERT", "alertId": "../etc"})
    with pytest.raises(ValueError, match="evidenceNodeIds"):
        agent_router.AgentChatRequest(
            **base, context={"evidenceNodeIds": [f"n-{i}" for i in range(21)]}
        )


def test_request_identity_covers_tenant_and_optional_context():
    plain = agent_router.AgentChatRequest(
        sessionId="session-ctx-3", symbol="BTC-USDT", query="q", requestId="request-context-0003"
    )
    with_context = agent_router.AgentChatRequest(
        sessionId="session-ctx-3",
        symbol="BTC-USDT",
        query="q",
        requestId="request-context-0003",
        context={"kind": "MARKET"},
    )
    fingerprint = agent_router._request_fingerprint(plain, _CHAT_OWNER)
    assert fingerprint == agent_router._request_fingerprint(plain.model_copy(), _CHAT_OWNER)
    assert fingerprint != agent_router._request_fingerprint(with_context, _CHAT_OWNER)
    assert fingerprint != agent_router._request_fingerprint(
        plain, ChatOwner(9, _CHAT_OWNER.user_id)
    )


def test_checkpoint_namespace_distinguishes_tenants_and_sessions():
    thread_id = agent_router._checkpoint_thread_id(_CHAT_OWNER, "session-one", "request-one")
    assert thread_id != agent_router._checkpoint_thread_id(
        ChatOwner(9, _CHAT_OWNER.user_id), "session-one", "request-one"
    )
    assert thread_id != agent_router._checkpoint_thread_id(
        _CHAT_OWNER, "session-two", "request-one"
    )
    assert thread_id != "request-one"


@pytest.mark.asyncio
async def test_persisted_chat_requires_request_id():
    with pytest.raises(ValueError, match="requestId"):
        agent_router.AgentChatRequest(
            sessionId="session-without-turn",
            symbol="BTC-USDT",
            query="必须建立 turn claim",
        )


@pytest.mark.asyncio
async def test_persisted_chat_rejects_path_unsafe_ids():
    with pytest.raises(ValueError, match="sessionId"):
        agent_router.AgentChatRequest(
            sessionId="unsafe/id",
            symbol="BTC-USDT",
            query="must remain path safe",
            requestId="request-safe-0001",
        )
    with pytest.raises(ValueError, match="requestId"):
        agent_router.AgentChatRequest(
            sessionId="session-safe-0001",
            symbol="BTC-USDT",
            query="must remain path safe",
            requestId="unsafe/request",
        )


def test_agent_requests_bound_query_symbol_and_history_size():
    with pytest.raises(ValueError, match="query"):
        agent_router.AgentRunRequest(query="x" * 8_001)
    with pytest.raises(ValueError, match="symbol"):
        agent_router.AgentChatRequest(
            sessionId="session-symbol-limit",
            symbol="x" * 65,
            query="valid",
            requestId="request-symbol-limit",
        )
    with pytest.raises(ValueError, match="chat_history"):
        agent_router.AgentRunRequest(
            query="valid",
            chatHistory=[
                {"role": "user", "content": "x" * 8_001},
            ],
        )


@pytest.mark.asyncio
async def test_chat_reuses_completed_response_for_same_request_id(monkeypatch):
    store = FakeStore()
    orchestrator = FakeOrchestrator()
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: orchestrator)
    request = agent_router.AgentChatRequest(
        sessionId="session-idempotent",
        symbol="BTC-USDT",
        query="现在可以买吗",
        requestId="request-0001",
    )

    first = await _chat(request)
    second = await _chat(request)

    assert first == second
    assert store.responses[("session-idempotent", "request-0001")]["schemaVersion"] == 1
    assert "response" in store.responses[("session-idempotent", "request-0001")]
    assert [message["role"] for message in store.messages] == ["user", "assistant"]
    assert store.messages[0]["kwargs"]["request_id"] == "request-0001"
    assert store.messages[1]["kwargs"]["request_id"] == "request-0001"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "payload",
    [
        {"schemaVersion": 2, "response": {}},
        {"schemaVersion": 1, "response": "not-an-object"},
        {"schemaVersion": 1, "response": {}},
        {"sessionId": "legacy-unversioned"},
        None,
    ],
)
async def test_chat_rejects_unsupported_or_invalid_completed_response(monkeypatch, payload):
    store = FakeStore()
    request = agent_router.AgentChatRequest(
        sessionId="session-invalid-replay",
        symbol="BTC-USDT",
        query="replay",
        requestId="request-invalid-replay-0001",
    )
    key = (request.session_id, request.request_id)
    store.turns[key] = "COMPLETED"
    store.fingerprints[key] = agent_router._request_fingerprint(request, _CHAT_OWNER)
    store.responses[key] = payload
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)

    with pytest.raises(HTTPException) as exc_info:
        await _chat(request)

    assert exc_info.value.status_code == 409
    assert exc_info.value.detail == "chat_session_invalidated"


@pytest.mark.asyncio
async def test_chat_rejects_same_request_id_for_different_input(monkeypatch):
    store = FakeStore()
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    await _chat(
        agent_router.AgentChatRequest(
            sessionId="session-idempotent",
            symbol="BTC-USDT",
            query="first query",
            requestId="request-conflict-0001",
        )
    )
    with pytest.raises(HTTPException) as exc_info:
        await _chat(
            agent_router.AgentChatRequest(
                sessionId="session-idempotent",
                symbol="ETH-USDT",
                query="different query",
                requestId="request-conflict-0001",
            )
        )

    assert exc_info.value.status_code == 409
    assert exc_info.value.detail == "chat_request_id_conflict"


@pytest.mark.asyncio
async def test_chat_reports_retry_after_for_active_turn(monkeypatch):
    store = FakeStore()
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    request = agent_router.AgentChatRequest(
        sessionId="session-active",
        symbol="BTC-USDT",
        query="same query",
        requestId="request-active-0001",
    )
    fingerprint = agent_router._request_fingerprint(request, _CHAT_OWNER)
    store.turns[("session-active", "request-active-0001")] = "RUNNING"
    store.fingerprints[("session-active", "request-active-0001")] = fingerprint

    with pytest.raises(HTTPException) as exc_info:
        await _chat(request)

    assert exc_info.value.status_code == 409
    assert exc_info.value.detail == "chat_turn_in_progress"
    assert exc_info.value.headers == {"Retry-After": "60"}


@pytest.mark.asyncio
async def test_lease_loss_cancels_orchestration_and_cleans_partial_messages(monkeypatch):
    store = FakeStore()
    started = asyncio.Event()
    cancelled = asyncio.Event()

    class BlockingOrchestrator:
        async def run(self, **kwargs):
            started.set()
            try:
                await asyncio.Event().wait()
            finally:
                cancelled.set()

    async def lose_lease(store_arg, session_id, request_id, owner_token, stop, lease_lost):
        await started.wait()
        lease_lost.set()

    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: BlockingOrchestrator())
    monkeypatch.setattr(agent_router, "_renew_lease_until_stopped", lose_lease)

    with pytest.raises(HTTPException) as exc_info:
        await _chat(
            agent_router.AgentChatRequest(
                sessionId="session-lease-loss",
                symbol="BTC-USDT",
                query="long turn",
                requestId="request-lease-loss-0001",
            )
        )

    assert exc_info.value.status_code == 409
    assert exc_info.value.detail == "chat_session_invalidated"

    assert cancelled.is_set()
    assert store.messages == []
    assert store.turns[("session-lease-loss", "request-lease-loss-0001")] == "FAILED"


@pytest.mark.asyncio
async def test_stream_rejects_active_turn_before_response_headers(monkeypatch):
    store = FakeStore()
    request = agent_router.AgentChatRequest(
        sessionId="session-stream-active",
        symbol="BTC-USDT",
        query="same query",
        requestId="request-stream-active-0001",
    )
    key = (request.session_id, request.request_id)
    store.turns[key] = "RUNNING"
    store.fingerprints[key] = agent_router._request_fingerprint(request, _CHAT_OWNER)
    store.owner_tokens[key] = "owner-existing"
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)

    with pytest.raises(HTTPException) as exc_info:
        await _stream_chat(request)

    assert exc_info.value.status_code == 409
    assert exc_info.value.detail == "chat_turn_in_progress"
    assert exc_info.value.headers == {"Retry-After": "60"}


@pytest.mark.asyncio
async def test_stream_header_failure_releases_preclaimed_turn(monkeypatch):
    store = FakeStore()
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    request = agent_router.AgentChatRequest(
        sessionId="session-header-failure",
        symbol="BTC-USDT",
        query="fail before body starts",
        requestId="request-header-failure-0001",
    )
    response = await _stream_chat(request)

    async def receive():
        return {"type": "http.disconnect"}

    async def send(message):
        if message["type"] == "http.response.start":
            raise RuntimeError("header transport failed")

    scope = {
        "type": "http",
        "asgi": {"version": "3.0"},
        "http_version": "1.1",
        "method": "POST",
        "scheme": "http",
        "path": "/api/cognition/agent/chat/stream",
        "raw_path": b"/api/cognition/agent/chat/stream",
        "query_string": b"",
        "headers": [],
        "client": ("127.0.0.1", 1),
        "server": ("127.0.0.1", 80),
    }

    with pytest.raises(RuntimeError, match="header transport failed"):
        await response(scope, receive, send)

    assert store.turns[(request.session_id, request.request_id)] == "FAILED"
    assert store.messages == []


@pytest.mark.asyncio
async def test_unstarted_stream_cleanup_survives_caller_cancellation(monkeypatch):
    store = FakeStore()
    cleanup_started = asyncio.Event()
    allow_cleanup = asyncio.Event()
    original_fail = store.fail_turn

    async def blocked_fail(*args, **kwargs):
        cleanup_started.set()
        await allow_cleanup.wait()
        return await original_fail(*args, **kwargs)

    store.fail_turn = blocked_fail
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    request = agent_router.AgentChatRequest(
        sessionId="session-cancelled-header",
        symbol="BTC-USDT",
        query="cancel before body starts",
        requestId="request-cancelled-header-0001",
    )
    response = await _stream_chat(request)

    async def receive():
        return {"type": "http.disconnect"}

    async def send(message):
        if message["type"] == "http.response.start":
            raise RuntimeError("transport blocked")

    scope = {
        "type": "http",
        "asgi": {"version": "3.0"},
        "http_version": "1.1",
        "method": "POST",
        "scheme": "http",
        "path": "/api/cognition/agent/chat/stream",
        "raw_path": b"/api/cognition/agent/chat/stream",
        "query_string": b"",
        "headers": [],
        "client": ("127.0.0.1", 1),
        "server": ("127.0.0.1", 80),
    }
    call = asyncio.create_task(response(scope, receive, send))
    await cleanup_started.wait()
    call.cancel()
    await asyncio.sleep(0)
    call.cancel()
    allow_cleanup.set()

    with pytest.raises(asyncio.CancelledError):
        await call

    assert store.turns[(request.session_id, request.request_id)] == "FAILED"


@pytest.mark.asyncio
async def test_stream_disconnect_cancels_producer_even_when_queue_is_full(monkeypatch):
    store = FakeStore()
    producer_cancelled = asyncio.Event()

    class FloodingOrchestrator:
        async def run(self, **kwargs):
            try:
                for index in range(100):
                    await kwargs["on_event"]("step", {"stepIndex": index})
                await asyncio.Event().wait()
            finally:
                producer_cancelled.set()

    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FloodingOrchestrator())

    response = await _stream_chat(
        agent_router.AgentChatRequest(
            sessionId="session-full-queue",
            symbol="BTC-USDT",
            query="flood stream queue",
            requestId="request-full-queue-0001",
        )
    )
    iterator = response.body_iterator
    await iterator.__anext__()
    await iterator.__anext__()
    await asyncio.wait_for(iterator.aclose(), timeout=1.0)

    assert producer_cancelled.is_set()
    assert store.turns[("session-full-queue", "request-full-queue-0001")] == "FAILED"


@pytest.mark.asyncio
@pytest.mark.parametrize("forwarded_deadline", [False, True])
async def test_stream_deadline_cancels_turn_and_emits_ordered_failure(
    monkeypatch, forwarded_deadline
):
    store = FakeStore()
    cancelled = asyncio.Event()
    request = agent_router.AgentChatRequest(
        sessionId="session-stream-deadline",
        query="synthetic stalled turn",
        requestId="request-stream-deadline-0001",
    )
    key = (request.session_id, request.request_id)
    headers = {"X-Internal-Token": "synthetic-sidecar-token"}
    start = time.time_ns() // 1_000_000
    if forwarded_deadline:
        headers[DEADLINE_HEADER] = str(start + 400)

    class StalledOrchestrator:
        async def run(self, **kwargs):
            budget = current_budget()
            assert budget is not None
            assert store.messages[0]["role"] == "user"
            if forwarded_deadline:
                assert budget.epoch_ms == int(headers[DEADLINE_HEADER])
            else:
                assert start + 400 <= budget.epoch_ms <= time.time_ns() // 1_000_000 + 400
            try:
                if forwarded_deadline:
                    # 消费暂停在 accepted，直到写入因队列已满而等待并被取消。
                    for index in range(64):
                        await kwargs["on_event"]("step", {"stepIndex": index})
                await asyncio.Event().wait()
            finally:
                cancelled.set()

    monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", headers["X-Internal-Token"])
    monkeypatch.setenv("COGNITION_CHAT_TURN_TIMEOUT_MS", "2000" if forwarded_deadline else "400")
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: StalledOrchestrator())
    monkeypatch.setattr(agent_router, "_SSE_HEARTBEAT_SECONDS", 0.02)
    app = FastAPI()
    install_internal_auth_middleware(app)
    path = "/api/cognition/agent/chat/stream"

    @app.post(path)
    async def stream(req: agent_router.AgentChatRequest):
        return await _stream_chat(req)

    async def observe_stream(scope, receive, send):
        async def observe_send(message):
            body = message.get("body", b"")
            if forwarded_deadline and body.startswith(b"event: accepted\n"):
                await cancelled.wait()
            if body.startswith(b"event: failed\n"):
                assert store.turns[key] == "FAILED"
                assert store.messages == []
            await send(message)

        await app(scope, receive, observe_send)

    async with (
        asyncio.timeout(3),
        httpx.AsyncClient(
            transport=httpx.ASGITransport(observe_stream), base_url="http://sidecar"
        ) as c,
    ):
        response = await c.post(path, headers=headers, json=request.model_dump(by_alias=True))

    assert response.status_code == 200
    assert cancelled.is_set()
    assert store.responses == {}
    if not forwarded_deadline:
        assert ": heartbeat\n\n" in response.text
    envelopes = [
        json.loads(line[6:]) for line in response.text.splitlines() if line.startswith("data: ")
    ]
    assert [frame["sequence"] for frame in envelopes] == list(range(1, len(envelopes) + 1))
    steps = ["step"] * 32 if forwarded_deadline else []
    assert [frame["event"] for frame in envelopes] == [
        "accepted",
        *steps,
        "failed",
        "error",
        "done",
    ]
    terminal = {"code": 504, "reason": "cognition_deadline_exceeded"}
    assert [frame["payload"] for frame in envelopes[-3:]] == [
        terminal,
        terminal,
        {"reason": "cognition_deadline_exceeded"},
    ]


@pytest.mark.asyncio
@pytest.mark.parametrize("spec_version", ["2.0", "2.4"])
async def test_asgi_disconnect_cancels_running_turn_and_removes_partial_messages(
    monkeypatch, spec_version
):
    store = FakeStore()
    started = asyncio.Event()
    cancelled = asyncio.Event()

    class BlockingOrchestrator:
        async def run(self, **kwargs):
            started.set()
            try:
                await asyncio.Event().wait()
            finally:
                cancelled.set()

    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: BlockingOrchestrator())
    request = agent_router.AgentChatRequest(
        sessionId="session-asgi-disconnect",
        symbol="BTC-USDT",
        query="disconnect running turn",
        requestId="request-asgi-disconnect-0001",
    )
    response = await _stream_chat(request)
    sent = []

    async def receive():
        # 只有工作真正启动后才模拟断连，区别于响应头发送前的取消。
        await started.wait()
        return {"type": "http.disconnect"}

    async def send(message):
        sent.append(message)
        if spec_version == "2.4" and message["type"] == "http.response.body":
            await started.wait()
            raise OSError("client disconnected")

    scope = {
        "type": "http",
        "asgi": {"version": "3.0", "spec_version": spec_version},
        "http_version": "1.1",
        "method": "POST",
        "scheme": "http",
        "path": "/api/cognition/agent/chat/stream",
        "headers": [],
        "query_string": b"",
    }
    if spec_version == "2.4":
        from starlette.requests import ClientDisconnect

        with pytest.raises(ClientDisconnect):
            await asyncio.wait_for(response(scope, receive, send), timeout=2.0)
    else:
        await asyncio.wait_for(response(scope, receive, send), timeout=2.0)
    assert cancelled.is_set()
    assert store.turns[(request.session_id, request.request_id)] == "FAILED"
    assert store.messages == []
    assert store.responses == {}
    assert any(message["type"] == "http.response.start" for message in sent)
    assert not any(b"event: completed" in message.get("body", b"") for message in sent)


@pytest.mark.asyncio
async def test_stream_emits_versioned_ordered_single_terminal_sequence(monkeypatch):
    store = FakeStore()
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    response = await _stream_chat(
        agent_router.AgentChatRequest(
            sessionId="session-stream",
            symbol="BTC-USDT",
            query="现在可以买吗",
            requestId="request-0002",
        )
    )
    chunks = [chunk async for chunk in response.body_iterator]
    frames = [chunk.decode("utf-8") for chunk in chunks]
    events = [frame.split("\n", 1)[0].removeprefix("event: ") for frame in frames]
    envelopes = [json.loads(frame.split("data: ", 1)[1]) for frame in frames]

    assert events == ["accepted", "session", "step", "delta", "final", "completed", "done"]
    assert [envelope["sequence"] for envelope in envelopes] == [1, 2, 3, 4, 5, 6, 7]
    assert all(envelope["version"] == 1 for envelope in envelopes)
    assert events.count("done") == 1
    assert envelopes[3]["payload"] == {"text": "基于项目证据的回答"}
    assert "answer" not in envelopes[4]["payload"]
    assert envelopes[-1]["payload"] == {
        "sessionId": "session-stream",
        "correlationId": "corr-1",
    }


@pytest.mark.asyncio
async def test_heartbeat_stays_active_through_atomic_completion(monkeypatch):
    store = FakeStore()
    heartbeat_started = asyncio.Event()
    heartbeat_stopped = asyncio.Event()

    async def observe_heartbeat(store_arg, session_id, request_id, owner_token, stop, lease_lost):
        heartbeat_started.set()
        await stop.wait()
        heartbeat_stopped.set()

    original_complete = store.complete_turn

    async def complete_while_heartbeat_active(*args, **kwargs):
        await heartbeat_started.wait()
        assert not heartbeat_stopped.is_set()
        await original_complete(*args, **kwargs)

    store.complete_turn = complete_while_heartbeat_active
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())
    monkeypatch.setattr(agent_router, "_renew_lease_until_stopped", observe_heartbeat)

    await _chat(
        agent_router.AgentChatRequest(
            sessionId="session-heartbeat",
            symbol="BTC-USDT",
            query="keep lease through commit",
            requestId="request-heartbeat-0001",
        )
    )

    assert heartbeat_stopped.is_set()
    assert store.turns[("session-heartbeat", "request-heartbeat-0001")] == "COMPLETED"


@pytest.mark.asyncio
async def test_committed_turn_ignores_renewal_false_caused_by_completed_status(monkeypatch):
    store = FakeStore()
    completion_committed = asyncio.Event()

    original_complete = store.complete_turn

    async def complete_and_signal(*args, **kwargs):
        await original_complete(*args, **kwargs)
        completion_committed.set()

    async def renewal_observes_completed_status(
        store_arg, session_id, request_id, owner_token, stop, lease_lost
    ):
        await completion_committed.wait()
        assert store.turns[(session_id, request_id)] == "COMPLETED"
        lease_lost.set()

    store.complete_turn = complete_and_signal
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())
    monkeypatch.setattr(
        agent_router, "_renew_lease_until_stopped", renewal_observes_completed_status
    )

    response = await _chat(
        agent_router.AgentChatRequest(
            sessionId="session-commit-race",
            symbol="BTC-USDT",
            query="commit wins the heartbeat race",
            requestId="request-commit-race-0001",
        )
    )

    assert response.answer == "基于项目证据的回答"
    assert store.turns[("session-commit-race", "request-commit-race-0001")] == "COMPLETED"


@pytest.mark.asyncio
async def test_fenced_completion_failure_still_invalidates_turn(monkeypatch):
    store = FakeStore()

    async def reject_completion(*args, **kwargs):
        raise SessionInvalidatedError("chat_session_or_turn_invalid")

    store.complete_turn = reject_completion
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    with pytest.raises(HTTPException) as exc_info:
        await _chat(
            agent_router.AgentChatRequest(
                sessionId="session-fenced-completion",
                symbol="BTC-USDT",
                query="completion must remain fenced",
                requestId="request-fenced-completion-0001",
            )
        )

    assert exc_info.value.status_code == 409
    assert exc_info.value.detail == "chat_session_invalidated"
    assert store.turns[("session-fenced-completion", "request-fenced-completion-0001")] == "FAILED"


@pytest.mark.asyncio
async def test_stream_chunks_large_answer_before_persisting_terminal_response(monkeypatch):
    store = FakeStore()
    answer = "证据链完整。" * 12_000

    class LargeAnswerOrchestrator(FakeOrchestrator):
        async def run(self, **kwargs) -> AgentResponse:
            response = await super().run(**kwargs)
            return response.model_copy(update={"answer": answer})

    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: LargeAnswerOrchestrator())

    response = await _stream_chat(
        agent_router.AgentChatRequest(
            sessionId="session-large-answer",
            symbol="BTC-USDT",
            query="produce a large grounded answer",
            requestId="request-large-answer-0001",
        )
    )
    chunks = [chunk async for chunk in response.body_iterator]
    frames = [chunk.decode("utf-8") for chunk in chunks]
    events = [frame.split("\n", 1)[0].removeprefix("event: ") for frame in frames]
    envelopes = [json.loads(frame.split("data: ", 1)[1]) for frame in frames]

    assert all(len(chunk) <= 65_536 for chunk in chunks)
    delta_text = "".join(
        envelope["payload"]["text"]
        for event, envelope in zip(events, envelopes, strict=True)
        if event == "delta"
    )
    assert delta_text == answer
    assert events.count("delta") > 1
    final_payload = next(
        envelope["payload"]
        for event, envelope in zip(events, envelopes, strict=True)
        if event == "final"
    )
    assert "answer" not in final_payload
    assert (
        store.responses[("session-large-answer", "request-large-answer-0001")]["response"]["answer"]
        == answer
    )
    assert store.turns[("session-large-answer", "request-large-answer-0001")] == "COMPLETED"


@pytest.mark.asyncio
async def test_stream_chunks_json_escaped_answer_by_wire_bytes(monkeypatch):
    store = FakeStore()
    answer = '"\\\n' * 20_000

    class EscapedAnswerOrchestrator(FakeOrchestrator):
        async def run(self, **kwargs) -> AgentResponse:
            response = await super().run(**kwargs)
            return response.model_copy(update={"answer": answer})

    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: EscapedAnswerOrchestrator())

    response = await _stream_chat(
        agent_router.AgentChatRequest(
            sessionId="session-escaped-answer",
            symbol="BTC-USDT",
            query="produce escaped content",
            requestId="request-escaped-answer-0001",
        )
    )
    chunks = [chunk async for chunk in response.body_iterator]
    envelopes = [json.loads(chunk.decode().split("data: ", 1)[1]) for chunk in chunks]

    assert all(len(chunk) <= 65_536 for chunk in chunks)
    assert (
        "".join(
            envelope["payload"]["text"] for envelope in envelopes if envelope["event"] == "delta"
        )
        == answer
    )
    assert store.turns[("session-escaped-answer", "request-escaped-answer-0001")] == "COMPLETED"


@pytest.mark.asyncio
async def test_stream_bounds_oversized_terminal_metadata_before_completion(monkeypatch):
    store = FakeStore()

    class OversizedMetadataOrchestrator(FakeOrchestrator):
        async def run(self, **kwargs) -> AgentResponse:
            response = await super().run(**kwargs)
            return response.model_copy(update={"view_spec": {"data": "x" * 70_000}})

    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(
        agent_router, "get_agent_orchestrator", lambda: OversizedMetadataOrchestrator()
    )

    response = await _stream_chat(
        agent_router.AgentChatRequest(
            sessionId="session-large-metadata",
            symbol="BTC-USDT",
            query="produce oversized metadata",
            requestId="request-large-metadata-0001",
        )
    )
    frames = [chunk.decode("utf-8") async for chunk in response.body_iterator]
    events = [frame.split("\n", 1)[0].removeprefix("event: ") for frame in frames]

    assert "final" in events
    assert events[-2:] == ["completed", "done"]
    final_payload = next(
        envelope["payload"]
        for envelope in (json.loads(frame.split("data: ", 1)[1]) for frame in frames)
        if envelope["event"] == "final"
    )
    assert final_payload["truncated"] is True
    assert len(max(frames, key=len).encode("utf-8")) <= 65_536
    assert store.turns[("session-large-metadata", "request-large-metadata-0001")] == "COMPLETED"
    assert ("session-large-metadata", "request-large-metadata-0001") in store.responses


@pytest.mark.asyncio
async def test_stream_rejects_other_users_session_before_response_headers(monkeypatch):
    store = FakeStore()

    async def reject_existing_session(*args, **kwargs) -> bool:
        return False

    store.upsert_session = reject_existing_session
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    with pytest.raises(HTTPException) as exc_info:
        await _stream_chat(
            agent_router.AgentChatRequest(
                sessionId="another-users-session",
                symbol="BTC-USDT",
                query="读取别人的上下文",
                requestId="request-0003",
            ),
            user_id=999,
        )

    assert exc_info.value.status_code == 404
    assert exc_info.value.detail == "chat_session_not_found"
    assert store.messages == []


@pytest.mark.parametrize(
    "path,method",
    [
        ("/api/cognition/agent/sessions/short/messages", "get"),
        (f"/api/cognition/agent/sessions/{'x' * 65}", "delete"),
    ],
)
def test_session_routes_reject_ids_outside_chat_contract(path, method):
    app = FastAPI()
    app.include_router(agent_router.router)

    with TestClient(app) as client:
        response = getattr(client, method)(path)

    assert response.status_code == 422


@pytest.mark.asyncio
async def test_delete_session_maps_running_turn_conflict_to_409(monkeypatch):
    store = FakeStore()

    async def reject_delete(*args, **kwargs) -> bool:
        raise SessionTurnConflictError("chat_session_has_running_turn")

    store.delete_session = reject_delete
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)

    with pytest.raises(HTTPException) as exc_info:
        await agent_router.delete_session(
            _principal_request("agent.sessions", "request-delete-session"), "session-running"
        )

    assert exc_info.value.status_code == 409
    assert exc_info.value.detail == "chat_session_has_running_turn"


@pytest.mark.asyncio
async def test_stream_does_not_emit_final_or_success_done_after_session_invalidation(monkeypatch):
    store = FakeStore()

    async def reject_assistant_message(session_id, role, content, **kwargs):
        if role == "assistant":
            raise SessionInvalidatedError("chat_session_or_turn_invalid")
        await FakeStore.add_message(store, session_id, role, content, **kwargs)

    store.add_message = reject_assistant_message
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    response = await _stream_chat(
        agent_router.AgentChatRequest(
            sessionId="session-deleted-during-stream",
            symbol="BTC-USDT",
            query="现在可以买吗",
            requestId="request-0004",
        )
    )
    frames = [chunk.decode("utf-8") async for chunk in response.body_iterator]
    events = [frame.split("\n", 1)[0].removeprefix("event: ") for frame in frames]

    assert "final" not in events
    assert events[-3:] == ["failed", "error", "done"]
    done = json.loads(frames[-1].split("data: ", 1)[1])
    assert done["payload"] == {"reason": "invalidated"}


@pytest.mark.asyncio
async def test_chat_rejects_session_owned_by_another_user(monkeypatch):
    store = FakeStore()

    async def reject_existing_session(*args, **kwargs) -> bool:
        return False

    store.upsert_session = reject_existing_session
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    with pytest.raises(HTTPException) as exc_info:
        await _chat(
            agent_router.AgentChatRequest(
                sessionId="another-users-session",
                symbol="BTC-USDT",
                query="读取别人的上下文",
                requestId="request-owner-0001",
            ),
            user_id=999,
        )

    assert exc_info.value.status_code == 404
    assert store.messages == []
