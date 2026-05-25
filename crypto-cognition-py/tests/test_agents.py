import pytest
from datetime import datetime
from app.agents.analyst_agent import AnalystAgent
from app.agents.risk_agent import RiskAgent
from app.agents.operator_agent import OperatorAgent
from app.agents.coordinating_agent import CoordinatingAgent
from app.schemas import CaseRecordSchema

@pytest.mark.asyncio
async def test_agents():
    # 1. Analyst Agent
    analyst = AnalystAgent()
    res = await analyst.analyze("BTCUSDT", "Why did BTC spike?")
    assert "market_trend" in res
    assert "confidence" in res
    assert "analysis_markdown" in res

    # 2. Risk Agent
    risk = RiskAgent()
    cases = [
        CaseRecordSchema(
            case_id="case_1",
            symbol="BTCUSDT",
            max_drawdown_30m=0.10,
            max_drawdown_2h=0.18,
            post_return_30m=-0.06
        ),
        CaseRecordSchema(
            case_id="case_2",
            symbol="BTCUSDT",
            max_drawdown_30m=0.08,
            max_drawdown_2h=0.12,
            post_return_30m=-0.04
        )
    ]
    risk_res = await risk.analyze_risk(
        user_id=1001,
        symbol="BTCUSDT",
        position_size=10000.0,
        similar_cases=cases
    )
    assert risk_res["risk_verdict"] == "HIGH"  # max drawdown > 15% (0.18)
    assert risk_res["current_exposure"] > 0
    assert risk_res["value_at_risk_5pct"] == -0.06

    # 3. Operator Agent
    operator = OperatorAgent()
    op_res = await operator.analyze_action(
        user_id=1001,
        symbol="BTCUSDT",
        risk_verdict="HIGH",
        max_historical_drawdown=0.18
    )
    assert op_res["action_type"] == "MITIGATE_EXPOSURE"
    assert op_res["signature"] is not None
    assert op_res["timestamp"] is not None

    # 4. Coordinating Agent
    coordinator = CoordinatingAgent()
    coord_res = await coordinator.federate(
        user_id=1001,
        symbol="BTCUSDT",
        query="Should I hedge BTC?",
        position_size=10000.0,
        similar_cases=cases
    )
    assert coord_res["symbol"] == "BTCUSDT"
    assert coord_res["market_trend"] is not None
    assert coord_res["risk_verdict"] == "HIGH"
    assert coord_res["action_type"] == "MITIGATE_EXPOSURE"
    assert coord_res["signature"] is not None
