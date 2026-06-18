import pytest

from app.report.monthly_reviewer import MonthlyReviewer


@pytest.mark.asyncio
async def test_monthly_reviewer():
    reviewer = MonthlyReviewer()
    res = await reviewer.generate_review(
        user_id=1001,
        year=2026,
        month=5,
        verdict_win_rate=0.62,
        decision_history_json='[{"decision": "WIDEN_GRID_INTERVAL", "reason": "high_volatility"}]'
    )
    assert res is not None
    assert "1001" in res or "报告" in res or "胜率" in res
