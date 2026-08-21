import pytest

from crypto_cognition_sidecar.config import ClickHouseSettings, PostgresSettings, RedisSettings
from crypto_cognition_sidecar.llm.call_logger import LlmCallLogger


def test_redis_tls_uses_rediss_scheme(monkeypatch):
    monkeypatch.setenv("REDIS_HOST", "redis.prod.invalid")
    monkeypatch.setenv("REDIS_PORT", "6380")
    monkeypatch.setenv("REDIS_SSL_ENABLED", "true")
    # 不允许工作区 .env 中的本地密码改变本测试只验证 TLS scheme 的前提。
    monkeypatch.setenv("REDIS_PASSWORD", "")

    settings = RedisSettings()

    assert settings.url == "rediss://redis.prod.invalid:6380/2"


def test_managed_database_tls_settings_accept_strict_modes(monkeypatch):
    monkeypatch.setenv("PG_SSLMODE", "verify-full")
    monkeypatch.setenv("CLICKHOUSE_SECURE", "true")

    assert PostgresSettings().pg_sslmode == "verify-full"
    assert ClickHouseSettings().clickhouse_secure is True


@pytest.mark.asyncio
async def test_clickhouse_logger_passes_secure_transport(monkeypatch):
    captured = {}
    expected_client = object()

    async def get_async_client(**kwargs):
        captured.update(kwargs)
        return expected_client

    monkeypatch.setenv("CLICKHOUSE_SECURE", "true")
    monkeypatch.setattr(
        "crypto_cognition_sidecar.llm.call_logger.clickhouse_connect.get_async_client",
        get_async_client,
    )
    logger = LlmCallLogger()

    assert await logger._c() is expected_client
    assert captured["secure"] is True
