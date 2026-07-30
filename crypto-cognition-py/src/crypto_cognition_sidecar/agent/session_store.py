"""Chat 会话持久化 — asyncpg

Java agent 退役后，对话状态（会话 / 消息 / ReAct 步骤）由 Python 认知 Sidecar
**独占拥有**，api-service 仅作网关转发。表在首次连接时自动建立（CREATE TABLE IF NOT EXISTS），
与案例库 cog_case_library 同库（crypto_analysis / pgvector）。
"""

from __future__ import annotations

import json
import logging
import uuid

import asyncpg

from crypto_cognition_sidecar.agent.contracts import ChatMessage, ChatRole
from crypto_cognition_sidecar.config import get_settings

logger = logging.getLogger("crypto_cognition_sidecar.agent.session_store")

_SESSION_TABLE = "cog_chat_session"
_MESSAGE_TABLE = "cog_chat_message"


class ChatSessionStore:
    """多轮对话会话与消息的 PostgreSQL 异步存储。"""

    def __init__(self) -> None:
        self._pool: asyncpg.Pool | None = None

    async def _ensure(self) -> asyncpg.Pool:
        if self._pool is None:
            s = get_settings().postgres
            self._pool = await asyncpg.create_pool(
                host=s.pg_host,
                port=s.pg_port,
                user=s.pg_user,
                password=s.pg_password,
                database=s.pg_database,
                min_size=s.pg_pool_min,
                max_size=s.pg_pool_max,
                command_timeout=30,
            )
            await self._init_tables(self._pool)
        return self._pool

    @staticmethod
    async def _init_tables(pool: asyncpg.Pool) -> None:
        async with pool.acquire() as conn:
            # [自愈守卫] 旧 Java Agent 时代的 cog_chat_message 使用 sender/view_spec 列；
            # Python 接管后改用 role/steps。CREATE TABLE IF NOT EXISTS 不会迁移既有表，
            # 导致 "column role does not exist" 而对话整链 503。此处检测legacy schema并重建，
            # 避免该类 schema drift 静默打断 agent（dev/迁移期一次性，生产首建无影响）。
            legacy = await conn.fetchval(
                """
                SELECT 1 FROM information_schema.columns
                WHERE table_name = $1 AND column_name = 'sender'
                LIMIT 1
                """,
                _MESSAGE_TABLE,
            )
            has_role = await conn.fetchval(
                """
                SELECT 1 FROM information_schema.columns
                WHERE table_name = $1 AND column_name = 'role'
                LIMIT 1
                """,
                _MESSAGE_TABLE,
            )
            if legacy and not has_role:
                logger.warning(
                    "检测到 legacy chat 表结构（sender/view_spec），自动重建为 role/steps 结构"
                )
                await conn.execute(f"DROP TABLE IF EXISTS {_MESSAGE_TABLE} CASCADE")
                await conn.execute(f"DROP TABLE IF EXISTS {_SESSION_TABLE} CASCADE")
            await conn.execute(
                f"""
                CREATE TABLE IF NOT EXISTS {_SESSION_TABLE} (
                    session_id VARCHAR(64) PRIMARY KEY,
                    user_id    BIGINT,
                    symbol     VARCHAR(32),
                    title      TEXT,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                )
                """
            )
            # 既有表向后兼容：补 user_id 列（旧会话 user_id 为 NULL，对登录用户不可见 → 天然隔离）
            await conn.execute(
                f"ALTER TABLE {_SESSION_TABLE} ADD COLUMN IF NOT EXISTS user_id BIGINT"
            )
            await conn.execute(
                f"CREATE INDEX IF NOT EXISTS idx_{_SESSION_TABLE}_user "
                f"ON {_SESSION_TABLE}(user_id, updated_at DESC)"
            )
            await conn.execute(
                f"""
                CREATE TABLE IF NOT EXISTS {_MESSAGE_TABLE} (
                    message_id VARCHAR(64) PRIMARY KEY,
                    session_id VARCHAR(64) NOT NULL,
                    role       VARCHAR(16) NOT NULL,
                    content    TEXT NOT NULL,
                    steps      JSONB,
                    view_spec  JSONB,
                    grounded   BOOLEAN,
                    evidence_count INTEGER,
                    data_missing_reason TEXT,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                )
                """
            )
            # 既有表向后兼容：CREATE TABLE IF NOT EXISTS 不会为旧表补列，显式 ADD COLUMN。
            await conn.execute(
                f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS view_spec JSONB"
            )
            await conn.execute(
                f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS grounded BOOLEAN"
            )
            await conn.execute(
                f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS evidence_count INTEGER"
            )
            await conn.execute(
                f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS data_missing_reason TEXT"
            )
            await conn.execute(
                f"CREATE INDEX IF NOT EXISTS idx_{_MESSAGE_TABLE}_session "
                f"ON {_MESSAGE_TABLE}(session_id, created_at)"
            )
        logger.info("Chat 会话持久化表 DDL 初始化完成")

    async def upsert_session(
        self,
        session_id: str,
        symbol: str | None,
        user_id: int | None = None,
        title: str | None = None,
    ) -> None:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            await conn.execute(
                f"""
                INSERT INTO {_SESSION_TABLE} (session_id, user_id, symbol, title)
                VALUES ($1, $2, $3, $4)
                ON CONFLICT (session_id) DO UPDATE
                    SET symbol = COALESCE(EXCLUDED.symbol, {_SESSION_TABLE}.symbol),
                        user_id = COALESCE({_SESSION_TABLE}.user_id, EXCLUDED.user_id),
                        title = COALESCE({_SESSION_TABLE}.title, EXCLUDED.title),
                        updated_at = now()
                """,
                session_id,
                user_id,
                symbol,
                title,
            )

    async def add_message(
        self,
        session_id: str,
        role: str,
        content: str,
        steps: list | None = None,
        view_spec: dict | None = None,
        grounded: bool | None = None,
        evidence_count: int | None = None,
        data_missing_reason: str | None = None,
    ) -> ChatMessage:
        pool = await self._ensure()
        message_id = str(uuid.uuid4())
        steps_json = json.dumps(steps) if steps else None
        view_spec_json = json.dumps(view_spec) if view_spec else None
        async with pool.acquire() as conn:
            await conn.execute(
                f"""
                INSERT INTO {_MESSAGE_TABLE} (
                    message_id, session_id, role, content, steps, view_spec,
                    grounded, evidence_count, data_missing_reason
                )
                VALUES ($1, $2, $3, $4, $5::jsonb, $6::jsonb, $7, $8, $9)
                """,
                message_id,
                session_id,
                role,
                content,
                steps_json,
                view_spec_json,
                grounded,
                evidence_count,
                data_missing_reason,
            )
        return ChatMessage(message_id=message_id, role=ChatRole(role), content=content)

    async def get_history(self, session_id: str) -> list[ChatMessage]:
        """返回该会话的历史消息（role/content），供 ReAct 上下文拼接。"""
        pool = await self._ensure()
        async with pool.acquire() as conn:
            rows = await conn.fetch(
                f"SELECT role, content FROM {_MESSAGE_TABLE} "
                f"WHERE session_id = $1 ORDER BY created_at ASC",
                session_id,
            )
        return [ChatMessage(role=ChatRole(r["role"]), content=r["content"]) for r in rows]

    async def list_sessions(self, user_id: int | None = None) -> list[dict]:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            # 严格按 user_id 隔离；IS NOT DISTINCT FROM 使 NULL=NULL 成立，
            # 登录用户(int)永远看不到 legacy NULL-owner 会话，亦不会跨用户串话。
            rows = await conn.fetch(
                f"""
                SELECT s.session_id, s.user_id, s.symbol, s.title, s.created_at, s.updated_at,
                       count(m.message_id) AS message_count
                FROM {_SESSION_TABLE} s
                LEFT JOIN {_MESSAGE_TABLE} m ON m.session_id = s.session_id
                WHERE s.user_id IS NOT DISTINCT FROM $1
                GROUP BY s.session_id
                ORDER BY s.updated_at DESC
                """,
                user_id,
            )
        return [dict(r) for r in rows]

    async def get_messages(self, session_id: str, user_id: int | None = None) -> list[dict]:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            # 仅当会话归属该 user_id 时才返回消息，防止越权读取他人对话
            rows = await conn.fetch(
                f"""
                SELECT m.message_id, m.session_id, m.role, m.content, m.steps, m.view_spec,
                       m.grounded, m.evidence_count, m.data_missing_reason, m.created_at
                FROM {_MESSAGE_TABLE} m
                WHERE m.session_id = $1
                  AND EXISTS (
                      SELECT 1 FROM {_SESSION_TABLE} s
                      WHERE s.session_id = $1 AND s.user_id IS NOT DISTINCT FROM $2
                  )
                ORDER BY m.created_at ASC
                """,
                session_id,
                user_id,
            )
        out: list[dict] = []
        for r in rows:
            d = dict(r)
            raw = d.get("steps")
            if raw:
                d["steps"] = json.loads(raw) if isinstance(raw, str) else raw
            else:
                d["steps"] = []
            vs = d.get("view_spec")
            if vs:
                d["view_spec"] = json.loads(vs) if isinstance(vs, str) else vs
            else:
                d["view_spec"] = None
            out.append(d)
        return out

    async def delete_session(self, session_id: str, user_id: int | None = None) -> bool:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            # 先校验归属：非本人会话直接拒绝，避免越权删除
            owned = await conn.fetchval(
                f"SELECT 1 FROM {_SESSION_TABLE} "
                f"WHERE session_id = $1 AND user_id IS NOT DISTINCT FROM $2",
                session_id,
                user_id,
            )
            if not owned:
                return False
            await conn.execute(f"DELETE FROM {_MESSAGE_TABLE} WHERE session_id = $1", session_id)
            status = await conn.execute(
                f"DELETE FROM {_SESSION_TABLE} WHERE session_id = $1", session_id
            )
        # asyncpg 返回形如 "DELETE 1"
        return status.split()[-1] != "0"

    async def close(self) -> None:
        if self._pool is not None:
            await self._pool.close()
            self._pool = None


_singleton: ChatSessionStore | None = None


def get_session_store() -> ChatSessionStore:
    global _singleton
    if _singleton is None:
        _singleton = ChatSessionStore()
    return _singleton
