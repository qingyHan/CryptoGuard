"""装配 CryptoGuard 公共认知 API 客户端。"""

from __future__ import annotations

import os

from crypto_cognition_sdk.exceptions import CognitionConfigError
from crypto_cognition_sdk.resources import (
    CepResource,
    ChatResource,
    DiagnosticsResource,
    ReportsResource,
    SandboxResource,
    WhyResource,
)
from crypto_cognition_sdk.transport import HttpTransport


class CognitionClient:
    """通过 Java API 网关访问公开认知能力。"""

    def __init__(
        self,
        base_url: str | None = None,
        access_token: str | None = None,
        timeout_seconds: float = 30.0,
        max_retries: int = 2,
    ) -> None:
        resolved_url = base_url or os.getenv("CRYPTO_API_BASE_URL")
        if not resolved_url:
            raise CognitionConfigError("必须传入 base_url，或设置 CRYPTO_API_BASE_URL 环境变量")
        # ``None`` 表示使用环境默认值；显式空字符串用于关闭公开或测试端点的认证。
        resolved_token = access_token if access_token is not None else os.getenv("CRYPTO_API_TOKEN")
        self._transport = HttpTransport(
            base_url=resolved_url,
            access_token=resolved_token,
            timeout_seconds=timeout_seconds,
            max_retries=max_retries,
        )
        self.why = WhyResource(self._transport)
        self.chat = ChatResource(self._transport)
        self.cep = CepResource(self._transport)
        self.diagnostics = DiagnosticsResource(self._transport)
        self.sandbox = SandboxResource(self._transport)
        self.reports = ReportsResource(self._transport)

    async def __aenter__(self) -> CognitionClient:
        await self._transport._ensure()
        return self

    async def __aexit__(self, exc_type: object, exc: object, tb: object) -> None:
        await self.close()

    async def close(self) -> None:
        await self._transport.close()
