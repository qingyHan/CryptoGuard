from __future__ import annotations

import asyncio

import pytest

from app.agent.orchestrator import AgentOrchestrator
from app.agent.tools.base import Observation
from app.llm import LlmPurpose, LlmResponse, ToolCall


def _tools_for(names: list[str]) -> list[dict]:
    return [
        {"type": "function", "function": {"name": n, "description": n, "parameters": {"type": "object"}}}
        for n in names
    ]


class FakeRegistry:
    def __init__(self) -> None:
        self.calls: list[tuple[str, dict]] = []

    def describe_for_prompt(self) -> str:
        return "- query_kline(symbol): Get OHLCV\n- query_alerts(symbol): Get alerts\n- query_arbitrage_events(symbol): Get arbitrage"

    def as_openai_tools(self) -> list[dict]:
        return _tools_for(["query_kline", "query_alerts", "query_arbitrage_events", "final_answer"])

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


def _llm(tool_calls=None, text="", is_template=False, reason=None):
    return LlmResponse(
        text=text,
        model="fake",
        provider="openai-compatible" if not is_template else "template",
        purpose=LlmPurpose.AGENT_REASONER,
        correlation_id="c",
        tokens_in=10,
        tokens_out=10,
        is_template=is_template,
        fallback_reason=reason,
        tool_calls=tool_calls or [],
    )


class ScriptedGateway:
    """按脚本逐轮返回 LlmResponse，模拟原生 tool-calling 多轮闭环。"""

    def __init__(self, scripted: list[LlmResponse]) -> None:
        self._scripted = scripted
        self.requests: list = []

    async def complete(self, req, template_fallback=None) -> LlmResponse:
        self.requests.append(req)
        return self._scripted.pop(0)


@pytest.mark.asyncio
async def test_native_tool_calling_loop_executes_tools_then_final_answer():
    """模型先 query_kline（native tool_call），拿到观测后再 final_answer。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT", "timeframe": "1m"})],
                 text="先看K线"),
            _llm(tool_calls=[ToolCall(id="t2", name="final_answer", arguments={"answer": "BTC 近一分钟走平。"})]),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="现在行情如何")

    assert response.is_template_fallback is False
    assert response.answer == "BTC 近一分钟走平。"
    # 工具确实被原生调用执行了
    assert [name for name, _ in registry.calls] == ["query_kline"]
    # 第二轮请求的 messages 里应回灌了 tool 结果（增量 messages，而非重渲染大 prompt）
    second_req = orchestrator._gateway.requests[1]
    assert second_req.messages is not None
    assert any(m.get("role") == "tool" and m.get("tool_call_id") == "t1" for m in second_req.messages)
    assert any(m.get("role") == "assistant" and m.get("tool_calls") for m in second_req.messages)
    # query_kline 证据应被合成为 KLINE_TREND 视图
    assert response.view_spec is not None
    assert response.view_spec["type"] == "KLINE_TREND"


@pytest.mark.asyncio
async def test_native_no_tool_calls_is_treated_as_direct_answer():
    """模型不发起工具调用、直接用自然语言作答时，作为最终答案返回（非降级）。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway([_llm(text="直接回答：暂无显著异动。")])

    response = await orchestrator.run(session_id="s2", symbol="ETH-USDT", query="有异动吗")

    assert response.is_template_fallback is False
    assert "暂无显著异动" in response.answer
    assert registry.calls == []  # 未触发任何工具


@pytest.mark.asyncio
async def test_native_request_uses_messages_and_tools_not_regex_prompt():
    """断言新实现用的是 messages + tools（原生 function-calling），不再走自由文本 prompt。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [_llm(tool_calls=[ToolCall(id="t1", name="final_answer", arguments={"answer": "ok"})])]
    )

    await orchestrator.run(session_id="s3", symbol="BTC-USDT", query="hi")

    req = orchestrator._gateway.requests[0]
    assert req.messages is not None and len(req.messages) >= 2
    assert req.messages[0]["role"] == "system"
    assert req.tools and req.tool_choice == "auto"
    # 不再依赖把整段 prompt 塞进 prompt 字段
    assert req.prompt == ""


@pytest.mark.asyncio
async def test_token_budget_exhaustion_falls_back_to_evidence_template():
    """token 预算耗尽 → 中止推理，走项目证据模板兜底（不无限烧 token）。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._token_budget = 5  # 单轮 20 token 即超预算
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]),
            # 第二轮不会被调用：循环顶端的预算 guard 先触发
            _llm(tool_calls=[ToolCall(id="t2", name="final_answer", arguments={"answer": "won't reach"})]),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="行情")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "token_budget_exhausted"
    assert response.truncated is True
    # 第二轮 final_answer 不应被消费
    assert len(orchestrator._gateway._scripted) == 1


@pytest.mark.asyncio
async def test_step_budget_exhaustion_falls_back():
    """模型始终不调用 final_answer → 触达步数上限后兜底，而非死循环。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._max_steps = 2
    orchestrator._token_budget = 10_000
    orchestrator._gateway = ScriptedGateway(
        [_llm(tool_calls=[ToolCall(id=f"t{i}", name="query_kline", arguments={"symbol": "BTC-USDT"})])
         for i in range(2)]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="行情")

    assert response.is_template_fallback is True
    assert response.truncated is True
    assert [name for name, _ in registry.calls] == ["query_kline", "query_kline"]


@pytest.mark.asyncio
async def test_tool_error_is_threaded_back_and_loop_continues():
    """单个工具执行失败时，错误观测回灌给模型，循环不崩、仍可继续到 final_answer。"""

    class FailingRegistry(FakeRegistry):
        async def dispatch(self, tool_name: str, args: dict) -> Observation:
            self.calls.append((tool_name, args))
            if tool_name == "query_kline":
                return Observation(tool_name=tool_name, success=False, error="clickhouse_down")
            return Observation(tool_name=tool_name, success=True, result={"count": 0})

    registry = FailingRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]),
            _llm(tool_calls=[ToolCall(id="t2", name="final_answer", arguments={"answer": "K线源暂不可用，已说明。"})]),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="行情")

    assert response.is_template_fallback is False
    assert response.answer == "K线源暂不可用，已说明。"
    # 失败工具的错误被记录进该步 observation
    failed_step = next(s for s in response.steps if s.action_name == "query_kline")
    assert isinstance(failed_step.observation, dict) and "error" in failed_step.observation
    # 错误也作为 tool 消息回灌给了第二轮请求
    second_req = orchestrator._gateway.requests[1]
    tool_msg = next(m for m in second_req.messages if m.get("role") == "tool" and m.get("tool_call_id") == "t1")
    assert "clickhouse_down" in tool_msg["content"]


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
