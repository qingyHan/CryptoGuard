"""PostgreSQL turn 租约并发与 fencing 测试。

设置 TEST_POSTGRES_DSN 后执行；CI 提供隔离的 PostgreSQL 服务，
本地单元测试未配置 PostgreSQL 时会显式跳过。
"""

from __future__ import annotations

import asyncio
import os
import uuid

import asyncpg
import pytest
import pytest_asyncio

from crypto_cognition_sidecar.agent.session_store import (
    ChatSessionStore,
    RequestIdConflictError,
    SessionInvalidatedError,
    SessionTurnConflictError,
)

pytestmark = pytest.mark.integration
_DSN = os.getenv("TEST_POSTGRES_DSN")


@pytest_asyncio.fixture
async def store():
    if not _DSN:
        pytest.skip("TEST_POSTGRES_DSN is not configured")
    pool = await asyncpg.create_pool(_DSN, min_size=2, max_size=8, command_timeout=30)
    async with pool.acquire() as conn:
        database = await conn.fetchval("SELECT current_database()")
    if not database or "test" not in database.lower():
        await pool.close()
        pytest.fail("TEST_POSTGRES_DSN must name a dedicated test database")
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
    assert await store.upsert_session(session_id, "BTC-USDT", user_id, "lease test")
    return session_id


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
                    to_regclass('idx_cog_chat_session_user'),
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
async def test_legacy_message_and_step_schema_migrates_without_data_loss():
    if not _DSN:
        pytest.skip("TEST_POSTGRES_DSN is not configured")
    pool = await asyncpg.create_pool(_DSN, min_size=1, max_size=2, command_timeout=30)
    suffix = uuid.uuid4().hex[:12]
    session_id = f"legacy-{suffix}"
    message_id = f"message-{suffix}"
    try:
        async with pool.acquire() as conn, conn.transaction():
            for table in ("cog_chat_step", "cog_chat_message", "cog_chat_turn", "cog_chat_session"):
                await conn.execute(f"DROP TABLE IF EXISTS {table}")
            await conn.execute(
                """
                CREATE TABLE cog_chat_session (
                    session_id VARCHAR(64) PRIMARY KEY,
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
                "INSERT INTO cog_chat_session(session_id, symbol) VALUES ($1, 'BTC-USDT')",
                session_id,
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

        await ChatSessionStore._init_tables(pool)
        await ChatSessionStore._init_indexes(pool)

        async with pool.acquire() as conn:
            row = await conn.fetchrow(
                "SELECT role, content, steps FROM cog_chat_message WHERE message_id = $1",
                message_id,
            )
            assert row["role"] == "assistant"
            assert row["content"] == "legacy answer"
            assert row["steps"][0]["stepIndex"] == 1
            assert row["steps"][0]["actionName"] == "query_kline"
            assert row["steps"][0]["actionInput"] == {"limit": 1}
            assert await conn.fetchval("SELECT to_regclass('cog_chat_step')") is None
    finally:
        async with pool.acquire() as conn:
            for table in ("cog_chat_message", "cog_chat_turn", "cog_chat_session"):
                await conn.execute(f"DROP TABLE IF EXISTS {table}")
        await pool.close()


@pytest.mark.asyncio
async def test_same_request_concurrent_claim_has_exactly_one_owner(store):
    session_id = await _session(store)
    claims = await asyncio.gather(
        *[store.begin_turn(session_id, "request-concurrent", "a" * 64, 42) for _ in range(2)]
    )

    assert [claim.status for claim in claims].count("CLAIMED") == 1
    assert [claim.status for claim in claims].count("IN_PROGRESS") == 1
    assert len({claim.owner_token for claim in claims if claim.owner_token}) == 1


@pytest.mark.asyncio
async def test_different_requests_in_one_session_serialize(store):
    session_id = await _session(store)
    claims = await asyncio.gather(
        store.begin_turn(session_id, "request-a", "a" * 64, 42),
        store.begin_turn(session_id, "request-b", "b" * 64, 42),
    )

    assert [claim.status for claim in claims].count("CLAIMED") == 1
    assert [claim.status for claim in claims].count("SESSION_BUSY") == 1


@pytest.mark.asyncio
async def test_expired_attempt_is_reclaimed_and_partial_messages_are_removed(store):
    session_id = await _session(store)
    first = await store.begin_turn(session_id, "request-reclaim", "a" * 64, 42)
    assert first.owner_token
    await store.add_message(
        session_id,
        "user",
        "partial",
        request_id="request-reclaim",
        owner_token=first.owner_token,
        user_id=42,
    )
    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET lease_expires_at = clock_timestamp() - INTERVAL '1 second' "
            "WHERE session_id = $1 AND request_id = $2",
            session_id,
            "request-reclaim",
        )

    second = await store.begin_turn(session_id, "request-reclaim", "a" * 64, 42)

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
    first = await store.begin_turn(session_id, "request-fence", "a" * 64, 42)
    assert first.owner_token
    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET lease_expires_at = clock_timestamp() - INTERVAL '1 second' "
            "WHERE session_id = $1 AND request_id = $2",
            session_id,
            "request-fence",
        )
    second = await store.begin_turn(session_id, "request-fence", "a" * 64, 42)
    assert second.owner_token

    assert not await store.renew_turn(session_id, "request-fence", first.owner_token)
    with pytest.raises(SessionInvalidatedError):
        await store.add_message(
            session_id,
            "user",
            "stale",
            request_id="request-fence",
            owner_token=first.owner_token,
            user_id=42,
        )
    with pytest.raises(SessionInvalidatedError):
        await store.complete_turn(
            session_id,
            "request-fence",
            first.owner_token,
            {"answer": "stale"},
            "stale",
            user_id=42,
        )
    assert not await store.fail_turn(session_id, "request-fence", first.owner_token)
    assert await store.renew_turn(session_id, "request-fence", second.owner_token)


@pytest.mark.asyncio
async def test_completion_replay_is_atomic_and_does_not_duplicate_messages(store):
    session_id = await _session(store)
    claim = await store.begin_turn(session_id, "request-complete", "a" * 64, 42)
    assert claim.owner_token
    await store.add_message(
        session_id,
        "user",
        "question",
        request_id="request-complete",
        owner_token=claim.owner_token,
        user_id=42,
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
        user_id=42,
    )

    replay = await store.begin_turn(session_id, "request-complete", "a" * 64, 42)
    messages = await store.get_messages(session_id, 42)

    assert replay.status == "COMPLETED"
    assert replay.response == response
    assert [message["role"] for message in messages] == ["user", "assistant"]


@pytest.mark.asyncio
async def test_request_fingerprint_conflict_is_permanent(store):
    session_id = await _session(store)
    await store.begin_turn(session_id, "request-conflict", "a" * 64, 42)

    with pytest.raises(RequestIdConflictError):
        await store.begin_turn(session_id, "request-conflict", "b" * 64, 42)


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

    claim = await store.begin_turn(session_id, request_id, "c" * 64, 42)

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
    claim = await store.begin_turn(session_id, "request-delete", "a" * 64, 42)
    with pytest.raises(SessionTurnConflictError):
        await store.delete_session(session_id, 42)

    async with store._pool.acquire() as conn:
        await conn.execute(
            "UPDATE cog_chat_turn SET lease_expires_at = clock_timestamp() - INTERVAL '1 second' "
            "WHERE session_id = $1",
            session_id,
        )
    assert claim.owner_token
    assert await store.delete_session(session_id, 42)
