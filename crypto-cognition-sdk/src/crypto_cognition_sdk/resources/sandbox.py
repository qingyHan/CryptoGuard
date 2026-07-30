"""提供反事实敏感性分析沙箱资源。"""

from typing import Any

from crypto_cognition_sdk.resources.base import ApiResource


class SandboxResource(ApiResource):
    async def replay(
        self,
        symbol: str,
        target_time: str,
        exclude_whale_tx_hash: str | None = None,
    ) -> dict[str, Any]:
        data = await self._data(
            "POST",
            "/api/cognition/sandbox/replay",
            json_body={
                "symbol": symbol,
                "targetTime": target_time,
                "excludeWhaleTxHash": exclude_whale_tx_hash,
            },
        )
        return dict(data)

    async def gallery(
        self,
        symbol: str | None = None,
        sort_by: str = "CREATED",
        limit: int = 20,
    ) -> list[dict[str, Any]]:
        params = {"sortBy": sort_by, "limit": limit}
        if symbol:
            params["symbol"] = symbol
        data = await self._data(
            "GET", "/api/cognition/sandbox/gallery", params=params, retryable=True
        )
        return list(data)
