from __future__ import annotations

import pytest

from app.agent.schemas import AgentResponse, ChatStep
from app.routers.brief import BriefGenerateRequest, generate_brief


class FakeOrchestrator:
    def __init__(self, answer: str) -> None:
        self.answer = answer
        self.requests: list[dict] = []

    async def run(self, session_id: str, symbol: str, query: str, chat_history=None) -> AgentResponse:
        self.requests.append({"session_id": session_id, "symbol": symbol, "query": query})
        return AgentResponse(
            session_id=session_id,
            answer=self.answer,
            steps=[
                ChatStep(
                    step_index=0,
                    action_name="query_alerts",
                    action_input={"symbol": symbol},
                    observation={"count": 1},
                    is_final=False,
                )
            ],
            total_tokens=17,
            total_latency_ms=12,
            correlation_id="brief-test",
        )


class FakeJavaClient:
    def __init__(self, hit_rate=None) -> None:
        self.hit_rate = hit_rate
        self.calls: list[dict] = []

    async def get_historical_hit_rate(self, symbol: str, signal: str, horizon_minutes: int = 30):
        self.calls.append({"symbol": symbol, "signal": signal, "horizon_minutes": horizon_minutes})
        return self.hit_rate


def _req(**metadata):
    return BriefGenerateRequest(
        alert_id="alert-1",
        symbol="BTC-USDT",
        alert_type="ARBITRAGE_OPPORTUNITY",
        severity="HIGH",
        trigger_time=1781275841000,
        metadata=metadata,
    )


@pytest.mark.asyncio
async def test_generate_brief_uses_direction_signal_for_historical_hit_rate(monkeypatch):
    orchestrator = FakeOrchestrator("价差扩大，需要人工复核 [e0]。")
    java = FakeJavaClient({"sampleCount": 2, "winRate": 0.5, "avgReturn30m": 0.008})
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY", netSpreadPct=0.25))

    assert response.is_advisory_only is True
    assert response.historical_hit_rate is not None
    assert response.historical_hit_rate.win_rate == 0.5
    assert response.historical_hit_rate.avg_return30m == 0.008
    assert java.calls == [{"symbol": "BTC-USDT", "signal": "BUY", "horizon_minutes": 30}]
    assert response.net_spread_pct == 0.25
    assert response.evidence_refs[0].node_id == "e0"


@pytest.mark.asyncio
async def test_generate_brief_returns_null_hit_rate_when_signal_unknown(monkeypatch):
    orchestrator = FakeOrchestrator("当前缺少可确定方向信号 [e0]。")
    java = FakeJavaClient({"sampleCount": 1, "winRate": 1.0, "avgReturn30m": 0.01})
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(spreadPct=0.1))

    assert response.historical_hit_rate is None
    assert java.calls == []


@pytest.mark.asyncio
async def test_generate_brief_sanitizes_executable_recommendations(monkeypatch):
    orchestrator = FakeOrchestrator("立即下单买入 BTC [e0]。")
    java = FakeJavaClient()
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert "下单" not in response.recommendation
    assert "买入" not in response.recommendation
    assert response.is_advisory_only is True


@pytest.mark.asyncio
async def test_generate_brief_sanitizes_english_execution_words(monkeypatch):
    orchestrator = FakeOrchestrator("Place order to buy BTC now [e0].")
    java = FakeJavaClient()
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert "Place order" not in response.recommendation
    assert "buy BTC" not in response.recommendation
    assert response.is_advisory_only is True


@pytest.mark.asyncio
async def test_generate_brief_does_not_over_sanitize_market_context_words(monkeypatch):
    orchestrator = FakeOrchestrator("Orderbook imbalance shows buyer pressure easing [e0].")
    java = FakeJavaClient()
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="HOLD"))

    assert "Orderbook imbalance" in response.recommendation
    assert "buyer pressure" in response.recommendation
    assert response.is_advisory_only is True


@pytest.mark.asyncio
async def test_generate_brief_degrades_uncited_summary_without_crashing(monkeypatch):
    orchestrator = FakeOrchestrator("价差扩大，需要人工复核。")
    java = FakeJavaClient()
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert "[e0]" in response.summary
    assert response.evidence_refs[0].provenance == "OBSERVED"


@pytest.mark.asyncio
async def test_generate_brief_replaces_invalid_citation_with_valid_evidence(monkeypatch):
    orchestrator = FakeOrchestrator("价差扩大 [missing]。")
    java = FakeJavaClient()
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert "[missing]" not in response.summary
    assert "[e0]" in response.summary


@pytest.mark.asyncio
async def test_generate_brief_caps_summary_after_adding_required_citations(monkeypatch):
    orchestrator = FakeOrchestrator("价差扩大需要人工复核" * 40)
    java = FakeJavaClient()
    monkeypatch.setattr("app.routers.brief.get_agent_orchestrator", lambda: orchestrator)
    monkeypatch.setattr("app.routers.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert len(response.summary) <= 300
    assert "[e0]" in response.summary
