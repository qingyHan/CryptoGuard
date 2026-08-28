"""模板叙事 fallback — LLM 全部失败时用确定性文本生成 WhyResponse。

设计原则：
- 不消费 LLM token
- 始终通过 CitationLinter 校验
- 文本结构化、可读
"""

from __future__ import annotations

from crypto_cognition_sidecar.api.contracts import (
    AnalogySchema,
    CounterEvidenceSchema,
    DriverSchema,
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
    """构造一份不依赖 LLM 的"模板叙事"WhyResponse。

    特点：
    - 一定通过 CitationLinter（每条 claim 至少引用 1 个有效 node_id）
    - 不产生幻觉（不编造 evidence_id）
    - 保留 metadata 让前端知道这是 fallback
    """
    primary_node_id = ranked_nodes[0].node_id if ranked_nodes else "n/a"

    # Summary — 至少含一个引用
    summary = (
        f"{trigger.symbol} 在 {trigger.trigger_time} 触发了 {trigger.event_type} 事件 [{primary_node_id}]。"
        f"由于 LLM 推理通道当前不可用（{reason}），以下是基于证据节点 [{primary_node_id}] 的模板化总结。"
    )

    # Drivers — 把 top-3 ranked nodes 包装为弱断言
    drivers: list[DriverSchema] = []
    for node in ranked_nodes[:3]:
        drivers.append(
            DriverSchema(
                claim=f"证据节点 [{node.node_id}] (类型 {node.node_type}) 的相关性得分为 {node.relevance_score:.2f}",
                evidence_ids=[node.node_id],
                confidence=min(0.6, max(0.3, node.relevance_score)),
            )
        )

    if not drivers and ranked_nodes:
        # 兜底：至少一条
        drivers.append(
            DriverSchema(
                claim=f"已识别证据节点 [{primary_node_id}]，但当前无法生成因果推断",
                evidence_ids=[primary_node_id],
                confidence=0.3,
            )
        )

    # CounterEvidence — 留空（模板叙事不主动产生反证）
    counter: list[CounterEvidenceSchema] = []

    # Analogies — 留空
    analogies: list[AnalogySchema] = []

    return WhyResponse(
        summary=summary,
        drivers=drivers,
        counter_evidence=counter,
        analogies=analogies,
        nodes=ranked_nodes,
        execution_path="DETERMINISTIC_FALLBACK",
        degraded_reason=reason[:256],
        model="local-template",
        tokens_in=0,
        tokens_out=0,
        latency_ms=0,
        correlation_id=correlation_id,
    )
