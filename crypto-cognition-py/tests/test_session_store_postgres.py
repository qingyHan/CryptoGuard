"""PostgreSQL turn 租约并发与 fencing 测试。

设置 TEST_POSTGRES_DSN 后执行；CI 提供隔离的 PostgreSQL 服务，
本地单元测试未配置 PostgreSQL 时会显式跳过。
"""

from __future__ import annotations

import asyncio
import os
import uuid
from pathlib import Path
from types import SimpleNamespace

import asyncpg
import pytest
import pytest_asyncio
from langgraph.checkpoint.base import empty_checkpoint

from crypto_cognition_sidecar.agent import checkpoint
from crypto_cognition_sidecar.agent.session_store import (
    ChatOwner,
    ChatSessionStore,
    RequestIdConflictError,
    SessionInvalidatedError,
    SessionTurnConflictError,
)

pytestmark = pytest.mark.integration
_DSN = os.getenv("TEST_POSTGRES_DSN")
_INIT_DIR = Path(__file__).resolve().parents[2] / "docker/postgres/init"


@pytest_asyncio.fixture(autouse=True)
async def require_test_database():
    # 所有用例（包括独立 DDL 测试）必须先确认隔离数据库，不能只保护 store fixture。
    if not _DSN:
        pytest.skip("TEST_POSTGRES_DSN is not configured")
    conn = await asyncpg.connect(_DSN, command_timeout=30)
    try:
        database = await conn.fetchval("SELECT current_database()")
        if not database or "test" not in database.lower():
            pytest.fail("TEST_POSTGRES_DSN must name a dedicated test database")
        for relation, filename in (
            ("cog_chat_session", "chat-session-schema.sql"),
            ("ai_checkpoint.checkpoints", "checkpoint-schema.sql"),
        ):
            if await conn.fetchval("SELECT to_regclass($1::text)", relation) is None:
                sql = await asyncio.to_thread((_INIT_DIR / filename).read_text, encoding="utf-8")
                await conn.execute(sql)
    finally:
        await conn.close()


@pytest_asyncio.fixture
async def store():
    pool = await asyncpg.create_pool(
        _DSN,
        min_size=2,
        max_size=8,
        command_timeout=30,
        init=ChatSessionStore._configure_connection,
    )
    await ChatSessionStore._check_schema(pool)
    value = ChatSessionStore()
    value._test_prefix = f"lease-{uuid.uuid4().hex[:12]}"
    value._pool = pool
    try:
        yield value
    finally:
        async with pool.acquire() as conn, conn.transaction():
            for table in ("cog_chat_message", "cog_chat_turn", "cog_chat_session"):
                await conn.execute(
                    f"DELETE FROM {table} WHERE session_id LIKE $1",
                    f"{value._test_prefix}%",
                )
        await value.close()


async def _session(store: ChatSessionStore, user_id: int = 42) -> str:
    session_id = f"{store._test_prefix}-{uuid.uuid4().hex[:24]}"
    assert len(session_id) <= 64
    assert await store.upsert_session(session_id, "BTC-USDT", ChatOwner(8, user_id), "lease test")
    return session_id


@pytest.mark.asyncio
async def test_checkpoint_uses_bootstrapped_tables_without_running_setup(store, monkeypatch):
    monkeypatch.setattr(
        checkpoint, "get_settings", lambda: SimpleNamespace(postgres=SimpleNamespace(dsn=_DSN))
    )
    session_id = await _session(store)
    config = {"configurable": {"thread_id": session_id, "checkpoint_ns": ""}}

    async def verify_lease(_conn):
        return True

    manager = checkpoint.AgentCheckpointManager()
    try:
        await manager.initialize()
        assert manager.available
        async with manager.saver(verify_lease) as saver:
            saved = await saver.aput(config, empty_checkpoint(), {}, {})
            await saver.aput_writes(saved, [("signal", 42)], "task-1", "steps.0")
            restored = await saver.aget_tuple(saved)
            assert restored is not None
            assert restored.pending_writes == [("task-1", "signal", 42)]
            await saver.adelete_thread(session_id)
    finally:
        await manager.close()


@pytest.mark.asyncio
@pytest.mark.parametrize("spec_version", ["2.0", "2.4"])
async def test_asgi_disconnect_releases_real_turn_and_allows_next_request(
    store, monkeypatch, spec_version
):
    from starlette.requests import ClientDisconnect, Request

    from crypto_cognition_sidecar.api.routes import agent as route

    session_id = await _session(store)
    started = asyncio.Event()
    cancelled = asyncio.Event()

    class BlockingOrchestrator:
        async def run(self, **kwargs):
            started.set()
            try:
                await asyncio.Event().wait()
            finally:
                cancelled.set()

    monkeypatch.setattr(route, "get_session_store", lambda: store)
    monkeypatch.setattr(route, "get_agent_orchestrator", lambda: BlockingOrchestrator())
    request = route.AgentChatRequest(
        sessionId=session_id,
        symbol="BTC-USDT",
        query="取消回收验收",
        requestId="request-disconnect-test",
    )
    http_request = Request({"type": "http"})
    http_request.state.principal_context = {
        "principalType": "USER",
        "scope": "agent.chat",
        "requestId": request.request_id,
        "tenantId": 8,
        "userId": 42,
    }
    response = await route.stream_chat(request, http_request)

    async def receive():
        await started.wait()
        return {"type": "http.disconnect"}

    async def send(message):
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
        with pytest.raises(ClientDisconnect):
            await asyncio.wait_for(response(scope, receive, send), timeout=5)
    else:
        await asyncio.wait_for(response(scope, receive, send), timeout=5)

    assert cancelled.is_set()
    assert await store.get_messages(session_id, ChatOwner(8, 42)) == []
    async with store._pool.acquire() as conn:
        assert (
            await conn.fetchval(
                "SELECT status FROM cog_chat_turn WHERE session_id=$1 AND request_id=$2",
                session_id,
                request.request_id,
            )
            == "FAILED"
        )
    # 新请求能立即获租约，不必等待旧RUNNING轮次过期。
    next_claim = await store.begin_turn(
        session_id, "request-after-disconnect", "a" * 64, ChatOwner(8, 42)
    )
    assert next_claim.status == "CLAIMED"
    await store.fail_turn(session_id, "request-after-disconnect", next_claim.owner_token)


@pytest.mark.asyncio
async def test_completed_turn_and_session_are_scoped_by_user_and_tenant(store):
    session_id = await _session(store)
    claim = await store.begin_turn(session_id, "request-fallback", "a" * 64, ChatOwner(8, 42))
    await store.add_message(
        session_id,
        "user",
        "只读问题",
        request_id="request-fallback",
        owner_token=claim.owner_token,
        owner=ChatOwner(8, 42),
    )
    await store.complete_turn(
        session_id,
        "request-fallback",
        claim.owner_token,
        {
            "schemaVersion": 1,
            "response": {
                "isTemplateFallback": True,
                "fallbackReason": "llm_unavailable",
            },
        },
        "证据摘要",
        steps=[{"stepIndex": 1}],
        view_spec={"type": "KLINE"},
        owner=ChatOwner(8, 42),
    )
    messages = await store.get_messages(session_id, ChatOwner(8, 42))
    user = next(item for item in messages if item["role"] == "user")
    assistant = next(item for item in messages if item["role"] == "assistant")
    assert user["is_template_fallback"] is None
    assert user["fallback_reason"] is None
    assert assistant["is_template_fallback"] is True
    assert assistant["fallback_reason"] == "llm_unavailable"
    assert assistant["steps"] == [{"stepIndex": 1}]
    assert assistant["view_spec"] == {"type": "KLINE"}
    assert await store.get_messages(session_id, ChatOwner(8, 43)) == []
    other_tenant = ChatOwner(9, 42)
    assert all(row["session_id"] != session_id for row in await store.list_sessions(other_tenant))
    assert await store.get_messages(session_id, other_tenant) == []
    assert await store.get_history(session_id, other_tenant) == []
    assert not await store.upsert_session(session_id, "BTC-USDT", other_tenant)
    with pytest.raises(PermissionError):
        await store.begin_turn(session_id, "request-fallback", "a" * 64, other_tenant)
    assert not await store.delete_session(session_id, other_tenant)
    assert any(
        row["session_id"] == session_id for row in await store.list_sessions(ChatOwner(8, 42))
    )
    # 同时占用多个池连接，保证新旧连接均遵循同一编解码契约。
    async with store._pool.acquire() as first, store._pool.acquire() as second:
        for conn in (first, second):
            assert await conn.fetchval("SELECT $1::jsonb", {"native": True}) == {"native": True}
            assert (
                await conn.fetchval(
                    "SELECT jsonb_typeof(response) FROM cog_chat_turn WHERE session_id=$1",
                    session_id,
                )
                == "object"
            )
            row = await conn.fetchrow(
                "SELECT jsonb_typeof(steps) AS steps, jsonb_typeof(view_spec) AS view "
                "FROM cog_chat_message WHERE session_id=$1 AND role='assistant'",
                session_id,
            )
            assert dict(row) == {"steps": "array", "view": "object"}


@pytest.mark.asyncio
async def test_fresh_schema_rejects_unowned_sessions_and_incomplete_replays(store):
    async with store._pool.acquire() as conn:
        with pytest.raises(asyncpg.CheckViolationError):
            await conn.execute(
                "INSERT INTO cog_chat_session (session_id, tenant_id, user_id) VALUES ($1, 0, 42)",
                store._test_prefix,
            )
        with pytest.raises(asyncpg.CheckViolationError):
            await conn.execute(
                """
                INSERT INTO cog_chat_turn (session_id, request_id, status, request_fingerprint)
                VALUES ($1, 'invalid-replay', 'COMPLETED', $2)
                """,
                store._test_prefix,
                "a" * 64,
            )


@pytest.mark.asyncio
async def test_same_request_concurrent_claim_has_exactly_one_owner(store):
    session_id = await _session(store)
    claims = await asyncio.gather(
        *[
            store.begin_turn(session_id, "request-concurrent", "a" * 64, ChatOwner(8, 42))
            for _ in range(2)
        ]
    )

    assert [claim.status for claim in claims].count("CLAIMED") == 1
    assert [claim.status for claim in claims].count("IN_PROGRESS") == 1
    assert len({claim.owner_token for claim in claims if claim.owner_token}) == 1


@pytest.mark.asyncio
async def test_different_requests_in_one_session_serialize(store):
    session_id = await _session(store)
    claims = await asyncio.gather(
        store.begin_turn(session_id, "request-a", "a" * 64, ChatOwner(8, 42)),
        store.begin_turn(session_id, "request-b", "b" * 64, ChatOwner(8, 42)),
    )

    assert [claim.status for claim in claims].count("CLAIMED") == 1
    assert [claim.status for claim in claims].count("SESSION_BUSY") == 1


@pytest.mark.asyncio
async def test_expired_attempt_is_reclaimed_and_partial_messages_are_removed(store):
    session_id = await _session(store)
    first = await store.begin_turn(session_id, "request-reclaim", "a" * 64, ChatOwner(8, 42))
    assert first.owner_token
    await store.add_message(
        session_id,
        "user",
        "partial",
        request_id="request-reclaim",
        owner_token=first.owner_token,
        owner=ChatOwner(8, 42),
    )
    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET lease_expires_at = clock_timestamp() - INTERVAL '1 second' "
            "WHERE session_id = $1 AND request_id = $2",
            session_id,
            "request-reclaim",
        )

    second = await store.begin_turn(session_id, "request-reclaim", "a" * 64, ChatOwner(8, 42))

    assert second.status == "CLAIMED"
    assert second.owner_token and second.owner_token != first.owner_token
    async with store._pool.acquire() as conn:
        count = await conn.fetchval(
            "SELECT count(*) FROM cog_chat_message WHERE session_id = $1",
            session_id,
        )
    assert count == 0


@pytest.mark.asyncio
async def test_takeover_fences_old_owner_for_every_mutation(store):
    session_id = await _session(store)
    first = await store.begin_turn(session_id, "request-fence", "a" * 64, ChatOwner(8, 42))
    assert first.owner_token
    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET lease_expires_at = clock_timestamp() - INTERVAL '1 second' "
            "WHERE session_id = $1 AND request_id = $2",
            session_id,
            "request-fence",
        )
    second = await store.begin_turn(session_id, "request-fence", "a" * 64, ChatOwner(8, 42))
    assert second.owner_token

    assert not await store.renew_turn(session_id, "request-fence", first.owner_token)
    with pytest.raises(SessionInvalidatedError):
        await store.add_message(
            session_id,
            "user",
            "stale",
            request_id="request-fence",
            owner_token=first.owner_token,
            owner=ChatOwner(8, 42),
        )
    with pytest.raises(SessionInvalidatedError):
        await store.complete_turn(
            session_id,
            "request-fence",
            first.owner_token,
            {"answer": "stale"},
            "stale",
            owner=ChatOwner(8, 42),
        )
    assert not await store.fail_turn(session_id, "request-fence", first.owner_token)
    assert await store.renew_turn(session_id, "request-fence", second.owner_token)


@pytest.mark.asyncio
async def test_completion_replay_is_atomic_and_does_not_duplicate_messages(store):
    session_id = await _session(store)
    claim = await store.begin_turn(session_id, "request-complete", "a" * 64, ChatOwner(8, 42))
    assert claim.owner_token
    await store.add_message(
        session_id,
        "user",
        "question",
        request_id="request-complete",
        owner_token=claim.owner_token,
        owner=ChatOwner(8, 42),
    )
    response = {
        "schemaVersion": 1,
        "response": {"sessionId": session_id, "answer": "saved", "steps": []},
    }
    await store.complete_turn(
        session_id,
        "request-complete",
        claim.owner_token,
        response,
        "saved",
        owner=ChatOwner(8, 42),
    )

    replay = await store.begin_turn(session_id, "request-complete", "a" * 64, ChatOwner(8, 42))
    messages = await store.get_messages(session_id, ChatOwner(8, 42))

    assert replay.status == "COMPLETED"
    assert replay.response == response
    assert [message["role"] for message in messages] == ["user", "assistant"]


@pytest.mark.asyncio
async def test_request_fingerprint_conflict_is_permanent(store):
    session_id = await _session(store)
    await store.begin_turn(session_id, "request-conflict", "a" * 64, ChatOwner(8, 42))

    with pytest.raises(RequestIdConflictError):
        await store.begin_turn(session_id, "request-conflict", "b" * 64, ChatOwner(8, 42))


@pytest.mark.asyncio
async def test_expired_turn_does_not_block_session_delete(store):
    session_id = await _session(store)
    claim = await store.begin_turn(session_id, "request-delete", "a" * 64, ChatOwner(8, 42))
    with pytest.raises(SessionTurnConflictError):
        await store.delete_session(session_id, ChatOwner(8, 42))

    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET lease_expires_at = clock_timestamp() - INTERVAL '1 second' "
            "WHERE session_id = $1",
            session_id,
        )
    assert claim.owner_token
    assert await store.delete_session(session_id, ChatOwner(8, 42))
