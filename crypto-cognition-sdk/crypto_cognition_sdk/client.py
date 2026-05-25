"""客户端入口 — CognitionClient

聚合 7 个 Resource：why / agent / caselib / cep / ops / sandbox / review。
默认 async；可作为 async context manager 使用。
"""
from __future__ import annotations

import os
from typing import Optional

from crypto_cognition_sdk.exceptions import CognitionConfigError
from crypto_cognition_sdk.resources import (
    AgentResource,
    CaseLibResource,
    CepResource,
    OpsResource,
    ReviewResource,
    SandboxResource,
    WhyResource,
)
from crypto_cognition_sdk.transport import HttpTransport


class CognitionClient:
    """Crypto Cognition Platform 统一客户端

    用法：

        async with CognitionClient(base_url="http://localhost:8090") as cli:
            result = await cli.why.analyze(trigger={...})

    或显式管理生命周期：

        cli = CognitionClient(base_url=..., api_token=...)
        try:
            ...
        finally:
            await cli.close()
    """

    def __init__(
        self,
        base_url: Optional[str] = None,
        api_token: Optional[str] = None,
        timeout: float = 30.0,
        max_retries: int = 2,
    ) -> None:
        url = base_url or os.getenv("COGNITION_BASE_URL")
        if not url:
            raise CognitionConfigError(
                "base_url is required (pass `base_url=...` or set COGNITION_BASE_URL env)"
            )
        token = api_token or os.getenv("COGNITION_API_TOKEN")
        self._transport = HttpTransport(
            base_url=url,
            api_token=token,
            timeout=timeout,
            max_retries=max_retries,
        )
        # 资源对象（懒构造其实意义不大，直接初始化）
        self.why = WhyResource(self._transport)
        self.agent = AgentResource(self._transport)
        self.caselib = CaseLibResource(self._transport)
        self.cep = CepResource(self._transport)
        self.ops = OpsResource(self._transport)
        self.sandbox = SandboxResource(self._transport)
        self.review = ReviewResource(self._transport)

    async def __aenter__(self) -> "CognitionClient":
        await self._transport._ensure()
        return self

    async def __aexit__(self, exc_type, exc, tb) -> None:
        await self.close()

    async def close(self) -> None:
        await self._transport.close()

    async def health(self) -> dict:
        """简单 /health 探活；不抛错时返回 dict（含 status / version）"""
        return await self._transport.request("GET", "/health")
