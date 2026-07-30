from datetime import datetime

import pytest

from crypto_cognition_sidecar.api.contracts import (
    DriverSchema,
    EvidenceNodeSchema,
    MarketEventSchema,
    WhyRequest,
    WhyResponse,
)
from crypto_cognition_sidecar.why_engine.linter import CitationLinter
from crypto_cognition_sidecar.why_engine.template_narrative import render_template_narrative
from crypto_cognition_sidecar.why_engine.why_service import WhyEngineService


@pytest.mark.asyncio
async def test_why_service_and_linter():
    # 构造模拟事件和证据节点。
    event = MarketEventSchema(
        event_id="evt_123",
        event_type="PRICE_SPIKE",
        symbol="BTCUSDT",
        trigger_time=datetime.now(),
        message="BTC price spiked by 5%",
        payload_json="{}",
    )

    node1 = EvidenceNodeSchema(
        graph_id="g_1",
        node_id="node_1",
        node_type="MARKET_EVENT",
        payload='{"message": "Whale bought BTC"}',
        relevance_score=0.9,
        created_at=datetime.now(),
    )

    request = WhyRequest(trigger=event, ranked_nodes=[node1], correlation_id="test_why")
    valid_node_ids = {node1.node_id}
    assert request.trigger.event_id == event.event_id

    # 验证 Why 服务可以完成实例化。
    service = WhyEngineService()
    assert service is not None

    # 验证引用校验器的核心约束。
    linter = CitationLinter()

    # 1. 合法响应应通过。
    valid_res = WhyResponse(
        summary="Market moved because of a big purchase [node_1].",
        drivers=[
            DriverSchema(
                claim="Whale bought BTC [node_1].", evidence_ids=["node_1"], confidence=0.9
            )
        ],
        counter_evidence=[],
        analogies=[],
    )
    assert linter.verify(valid_res, valid_node_ids)

    # 2. 未闭合引用括号应失败。
    invalid_res1 = WhyResponse(
        summary="Market moved because of a big purchase [node_1.",
        drivers=[
            DriverSchema(
                claim="Whale bought BTC [node_1].", evidence_ids=["node_1"], confidence=0.9
            )
        ],
        counter_evidence=[],
        analogies=[],
    )
    assert not linter.verify(invalid_res1, valid_node_ids)

    # 3. 缺少引用应失败。
    invalid_res2 = WhyResponse(
        summary="Market moved because of a big purchase.",
        drivers=[
            DriverSchema(
                claim="Whale bought BTC [node_1].", evidence_ids=["node_1"], confidence=0.9
            )
        ],
        counter_evidence=[],
        analogies=[],
    )
    assert not linter.verify(invalid_res2, valid_node_ids)

    # 4. 虚构引用应失败。
    invalid_res3 = WhyResponse(
        summary="Market moved because of a big purchase [node_2].",
        drivers=[
            DriverSchema(
                claim="Whale bought BTC [node_1].", evidence_ids=["node_1"], confidence=0.9
            )
        ],
        counter_evidence=[],
        analogies=[],
    )
    assert not linter.verify(invalid_res3, valid_node_ids)


def test_template_fallback_passes_the_same_citation_contract():
    event = MarketEventSchema(
        event_id="evt_fallback",
        event_type="PRICE_SPIKE",
        symbol="BTCUSDT",
        trigger_time=datetime.now(),
        message="BTC price spiked",
        payload_json="{}",
    )
    node = EvidenceNodeSchema(
        graph_id="g_fallback",
        node_id="node_fallback",
        node_type="MARKET_EVENT",
        payload='{"message": "observed price spike"}',
        relevance_score=0.9,
        created_at=datetime.now(),
    )

    response = render_template_narrative(event, [node], "corr-fallback", "llm_gateway_error")

    assert CitationLinter().verify(response, {node.node_id}) is True
