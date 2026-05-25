"""Case Library 主服务"""
from __future__ import annotations

import logging
from datetime import datetime
from typing import Any, Optional

from app.caselib.pg_client import PgVectorClient, get_pg_client
from app.caselib.vectorizer import FeatureVectorizer

logger = logging.getLogger("app.caselib.service")


class CaseLibraryService:
    def __init__(self) -> None:
        self._pg = get_pg_client()
        self._vectorizer = FeatureVectorizer()

    async def index_event(
        self,
        symbol: str,
        event_type: str,
        feature_dict: dict[str, Any],
        message: Optional[str] = None,
        trigger_time: Optional[datetime] = None,
    ) -> str:
        vec = self._vectorizer.build(**self._extract(feature_dict))
        return await self._pg.insert_case(
            symbol=symbol,
            event_type=event_type,
            feature_vec=vec,
            message=message,
            trigger_time=trigger_time,
        )

    async def recall(
        self,
        feature_dict: Optional[dict[str, Any]] = None,
        feature_vec: Optional[list[float]] = None,
        k: int = 5,
        symbol_filter: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        if feature_vec is None:
            if feature_dict is None:
                raise ValueError("Either feature_vec or feature_dict required")
            feature_vec = self._vectorizer.build(**self._extract(feature_dict))
        if len(feature_vec) != FeatureVectorizer.DIM:
            raise ValueError(
                f"Feature vector must have {FeatureVectorizer.DIM} dimensions, got {len(feature_vec)}"
            )
        return await self._pg.recall_top_k(feature_vec, k=k, symbol_filter=symbol_filter)

    async def backfill(
        self,
        case_id: str,
        post_return_30m: Optional[float] = None,
        post_return_2h: Optional[float] = None,
        max_drawdown_30m: Optional[float] = None,
        max_drawdown_2h: Optional[float] = None,
        new_status: str = "COMPLETED",
    ) -> bool:
        return await self._pg.backfill_outcomes(
            case_id=case_id,
            post_return_30m=post_return_30m,
            post_return_2h=post_return_2h,
            max_drawdown_30m=max_drawdown_30m,
            max_drawdown_2h=max_drawdown_2h,
            new_status=new_status,
        )

    @staticmethod
    def _extract(d: dict[str, Any]) -> dict[str, Any]:
        """从 Java 传入的 flat dict 中提取 FeatureVectorizer.build 的参数"""
        return {
            "rsi": d.get("rsi"),
            "macd_hist": d.get("macd_hist"),
            "vol_zscore": d.get("vol_zscore"),
            "price_return": d.get("price_return"),
            "trade_intensity_1m": d.get("trade_intensity_1m"),
            "spread_to_max_exchange": d.get("spread_to_max_exchange"),
            "onchain_flow_5m_signed": d.get("onchain_flow_5m_signed"),
            "regime": d.get("regime"),
        }


_singleton: Optional[CaseLibraryService] = None


def get_case_library_service() -> CaseLibraryService:
    global _singleton
    if _singleton is None:
        _singleton = CaseLibraryService()
    return _singleton
