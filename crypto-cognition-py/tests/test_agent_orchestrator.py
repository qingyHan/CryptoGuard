from __future__ import annotations

import asyncio

import pytest

from app.agent.orchestrator import AgentOrchestrator
from app.agent.tools.base import Observation
from app.llm import LlmPurpose, LlmResponse


class FakeRegistry:
    def __init__(self) -> None:
        self.calls: list[tuple[str, dict]] = []

    def describe_for_prompt(self) -> str:
        return "- query_kline(symbol): Get OHLCV\n- query_alerts(symbol): Get alerts\n- query_arbitrage_events(symbol): Get arbitrage"

    async def dispatch(self, tool_name: str, args: dict) -> Observation:
        self.calls.append((tool_name, args))
        counts = {
            "query_kline": {"klines": [{"close": 100}], "count": 1},
            "query_alerts": {"alerts": [], "count": 0},
            "query_arbitrage_events": {"events": [{"spread": 0.4}], "count": 1},
        }
        return Observation(tool_name=tool_name, success=True, result=counts.get(tool_name, {"count": 0}))


class TemplateGateway:
    async def complete(self, req, template_fallback=None) -> LlmResponse:
        return LlmResponse(
            text="[fallback] LLM unavailable",
            model="local-template",
            provider="template",
            purpose=LlmPurpose.AGENT_REASONER,
            correlation_id=req.correlation_id,
            tokens_in=0,
            tokens_out=0,
            latency_ms=0,
            fallback_used=True,
            fallback_reason="all_llm_failed",
            is_template=True,
        )


@pytest.mark.asyncio
async def test_agent_fallback_collects_project_grounding_evidence():
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = TemplateGateway()

    response = await orchestrator.run(
        session_id="s1",
        symbol="BTC-USDT",
        query="分析当前行情和套利风险",
    )

    assert response.is_template_fallback is True
    assert "项目内数据工具" in response.answer
    assert "K线 1 条" in response.answer
    assert "套利事件 1 条" in response.answer
    assert [name for name, _ in registry.calls] == [
        "query_kline",
        "query_alerts",
        "query_arbitrage_events",
    ]
    # 兜底路径也应从 query_kline 证据合成 KLINE_TREND 视图，供前端渲染
    assert response.view_spec is not None
    assert response.view_spec["type"] == "KLINE_TREND"
    assert response.view_spec["data"]["klines"] == [{"close": 100}]


def test_synthesize_view_spec_from_kline_evidence():
    from app.agent.schemas import ChatStep

    steps = [
        ChatStep(step_index=0, action_name="query_alerts", observation={"alerts": [], "count": 0}),
        ChatStep(
            step_index=1,
            action_name="query_kline",
            action_input={"symbol": "ETH-USDT", "timeframe": "5m"},
            observation={"klines": [{"close": 1}, {"close": 2}], "count": 2},
        ),
    ]
    spec = AgentOrchestrator._synthesize_view_spec(steps, "ETH-USDT")
    assert spec["type"] == "KLINE_TREND"
    assert spec["data"]["interval"] == "5m"
    assert len(spec["data"]["klines"]) == 2
    assert "ETH-USDT" in spec["title"]


def test_synthesize_view_spec_none_without_kline():
    from app.agent.schemas import ChatStep

    steps = [ChatStep(step_index=0, action_name="query_alerts", observation={"alerts": [], "count": 0})]
    assert AgentOrchestrator._synthesize_view_spec(steps, "BTC-USDT") is None


class SlowRegistry:
    """dispatch 故意阻塞，用于验证单工具超时保护。"""

    async def dispatch(self, tool_name: str, args: dict) -> Observation:
        await asyncio.sleep(1.0)
        return Observation(tool_name=tool_name, success=True, result={"count": 0})


@pytest.mark.asyncio
async def test_dispatch_times_out_slow_tool():
    orchestrator = AgentOrchestrator(registry=SlowRegistry())
    orchestrator._tool_timeout = 0.05  # 远小于工具的 1s 阻塞

    obs = await orchestrator._dispatch("query_kline", {"symbol": "BTC-USDT"})

    assert obs.success is False
    assert "tool_timeout" in (obs.error or "")
