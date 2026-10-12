"""LlmGateway 单元测试 — 验证三级降级链与缓存"""

from __future__ import annotations

from unittest.mock import AsyncMock, MagicMock

import pytest

from crypto_cognition_sidecar.llm import FallbackStrategy, LlmPurpose, LlmRequest, LlmResponse
from crypto_cognition_sidecar.llm.budget import BudgetReservation
from crypto_cognition_sidecar.llm.gateway import LlmGateway


@pytest.fixture
def fresh_gateway():
    """每个测试拿一个全新的 Gateway 实例（绕过 lru_cache）"""
    gw = LlmGateway()
    # mock 内部依赖
    gw._budget = AsyncMock()
    gw._budget.reserve = AsyncMock(
        return_value=BudgetReservation(allowed=True, tracked=False, tokens=100)
    )
    gw._budget.settle = AsyncMock()
    gw._budget.record_spent = AsyncMock()
    gw._cache = AsyncMock()
    gw._cache.get = AsyncMock(return_value=None)
    gw._cache.put = AsyncMock()
    gw._logger = AsyncMock()
    gw._logger.record = AsyncMock()
    return gw


def _req(purpose=LlmPurpose.GENERIC):
    return LlmRequest(
        purpose=purpose,
        prompt="test",
        max_tokens=100,
        temperature=0.1,
        budget_tokens=100,
    )


def _resp(text="ok", provider="openai-compatible"):
    return LlmResponse(
        text=text,
        model="test-model",
        provider=provider,
        purpose=LlmPurpose.GENERIC,
        correlation_id="test",
        tokens_in=10,
        tokens_out=20,
        latency_ms=100,
    )


@pytest.mark.asyncio
async def test_cross_request_cache_is_not_used(fresh_gateway):
    """跨请求缓存不参与推理，避免旧证据污染新请求。"""
    cached = _resp(text="from-cache")
    fresh_gateway._cache.get = AsyncMock(return_value=cached)
    primary = MagicMock()
    primary.complete = AsyncMock(return_value=_resp(text="from-primary"))
    primary.model_id = "primary-model"
    fresh_gateway._primary = primary

    result = await fresh_gateway.complete(_req())
    assert result.text == "from-primary"
    assert result.cached is False
    fresh_gateway._cache.get.assert_not_called()


@pytest.mark.asyncio
async def test_primary_success(fresh_gateway):
    """primary 调用成功时返回 primary 响应"""
    primary = MagicMock()
    primary.complete = AsyncMock(return_value=_resp(text="from-primary"))
    primary.model_id = "primary-model"
    fresh_gateway._primary = primary

    result = await fresh_gateway.complete(_req())
    assert result.text == "from-primary"
    assert result.fallback_used is False
    primary.complete.assert_called_once()


@pytest.mark.asyncio
async def test_primary_fail_secondary_success(fresh_gateway):
    """primary 抛错 → secondary 成功 → 返回 secondary 响应且 fallback_used=True"""
    primary = MagicMock()
    primary.complete = AsyncMock(side_effect=RuntimeError("primary down"))
    primary.model_id = "primary-model"

    secondary = MagicMock()
    secondary.complete = AsyncMock(
        return_value=_resp(text="from-secondary", provider="openai-compatible")
    )

    fresh_gateway._primary = primary
    fresh_gateway._secondary = secondary

    result = await fresh_gateway.complete(_req())
    assert result.text == "from-secondary"
    assert result.fallback_used is True
    assert result.fallback_reason == "primary_failure"


@pytest.mark.asyncio
async def test_secondary_only_success_is_not_a_primary_failure(fresh_gateway):
    """显式选择备用模型不是降级，不能制造主模型失败的审计与页面状态。"""
    primary = MagicMock()
    primary.complete = AsyncMock()
    secondary = MagicMock()
    secondary.complete = AsyncMock(return_value=_resp(text="selected-secondary"))
    fresh_gateway._primary = primary
    fresh_gateway._secondary = secondary
    req = _req()
    req.fallback_strategy = FallbackStrategy.SECONDARY_ONLY

    result = await fresh_gateway.complete(req)

    primary.complete.assert_not_called()
    secondary.complete.assert_awaited_once()
    assert result.fallback_used is False
    assert result.fallback_reason is None
    fresh_gateway._logger.record.assert_awaited_once_with(result)


@pytest.mark.asyncio
async def test_all_llm_fail_template_fallback(fresh_gateway):
    """主+次全失败 → 走 template_fallback"""
    primary = MagicMock()
    primary.complete = AsyncMock(side_effect=RuntimeError("primary down"))
    primary.model_id = "primary-model"

    secondary = MagicMock()
    secondary.complete = AsyncMock(side_effect=RuntimeError("secondary down"))

    fresh_gateway._primary = primary
    fresh_gateway._secondary = secondary

    result = await fresh_gateway.complete(
        _req(),
        template_fallback=lambda: "TEMPLATE-OK",
    )
    assert result.text == "TEMPLATE-OK"
    assert result.is_template is True
    assert result.provider == "template"


@pytest.mark.asyncio
async def test_budget_exceeded_template(fresh_gateway):
    """预算超限直接走模板"""
    fresh_gateway._budget.reserve = AsyncMock(
        return_value=BudgetReservation(allowed=False, tracked=True, tokens=100)
    )
    primary = MagicMock()
    primary.complete = AsyncMock(return_value=_resp(text="unused"))
    primary.model_id = "primary-model"
    fresh_gateway._primary = primary

    result = await fresh_gateway.complete(
        _req(),
        template_fallback=lambda: "BUDGET-BLOCKED",
    )
    assert result.text == "BUDGET-BLOCKED"
    assert result.is_template is True
    assert result.fallback_reason == "budget_exceeded"
    primary.complete.assert_not_called()


@pytest.mark.asyncio
async def test_missing_llm_configuration_is_reported_before_budget(fresh_gateway):
    result = await fresh_gateway.complete(
        _req(),
        template_fallback=lambda: "LLM-BLOCKED",
    )

    assert result.text == "LLM-BLOCKED"
    assert result.fallback_reason == "llm_not_configured"
    fresh_gateway._budget.reserve.assert_not_called()


@pytest.mark.asyncio
async def test_primary_only_strategy_no_fallback(fresh_gateway):
    """PRIMARY_ONLY 策略：primary 失败直接抛错，不走 secondary"""
    primary = MagicMock()
    primary.complete = AsyncMock(side_effect=RuntimeError("boom"))
    primary.model_id = "primary-model"
    fresh_gateway._primary = primary

    req = _req()
    req.fallback_strategy = FallbackStrategy.PRIMARY_ONLY
    with pytest.raises(RuntimeError, match="boom"):
        await fresh_gateway.complete(req)
