from datetime import UTC, datetime
from unittest.mock import AsyncMock

import pytest

from crypto_cognition_sidecar.api.contracts import (
    AnalogySchema,
    DriverSchema,
    EvidenceNodeSchema,
    MarketEventSchema,
    WhyRequest,
    WhyResponse,
)
from crypto_cognition_sidecar.why_engine.linter import CitationLinter
from crypto_cognition_sidecar.why_engine.template_narrative import render_template_narrative
from crypto_cognition_sidecar.why_engine.why_service import WhyEngineService


def test_analogy_outcome_status_does_not_confuse_missing_data_with_zero():
    pending = AnalogySchema(
        case_id="case_pending",
        post_outcome_pct=None,
        outcome_status="WAITING_DATA",
        similarity=0.8,
    )
    assert pending.post_outcome_pct is None

    with pytest.raises(ValueError, match="matured analogy must include post_outcome_pct"):
        AnalogySchema(case_id="case_missing", post_outcome_pct=None, similarity=0.8)

    with pytest.raises(ValueError, match="unmatured analogy must not include post_outcome_pct"):
        AnalogySchema(
            case_id="case_incomplete",
            post_outcome_pct=0.0,
            outcome_status="WAITING_DATA",
            similarity=0.8,
        )


@pytest.mark.asyncio
async def test_why_service_and_linter():
    # 构造模拟事件和证据节点。
    event = MarketEventSchema(
        event_id="evt_123",
        event_type="PRICE_SPIKE",
        symbol="BTCUSDT",
        trigger_time=datetime.now(UTC),
        message="BTC price spiked by 5%",
        payload_json="{}",
    )

    node1 = EvidenceNodeSchema(
        graph_id="g_1",
        node_id="node_1",
        node_type="MARKET_EVENT",
        payload='{"message": "Whale bought BTC"}',
        relevance_score=0.9,
        created_at=datetime.now(UTC),
    )

    request = WhyRequest(
        trigger=event,
        ranked_nodes=[node1],
        correlation_id="test_why",
        collectionStatus={"CASE_HISTORY": "UNAVAILABLE"},
    )
    assert request.collection_status == {"CASE_HISTORY": "UNAVAILABLE"}
    with pytest.raises(ValueError):
        WhyRequest(
            trigger=event, ranked_nodes=[node1], collectionStatus={"CASE_HISTORY": "HEALTHY"}
        )
    valid_node_ids = {node1.node_id}
    assert request.trigger.event_id == event.event_id

    # 验证 Why 服务可以完成实例化。
    service = WhyEngineService()
    assert service is not None
    service._gateway = AsyncMock()
    service._gateway.complete.side_effect = RuntimeError("offline test")
    await service.analyze(request)
    sent = service._gateway.complete.call_args.args[0]
    assert '"CASE_HISTORY": "UNAVAILABLE"' in sent.prompt
    assert "never evidence that an event did not occur" in sent.prompt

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


def test_evidence_timestamps_require_timezone():
    with pytest.raises(ValueError, match="timestamp must include timezone"):
        MarketEventSchema(
            event_id="evt_1",
            event_type="PRICE_SPIKE",
            symbol="BTCUSDT",
            trigger_time=datetime.now(),
            message="event",
            payload_json="{}",
        )


def test_template_fallback_passes_the_same_citation_contract():
    event = MarketEventSchema(
        event_id="evt_fallback",
        event_type="PRICE_SPIKE",
        symbol="BTCUSDT",
        trigger_time=datetime.now(UTC),
        message="BTC price spiked",
        payload_json="{}",
    )
    node = EvidenceNodeSchema(
        graph_id="g_fallback",
        node_id="node_fallback",
        node_type="MARKET_EVENT",
        payload='{"message": "observed price spike"}',
        relevance_score=0.9,
        created_at=datetime.now(UTC),
    )

    response = render_template_narrative(event, [node], "corr-fallback", "llm_gateway_error")

    assert CitationLinter().verify(response, {node.node_id}) is True
    assert response.execution_path == "DETERMINISTIC_FALLBACK"
    assert response.degraded_reason == "llm_gateway_error"
    assert response.drivers == []
    assert response.counter_evidence == []
    assert response.analogies == []
    assert "来源未知" in response.summary
    empty = render_template_narrative(event, [], "corr-empty")
    assert "[n/a]" not in empty.summary
    assert event.symbol not in empty.summary
    assert empty.nodes == []
    synthetic = node.model_copy(update={"node_type": "MODEL_PREDICTION", "provenance": "SYNTHETIC"})
    simulated = render_template_narrative(event, [synthetic], "corr-synthetic")
    assert "模拟数据，非真实观测" in simulated.summary
    assert simulated.counter_evidence == []
