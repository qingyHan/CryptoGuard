from __future__ import annotations

from unittest.mock import AsyncMock, MagicMock

import pytest

from crypto_cognition_sidecar.agent import checkpoint


@pytest.mark.asyncio
async def test_checkpoint_connection_is_isolated_and_bounded():
    connection = AsyncMock()

    await checkpoint.AgentCheckpointManager._configure_connection(connection)

    connection.execute.assert_any_await(checkpoint.CHECKPOINT_SEARCH_PATH_SQL)
    connection.execute.assert_any_await("SET statement_timeout = '2000ms'")
    connection.execute.assert_any_await("SET lock_timeout = '1000ms'")


@pytest.mark.asyncio
async def test_lease_verifier_uses_the_checkpoint_connection():
    connection = MagicMock()
    cursor = AsyncMock()
    cursor.fetchone.return_value = {"?column?": 1}
    cursor_context = AsyncMock()
    cursor_context.__aenter__.return_value = cursor
    connection.cursor.return_value = cursor_context

    verifier = checkpoint.postgres_lease_verifier("session", "request", "owner")

    assert await verifier(connection) is True
    cursor.execute.assert_awaited_once_with(
        checkpoint._RUN_LEASE_QUERY,
        ("session", "request", "owner"),
    )


def test_checkpoint_manager_does_not_claim_readiness_before_pool_is_open():
    manager = checkpoint.AgentCheckpointManager()
    assert manager.available is False


def test_checkpoint_manager_exposes_migration_setup_entrypoint():
    """迁移命令必须调用管理器方法，而不是误落入验证器的局部函数。"""
    manager = checkpoint.AgentCheckpointManager()
    assert callable(manager.setup)
