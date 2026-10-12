"""模板叙事 fallback — LLM 全部失败时用确定性文本生成 WhyResponse。

设计原则：
- 不消费 LLM token
- 仅引用实际存在的节点；空证据不伪造引用
- 文本结构化、可读
"""

from __future__ import annotations

from crypto_cognition_sidecar.api.contracts import (
    EvidenceNodeSchema,
    MarketEventSchema,
    WhyResponse,
)


def render_template_narrative(
    trigger: MarketEventSchema,
    ranked_nodes: list[EvidenceNodeSchema],
    correlation_id: str,
    reason: str = "llm_unavailable",
) -> WhyResponse:
    """保留证据供复核；不把引用有效误当作主张成立，也不生成占位引用。"""
    sources = {
        "OBSERVED": "来源标记为观测",
        "DERIVED": "派生数据",
        "SYNTHETIC": "模拟数据，非真实观测",
        "UNKNOWN": "来源未知",
    }
    if ranked_nodes:
        references = "、".join(
            f"{node.node_type}（{sources[node.provenance]}）[{node.node_id}]"
            for node in ranked_nodes
        )
        summary = (
            "[本地规则摘要] 本次收到以下待核验节点，不据此判断市场原因、相关性或信号冲突："
            + references
            + "。"
        )
    else:
        summary = "[本地规则摘要] 没有可展示的证据节点，无法判断事件原因。"

    return WhyResponse(
        summary=summary,
        drivers=[],
        counter_evidence=[],
        analogies=[],
        nodes=ranked_nodes,
        execution_path="DETERMINISTIC_FALLBACK",
        degraded_reason=reason[:256],
        model="local-template",
        tokens_in=0,
        tokens_out=0,
        latency_ms=0,
        correlation_id=correlation_id,
    )
