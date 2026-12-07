"""已认证认知调用的端到端请求预算。"""

from __future__ import annotations

import asyncio
import re
import time
from collections.abc import Callable
from contextvars import ContextVar
from dataclasses import dataclass

from starlette.responses import JSONResponse
from starlette.types import ASGIApp, Message, Receive, Scope, Send

DEADLINE_HEADER = "X-Cognition-Deadline-Ms"
DEADLINE_EXCEEDED_CODE = "cognition_deadline_exceeded"
INVALID_DEADLINE_CODE = "invalid_cognition_deadline"
MAX_TIMEOUT_MS = (2**63 - 1) // 1_000_000
_DEADLINE_HEADER_BYTES = DEADLINE_HEADER.lower().encode("ascii")
_DEADLINE_TEXT = re.compile(rb"[1-9][0-9]{0,18}")
_CHAT_STREAM_PATH = "/api/cognition/agent/chat/stream"


class RequestBudgetExpiredError(TimeoutError):
    """当前请求的剩余预算已耗尽。"""


@dataclass(frozen=True)
class RequestBudget:
    epoch_ms: int
    monotonic_end: float

    @classmethod
    def start(cls, headers: list[bytes], local_max_ms: int) -> RequestBudget:
        if not 0 < local_max_ms <= MAX_TIMEOUT_MS:
            raise ValueError("invalid_local_rpc_timeout")
        now_ms = time.time_ns() // 1_000_000
        epoch_ms = now_ms + local_max_ms
        if headers:
            if len(headers) != 1 or not _DEADLINE_TEXT.fullmatch(headers[0]):
                raise ValueError(INVALID_DEADLINE_CODE)
            incoming = int(headers[0])
            if incoming > 2**63 - 1:
                raise ValueError(INVALID_DEADLINE_CODE)
            epoch_ms = min(epoch_ms, incoming)
        if epoch_ms <= now_ms:
            raise RequestBudgetExpiredError(DEADLINE_EXCEEDED_CODE)
        return cls(epoch_ms, asyncio.get_running_loop().time() + (epoch_ms - now_ms) / 1000)

    def remaining(self) -> float:
        left = self.monotonic_end - asyncio.get_running_loop().time()
        if left <= 0:
            raise RequestBudgetExpiredError(DEADLINE_EXCEEDED_CODE)
        return left


_current: ContextVar[RequestBudget | None] = ContextVar("cognition_request_budget", default=None)


def current_budget() -> RequestBudget | None:
    return _current.get()


def remaining_budget() -> float | None:
    budget = current_budget()
    return budget.remaining() if budget else None


async def retry_sleep(delay: float, budget: RequestBudget | None = None) -> None:
    budget = budget or current_budget()
    await asyncio.sleep(min(delay, budget.remaining()) if budget else delay)
    if budget:
        budget.remaining()


class RequestBudgetMiddleware:
    """限制已认证请求并在断开时取消。流式端点在响应头提交后自行处理超时。"""

    def __init__(
        self, app: ASGIApp, local_max_ms: Callable[[], int], chat_turn_max_ms: Callable[[], int]
    ) -> None:
        self._app = app
        self._local_max_ms = local_max_ms
        self._chat_turn_max_ms = chat_turn_max_ms

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        path = scope.get("path", "")
        if scope["type"] != "http":
            await self._app(scope, receive, send)
            return

        headers = [value for name, value in scope["headers"] if name == _DEADLINE_HEADER_BYTES]
        if not headers and not path.startswith("/api/cognition/"):
            await self._app(scope, receive, send)
            return
        try:
            is_chat_stream = path == _CHAT_STREAM_PATH
            max_ms = self._chat_turn_max_ms() if is_chat_stream else self._local_max_ms()
            budget = RequestBudget.start(headers, max_ms)
        except ValueError:
            await JSONResponse({"detail": INVALID_DEADLINE_CODE}, status_code=400)(
                scope, receive, send
            )
            return
        except RequestBudgetExpiredError:
            await self._timeout_response(scope, receive, send)
            return

        inbox: asyncio.Queue[Message] = asyncio.Queue(maxsize=1)
        started = False
        stopped = False
        timeout = asyncio.timeout_at(budget.monotonic_end)

        async def read_client() -> None:
            while True:
                message = await receive()
                if message["type"] == "http.disconnect":
                    return
                await inbox.put(message)

        async def send_response(message: Message) -> None:
            nonlocal started
            if stopped:
                return
            if not is_chat_stream or not started:
                if timeout.expired():
                    raise RequestBudgetExpiredError(DEADLINE_EXCEEDED_CODE)
                budget.remaining()
            if message["type"] == "http.response.start":
                started = True
                if is_chat_stream:
                    # 生产者沿用同一截止时间，并在清理后发送 SSE 终态。
                    timeout.reschedule(None)
            await send(message)

        token = _current.set(budget)
        try:
            work = asyncio.ensure_future(self._app(scope, inbox.get, send_response))
            reader = asyncio.create_task(read_client())
            try:
                async with timeout:
                    done, _ = await asyncio.wait(
                        (work, reader), return_when=asyncio.FIRST_COMPLETED
                    )
                    if work in done:
                        await work
                    else:
                        await reader
            except TimeoutError as failure:
                if not timeout.expired() and not isinstance(failure, RequestBudgetExpiredError):
                    raise
                stopped = True
                work.cancel()
                if started:
                    raise
                await self._timeout_response(scope, receive, send)
            finally:
                stopped = True
                work.cancel()
                reader.cancel()
                await asyncio.gather(work, reader, return_exceptions=True)
        finally:
            _current.reset(token)

    @staticmethod
    async def _timeout_response(scope: Scope, receive: Receive, send: Send) -> None:
        await JSONResponse({"detail": DEADLINE_EXCEEDED_CODE}, status_code=504)(
            scope, receive, send
        )
