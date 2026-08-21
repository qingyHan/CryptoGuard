"""全局异常响应不得向调用方泄露内部异常文本。"""

from __future__ import annotations

import json

import pytest

from crypto_cognition_sidecar.main import global_exception_handler


@pytest.mark.asyncio
async def test_global_exception_response_is_stable_and_redacted():
    response = await global_exception_handler(
        None,  # type: ignore[arg-type] - 处理器当前不读取请求对象
        RuntimeError("postgres password=secret-value"),
    )

    payload = json.loads(response.body)
    assert response.status_code == 500
    assert payload == {"detail": "Internal Server Error"}
    assert "secret-value" not in response.body.decode()
