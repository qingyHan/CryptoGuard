"""Agent Orchestrator — 原生 function-calling 推理闭环

设计原则：
- 用 OpenAI 兼容的【原生 tool-calling】（tools + tool_choice）驱动推理，模型直接返回结构化
  tool_calls，不再用正则去解析自由文本里的 Thought/Action/Action Input（旧实现脆弱、要靠
  单引号替换等容错硬救）。
- 【增量 messages】：每轮只追加 assistant(tool_calls) + tool(result)，不再每步把整段 prompt
  重渲染，长会话 token 成本显著下降。
- 仍保留：步数上限（默认 8）+ token 预算（默认 30k/会话）+ 单工具超时 + 项目证据兜底 +
  viewSpec 合成 + 会话隔离。所有 LLM 调用经 LlmGateway（自动 fallback / cache / budget）。

未来演进：可平移到 LangGraph StateGraph；当前手写更可控、更易调试。
"""
from __future__ import annotations

import asyncio
import json
import logging
import time
import uuid
from typing import Any, Optional

from app.agent.schemas import (
    AgentResponse,
    ChatMessage,
    ChatRole,
    ChatStep,
)
from app.agent.tools.base import Observation
from app.agent.tool_registry import ToolRegistry, get_tool_registry
from app.llm import (
    FallbackStrategy,
    LlmPurpose,
    LlmRequest,
    get_llm_gateway,
)
from app.settings import get_settings

logger = logging.getLogger("app.agent.orchestrator")


NATIVE_SYSTEM_PROMPT = """\
You are an autonomous crypto market analyst embedded inside the CryptoGuard project.
Your value is project-grounded reasoning, not generic API Q&A.

Mandatory behavior:
- Before giving a market, risk, alert, arbitrage, data-quality, or operations answer, call at least one project data tool.
- Prefer evidence from query_kline, query_alerts, query_arbitrage_events, compute_feature_snapshot, get_model_prediction, and build_evidence_graph.
- Use the provided tools via native function-calling. Do NOT describe tool calls in prose; emit real tool calls.
- When you have enough evidence, call the `final_answer` tool with your answer text. Do NOT answer in free text.
- In the final answer, explicitly distinguish observed project data from inference.
- If project data is missing, say what was missing and which tool/query failed or returned empty.
"""


class AgentOrchestrator:
    """原生 function-calling 推理调度器"""

    GROUNDING_ACTIONS = (
        ("query_kline", lambda symbol: {"symbol": symbol, "timeframe": "1m", "limit": 120}),
        ("query_alerts", lambda symbol: {"symbol": symbol, "limit": 20}),
        ("query_arbitrage_events", lambda symbol: {"symbol": symbol}),
    )

    def __init__(self, registry: Optional[ToolRegistry] = None) -> None:
        self._registry = registry or get_tool_registry()
        self._gateway = get_llm_gateway()
        s = get_settings()
        self._max_steps = s.agent.agent_max_steps
        self._token_budget = s.agent.agent_token_budget_per_session
        self._tool_timeout = s.agent.agent_tool_timeout_seconds
        # 历史消息保留条数（复用上下文窗口配置；至少 2 条，避免丢掉最近往返）
        self._history_limit = max(2, s.agent.agent_context_window_steps)

    async def run(
        self,
        session_id: str,
        symbol: str,
        query: str,
        chat_history: Optional[list[ChatMessage]] = None,
    ) -> AgentResponse:
        correlation_id = f"agent-{session_id}-{uuid.uuid4().hex[:8]}"
        steps: list[ChatStep] = []
        used_tokens = 0
        start_ts = time.perf_counter()
        truncated = False
        fallback_reason: Optional[str] = None

        tools = self._registry.as_openai_tools()
        # 增量 messages：system + 历史(仅 user/assistant 文本) + 本轮问题；后续每步只追加
        messages: list[dict[str, Any]] = [{"role": "system", "content": NATIVE_SYSTEM_PROMPT}]
        for m in (chat_history or [])[-self._history_limit:]:
            role = m.role.value if isinstance(m.role, ChatRole) else str(m.role)
            if role not in ("user", "assistant"):
                role = "user"
            messages.append({"role": role, "content": m.content})
        messages.append({"role": "user", "content": f"(symbol: {symbol})\n{query}"})

        for step_idx in range(self._max_steps):
            step_start = time.perf_counter()

            # token budget guard
            if used_tokens > self._token_budget:
                truncated = True
                fallback_reason = "token_budget_exhausted"
                break

            llm_req = LlmRequest(
                purpose=LlmPurpose.AGENT_REASONER,
                messages=messages,
                tools=tools,
                tool_choice="auto",
                max_tokens=1500,
                temperature=0.2,
                correlation_id=correlation_id,
                fallback_strategy=FallbackStrategy.PRIMARY_THEN_SECONDARY,
                budget_tokens=1500,
            )
            try:
                resp = await self._gateway.complete(llm_req)
            except Exception as e:
                logger.warning("Agent LLM call failed step=%d corr_id=%s: %s", step_idx, correlation_id, e)
                fallback_reason = f"llm_error:{type(e).__name__}"
                break

            if resp.is_template:
                fallback_reason = resp.fallback_reason or "llm_template_fallback"
                break

            used_tokens += resp.total_tokens

            # 模型未发起工具调用 → 用自然语言直接作答，视作最终答案
            if not resp.tool_calls:
                answer_text = (resp.text or "").strip()
                steps.append(
                    ChatStep(
                        step_index=step_idx,
                        thought=None,
                        action_name=None,
                        observation=answer_text[:1000],
                        is_final=True,
                        latency_ms=int((time.perf_counter() - step_start) * 1000),
                    )
                )
                return self._success_response(
                    session_id, answer_text or "(empty)", steps, used_tokens, start_ts, correlation_id, symbol
                )

            # 把本轮 assistant 的 tool_calls 追加进 messages（后续 tool 消息按同一 id 回灌）
            messages.append(
                {
                    "role": "assistant",
                    "content": resp.text or None,
                    "tool_calls": [
                        {
                            "id": tc.id,
                            "type": "function",
                            "function": {"name": tc.name, "arguments": json.dumps(tc.arguments, default=str)},
                        }
                        for tc in resp.tool_calls
                    ],
                }
            )

            # 逐个执行本轮工具调用（一轮可并行多个）
            for tc in resp.tool_calls:
                if tc.name == "final_answer":
                    answer = tc.arguments.get("answer", "") if isinstance(tc.arguments, dict) else ""
                    steps.append(
                        ChatStep(
                            step_index=step_idx,
                            thought=resp.text or None,
                            action_name="final_answer",
                            action_input=tc.arguments,
                            observation={"answer": answer},
                            is_final=True,
                            latency_ms=int((time.perf_counter() - step_start) * 1000),
                        )
                    )
                    return self._success_response(
                        session_id, answer or "(empty)", steps, used_tokens, start_ts, correlation_id, symbol
                    )

                args = tc.arguments if isinstance(tc.arguments, dict) else {}
                observation = await self._dispatch(tc.name, args)
                obs_payload = observation.result if observation.success else {"error": observation.error}
                steps.append(
                    ChatStep(
                        step_index=step_idx,
                        thought=resp.text or None,
                        action_name=tc.name,
                        action_input=args,
                        observation=obs_payload,
                        is_final=False,
                        latency_ms=int((time.perf_counter() - step_start) * 1000),
                    )
                )
                # 工具结果回灌（OpenAI 要求每个 tool_call_id 都配一条 tool 消息）
                messages.append(
                    {
                        "role": "tool",
                        "tool_call_id": tc.id,
                        "name": tc.name,
                        "content": json.dumps(obs_payload, default=str)[:2000],
                    }
                )

        if not steps or fallback_reason in {"llm_template_fallback", "all_llm_failed"}:
            grounding_steps = await self._collect_grounding_steps(
                symbol=symbol,
                start_index=len(steps),
            )
            steps.extend(grounding_steps)

        # 步数耗尽或异常退出 → 走项目证据包兜底
        answer = self._template_fallback(query, symbol, steps, fallback_reason or "step_budget_exhausted")
        return AgentResponse(
            session_id=session_id,
            answer=answer,
            steps=steps,
            total_tokens=used_tokens,
            total_latency_ms=int((time.perf_counter() - start_ts) * 1000),
            correlation_id=correlation_id,
            is_template_fallback=True,
            fallback_reason=fallback_reason or "step_budget_exhausted",
            truncated=truncated or len(steps) >= self._max_steps,
            view_spec=self._synthesize_view_spec(steps, symbol),
        )

    async def _dispatch(self, action_name: str, action_input: dict[str, Any]) -> Observation:
        """带超时的工具调度：单工具阻塞不得拖垮整轮 ReAct。"""
        try:
            return await asyncio.wait_for(
                self._registry.dispatch(action_name, action_input),
                timeout=self._tool_timeout,
            )
        except asyncio.TimeoutError:
            logger.warning("Tool %s timed out after %.1fs", action_name, self._tool_timeout)
            return Observation(
                tool_name=action_name,
                success=False,
                error=f"tool_timeout: exceeded {self._tool_timeout}s",
            )

    def _success_response(
        self,
        session_id: str,
        answer: str,
        steps: list[ChatStep],
        used_tokens: int,
        start_ts: float,
        correlation_id: str,
        symbol: str,
    ) -> AgentResponse:
        """成功完成（拿到 final_answer 或自然语言作答）时的统一响应构造。"""
        return AgentResponse(
            session_id=session_id,
            answer=answer,
            steps=steps,
            total_tokens=used_tokens,
            total_latency_ms=int((time.perf_counter() - start_ts) * 1000),
            correlation_id=correlation_id,
            is_template_fallback=False,
            view_spec=self._synthesize_view_spec(steps, symbol),
        )

    async def _collect_grounding_steps(self, symbol: str, start_index: int = 0) -> list[ChatStep]:
        steps: list[ChatStep] = []
        for offset, (action_name, args_factory) in enumerate(self.GROUNDING_ACTIONS):
            step_start = time.perf_counter()
            args = args_factory(symbol)
            observation = await self._dispatch(action_name, args)
            steps.append(
                ChatStep(
                    step_index=start_index + offset,
                    thought=f"Collect project evidence with {action_name} before fallback answer.",
                    action_name=action_name,
                    action_input=args,
                    observation=observation.result if observation.success else {"error": observation.error},
                    is_final=False,
                    latency_ms=int((time.perf_counter() - step_start) * 1000),
                )
            )
        return steps

    @staticmethod
    def _template_fallback(query: str, symbol: str, steps: list[ChatStep], reason: str) -> str:
        steps_summary = "; ".join(
            f"{s.action_name or 'n/a'}({'ok' if s.observation else 'fail'})" for s in steps[-3:]
        )
        evidence = AgentOrchestrator._summarize_evidence(steps)
        if evidence:
            return (
                f"LLM 推理当前降级（原因：{reason}），但我已基于项目内数据工具完成一轮证据拉取。\n\n"
                f"交易对：{symbol}\n"
                f"证据概览：{evidence}\n\n"
                f"基于已观测数据的回答：当前可以先把问题拆成行情、告警、套利三个证据面继续判断；"
                f"若某一项 count 为 0，表示项目内对应链路没有返回可用样本，而不是市场一定没有事件。"
                f"原始问题：{query}\n"
                f"工具链：{steps_summary or '无'}"
            )
        return (
            f"⚠️ 推理引擎在 {reason} 时被终止，未能完成完整分析。"
            f"最后 3 步：{steps_summary or '无'}。"
            f"建议：缩窄问题范围或稍后重试。原始问题：『{query}』"
        )

    @staticmethod
    def _synthesize_view_spec(steps: list[ChatStep], symbol: str) -> Optional[dict[str, Any]]:
        """从 ReAct 证据合成前端动态视图规格（DynamicViewRenderer 契约）。

        P0 聚焦 KLINE_TREND——query_kline 是系统提示强制的接地工具，几乎必然出现，
        且渲染器对其数据形状（对象/数组皆可）容错最好。取最后一个成功且非空的
        query_kline 观测，避免被中途空结果覆盖。无可视化证据时返回 None（前端优雅跳过）。
        """
        kline_step: Optional[ChatStep] = None
        for step in steps:
            if step.action_name != "query_kline":
                continue
            obs = step.observation
            if isinstance(obs, dict) and obs.get("klines"):
                kline_step = step  # 持续覆盖 → 取最后一个有效的
        if kline_step is None:
            return None

        obs = kline_step.observation
        interval = "1m"
        if isinstance(kline_step.action_input, dict):
            interval = kline_step.action_input.get("timeframe") or "1m"
        return {
            "type": "KLINE_TREND",
            "title": f"{symbol} · {interval} K线走势（推理证据）",
            "data": {"klines": obs.get("klines", []), "interval": interval},
        }

    @staticmethod
    def _summarize_evidence(steps: list[ChatStep]) -> str:
        parts: list[str] = []
        for step in steps:
            if not isinstance(step.observation, dict):
                continue
            count = step.observation.get("count")
            if step.action_name == "query_kline":
                parts.append(f"K线 {count if count is not None else 0} 条")
            elif step.action_name == "query_alerts":
                parts.append(f"告警 {count if count is not None else 0} 条")
            elif step.action_name == "query_arbitrage_events":
                parts.append(f"套利事件 {count if count is not None else 0} 条")
            elif "error" in step.observation:
                parts.append(f"{step.action_name} 失败: {step.observation.get('error')}")
        return "；".join(parts)


_singleton: Optional[AgentOrchestrator] = None


def get_agent_orchestrator() -> AgentOrchestrator:
    global _singleton
    if _singleton is None:
        _singleton = AgentOrchestrator()
    return _singleton
