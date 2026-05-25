"""PgVectorClient — asyncpg + pgvector 异步客户端

表 schema 与 Java PgvectorClient + DDL 严格对齐，物理位置：
    docker/postgres/init/01-case-library.sql (postgres 首次启动自动执行)

字段：
    case_id VARCHAR(64) PRIMARY KEY,
    symbol VARCHAR(16) NOT NULL,
    trigger_time TIMESTAMP NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    message TEXT,
    feature_vector vector(30) NOT NULL,
    post_return_30m DECIMAL(12,6),
    post_return_2h  DECIMAL(12,6),
    max_drawdown_30m DECIMAL(12,6),
    max_drawdown_2h  DECIMAL(12,6),
    status VARCHAR(20) DEFAULT 'PENDING' NOT NULL,
    error_message TEXT,
    created_at TIMESTAMP,
    updated_at TIMESTAMP
"""
from __future__ import annotations

import logging
import uuid
from datetime import datetime
from decimal import Decimal
from typing import Any, Optional

import asyncpg

from app.settings import get_settings

logger = logging.getLogger("app.caselib.pg_client")

TABLE_NAME = "cog_case_library"


def vec_to_pg(vec: list[float]) -> str:
    """pgvector 文本表示：'[0.1,0.2,...]'"""
    return "[" + ",".join(f"{x:.6f}" for x in vec) + "]"


def _to_decimal(v: Optional[float]) -> Optional[Decimal]:
    return None if v is None else Decimal(str(v))


def _from_decimal(v: Any) -> Optional[float]:
    if v is None:
        return None
    return float(v) if isinstance(v, Decimal) else float(v)


class PgVectorClient:
    """与 Java PgvectorClient 共享同一物理表 cog_case_library。"""

    def __init__(self) -> None:
        self._pool: Optional[asyncpg.Pool] = None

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
        return self._pool

    async def insert_case(
        self,
        symbol: str,
        event_type: str,
        feature_vec: list[float],
        message: Optional[str] = None,
        trigger_time: Optional[datetime] = None,
        case_id: Optional[str] = None,
    ) -> str:
        """插入一条案例（PENDING 状态，等待 cron 回标）。case_id 冲突时跳过。"""
        pool = await self._ensure()
        cid = case_id or str(uuid.uuid4())
        async with pool.acquire() as conn:
            await conn.execute(
                f"""
                INSERT INTO {TABLE_NAME}
                  (case_id, symbol, trigger_time, event_type, message, feature_vector, status)
                VALUES ($1, $2, $3, $4, $5, $6::vector, 'PENDING')
                ON CONFLICT (case_id) DO NOTHING
                """,
                cid,
                symbol,
                trigger_time or datetime.utcnow(),
                event_type,
                message,
                vec_to_pg(feature_vec),
            )
        return cid

    async def recall_top_k(
        self,
        query_vec: list[float],
        k: int = 5,
        symbol_filter: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        """基于 cosine 距离的 top-K 召回。similarity = 1 - cosine_distance ∈ [0,1]。"""
        pool = await self._ensure()
        params: list[Any] = [vec_to_pg(query_vec), k]
        where = ""
        if symbol_filter:
            where = " WHERE symbol = $3"
            params.append(symbol_filter)
        sql = f"""
            SELECT case_id, symbol, trigger_time, event_type, message,
                   post_return_30m, post_return_2h,
                   max_drawdown_30m, max_drawdown_2h,
                   status, created_at,
                   1 - (feature_vector <=> $1::vector) AS similarity
            FROM {TABLE_NAME}
            {where}
            ORDER BY feature_vector <=> $1::vector
            LIMIT $2
        """
        async with pool.acquire() as conn:
            rows = await conn.fetch(sql, *params)
        return [self._row_to_dict(r) for r in rows]

    async def backfill_outcomes(
        self,
        case_id: str,
        post_return_30m: Optional[float] = None,
        post_return_2h: Optional[float] = None,
        max_drawdown_30m: Optional[float] = None,
        max_drawdown_2h: Optional[float] = None,
        new_status: str = "COMPLETED",
    ) -> bool:
        """回填走势标签。任一 outcome 字段为 None 时保留原值。"""
        pool = await self._ensure()
        async with pool.acquire() as conn:
            result = await conn.execute(
                f"""
                UPDATE {TABLE_NAME}
                SET post_return_30m  = COALESCE($2, post_return_30m),
                    post_return_2h   = COALESCE($3, post_return_2h),
                    max_drawdown_30m = COALESCE($4, max_drawdown_30m),
                    max_drawdown_2h  = COALESCE($5, max_drawdown_2h),
                    status           = $6,
                    updated_at       = CURRENT_TIMESTAMP
                WHERE case_id = $1
                """,
                case_id,
                _to_decimal(post_return_30m),
                _to_decimal(post_return_2h),
                _to_decimal(max_drawdown_30m),
                _to_decimal(max_drawdown_2h),
                new_status,
            )
        return result.startswith("UPDATE 1")

    async def mark_failed(self, case_id: str, error_message: str) -> bool:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            result = await conn.execute(
                f"""
                UPDATE {TABLE_NAME}
                SET status = 'FAILED', error_message = $2, updated_at = CURRENT_TIMESTAMP
                WHERE case_id = $1
                """,
                case_id,
                error_message,
            )
        return result.startswith("UPDATE 1")

    async def count(self, symbol_filter: Optional[str] = None) -> int:
        pool = await self._ensure()
        async with pool.acquire() as conn:
            if symbol_filter:
                v = await conn.fetchval(
                    f"SELECT count(*) FROM {TABLE_NAME} WHERE symbol = $1", symbol_filter
                )
            else:
                v = await conn.fetchval(f"SELECT count(*) FROM {TABLE_NAME}")
        return int(v or 0)

    async def close(self) -> None:
        if self._pool is not None:
            await self._pool.close()
            self._pool = None

    @staticmethod
    def _row_to_dict(r: asyncpg.Record) -> dict[str, Any]:
        return {
            "case_id": r["case_id"],
            "symbol": r["symbol"],
            "trigger_time": r["trigger_time"].isoformat() if r["trigger_time"] else None,
            "event_type": r["event_type"],
            "message": r["message"],
            "post_return_30m": _from_decimal(r["post_return_30m"]),
            "post_return_2h": _from_decimal(r["post_return_2h"]),
            "max_drawdown_30m": _from_decimal(r["max_drawdown_30m"]),
            "max_drawdown_2h": _from_decimal(r["max_drawdown_2h"]),
            "status": r["status"],
            "created_at": r["created_at"].isoformat() if r["created_at"] else None,
            "similarity": float(r["similarity"]),
        }


_singleton: Optional[PgVectorClient] = None


def get_pg_client() -> PgVectorClient:
    global _singleton
    if _singleton is None:
        _singleton = PgVectorClient()
    return _singleton
