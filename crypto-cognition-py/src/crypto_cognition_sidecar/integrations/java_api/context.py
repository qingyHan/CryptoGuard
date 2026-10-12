"""当前 Sidecar 请求的主体签名上下文。"""

from __future__ import annotations

from contextvars import ContextVar

_principal_header: ContextVar[str | None] = ContextVar("java_api_principal_header", default=None)


def set_principal_header(value: str | None):
    return _principal_header.set(value)


def reset_principal_header(token) -> None:
    _principal_header.reset(token)


def get_principal_header() -> str | None:
    return _principal_header.get()
