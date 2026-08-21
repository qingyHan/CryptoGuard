"""提供 SDK 资源共享的 API 响应解包逻辑。"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sdk.exceptions import CognitionAPIError
from crypto_cognition_sdk.transport import HttpTransport


class ApiResource:
    """访问 Java 公共 API 并验证统一响应信封。"""

    def __init__(self, transport: HttpTransport) -> None:
        self._transport = transport

    async def _data(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json_body: dict[str, Any] | None = None,
        retryable: bool = False,
    ) -> Any:
        envelope = await self._transport.request(
            method,
            path,
            params=params,
            json_body=json_body,
            retryable=retryable,
        )
        if not isinstance(envelope, dict) or "code" not in envelope:
            raise CognitionAPIError(502, path, "服务端未返回 ApiResponse 信封")
        try:
            code = int(envelope.get("code", 500))
        except (TypeError, ValueError) as exc:
            raise CognitionAPIError(502, path, "ApiResponse code 字段无效") from exc
        if code < 200 or code >= 300 or envelope.get("success") is False:
            raise CognitionAPIError(code, path, str(envelope.get("message") or "业务请求失败"))
        return envelope.get("data")
