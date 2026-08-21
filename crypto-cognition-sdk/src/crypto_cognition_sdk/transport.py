"""实现带边界超时和安全重试的异步 HTTP 传输。"""

from __future__ import annotations

import asyncio
import logging
from typing import Any

import httpx

from crypto_cognition_sdk.exceptions import (
    CognitionAPIError,
    CognitionRateLimitError,
    CognitionTimeoutError,
)

logger = logging.getLogger(__name__)


class HttpTransport:
    """复用一个 AsyncClient，并且只重试调用方明确标记为幂等的请求。"""

    def __init__(
        self,
        base_url: str,
        access_token: str | None = None,
        timeout_seconds: float = 30.0,
        max_retries: int = 2,
        user_agent: str = "crypto-cognition-sdk/0.2.0",
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._access_token = access_token
        self._timeout_seconds = timeout_seconds
        self._max_retries = max(0, max_retries)
        self._user_agent = user_agent
        self._client: httpx.AsyncClient | None = None

    async def __aenter__(self) -> HttpTransport:
        await self._ensure()
        return self

    async def __aexit__(self, exc_type: object, exc: object, tb: object) -> None:
        await self.close()

    async def _ensure(self) -> httpx.AsyncClient:
        if self._client is None:
            headers = {"User-Agent": self._user_agent, "Accept": "application/json"}
            if self._access_token:
                headers["Authorization"] = f"Bearer {self._access_token}"
            self._client = httpx.AsyncClient(
                base_url=self._base_url,
                headers=headers,
                timeout=httpx.Timeout(self._timeout_seconds),
            )
        return self._client

    async def close(self) -> None:
        if self._client is not None:
            await self._client.aclose()
            self._client = None

    async def request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json_body: dict[str, Any] | None = None,
        retryable: bool = False,
    ) -> Any:
        client = await self._ensure()
        attempts = self._max_retries + 1 if retryable else 1
        last_error: Exception | None = None
        for attempt in range(attempts):
            try:
                response = await client.request(method, path, params=params, json=json_body)
            except httpx.TimeoutException:
                last_error = CognitionTimeoutError(
                    f"请求 {path} 超过 {self._timeout_seconds:.1f} 秒"
                )
            except httpx.RequestError as exc:
                last_error = CognitionAPIError(0, path, f"传输失败：{type(exc).__name__}")
            else:
                if response.status_code == 429:
                    raise CognitionRateLimitError(429, path, response.text[:300])
                if 200 <= response.status_code < 300:
                    if not response.content:
                        return None
                    if "application/json" in response.headers.get("content-type", ""):
                        try:
                            return response.json()
                        except ValueError as exc:
                            raise CognitionAPIError(502, path, "服务端返回了无效 JSON") from exc
                    return response.text
                last_error = CognitionAPIError(response.status_code, path, response.text[:500])
                if response.status_code < 500:
                    raise last_error

            if attempt + 1 < attempts:
                await asyncio.sleep(min(0.25 * (2**attempt), 2.0))

        raise last_error or CognitionAPIError(0, path, "未知传输失败")
