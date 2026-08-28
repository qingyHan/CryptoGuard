import pytest

from crypto_cognition_sidecar.reporting.monthly_review import MonthlyReviewer


@pytest.mark.asyncio
async def test_monthly_reviewer():
    reviewer = MonthlyReviewer()
    res = await reviewer.generate_review(
        user_id=1001,
        year=2026,
        month=5,
        feedback_metric_status="AVAILABLE",
        feedback_sample_count=50,
        recommendation_acceptance_rate=0.62,
        decision_history_json='[{"decision": "WIDEN_GRID_INTERVAL", "reason": "high_volatility"}]',
    )
    assert res.startswith("# ⚠️ 月度认知复盘与诊断报告 (生成降级)")
    assert "全局建议接受率" in res
    assert "不是个人收益或表现指标" in res
    assert "损失厌恶" not in res
    assert "胜率" not in res
