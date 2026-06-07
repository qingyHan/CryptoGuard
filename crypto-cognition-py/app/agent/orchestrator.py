"""Agent Orchestrator — ReAct 推理闭环

设计原则：
- 单进程内的 ReAct 循环（Thought / Action / Observation）
- 严格步数上限（默认 8）+ token 预算上限（默认 30k/会话）
- 失控/超限 → 强制 final_answer + 降级模板提示
- 所有 LLM 调用经 LlmGateway（自动 fallback / cache / budget）

未来演进：可平移到 LangGraph StateGraph；当前手写更可控、更易调试。
"""
from __future__ import annotations

import asyncio
import json
import logging
import re
import time
import uuid
from collections import deque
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


REACT_SYSTEM_PROMPT = """\
You are an autonomous crypto market analyst embedded inside the CryptoGuard project.
Your value is project-grounded reasoning, not generic API Q&A.

Mandatory behavior:
- Before giving a market, risk, alert, arbitrage, data-quality, or operations answer, call at least one project data tool.
- Prefer evidence from query_kline, query_alerts, query_arbitrage_events, compute_feature_snapshot, get_model_prediction, and build_evidence_graph.
- In the final answer, explicitly distinguish observed project data from inference.
- If project data is missing, say what was missing and what tool/query failed or returned empty.

Output STRICT format per step:
Thought: <your reasoning about what to do next>
Action: <tool_name>
Action Input: <valid JSON args for the tool>

When ready to answer the user, call the special tool `final_answer` with the answer text.
Do NOT include explanations outside the Thought/Action/Action Input format.

You can use these tools:
{tools_block}

Conversation so far:
{history_block}

User's new question (symbol: {symbol}):
{query}
"""


class AgentOrchestrator:
    """ReAct 推理调度器"""

    THOUGHT_RE = re.compile(r"Thought\s*:\s*(.+?)(?=\n\s*Action\s*:|\Z)", re.DOTALL | re.IGNORECASE)
    ACTION_RE = re.compile(r"Action\s*:\s*([a-zA-Z_][a-zA-Z0-9_]*)", re.IGNORECASE)
    ACTION_INPUT_RE = re.compile(r"Action\s*Input\s*:\s*(\{.*?\}|\[.*?\])", re.DOTALL | re.IGNORECASE)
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
        self._context_window_steps = s.agent.agent_context_window_steps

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

        history_block = self._format_history(chat_history or [])
        tools_block = self._registry.describe_for_prompt()

        # 拼初始 prompt
        # running_context 仅保留最近 N 步（deque maxlen），防止长会话 prompt 无界膨胀爆 token
        recent_steps: deque[str] = deque(maxlen=max(1, self._context_window_steps))
        truncated = False
        fallback_reason: Optional[str] = None

        for step_idx in range(self._max_steps):
            step_start = time.perf_counter()
            prompt = REACT_SYSTEM_PROMPT.format(
                tools_block=tools_block,
                history_block=history_block,
                symbol=symbol,
                query=query,
            )
            if recent_steps:
                prompt += "\n\n=== Prior steps in this session ===\n" + "".join(recent_steps)

            # token budget guard
            if used_tokens > self._token_budget:
                truncated = True
                fallback_reason = "token_budget_exhausted"
                break

            llm_req = LlmRequest(
                purpose=LlmPurpose.AGENT_REASONER,
                prompt=prompt,
                system_prompt="Output only Thought/Action/Action Input or final_answer call. No prose.",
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

            # 解析 LLM 输出
            thought = self._safe_match(self.THOUGHT_RE, resp.text)
            action_name = self._safe_match(self.ACTION_RE, resp.text)
            action_input_raw = self._safe_match(self.ACTION_INPUT_RE, resp.text)
            action_input: dict[str, Any] = {}
            if action_input_raw:
                try:
                    action_input = json.loads(action_input_raw)
                except Exception:
                    # 容错：尝试把单引号转双引号
                    try:
                        action_input = json.loads(action_input_raw.replace("'", '"'))
                    except Exception:
                        action_input = {"_raw": action_input_raw}

            if not action_name:
                # LLM 没遵守格式 → 试着把整段当作 final answer
                fallback_reason = "no_action_in_output"
                steps.append(
                    ChatStep(
                        step_index=step_idx,
                        thought=thought,
                        action_name=None,
                        observation=resp.text[:1000],
                        is_final=True,
                        latency_ms=int((time.perf_counter() - step_start) * 1000),
                    )
                )
                break

            # 执行工具（带单工具超时保护）
            observation = await self._dispatch(action_name, action_input)
            is_final = action_name == "final_answer" and observation.success

            step = ChatStep(
                step_index=step_idx,
                thought=thought,
                action_name=action_name,
                action_input=action_input,
                observation=observation.result if observation.success else {"error": observation.error},
                is_final=is_final,
                latency_ms=int((time.perf_counter() - step_start) * 1000),
            )
            steps.append(step)

            # 更新 running_context（让 LLM 知道前面发生了什么）；超窗的早期步骤自动出队
            recent_steps.append(
                f"\nStep {step_idx}:\n"
                f"  Thought: {thought or '(none)'}\n"
                f"  Action: {action_name}\n"
                f"  Observation: {json.dumps(step.observation, default=str)[:600]}\n"
            )

            if is_final:
                answer = action_input.get("answer", "") if isinstance(action_input, dict) else ""
                return AgentResponse(
                    session_id=session_id,
                    answer=answer or "(empty)",
                    steps=steps,
                    total_tokens=used_tokens,
                    total_latency_ms=int((time.perf_counter() - start_ts) * 1000),
                    correlation_id=correlation_id,
                    is_template_fallback=False,
                    view_spec=self._synthesize_view_spec(steps, symbol),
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

    @staticmethod
    def _safe_match(pattern: re.Pattern, text: str) -> Optional[str]:
        m = pattern.search(text or "")
        return m.group(1).strip() if m else None

    @staticmethod
    def _format_history(history: list[ChatMessage], limit: int = 6) -> str:
        if not history:
            return "(no prior messages)"
        tail = history[-limit:]
        lines = [f"[{m.role.value}] {m.content}" for m in tail]
        return "\n".join(lines)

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
