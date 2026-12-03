"""Chat 会话持久化 — asyncpg

Python 接管后，对话状态（会话 / 消息 / 调查步骤）由 Python 认知 Sidecar
**独占拥有**，api-service 仅作网关转发。数据库结构通过启动期的幂等兼容迁移保持可用；
生产环境应在发布前运行独立迁移，迁移失败时持久 Agent 拒绝接单。
该库与案例库 cog_case_library 同库（crypto_analysis / pgvector）。
"""

from __future__ import annotations

import asyncio
import json
import logging
import uuid
from collections.abc import AsyncIterator, Awaitable
from contextlib import AsyncExitStack, asynccontextmanager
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
_LEGACY_STEP_TABLE = "cog_chat_step"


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
        """创建连接池并在服务接流量前完成幂等 schema/index 迁移。"""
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
                await self._init_tables(pool)
                await self._init_indexes(pool)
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
    async def _init_tables(pool: asyncpg.Pool) -> None:
        async with pool.acquire() as conn, AsyncExitStack() as stack:
            # 外部集成测试可能注入未经过 initialize() 创建的连接池；
            # 在读取 JSONB 前仍需配置当前连接。
            await ChatSessionStore._configure_connection(conn)
            await stack.enter_async_context(conn.transaction())
            await conn.execute("SELECT pg_advisory_xact_lock($1)", 0x434F475F43484154)
            # 旧 Java Agent 时代的 cog_chat_message 使用 sender/view_spec 列；
            # Python 接管后改用 role/steps。必须执行保留数据的原位迁移，启动过程严禁删表。
            legacy = await conn.fetchval(
                """
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = $1 AND column_name = 'sender'
                LIMIT 1
                """,
                _MESSAGE_TABLE,
            )
            has_role = await conn.fetchval(
                """
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = $1 AND column_name = 'role'
                LIMIT 1
                """,
                _MESSAGE_TABLE,
            )
            role_nullable = await conn.fetchval(
                """
                SELECT is_nullable FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = $1 AND column_name = 'role'
                LIMIT 1
                """,
                _MESSAGE_TABLE,
            )
            sender_nullable = await conn.fetchval(
                """
                SELECT is_nullable FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = $1 AND column_name = 'sender'
                LIMIT 1
                """,
                _MESSAGE_TABLE,
            )
            if legacy and (not has_role or role_nullable == "YES" or sender_nullable == "NO"):
                logger.warning(
                    "检测到 legacy chat 表结构（sender/view_spec），执行无损 role/steps 迁移"
                )
                await conn.execute(
                    f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS role VARCHAR(16)"
                )
                await conn.execute(
                    f"""
                    UPDATE {_MESSAGE_TABLE}
                    SET role = CASE
                        WHEN lower(sender) IN ('user', 'assistant', 'system', 'tool')
                            THEN lower(sender)
                        ELSE 'assistant'
                    END
                    WHERE role IS NULL
                    """
                )
                await conn.execute(f"ALTER TABLE {_MESSAGE_TABLE} ALTER COLUMN role SET NOT NULL")
                await conn.execute(
                    f"ALTER TABLE {_MESSAGE_TABLE} ALTER COLUMN sender DROP NOT NULL"
                )
            await conn.execute(
                f"""
                CREATE TABLE IF NOT EXISTS {_SESSION_TABLE} (
                    session_id VARCHAR(64) PRIMARY KEY,
                    tenant_id  BIGINT,
                    user_id    BIGINT,
                    symbol     VARCHAR(32),
                    title      TEXT,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                )
                """
            )
            await conn.execute(
                f"ALTER TABLE {_SESSION_TABLE} ADD COLUMN IF NOT EXISTS user_id BIGINT"
            )
            await conn.execute(
                f"ALTER TABLE {_SESSION_TABLE} ADD COLUMN IF NOT EXISTS tenant_id BIGINT"
            )
            await conn.execute(
                f"ALTER TABLE {_SESSION_TABLE} ADD COLUMN IF NOT EXISTS symbol VARCHAR(32)"
            )
            await conn.execute(f"ALTER TABLE {_SESSION_TABLE} ADD COLUMN IF NOT EXISTS title TEXT")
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
            await conn.execute(f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS steps JSONB")
            await conn.execute(
                f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS view_spec JSONB"
            )
            view_spec_type = await conn.fetchval(
                """
                SELECT data_type FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = $1 AND column_name = 'view_spec'
                LIMIT 1
                """,
                _MESSAGE_TABLE,
            )
            if view_spec_type and view_spec_type != "jsonb":
                await conn.execute(
                    f"""
                    ALTER TABLE {_MESSAGE_TABLE} ALTER COLUMN view_spec TYPE JSONB
                    USING CASE
                        WHEN view_spec IS NULL OR btrim(view_spec::text) = '' THEN NULL
                        WHEN pg_input_is_valid(view_spec::text, 'jsonb') THEN view_spec::text::jsonb
                        ELSE jsonb_build_object('legacyValue', view_spec::text)
                    END
                    """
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
                f"ALTER TABLE {_MESSAGE_TABLE} ADD COLUMN IF NOT EXISTS request_id VARCHAR(64)"
            )

            legacy_steps = await conn.fetchval("SELECT to_regclass($1)", _LEGACY_STEP_TABLE)
            if legacy_steps is not None:
                orphan_steps = await conn.fetchval(
                    f"""
                    SELECT count(*)
                    FROM {_LEGACY_STEP_TABLE} AS s
                    LEFT JOIN {_MESSAGE_TABLE} AS m ON m.message_id = s.message_id
                    WHERE m.message_id IS NULL
                    """
                )
                if orphan_steps:
                    # 脏数据不应阻断整个 Sidecar 启动：先按原字段归档，再从旧表移除，
                    # 保留人工恢复所需的全部内容，同时避免每次启动重复扫描同一批孤儿行。
                    await conn.execute(
                        f"""
                        CREATE TABLE IF NOT EXISTS {_LEGACY_STEP_TABLE}_orphan_archive (
                            session_id VARCHAR(64) NOT NULL,
                            message_id VARCHAR(64) NOT NULL,
                            step_number INTEGER NOT NULL,
                            thought TEXT,
                            action VARCHAR(128),
                            action_input TEXT,
                            observation TEXT,
                            duration_ms BIGINT,
                            created_at TIMESTAMPTZ,
                            quarantined_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
                            PRIMARY KEY (message_id, step_number)
                        )
                        """
                    )
                    await conn.execute(
                        f"""
                        INSERT INTO {_LEGACY_STEP_TABLE}_orphan_archive
                            (session_id, message_id, step_number, thought, action,
                             action_input, observation, duration_ms, created_at)
                        SELECT s.session_id, s.message_id, s.step_number, s.thought, s.action,
                               s.action_input, s.observation, s.duration_ms, s.created_at
                        FROM {_LEGACY_STEP_TABLE} AS s
                        LEFT JOIN {_MESSAGE_TABLE} AS m ON m.message_id = s.message_id
                        WHERE m.message_id IS NULL
                        ON CONFLICT (message_id, step_number) DO NOTHING
                        """
                    )
                    await conn.execute(
                        f"""
                        DELETE FROM {_LEGACY_STEP_TABLE} AS s
                        WHERE NOT EXISTS (
                            SELECT 1
                            FROM {_MESSAGE_TABLE} AS m
                            WHERE m.message_id = s.message_id
                        )
                        """
                    )
                    logger.error(
                        "检测到 %s 条无关联消息的 legacy chat step，已归档到 %s",
                        orphan_steps,
                        f"{_LEGACY_STEP_TABLE}_orphan_archive",
                    )
                await conn.execute(
                    f"""
                    WITH migrated AS (
                        SELECT
                            s.message_id,
                            jsonb_agg(
                                jsonb_build_object(
                                    'stepIndex', s.step_number,
                                    'thought', s.thought,
                                    'actionName', s.action,
                                    'actionInput', CASE
                                        WHEN s.action_input IS NULL THEN NULL
                                        WHEN pg_input_is_valid(s.action_input, 'jsonb') THEN
                                            CASE
                                                WHEN jsonb_typeof(s.action_input::jsonb) = 'object'
                                                    THEN s.action_input::jsonb
                                                ELSE jsonb_build_object(
                                                    'legacyValue', s.action_input
                                                )
                                            END
                                        ELSE jsonb_build_object('legacyValue', s.action_input)
                                    END,
                                    'observation', to_jsonb(s.observation),
                                    'isFinal', false,
                                    'latencyMs', COALESCE(s.duration_ms, 0)
                                )
                                ORDER BY s.step_number
                            ) AS legacy_steps
                        FROM {_LEGACY_STEP_TABLE} AS s
                        GROUP BY s.message_id
                    ), normalized AS (
                        SELECT
                            m.message_id,
                            CASE
                                WHEN m.steps IS NULL THEN '[]'::jsonb
                                WHEN jsonb_typeof(m.steps) = 'array' THEN m.steps
                                ELSE jsonb_build_array(m.steps)
                            END AS existing_steps,
                            migrated.legacy_steps
                        FROM {_MESSAGE_TABLE} AS m
                        JOIN migrated ON migrated.message_id = m.message_id
                    ), merged AS (
                        SELECT
                            message_id,
                            existing_steps || COALESCE(
                                (
                                    SELECT jsonb_agg(step ORDER BY (step->>'stepIndex')::integer)
                                    FROM jsonb_array_elements(legacy_steps) AS step
                                    WHERE NOT EXISTS (
                                        SELECT 1
                                        FROM jsonb_array_elements(existing_steps) AS existing
                                        WHERE existing->>'stepIndex' = step->>'stepIndex'
                                    )
                                ),
                                '[]'::jsonb
                            ) AS merged_steps
                        FROM normalized
                    )
                    UPDATE {_MESSAGE_TABLE} AS m
                    SET steps = merged.merged_steps
                    FROM merged
                    WHERE m.message_id = merged.message_id
                    """
                )
                logger.warning(
                    "legacy cog_chat_step 已无损并入 cog_chat_message.steps，保留旧表供独立迁移清理"
                )

            await conn.execute(
                f"""
                CREATE TABLE IF NOT EXISTS {_TURN_TABLE} (
                    session_id VARCHAR(64) NOT NULL,
                    request_id VARCHAR(64) NOT NULL,
                    status VARCHAR(16) NOT NULL,
                    response JSONB,
                    request_fingerprint VARCHAR(64),
                    owner_token UUID,
                    lease_acquired_at TIMESTAMPTZ,
                    lease_renewed_at TIMESTAMPTZ,
                    lease_expires_at TIMESTAMPTZ,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    PRIMARY KEY (session_id, request_id)
                )
                """
            )
            for definition in (
                "request_fingerprint VARCHAR(64)",
                "owner_token UUID",
                "lease_acquired_at TIMESTAMPTZ",
                "lease_renewed_at TIMESTAMPTZ",
                "lease_expires_at TIMESTAMPTZ",
            ):
                await conn.execute(
                    f"ALTER TABLE {_TURN_TABLE} ADD COLUMN IF NOT EXISTS {definition}"
                )
            invalid_completed = await conn.fetchval(
                f"""
                SELECT count(*) FROM {_TURN_TABLE}
                WHERE status = 'COMPLETED' AND response IS NULL
                """
            )
            if invalid_completed:
                raise RuntimeError("completed_chat_turn_has_no_response")
            # 旧写入先 dumps、连接再编码，导致 JSONB 存成字符串。
            # 在同一事务中还原已知格式；无效 JSON 会回滚并阻止接流量，不丢弃证据。
            for table, column in (
                (_TURN_TABLE, "response"),
                (_MESSAGE_TABLE, "steps"),
                (_MESSAGE_TABLE, "view_spec"),
            ):
                await conn.execute(
                    f"UPDATE {table} SET {column} = ({column} #>> '{{}}')::jsonb "
                    f"WHERE jsonb_typeof({column}) = 'string'"
                )
            # 旧启动逻辑可能又把编码后的完整信封包进 response，恢复原信封。
            await conn.execute(
                f"""
                UPDATE {_TURN_TABLE}
                SET response = CASE
                    WHEN (response->>'response')::jsonb->>'schemaVersion' = '1'
                    THEN (response->>'response')::jsonb
                    ELSE jsonb_set(response, '{{response}}', (response->>'response')::jsonb)
                END
                WHERE response->>'schemaVersion' = '1'
                  AND jsonb_typeof(response->'response') = 'string'
                """
            )
            await conn.execute(
                f"""
                UPDATE {_TURN_TABLE}
                SET response = jsonb_build_object(
                    'schemaVersion', 1,
                    'response', response
                )
                WHERE status = 'COMPLETED' AND response IS NOT NULL
                  AND jsonb_typeof(response) = 'object'
                  AND NOT (response ? 'schemaVersion')
                """
            )
            await ChatSessionStore._enforce_tenant_ownership(conn)
        logger.info("Chat 会话持久化表 DDL 初始化完成")

    @staticmethod
    async def _enforce_tenant_ownership(conn: PoolConnectionProxy[asyncpg.Record]) -> None:
        enforced = await conn.fetchval(
            "SELECT attnotnull FROM pg_attribute WHERE attrelid = $1::text::regclass AND attname = 'tenant_id'",
            _SESSION_TABLE,
        )
        if enforced:
            return
        valid_owner = "s.tenant_id > 0 AND s.user_id > 0"
        if await conn.fetchval("SELECT to_regclass($1)", _LEGACY_STEP_TABLE) is not None:
            await conn.execute(
                f"DELETE FROM {_LEGACY_STEP_TABLE} AS child WHERE NOT EXISTS ("
                f"SELECT 1 FROM {_SESSION_TABLE} s WHERE s.session_id = child.session_id AND {valid_owner})"
            )
        for table in (_MESSAGE_TABLE, _TURN_TABLE):
            await conn.execute(
                f"DELETE FROM {table} AS child WHERE NOT EXISTS ("
                f"SELECT 1 FROM {_SESSION_TABLE} s WHERE s.session_id = child.session_id AND {valid_owner})"
            )
        deleted = await conn.execute(
            f"DELETE FROM {_SESSION_TABLE} AS s WHERE ({valid_owner}) IS NOT TRUE"
        )
        await conn.execute(
            f"ALTER TABLE {_SESSION_TABLE} ALTER COLUMN tenant_id SET NOT NULL, "
            "ALTER COLUMN user_id SET NOT NULL, "
            "ADD CONSTRAINT cog_chat_session_valid_owner CHECK (tenant_id > 0 AND user_id > 0)"
        )
        logger.info("会话租户迁移已清理缺少有效归属的会话: %s", deleted)

    @staticmethod
    async def _init_indexes(pool: asyncpg.Pool) -> None:
        """在事务外并发构建索引，避免滚动启动阻塞会话 DML。"""
        definitions = (
            (
                f"idx_{_SESSION_TABLE}_owner",
                f"ON {_SESSION_TABLE}(tenant_id, user_id, updated_at DESC)",
            ),
            (
                f"idx_{_MESSAGE_TABLE}_session",
                f"ON {_MESSAGE_TABLE}(session_id, created_at)",
            ),
            (
                f"idx_{_MESSAGE_TABLE}_session_request",
                f"ON {_MESSAGE_TABLE}(session_id, request_id) WHERE request_id IS NOT NULL",
            ),
            (
                f"idx_{_TURN_TABLE}_lease",
                f"ON {_TURN_TABLE}(session_id, status, lease_expires_at)",
            ),
        )
        advisory_key = 0x434F475F494E4458
        async with pool.acquire() as conn:
            # 阻塞式 pg_advisory_lock 在等待时会保留活动虚拟事务，持锁方的
            # CREATE INDEX CONCURRENTLY 又会等待该事务，最终被 PostgreSQL 判定为死锁。
            # 改用 try-lock 轮询，保证并发建索引检查活动事务前，未取到锁的语句已经结束。
            deadline = asyncio.get_running_loop().time() + 60.0
            while not await conn.fetchval("SELECT pg_try_advisory_lock($1)", advisory_key):
                if asyncio.get_running_loop().time() >= deadline:
                    raise TimeoutError("chat_index_migration_lock_timeout")
                await asyncio.sleep(0.05)
            try:
                for name, columns in definitions:
                    valid = await conn.fetchval(
                        """
                        SELECT i.indisvalid
                        FROM pg_index AS i
                        WHERE i.indexrelid = to_regclass($1)
                        """,
                        name,
                    )
                    if valid is False:
                        await conn.execute(f"DROP INDEX CONCURRENTLY IF EXISTS {name}")
                    await conn.execute(f"CREATE INDEX CONCURRENTLY IF NOT EXISTS {name} {columns}")
            finally:
                await conn.execute("SELECT pg_advisory_unlock($1)", advisory_key)
        logger.info("Chat 会话持久化索引初始化完成")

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
                existing_fingerprint = existing["request_fingerprint"]
                if existing_fingerprint is None and existing["status"] != "FAILED":
                    raise RequestIdConflictError("chat_request_id_legacy_conflict")
                if existing_fingerprint is not None and existing_fingerprint != request_fingerprint:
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
                      AND (request_fingerprint = $3 OR request_fingerprint IS NULL)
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
