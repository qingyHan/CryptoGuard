"""Java API 回调客户端

用途：Python 端的数据查询型 Tool / Evidence Source 通过此客户端
从 Java 业务系统拉取数据（K线、告警、链上、模型预测、特征快照等）。

通讯：HTTP/JSON
认证：X-Internal-Token 服务令牌；用户资源另需当前会话的签名 principal
重试：tenacity 指数退避，失败抛出 JavaApiError
"""

from __future__ import annotations

import asyncio
import logging
from functools import partial
from typing import Any
from urllib.parse import quote

import httpx
from pydantic import ValidationError
from tenacity import (
    AsyncRetrying,
    retry_if_exception_type,
    stop_after_attempt,
    wait_exponential,
)

from crypto_cognition_sidecar import __version__
from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.integrations.java_api.context import get_principal_header
from crypto_cognition_sidecar.integrations.java_api.outcomes import HistoricalOutcomeStatistics
from crypto_cognition_sidecar.request_budget import (
    DEADLINE_EXCEEDED_CODE,
    DEADLINE_HEADER,
    RequestBudget,
    RequestBudgetExpiredError,
    current_budget,
    retry_sleep,
)

logger = logging.getLogger(__name__)
CASE_RECALL_CONTRACT_VERSION = "case-recall-v3"


class JavaApiError(Exception):
    """Java 端 API 调用失败"""

    def __init__(self, endpoint: str, status: int, detail: str):
        super().__init__(f"Java API {endpoint} failed: HTTP {status} - {detail}")
        self.endpoint = endpoint
        self.status = status
        self.detail = detail


class JavaApiClient:
    """Java 业务系统数据回调客户端

    端点约定（在 crypto-api-service 端实现）：
        GET  /api/internal/kline?symbol=BTC&tf=1m&start=...&end=...
        GET  /api/internal/alerts?symbol=BTC&start=...&end=...&limit=50
        GET  /api/internal/arbitrage?symbol=BTC&start=...&end=...
        GET  /api/internal/onchain?symbol=BTC&ts=...&windowSec=300
        GET  /api/internal/model/prediction?symbol=BTC&ts=...
        GET  /api/internal/feature/snapshot?symbol=BTC&ts=...
        GET  /api/internal/orderbook?symbol=BTC
        POST /api/internal/cases/recall {eventId, eventRevision, k}
        GET  /api/internal/alert/{alertId}
        GET  /api/internal/suspect?symbol=BTC&start=...&end=...
        GET  /api/internal/ops/runtime
    """

    def __init__(self) -> None:
        s = get_settings()
        self._base_url = s.java_api.java_api_base_url.rstrip("/")
        self._token = s.java_api.java_api_internal_token
        self._request_timeout_ms = s.service.cognition_py_timeout_ms
        self._client: httpx.AsyncClient | None = None
        self._client_lock = asyncio.Lock()

    async def _ensure(self) -> httpx.AsyncClient:
        if self._client is None:
            async with self._client_lock:
                if self._client is None:
                    headers = {"X-Internal-Caller": f"crypto-cognition-py/{__version__}"}
                    if self._token:
                        headers["X-Internal-Token"] = self._token
                    self._client = httpx.AsyncClient(
                        base_url=self._base_url,
                        headers=headers,
                        timeout=httpx.Timeout(connect=2, read=15, write=5, pool=2),
                        # 服务内回调不经过系统外网代理，避免 localhost/容器域名被转发。
                        trust_env=False,
                    )
        return self._client

    async def _get(self, path: str, params: dict[str, Any] | None = None) -> Any:
        return await self._request("GET", path, attempts=3, params=params)

    async def _post(self, path: str, json_body: dict[str, Any]) -> Any:
        # 当前唯一 POST 是只读案例召回，保留它原有的有界重试策略。
        return await self._request("POST", path, attempts=2, json_body=json_body)

    async def _request(
        self,
        method: str,
        path: str,
        *,
        attempts: int,
        params: dict[str, Any] | None = None,
        json_body: dict[str, Any] | None = None,
    ) -> Any:
        budget = current_budget() or RequestBudget.start([], self._request_timeout_ms)
        budget.remaining()
        retryer = AsyncRetrying(
            stop=stop_after_attempt(attempts),
            wait=wait_exponential(multiplier=0.5, min=0.5, max=4),
            retry=retry_if_exception_type((httpx.ConnectError, httpx.ReadTimeout)),
            reraise=True,
            sleep=partial(retry_sleep, budget=budget),
        )
        response: httpx.Response | None = None
        try:
            async with asyncio.timeout_at(budget.monotonic_end) as timeout:
                client = await self._ensure()
                async for attempt in retryer:
                    with attempt:
                        response = await client.request(
                            method,
                            path,
                            params=params,
                            json=json_body,
                            **self._request_options(budget),
                        )
        except TimeoutError as error:
            if timeout.expired() or isinstance(error, RequestBudgetExpiredError):
                raise RequestBudgetExpiredError(DEADLINE_EXCEEDED_CODE) from error
            raise
        except httpx.HTTPError as error:
            # 传输层统一失败类型，调用方不用猜底层客户端异常；取消与程序错误不吞掉。
            raise JavaApiError(path, 0, "transport_unavailable") from error
        if response is None:
            raise JavaApiError(path, 0, "no response")
        if response.status_code >= 400:
            raise JavaApiError(path, response.status_code, response.text[:500])
        return self._decode_json(path, response)

    def _request_options(self, budget: RequestBudget) -> dict[str, Any]:
        value = get_principal_header()
        headers = {"X-Cognition-Principal": value} if value else {}
        left = budget.remaining()
        if self._token:
            headers[DEADLINE_HEADER] = str(budget.epoch_ms)
        return {
            "headers": headers,
            "timeout": httpx.Timeout(
                connect=min(2, left), read=min(15, left), write=min(5, left), pool=min(2, left)
            ),
        }

    def _decode_json(self, path: str, response: httpx.Response) -> Any:
        try:
            payload = response.json()
        except ValueError as exc:
            raise JavaApiError(path, 502, "invalid JSON response") from exc
        if isinstance(payload, dict) and (
            payload.get("available") is False or payload.get("error")
        ):
            error = payload.get("error")
            if isinstance(error, dict):
                code = str(error.get("code") or "internal_data_unavailable")
            else:
                code = str(error or "internal_data_unavailable")
            error_type = str(payload.get("errorType") or "")
            detail = f"{code}:{error_type}" if error_type else code
            status = response.status_code if response.status_code >= 400 else 503
            raise JavaApiError(path, status, detail)
        return payload

    # ─── 数据访问接口 ───────────────────────────────────────────────────
    async def get_kline(
        self,
        symbol: str,
        timeframe: str = "1m",
        start_ts: str | None = None,
        end_ts: str | None = None,
        limit: int = 200,
    ) -> dict[str, Any]:
        params = {"symbol": symbol, "tf": timeframe, "limit": limit}
        if start_ts:
            params["start"] = start_ts
        if end_ts:
            params["end"] = end_ts
        data = await self._get("/api/internal/kline", params)
        return data

    async def get_alerts(
        self,
        symbol: str | None = None,
        start_ts: str | None = None,
        end_ts: str | None = None,
        limit: int = 50,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {"limit": limit}
        if symbol:
            params["symbol"] = symbol
        if start_ts:
            params["start"] = start_ts
        if end_ts:
            params["end"] = end_ts
        data = await self._get("/api/internal/alerts", params)
        return data

    async def get_alert_by_id(self, alert_id: str) -> dict[str, Any] | None:
        try:
            safe_alert_id = quote(str(alert_id), safe="")
            return await self._get(f"/api/internal/alert/{safe_alert_id}")
        except JavaApiError as e:
            if e.status == 404:
                return None
            raise

    async def get_arbitrage(
        self,
        symbol: str,
        start_ts: str | None = None,
        end_ts: str | None = None,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {"symbol": symbol}
        if start_ts:
            params["start"] = start_ts
        if end_ts:
            params["end"] = end_ts
        data = await self._get("/api/internal/arbitrage", params)
        return data

    async def get_onchain_events(
        self, symbol: str, ts: str, window_seconds: int = 300
    ) -> dict[str, Any]:
        params = {"symbol": symbol, "ts": ts, "windowSec": window_seconds}
        data = await self._get("/api/internal/onchain", params)
        return data

    async def get_model_prediction(self, symbol: str, ts: str) -> dict[str, Any] | None:
        try:
            return await self._get("/api/internal/model/prediction", {"symbol": symbol, "ts": ts})
        except JavaApiError as e:
            if e.status == 404:
                return None
            raise

    async def get_historical_hit_rate(
        self, symbol: str, signal: str, horizon_minutes: int
    ) -> HistoricalOutcomeStatistics | None:
        endpoint = "/api/internal/model/outcome/hit-rate"
        data = await self._get(
            endpoint,
            {"symbol": symbol, "signal": signal, "horizonMinutes": horizon_minutes},
        )
        if not isinstance(data, dict) or "historicalHitRate" not in data:
            raise JavaApiError(endpoint, 502, "invalid_outcome_statistics")
        payload = data["historicalHitRate"]
        if payload is None:
            return None
        try:
            statistics = HistoricalOutcomeStatistics.model_validate(payload)
        except ValidationError:
            raise JavaApiError(endpoint, 502, "invalid_outcome_statistics") from None
        if statistics.horizon_minutes != horizon_minutes:
            raise JavaApiError(endpoint, 502, "outcome_horizon_mismatch")
        return statistics

    async def get_feature_snapshot(self, symbol: str, ts: str) -> dict[str, Any] | None:
        try:
            return await self._get("/api/internal/feature/snapshot", {"symbol": symbol, "ts": ts})
        except JavaApiError as e:
            if e.status == 404:
                return None
            raise

    async def get_orderbook_snapshot(self, symbol: str) -> dict[str, Any] | None:
        try:
            return await self._get("/api/internal/orderbook", {"symbol": symbol})
        except JavaApiError as e:
            if e.status == 404:
                return None
            raise

    async def recall_similar_cases(
        self, event_id: str, event_revision: int, k: int = 5
    ) -> dict[str, Any]:
        data = await self._post(
            "/api/internal/cases/recall",
            {"eventId": event_id, "eventRevision": event_revision, "k": k},
        )
        if (
            not isinstance(data, dict)
            or data.get("contract_version") != CASE_RECALL_CONTRACT_VERSION
            or data.get("event_id") != event_id
            or type(data.get("event_revision")) is not int
            or data["event_revision"] != event_revision
        ):
            raise JavaApiError("/api/internal/cases/recall", 502, "case_reference_mismatch")
        return data

    async def get_suspect_events(
        self, symbol: str, start_ts: str | None = None, end_ts: str | None = None
    ) -> dict[str, Any]:
        params: dict[str, Any] = {"symbol": symbol}
        if start_ts:
            params["start"] = start_ts
        if end_ts:
            params["end"] = end_ts
        return await self._get("/api/internal/suspect", params)

    async def get_ops_runtime(self) -> dict[str, Any]:
        data = await self._get("/api/internal/ops/runtime")
        return data if isinstance(data, dict) else {}

    async def get_funding_rate_history(
        self, symbol: str, hours: int = 168, limit: int = 168
    ) -> dict[str, Any]:
        data = await self._get(
            "/api/internal/funding-rate",
            {"symbol": symbol, "hours": hours, "limit": limit},
        )
        return data if isinstance(data, dict) else {}

    async def close(self) -> None:
        if self._client is not None:
            await self._client.aclose()
            self._client = None


_singleton: JavaApiClient | None = None


def get_java_client() -> JavaApiClient:
    global _singleton
    if _singleton is None:
        _singleton = JavaApiClient()
    return _singleton
