"""HTTP 传输层 — 含重试 / 超时 / 错误归一化"""
from __future__ import annotations

import logging
from typing import Any, Optional

import httpx

from crypto_cognition_sdk.exceptions import (
    CognitionAPIError,
    CognitionRateLimitError,
    CognitionTimeoutError,
)

logger = logging.getLogger("crypto_cognition_sdk.transport")


class HttpTransport:
    """共享 AsyncClient 的薄封装"""

    def __init__(
        self,
        base_url: str,
        api_token: Optional[str] = None,
        timeout: float = 30.0,
        max_retries: int = 2,
        user_agent: str = "crypto-cognition-sdk/0.1.0",
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._api_token = api_token
        self._timeout = timeout
        self._max_retries = max_retries
        self._user_agent = user_agent
        self._client: Optional[httpx.AsyncClient] = None

    async def __aenter__(self) -> "HttpTransport":
        await self._ensure()
        return self

    async def __aexit__(self, exc_type, exc, tb) -> None:
        await self.close()

    async def _ensure(self) -> httpx.AsyncClient:
        if self._client is None:
            headers = {
                "User-Agent": self._user_agent,
                "Accept": "application/json",
            }
            if self._api_token:
                headers["X-Internal-Token"] = self._api_token
            self._client = httpx.AsyncClient(
                base_url=self._base_url,
                headers=headers,
                timeout=httpx.Timeout(self._timeout),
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
        params: Optional[dict[str, Any]] = None,
        json_body: Optional[dict[str, Any]] = None,
    ) -> Any:
        client = await self._ensure()
        last_err: Optional[Exception] = None
        for attempt in range(self._max_retries + 1):
            try:
                resp = await client.request(method, path, params=params, json=json_body)
            except httpx.TimeoutException as e:
                last_err = CognitionTimeoutError(f"timeout after {self._timeout}s: {e}")
                logger.debug("attempt %d/%d timed out", attempt + 1, self._max_retries + 1)
                continue
            except httpx.RequestError as e:
                last_err = CognitionAPIError(0, path, f"transport: {e}")
                continue

            if resp.status_code == 429:
                raise CognitionRateLimitError(429, path, resp.text[:300])
            if 200 <= resp.status_code < 300:
                if not resp.content:
                    return None
                ctype = resp.headers.get("content-type", "")
                if "application/json" in ctype:
                    return resp.json()
                return resp.text
            # 5xx 重试；4xx 立刻抛
            if 500 <= resp.status_code < 600 and attempt < self._max_retries:
                last_err = CognitionAPIError(resp.status_code, path, resp.text[:300])
                continue
            raise CognitionAPIError(resp.status_code, path, resp.text[:500])

        # 超过重试上限
        raise last_err or CognitionAPIError(0, path, "unknown failure")
