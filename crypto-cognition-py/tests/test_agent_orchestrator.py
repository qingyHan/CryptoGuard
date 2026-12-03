from __future__ import annotations

import asyncio
import json
from pathlib import Path

import pytest

from crypto_cognition_sidecar.agent.contracts import ChatMessage, ChatRole
from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator
from crypto_cognition_sidecar.agent.tools.base import Observation
from crypto_cognition_sidecar.llm import LlmPurpose, LlmResponse, ToolCall


def _tools_for(names: list[str]) -> list[dict]:
    return [
        {
            "type": "function",
            "function": {"name": n, "description": n, "parameters": {"type": "object"}},
        }
        for n in names
    ]


def test_context_messages_are_bounded_and_keep_latest_history():
    orchestrator = AgentOrchestrator(registry=FakeRegistry())
    history = [
        ChatMessage(role=ChatRole.USER, content=f"old-{index}-" + ("x" * 7_990))
        for index in range(8)
    ]

    messages = orchestrator._bounded_context_messages(history, "BTC-USDT", "current")

    assert messages[-1]["content"].endswith("current")
    assert len(messages) <= orchestrator._history_limit + 1
    assert sum(len(str(message["content"])) for message in messages) <= 24_000
    assert "old-7" in messages[-2]["content"]


def test_context_messages_carry_the_structured_context_beside_the_pair():
    # FR-02：预警与证据节点作为本轮问题的上下文交给模型
    from crypto_cognition_sidecar.agent.contracts import ChatContext

    orchestrator = AgentOrchestrator(registry=FakeRegistry())
    context = ChatContext(kind="ALERT", alertId="alert-1", evidenceNodeIds=["kline-SOL-USDT-15"])

    messages = orchestrator._bounded_context_messages([], "SOL-USDT", "为什么触发", context)

    assert messages[-1]["content"].startswith(
        "(symbol: SOL-USDT; context: ALERT; alert: alert-1; evidence: kline-SOL-USDT-15)"
    )
    assert messages[-1]["content"].endswith("为什么触发")
    assert (
        orchestrator._bounded_context_messages([], "SOL-USDT", "q")[-1]["content"]
        == "(symbol: SOL-USDT)\nq"
    )


def test_tool_schemas_are_scoped_to_query_and_capped():
    orchestrator = AgentOrchestrator(registry=FakeRegistry())

    market = orchestrator._tool_schemas_for_query("分析当前行情")
    market_names = {item["function"]["name"] for item in market}
    assert len(market) <= 8
    assert "query_kline" in market_names
    assert "query_ops_runtime" not in market_names

    operations = orchestrator._tool_schemas_for_query("检查数据质量和管线延迟")
    operation_names = {item["function"]["name"] for item in operations}
    assert len(operations) <= 8
    assert "query_ops_runtime" in operation_names
    assert "query_kline" not in operation_names


def test_combined_intents_keep_every_required_tool_available_for_grounding():
    orchestrator = AgentOrchestrator(registry=FakeRegistry())

    actions = [name for name, _ in orchestrator._grounding_actions_for("资金费率和数据质量")]
    assert actions == [
        "query_ops_runtime",
        "query_dq_suspect_events",
        "query_alerts",
        "query_funding_rate",
    ]

    schemas = orchestrator._tool_schemas_for_query("模型预测和数据质量")
    schema_names = {item["function"]["name"] for item in schemas}
    assert "query_ops_runtime" in schema_names
    assert "query_dq_suspect_events" in schema_names
    assert "get_model_prediction" in schema_names


def test_observation_payload_adds_truthful_boundary_metadata_without_overwriting_provenance():
    payload = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result={"klines": [], "count": 0})
    )
    assert payload["provenance"] == "UNKNOWN"
    assert payload["source"] == "UNKNOWN"
    assert payload["retrievedAt"].endswith("+00:00")

    existing = {"events": [], "count": 0, "source": "exchange-feed", "provenance": "SYNTHETIC"}
    preserved = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_alerts", success=True, result=existing)
    )
    assert preserved["source"] == "exchange-feed"
    assert preserved["provenance"] == "SYNTHETIC"
    assert "retrievedAt" in preserved

    knowledge = AgentOrchestrator._observation_payload(
        Observation(
            tool_name="search_knowledge",
            success=True,
            result={
                "status": "OK",
                "provenance": "KNOWLEDGE",
                "hits": [{"provenance": "KNOWLEDGE"}],
            },
        )
    )
    assert knowledge["provenance"] == "KNOWLEDGE"


class FakeRegistry:
    def __init__(self) -> None:
        self.calls: list[tuple[str, dict]] = []

    def describe_for_prompt(self) -> str:
        return "- query_kline(symbol): Get OHLCV\n- query_alerts(symbol): Get alerts\n- query_arbitrage_events(symbol): Get arbitrage"

    def as_openai_tools(self) -> list[dict]:
        return _tools_for(
            [
                "query_kline",
                "query_alerts",
                "query_arbitrage_events",
                "query_ops_runtime",
                "query_dq_suspect_events",
                "query_funding_rate",
                "get_model_prediction",
                "get_now",
                "final_answer",
            ]
        )

    async def dispatch(self, tool_name: str, args: dict) -> Observation:
        self.calls.append((tool_name, args))
        counts = {
            "query_kline": {
                "klines": [
                    {
                        "interval": args.get("timeframe", "1m"),
                        "open_time": "2026-06-18T00:00:00",
                        "open": 99,
                        "high": 101,
                        "low": 98,
                        "close": 100,
                        "volume": 1,
                    }
                ],
                "count": 1,
                "source": "canonical-kline",
                "provenance": "DERIVED",
            },
            "query_alerts": {
                "alerts": [],
                "count": 0,
                "source": "mysql/alert_record",
                "provenance": "DERIVED",
            },
            "query_arbitrage_events": {
                "events": [{"spread": 0.4}],
                "count": 1,
                "source": "clickhouse/ads_arbitrage_alerts",
                "provenance": "DERIVED",
            },
            "query_ops_runtime": {
                "source": "java-monitor-internal",
                "provenance": "OBSERVED",
                "releaseGate": {"status": "PASS"},
                "pipeline": {"status": "HEALTHY"},
                "scheduler": {"status": "RUNNING"},
                "freshness": {"dws_fused_ticker_1s": {"status": "HEALTHY"}},
                "sourceHealth": {"status": "HEALTHY"},
            },
            "query_dq_suspect_events": {
                "events": [
                    {"source": "binance", "cause": "cross_disagree"},
                    {"source": "okx", "cause": "cross_disagree"},
                ],
                "count": 2,
                "source": "clickhouse/ads_dq_suspect_events",
                "provenance": "DERIVED",
            },
            "get_now": {"now": "2026-06-19T00:00:00Z"},
        }
        return Observation(
            tool_name=tool_name, success=True, result=counts.get(tool_name, {"count": 0})
        )


class FailingRegistry(FakeRegistry):
    async def dispatch(self, tool_name: str, args: dict) -> Observation:
        self.calls.append((tool_name, args))
        return Observation(tool_name=tool_name, success=False, error=f"{tool_name}_down")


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
    assert response.grounded is True
    assert response.evidence_count == 2
    assert response.data_missing_reason is None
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
    assert response.view_spec["data"]["klines"][0]["close"] == 100
    assert response.view_spec["data"]["klines"][0]["open_time"] == "2026-06-18T00:00:00"


@pytest.mark.asyncio
async def test_facts_only_mode_skips_llm_and_returns_deterministic_evidence():
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)

    class MustNotCallGateway:
        async def complete(self, req, template_fallback=None):
            raise AssertionError("facts_only must not call the LLM gateway")

    orchestrator._gateway = MustNotCallGateway()
    response = await orchestrator.run(
        session_id="facts-only",
        symbol="BTC-USDT",
        query="只返回原始项目事实",
        mode="facts_only",
    )

    assert response.is_template_fallback is True
    assert response.fallback_reason == "facts_only"
    assert response.grounded is True
    assert [name for name, _ in registry.calls] == [
        "query_kline",
        "query_alerts",
        "query_arbitrage_events",
    ]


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
            _llm(
                tool_calls=[
                    ToolCall(
                        id="t1",
                        name="query_kline",
                        arguments={"symbol": "BTC-USDT", "timeframe": "1m"},
                    )
                ],
                text="先看K线",
            ),
            _llm(
                tool_calls=[
                    ToolCall(
                        id="t2", name="final_answer", arguments={"answer": "BTC 近一分钟走平。"}
                    )
                ]
            ),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="现在行情如何")

    assert response.is_template_fallback is False
    assert response.grounded is True
    assert response.evidence_count == 1
    assert response.data_missing_reason is None
    assert response.answer == "BTC 近一分钟走平。"
    # 工具确实被原生调用执行了
    assert [name for name, _ in registry.calls] == ["query_kline"]
    # 第二轮请求的 messages 里应回灌了 tool 结果（增量 messages，而非重渲染大 prompt）
    second_req = orchestrator._gateway.requests[1]
    assert second_req.messages is not None
    assert any(
        m.get("role") == "tool" and m.get("tool_call_id") == "t1" for m in second_req.messages
    )
    assert any(m.get("role") == "assistant" and m.get("tool_calls") for m in second_req.messages)
    # query_kline 证据应被合成为 KLINE_TREND 视图
    assert response.view_spec is not None
    assert response.view_spec["type"] == "KLINE_TREND"


@pytest.mark.asyncio
async def test_agent_graph_persists_json_compatible_state_with_checkpoint():
    """状态图可以接收 LangGraph 检查点，而不是只在内存循环中运行。"""
    checkpoint_memory = pytest.importorskip("langgraph.checkpoint.memory")
    saver_type = getattr(checkpoint_memory, "InMemorySaver", None) or getattr(
        checkpoint_memory, "MemorySaver", None
    )
    if saver_type is None:
        pytest.skip("当前 LangGraph 版本未提供内存检查点实现")
    memory = saver_type()
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]
            ),
            _llm(
                tool_calls=[
                    ToolCall(
                        id="t2", name="final_answer", arguments={"answer": "已核对项目行情证据。"}
                    )
                ]
            ),
        ]
    )

    response = await orchestrator.run(
        session_id="checkpoint-session",
        symbol="BTC-USDT",
        query="检查行情",
        checkpointer=memory,
    )

    assert response.grounded is True
    checkpoint_config = {"configurable": {"thread_id": "checkpoint-session"}}
    if hasattr(memory, "list"):
        assert memory.list(checkpoint_config)
    else:
        assert memory.get(checkpoint_config) is not None


@pytest.mark.asyncio
async def test_empty_final_answer_uses_grounded_fallback_instead_of_reporting_success():
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]
            ),
            _llm(tool_calls=[ToolCall(id="t2", name="final_answer", arguments={"answer": "   "})]),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="现在行情如何")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "empty_final_answer"
    assert response.grounded is True
    assert response.evidence_count == 1
    assert response.answer != "(empty)"
    assert "项目内数据工具" in response.answer


@pytest.mark.asyncio
async def test_native_no_tool_calls_collects_grounding_instead_of_direct_answer():
    """模型不发起工具调用时，不得直接返回自由文本金融判断。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway([_llm(text="直接回答：暂无显著异动。")])

    response = await orchestrator.run(session_id="s2", symbol="ETH-USDT", query="有异动吗")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "missing_project_tool_call"
    assert response.grounded is True
    assert response.evidence_count == 2
    assert response.data_missing_reason is None
    assert "直接回答" not in response.answer
    assert "项目内数据工具" in response.answer
    assert [name for name, _ in registry.calls] == [
        "query_kline",
        "query_alerts",
        "query_arbitrage_events",
    ]


@pytest.mark.asyncio
async def test_data_quality_query_fallback_collects_dq_suspect_evidence():
    """数据质量/运维类问题的兜底证据应优先来自 DQ 项目工具。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway([_llm(text="直接回答：数据质量正常。")])

    response = await orchestrator.run(
        session_id="s2", symbol="BTC-USDT", query="数据质量现在有没有异常"
    )

    assert response.is_template_fallback is True
    assert response.fallback_reason == "missing_project_tool_call"
    assert response.grounded is True
    assert response.evidence_count == 2
    assert response.data_missing_reason is None
    assert "直接回答" not in response.answer
    assert "运行态 releaseGate=PASS" in response.answer
    assert "DQ可疑事件 2 条" in response.answer
    assert [name for name, _ in registry.calls] == [
        "query_ops_runtime",
        "query_dq_suspect_events",
        "query_alerts",
    ]


@pytest.mark.asyncio
async def test_final_answer_without_project_evidence_collects_grounding_instead():
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[
                    ToolCall(id="t1", name="final_answer", arguments={"answer": "无证据直接结论"})
                ]
            )
        ]
    )

    response = await orchestrator.run(session_id="s2", symbol="ETH-USDT", query="风险如何")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "final_answer_without_project_evidence"
    assert "无证据直接结论" not in response.answer
    assert [name for name, _ in registry.calls] == [
        "query_kline",
        "query_alerts",
        "query_arbitrage_events",
    ]


@pytest.mark.asyncio
async def test_final_answer_after_only_failed_tool_is_not_accepted():
    registry = FailingRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]
            ),
            _llm(
                tool_calls=[
                    ToolCall(id="t2", name="final_answer", arguments={"answer": "可以做多"})
                ]
            ),
        ]
    )

    response = await orchestrator.run(session_id="s2", symbol="BTC-USDT", query="风险如何")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "final_answer_without_project_evidence"
    assert "可以做多" not in response.answer
    assert "项目内证据不足" in response.answer
    assert "query_kline 失败" in response.answer


@pytest.mark.asyncio
async def test_final_answer_after_only_non_project_data_tool_is_not_accepted():
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(tool_calls=[ToolCall(id="t1", name="get_now", arguments={})]),
            _llm(
                tool_calls=[
                    ToolCall(id="t2", name="final_answer", arguments={"answer": "可以直接买入"})
                ]
            ),
        ]
    )

    response = await orchestrator.run(session_id="s2", symbol="BTC-USDT", query="可以买入吗")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "final_answer_without_project_evidence"
    assert "可以直接买入" not in response.answer
    assert [name for name, _ in registry.calls] == [
        "query_kline",
        "query_alerts",
        "query_arbitrage_events",
    ]


@pytest.mark.asyncio
async def test_grounding_fallback_reports_missing_evidence_when_all_tools_fail():
    registry = FailingRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway([_llm(text="直接回答：暂无风险")])

    response = await orchestrator.run(session_id="s2", symbol="BTC-USDT", query="风险如何")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "missing_project_tool_call"
    assert response.grounded is False
    assert response.evidence_count == 0
    assert response.data_missing_reason == "project_evidence_unavailable"
    assert "直接回答" not in response.answer
    assert "项目内证据不足" in response.answer
    assert "query_kline 失败" in response.answer
    assert "query_alerts 失败" in response.answer
    assert "query_arbitrage_events 失败" in response.answer


@pytest.mark.asyncio
async def test_native_request_uses_messages_and_tools_not_regex_prompt():
    """断言新实现用的是 messages + tools（原生 function-calling），不再走自由文本 prompt。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]
            ),
            _llm(tool_calls=[ToolCall(id="t2", name="final_answer", arguments={"answer": "ok"})]),
        ]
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
            _llm(
                tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]
            ),
            # 第二轮不会被调用：循环顶端的预算 guard 先触发
            _llm(
                tool_calls=[
                    ToolCall(id="t2", name="final_answer", arguments={"answer": "won't reach"})
                ]
            ),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="行情")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "token_budget_exhausted"
    assert response.truncated is True
    # 第二轮 final_answer 不应被消费
    assert len(orchestrator._gateway._scripted) == 1
    first_request = orchestrator._gateway.requests[0]
    assert first_request.max_tokens == 5
    assert first_request.budget_tokens == 5
    llm_step = next(step for step in response.steps if step.action_name == "query_kline")
    assert llm_step.thought is None


def test_large_observation_is_reduced_to_valid_structured_json():
    payload = {
        "count": 100,
        "klines": [{"close": i, "payload": "x" * 300} for i in range(100)],
        "source": "clickhouse",
    }

    message = AgentOrchestrator._observation_message(payload, max_chars=500)
    decoded = __import__("json").loads(message)

    assert len(message) <= 500
    assert decoded["truncated"] is True
    assert decoded["originalChars"] > 500
    assert decoded["count"] == 100
    assert decoded["klinesTotal"] == 100


@pytest.mark.asyncio
async def test_step_budget_exhaustion_falls_back():
    """模型始终不调用 final_answer → 触达步数上限后兜底，而非死循环。"""
    registry = FakeRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._max_steps = 2
    orchestrator._token_budget = 10_000
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[
                    ToolCall(id=f"t{i}", name="query_kline", arguments={"symbol": "BTC-USDT"})
                ]
            )
            for i in range(2)
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="行情")

    assert response.is_template_fallback is True
    assert response.truncated is True
    assert [name for name, _ in registry.calls] == ["query_kline", "query_kline"]


@pytest.mark.asyncio
async def test_tool_error_is_threaded_back_and_loop_continues():
    """单个工具执行失败时，错误观测回灌给模型，循环不崩、仍可继续到 final_answer。"""

    class RecoveringRegistry(FakeRegistry):
        async def dispatch(self, tool_name: str, args: dict) -> Observation:
            self.calls.append((tool_name, args))
            if tool_name == "query_kline":
                return Observation(tool_name=tool_name, success=False, error="clickhouse_down")
            return Observation(tool_name=tool_name, success=True, result={"count": 0})

    registry = RecoveringRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]
            ),
            _llm(
                tool_calls=[
                    ToolCall(id="t2", name="query_alerts", arguments={"symbol": "BTC-USDT"})
                ]
            ),
            _llm(
                tool_calls=[
                    ToolCall(
                        id="t3",
                        name="final_answer",
                        arguments={"answer": "K线源暂不可用，告警侧无新增。已说明。"},
                    )
                ]
            ),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="行情")

    assert response.is_template_fallback is True
    assert response.fallback_reason == "final_answer_without_project_evidence"
    assert response.grounded is False
    assert [name for name, _ in registry.calls] == [
        "query_kline",
        "query_alerts",
        "query_kline",
        "query_alerts",
        "query_arbitrage_events",
    ]
    # 失败工具的错误被记录进该步 observation
    failed_step = next(s for s in response.steps if s.action_name == "query_kline")
    assert isinstance(failed_step.observation, dict) and "error" in failed_step.observation
    # 错误也作为 tool 消息回灌给了第二轮请求
    second_req = orchestrator._gateway.requests[1]
    tool_msg = next(
        m for m in second_req.messages if m.get("role") == "tool" and m.get("tool_call_id") == "t1"
    )
    assert "clickhouse_down" in tool_msg["content"]


@pytest.mark.asyncio
async def test_sensitive_tool_error_is_sanitized_before_steps_and_llm_messages():
    class SensitiveRecoveringRegistry(FakeRegistry):
        async def dispatch(self, tool_name: str, args: dict) -> Observation:
            self.calls.append((tool_name, args))
            if tool_name == "query_kline":
                return Observation(
                    tool_name=tool_name,
                    success=False,
                    error="RuntimeError: SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'",
                )
            return Observation(tool_name=tool_name, success=True, result={"alerts": [], "count": 0})

    registry = SensitiveRecoveringRegistry()
    orchestrator = AgentOrchestrator(registry=registry)
    orchestrator._gateway = ScriptedGateway(
        [
            _llm(
                tool_calls=[ToolCall(id="t1", name="query_kline", arguments={"symbol": "BTC-USDT"})]
            ),
            _llm(
                tool_calls=[
                    ToolCall(id="t2", name="query_alerts", arguments={"symbol": "BTC-USDT"})
                ]
            ),
            _llm(
                tool_calls=[
                    ToolCall(
                        id="t3",
                        name="final_answer",
                        arguments={"answer": "已基于可用告警证据降级说明。"},
                    )
                ]
            ),
        ]
    )

    response = await orchestrator.run(session_id="s1", symbol="BTC-USDT", query="行情")

    failed_step = next(s for s in response.steps if s.action_name == "query_kline")
    assert failed_step.observation["error"] == "RuntimeError: tool_execution_failed"
    assert failed_step.observation["provenance"] == "UNKNOWN"
    assert "retrievedAt" in failed_step.observation
    second_req = orchestrator._gateway.requests[1]
    tool_msg = next(
        m for m in second_req.messages if m.get("role") == "tool" and m.get("tool_call_id") == "t1"
    )
    for text in (
        str(failed_step.observation),
        tool_msg["content"],
        response.model_dump_json(),
    ):
        assert "must-not-log" not in text
        assert "payload" not in text
        assert "SELECT *" not in text


def test_synthesize_view_spec_from_kline_evidence():
    from crypto_cognition_sidecar.agent.contracts import ChatStep

    steps = [
        ChatStep(step_index=0, action_name="query_alerts", observation={"alerts": [], "count": 0}),
        ChatStep(
            step_index=1,
            action_name="query_kline",
            action_input={"symbol": "ETH-USDT", "timeframe": "5m"},
            observation={
                "klines": [
                    {
                        "interval": "5m",
                        "open_time": "2026-06-18T00:00:00",
                        "open": 1,
                        "high": 2,
                        "low": 1,
                        "close": 1,
                        "volume": 0,
                    },
                    {
                        "interval": "5m",
                        "open_time": "2026-06-18T00:05:00",
                        "open": 1,
                        "high": 2,
                        "low": 1,
                        "close": 2,
                        "volume": 1,
                    },
                ],
                "retrievedAt": "2026-06-18T00:10:00Z",
                "count": 2,
                "source": "canonical-kline",
                "provenance": "DERIVED",
            },
        ),
    ]
    spec = AgentOrchestrator._synthesize_view_spec(steps, "ETH-USDT")
    assert spec["type"] == "KLINE_TREND"
    assert spec["data"]["interval"] == "5m"
    assert len(spec["data"]["klines"]) == 2
    assert "ETH-USDT" in spec["title"]


def test_synthesize_view_spec_none_without_kline():
    from crypto_cognition_sidecar.agent.contracts import ChatStep

    steps = [
        ChatStep(step_index=0, action_name="query_alerts", observation={"alerts": [], "count": 0})
    ]
    assert AgentOrchestrator._synthesize_view_spec(steps, "BTC-USDT") is None


def test_orderbook_snapshot_counts_as_project_evidence():
    from crypto_cognition_sidecar.agent.contracts import ChatStep

    fixture = (
        Path(__file__).resolve().parents[2]
        / "crypto-api-service/src/test/resources/contracts/orderbook-evidence.json"
    )
    steps = [
        ChatStep(
            step_index=0,
            action_name="query_orderbook_snapshot",
            observation=json.loads(fixture.read_text(encoding="utf-8")),
        )
    ]

    assert AgentOrchestrator._project_evidence_count(steps) == 1
    assert AgentOrchestrator._has_project_evidence(steps) is True


@pytest.mark.parametrize(
    "observation",
    [
        {"count": 0, "klines": []},
        {"available": False},
        {"available": False, "symbol": "BTC-USDT", "message": "no sample"},
        {"symbol": "BTC-USDT", "provenance": "OBSERVED"},
    ],
)
def test_empty_or_metadata_only_observation_is_not_project_evidence(observation):
    from crypto_cognition_sidecar.agent.contracts import ChatStep

    step = ChatStep(
        step_index=0,
        action_name="query_kline",
        observation=observation,
    )

    assert AgentOrchestrator._project_evidence_count([step]) == 0
    assert AgentOrchestrator._has_project_evidence([step]) is False


def test_zero_numeric_measurement_is_still_usable_project_evidence():
    from crypto_cognition_sidecar.agent.contracts import ChatStep

    step = ChatStep(
        step_index=0,
        action_name="query_funding_rate",
        observation={
            "symbol": "BTC-USDT",
            "funding_rate": 0.0,
            "provenance": "OBSERVED",
            "source": "java-clickhouse/dws_funding_rate_1h",
        },
    )

    assert AgentOrchestrator._project_evidence_count([step]) == 1


def test_grounding_gate_requires_query_specific_evidence():
    from crypto_cognition_sidecar.agent.contracts import ChatStep

    kline_only = ChatStep(
        step_index=0,
        action_name="query_kline",
        action_input={"symbol": "BTC-USDT"},
        observation={
            "symbol": "BTC-USDT",
            "klines": [
                {
                    "interval": "1m",
                    "open_time": "2026-06-18T00:00:00",
                    "open": 60_000,
                    "high": 60_001,
                    "low": 59_999,
                    "close": 60_000,
                    "volume": 1,
                }
            ],
            "retrievedAt": "2026-06-18T00:01:00Z",
            "count": 1,
            "provenance": "OBSERVED",
            "source": "canonical-kline",
        },
    )

    assert (
        AgentOrchestrator._project_evidence_count([kline_only], "BTC-USDT", "当前资金费率是多少？")
        == 1
    )
    assert (
        AgentOrchestrator._has_project_evidence([kline_only], "BTC-USDT", "当前资金费率是多少？")
        is False
    )

    funding = ChatStep(
        step_index=1,
        action_name="query_funding_rate",
        action_input={"symbol": "BTC-USDT"},
        observation={
            "symbol": "BTC-USDT",
            "funding_rate": 0.0001,
            "provenance": "OBSERVED",
            "source": "java-clickhouse/dws_funding_rate_1h",
        },
    )
    assert (
        AgentOrchestrator._has_project_evidence(
            [kline_only, funding], "BTC-USDT", "当前资金费率是多少？"
        )
        is True
    )


def test_query_specific_fallback_collects_the_matching_tool():
    actions = AgentOrchestrator._grounding_actions_for("funding rate")
    assert [name for name, _ in actions] == ["query_funding_rate"]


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
