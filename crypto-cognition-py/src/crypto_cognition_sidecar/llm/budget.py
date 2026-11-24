"""Token 预算控制器（Redis 滑动窗口计量）

Key 设计：
- 日级: cognition:py:budget:daily:yyyy-MM-dd     TTL 48h
- 月级: cognition:py:budget:monthly:yyyy-MM       TTL 35d

调用方式：
    bc = BudgetController()
    if not bc.can_spend(tokens=2000, purpose=...):
        raise BudgetExceededError
    ... do LLM call ...
    bc.record_spent(tokens, purpose)

策略：
- usage / daily_budget < warn_threshold (默认 0.80) → 正常
- usage / daily_budget >= warn_threshold → 触发 Slack 告警（一次）
- usage / daily_budget >= hard_limit (默认 1.0) → 拒绝调用
"""

from __future__ import annotations

import asyncio
import logging
import time
import uuid
from dataclasses import dataclass
from datetime import UTC, datetime

import httpx
import redis.asyncio as redis_aio
from tenacity import AsyncRetrying, stop_after_attempt, wait_fixed

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger("crypto_cognition_sidecar.llm.budget")


class BudgetExceededError(Exception):
    """硬阈值超限抛此异常。"""

    def __init__(self, usage: int, limit: int, scope: str):
        super().__init__(f"Budget {scope} exceeded: {usage}/{limit} tokens")
        self.usage = usage
        self.limit = limit
        self.scope = scope


@dataclass(frozen=True)
class BudgetReservation:
    """一次跨实例预算预留的结果。"""

    allowed: bool
    tracked: bool
    tokens: int
    purpose: LlmPurpose | str = LlmPurpose.GENERIC
    day_key: str | None = None
    month_key: str | None = None
    purpose_key: str | None = None
    reservation_key: str | None = None


class BudgetController:
    _DAILY_PREFIX = "cognition:py:budget:daily:"
    _MONTHLY_PREFIX = "cognition:py:budget:monthly:"
    _WARN_FLAG_PREFIX = "cognition:py:budget:warned:"
    _RESERVATION_PREFIX = "cognition:py:budget:reservation:"
    _PENDING_RESERVATIONS_KEY = "cognition:py:budget:pending"
    _RESERVATION_TTL_SECONDS = 600
    _RESERVE_SCRIPT = """
local amount = tonumber(ARGV[1])
local daily_limit = tonumber(ARGV[2])
local monthly_limit = tonumber(ARGV[3])
local now = tonumber(ARGV[6])
local reservation_expiry = tonumber(ARGV[7])
if redis.call('EXISTS', KEYS[4]) == 1 then
  return -1
end

-- Reconcile abandoned reservations before enforcing the next request.  The
-- reservation value outlives its zset deadline so a crashed worker can be
-- compensated by the next caller without a separate scheduler.
local expired = redis.call('ZRANGEBYSCORE', KEYS[5], '-inf', now)
for _, reservation_key in ipairs(expired) do
  local value = redis.call('GET', reservation_key)
  if value then
    local day_key, month_key, purpose_key, reserved = string.match(value, '([^|]+)|([^|]+)|([^|]+)|(%d+)')
    if day_key and reserved then
      local amount_to_release = tonumber(reserved)
      redis.call('SET', day_key, math.max(0, tonumber(redis.call('GET', day_key) or '0') - amount_to_release), 'KEEPTTL')
      redis.call('SET', month_key, math.max(0, tonumber(redis.call('GET', month_key) or '0') - amount_to_release), 'KEEPTTL')
      redis.call('SET', purpose_key, math.max(0, tonumber(redis.call('GET', purpose_key) or '0') - amount_to_release), 'KEEPTTL')
    end
    redis.call('DEL', reservation_key)
  end
  redis.call('ZREM', KEYS[5], reservation_key)
end

local daily = tonumber(redis.call('GET', KEYS[1]) or '0')
local monthly = tonumber(redis.call('GET', KEYS[2]) or '0')
if daily + amount > daily_limit or monthly + amount > monthly_limit then
  return 0
end
redis.call('INCRBY', KEYS[1], amount)
redis.call('EXPIRE', KEYS[1], ARGV[4])
redis.call('INCRBY', KEYS[2], amount)
redis.call('EXPIRE', KEYS[2], ARGV[5])
redis.call('INCRBY', KEYS[3], amount)
redis.call('EXPIRE', KEYS[3], ARGV[4])
redis.call('SET', KEYS[4], KEYS[1] .. '|' .. KEYS[2] .. '|' .. KEYS[3] .. '|' .. amount, 'EX', ARGV[8], 'NX')
redis.call('ZADD', KEYS[5], reservation_expiry, KEYS[4])
return 1
"""
    _SETTLE_SCRIPT = """
if not redis.call('GET', KEYS[4]) then
  return 0
end
local delta = tonumber(ARGV[1])
local daily = math.max(0, tonumber(redis.call('GET', KEYS[1]) or '0') + delta)
local monthly = math.max(0, tonumber(redis.call('GET', KEYS[2]) or '0') + delta)
local purpose = math.max(0, tonumber(redis.call('GET', KEYS[3]) or '0') + delta)
redis.call('SET', KEYS[1], daily, 'EX', ARGV[2])
redis.call('SET', KEYS[2], monthly, 'EX', ARGV[3])
redis.call('SET', KEYS[3], purpose, 'EX', ARGV[2])
redis.call('DEL', KEYS[4])
redis.call('ZREM', KEYS[5], KEYS[4])
return 1
"""

    def __init__(self) -> None:
        s = get_settings()
        self._settings = s
        self._redis: redis_aio.Redis | None = None
        self._client_lock = asyncio.Lock()

    async def _client(self) -> redis_aio.Redis:
        if self._redis is None:
            async with self._client_lock:
                if self._redis is None:
                    self._redis = redis_aio.from_url(
                        self._settings.redis.url, decode_responses=True
                    )
        return self._redis

    @staticmethod
    def _day_key() -> str:
        return BudgetController._DAILY_PREFIX + datetime.now(UTC).date().isoformat()

    @staticmethod
    def _month_key() -> str:
        return BudgetController._MONTHLY_PREFIX + datetime.now(UTC).strftime("%Y-%m")

    def _is_fail_closed(self) -> bool:
        if bool(getattr(self._settings, "budget_fail_closed", False)):
            return True
        if bool(getattr(self._settings, "is_prod", False)):
            return True
        budget = getattr(self._settings, "budget", None)
        explicit = getattr(budget, "budget_fail_open_on_redis_error", None)
        if explicit is not None:
            return not bool(explicit)
        return False

    async def current_usage(self) -> tuple[int, int]:
        """返回 (daily_usage, monthly_usage)；fail-closed 策略下 Redis 不可用时拒绝继续消费。"""
        try:
            r = await self._client()
            d = int(await r.get(self._day_key()) or 0)
            m = int(await r.get(self._month_key()) or 0)
            return d, m
        except Exception as e:
            if self._is_fail_closed():
                logger.error("Budget read failed under fail-closed policy; refusing spend: %s", e)
                raise
            logger.warning("Budget read failed (fail-open): %s", e)
            return 0, 0

    async def can_spend(self, tokens: int) -> bool:
        """兼容旧调用方的只读预算检查；新调用应使用 reserve。"""
        s = self._settings.budget
        try:
            d, m = await self.current_usage()
            if d + tokens > int(s.budget_daily_tokens * s.budget_hard_limit):
                return False
            if m + tokens > int(s.budget_monthly_tokens * s.budget_hard_limit):
                return False
            return True
        except Exception as e:
            fail_closed = self._is_fail_closed()
            logger.warning(
                "Budget check failed (%s): %s", "fail-closed" if fail_closed else "fail-open", e
            )
            return not fail_closed

    async def reserve(
        self, tokens: int, purpose: LlmPurpose | str = LlmPurpose.GENERIC
    ) -> BudgetReservation:
        """以 Redis Lua 原子预留预算，避免检查与记账之间的并发竞态。

        开发环境 Redis 不可用时保留 fail-open 兼容行为并返回 tracked=False；生产环境
        改为 fail-closed，避免硬上限在预算存储故障时被绕过。
        """
        if tokens <= 0:
            return BudgetReservation(allowed=True, tracked=False, tokens=0, purpose=purpose)
        s = self._settings.budget
        try:
            r = await self._client()
            day_key = self._day_key()
            month_key = self._month_key()
            purpose_key = (
                f"{day_key}:purpose:{purpose if isinstance(purpose, str) else purpose.value}"
            )
            reservation_key = self._RESERVATION_PREFIX + uuid.uuid4().hex
            now_epoch = int(time.time())
            result = await r.eval(
                self._RESERVE_SCRIPT,
                5,
                day_key,
                month_key,
                purpose_key,
                reservation_key,
                self._PENDING_RESERVATIONS_KEY,
                tokens,
                int(s.budget_daily_tokens * s.budget_hard_limit),
                int(s.budget_monthly_tokens * s.budget_hard_limit),
                48 * 3600,
                35 * 86400,
                now_epoch,
                now_epoch + self._RESERVATION_TTL_SECONDS,
                48 * 3600,
            )
            return BudgetReservation(
                allowed=int(result) == 1,
                tracked=True,
                tokens=tokens,
                purpose=purpose,
                day_key=day_key,
                month_key=month_key,
                purpose_key=purpose_key,
                reservation_key=reservation_key,
            )
        except Exception as e:
            fail_closed = self._is_fail_closed()
            policy = "fail-closed" if fail_closed else "fail-open"
            logger.warning("Atomic budget reservation failed (%s): %s", policy, e)
            return BudgetReservation(
                allowed=not fail_closed,
                tracked=False,
                tokens=tokens,
                purpose=purpose,
            )

    async def settle(
        self,
        reservation: BudgetReservation,
        actual_tokens: int,
        purpose: LlmPurpose | str = LlmPurpose.GENERIC,
    ) -> None:
        """把预留额度调整为实际消耗；失败调用传 actual_tokens=0 释放预留。"""
        if reservation is None:
            return
        actual_tokens = max(0, int(actual_tokens))
        if not reservation.tracked:
            await self.record_spent(actual_tokens, purpose)
            return
        try:
            r = await self._client()
            # 结算必须使用预留时捕获的账本 key；跨午夜不能把旧预留释放到新日期。
            day_key = reservation.day_key or self._day_key()
            month_key = reservation.month_key or self._month_key()
            reservation_purpose = reservation.purpose
            purpose_key = reservation.purpose_key or (
                f"{day_key}:purpose:{reservation_purpose if isinstance(reservation_purpose, str) else reservation_purpose.value}"
            )
            if not reservation.reservation_key:
                raise RuntimeError("tracked budget reservation is missing reservation key")
            delta = actual_tokens - reservation.tokens
            last_error: Exception | None = None
            for attempt in range(3):
                try:
                    await r.eval(
                        self._SETTLE_SCRIPT,
                        5,
                        day_key,
                        month_key,
                        purpose_key,
                        reservation.reservation_key,
                        self._PENDING_RESERVATIONS_KEY,
                        delta,
                        48 * 3600,
                        35 * 86400,
                    )
                    last_error = None
                    break
                except Exception as exc:
                    last_error = exc
                    if attempt < 2:
                        await asyncio.sleep(0.05 * (attempt + 1))
            if last_error is not None:
                raise last_error
            await self._maybe_alert(day_key)
        except Exception as e:
            # 预留记录具有明确的 Redis 有效期，瞬时结算失败不会永久占用额度；
            # 这里保留显式错误日志，避免静默隐藏账务差异。
            logger.error(
                "Atomic budget settlement failed after retries; reservation will expire: %s", e
            )

    async def record_spent(
        self, tokens: int, purpose: LlmPurpose | str = LlmPurpose.GENERIC
    ) -> None:
        """异步上报消耗。Redis 不可用时忽略；不影响主流程。"""
        if tokens <= 0:
            return
        try:
            r = await self._client()
            day_key = self._day_key()
            month_key = self._month_key()
            pipe = r.pipeline()
            pipe.incrby(day_key, tokens)
            pipe.expire(day_key, 48 * 3600)
            pipe.incrby(month_key, tokens)
            pipe.expire(month_key, 35 * 86400)
            # 按 purpose 分桶（便于审计）
            purpose_key = (
                f"{day_key}:purpose:{purpose if isinstance(purpose, str) else purpose.value}"
            )
            pipe.incrby(purpose_key, tokens)
            pipe.expire(purpose_key, 48 * 3600)
            await pipe.execute()

            # 检查阈值并触发 Slack（一次性）
            await self._maybe_alert(day_key)
        except Exception as e:
            logger.debug("Budget record failed (non-fatal): %s", e)

    async def _maybe_alert(self, day_key: str) -> None:
        s = self._settings.budget
        if not s.budget_slack_webhook_url:
            return
        try:
            r = await self._client()
            usage = int(await r.get(day_key) or 0)
            if usage < int(s.budget_daily_tokens * s.budget_warn_threshold):
                return
            warn_key = self._WARN_FLAG_PREFIX + day_key
            claimed = await r.set(warn_key, "1", nx=True, ex=48 * 3600)
            if not claimed:
                return

            pct = usage / s.budget_daily_tokens * 100
            payload = {
                "text": f":warning: Cognition LLM 预算告警\n当日 Token 已使用 {usage:,} / {s.budget_daily_tokens:,} ({pct:.1f}%)\n阈值 {s.budget_warn_threshold * 100:.0f}% 已触发"
            }
            try:
                async for attempt in AsyncRetrying(
                    stop=stop_after_attempt(2), wait=wait_fixed(2), reraise=True
                ):
                    with attempt:
                        async with httpx.AsyncClient(timeout=5) as client:
                            response = await client.post(s.budget_slack_webhook_url, json=payload)
                            response.raise_for_status()
            except Exception:
                # 通知失败不应永久占用防重标记；下一次结算仍需有机会重试。
                await r.delete(warn_key)
                raise
            logger.warning("Budget Slack alert sent (usage=%d / %d)", usage, s.budget_daily_tokens)
        except Exception as e:
            logger.debug("Slack alert delivery failed: %s", e)

    async def close(self) -> None:
        if self._redis is not None:
            await self._redis.aclose()
            self._redis = None


_singleton: BudgetController | None = None


def get_budget_controller() -> BudgetController:
    global _singleton
    if _singleton is None:
        _singleton = BudgetController()
    return _singleton
