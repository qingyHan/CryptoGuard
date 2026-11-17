"""预算预留与结算的并发契约测试。"""

from __future__ import annotations

from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest

from crypto_cognition_sidecar.llm.budget import BudgetController
from crypto_cognition_sidecar.llm.schemas import LlmPurpose


class FakeRedis:
    def __init__(self, result: int = 1):
        self.result = result
        self.calls: list[tuple] = []

    async def eval(self, *args):
        self.calls.append(args)
        return self.result


def controller_with_redis(fake_redis: FakeRedis) -> BudgetController:
    controller = BudgetController()
    controller._settings = SimpleNamespace(
        budget=SimpleNamespace(
            budget_daily_tokens=1000,
            budget_monthly_tokens=5000,
            budget_hard_limit=1.0,
        )
    )
    controller._client = AsyncMock(return_value=fake_redis)
    return controller


@pytest.mark.asyncio
async def test_reserve_uses_atomic_script_and_returns_tracked_result():
    redis = FakeRedis(result=1)
    controller = controller_with_redis(redis)

    reservation = await controller.reserve(120, LlmPurpose.WHY_ENGINE)

    assert reservation.allowed is True
    assert reservation.tracked is True
    assert reservation.tokens == 120
    assert reservation.purpose == LlmPurpose.WHY_ENGINE
    assert len(redis.calls) == 1
    assert redis.calls[0][1] == 5
    assert reservation.reservation_key is not None


@pytest.mark.asyncio
async def test_reserve_rejects_atomic_limit_result():
    controller = controller_with_redis(FakeRedis(result=0))

    reservation = await controller.reserve(120)

    assert reservation.allowed is False
    assert reservation.tracked is True


@pytest.mark.asyncio
async def test_settle_adjusts_tracked_reservation_by_actual_tokens():
    redis = FakeRedis(result=1)
    controller = controller_with_redis(redis)
    reservation = await controller.reserve(120, "agent")

    await controller.settle(reservation, 80, "agent")

    assert len(redis.calls) == 2
    settle_call = redis.calls[1]
    assert settle_call[1] == 5
    assert settle_call[7] == -40
    assert settle_call[5] == reservation.reservation_key


@pytest.mark.asyncio
async def test_untracked_reservation_preserves_fail_open_actual_recording():
    controller = BudgetController()
    controller._client = AsyncMock(side_effect=RuntimeError("redis down"))
    controller.record_spent = AsyncMock()

    reservation = await controller.reserve(50)
    await controller.settle(reservation, 37, LlmPurpose.GENERIC)

    assert reservation.allowed is True
    assert reservation.tracked is False
    controller.record_spent.assert_awaited_once_with(37, LlmPurpose.GENERIC)


@pytest.mark.asyncio
async def test_production_reservation_fails_closed_when_redis_is_down():
    controller = BudgetController()
    controller._settings = SimpleNamespace(
        is_prod=True,
        budget=SimpleNamespace(
            budget_daily_tokens=1000,
            budget_monthly_tokens=5000,
            budget_hard_limit=1.0,
        ),
    )
    controller._client = AsyncMock(side_effect=RuntimeError("redis down"))

    reservation = await controller.reserve(50)

    assert reservation.allowed is False
    assert reservation.tracked is False


@pytest.mark.asyncio
async def test_non_prod_reservation_can_opt_into_fail_closed_policy():
    controller = BudgetController()
    controller._settings = SimpleNamespace(
        is_prod=False,
        budget=SimpleNamespace(
            budget_daily_tokens=1000,
            budget_monthly_tokens=5000,
            budget_hard_limit=1.0,
            budget_fail_open_on_redis_error=False,
        ),
    )
    controller._client = AsyncMock(side_effect=RuntimeError("redis down"))

    reservation = await controller.reserve(50)

    assert reservation.allowed is False
    assert reservation.tracked is False


@pytest.mark.asyncio
async def test_zero_reservation_does_not_touch_redis():
    redis = FakeRedis()
    controller = controller_with_redis(redis)

    reservation = await controller.reserve(0)

    assert reservation.allowed is True
    assert reservation.tracked is False
    assert redis.calls == []
