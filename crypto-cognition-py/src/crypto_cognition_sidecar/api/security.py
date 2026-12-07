"""FastAPI 入站内部鉴权 middleware。"""

from __future__ import annotations

import base64
import hmac
import json
import logging
import re
import time

import redis.asyncio as redis_aio
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from starlette.types import ASGIApp, Receive, Scope, Send

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.integrations.java_api.context import (
    reset_principal_header,
    set_principal_header,
)
from crypto_cognition_sidecar.request_budget import RequestBudgetMiddleware

PUBLIC_PATHS = {"/health", "/metrics"}
PROTECTED_PREFIXES = ("/api/cognition", "/internal")
PROTECTED_PATHS = {"/ready", "/capabilities"}
PRINCIPAL_CONTEXT_HEADER = "x-cognition-principal"
_PRINCIPAL_PATH_PREFIXES = (
    "/api/cognition/agent/chat",
    "/api/cognition/agent/sessions",
)
_PRINCIPAL_FIELDS = {
    "expiresAt",
    "issuedAt",
    "principalType",
    "requestId",
    "scope",
    "tenantId",
    "userId",
}
_SAFE_REQUEST_ID = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:-]{7,63}$")
_SAFE_SCOPE = re.compile(r"^agent\.(chat|sessions)$")
_NONCE_TTL_SECONDS = 120
_principal_nonce_store: redis_aio.Redis | None = None
logger = logging.getLogger("crypto_cognition_sidecar.security")


def install_internal_auth_middleware(app: FastAPI) -> None:
    app.add_middleware(InternalAuthMiddleware)


class InternalAuthMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self._app = app
        self._authenticated = RequestBudgetMiddleware(
            self._with_principal,
            local_max_ms=lambda: get_settings().service.cognition_py_timeout_ms,
            chat_turn_max_ms=lambda: get_settings().service.cognition_chat_turn_timeout_ms,
        )

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self._app(scope, receive, send)
            return
        request = Request(scope)
        if not _requires_internal_auth(request.url.path):
            await self._app(scope, receive, send)
            return

        settings = get_settings().security
        accepted = tuple(
            token.strip()
            for token in (settings.internal_token, settings.internal_token_rotation)
            if token.strip()
        )
        received = _extract_token(request)
        if not accepted:
            error = "internal_token_not_configured"
        elif not received:
            error = "internal_token_missing"
        else:
            received_bytes = received.encode("utf-8")
            valid = False
            for expected in accepted:
                valid |= hmac.compare_digest(expected.encode("utf-8"), received_bytes)
            if valid:
                await self._authenticated(scope, receive, send)
                return
            error = "internal_token_invalid"
        await _reject(error)(scope, receive, send)

    async def _with_principal(self, scope: Scope, receive: Receive, send: Send) -> None:
        request = Request(scope)
        principal_token = None
        if _requires_principal_context(request.url.path):
            principal_secret = get_settings().security.principal_signing_secret.strip()
            if principal_secret:
                encoded = request.headers.get(PRINCIPAL_CONTEXT_HEADER, "").strip()
                context = _verify_principal_context(request, principal_secret)
                if context is None:
                    await _reject("principal_context_invalid")(scope, receive, send)
                    return
                if request.method == "DELETE" and not await _consume_principal_nonce(
                    request, encoded
                ):
                    await _reject("principal_context_replayed")(scope, receive, send)
                    return
                request.state.principal_context = context
                principal_token = set_principal_header(
                    request.headers.get(PRINCIPAL_CONTEXT_HEADER)
                )
        try:
            await self._app(scope, receive, send)
        finally:
            if principal_token is not None:
                reset_principal_header(principal_token)


def _requires_internal_auth(path: str) -> bool:
    if path in PUBLIC_PATHS:
        return False
    if path in PROTECTED_PATHS:
        return True
    return any(path == prefix or path.startswith(prefix + "/") for prefix in PROTECTED_PREFIXES)


def _extract_token(request: Request) -> str:
    header_token = request.headers.get("x-internal-token")
    if header_token:
        return header_token.strip()
    return ""


def _requires_principal_context(path: str) -> bool:
    return any(
        path == prefix or path.startswith(prefix + "/") for prefix in _PRINCIPAL_PATH_PREFIXES
    )


def _verify_principal_context(request: Request, active_secret: str) -> dict | None:
    encoded = request.headers.get(PRINCIPAL_CONTEXT_HEADER, "").strip()
    if not encoded or len(encoded) > 4096:
        return None
    parts = encoded.split(".")
    if len(parts) != 2 or not parts[0] or not parts[1]:
        return None
    try:
        payload_bytes = _decode_base64url(parts[0])
        signature = _decode_base64url(parts[1])
        payload = json.loads(payload_bytes.decode("utf-8"))
    except (ValueError, UnicodeDecodeError, json.JSONDecodeError):
        return None
    if not isinstance(payload, dict) or set(payload) != _PRINCIPAL_FIELDS:
        return None

    canonical = base64.urlsafe_b64encode(payload_bytes).rstrip(b"=").decode("ascii")
    # 验签前重新编码，拒绝带填充或非规范文本，避免同一上下文出现多种签名表示。
    if canonical != parts[0]:
        return None
    secrets = [active_secret]
    rotation = get_settings().security.principal_signing_secret_rotation.strip()
    if rotation:
        secrets.append(rotation)
    valid = False
    for secret in secrets:
        expected = hmac.new(secret.encode("utf-8"), parts[0].encode("ascii"), "sha256").digest()
        valid |= hmac.compare_digest(expected, signature)
    if not valid:
        return None

    request_id = payload.get("requestId")
    principal_type = payload.get("principalType")
    scope = payload.get("scope")
    user_id = payload.get("userId")
    tenant_id = payload.get("tenantId")
    issued_at = payload.get("issuedAt")
    expires_at = payload.get("expiresAt")
    if (
        not isinstance(request_id, str)
        or not _SAFE_REQUEST_ID.fullmatch(request_id)
        or principal_type not in {"USER", "SERVICE"}
        or not isinstance(scope, str)
        or not _SAFE_SCOPE.fullmatch(scope)
        or not isinstance(issued_at, int)
        or isinstance(issued_at, bool)
        or not isinstance(expires_at, int)
        or isinstance(expires_at, bool)
        or expires_at <= issued_at
        or expires_at - issued_at > 120
        or issued_at > int(time.time()) + 30
        or expires_at <= int(time.time())
    ):
        return None
    if principal_type == "USER" and not all(
        _positive_bigint(value) for value in (user_id, tenant_id)
    ):
        return None
    if principal_type == "SERVICE" and (user_id is not None or tenant_id is not None):
        return None
    return payload


def _positive_bigint(value: object) -> bool:
    return type(value) is int and 0 < value <= 2**63 - 1


async def _consume_principal_nonce(request: Request, encoded: str) -> bool:
    """在多个侧车副本之间原子消费破坏性主体上下文。"""
    global _principal_nonce_store
    try:
        if _principal_nonce_store is None:
            _principal_nonce_store = redis_aio.from_url(
                get_settings().redis.url, decode_responses=True
            )
        key = f"cognition:principal:nonce:{request.url.path}:{encoded}"
        return bool(await _principal_nonce_store.set(key, "1", nx=True, ex=_NONCE_TTL_SECONDS))
    except Exception:
        # 重放存储不可用时，破坏性操作必须拒绝执行。
        logger.warning("principal replay store unavailable; rejecting destructive request")
        return False


async def close_internal_auth_resources() -> None:
    """释放 replay store 连接，避免 reload/测试进程遗留 Redis sockets。"""
    global _principal_nonce_store
    if _principal_nonce_store is not None:
        await _principal_nonce_store.aclose()
        _principal_nonce_store = None


def _decode_base64url(value: str) -> bytes:
    if not re.fullmatch(r"[A-Za-z0-9_-]+", value):
        raise ValueError("invalid base64url")
    padding = "=" * (-len(value) % 4)
    return base64.urlsafe_b64decode(value + padding)


def _reject(error: str) -> JSONResponse:
    return JSONResponse(status_code=401, content={"error": error})
