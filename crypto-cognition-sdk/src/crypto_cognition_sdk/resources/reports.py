"""提供已鉴权用户的月度决策复盘资源。"""

from crypto_cognition_sdk.resources.base import ApiResource


class ReportsResource(ApiResource):
    async def generate_monthly(self, user_id: int, year: int, month: int) -> str:
        data = await self._data(
            "POST",
            "/api/cognition/report/monthly",
            params={"userId": user_id, "year": year, "month": month},
        )
        return str(data)
