"""提供告警 Why-Engine 追因资源。"""

from urllib.parse import quote

from crypto_cognition_sdk.contracts import WhyResponse
from crypto_cognition_sdk.resources.base import ApiResource


class WhyResource(ApiResource):
    async def explain_alert(self, alert_id: str) -> WhyResponse:
        """根据 Java 拥有的告警记录生成证据化追因结果。"""
        data = await self._data(
            "GET", f"/api/cognition/why/{quote(alert_id, safe='')}", retryable=True
        )
        return WhyResponse.model_validate(data)
