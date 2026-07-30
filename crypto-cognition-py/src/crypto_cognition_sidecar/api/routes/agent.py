"""Agent ReAct 路由

Python 认知 Sidecar 独占拥有 agent 推理与对话状态：
- /run      无状态 ReAct（调用方自带 chat_history）
- /chat     有状态多轮对话（Sidecar 负责持久化会话/消息/步骤）
- /sessions 会话 CRUD
api-service 仅作网关转发，Java agent 实现已全面退役。
"""

from __future__ import annotations

import logging
import uuid
from datetime import datetime

from fastapi import APIRouter, Query
from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

from crypto_cognition_sidecar.agent import (
    AgentResponse,
    ChatMessage,
    ChatSession,
    ChatStep,
    get_agent_orchestrator,
    get_tool_registry,
)
from crypto_cognition_sidecar.agent.session_store import get_session_store

logger = logging.getLogger("crypto_cognition_sidecar.api.routes.agent")
router = APIRouter(prefix="/api/cognition/agent", tags=["agent"])


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class AgentRunRequest(_Base):
    session_id: str | None = None
    symbol: str = "BTC-USDT"
    query: str
    chat_history: list[ChatMessage] = Field(default_factory=list)


class AgentChatRequest(_Base):
    """有状态多轮对话入参（history 由 Sidecar 自行从存储加载）。"""

    session_id: str | None = None
    symbol: str = "BTC-USDT"
    query: str
    # 由 api-service 网关透传的登录用户 id，用于会话归属隔离（None=匿名/内部调用）
    user_id: int | None = None


class StoredChatMessage(_Base):
    message_id: str
    session_id: str
    role: str
    content: str
    steps: list[ChatStep] = Field(default_factory=list)
    view_spec: dict | None = None
    grounded: bool | None = None
    evidence_count: int | None = None
    data_missing_reason: str | None = None
    created_at: datetime


class ToolListResponse(_Base):
    tools: list[dict] = Field(default_factory=list)


@router.post("/run", response_model=AgentResponse)
async def run_react(req: AgentRunRequest) -> AgentResponse:
    """无状态 ReAct 推理（调用方负责提供历史，不落库）。"""
    orch = get_agent_orchestrator()
    session_id = req.session_id or "anon-session"
    return await orch.run(
        session_id=session_id,
        symbol=req.symbol,
        query=req.query,
        chat_history=req.chat_history,
    )


@router.post("/chat", response_model=AgentResponse)
async def chat(req: AgentChatRequest) -> AgentResponse:
    """有状态多轮对话：执行 ReAct 推理，并由 Python 持久化会话/消息/步骤。"""
    store = get_session_store()
    session_id = req.session_id or str(uuid.uuid4())

    # 首条消息截断为会话标题（ON CONFLICT 保留既有标题，故仅首次生效）
    title = (req.query or "").strip().replace("\n", " ")[:40] or None
    await store.upsert_session(session_id, req.symbol, req.user_id, title)
    history = await store.get_history(session_id)  # 本次提问之前的上下文
    await store.add_message(session_id, "user", req.query)

    orch = get_agent_orchestrator()
    resp = await orch.run(
        session_id=session_id,
        symbol=req.symbol,
        query=req.query,
        chat_history=history,
    )

    await store.add_message(
        session_id,
        "assistant",
        resp.answer,
        steps=[s.model_dump(mode="json") for s in resp.steps],
        view_spec=resp.view_spec,
        grounded=resp.grounded,
        evidence_count=resp.evidence_count,
        data_missing_reason=resp.data_missing_reason,
    )
    return resp


# 查询参数统一用 camelCase alias userId，与网关透传契约一致
_USER_ID_Q = Query(default=None, alias="userId")


@router.get("/sessions", response_model=list[ChatSession])
async def list_sessions(user_id: int | None = _USER_ID_Q) -> list[ChatSession]:
    rows = await get_session_store().list_sessions(user_id)
    return [ChatSession(**r) for r in rows]


@router.get("/sessions/{session_id}/messages", response_model=list[StoredChatMessage])
async def get_session_messages(
    session_id: str, user_id: int | None = _USER_ID_Q
) -> list[StoredChatMessage]:
    rows = await get_session_store().get_messages(session_id, user_id)
    return [StoredChatMessage(**r) for r in rows]


@router.delete("/sessions/{session_id}")
async def delete_session(session_id: str, user_id: int | None = _USER_ID_Q) -> dict:
    deleted = await get_session_store().delete_session(session_id, user_id)
    return {"deleted": deleted, "sessionId": session_id}


@router.get("/tools", response_model=ToolListResponse)
async def list_tools() -> ToolListResponse:
    return ToolListResponse(tools=get_tool_registry().all_schemas())
