"""LLM 成本核算契约。

历史问题：``LlmCallLogger.record()`` 的 ``cost_usd`` 参数从未被 Gateway 传值，
``cog_llm_call_log.cost_usd`` 因此恒为 0，而 Grafana 的"LLM 成本与时延审计面板"
仍在按该列画"总花费"和"成本趋势"——面板看着有数据，其实全是 0。

修复口径：成本由 logger 依据可配置价目表自行计算；**价目未配置时保持 0，
并把 status 标为 unpriced**，而不是编一个估算值冒充真实成本。
"""

from __future__ import annotations

import pytest

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.call_logger import LlmCallLogger, compute_cost_usd
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmResponse


def _response(tokens_in: int = 1_000_000, tokens_out: int = 500_000) -> LlmResponse:
    return LlmResponse(
        text="ok",
        model="test-model",
        purpose=LlmPurpose.GENERIC,
        correlation_id="corr",
        tokens_in=tokens_in,
        tokens_out=tokens_out,
    )


def test_cost_is_computed_from_configured_prices(monkeypatch):
    monkeypatch.setenv("COGNITION_LLM_PRICE_INPUT_PER_1M_USD", "3.0")
    monkeypatch.setenv("COGNITION_LLM_PRICE_OUTPUT_PER_1M_USD", "15.0")
    get_settings.cache_clear()

    # 100 万输入 token 按 3 美元，加 50 万输出 token 按 15 美元，共 10.5 美元。
    assert compute_cost_usd(_response()) == pytest.approx(10.5)

    get_settings.cache_clear()


def test_cost_stays_zero_when_prices_are_not_configured(monkeypatch):
    monkeypatch.delenv("COGNITION_LLM_PRICE_INPUT_PER_1M_USD", raising=False)
    monkeypatch.delenv("COGNITION_LLM_PRICE_OUTPUT_PER_1M_USD", raising=False)
    get_settings.cache_clear()

    assert compute_cost_usd(_response()) == 0.0

    get_settings.cache_clear()


def test_status_marks_unpriced_calls_so_dashboards_are_not_misread(monkeypatch):
    monkeypatch.delenv("COGNITION_LLM_PRICE_INPUT_PER_1M_USD", raising=False)
    monkeypatch.delenv("COGNITION_LLM_PRICE_OUTPUT_PER_1M_USD", raising=False)
    get_settings.cache_clear()

    assert LlmCallLogger.resolve_status(_response()) == "unpriced"

    get_settings.cache_clear()


def test_status_is_ok_when_priced(monkeypatch):
    monkeypatch.setenv("COGNITION_LLM_PRICE_INPUT_PER_1M_USD", "3.0")
    monkeypatch.setenv("COGNITION_LLM_PRICE_OUTPUT_PER_1M_USD", "15.0")
    get_settings.cache_clear()

    assert LlmCallLogger.resolve_status(_response()) == "ok"

    get_settings.cache_clear()


def test_template_fallback_status_wins_over_pricing(monkeypatch):
    monkeypatch.delenv("COGNITION_LLM_PRICE_INPUT_PER_1M_USD", raising=False)
    get_settings.cache_clear()

    template = LlmResponse(
        text="[fallback] LLM unavailable",
        model="local-template",
        provider="template",
        purpose=LlmPurpose.GENERIC,
        correlation_id="corr",
        is_template=True,
    )
    assert LlmCallLogger.resolve_status(template) == "template_fallback"
    # 模板降级不消费 token，成本必然为 0
    assert compute_cost_usd(template) == 0.0

    get_settings.cache_clear()
