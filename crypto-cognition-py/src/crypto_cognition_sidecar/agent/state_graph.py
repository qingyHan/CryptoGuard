"""Agent 的确定性状态图。

图只负责编排边界：模型可以提出受限工具调用，但证据门禁、预算、超时和
降级路径仍由 ``AgentOrchestrator`` 持有。这样可以让节点恢复和事件审计有
稳定的状态边界，同时不把业务事实交给 LLM 决定。
"""

from __future__ import annotations

import asyncio
import json
import time
from collections.abc import Awaitable, Callable
from typing import TYPE_CHECKING, Any, TypedDict

from langgraph.graph import END, StateGraph

from crypto_cognition_sidecar.agent.contracts import (
    AgentResponse,
    ChatContext,
    ChatMessage,
    ChatStep,
)
from crypto_cognition_sidecar.llm import (
    FallbackStrategy,
    LlmPurpose,
    LlmRequest,
    LlmResponse,
)

START: str | None
try:
    from langgraph.graph import START as _START
except ImportError:  # pragma: no cover - 兼容尚未提供 START 常量的旧版依赖
    START = None
else:
    START = _START

if TYPE_CHECKING:
    from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator


_MAX_RUN_SECONDS = 180.0
_MAX_PROVIDER_CALLS = 6
_MAX_TOOL_CALLS = 12

_FINAL_ANSWER_TOOL = {
    "type": "function",
    "function": {
        "name": "final_answer",
        "description": "提交已通过证据门禁的结构化回答草案；不能替代项目数据工具。",
        "parameters": {
            "type": "object",
            "properties": {
                "answer": {"type": "string", "minLength": 1, "maxLength": 12000},
            },
            "required": ["answer"],
            "additionalProperties": False,
        },
    },
}


class AgentGraphState(TypedDict, total=False):
    session_id: str
    # 每个 turn 使用独立线程键，避免同一会话并发请求互相覆盖检查点。
    thread_id: str
    symbol: str
    query: str
    mode: str
    # FR-02：本轮问题的结构化上下文（JSON 形态，检查点可序列化）
    context: dict[str, Any] | None
    chat_history: list[dict[str, Any]]
    correlation_id: str
    # 持久化 wall-clock 时间；perf_counter 不能跨进程恢复。
    started_at: float
    messages: list[dict[str, Any]]
    tools: list[dict[str, Any]]
    allowed_tool_names: list[str]
    steps: list[dict[str, Any]]
    tokens_in: int
    tokens_out: int
    used_tokens: int
    provider_calls: int
    tool_calls_used: int
    iteration: int
    truncated: bool
    fallback_reason: str | None
    grounding_required: bool
    answer: str | None
    successful: bool
    llm_response: dict[str, Any]
    last_step_latency_ms: int
    next_node: str
    response: dict[str, Any]


def _step_objects(state: AgentGraphState) -> list[ChatStep]:
    """在节点边界恢复 ChatStep；检查点中只保存 JSON 字典。"""
    return [
        step if isinstance(step, ChatStep) else ChatStep.model_validate(step)
        for step in state.get("steps", [])
    ]


def _step_payloads(steps: list[ChatStep]) -> list[dict[str, Any]]:
    return [step.model_dump(mode="json", by_alias=True) for step in steps]


def _assistant_message(response: Any) -> dict[str, Any]:
    return {
        "role": "assistant",
        "content": response.text or None,
        "tool_calls": [
            {
                "id": call.id,
                "type": "function",
                "function": {
                    "name": call.name,
                    "arguments": json.dumps(call.arguments, default=str),
                },
            }
            for call in response.tool_calls
        ],
    }


def build_agent_graph(
    orchestrator: AgentOrchestrator,
    emit: Callable[[str, dict[str, Any]], Awaitable[None]],
    checkpointer: Any = None,
):
    """为一次 Agent turn 创建图。

    图实例按请求创建，事件回调不会进入持久化业务状态；配置
    PostgreSQL checkpointer 时只持久化 ``AgentGraphState`` 的数据字段。
    """

    async def initialize(state: AgentGraphState) -> dict[str, Any]:
        await emit("stage", {"name": "initialize"})
        session_id = state["session_id"]
        correlation_id = state["correlation_id"]
        await emit(
            "session",
            {
                "sessionId": session_id,
                "correlationId": correlation_id,
                "symbol": state["symbol"],
            },
        )
        messages = [{"role": "system", "content": orchestrator.SYSTEM_PROMPT}]
        messages.extend(
            orchestrator._bounded_context_messages(
                state.get("chat_history"), state["symbol"], state["query"], state.get("context")
            )
        )
        registered_tools = orchestrator._tool_schemas_for_query(state["query"])
        if not any(
            isinstance(item, dict)
            and isinstance(item.get("function"), dict)
            and item["function"].get("name") == "final_answer"
            for item in registered_tools
        ):
            registered_tools = [*registered_tools, _FINAL_ANSWER_TOOL]
        return {
            "messages": messages,
            # 终止信号是图协议的一部分，不进入可执行数据工具注册表。
            "tools": registered_tools,
            "allowed_tool_names": [
                item["function"]["name"]
                for item in registered_tools
                if isinstance(item, dict)
                and isinstance(item.get("function"), dict)
                and isinstance(item["function"].get("name"), str)
            ],
            "steps": [],
            "tokens_in": 0,
            "tokens_out": 0,
            "used_tokens": 0,
            "provider_calls": 0,
            "tool_calls_used": 0,
            "iteration": 0,
            "truncated": False,
            "fallback_reason": "facts_only" if state.get("mode") == "facts_only" else None,
            "grounding_required": state.get("mode") == "facts_only",
            "answer": None,
            "successful": False,
            "next_node": "collect_seed",
        }

    async def collect_seed(state: AgentGraphState) -> dict[str, Any]:
        if not state.get("grounding_required"):
            return {"next_node": "decide"}
        await emit("stage", {"name": "collect_evidence"})
        grounding_steps = await orchestrator._collect_grounding_steps(
            symbol=state["symbol"],
            query=state["query"],
            start_index=len(state.get("steps", [])),
        )
        steps = _step_objects(state)
        for step in grounding_steps:
            payload = step.observation if isinstance(step.observation, dict) else {}
            await emit(
                "tool_status",
                {
                    "stepIndex": step.step_index,
                    "tool": step.action_name,
                    "status": "failed" if "error" in payload else "completed",
                },
            )
            if orchestrator._evidence_matches_request(step, state["symbol"], state["query"]):
                await emit(
                    "evidence",
                    {
                        "stepIndex": step.step_index,
                        "tool": step.action_name,
                        "provenance": payload.get("provenance", "UNKNOWN"),
                        "source": payload.get("source"),
                        "retrievedAt": payload.get("retrievedAt"),
                    },
                )
        return {
            "steps": _step_payloads([*steps, *grounding_steps]),
            "grounding_required": False,
            "next_node": "publish",
        }

    async def decide(state: AgentGraphState) -> dict[str, Any]:
        step_index = state["iteration"]
        step_start = time.perf_counter()
        await emit("step", {"stepIndex": step_index, "status": "reasoning"})
        if time.time() - state["started_at"] >= _MAX_RUN_SECONDS:
            return {
                "fallback_reason": "run_deadline_exceeded",
                "truncated": True,
                "next_node": "validate",
            }
        if state.get("provider_calls", 0) >= _MAX_PROVIDER_CALLS:
            return {
                "fallback_reason": "provider_call_budget_exhausted",
                "truncated": True,
                "next_node": "validate",
            }
        remaining_tokens = orchestrator._token_budget - state["used_tokens"]
        if remaining_tokens <= 0:
            return {
                "fallback_reason": "token_budget_exhausted",
                "truncated": True,
                "next_node": "validate",
            }
        request_token_budget = min(1500, remaining_tokens)
        request = LlmRequest(
            purpose=LlmPurpose.AGENT_REASONER,
            messages=state["messages"],
            tools=state["tools"],
            tool_choice="auto",
            max_tokens=request_token_budget,
            temperature=0.2,
            correlation_id=state["correlation_id"],
            fallback_strategy=FallbackStrategy.PRIMARY_THEN_SECONDARY,
            budget_tokens=request_token_budget,
        )
        try:
            remaining_seconds = _MAX_RUN_SECONDS - (time.time() - state["started_at"])
            if remaining_seconds <= 0:
                return {
                    "fallback_reason": "run_deadline_exceeded",
                    "truncated": True,
                    "next_node": "validate",
                }
            response = await asyncio.wait_for(
                orchestrator._gateway.complete(request), timeout=remaining_seconds
            )
        except Exception as exc:
            orchestrator.logger.warning(
                "Agent LLM call failed step=%d corr_id=%s: %s",
                step_index,
                state["correlation_id"],
                exc,
            )
            return {
                "fallback_reason": f"llm_error:{type(exc).__name__}",
                "next_node": "validate",
            }
        if response.is_template:
            return {
                "fallback_reason": response.fallback_reason or "llm_template_fallback",
                "next_node": "validate",
            }
        if not response.tool_calls:
            return {
                "tokens_in": state.get("tokens_in", 0) + response.tokens_in,
                "tokens_out": state.get("tokens_out", 0) + response.tokens_out,
                "used_tokens": state["used_tokens"] + response.total_tokens,
                "fallback_reason": "missing_project_tool_call",
                "next_node": "validate",
            }
        return {
            # 检查点只保存 JSON 兼容数据，恢复时再构造 Pydantic 响应。
            "llm_response": response.model_dump(mode="json"),
            "tokens_in": state.get("tokens_in", 0) + response.tokens_in,
            "tokens_out": state.get("tokens_out", 0) + response.tokens_out,
            "used_tokens": state["used_tokens"] + response.total_tokens,
            "provider_calls": state.get("provider_calls", 0) + 1,
            "iteration": step_index + 1,
            "next_node": "dispatch_tools",
            "last_step_latency_ms": int((time.perf_counter() - step_start) * 1000),
        }

    async def dispatch_tools(state: AgentGraphState) -> dict[str, Any]:
        response = LlmResponse.model_validate(state["llm_response"])
        messages = [*state["messages"], _assistant_message(response)]
        steps = _step_objects(state)
        fallback_reason: str | None = None
        answer: str | None = None
        tool_calls_used = state.get("tool_calls_used", 0)
        for call in response.tool_calls:
            if tool_calls_used >= _MAX_TOOL_CALLS:
                fallback_reason = "tool_call_budget_exhausted"
                break
            if call.name == "final_answer":
                if not orchestrator._has_project_evidence(steps, state["symbol"], state["query"]):
                    fallback_reason = "final_answer_without_project_evidence"
                    break
                candidate = (
                    call.arguments.get("answer", "") if isinstance(call.arguments, dict) else ""
                )
                if not isinstance(candidate, str) or not candidate.strip():
                    fallback_reason = "empty_final_answer"
                    break
                if len(candidate) > 12_000:
                    fallback_reason = "final_answer_too_long"
                    break
                steps.append(
                    ChatStep(
                        step_index=state["iteration"] - 1,
                        thought=None,
                        action_name="final_answer",
                        action_input=call.arguments,
                        observation={"answer": candidate},
                        is_final=True,
                        latency_ms=state.get("last_step_latency_ms", 0),
                    )
                )
                answer = candidate
                return {
                    "messages": messages,
                    "steps": _step_payloads(steps),
                    "answer": answer,
                    "successful": True,
                    "next_node": "validate",
                }

            args = call.arguments if isinstance(call.arguments, dict) else {}
            allowed_names = set(state.get("allowed_tool_names", []))
            if call.name not in allowed_names:
                steps.append(
                    ChatStep(
                        step_index=state["iteration"] - 1,
                        thought=None,
                        action_name=call.name,
                        action_input=args,
                        observation={"error": "tool_not_allowed_for_query"},
                        is_final=False,
                        latency_ms=state.get("last_step_latency_ms", 0),
                    )
                )
                messages.append(
                    {
                        "role": "tool",
                        "tool_call_id": call.id,
                        "name": call.name,
                        "content": json.dumps({"error": "tool_not_allowed_for_query"}),
                    }
                )
                continue
            if (
                call.name in orchestrator.SYMBOL_BOUND_TOOL_NAMES
                and str(args.get("symbol", "")).strip().upper()
                != str(state["symbol"]).strip().upper()
            ):
                steps.append(
                    ChatStep(
                        step_index=state["iteration"] - 1,
                        thought=None,
                        action_name=call.name,
                        action_input=args,
                        observation={"error": "tool_symbol_mismatch"},
                        is_final=False,
                        latency_ms=state.get("last_step_latency_ms", 0),
                    )
                )
                messages.append(
                    {
                        "role": "tool",
                        "tool_call_id": call.id,
                        "name": call.name,
                        "content": json.dumps({"error": "tool_symbol_mismatch"}),
                    }
                )
                continue
            await emit(
                "tool_status",
                {"stepIndex": state["iteration"] - 1, "tool": call.name, "status": "started"},
            )
            observation = await orchestrator._dispatch(call.name, args)
            tool_calls_used += 1
            payload = orchestrator._observation_payload(observation, state["symbol"])
            steps.append(
                ChatStep(
                    step_index=state["iteration"] - 1,
                    thought=None,
                    action_name=call.name,
                    action_input=args,
                    observation=payload,
                    is_final=False,
                    latency_ms=state.get("last_step_latency_ms", 0),
                )
            )
            await emit(
                "tool_status",
                {
                    "stepIndex": state["iteration"] - 1,
                    "tool": call.name,
                    "status": "completed" if observation.success else "failed",
                },
            )
            if orchestrator._evidence_matches_request(steps[-1], state["symbol"], state["query"]):
                await emit(
                    "evidence",
                    {
                        "stepIndex": steps[-1].step_index,
                        "tool": call.name,
                        "provenance": payload.get("provenance", "UNKNOWN"),
                        "source": payload.get("source"),
                        "retrievedAt": payload.get("retrievedAt"),
                    },
                )
            messages.append(
                {
                    "role": "tool",
                    "tool_call_id": call.id,
                    "name": call.name,
                    "content": orchestrator._observation_message(payload),
                }
            )
        return {
            "messages": messages,
            "steps": _step_payloads(steps),
            "tool_calls_used": tool_calls_used,
            "fallback_reason": fallback_reason,
            "next_node": "validate",
        }

    async def validate(state: AgentGraphState) -> dict[str, Any]:
        if state.get("successful"):
            return {"next_node": "publish"}
        reason = state.get("fallback_reason")
        if reason:
            should_ground = not state.get("steps") or reason in {
                "llm_template_fallback",
                "all_llm_failed",
                "missing_project_tool_call",
                "final_answer_without_project_evidence",
            }
            return {
                "grounding_required": should_ground,
                "next_node": "collect_seed" if should_ground else "publish",
            }
        if state["iteration"] >= orchestrator._max_steps:
            return {
                "fallback_reason": "step_budget_exhausted",
                "truncated": True,
                "next_node": "publish",
            }
        return {"next_node": "collect_seed"}

    async def publish(state: AgentGraphState) -> dict[str, Any]:
        steps = _step_objects(state)
        started_at = state["started_at"]
        if state.get("successful"):
            response = orchestrator._success_response(
                state["session_id"],
                state.get("answer") or "",
                steps,
                state.get("used_tokens", 0),
                started_at,
                state["correlation_id"],
                state["symbol"],
                state["query"],
                state.get("tokens_in", 0),
                state.get("tokens_out", 0),
            )
            return {
                "response": response.model_dump(mode="json", by_alias=True),
                "next_node": "__end__",
            }
        reason = state.get("fallback_reason") or "step_budget_exhausted"
        answer = (
            orchestrator._facts_only_answer(state["query"], state["symbol"], steps)
            if state.get("mode") == "facts_only"
            else orchestrator._template_fallback(state["query"], state["symbol"], steps, reason)
        )
        response = AgentResponse(
            session_id=state["session_id"],
            mode=state.get("mode", "agent"),
            answer=answer,
            steps=steps,
            tokens_in=state.get("tokens_in", 0),
            tokens_out=state.get("tokens_out", 0),
            total_tokens=state.get("used_tokens", 0),
            total_latency_ms=max(0, int((time.time() - started_at) * 1000)),
            correlation_id=state["correlation_id"],
            is_template_fallback=True,
            fallback_reason=reason,
            grounded=orchestrator._has_project_evidence(steps, state["symbol"], state["query"]),
            evidence_count=orchestrator._project_evidence_count(
                steps, state["symbol"], state["query"]
            ),
            data_missing_reason=orchestrator._data_missing_reason(
                steps, reason, state["symbol"], state["query"]
            ),
            truncated=state.get("truncated", False) or len(steps) >= orchestrator._max_steps,
            view_spec=orchestrator._synthesize_view_spec(steps, state["symbol"]),
        )
        return {
            "response": response.model_dump(mode="json", by_alias=True),
            "next_node": "__end__",
        }

    def route(state: AgentGraphState) -> str:
        destination = state.get("next_node", "publish")
        return destination

    graph = StateGraph(AgentGraphState)
    graph.add_node("initialize", initialize)
    graph.add_node("collect_seed", collect_seed)
    graph.add_node("decide", decide)
    graph.add_node("dispatch_tools", dispatch_tools)
    graph.add_node("validate", validate)
    graph.add_node("publish", publish)
    if START is not None:
        graph.add_edge(START, "initialize")
    else:
        graph.set_entry_point("initialize")
    for node in ("initialize", "collect_seed", "decide", "dispatch_tools", "validate"):
        graph.add_conditional_edges(node, route)
    graph.add_edge("publish", END)
    return graph.compile(checkpointer=checkpointer)


async def run_agent_graph(
    orchestrator: AgentOrchestrator,
    *,
    session_id: str,
    thread_id: str | None = None,
    symbol: str,
    query: str,
    chat_history: list[ChatMessage] | None,
    mode: str,
    emit: Callable[[str, dict[str, Any]], Awaitable[None]],
    checkpointer: Any = None,
    context: ChatContext | None = None,
) -> AgentResponse:
    graph = build_agent_graph(orchestrator, emit, checkpointer)
    state: AgentGraphState = {
        "session_id": session_id,
        "thread_id": thread_id or session_id,
        "symbol": symbol,
        "query": query,
        "mode": mode,
        "context": None if context is None else context.model_dump(mode="json", by_alias=True),
        "chat_history": [
            message.model_dump(mode="json", by_alias=True)
            if isinstance(message, ChatMessage)
            else dict(message)
            for message in (chat_history or [])
        ],
        "correlation_id": f"agent-{session_id}-{__import__('uuid').uuid4().hex[:8]}",
        "started_at": time.time(),
    }
    # LangGraph 的默认递归上限为 25；一次 turn 至少包含初始化、种子、决策、
    # 工具和校验节点，降级还会再经过一次种子节点，因此按最大决策轮数计算上限。
    recursion_limit = max(32, orchestrator._max_steps * 8 + 16)
    config: dict[str, Any] = {
        "recursion_limit": recursion_limit,
        "configurable": {"thread_id": state["thread_id"]},
    }
    result = await graph.ainvoke(state, config=config)
    return AgentResponse.model_validate(result["response"])
