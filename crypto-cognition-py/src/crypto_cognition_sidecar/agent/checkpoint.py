"""带 fencing 的 LangGraph PostgreSQL 检查点。

检查点只保存可序列化的 Agent 状态，且每次写入都在绑定的 PostgreSQL
连接和事务内重新确认当前 turn 的 owner token。连接池不会被委托给官方
Saver，以免租约检查和检查点写入落到不同连接。

``setup`` 是检查点表的迁移命令职责；应用启动不会为检查点执行 DDL。运行用户只需要对
``ai_checkpoint`` 和 ``public.cog_chat_turn`` 的最小权限。会话兼容列迁移由
``session_store`` 单独管理，失败时只关闭持久对话能力。
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Awaitable, Callable
from contextlib import asynccontextmanager

from psycopg import AsyncConnection
from psycopg.rows import DictRow, dict_row

try:
    from psycopg_pool import AsyncConnectionPool
except ImportError:  # pragma: no cover - 源码检查时可能未安装可选运行依赖
    AsyncConnectionPool = None  # type: ignore[assignment,misc]

from crypto_cognition_sidecar.config import get_settings

_CHECKPOINTER_IMPORT_ERROR: ImportError | None
try:
    from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver
except ImportError as exc:  # pragma: no cover - pyproject 已固定该依赖，源码检查可暂缺
    AsyncPostgresSaver = None  # type: ignore[assignment,misc]
    _CHECKPOINTER_IMPORT_ERROR = exc
else:
    _CHECKPOINTER_IMPORT_ERROR = None


CHECKPOINT_SCHEMA = "ai_checkpoint"
CHECKPOINT_SEARCH_PATH_SQL = "SET search_path TO ai_checkpoint, public"
_RUN_LEASE_QUERY = """
SELECT 1
FROM public.cog_chat_turn
WHERE session_id = %s AND request_id = %s
  AND owner_token = %s::uuid
  AND status = 'RUNNING'
  AND lease_expires_at > clock_timestamp()
"""


class CheckpointUnavailableError(RuntimeError):
    """检查点依赖未配置或不可用。"""


LeaseVerifier = Callable[[AsyncConnection[DictRow]], Awaitable[bool]]


if AsyncPostgresSaver is not None:

    class FencedPostgresSaver(AsyncPostgresSaver):
        """将官方 Saver 绑定到单连接并在写入前执行 fencing。"""

        def __init__(self, conn: AsyncConnection[DictRow], verify_lease: LeaseVerifier) -> None:
            super().__init__(conn)
            self._connection = conn
            self._verify_lease = verify_lease
            self._bound = False

        @asynccontextmanager
        async def _cursor(self, *, pipeline: bool = False):
            """不创建内部事务，让调用方的 fencing 事务包住所有 SQL。"""
            del pipeline
            async with self.lock:
                async with self._connection.cursor(binary=True, row_factory=dict_row) as cursor:
                    yield cursor

        async def _assert_lease(self) -> None:
            if not self._bound or not await self._verify_lease(self._connection):
                raise CheckpointUnavailableError("chat_turn_lease_lost")

        async def aput(self, config, checkpoint, metadata, new_versions):
            async with self._connection.transaction():
                await self._assert_lease()
                return await super().aput(config, checkpoint, metadata, new_versions)

        async def aput_writes(self, config, writes, task_id, task_path=""):
            async with self._connection.transaction():
                await self._assert_lease()
                return await super().aput_writes(config, writes, task_id, task_path)

        def bind(self) -> FencedPostgresSaver:
            self._bound = True
            return self


class AgentCheckpointManager:
    """独立的小连接池；默认最多两个连接，避免挤占业务连接。"""

    def __init__(self) -> None:
        self._pool: AsyncConnectionPool[AsyncConnection[DictRow]] | None = None

    @property
    def available(self) -> bool:
        return self._pool is not None and AsyncPostgresSaver is not None

    async def initialize(self) -> None:
        if AsyncPostgresSaver is None or AsyncConnectionPool is None:
            raise CheckpointUnavailableError(
                "langgraph_postgres_dependency_missing"
            ) from _CHECKPOINTER_IMPORT_ERROR
        if self._pool is not None:
            return
        settings = get_settings().postgres
        pool: AsyncConnectionPool[AsyncConnection[DictRow]] = AsyncConnectionPool(
            conninfo=settings.dsn,
            kwargs={"autocommit": True, "row_factory": dict_row},
            min_size=1,
            max_size=2,
            open=False,
            configure=self._configure_connection,
            name="cognition-agent-checkpoints",
        )
        try:
            await pool.open(wait=True)
        except BaseException:
            await pool.close()
            raise
        self._pool = pool

    @staticmethod
    async def _configure_connection(conn: AsyncConnection[DictRow]) -> None:
        await conn.execute(CHECKPOINT_SEARCH_PATH_SQL)
        await conn.execute("SET statement_timeout = '2000ms'")
        await conn.execute("SET lock_timeout = '1000ms'")

    async def close(self) -> None:
        if self._pool is not None:
            await self._pool.close()
            self._pool = None

    @asynccontextmanager
    async def saver(
        self,
        verify_lease: LeaseVerifier,
    ) -> AsyncIterator[FencedPostgresSaver]:
        """借出一个绑定连接；离开上下文后检查点连接立即归还。"""
        if self._pool is None:
            raise CheckpointUnavailableError("agent_checkpoint_not_initialized")
        async with self._pool.connection() as conn:
            saver = FencedPostgresSaver(conn, verify_lease).bind()
            yield saver

    async def setup(self) -> None:
        """仅供独立迁移命令调用，创建专用 schema 和官方表。"""
        settings = get_settings().postgres
        async with await AsyncConnection.connect(
            settings.dsn, autocommit=True, row_factory=dict_row
        ) as conn:
            await conn.execute(f"CREATE SCHEMA IF NOT EXISTS {CHECKPOINT_SCHEMA}")
            await self._configure_connection(conn)
            if AsyncPostgresSaver is None:
                raise CheckpointUnavailableError(
                    "langgraph_postgres_dependency_missing"
                ) from _CHECKPOINTER_IMPORT_ERROR
            await AsyncPostgresSaver(conn).setup()


def postgres_lease_verifier(
    session_id: str,
    request_id: str,
    owner_token: str,
) -> LeaseVerifier:
    """在检查点连接上确认当前 turn 的 fencing token。

    查询与官方 Saver 的 checkpoint upsert 共用同一条连接和外层事务，
    避免“另一条连接刚确认、写入连接随后才落库”的竞态窗口。
    """

    async def verify(conn: AsyncConnection[DictRow]) -> bool:
        async with conn.cursor() as cursor:
            await cursor.execute(
                _RUN_LEASE_QUERY,
                (session_id, request_id, owner_token),
            )
            return await cursor.fetchone() is not None

    return verify


_manager: AgentCheckpointManager | None = None


def get_agent_checkpoint_manager() -> AgentCheckpointManager:
    global _manager
    if _manager is None:
        _manager = AgentCheckpointManager()
    return _manager


async def _run_setup() -> None:
    await AgentCheckpointManager().setup()


if __name__ == "__main__":  # pragma: no cover - 独立迁移入口
    import asyncio

    asyncio.run(_run_setup())
