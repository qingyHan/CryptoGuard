"""Case Library 路由

与物理表 `cog_case_library` 对齐的 REST API：
- POST /index    —— 索引一个新案例（特征向量入库）
- POST /recall   —— Top-K 近邻召回
- POST /backfill —— 写回事件 30m / 2h 的实际回报与最大回撤，更新状态

DTO 字段命名遵循 alias_generator=to_camel，方便 Java/前端用 camelCase 传参；
内部仍使用 snake_case 字段名。
"""
from __future__ import annotations

import logging
from datetime import datetime
from typing import Any, Optional

from fastapi import APIRouter
from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

from app.caselib import get_case_library_service

logger = logging.getLogger("app.routers.caselib")
router = APIRouter(prefix="/api/v1/cognition/caselib", tags=["caselib"])


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class IndexCaseRequest(_Base):
    """与 cog_case_library 行结构对齐的索引请求"""

    symbol: str
    event_type: str
    feature_dict: dict[str, Any] = Field(default_factory=dict)
    # 可选：触发时人类可读的描述（写入 message 列）
    message: Optional[str] = None
    # 可选：事件触发 UTC 时间；缺省由数据库 default now() 填入
    trigger_time: Optional[str] = None


class RecallRequest(_Base):
    feature_dict: Optional[dict[str, Any]] = None
    feature_vec: Optional[list[float]] = None
    k: int = 5
    symbol_filter: Optional[str] = None


class BackfillRequest(_Base):
    """事后回填实际回报与回撤指标"""

    case_id: str
    post_return_30m: Optional[float] = None
    post_return_2h: Optional[float] = None
    max_drawdown_30m: Optional[float] = None
    max_drawdown_2h: Optional[float] = None
    new_status: str = "COMPLETED"


def _parse_iso(ts: Optional[str]) -> Optional[datetime]:
    if not ts:
        return None
    try:
        return datetime.fromisoformat(ts.replace("Z", "+00:00"))
    except Exception:
        logger.warning("trigger_time parse failed: %s", ts)
        return None


@router.post("/index")
async def index_case(req: IndexCaseRequest) -> dict:
    case_id = await get_case_library_service().index_event(
        symbol=req.symbol,
        event_type=req.event_type,
        feature_dict=req.feature_dict,
        message=req.message,
        trigger_time=_parse_iso(req.trigger_time),
    )
    return {"case_id": case_id}


@router.post("/recall")
async def recall_cases(req: RecallRequest) -> dict:
    cases = await get_case_library_service().recall(
        feature_dict=req.feature_dict,
        feature_vec=req.feature_vec,
        k=req.k,
        symbol_filter=req.symbol_filter,
    )
    return {"cases": cases, "count": len(cases)}


@router.post("/backfill")
async def backfill_outcome(req: BackfillRequest) -> dict:
    ok = await get_case_library_service().backfill(
        case_id=req.case_id,
        post_return_30m=req.post_return_30m,
        post_return_2h=req.post_return_2h,
        max_drawdown_30m=req.max_drawdown_30m,
        max_drawdown_2h=req.max_drawdown_2h,
        new_status=req.new_status,
    )
    return {"updated": ok}
