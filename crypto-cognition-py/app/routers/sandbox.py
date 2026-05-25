"""Counterfactual Replay 路由"""
from __future__ import annotations

import logging

from fastapi import APIRouter

from app.sandbox.replay import ReplayRequest, ReplayResult, get_replay_service

logger = logging.getLogger("app.routers.sandbox")
router = APIRouter(prefix="/api/v1/cognition/sandbox", tags=["sandbox"])


@router.post("/replay", response_model=ReplayResult)
async def run_replay(req: ReplayRequest) -> ReplayResult:
    return await get_replay_service().run(req)
