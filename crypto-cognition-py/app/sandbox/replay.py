"""Counterfactual Replay Service — 反事实回放编排

实际"重算"由 Java/Flink Mini Job 完成；本服务负责：
1. 接收用户的 mutation_spec（"剔除某些 trade 事件"等）
2. 调 Java /api/internal/replay/run 触发 Flink Mini Job
3. 收集 baseline vs counterfactual 的指标差
4. 用 LLM 对差异做一段叙事化解释（可选）
"""
from __future__ import annotations

import logging
from typing import Any, Optional

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

from app.data_access import get_java_client
from app.llm import FallbackStrategy, LlmPurpose, LlmRequest, get_llm_gateway

logger = logging.getLogger("app.sandbox.replay")


class _Base(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class MutationSpec(_Base):
    op: str = Field(description="remove | replace | inject")
    target_time: str = Field(description="ISO8601 anchor time")
    trade_ids: list[str] = Field(default_factory=list)
    window_seconds: int = 300
    extra: dict[str, Any] = Field(default_factory=dict)


class ReplayRequest(_Base):
    symbol: str
    mutation: MutationSpec
    explain: bool = True


class ReplayResult(_Base):
    symbol: str
    target_time: str
    baseline: dict[str, Any]
    counterfactual: dict[str, Any]
    diff: dict[str, Any]
    explanation: Optional[str] = None
    elapsed_ms: int = 0


class CounterfactualReplayService:
    """反事实回放编排服务"""

    def __init__(self) -> None:
        self._gateway = get_llm_gateway()
        self._java = get_java_client()

    async def run(self, req: ReplayRequest) -> ReplayResult:
        # 1. 调 Java 触发 Mini Job
        java_payload = {
            "symbol": req.symbol,
            "op": req.mutation.op,
            "targetTime": req.mutation.target_time,
            "tradeIds": req.mutation.trade_ids,
            "windowSeconds": req.mutation.window_seconds,
            "extra": req.mutation.extra,
        }
        try:
            result = await self._java._post("/api/internal/replay/run", java_payload)  # noqa: SLF001
        except Exception as e:
            logger.error("Replay Mini Job failed: %s", e)
            return ReplayResult(
                symbol=req.symbol,
                target_time=req.mutation.target_time,
                baseline={},
                counterfactual={},
                diff={"error": str(e)},
                explanation="Replay backend unavailable",
            )

        baseline = result.get("baseline", {}) if isinstance(result, dict) else {}
        counterfactual = result.get("counterfactual", {}) if isinstance(result, dict) else {}
        diff = result.get("diff", {}) if isinstance(result, dict) else {}
        elapsed = int(result.get("elapsedMs", 0)) if isinstance(result, dict) else 0

        # 2. 可选：LLM 解释
        explanation: Optional[str] = None
        if req.explain:
            explanation = await self._narrate_diff(req.symbol, req.mutation, baseline, counterfactual, diff)

        return ReplayResult(
            symbol=req.symbol,
            target_time=req.mutation.target_time,
            baseline=baseline,
            counterfactual=counterfactual,
            diff=diff,
            explanation=explanation,
            elapsed_ms=elapsed,
        )

    async def _narrate_diff(
        self,
        symbol: str,
        mutation: MutationSpec,
        baseline: dict[str, Any],
        counterfactual: dict[str, Any],
        diff: dict[str, Any],
    ) -> str:
        prompt = (
            f"用户对 {symbol} 在 {mutation.target_time} 附近的市场数据做了一次反事实推演，"
            f"操作: {mutation.op}，影响 {len(mutation.trade_ids)} 条 trade，窗口 {mutation.window_seconds}s。\n\n"
            f"基线指标（原始）: {baseline}\n"
            f"反事实指标（移除后）: {counterfactual}\n"
            f"差异: {diff}\n\n"
            f"请用 3-5 句话向中文用户解释：哪些指标变化最大？这暗示了什么？"
        )
        req = LlmRequest(
            purpose=LlmPurpose.GENERIC,
            prompt=prompt,
            system_prompt="你是金融分析助手；只基于给出的数字推断，不要编造数据。",
            max_tokens=600,
            temperature=0.3,
            fallback_strategy=FallbackStrategy.PRIMARY_THEN_SECONDARY,
            budget_tokens=600,
        )
        resp = await self._gateway.complete(req, template_fallback=lambda: "差异已计算，但解释生成不可用。")
        return resp.text


_singleton: Optional[CounterfactualReplayService] = None


def get_replay_service() -> CounterfactualReplayService:
    global _singleton
    if _singleton is None:
        _singleton = CounterfactualReplayService()
    return _singleton
