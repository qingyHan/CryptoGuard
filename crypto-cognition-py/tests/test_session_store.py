"""ChatSessionStore 单元测试

Java agent 退役后，对话持久化由 Python Sidecar 独占（session_store.py）。
本测试用 fake asyncpg pool 注入 `store._pool`，绕过真实数据库，覆盖：
增删查 + role/sender 归一 + steps JSON 序列化/反序列化 + delete 返回判定。
"""

from __future__ import annotations

import asyncio
import json
from contextlib import asynccontextmanager
from typing import Any

import pytest

from crypto_cognition_sidecar.agent.contracts import ChatMessage, ChatRole
from crypto_cognition_sidecar.agent.session_store import (
    ChatOwner,
    ChatSessionStore,
    RequestIdConflictError,
    TurnClaim,
    get_session_store,
)


class FakeTransaction:
    async def start(self) -> None:
        return None

    async def commit(self) -> None:
        return None

    async def __aenter__(self):
        return self

    async def __aexit__(self, exc_type, exc, tb) -> None:
        return None


class FakeConn:
    """记录 SQL 调用并返回预置结果的假连接。"""

    def __init__(self) -> None:
        self.execute_calls: list[tuple[str, tuple]] = []
        self.execute_kwargs: list[dict[str, Any]] = []
        self.fetch_result: list[dict] = []
        self.fetchrow_result: dict | None = None
        self.fetchrow_results: list[dict | None] = []
        self.fetchval_result: Any = None
        self.fetchval_results: list[Any] = []
        self.execute_return: str = "INSERT 0 1"
        self.execute_returns: list[str] = []
        self.type_codecs: list[tuple[str, dict[str, Any]]] = []

    def transaction(self) -> FakeTransaction:
        return FakeTransaction()

    async def execute(self, sql: str, *args, **kwargs) -> str:
        self.execute_calls.append((sql, args))
        self.execute_kwargs.append(kwargs)
        if self.execute_returns:
            return self.execute_returns.pop(0)
        return self.execute_return

    async def set_type_codec(self, type_name: str, **kwargs) -> None:
        self.type_codecs.append((type_name, kwargs))

    async def fetch(self, sql: str, *args) -> list[dict]:
        self.fetch_calls = getattr(self, "fetch_calls", [])
        self.fetch_calls.append((sql, args))
        return self.fetch_result

    async def fetchval(self, sql: str, *args) -> Any:
        self.fetchval_calls = getattr(self, "fetchval_calls", [])
        self.fetchval_calls.append((sql, args))
        if "pg_try_advisory_lock" in sql:
            return True
        if self.fetchval_results:
            return self.fetchval_results.pop(0)
        return self.fetchval_result

    async def fetchrow(self, sql: str, *args) -> dict | None:
        self.fetchrow_calls = getattr(self, "fetchrow_calls", [])
        self.fetchrow_calls.append((sql, args))
        if self.fetchrow_results:
            return self.fetchrow_results.pop(0)
        return self.fetchrow_result


class FakePool:
    def __init__(self, conn: FakeConn) -> None:
        self._conn = conn

    @asynccontextmanager
    async def acquire(self):
        yield self._conn

    async def close(self) -> None:
        pass


def _store_with(conn: FakeConn) -> ChatSessionStore:
    store = ChatSessionStore()
    # 直接注入 fake pool；_ensure 在 _pool 非空时跳过建池与建表
    store._pool = FakePool(conn)
    return store


@pytest.mark.asyncio
async def test_store_operations_fail_before_explicit_startup_initialization():
    store = ChatSessionStore()

    with pytest.raises(RuntimeError, match="chat_session_store_not_initialized"):
        await store.list_sessions(ChatOwner(8, 42))


@pytest.mark.asyncio
async def test_initialize_runs_schema_and_index_migration_before_publishing_pool(monkeypatch):
    conn = FakeConn()
    pool = FakePool(conn)
    initialized: list[str] = []

    captured_kwargs = {}

    async def create_pool(**kwargs):
        captured_kwargs.update(kwargs)
        initialized.append("pool")
        return pool

    async def init_tables(_store, _pool):
        assert _pool is pool
        initialized.append("tables")

    async def init_indexes(_store, _pool):
        assert _pool is pool
        initialized.append("indexes")

    monkeypatch.setattr(
        "crypto_cognition_sidecar.agent.session_store.asyncpg.create_pool", create_pool
    )
    monkeypatch.setattr(ChatSessionStore, "_init_tables", init_tables)
    monkeypatch.setattr(ChatSessionStore, "_init_indexes", init_indexes)
    store = ChatSessionStore()

    await store.initialize()

    assert initialized == ["pool", "tables", "indexes"]
    assert captured_kwargs["ssl"] == "prefer"
    assert store._pool is pool


@pytest.mark.asyncio
async def test_upsert_session_executes_insert_on_conflict():
    conn = FakeConn()
    conn.fetchval_result = 1
    store = _store_with(conn)
    assert await store.upsert_session("sess-1", "BTC-USDT", ChatOwner(8, 42), "诊断 ETH 巨鲸")
    assert len(conn.execute_calls) == 1
    sql, args = conn.execute_calls[0]
    assert "cog_chat_session" in sql
    assert "ON CONFLICT (session_id) DO NOTHING" in sql
    assert "user_id = $2 AND tenant_id = $3" in conn.fetchval_calls[0][0]
    assert args == ("sess-1", 42, "BTC-USDT", "诊断 ETH 巨鲸", 8)


@pytest.mark.asyncio
async def test_upsert_session_rejects_another_users_existing_session():
    conn = FakeConn()
    conn.execute_return = "INSERT 0 0"
    store = _store_with(conn)

    assert await store.upsert_session("sess-1", "BTC-USDT", ChatOwner(8, 999), "越权请求") is False


@pytest.mark.asyncio
async def test_add_message_returns_chatmessage_with_role():
    conn = FakeConn()
    conn.fetchval_result = 1
    store = _store_with(conn)
    msg = await store.add_message(
        "sess-1",
        "user",
        "hello",
        request_id="request-0001",
        owner_token="owner-1",
        owner=ChatOwner(8, 42),
    )
    assert isinstance(msg, ChatMessage)
    assert msg.role == ChatRole.USER
    assert msg.content == "hello"
    assert msg.message_id  # 自动生成
    # 落库参数：steps 为 None 时写入 NULL
    sql, args = conn.execute_calls[0]
    assert "cog_chat_message" in sql
    assert args[1] == "sess-1"
    assert args[2] == "user"
    assert args[3] == "hello"
    assert args[4] is None


@pytest.mark.asyncio
async def test_add_message_serializes_steps_to_json():
    conn = FakeConn()
    conn.fetchval_result = 1
    store = _store_with(conn)
    steps = [{"stepIndex": 1, "thought": "t", "actionName": "query_kline"}]
    await store.add_message(
        "sess-1",
        "assistant",
        "answer",
        steps=steps,
        request_id="request-0001",
        owner_token="owner-1",
        owner=ChatOwner(8, 42),
    )
    _, args = conn.execute_calls[0]
    assert args[2] == "assistant"
    assert args[4] == steps  # JSON 编码只由连接处理。


@pytest.mark.asyncio
async def test_add_message_persists_grounding_metadata():
    conn = FakeConn()
    conn.fetchval_result = 1
    store = _store_with(conn)
    await store.add_message(
        "sess-1",
        "assistant",
        "answer",
        steps=[{"stepIndex": 1}],
        grounded=True,
        evidence_count=2,
        data_missing_reason=None,
        request_id="request-0001",
        owner_token="owner-1",
        owner=ChatOwner(8, 42),
    )
    sql, args = conn.execute_calls[0]
    assert "grounded" in sql
    assert "evidence_count" in sql
    assert "data_missing_reason" in sql
    assert args[-4:] == (True, 2, None, "request-0001")


@pytest.mark.asyncio
async def test_begin_turn_atomically_claims_owned_turn():
    conn = FakeConn()
    conn.fetchval_results = [1]
    conn.fetchrow_results = [None, None]
    store = _store_with(conn)

    claim = await store.begin_turn("sess-1", "request-0001", "fingerprint", ChatOwner(8, 42))

    assert isinstance(claim, TurnClaim)
    assert claim.status == "CLAIMED"
    assert claim.owner_token
    claim_sql, claim_args = conn.execute_calls[1]
    assert "INSERT INTO cog_chat_turn" in claim_sql
    assert claim_args[0:3] == ("sess-1", "request-0001", "fingerprint")
    assert "FOR UPDATE" in conn.fetchval_calls[0][0]


@pytest.mark.asyncio
async def test_cancelled_begin_turn_releases_its_claim_after_commit():
    conn = FakeConn()
    conn.fetchval_results = [1, 1]
    committed = asyncio.Event()

    class PoolWithDelayedRelease(FakePool):
        @asynccontextmanager
        async def acquire(self):
            yield self._conn
            if not committed.is_set():
                # 模拟 COMMIT 已完成，连接归还却被取消的窗口。
                committed.set()
                await asyncio.Event().wait()

    store = ChatSessionStore()
    store._pool = PoolWithDelayedRelease(conn)
    async with asyncio.timeout(2):
        task = asyncio.create_task(
            store.begin_turn("sess-1", "request-0001", "fingerprint", ChatOwner(8, 42))
        )
        await committed.wait()
        task.cancel()
        with pytest.raises(asyncio.CancelledError):
            await task

    _, claim_args = conn.execute_calls[1]
    failure_sql, failure_args = conn.fetchval_calls[1]
    assert "AND owner_token = $3::uuid AND status = 'RUNNING'" in failure_sql
    assert failure_args == ("sess-1", "request-0001", claim_args[3])


@pytest.mark.asyncio
async def test_begin_turn_returns_completed_response_without_a_second_claim():
    conn = FakeConn()
    conn.fetchval_result = 1
    conn.fetchrow_result = {
        "status": "COMPLETED",
        "response": '{"answer":"saved"}',
        "request_fingerprint": "fingerprint",
        "retry_after": None,
    }
    store = _store_with(conn)

    claim = await store.begin_turn("sess-1", "request-0001", "fingerprint", ChatOwner(8, 42))

    assert claim.status == "COMPLETED"
    assert claim.response == {"answer": "saved"}
    assert "SELECT status, response, request_fingerprint" in conn.fetchrow_calls[0][0]


@pytest.mark.asyncio
async def test_begin_turn_rejects_request_id_reuse_with_different_fingerprint():
    conn = FakeConn()
    conn.fetchval_result = 1
    conn.fetchrow_result = {
        "status": "COMPLETED",
        "response": '{"answer":"saved"}',
        "request_fingerprint": "original",
        "retry_after": None,
    }
    store = _store_with(conn)

    with pytest.raises(RequestIdConflictError, match="chat_request_id_conflict"):
        await store.begin_turn("sess-1", "request-0001", "different", ChatOwner(8, 42))


@pytest.mark.asyncio
async def test_begin_turn_rejects_unowned_session_before_claiming():
    conn = FakeConn()
    conn.fetchval_result = None
    store = _store_with(conn)

    with pytest.raises(PermissionError, match="chat_session_not_found"):
        await store.begin_turn("sess-1", "request-0001", "fingerprint", ChatOwner(8, 999))

    assert not hasattr(conn, "fetchrow_calls")


@pytest.mark.asyncio
async def test_add_message_rejects_missing_session_or_turn():
    conn = FakeConn()
    conn.fetchval_result = None
    store = _store_with(conn)

    with pytest.raises(PermissionError, match="chat_session_or_turn_invalid"):
        await store.add_message(
            "deleted-session",
            "assistant",
            "must not become orphaned",
            request_id="request-0001",
            owner_token="owner-1",
            owner=ChatOwner(8, 42),
        )

    sql, args = conn.fetchval_calls[0]
    assert "SELECT 1 FROM cog_chat_session" in sql
    assert "FOR SHARE" in sql
    assert args == ("deleted-session", 42, 8)


@pytest.mark.asyncio
async def test_add_message_locks_running_turn_until_message_insert_commits():
    conn = FakeConn()
    conn.fetchval_result = 1
    store = _store_with(conn)

    await store.add_message(
        "sess-1",
        "assistant",
        "persisted before completion",
        request_id="request-0001",
        owner_token="owner-1",
        owner=ChatOwner(8, 42),
    )

    turn_sql, turn_args = conn.fetchval_calls[1]
    assert "cog_chat_turn" in turn_sql
    assert "status = 'RUNNING'" in turn_sql
    assert "owner_token = $3::uuid" in turn_sql
    assert "lease_expires_at > clock_timestamp()" in turn_sql
    assert "FOR SHARE" in turn_sql
    assert turn_args == ("sess-1", "request-0001", "owner-1")


@pytest.mark.asyncio
async def test_complete_turn_rejects_missing_session_or_running_claim():
    conn = FakeConn()
    conn.fetchval_result = None
    store = _store_with(conn)

    with pytest.raises(PermissionError, match="chat_session_or_turn_invalid"):
        await store.complete_turn(
            "deleted-session",
            "request-0001",
            "owner-1",
            {"answer": "orphan"},
            "orphan",
            owner=ChatOwner(8, 42),
        )

    sql, args = conn.fetchval_calls[0]
    assert "cog_chat_session" in sql
    assert "FOR SHARE" in sql
    assert args == ("deleted-session", 42, 8)


@pytest.mark.asyncio
async def test_complete_and_fail_turn_only_change_current_owner_claims():
    conn = FakeConn()
    conn.fetchval_result = 1
    store = _store_with(conn)

    await store.complete_turn(
        "sess-1",
        "request-0001",
        "owner-1",
        {"answer": "saved"},
        "saved",
        owner=ChatOwner(8, 42),
    )
    conn.fetchval_result = 1
    assert await store.fail_turn("sess-1", "request-0002", "owner-2")

    complete_sql, complete_args = conn.execute_calls[0]
    assert "status = 'COMPLETED'" in complete_sql
    assert "owner_token = $3::uuid" in complete_sql
    assert "lease_expires_at > clock_timestamp()" in complete_sql
    assert complete_args[3] == {"answer": "saved"}
    insert_sql, insert_args = conn.execute_calls[1]
    assert "INSERT INTO cog_chat_message" in insert_sql
    assert insert_args[2] == "saved"
    release_sql, release_args = conn.fetchval_calls[-1]
    assert "WITH failed AS" in release_sql
    assert "status = 'FAILED'" in release_sql
    assert "owner_token = $3::uuid" in release_sql
    assert release_args == ("sess-1", "request-0002", "owner-2")


@pytest.mark.asyncio
async def test_fail_turn_does_not_delete_messages_after_claim_completed():
    conn = FakeConn()
    conn.fetchval_result = None
    store = _store_with(conn)

    assert not await store.fail_turn("sess-1", "request-completed", "old-owner")

    assert not conn.execute_calls


@pytest.mark.asyncio
async def test_renew_turn_requires_current_unexpired_owner():
    conn = FakeConn()
    conn.execute_return = "UPDATE 1"
    store = _store_with(conn)

    assert await store.renew_turn("sess-1", "request-0001", "owner-1")
    sql, args = conn.execute_calls[0]
    assert "owner_token = $3::uuid" in sql
    assert "lease_expires_at > clock_timestamp()" in sql
    assert args[:3] == ("sess-1", "request-0001", "owner-1")

    conn.execute_return = "UPDATE 0"
    assert not await store.renew_turn("sess-1", "request-0001", "old-owner")


@pytest.mark.asyncio
async def test_reads_hide_messages_from_incomplete_turns():
    conn = FakeConn()
    conn.fetchval_result = 1
    store = _store_with(conn)

    await store.get_history("sess-1", ChatOwner(8, 42))
    history_sql = conn.fetch_calls[0][0]
    assert "t.status = 'COMPLETED'" in history_sql

    await store.get_messages("sess-1", ChatOwner(8, 42))
    messages_sql = conn.fetch_calls[1][0]
    assert "t.status = 'COMPLETED'" in messages_sql

    await store.list_sessions(ChatOwner(8, 42))
    sessions_sql = conn.fetch_calls[2][0]
    assert "t.status = 'COMPLETED'" in sessions_sql


@pytest.mark.asyncio
async def test_begin_and_delete_reap_expired_turns_before_deciding():
    conn = FakeConn()
    conn.fetchval_results = [1, None]
    conn.fetchrow_results = [None, None]
    store = _store_with(conn)

    await store.begin_turn("sess-1", "request-new", "fingerprint", ChatOwner(8, 42))
    assert "WITH expired AS" in conn.execute_calls[0][0]
    assert "status = 'FAILED'" in conn.execute_calls[0][0]

    conn.execute_calls.clear()
    conn.fetchval_results = [1, None]
    conn.execute_return = "DELETE 1"
    assert await store.delete_session("sess-1", ChatOwner(8, 42))
    assert "WITH expired AS" in conn.execute_calls[0][0]


@pytest.mark.asyncio
async def test_get_history_excludes_current_request_id():
    conn = FakeConn()
    store = _store_with(conn)

    await store.get_history("sess-1", ChatOwner(8, 42), exclude_request_id="request-0001")

    sql, args = conn.fetch_calls[0]
    assert "m.request_id IS DISTINCT FROM $3" in sql
    assert "LIMIT 16" in sql
    assert args == ("sess-1", 42, "request-0001", 8)


@pytest.mark.asyncio
async def test_get_history_maps_rows_to_chatmessages():
    conn = FakeConn()
    conn.fetch_result = [
        {"role": "user", "content": "q1"},
        {"role": "assistant", "content": "a1"},
    ]
    store = _store_with(conn)
    history = await store.get_history("sess-1", ChatOwner(8, 42))
    assert len(history) == 2
    assert history[0].role == ChatRole.USER and history[0].content == "q1"
    assert history[1].role == ChatRole.ASSISTANT and history[1].content == "a1"
    sql, args = conn.fetch_calls[0]
    assert "s.user_id = $2 AND s.tenant_id = $4" in sql
    assert "m.request_id IS DISTINCT FROM $3" in sql
    assert "LIMIT 16" in sql
    assert args == ("sess-1", 42, None, 8)


@pytest.mark.asyncio
async def test_get_messages_parses_steps_json():
    conn = FakeConn()
    conn.fetchval_result = 1
    conn.fetch_result = [
        {
            "message_id": "m1",
            "session_id": "sess-1",
            "role": "assistant",
            "content": "a",
            "steps": json.dumps([{"stepIndex": 1}]),
            "is_template_fallback": "true",
            "fallback_reason": "llm_unavailable",
            "grounded": True,
            "evidence_count": 1,
            "data_missing_reason": None,
            "created_at": "2026-05-31T00:00:00",
        },
        {
            "message_id": "m2",
            "session_id": "sess-1",
            "role": "user",
            "content": "q",
            "steps": None,
            "grounded": None,
            "evidence_count": None,
            "data_missing_reason": None,
            "created_at": "2026-05-31T00:00:01",
        },
    ]
    store = _store_with(conn)
    msgs = await store.get_messages("sess-1", owner=ChatOwner(8, 42))
    assert msgs[0]["steps"] == [{"stepIndex": 1}]
    assert msgs[0]["is_template_fallback"] is True
    assert msgs[0]["fallback_reason"] == "llm_unavailable"
    assert msgs[1]["is_template_fallback"] is None
    assert msgs[0]["grounded"] is True
    assert msgs[0]["evidence_count"] == 1
    assert msgs[0]["data_missing_reason"] is None
    assert msgs[1]["steps"] == []  # None → 空列表
    assert msgs[1]["grounded"] is None
    assert msgs[1]["evidence_count"] is None


@pytest.mark.asyncio
async def test_list_sessions_scopes_by_tenant_and_user():
    conn = FakeConn()
    conn.fetch_result = [
        {"session_id": "s1", "symbol": "BTC-USDT", "message_count": 3},
    ]
    store = _store_with(conn)
    out = await store.list_sessions(ChatOwner(8, 42))
    assert out == [{"session_id": "s1", "symbol": "BTC-USDT", "message_count": 3}]
    sql, args = conn.fetch_calls[0]
    assert "s.user_id = $1 AND s.tenant_id = $2" in sql
    assert "LIMIT 100" in sql
    assert args == (42, 8)


@pytest.mark.asyncio
async def test_get_messages_enforces_ownership_predicate():
    conn = FakeConn()
    conn.fetchval_result = 1
    conn.fetch_result = []
    store = _store_with(conn)
    await store.get_messages("sess-1", ChatOwner(8, 7))
    sql, args = conn.fetch_calls[0]
    assert "EXISTS" in sql and "s.user_id = $2 AND s.tenant_id = $3" in sql
    assert "LIMIT 500" in sql
    assert args == ("sess-1", 7, 8)


@pytest.mark.asyncio
async def test_purge_expired_sessions_removes_only_inactive_old_sessions():
    conn = FakeConn()
    conn.execute_returns = ["DELETE 2", "DELETE 2", "DELETE 1"]
    store = _store_with(conn)

    assert await store.purge_expired_sessions(30) == 1
    assert len(conn.execute_calls) == 3
    assert all(args == (30,) for _, args in conn.execute_calls)
    assert all("status = 'RUNNING'" in sql for sql, _ in conn.execute_calls)


@pytest.mark.asyncio
async def test_purge_expired_sessions_rejects_non_positive_retention():
    store = _store_with(FakeConn())

    with pytest.raises(ValueError, match="retention_days"):
        await store.purge_expired_sessions(0)


@pytest.mark.asyncio
async def test_init_tables_adds_grounding_metadata_columns_for_existing_tables():
    conn = FakeConn()
    await ChatSessionStore._init_tables(FakePool(conn))

    ddl = "\n".join(sql for sql, _ in conn.execute_calls)
    assert "ADD COLUMN IF NOT EXISTS grounded BOOLEAN" in ddl
    assert "ADD COLUMN IF NOT EXISTS evidence_count INTEGER" in ddl
    assert "ADD COLUMN IF NOT EXISTS data_missing_reason TEXT" in ddl
    assert "ADD COLUMN IF NOT EXISTS request_id VARCHAR(64)" in ddl
    assert "CREATE TABLE IF NOT EXISTS cog_chat_turn" in ddl
    assert "ADD COLUMN IF NOT EXISTS request_fingerprint VARCHAR(64)" in ddl
    assert "ADD COLUMN IF NOT EXISTS owner_token UUID" in ddl
    assert "ADD COLUMN IF NOT EXISTS lease_acquired_at TIMESTAMPTZ" in ddl
    assert "ADD COLUMN IF NOT EXISTS lease_renewed_at TIMESTAMPTZ" in ddl
    assert "ADD COLUMN IF NOT EXISTS lease_expires_at TIMESTAMPTZ" in ddl
    assert "status = 'COMPLETED' AND response IS NULL" in "\n".join(
        sql for sql, _ in conn.fetchval_calls
    )
    assert "jsonb_build_object(\n                    'schemaVersion', 1" in ddl
    assert "CREATE INDEX" not in ddl


@pytest.mark.asyncio
async def test_init_indexes_builds_expected_indexes_concurrently_outside_transaction():
    conn = FakeConn()

    await ChatSessionStore._init_indexes(FakePool(conn))

    ddl = "\n".join(sql for sql, _ in conn.execute_calls)
    assert "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_cog_chat_session_owner" in ddl
    assert "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_cog_chat_message_session" in ddl
    assert "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_cog_chat_message_session_request" in ddl
    assert "WHERE request_id IS NOT NULL" in ddl
    assert "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_cog_chat_turn_lease" in ddl
    assert all("timeout" not in kwargs for kwargs in conn.execute_kwargs)
    lock_call = next(call for call in conn.fetchval_calls if "pg_try_advisory_lock" in call[0])
    unlock_call = next(call for call in conn.execute_calls if "pg_advisory_unlock" in call[0])
    assert lock_call[1] == unlock_call[1]
    assert len(lock_call[1]) == 1


@pytest.mark.asyncio
async def test_update_session_metadata_is_fenced_by_current_unexpired_turn():
    conn = FakeConn()
    conn.execute_return = "UPDATE 1"
    store = _store_with(conn)

    await store.update_session_metadata(
        "sess-1", "ETH-USDT", "new title", ChatOwner(8, 42), "request-0001", "owner-1"
    )

    sql, args = conn.execute_calls[0]
    assert "EXISTS" in sql
    assert "status = 'RUNNING'" in sql
    assert "owner_token = $6::uuid" in sql
    assert "lease_expires_at > clock_timestamp()" in sql
    assert args == (
        "sess-1",
        42,
        "ETH-USDT",
        "new title",
        "request-0001",
        "owner-1",
        8,
    )


@pytest.mark.asyncio
async def test_init_tables_migrates_legacy_chat_schema_without_dropping_data():
    conn = FakeConn()
    conn.fetchval_results = [1, None, "YES", "NO", "text"]

    await ChatSessionStore._init_tables(FakePool(conn))

    ddl = "\n".join(sql for sql, _ in conn.execute_calls)
    assert "ADD COLUMN IF NOT EXISTS role VARCHAR(16)" in ddl
    assert "SET role = CASE" in ddl
    assert "ALTER COLUMN role SET NOT NULL" in ddl
    assert "ALTER COLUMN sender DROP NOT NULL" in ddl
    assert "ADD COLUMN IF NOT EXISTS title TEXT" in ddl
    assert "ALTER COLUMN view_spec TYPE JSONB" in ddl
    assert "pg_input_is_valid" in ddl
    assert "ADD COLUMN IF NOT EXISTS steps JSONB" in ddl
    assert "DROP TABLE" not in ddl


@pytest.mark.asyncio
async def test_init_tables_migrates_legacy_steps_without_dropping_legacy_table():
    conn = FakeConn()
    conn.fetchval_results = [None, None, None, None, None, "cog_chat_step", 0]

    await ChatSessionStore._init_tables(FakePool(conn))

    ddl = "\n".join(sql for sql, _ in conn.execute_calls)
    assert "WITH migrated AS" in ddl
    assert "jsonb_agg" in ddl
    assert "UPDATE cog_chat_message AS m" in ddl
    assert "jsonb_array_elements(existing_steps)" in ddl
    assert "DROP TABLE cog_chat_step" not in ddl


@pytest.mark.asyncio
async def test_init_tables_quarantines_orphaned_legacy_steps_without_blocking_startup():
    conn = FakeConn()
    conn.fetchval_results = [None, None, None, None, None, "cog_chat_step", 1]

    await ChatSessionStore._init_tables(FakePool(conn))

    assert not any("DROP TABLE cog_chat_step" in sql for sql, _ in conn.execute_calls)
    ddl = "\n".join(sql for sql, _ in conn.execute_calls)
    assert "cog_chat_step_orphan_archive" in ddl
    assert "ON CONFLICT (message_id, step_number) DO NOTHING" in ddl


@pytest.mark.asyncio
async def test_delete_session_conflicts_while_turn_is_running():
    conn = FakeConn()
    conn.fetchval_results = [1, 1]
    store = _store_with(conn)

    with pytest.raises(RuntimeError, match="chat_session_has_running_turn"):
        await store.delete_session("sess-1", ChatOwner(8, 42))

    assert not any(sql.strip().startswith("DELETE") for sql, _ in conn.execute_calls)


@pytest.mark.asyncio
async def test_delete_session_true_when_owned_and_rows_affected():
    conn = FakeConn()
    conn.fetchval_results = [1, None]
    conn.execute_return = "DELETE 1"
    store = _store_with(conn)
    assert await store.delete_session("sess-1", ChatOwner(8, 42)) is True
    # 先删 message 和 turn，再删 session，共三条 DELETE
    assert sum(1 for s, _ in conn.execute_calls if s.strip().startswith("DELETE")) == 3


@pytest.mark.asyncio
async def test_delete_session_false_when_not_owned():
    conn = FakeConn()
    conn.fetchval_result = None  # 非本人会话 → 归属校验失败
    conn.execute_return = "DELETE 1"
    store = _store_with(conn)
    assert await store.delete_session("sess-1", ChatOwner(8, 999)) is False
    # 越权时不得发出任何 DELETE
    assert sum(1 for s, _ in conn.execute_calls if s.strip().startswith("DELETE")) == 0


@pytest.mark.asyncio
async def test_delete_session_false_when_no_rows():
    conn = FakeConn()
    conn.fetchval_results = [1, None]
    conn.execute_return = "DELETE 0"
    store = _store_with(conn)
    assert await store.delete_session("missing", ChatOwner(8, 42)) is False


def test_get_session_store_singleton():
    a = get_session_store()
    b = get_session_store()
    assert a is b
