"""FastAPI 入站内部鉴权 middleware。"""

from __future__ import annotations

import hmac
from collections.abc import Awaitable, Callable

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, Response

from crypto_cognition_sidecar.config import get_settings

PUBLIC_PATHS = {"/health", "/metrics"}
PROTECTED_PREFIXES = ("/api/cognition",)
PROTECTED_PATHS = {"/ready"}


def install_internal_auth_middleware(app: FastAPI) -> None:
    @app.middleware("http")
    async def internal_auth_middleware(
        request: Request,
        call_next: Callable[[Request], Awaitable[Response]],
    ) -> Response:
        if not _requires_internal_auth(request.url.path):
            return await call_next(request)

        settings = get_settings().security
        accepted = tuple(
            token.strip()
            for token in (settings.internal_token, settings.internal_token_rotation)
            if token.strip()
        )
        if not accepted:
            return _reject("internal_token_not_configured")

        received = _extract_token(request)
        if not received:
            return _reject("internal_token_missing")

        received_bytes = received.encode("utf-8")
        valid = False
        for expected in accepted:
            valid |= hmac.compare_digest(expected.encode("utf-8"), received_bytes)
        if not valid:
            return _reject("internal_token_invalid")

        return await call_next(request)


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


def _reject(error: str) -> JSONResponse:
    return JSONResponse(status_code=401, content={"error": error})
