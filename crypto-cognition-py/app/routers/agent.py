"""Agent ReAct 路由"""
from __future__ import annotations

import logging
from typing import Optional

from fastapi import APIRouter
from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

from app.agent import (
    AgentResponse,
    ChatMessage,
    get_agent_orchestrator,
    get_tool_registry,
)

logger = logging.getLogger("app.routers.agent")
router = APIRouter(prefix="/api/v1/cognition/agent", tags=["agent"])


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class AgentRunRequest(_Base):
    session_id: Optional[str] = None
    symbol: str = "BTC-USDT"
    query: str
    chat_history: list[ChatMessage] = Field(default_factory=list)


class ToolListResponse(_Base):
    tools: list[dict] = Field(default_factory=list)


@router.post("/run", response_model=AgentResponse)
async def run_react(req: AgentRunRequest) -> AgentResponse:
    orch = get_agent_orchestrator()
    session_id = req.session_id or "anon-session"
    return await orch.run(
        session_id=session_id,
        symbol=req.symbol,
        query=req.query,
        chat_history=req.chat_history,
    )


@router.get("/tools", response_model=ToolListResponse)
async def list_tools() -> ToolListResponse:
    return ToolListResponse(tools=get_tool_registry().all_schemas())
