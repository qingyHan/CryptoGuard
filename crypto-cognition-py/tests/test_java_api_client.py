"""验证 Python→Java HTTP 边界的路径与协议失败语义。"""

from __future__ import annotations

import httpx
import pytest

from crypto_cognition_sidecar.integrations.java_api.client import JavaApiClient, JavaApiError


@pytest.mark.asyncio
async def test_alert_id_is_encoded_as_one_path_segment():
    observed_raw_paths: list[bytes] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        observed_raw_paths.append(request.url.raw_path)
        return httpx.Response(404, json={"detail": "missing"})

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    try:
        result = await client.get_alert_by_id("../../ops/runtime")
    finally:
        await client.close()

    assert result is None
    assert observed_raw_paths == [b"/api/internal/alert/..%2F..%2Fops%2Fruntime"]


@pytest.mark.asyncio
async def test_invalid_java_json_is_translated_to_boundary_error():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200, content=b"not-json", headers={"content-type": "application/json"}
        )

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    try:
        with pytest.raises(JavaApiError) as error:
            await client.get_ops_runtime()
    finally:
        await client.close()

    assert error.value.status == 502
    assert error.value.detail == "invalid JSON response"


@pytest.mark.asyncio
async def test_success_http_status_with_unavailable_envelope_is_boundary_error():
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "klines": [],
                "count": 0,
                "error": "internal_data_unavailable",
                "errorType": "CLICKHOUSE_UNAVAILABLE",
            },
        )

    client = JavaApiClient()
    client._client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    try:
        with pytest.raises(JavaApiError) as error:
            await client.get_kline("BTC-USDT")
    finally:
        await client.close()

    assert error.value.status == 503
    assert error.value.detail == "internal_data_unavailable:CLICKHOUSE_UNAVAILABLE"
