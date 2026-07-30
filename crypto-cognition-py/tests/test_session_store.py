"""ChatSessionStore 单元测试

Java agent 退役后，对话持久化由 Python Sidecar 独占（session_store.py）。
本测试用 fake asyncpg pool 注入 `store._pool`，绕过真实数据库，覆盖：
增删查 + role/sender 归一 + steps JSON 序列化/反序列化 + delete 返回判定。
"""

from __future__ import annotations

import json
from contextlib import asynccontextmanager
from typing import Any

import pytest

from crypto_cognition_sidecar.agent.contracts import ChatMessage, ChatRole
from crypto_cognition_sidecar.agent.session_store import ChatSessionStore, get_session_store


class FakeConn:
    """记录 SQL 调用并返回预置结果的假连接。"""

    def __init__(self) -> None:
        self.execute_calls: list[tuple[str, tuple]] = []
        self.fetch_result: list[dict] = []
        self.fetchval_result: Any = None
        self.execute_return: str = "INSERT 0 1"

    async def execute(self, sql: str, *args) -> str:
        self.execute_calls.append((sql, args))
        return self.execute_return

    async def fetch(self, sql: str, *args) -> list[dict]:
        self.fetch_calls = getattr(self, "fetch_calls", [])
        self.fetch_calls.append((sql, args))
        return self.fetch_result

    async def fetchval(self, sql: str, *args) -> Any:
        return self.fetchval_result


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
async def test_upsert_session_executes_insert_on_conflict():
    conn = FakeConn()
    store = _store_with(conn)
    await store.upsert_session("sess-1", "BTC-USDT", 42, "诊断 ETH 巨鲸")
    assert len(conn.execute_calls) == 1
    sql, args = conn.execute_calls[0]
    assert "cog_chat_session" in sql
    assert "ON CONFLICT" in sql
    # 入参顺序：session_id, user_id, symbol, title
    assert args == ("sess-1", 42, "BTC-USDT", "诊断 ETH 巨鲸")


@pytest.mark.asyncio
async def test_add_message_returns_chatmessage_with_role():
    conn = FakeConn()
    store = _store_with(conn)
    msg = await store.add_message("sess-1", "user", "hello")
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
    store = _store_with(conn)
    steps = [{"stepIndex": 1, "thought": "t", "actionName": "query_kline"}]
    await store.add_message("sess-1", "assistant", "answer", steps=steps)
    _, args = conn.execute_calls[0]
    assert args[2] == "assistant"
    assert json.loads(args[4]) == steps  # steps 序列化为 JSON 字符串


@pytest.mark.asyncio
async def test_add_message_persists_grounding_metadata():
    conn = FakeConn()
    store = _store_with(conn)
    await store.add_message(
        "sess-1",
        "assistant",
        "answer",
        steps=[{"stepIndex": 1}],
        grounded=True,
        evidence_count=2,
        data_missing_reason=None,
    )
    sql, args = conn.execute_calls[0]
    assert "grounded" in sql
    assert "evidence_count" in sql
    assert "data_missing_reason" in sql
    assert args[-3:] == (True, 2, None)


@pytest.mark.asyncio
async def test_get_history_maps_rows_to_chatmessages():
    conn = FakeConn()
    conn.fetch_result = [
        {"role": "user", "content": "q1"},
        {"role": "assistant", "content": "a1"},
    ]
    store = _store_with(conn)
    history = await store.get_history("sess-1")
    assert len(history) == 2
    assert history[0].role == ChatRole.USER and history[0].content == "q1"
    assert history[1].role == ChatRole.ASSISTANT and history[1].content == "a1"


@pytest.mark.asyncio
async def test_get_messages_parses_steps_json():
    conn = FakeConn()
    conn.fetch_result = [
        {
            "message_id": "m1",
            "session_id": "sess-1",
            "role": "assistant",
            "content": "a",
            "steps": json.dumps([{"stepIndex": 1}]),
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
    msgs = await store.get_messages("sess-1")
    assert msgs[0]["steps"] == [{"stepIndex": 1}]
    assert msgs[0]["grounded"] is True
    assert msgs[0]["evidence_count"] == 1
    assert msgs[0]["data_missing_reason"] is None
    assert msgs[1]["steps"] == []  # None → 空列表
    assert msgs[1]["grounded"] is None
    assert msgs[1]["evidence_count"] is None


@pytest.mark.asyncio
async def test_list_sessions_scopes_by_user_id():
    conn = FakeConn()
    conn.fetch_result = [
        {"session_id": "s1", "symbol": "BTC-USDT", "message_count": 3},
    ]
    store = _store_with(conn)
    out = await store.list_sessions(42)
    assert out == [{"session_id": "s1", "symbol": "BTC-USDT", "message_count": 3}]
    # 必须按 user_id 过滤，且把 user_id 作为唯一绑定参数下传
    sql, args = conn.fetch_calls[0]
    assert "user_id IS NOT DISTINCT FROM" in sql
    assert args == (42,)


@pytest.mark.asyncio
async def test_get_messages_enforces_ownership_predicate():
    conn = FakeConn()
    conn.fetch_result = []
    store = _store_with(conn)
    await store.get_messages("sess-1", 7)
    sql, args = conn.fetch_calls[0]
    # 仅当会话归属该 user 时才返回消息
    assert "EXISTS" in sql and "user_id IS NOT DISTINCT FROM" in sql
    assert args == ("sess-1", 7)


@pytest.mark.asyncio
async def test_init_tables_adds_grounding_metadata_columns_for_existing_tables():
    conn = FakeConn()
    await ChatSessionStore._init_tables(FakePool(conn))

    ddl = "\n".join(sql for sql, _ in conn.execute_calls)
    assert "ADD COLUMN IF NOT EXISTS grounded BOOLEAN" in ddl
    assert "ADD COLUMN IF NOT EXISTS evidence_count INTEGER" in ddl
    assert "ADD COLUMN IF NOT EXISTS data_missing_reason TEXT" in ddl


@pytest.mark.asyncio
async def test_delete_session_true_when_owned_and_rows_affected():
    conn = FakeConn()
    conn.fetchval_result = 1  # 归属校验通过
    conn.execute_return = "DELETE 1"
    store = _store_with(conn)
    assert await store.delete_session("sess-1", 42) is True
    # 先删 message 再删 session，共两条 DELETE
    assert sum(1 for s, _ in conn.execute_calls if s.strip().startswith("DELETE")) == 2


@pytest.mark.asyncio
async def test_delete_session_false_when_not_owned():
    conn = FakeConn()
    conn.fetchval_result = None  # 非本人会话 → 归属校验失败
    conn.execute_return = "DELETE 1"
    store = _store_with(conn)
    assert await store.delete_session("sess-1", 999) is False
    # 越权时不得发出任何 DELETE
    assert sum(1 for s, _ in conn.execute_calls if s.strip().startswith("DELETE")) == 0


@pytest.mark.asyncio
async def test_delete_session_false_when_no_rows():
    conn = FakeConn()
    conn.fetchval_result = 1
    conn.execute_return = "DELETE 0"
    store = _store_with(conn)
    assert await store.delete_session("missing", 42) is False


def test_get_session_store_singleton():
    a = get_session_store()
    b = get_session_store()
    assert a is b
