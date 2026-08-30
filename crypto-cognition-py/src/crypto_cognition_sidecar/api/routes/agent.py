"""受限调查工作流路由

Python 认知 Sidecar 独占拥有 agent 推理与对话状态：
- /run      无状态调查工作流（调用方自带 chat_history）
- /chat     有状态多轮对话（Sidecar 负责持久化会话/消息/步骤）
- /sessions 会话 CRUD
api-service 仅作网关转发，Java agent 实现已全面退役。
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
from datetime import datetime
from typing import Literal

from fastapi import APIRouter, HTTPException, Path, Query, Request
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator
from pydantic.alias_generators import to_camel

from crypto_cognition_sidecar.agent import (
    AgentResponse,
    ChatMessage,
    ChatSession,
    ChatStep,
    get_agent_orchestrator,
    get_tool_registry,
)
from crypto_cognition_sidecar.agent.checkpoint import (
    CheckpointUnavailableError,
    get_agent_checkpoint_manager,
    postgres_lease_verifier,
)
from crypto_cognition_sidecar.agent.session_store import (
    RequestIdConflictError,
    SessionInvalidatedError,
    SessionTurnConflictError,
    get_session_store,
)
from crypto_cognition_sidecar.config import get_settings

logger = logging.getLogger("crypto_cognition_sidecar.api.routes.agent")
router = APIRouter(prefix="/api/cognition/agent", tags=["agent"])
_PERSISTED_RESPONSE_SCHEMA_VERSION = 1
_MAX_QUERY_CHARS = 8_000
_MAX_HISTORY_MESSAGES = 16
_MAX_HISTORY_MESSAGE_CHARS = 8_000


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class AgentRunRequest(_Base):
    session_id: str | None = Field(
        default=None, max_length=64, pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]*$"
    )
    symbol: str = Field(default="BTC-USDT", max_length=64)
    query: str = Field(min_length=1, max_length=_MAX_QUERY_CHARS)
    chat_history: list[ChatMessage] = Field(default_factory=list, max_length=_MAX_HISTORY_MESSAGES)
    mode: Literal["agent", "facts_only"] = "agent"

    @field_validator("chat_history")
    @classmethod
    def validate_history_message_size(cls, messages: list[ChatMessage]) -> list[ChatMessage]:
        if any(len(message.content) > _MAX_HISTORY_MESSAGE_CHARS for message in messages):
            raise ValueError("chat_history message exceeds maximum length")
        return messages


class AgentChatRequest(_Base):
    """有状态多轮对话入参（history 由 Sidecar 自行从存储加载）。"""

    session_id: str = Field(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]*$")
    symbol: str = Field(default="BTC-USDT", max_length=64)
    query: str = Field(min_length=1, max_length=_MAX_QUERY_CHARS)
    request_id: str = Field(min_length=8, max_length=64, pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]*$")
    mode: Literal["agent", "facts_only"] = "agent"
    # 仅为开发环境和旧客户端保留；配置主体签名后必须忽略此字段。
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


def _request_fingerprint(req: AgentChatRequest, user_id: int | None = None) -> str:
    if user_id is None:
        user_id = req.user_id
    canonical = json.dumps(
        {
            "contract": "agent-chat",
            "query": req.query,
            "symbol": req.symbol,
            "mode": req.mode,
            "userId": user_id,
        },
        ensure_ascii=False,
        separators=(",", ":"),
        sort_keys=True,
    ).encode("utf-8")
    return hashlib.sha256(canonical).hexdigest()


async def _renew_lease_until_stopped(
    store,
    session_id: str,
    request_id: str,
    owner_token: str,
    stop: asyncio.Event,
    lease_lost: asyncio.Event,
) -> None:
    lease_seconds = get_settings().agent.agent_turn_lease_seconds
    interval = lease_seconds / 3
    conservative_expiry = asyncio.get_running_loop().time() + lease_seconds
    wait_seconds = interval
    while True:
        try:
            await asyncio.wait_for(stop.wait(), timeout=wait_seconds)
            return
        except TimeoutError:
            pass
        renewal_started = asyncio.get_running_loop().time()
        try:
            renewal_timeout = max(1.0, interval / 2)
            renewed = await asyncio.wait_for(
                store.renew_turn(session_id, request_id, owner_token),
                timeout=renewal_timeout,
            )
        except Exception:
            logger.exception("Agent turn lease renewal was inconclusive")
            remaining = conservative_expiry - asyncio.get_running_loop().time()
            if remaining <= 0:
                lease_lost.set()
                return
            wait_seconds = min(1.0, max(0.1, remaining / 4))
            continue
        if not renewed:
            lease_lost.set()
            return
        conservative_expiry = renewal_started + lease_seconds
        wait_seconds = interval


async def _run_with_lease_guard(awaitable, lease_lost: asyncio.Event):
    work = asyncio.create_task(awaitable)
    lost = asyncio.create_task(lease_lost.wait())
    try:
        done, _ = await asyncio.wait({work, lost}, return_when=asyncio.FIRST_COMPLETED)
        if work in done:
            return await work
        if lost in done and lease_lost.is_set():
            work.cancel()
            await asyncio.gather(work, return_exceptions=True)
            raise SessionInvalidatedError("chat_turn_lease_lost")
        return await work
    except asyncio.CancelledError:
        work.cancel()
        await asyncio.gather(work, return_exceptions=True)
        raise
    finally:
        lost.cancel()
        await asyncio.gather(lost, return_exceptions=True)


def _effective_user_id(
    request: Request | None,
    supplied_user_id: int | None,
    expected_scope: str,
    expected_request_id: str | None = None,
) -> int | None:
    context = getattr(request.state, "principal_context", None) if request is not None else None
    if context is not None:
        if context.get("scope") != expected_scope:
            raise HTTPException(status_code=403, detail="principal_scope_invalid")
        if expected_request_id is not None and context.get("requestId") != expected_request_id:
            raise HTTPException(status_code=403, detail="principal_request_mismatch")
        if expected_scope in {"agent.chat", "agent.sessions"}:
            principal_type = context.get("principalType")
            principal_user_id = context.get("userId")
            if (
                principal_type != "USER"
                or not isinstance(principal_user_id, int)
                or isinstance(principal_user_id, bool)
                or principal_user_id <= 0
            ):
                raise HTTPException(status_code=403, detail="principal_user_required")
        return context.get("userId")
    settings = get_settings()
    if settings.is_prod or settings.security.principal_signing_secret.strip():
        raise HTTPException(status_code=401, detail="principal_context_missing")
    return supplied_user_id


async def _prepare_persisted_chat(req: AgentChatRequest, user_id: int | None):
    """在响应头提交前完成会话归属校验和 turn claim。"""
    store = get_session_store()
    session_id = req.session_id
    title = (req.query or "").strip().replace("\n", " ")[:40] or None
    try:
        owned = await store.upsert_session(session_id, req.symbol, user_id, title)
    except RuntimeError as exc:
        if "chat_session_store_not_initialized" in str(exc):
            raise HTTPException(status_code=503, detail="chat_session_store_unavailable") from exc
        raise
    if not owned:
        # 对调用方隐藏会话是否真实存在，避免用 sessionId 探测其他用户数据。
        raise HTTPException(status_code=404, detail="chat_session_not_found")

    try:
        claim = await store.begin_turn(
            session_id,
            req.request_id,
            _request_fingerprint(req, user_id),
            user_id,
        )
    except PermissionError as exc:
        raise HTTPException(status_code=404, detail="chat_session_not_found") from exc
    except RequestIdConflictError as exc:
        raise HTTPException(status_code=409, detail="chat_request_id_conflict") from exc
    if claim.status != "COMPLETED" and (claim.status != "CLAIMED" or claim.owner_token is None):
        detail = (
            "chat_turn_in_progress"
            if claim.status == "IN_PROGRESS"
            else "chat_session_turn_in_progress"
        )
        headers = (
            {"Retry-After": str(claim.retry_after_seconds)}
            if claim.retry_after_seconds is not None
            else None
        )
        raise HTTPException(status_code=409, detail=detail, headers=headers)
    return store, session_id, title, claim


def _persisted_response_payload(response: AgentResponse) -> dict:
    return {
        "schemaVersion": _PERSISTED_RESPONSE_SCHEMA_VERSION,
        "response": response.model_dump(mode="json", by_alias=True),
    }


def _validate_persisted_response(payload: dict) -> AgentResponse:
    if payload.get("schemaVersion") != _PERSISTED_RESPONSE_SCHEMA_VERSION:
        raise SessionInvalidatedError("chat_completed_response_schema_unsupported")
    response = payload.get("response")
    if not isinstance(response, dict):
        raise SessionInvalidatedError("chat_completed_response_invalid")
    try:
        return AgentResponse.model_validate(response)
    except Exception as exc:
        raise SessionInvalidatedError("chat_completed_response_invalid") from exc


async def _run_persisted_chat(
    req: AgentChatRequest,
    user_id: int | None,
    on_event=None,
    before_complete=None,
    prepared=None,
) -> AgentResponse:
    """执行 JSON 与 SSE 共用的有状态对话路径。

    调用方生成的 session_id 与 request_id 使 stream→JSON 回退可安全重放。
    已完成 turn 直接返回原始响应；在流已确认会话后不得重新提交，因为该 turn
    仍可能在执行中。SSE 调用方在返回 StreamingResponse 前传入 prepared，确保
    request-id 和活动 turn 冲突仍能通过 HTTP 状态与 Retry-After 表达。
    """
    store, session_id, title, claim = prepared or await _prepare_persisted_chat(req, user_id)
    if claim.status == "COMPLETED":
        if claim.response is None:
            raise SessionInvalidatedError("chat_completed_response_invalid")
        return _validate_persisted_response(claim.response)

    owner_token = claim.owner_token
    heartbeat_stop = asyncio.Event()
    lease_lost = asyncio.Event()
    heartbeat = asyncio.create_task(
        _renew_lease_until_stopped(
            store,
            session_id,
            req.request_id,
            owner_token,
            heartbeat_stop,
            lease_lost,
        )
    )
    try:
        await _run_with_lease_guard(
            store.update_session_metadata(
                session_id,
                req.symbol,
                title,
                user_id,
                req.request_id,
                owner_token,
            ),
            lease_lost,
        )
        history = await store.get_history(session_id, user_id, exclude_request_id=req.request_id)
        await store.add_message(
            session_id,
            "user",
            req.query,
            request_id=req.request_id,
            owner_token=owner_token,
            user_id=user_id,
        )

        orch = get_agent_orchestrator()
        settings = get_settings()
        checkpoint_manager = get_agent_checkpoint_manager()
        if settings.agent.agent_checkpoint_enabled and not checkpoint_manager.available:
            raise HTTPException(status_code=503, detail="agent_checkpoint_unavailable")

        async def run_agent(checkpointer=None):
            return await _run_with_lease_guard(
                orch.run(
                    session_id=session_id,
                    thread_id=req.request_id,
                    symbol=req.symbol,
                    query=req.query,
                    chat_history=history,
                    on_event=on_event,
                    mode=req.mode,
                    checkpointer=checkpointer,
                ),
                lease_lost,
            )

        if settings.agent.agent_checkpoint_enabled:
            async with checkpoint_manager.saver(
                postgres_lease_verifier(session_id, req.request_id, owner_token)
            ) as checkpointer:
                resp = await run_agent(checkpointer)
        else:
            resp = await run_agent()
        response_payload = _persisted_response_payload(resp)
        if before_complete is not None:
            await before_complete(resp)
        await _run_with_lease_guard(
            store.complete_turn(
                session_id,
                req.request_id,
                owner_token,
                response_payload,
                resp.answer,
                steps=[s.model_dump(mode="json") for s in resp.steps],
                view_spec=resp.view_spec,
                grounded=resp.grounded,
                evidence_count=resp.evidence_count,
                data_missing_reason=resp.data_missing_reason,
                user_id=user_id,
            ),
            lease_lost,
        )
        heartbeat_stop.set()
        await heartbeat
        return resp
    except CheckpointUnavailableError as exc:
        heartbeat_stop.set()
        if not heartbeat.done():
            heartbeat.cancel()
        await asyncio.gather(heartbeat, return_exceptions=True)
        await _bounded_shielded_cleanup(
            store.fail_turn(session_id, req.request_id, owner_token),
            description="Agent turn checkpoint failure cleanup",
        )
        raise HTTPException(status_code=503, detail="agent_checkpoint_unavailable") from exc
    except (Exception, asyncio.CancelledError):
        heartbeat_stop.set()
        if not heartbeat.done():
            heartbeat.cancel()
        await asyncio.gather(heartbeat, return_exceptions=True)
        await _bounded_shielded_cleanup(
            store.fail_turn(session_id, req.request_id, owner_token),
            description="Agent turn failure cleanup",
        )
        raise


def _sse(event_type: str, payload: dict) -> bytes:
    frame = (
        f"event: {event_type}\n"
        f"data: {json.dumps(payload, ensure_ascii=False, separators=(',', ':'))}\n\n"
    ).encode()
    if len(frame) > _SSE_FRAME_LIMIT:
        raise RuntimeError("agent_stream_payload_too_large")
    return frame


_SSE_FRAME_LIMIT = 65_536
_SSE_CHUNK_TARGET = 48_000
_SSE_HEARTBEAT_SECONDS = 15.0


def _stream_final_payload(response: AgentResponse) -> dict:
    payload = response.model_dump(mode="json", by_alias=True)
    payload.pop("answer", None)
    return payload


def _utf8_chunks(value: str, maximum_encoded_bytes: int = _SSE_CHUNK_TARGET):
    chunk: list[str] = []
    encoded_bytes = 0
    for character in value:
        # SSE 数据采用 JSON，因此引号、斜杠与控制字符必须按转义后的线上字节计入上限，
        # 不能直接使用原始 UTF-8 字节数。
        character_bytes = (
            len(json.dumps(character, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
            - 2
        )
        if chunk and encoded_bytes + character_bytes > maximum_encoded_bytes:
            yield "".join(chunk)
            chunk = []
            encoded_bytes = 0
        chunk.append(character)
        encoded_bytes += character_bytes
    if chunk or not value:
        yield "".join(chunk)


async def _bounded_shielded_cleanup(awaitable, *, description: str) -> None:
    cleanup = asyncio.create_task(awaitable)
    try:
        await asyncio.wait_for(asyncio.shield(cleanup), timeout=10.0)
    except asyncio.CancelledError as cancellation:
        # cleanup 始终 shield；重复取消只累计到外层语义，不得中断账本回收。
        current = asyncio.current_task()
        deadline = asyncio.get_running_loop().time() + 10.0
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


class _ClaimedStreamingResponse(StreamingResponse):
    """ASGI 未能开始消费响应体时释放已预占的 turn。"""

    def __init__(self, *args, on_unstarted_close, started: asyncio.Event, **kwargs):
        super().__init__(*args, **kwargs)
        self._on_unstarted_close = on_unstarted_close
        self._started = started

    async def __call__(self, scope, receive, send) -> None:
        try:
            await super().__call__(scope, receive, send)
        finally:
            if not self._started.is_set():
                await _bounded_shielded_cleanup(
                    self._on_unstarted_close(),
                    description="Unstarted Agent stream claim cleanup",
                )


@router.post("/chat/stream")
async def stream_chat(req: AgentChatRequest, request: Request = None) -> StreamingResponse:  # type: ignore[assignment]
    """流式传输一条已持久化 Agent turn，浏览器凭据不进入 URL。

    事件数据刻意保持有界，终态响应复用 JSON 对话合同。该传输不提供回放保证：
    浏览器断开后应加载已持久化会话或提交新 turn，而非尝试 token 回放。
    """
    user_id = _effective_user_id(request, req.user_id, "agent.chat", req.request_id)
    prepared = await _prepare_persisted_chat(req, user_id)
    store, session_id, _, claim = prepared
    event_queue: asyncio.Queue[tuple[str, dict] | None] = asyncio.Queue(maxsize=32)
    consumer_closed = asyncio.Event()
    body_started = asyncio.Event()
    sequence = 0

    def envelope_for(event_type: str, payload: dict, event_sequence: int) -> dict:
        envelope = {
            "version": 1,
            "sequence": event_sequence,
            "event": event_type,
            "payload": payload,
        }
        _sse(event_type, envelope)
        return envelope

    async def publish(event_type: str, payload: dict) -> None:
        nonlocal sequence
        envelope = envelope_for(event_type, payload, sequence + 1)
        sequence += 1
        await event_queue.put((event_type, envelope))

    async def validate_terminal(response: AgentResponse) -> None:
        projected_sequence = sequence
        for text in _utf8_chunks(response.answer):
            projected_sequence += 1
            envelope_for("delta", {"text": text}, projected_sequence)
        envelope_for("final", _stream_final_payload(response), projected_sequence + 1)

    async def publish_terminal(response: AgentResponse) -> None:
        for text in _utf8_chunks(response.answer):
            await publish("delta", {"text": text})
        await publish("final", _stream_final_payload(response))

    async def run_turn() -> None:
        try:
            response = await _run_persisted_chat(
                req, user_id, publish, validate_terminal, prepared=prepared
            )
            await publish_terminal(response)
            await publish(
                "completed",
                {"sessionId": response.session_id, "correlationId": response.correlation_id},
            )
            await publish(
                "done", {"sessionId": response.session_id, "correlationId": response.correlation_id}
            )
        except asyncio.CancelledError:
            if not consumer_closed.is_set():
                await publish("cancelled", {"reason": "client_cancelled"})
            raise
        except SessionInvalidatedError:
            await publish("failed", {"code": 409, "reason": "chat_session_invalidated"})
            await publish("error", {"code": 409, "reason": "chat_session_invalidated"})
            await publish("done", {"reason": "invalidated"})
        except HTTPException as exc:
            reason = exc.detail if isinstance(exc.detail, str) else "agent_stream_rejected"
            await publish("failed", {"code": exc.status_code, "reason": reason})
            await publish("error", {"code": exc.status_code, "reason": reason})
            await publish("done", {"reason": "rejected"})
        except Exception as exc:
            logger.exception("Agent stream failed: %s", type(exc).__name__)
            await publish("failed", {"code": 503, "reason": "agent_stream_unavailable"})
            await publish("error", {"code": 503, "reason": "agent_stream_unavailable"})
            await publish("done", {"reason": "failed"})
        finally:
            if not consumer_closed.is_set():
                await event_queue.put(None)

    async def event_generator():
        body_started.set()
        task = asyncio.create_task(run_turn())
        try:
            while True:
                try:
                    item = await asyncio.wait_for(event_queue.get(), timeout=_SSE_HEARTBEAT_SECONDS)
                except TimeoutError:
                    # 代理按“无数据时间”计算 read timeout；心跳保持长时间 LLM 调用可达。
                    yield b": heartbeat\n\n"
                    continue
                if item is None:
                    break
                event_type, envelope = item
                yield _sse(event_type, envelope)
        finally:
            consumer_closed.set()
            if not task.done():
                task.cancel()
            await asyncio.gather(task, return_exceptions=True)

    async def release_unstarted_claim() -> None:
        if claim.status != "COMPLETED" and claim.owner_token is not None:
            await store.fail_turn(session_id, req.request_id, claim.owner_token)

    await publish(
        "accepted",
        {"sessionId": session_id, "requestId": req.request_id, "mode": req.mode},
    )

    return _ClaimedStreamingResponse(
        event_generator(),
        on_unstarted_close=release_unstarted_claim,
        started=body_started,
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@router.post("/run", response_model=AgentResponse)
async def run_investigation(req: AgentRunRequest) -> AgentResponse:
    """无状态调查工作流（调用方负责提供历史，不落库）。"""
    orch = get_agent_orchestrator()
    session_id = req.session_id or "anon-session"
    return await orch.run(
        session_id=session_id,
        thread_id=f"run-{__import__('uuid').uuid4().hex}",
        symbol=req.symbol,
        query=req.query,
        chat_history=req.chat_history,
        mode=req.mode,
    )


@router.post("/chat", response_model=AgentResponse)
async def chat(req: AgentChatRequest, request: Request = None) -> AgentResponse:  # type: ignore[assignment]
    """有状态多轮对话：执行受限调查工作流，并由 Python 持久化会话/消息/步骤。"""
    try:
        user_id = _effective_user_id(request, req.user_id, "agent.chat", req.request_id)
        return await _run_persisted_chat(req, user_id)
    except SessionInvalidatedError as exc:
        raise HTTPException(status_code=409, detail="chat_session_invalidated") from exc


# 查询参数统一用 camelCase alias userId，与网关透传契约一致
_USER_ID_Q = Query(default=None, alias="userId")
_SESSION_ID_PATH = Path(
    min_length=8,
    max_length=64,
    pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]*$",
)


@router.get("/sessions", response_model=list[ChatSession])
async def list_sessions(
    request: Request = None, user_id: int | None = _USER_ID_Q
) -> list[ChatSession]:  # type: ignore[assignment]
    user_id = _effective_user_id(request, user_id, "agent.sessions")
    try:
        rows = await get_session_store().list_sessions(user_id)
    except RuntimeError as exc:
        if "chat_session_store_not_initialized" in str(exc):
            raise HTTPException(status_code=503, detail="chat_session_store_unavailable") from exc
        raise
    return [ChatSession(**r) for r in rows]


@router.get("/sessions/{session_id}/messages", response_model=list[StoredChatMessage])
async def get_session_messages(
    session_id: str = _SESSION_ID_PATH,
    user_id: int | None = _USER_ID_Q,
    request: Request = None,  # type: ignore[assignment]
) -> list[StoredChatMessage]:
    user_id = _effective_user_id(request, user_id, "agent.sessions")
    try:
        rows = await get_session_store().get_messages(session_id, user_id)
    except RuntimeError as exc:
        if "chat_session_store_not_initialized" in str(exc):
            raise HTTPException(status_code=503, detail="chat_session_store_unavailable") from exc
        raise
    return [StoredChatMessage(**r) for r in rows]


@router.delete("/sessions/{session_id}")
async def delete_session(
    session_id: str = _SESSION_ID_PATH,
    user_id: int | None = _USER_ID_Q,
    request: Request = None,  # type: ignore[assignment]
) -> dict:
    user_id = _effective_user_id(request, user_id, "agent.sessions")
    try:
        deleted = await get_session_store().delete_session(session_id, user_id)
    except SessionTurnConflictError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from exc
    except RuntimeError as exc:
        if "chat_session_store_not_initialized" in str(exc):
            raise HTTPException(status_code=503, detail="chat_session_store_unavailable") from exc
        raise
    return {"deleted": deleted, "sessionId": session_id}


@router.get("/tools", response_model=ToolListResponse)
async def list_tools() -> ToolListResponse:
    return ToolListResponse(tools=get_tool_registry().all_schemas())
