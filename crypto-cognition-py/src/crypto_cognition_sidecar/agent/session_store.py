"""认知侧车独占管理 PostgreSQL 中的 Chat 会话、消息和请求轮次。"""

from __future__ import annotations

import asyncio
import json
import logging
import uuid
from collections.abc import AsyncIterator, Awaitable
from contextlib import asynccontextmanager
from dataclasses import dataclass
from typing import TYPE_CHECKING, Literal

import asyncpg

from crypto_cognition_sidecar.agent.contracts import ChatMessage, ChatRole
from crypto_cognition_sidecar.config import get_settings

if TYPE_CHECKING:
    from asyncpg.pool import PoolConnectionProxy

logger = logging.getLogger("crypto_cognition_sidecar.agent.session_store")

_SESSION_TABLE = "cog_chat_session"
_MESSAGE_TABLE = "cog_chat_message"
_TURN_TABLE = "cog_chat_turn"
_HISTORY_LIMIT = 16
_SESSION_LIST_LIMIT = 100
_MESSAGE_LIST_LIMIT = 500


class SessionTurnConflictError(RuntimeError):
    """会话仍有活动 turn，当前不能删除。"""


class SessionInvalidatedError(PermissionError):
    """会话或活动 turn 已失效，禁止继续持久化。"""


class RequestIdConflictError(RuntimeError):
    """同一 request id 被用于不同的规范化请求。"""


@dataclass(frozen=True)
class ChatOwner:
    tenant_id: int
    user_id: int


@dataclass(frozen=True)
class TurnClaim:
    status: Literal["CLAIMED", "COMPLETED", "IN_PROGRESS", "SESSION_BUSY"]
    response: dict | None = None
    owner_token: str | None = None
    retry_after_seconds: int | None = None


async def bounded_shielded_cleanup(awaitable: Awaitable[object], *, description: str) -> None:
    cleanup = asyncio.ensure_future(awaitable)
    deadline = asyncio.get_running_loop().time() + 10.0
    try:
        await asyncio.wait_for(asyncio.shield(cleanup), timeout=10.0)
    except asyncio.CancelledError as cancellation:
        # 重复取消也不能中断账本回收，且不得增加清理预算。
        current = asyncio.current_task()
        try:
            while not cleanup.done():
                if current is not None:
                    while current.cancelling():
                        current.uncancel()
                remaining = deadline - asyncio.get_running_loop().time()
                if remaining <= 0:
                    raise TimeoutError
                try:
                    await asyncio.wait_for(asyncio.shield(cleanup), timeout=remaining)
                except asyncio.CancelledError:
                    continue
            await cleanup
        except TimeoutError:
            cleanup.cancel()
            await asyncio.gather(cleanup, return_exceptions=True)
            logger.error("%s timed out during cancellation", description)
        except Exception:
            logger.exception("%s failed during cancellation", description)
        raise cancellation
    except TimeoutError:
        cleanup.cancel()
        await asyncio.gather(cleanup, return_exceptions=True)
        logger.error("%s timed out", description)
    except Exception:
        logger.exception("%s failed", description)


class ChatSessionStore:
    """多轮对话会话与消息的 PostgreSQL 异步存储。"""

    def __init__(self) -> None:
        self._pool: asyncpg.Pool | None = None
        self._ensure_lock = asyncio.Lock()

    async def initialize(self) -> None:
        """创建连接池并验证已初始化的会话结构。"""
        if self._pool is not None:
            return
        async with self._ensure_lock:
            if self._pool is not None:
                return
            s = get_settings().postgres
            pool = await asyncpg.create_pool(
                host=s.pg_host,
                port=s.pg_port,
                user=s.pg_user,
                password=s.pg_password,
                database=s.pg_database,
                ssl=s.pg_sslmode,
                min_size=s.pg_pool_min,
                max_size=s.pg_pool_max,
                command_timeout=30,
                init=self._configure_connection,
            )
            try:
                await self._check_schema(pool)
            except BaseException:
                await pool.close()
                raise
            self._pool = pool

    async def _ensure(self) -> asyncpg.Pool:
        if self._pool is None:
            raise RuntimeError("chat_session_store_not_initialized")
        return self._pool

    @staticmethod
    async def _configure_connection(
        conn: asyncpg.Connection[asyncpg.Record] | PoolConnectionProxy[asyncpg.Record],
    ) -> None:
        """统一 JSON 边界：调用者传 Python 对象，连接负责唯一一次编解码。"""
        for type_name in ("json", "jsonb"):
            await conn.set_type_codec(
                type_name,
                schema="pg_catalog",
                encoder=json.dumps,
                decoder=json.loads,
                format="text",
            )

    @staticmethod
    async def _check_schema(pool: asyncpg.Pool) -> None:
        async with pool.acquire() as conn:
            ready = await conn.fetchval(
                f"""
                SELECT EXISTS (
                    SELECT 1 FROM pg_constraint
                    WHERE conrelid = '{_SESSION_TABLE}'::regclass
                      AND conname = 'cog_chat_session_valid_owner' AND convalidated
                ) AND EXISTS (
                    SELECT 1 FROM pg_constraint
                    WHERE conrelid = '{_TURN_TABLE}'::regclass
                      AND conname = 'cog_chat_turn_completed_response' AND convalidated
                )
                """
            )
            if not ready:
                raise RuntimeError("chat_session_schema_not_initialized")
            await conn.execute(
                f"""
                SELECT s.session_id, s.tenant_id, s.user_id, s.symbol, s.title,
                       m.role, m.content, m.steps, m.view_spec, m.grounded,
                       m.evidence_count, m.data_missing_reason, m.request_id,
                       t.request_fingerprint, t.response, t.owner_token,
                       t.lease_acquired_at, t.lease_renewed_at, t.lease_expires_at
                FROM {_SESSION_TABLE} s, {_MESSAGE_TABLE} m, {_TURN_TABLE} t
                WHERE FALSE
                """
            )

    @staticmethod
    async def _expire_turns(conn, session_id: str) -> None:
        """按数据库时间失败过期 attempt，并原子删除该 attempt 的部分消息。"""
        await conn.execute(
            f"""
            WITH expired AS (
                UPDATE {_TURN_TABLE}
                SET status = 'FAILED', updated_at = clock_timestamp()
                WHERE session_id = $1 AND status = 'RUNNING'
                  AND (lease_expires_at IS NULL OR lease_expires_at <= clock_timestamp())
                RETURNING session_id, request_id
            )
            DELETE FROM {_MESSAGE_TABLE} AS m
            USING expired AS e
            WHERE m.session_id = e.session_id AND m.request_id = e.request_id
            """,
            session_id,
        )

    @staticmethod
    def _lease_seconds() -> int:
        return get_settings().agent.agent_turn_lease_seconds

    async def upsert_session(
        self,
        session_id: str,
        symbol: str | None,
        owner: ChatOwner,
        title: str | None = None,
    ) -> bool:
        """仅创建缺失会话并验证归属；拒绝的 turn 不得改写会话元数据。"""
        pool = await self._ensure()
        async with pool.acquire() as conn, conn.transaction():
            await conn.execute(
                f"""
                INSERT INTO {_SESSION_TABLE} (session_id, user_id, symbol, title, tenant_id)
                VALUES ($1, $2, $3, $4, $5)
                ON CONFLICT (session_id) DO NOTHING
                """,
                session_id,
                owner.user_id,
                symbol,
                title,
                owner.tenant_id,
            )
            return bool(
                await conn.fetchval(
                    f"SELECT 1 FROM {_SESSION_TABLE} "
                    f"WHERE session_id = $1 AND user_id = $2 AND tenant_id = $3",
                    session_id,
                    owner.user_id,
                    owner.tenant_id,
                )
            )

    async def update_session_metadata(
        self,
        session_id: str,
        symbol: str | None,
        title: str | None,
        owner: ChatOwner,
        request_id: str,
        owner_token: str,
    ) -> None:
        """仅由仍持有有效 RUNNING lease 的 turn 刷新会话展示元数据。"""
        pool = await self._ensure()
        async with pool.acquire() as conn:
            status = await conn.execute(
                f"""
                UPDATE {_SESSION_TABLE} AS s
                SET symbol = COALESCE($3, s.symbol), title = COALESCE(s.title, $4),
                    updated_at = clock_timestamp()
                WHERE s.session_id = $1 AND s.user_id = $2 AND s.tenant_id = $7
                  AND EXISTS (
                      SELECT 1 FROM {_TURN_TABLE} AS t
                      WHERE t.session_id = s.session_id AND t.request_id = $5
                        AND t.owner_token = $6::uuid AND t.status = 'RUNNING'
                        AND t.lease_expires_at > clock_timestamp()
                  )
                """,
                session_id,
                owner.user_id,
                symbol,
                title,
                request_id,
                owner_token,
                owner.tenant_id,
            )
        if status.split()[-1] != "1":
            raise SessionInvalidatedError("chat_session_or_turn_invalid")

    async def begin_turn(
        self,
        session_id: str,
        request_id: str,
        request_fingerprint: str,
        owner: ChatOwner,
    ) -> TurnClaim:
        """在会话行锁下认领、恢复或复用一个带 fencing token 的 turn。"""
        pool = await self._ensure()
        owner_token = str(uuid.uuid4())
        async with (
            self._release_cancelled_claim(session_id, request_id, owner_token),
            pool.acquire() as conn,
            conn.transaction(),
        ):
            owned = await conn.fetchval(
                f"SELECT 1 FROM {_SESSION_TABLE} "
                f"WHERE session_id = $1 AND user_id = $2 AND tenant_id = $3 FOR UPDATE",
                session_id,
                owner.user_id,
                owner.tenant_id,
            )
            if not owned:
                raise PermissionError("chat_session_not_found")

            await self._expire_turns(conn, session_id)

            existing = await conn.fetchrow(
                f"""
                SELECT status, response, request_fingerprint,
                       GREATEST(1, CEIL(EXTRACT(EPOCH FROM
                           (lease_expires_at - clock_timestamp()))))::integer AS retry_after
                FROM {_TURN_TABLE}
                WHERE session_id = $1 AND request_id = $2
                FOR UPDATE
                """,
                session_id,
                request_id,
            )
            if existing is not None:
                if existing["request_fingerprint"] != request_fingerprint:
                    raise RequestIdConflictError("chat_request_id_conflict")
                if existing["status"] == "COMPLETED":
                    raw = existing["response"]
                    response = (
                        json.loads(raw) if isinstance(raw, str) else (dict(raw) if raw else None)
                    )
                    return TurnClaim("COMPLETED", response=response)
                if existing["status"] == "RUNNING":
                    return TurnClaim(
                        "IN_PROGRESS",
                        retry_after_seconds=int(existing["retry_after"] or 1),
                    )

            active = await conn.fetchrow(
                f"""
                SELECT GREATEST(1, CEIL(EXTRACT(EPOCH FROM
                    (lease_expires_at - clock_timestamp()))))::integer AS retry_after
                FROM {_TURN_TABLE}
                WHERE session_id = $1 AND status = 'RUNNING'
                  AND lease_expires_at > clock_timestamp()
                ORDER BY lease_expires_at ASC
                LIMIT 1
                """,
                session_id,
            )
            if active:
                return TurnClaim(
                    "SESSION_BUSY",
                    retry_after_seconds=int(active["retry_after"] or 1),
                )

            if existing is None:
                await conn.execute(
                    f"""
                    INSERT INTO {_TURN_TABLE} (
                        session_id, request_id, status, request_fingerprint, owner_token,
                        lease_acquired_at, lease_renewed_at, lease_expires_at
                    ) VALUES (
                        $1, $2, 'RUNNING', $3, $4::uuid,
                        clock_timestamp(), clock_timestamp(),
                        clock_timestamp() + ($5::double precision * INTERVAL '1 second')
                    )
                    """,
                    session_id,
                    request_id,
                    request_fingerprint,
                    owner_token,
                    self._lease_seconds(),
                )
            else:
                status = await conn.execute(
                    f"""
                    UPDATE {_TURN_TABLE}
                    SET status = 'RUNNING', response = NULL,
                        request_fingerprint = $3, owner_token = $4::uuid,
                        lease_acquired_at = clock_timestamp(),
                        lease_renewed_at = clock_timestamp(),
                        lease_expires_at = clock_timestamp()
                            + ($5::double precision * INTERVAL '1 second'),
                        updated_at = clock_timestamp()
                    WHERE session_id = $1 AND request_id = $2
                      AND request_fingerprint = $3
                      AND status = 'FAILED'
                    """,
                    session_id,
                    request_id,
                    request_fingerprint,
                    owner_token,
                    self._lease_seconds(),
                )
                if status.split()[-1] != "1":
                    raise RuntimeError("chat_turn_claim_lost")
        return TurnClaim("CLAIMED", owner_token=owner_token)

    @asynccontextmanager
    async def _release_cancelled_claim(
        self, session_id: str, request_id: str, owner_token: str
    ) -> AsyncIterator[None]:
        try:
            yield
        except asyncio.CancelledError:
            # COMMIT 可能已经生效，但调用方尚未收到 fencing token。
            await bounded_shielded_cleanup(
                self.fail_turn(session_id, request_id, owner_token),
                description="Cancelled agent turn claim cleanup",
            )
            raise

    async def renew_turn(self, session_id: str, request_id: str, owner_token: str) -> bool:
        """续租当前 attempt；过期或失主的 token 永远不能复活。"""
        pool = await self._ensure()
        async with pool.acquire() as conn:
            status = await conn.execute(
                f"""
                UPDATE {_TURN_TABLE}
                SET lease_renewed_at = clock_timestamp(),
                    lease_expires_at = clock_timestamp()
                        + ($4::double precision * INTERVAL '1 second'),
                    updated_at = clock_timestamp()
                WHERE session_id = $1 AND request_id = $2
                  AND owner_token = $3::uuid AND status = 'RUNNING'
                  AND lease_expires_at > clock_timestamp()
                """,
                session_id,
                request_id,
                owner_token,
                self._lease_seconds(),
            )
        return status.split()[-1] == "1"

    async def is_turn_owner(self, session_id: str, request_id: str, owner_token: str) -> bool:
        """使用数据库时间确认 fencing token 仍可写入检查点。"""
        pool = await self._ensure()
        async with pool.acquire() as conn:
            return bool(
                await conn.fetchval(
                    f"""
                    SELECT 1 FROM {_TURN_TABLE}
                    WHERE session_id = $1 AND request_id = $2
                      AND owner_token = $3::uuid AND status = 'RUNNING'
                      AND lease_expires_at > clock_timestamp()
                    """,
                    session_id,
                    request_id,
                    owner_token,
                )
            )

    async def complete_turn(
        self,
        session_id: str,
        request_id: str,
        owner_token: str,
        response: dict,
        assistant_content: str,
        *,
        owner: ChatOwner,
        steps: list | None = None,
        view_spec: dict | None = None,
        grounded: bool | None = None,
        evidence_count: int | None = None,
        data_missing_reason: str | None = None,
    ) -> ChatMessage:
        """在同一事务内 fence 所有权、保存终态和 assistant 消息。"""
        pool = await self._ensure()
        message_id = str(uuid.uuid4())
        async with pool.acquire() as conn, conn.transaction():
            owned = await conn.fetchval(
                f"SELECT 1 FROM {_SESSION_TABLE} "
                f"WHERE session_id = $1 AND user_id = $2 AND tenant_id = $3 FOR SHARE",
                session_id,
                owner.user_id,
                owner.tenant_id,
            )
            if not owned:
                raise SessionInvalidatedError("chat_session_or_turn_invalid")
            status = await conn.execute(
                f"""
                UPDATE {_TURN_TABLE}
                SET status = 'COMPLETED', response = $4::jsonb,
                    lease_renewed_at = clock_timestamp(),
                    lease_expires_at = NULL, updated_at = clock_timestamp()
                WHERE session_id = $1 AND request_id = $2
                  AND owner_token = $3::uuid AND status = 'RUNNING'
                  AND lease_expires_at > clock_timestamp()
                """,
                session_id,
                request_id,
                owner_token,
                response,
            )
            if status.split()[-1] != "1":
                raise SessionInvalidatedError("chat_session_or_turn_invalid")
            await conn.execute(
                f"""
                INSERT INTO {_MESSAGE_TABLE} (
                    message_id, session_id, role, content, steps, view_spec,
                    grounded, evidence_count, data_missing_reason, request_id
                ) VALUES ($1, $2, 'assistant', $3, $4::jsonb, $5::jsonb, $6, $7, $8, $9)
                """,
                message_id,
                session_id,
                assistant_content,
                steps,
                view_spec,
                grounded,
                evidence_count,
                data_missing_reason,
                request_id,
            )
        return ChatMessage(
            message_id=message_id,
            role=ChatRole.ASSISTANT,
            content=assistant_content,
        )

    async def fail_turn(self, session_id: str, request_id: str, owner_token: str) -> bool:
        """仅当前 fencing token 可失败 attempt 并原子清理其部分消息。"""
        pool = await self._ensure()
        async with pool.acquire() as conn, conn.transaction():
            released = await conn.fetchval(
                f"""
                WITH failed AS (
                    UPDATE {_TURN_TABLE}
                    SET status = 'FAILED', updated_at = clock_timestamp()
                    WHERE session_id = $1 AND request_id = $2
                      AND owner_token = $3::uuid AND status = 'RUNNING'
                    RETURNING session_id, request_id
                ), cleaned AS (
                    DELETE FROM {_MESSAGE_TABLE} AS m
                    USING failed AS f
                    WHERE m.session_id = f.session_id AND m.request_id = f.request_id
                )
                SELECT 1 FROM failed
                """,
                session_id,
                request_id,
                owner_token,
            )
        return bool(released)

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
        request_id: str | None = None,
        owner_token: str | None = None,
        *,
        owner: ChatOwner,
    ) -> ChatMessage:
        """仅在本人会话及可选 RUNNING claim 仍有效时持久化消息。"""
        pool = await self._ensure()
        message_id = str(uuid.uuid4())
        async with pool.acquire() as conn, conn.transaction():
            owned = await conn.fetchval(
                f"SELECT 1 FROM {_SESSION_TABLE} "
                f"WHERE session_id = $1 AND user_id = $2 AND tenant_id = $3 FOR SHARE",
                session_id,
                owner.user_id,
                owner.tenant_id,
            )
            if not owned:
                raise SessionInvalidatedError("chat_session_or_turn_invalid")
            if request_id is None or owner_token is None:
                raise SessionInvalidatedError("chat_session_or_turn_invalid")
            running = await conn.fetchval(
                f"SELECT 1 FROM {_TURN_TABLE} "
                f"WHERE session_id = $1 AND request_id = $2 "
                f"AND owner_token = $3::uuid AND status = 'RUNNING' "
                f"AND lease_expires_at > clock_timestamp() FOR SHARE",
                session_id,
                request_id,
                owner_token,
            )
            if not running:
                raise SessionInvalidatedError("chat_session_or_turn_invalid")
            status = await conn.execute(
                f"""
                INSERT INTO {_MESSAGE_TABLE} (
                    message_id, session_id, role, content, steps, view_spec,
                    grounded, evidence_count, data_missing_reason, request_id
                )
                VALUES ($1, $2, $3, $4, $5::jsonb, $6::jsonb, $7, $8, $9, $10)
                """,
                message_id,
                session_id,
                role,
                content,
                steps,
                view_spec,
                grounded,
                evidence_count,
                data_missing_reason,
                request_id,
            )
        if status.split()[-1] != "1":
            raise SessionInvalidatedError("chat_session_or_turn_invalid")
        return ChatMessage(message_id=message_id, role=ChatRole(role), content=content)

    async def get_history(
        self,
        session_id: str,
        owner: ChatOwner,
        exclude_request_id: str | None = None,
    ) -> list[ChatMessage]:
        """返回本人会话历史；可排除当前幂等 turn。"""
        pool = await self._ensure()
        async with pool.acquire() as conn:
            rows = await conn.fetch(
                f"""
                SELECT recent.role, recent.content
                FROM (
                    SELECT m.role, m.content, m.created_at, m.message_id
                    FROM {_MESSAGE_TABLE} m
                    WHERE m.session_id = $1
                      AND m.request_id IS DISTINCT FROM $3
                      AND (
                          m.request_id IS NULL OR EXISTS (
                              SELECT 1 FROM {_TURN_TABLE} t
                              WHERE t.session_id = m.session_id
                                AND t.request_id = m.request_id
                                AND t.status = 'COMPLETED'
                          )
                      )
                      AND EXISTS (
                          SELECT 1 FROM {_SESSION_TABLE} s
                          WHERE s.session_id = $1 AND s.user_id = $2 AND s.tenant_id = $4
                      )
                    ORDER BY m.created_at DESC, m.message_id DESC
                    LIMIT {_HISTORY_LIMIT}
                ) recent
                ORDER BY recent.created_at ASC, recent.message_id ASC
                """,
                session_id,
                owner.user_id,
                exclude_request_id,
                owner.tenant_id,
            )
        return [ChatMessage(role=ChatRole(r["role"]), content=r["content"]) for r in rows]

    async def list_sessions(self, owner: ChatOwner) -> list[dict]:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            rows = await conn.fetch(
                f"""
                SELECT s.session_id, s.user_id, s.symbol, s.title, s.created_at, s.updated_at,
                       count(m.message_id) AS message_count
                FROM {_SESSION_TABLE} s
                LEFT JOIN {_MESSAGE_TABLE} m ON m.session_id = s.session_id
                    AND (
                        m.request_id IS NULL OR EXISTS (
                            SELECT 1 FROM {_TURN_TABLE} t
                            WHERE t.session_id = m.session_id
                              AND t.request_id = m.request_id
                              AND t.status = 'COMPLETED'
                        )
                    )
                WHERE s.user_id = $1 AND s.tenant_id = $2
                GROUP BY s.session_id
                ORDER BY s.updated_at DESC
                LIMIT {_SESSION_LIST_LIMIT}
                """,
                owner.user_id,
                owner.tenant_id,
            )
        return [dict(r) for r in rows]

    async def get_messages(self, session_id: str, owner: ChatOwner) -> list[dict]:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            owned = await conn.fetchval(
                f"SELECT 1 FROM {_SESSION_TABLE} "
                f"WHERE session_id = $1 AND user_id = $2 AND tenant_id = $3",
                session_id,
                owner.user_id,
                owner.tenant_id,
            )
            if not owned:
                return []
            rows = await conn.fetch(
                f"""
                SELECT recent.message_id, recent.session_id, recent.role, recent.content,
                       recent.steps, recent.view_spec, recent.grounded, recent.evidence_count,
                       recent.data_missing_reason, recent.created_at,
                       recent.is_template_fallback, recent.fallback_reason
                FROM (
                    SELECT m.message_id, m.session_id, m.role, m.content, m.steps, m.view_spec,
                           m.grounded, m.evidence_count, m.data_missing_reason, m.created_at,
                           CASE WHEN m.role = 'assistant' AND t.response->>'schemaVersion' = '1'
                                THEN t.response->'response'->'isTemplateFallback'
                           END AS is_template_fallback,
                           CASE WHEN m.role = 'assistant' AND t.response->>'schemaVersion' = '1'
                                THEN t.response->'response'->>'fallbackReason'
                           END AS fallback_reason
                    FROM {_MESSAGE_TABLE} m
                    LEFT JOIN {_TURN_TABLE} t ON t.session_id = m.session_id
                        AND t.request_id = m.request_id AND t.status = 'COMPLETED'
                    WHERE m.session_id = $1
                      AND (
                          m.request_id IS NULL OR EXISTS (
                              SELECT 1 FROM {_TURN_TABLE} t
                              WHERE t.session_id = m.session_id
                                AND t.request_id = m.request_id
                                AND t.status = 'COMPLETED'
                          )
                      )
                      AND EXISTS (
                          SELECT 1 FROM {_SESSION_TABLE} s
                          WHERE s.session_id = $1 AND s.user_id = $2 AND s.tenant_id = $3
                      )
                    ORDER BY m.created_at DESC, m.message_id DESC
                    LIMIT {_MESSAGE_LIST_LIMIT}
                ) recent
                ORDER BY recent.created_at ASC, recent.message_id ASC
                """,
                session_id,
                owner.user_id,
                owner.tenant_id,
            )
        out: list[dict] = []
        for r in rows:
            d = dict(r)
            # asyncpg 默认将 JSONB 返回为文本；仅接受原始布尔值，不猜测旧记录。
            fallback = d.get("is_template_fallback")
            if isinstance(fallback, str):
                fallback = json.loads(fallback)
            d["is_template_fallback"] = fallback if isinstance(fallback, bool) else None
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

    async def delete_session(self, session_id: str, owner: ChatOwner) -> bool:
        pool = await self._ensure()
        async with pool.acquire() as conn, conn.transaction():
            # 锁定会话行使 begin_turn 的 FOR SHARE 与删除互斥；同一事务内检查活动 claim。
            owned = await conn.fetchval(
                f"SELECT 1 FROM {_SESSION_TABLE} "
                f"WHERE session_id = $1 AND user_id = $2 AND tenant_id = $3 FOR UPDATE",
                session_id,
                owner.user_id,
                owner.tenant_id,
            )
            if not owned:
                return False
            await self._expire_turns(conn, session_id)
            running = await conn.fetchval(
                f"SELECT 1 FROM {_TURN_TABLE} WHERE session_id = $1 "
                f"AND status = 'RUNNING' AND lease_expires_at > clock_timestamp() LIMIT 1",
                session_id,
            )
            if running:
                raise SessionTurnConflictError("chat_session_has_running_turn")
            await conn.execute(f"DELETE FROM {_MESSAGE_TABLE} WHERE session_id = $1", session_id)
            await conn.execute(f"DELETE FROM {_TURN_TABLE} WHERE session_id = $1", session_id)
            status = await conn.execute(
                f"DELETE FROM {_SESSION_TABLE} WHERE session_id = $1", session_id
            )
        return status.split()[-1] != "0"

    async def purge_expired_sessions(self, retention_days: int) -> int:
        """清理长期未更新且没有活动 turn 的会话，返回删除数量。"""
        if retention_days < 1:
            raise ValueError("retention_days must be positive")
        pool = await self._ensure()
        async with pool.acquire() as conn, conn.transaction():
            predicate = f"""
                s.updated_at < clock_timestamp() - ($1::int * INTERVAL '1 day')
                AND NOT EXISTS (
                    SELECT 1 FROM {_TURN_TABLE} t
                    WHERE t.session_id = s.session_id
                      AND t.status = 'RUNNING'
                      AND t.lease_expires_at > clock_timestamp()
                )
            """
            await conn.execute(
                f"DELETE FROM {_MESSAGE_TABLE} m USING {_SESSION_TABLE} s "
                f"WHERE m.session_id = s.session_id AND {predicate}",
                retention_days,
            )
            await conn.execute(
                f"DELETE FROM {_TURN_TABLE} t USING {_SESSION_TABLE} s "
                f"WHERE t.session_id = s.session_id AND {predicate}",
                retention_days,
            )
            status = await conn.execute(
                f"DELETE FROM {_SESSION_TABLE} s WHERE {predicate}",
                retention_days,
            )
        return int(status.split()[-1])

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
