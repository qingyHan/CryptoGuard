from unittest.mock import AsyncMock

import pytest

from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmResponse
from crypto_cognition_sidecar.reporting import monthly_review
from crypto_cognition_sidecar.reporting.monthly_review import MonthlyReviewer


@pytest.mark.asyncio
@pytest.mark.parametrize("model_available", [True, False])
async def test_monthly_reviewer(monkeypatch, model_available: bool):
    model_markdown = "# ⚠️ 月度认知复盘与诊断报告 (生成降级)\n模型正文"
    completion = AsyncMock(return_value=LlmResponse(
        text=model_markdown, model="fixture", correlation_id="fixture", purpose=LlmPurpose.REPORT_MONTHLY,
    )) if model_available else AsyncMock(side_effect=LlmUnavailableError("fixture unavailable"))
    monkeypatch.setattr(monthly_review, "complete_llm", completion)
    reviewer = MonthlyReviewer()
    result = await reviewer.generate_review(
        user_id=1001,
        year=2026,
        month=5,
        feedback_metric_status="AVAILABLE",
        feedback_sample_count=50,
        recommendation_acceptance_rate=0.62,
        decision_history_json='[{"decision": "WIDEN_GRID_INTERVAL", "reason": "high_volatility"}]',
    )
    completion.assert_awaited_once()
    if model_available:
        assert result.execution_path == "SIDECAR"
        assert result.report_markdown == model_markdown
        return
    assert result.execution_path == "DETERMINISTIC_FALLBACK"
    res = result.report_markdown
    assert res.startswith("# ⚠️ 月度认知复盘与诊断报告 (生成降级)")
    assert "全局建议接受率" in res
    assert "不是个人收益或表现指标" in res
    assert "损失厌恶" not in res
    assert "胜率" not in res
