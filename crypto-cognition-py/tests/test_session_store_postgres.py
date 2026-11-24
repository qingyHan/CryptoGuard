"""PostgreSQL turn 租约并发与 fencing 测试。

设置 TEST_POSTGRES_DSN 后执行；CI 提供隔离的 PostgreSQL 服务，
本地单元测试未配置 PostgreSQL 时会显式跳过。
"""

from __future__ import annotations

import asyncio
import json
import os
import uuid

import asyncpg
import pytest
import pytest_asyncio

from crypto_cognition_sidecar.agent.session_store import (
    ChatOwner,
    ChatSessionStore,
    RequestIdConflictError,
    SessionInvalidatedError,
    SessionTurnConflictError,
)

pytestmark = pytest.mark.integration
_DSN = os.getenv("TEST_POSTGRES_DSN")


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
    await ChatSessionStore._init_tables(pool)
    await ChatSessionStore._init_indexes(pool)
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
@pytest.mark.parametrize("wrapped", [False, True])
async def test_double_encoded_history_migration_is_lossless_and_idempotent(store, wrapped):
    session_id = await _session(store)
    response = {
        "schemaVersion": 1,
        "response": {
            "answer": "原始证据",
            "isTemplateFallback": True,
            "fallbackReason": "llm_unavailable",
        },
    }
    claim = await store.begin_turn(session_id, "legacy-json", "b" * 64, ChatOwner(8, 42))
    await store.complete_turn(
        session_id, "legacy-json", claim.owner_token, response, "原始证据", owner=ChatOwner(8, 42)
    )
    encoded = json.dumps(response)
    if wrapped:
        encoded = {"schemaVersion": 1, "response": encoded}
    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET response=$2::jsonb WHERE session_id=$1", session_id, encoded
        )
        await conn.execute(
            "UPDATE cog_chat_message SET steps=$2::jsonb, view_spec=$3::jsonb WHERE session_id=$1",
            session_id,
            json.dumps([{"stepIndex": 1}]),
            json.dumps({"type": "KLINE"}),
        )
    for _ in range(2):
        await store._init_tables(store._pool)
        replay = await store.begin_turn(session_id, "legacy-json", "b" * 64, ChatOwner(8, 42))
        assert replay.status == "COMPLETED"
        assert replay.response == response
        messages = await store.get_messages(session_id, ChatOwner(8, 42))
        assert messages[0]["is_template_fallback"] is True
        assert messages[0]["steps"] == [{"stepIndex": 1}]
        assert messages[0]["view_spec"] == {"type": "KLINE"}


@pytest.mark.asyncio
async def test_invalid_legacy_json_rolls_back_normalization(store):
    session_id = await _session(store)
    response = {"schemaVersion": 1, "response": {"answer": "保留原始证据"}}
    claim = await store.begin_turn(session_id, "invalid-json", "c" * 64, ChatOwner(8, 42))
    await store.complete_turn(
        session_id,
        "invalid-json",
        claim.owner_token,
        response,
        "保留原始证据",
        owner=ChatOwner(8, 42),
    )
    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET response=$2::jsonb WHERE session_id=$1",
            session_id,
            json.dumps(response),
        )
        await conn.execute(
            "UPDATE cog_chat_message SET steps=$2::jsonb WHERE session_id=$1",
            session_id,
            "invalid-json",
        )
    with pytest.raises(asyncpg.InvalidTextRepresentationError):
        await store._init_tables(store._pool)
    async with store._pool.acquire() as conn:
        assert await conn.fetchval(
            "SELECT response FROM cog_chat_turn WHERE session_id=$1",
            session_id,
        ) == json.dumps(response)
        assert (
            await conn.fetchval(
                "SELECT steps FROM cog_chat_message WHERE session_id=$1",
                session_id,
            )
            == "invalid-json"
        )


@pytest.mark.asyncio
async def test_parallel_startup_serializes_schema_and_index_migration():
    if not _DSN:
        pytest.skip("TEST_POSTGRES_DSN is not configured")
    pools = [
        await asyncpg.create_pool(_DSN, min_size=1, max_size=2, command_timeout=30)
        for _ in range(2)
    ]
    try:
        await asyncio.gather(*[ChatSessionStore._init_tables(pool) for pool in pools])
        await asyncio.gather(*[ChatSessionStore._init_indexes(pool) for pool in pools])
        async with pools[0].acquire() as conn:
            assert await conn.fetchval("SELECT to_regclass('cog_chat_turn')") is not None
            invalid = await conn.fetchval(
                """
                SELECT count(*)
                FROM pg_index
                WHERE indexrelid IN (
                    to_regclass('idx_cog_chat_session_owner'),
                    to_regclass('idx_cog_chat_message_session'),
                    to_regclass('idx_cog_chat_message_session_request'),
                    to_regclass('idx_cog_chat_turn_lease')
                ) AND NOT indisvalid
                """
            )
            assert invalid == 0
    finally:
        await asyncio.gather(*[pool.close() for pool in pools])


@pytest.mark.asyncio
async def test_invalid_index_is_rebuilt_during_startup():
    if not _DSN:
        pytest.skip("TEST_POSTGRES_DSN is not configured")
    pool = await asyncpg.create_pool(_DSN, min_size=1, max_size=2, command_timeout=30)
    try:
        await ChatSessionStore._init_tables(pool)
        async with pool.acquire() as conn:
            await conn.execute("DROP INDEX IF EXISTS idx_cog_chat_turn_lease")
            await conn.execute(
                "CREATE INDEX idx_cog_chat_turn_lease "
                "ON cog_chat_turn(session_id, status, lease_expires_at)"
            )
            await conn.execute(
                "UPDATE pg_index SET indisvalid = false "
                "WHERE indexrelid = 'idx_cog_chat_turn_lease'::regclass"
            )
        await ChatSessionStore._init_indexes(pool)
        async with pool.acquire() as conn:
            valid = await conn.fetchval(
                "SELECT indisvalid FROM pg_index "
                "WHERE indexrelid = 'idx_cog_chat_turn_lease'::regclass"
            )
            assert valid is True
    finally:
        await pool.close()


@pytest.mark.asyncio
async def test_legacy_migration_only_clears_sessions_without_a_trusted_owner():
    if not _DSN:
        pytest.skip("TEST_POSTGRES_DSN is not configured")
    pool = await asyncpg.create_pool(_DSN, min_size=1, max_size=2, command_timeout=30)
    suffix = uuid.uuid4().hex[:12]
    session_id = f"legacy-{suffix}"
    message_id = f"message-{suffix}"
    unscoped_session_id = f"unscoped-{suffix}"
    try:
        async with pool.acquire() as conn, conn.transaction():
            for table in (
                "cog_chat_step_orphan_archive",
                "cog_chat_step",
                "cog_chat_message",
                "cog_chat_turn",
                "cog_chat_session",
            ):
                await conn.execute(f"DROP TABLE IF EXISTS {table}")
            await conn.execute(
                """
                CREATE TABLE cog_chat_session (
                    session_id VARCHAR(64) PRIMARY KEY,
                    tenant_id BIGINT,
                    user_id BIGINT,
                    symbol VARCHAR(32) NOT NULL,
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """
            )
            await conn.execute(
                """
                CREATE TABLE cog_chat_message (
                    message_id VARCHAR(64) PRIMARY KEY,
                    session_id VARCHAR(64) NOT NULL,
                    sender VARCHAR(32) NOT NULL,
                    content TEXT NOT NULL,
                    view_spec TEXT,
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """
            )
            await conn.execute(
                """
                CREATE TABLE cog_chat_step (
                    session_id VARCHAR(64) NOT NULL,
                    message_id VARCHAR(64) NOT NULL,
                    step_number INT NOT NULL,
                    thought TEXT,
                    action VARCHAR(128),
                    action_input TEXT,
                    observation TEXT,
                    duration_ms BIGINT,
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (message_id, step_number)
                )
                """
            )
            await conn.execute(
                "INSERT INTO cog_chat_session(session_id, tenant_id, user_id, symbol) "
                "VALUES ($1, 8, 42, 'BTC-USDT'), ($2, NULL, 42, 'BTC-USDT')",
                session_id,
                unscoped_session_id,
            )
            await conn.execute(
                "INSERT INTO cog_chat_message(message_id, session_id, sender, content) "
                "VALUES ($1, $2, 'agent', 'legacy answer')",
                message_id,
                session_id,
            )
            await conn.execute(
                "INSERT INTO cog_chat_step(session_id, message_id, step_number, thought, "
                "action, action_input, observation, duration_ms) "
                "VALUES ($1, $2, 1, 'inspect', 'query_kline', '{\"limit\": 1}', "
                "'one row', 12)",
                session_id,
                message_id,
            )
            await conn.execute(
                "INSERT INTO cog_chat_message(message_id, session_id, sender, content) "
                "VALUES ('unscoped-message', $1, 'agent', 'old answer')",
                unscoped_session_id,
            )
            await conn.execute(
                "INSERT INTO cog_chat_step(session_id, message_id, step_number) "
                "VALUES ($1, 'unscoped-message', 1)",
                unscoped_session_id,
            )
            await conn.execute(
                """
                CREATE TABLE cog_chat_turn (
                    session_id VARCHAR(64) NOT NULL, request_id VARCHAR(64) NOT NULL,
                    status VARCHAR(16) NOT NULL, response JSONB,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    PRIMARY KEY (session_id, request_id)
                )
                """
            )
            await conn.execute(
                "INSERT INTO cog_chat_turn(session_id, request_id, status) VALUES ($1, 'old-request', 'FAILED')",
                unscoped_session_id,
            )

        await ChatSessionStore._init_tables(pool)
        await ChatSessionStore._init_indexes(pool)

        # 重启时再次迁移不能重复追加 steps，也不能删除兼容审计用的旧表。
        await ChatSessionStore._init_tables(pool)
        await ChatSessionStore._init_indexes(pool)

        async with pool.acquire() as conn:
            for table in ("cog_chat_session", "cog_chat_message", "cog_chat_step", "cog_chat_turn"):
                assert (
                    await conn.fetchval(
                        f"SELECT count(*) FROM {table} WHERE session_id = $1", unscoped_session_id
                    )
                    == 0
                )
            with pytest.raises(asyncpg.NotNullViolationError):
                await conn.execute(
                    "INSERT INTO cog_chat_session(session_id, user_id, symbol) VALUES ($1, 42, 'BTC-USDT')",
                    unscoped_session_id,
                )
            row = await conn.fetchrow(
                "SELECT role, content, steps FROM cog_chat_message WHERE message_id = $1",
                message_id,
            )
            assert row["role"] == "assistant"
            assert row["content"] == "legacy answer"
            assert len(row["steps"]) == 1
            assert row["steps"][0]["stepIndex"] == 1
            assert row["steps"][0]["actionName"] == "query_kline"
            assert row["steps"][0]["actionInput"] == {"limit": 1}
            assert await conn.fetchval("SELECT to_regclass('cog_chat_step')") is not None
            legacy = await conn.fetchrow(
                "SELECT action_input, observation, duration_ms FROM cog_chat_step WHERE message_id = $1",
                message_id,
            )
            assert legacy["action_input"] == '{"limit": 1}'
            assert legacy["observation"] == "one row"
            assert legacy["duration_ms"] == 12
    finally:
        async with pool.acquire() as conn:
            for table in (
                "cog_chat_step_orphan_archive",
                "cog_chat_step",
                "cog_chat_message",
                "cog_chat_turn",
                "cog_chat_session",
            ):
                await conn.execute(f"DROP TABLE IF EXISTS {table}")
        await pool.close()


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
async def test_expired_legacy_turn_without_fingerprint_can_be_reclaimed(store):
    session_id = await _session(store)
    request_id = "request-legacy-reclaim"
    async with store._pool.acquire() as conn:
        await conn.execute(
            """
            INSERT INTO cog_chat_turn (
                session_id, request_id, status, request_fingerprint,
                owner_token, lease_acquired_at, lease_renewed_at, lease_expires_at
            ) VALUES (
                $1, $2, 'RUNNING', NULL,
                $3::uuid, clock_timestamp(), clock_timestamp(),
                clock_timestamp() - INTERVAL '1 second'
            )
            """,
            session_id,
            request_id,
            str(uuid.uuid4()),
        )

    claim = await store.begin_turn(session_id, request_id, "c" * 64, ChatOwner(8, 42))

    assert claim.status == "CLAIMED"
    assert claim.owner_token
    async with store._pool.acquire() as conn:
        fingerprint = await conn.fetchval(
            "SELECT request_fingerprint FROM cog_chat_turn "
            "WHERE session_id = $1 AND request_id = $2",
            session_id,
            request_id,
        )
    assert fingerprint == "c" * 64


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
