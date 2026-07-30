"""包版本、HTTP 元数据与跨运行时调用头必须共用单一版本源。"""

import pytest

from crypto_cognition_sidecar import __version__
from crypto_cognition_sidecar.integrations.java_api.client import JavaApiClient
from crypto_cognition_sidecar.main import app


@pytest.mark.asyncio
async def test_runtime_metadata_uses_package_version():
    client = JavaApiClient()
    http_client = await client._ensure()
    try:
        assert app.version == __version__
        assert http_client.headers["X-Internal-Caller"] == f"crypto-cognition-py/{__version__}"
    finally:
        await client.close()
