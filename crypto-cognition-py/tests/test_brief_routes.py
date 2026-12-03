from __future__ import annotations

import pytest
from prometheus_client import REGISTRY
from pydantic import ValidationError

from crypto_cognition_sidecar.agent.contracts import AgentResponse, ChatStep
from crypto_cognition_sidecar.api.routes.brief import (
    BriefGenerateRequest,
    BriefResponse,
    EvidenceRef,
    generate_brief,
)
from crypto_cognition_sidecar.briefing.models import BriefHistoryStatus
from crypto_cognition_sidecar.integrations.java_api.client import JavaApiError
from crypto_cognition_sidecar.integrations.java_api.outcomes import HistoricalOutcomeStatistics

DEFAULT_EVIDENCE_NODE = "brief:alert-1:0:query_alerts"


class FakeOrchestrator:
    def __init__(
        self,
        answer: str,
        steps: list[ChatStep] | None = None,
        *,
        grounded: bool = True,
        evidence_count: int = 1,
        data_missing_reason: str | None = None,
    ) -> None:
        self.answer = answer
        self.steps = steps
        self.grounded = grounded
        self.evidence_count = evidence_count
        self.data_missing_reason = data_missing_reason
        self.requests: list[dict] = []

    async def run(
        self, session_id: str, symbol: str, query: str, chat_history=None
    ) -> AgentResponse:
        self.requests.append({"session_id": session_id, "symbol": symbol, "query": query})
        return AgentResponse(
            session_id=session_id,
            answer=self.answer,
            steps=self.steps
            or [
                ChatStep(
                    step_index=0,
                    action_name="query_alerts",
                    action_input={"symbol": symbol},
                    observation={
                        "count": 1,
                        "alerts": [{"symbol": symbol, "alertType": "ARBITRAGE_OPPORTUNITY"}],
                        "source": "mysql/alert_record",
                        "provenance": "DERIVED",
                    },
                    is_final=False,
                )
            ],
            total_tokens=17,
            total_latency_ms=12,
            correlation_id="brief-test",
            grounded=self.grounded,
            evidence_count=self.evidence_count,
            data_missing_reason=self.data_missing_reason,
        )


class FakeJavaClient:
    def __init__(self, hit_rate=None, error: JavaApiError | None = None) -> None:
        self.hit_rate = hit_rate
        self.error = error
        self.calls: list[dict] = []

    async def get_historical_hit_rate(self, symbol: str, signal: str, horizon_minutes: int = 30):
        self.calls.append({"symbol": symbol, "signal": signal, "horizon_minutes": horizon_minutes})
        if self.error is not None:
            raise self.error
        return self.hit_rate


def _req(**metadata):
    return BriefGenerateRequest(
        alert_id="alert-1",
        symbol="BTC-USDT",
        alert_type="ARBITRAGE_OPPORTUNITY",
        severity="HIGH",
        trigger_time=1781275841000,
        metadata=metadata,
    )


def test_brief_response_schema_constrains_provenance_and_advisory_only():
    evidence_schema = EvidenceRef.model_json_schema(by_alias=True)["properties"]["provenance"]
    response_schema = BriefResponse.model_json_schema(by_alias=True)["properties"]["isAdvisoryOnly"]

    assert evidence_schema["enum"] == ["OBSERVED", "DERIVED", "SYNTHETIC", "UNKNOWN"]
    assert response_schema["const"] is True

    with pytest.raises(ValidationError):
        EvidenceRef(node_id="node-1", type="query_kline", provenance="UNDECLARED")

    with pytest.raises(ValidationError):
        BriefResponse(
            alert_id="alert-1",
            symbol="BTC-USDT",
            severity="HIGH",
            summary="需要人工复核 [node-1]。",
            recommendation="仅供人工复核。",
            is_advisory_only=False,
            historical_hit_rate_status=BriefHistoryStatus.NOT_APPLICABLE,
            model="agent-orchestrator",
            generated_at=1781275841000,
        )


def test_brief_request_bounds_context_fields():
    with pytest.raises(ValidationError, match="metadata"):
        _req(large="x" * 16_001)
    with pytest.raises(ValidationError, match="symbol"):
        BriefGenerateRequest(
            alert_id="alert-1",
            symbol="x" * 65,
            alert_type="ARBITRAGE_OPPORTUNITY",
            severity="HIGH",
            trigger_time=1781275841000,
        )


@pytest.mark.asyncio
async def test_generate_brief_uses_direction_signal_for_historical_hit_rate(monkeypatch):
    orchestrator = FakeOrchestrator(f"价差扩大，需要人工复核 [{DEFAULT_EVIDENCE_NODE}]。")
    java = FakeJavaClient(
        HistoricalOutcomeStatistics(
            horizon_minutes=30, sample_count=2, win_rate=0.5, average_aligned_return=0.008
        )
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY", netSpreadPct=0.25))

    assert response.is_advisory_only is True
    assert response.historical_hit_rate is not None
    assert response.historical_hit_rate.win_rate == 0.5
    assert response.historical_hit_rate.avg_return30m == 0.008
    assert response.historical_hit_rate_status is BriefHistoryStatus.AVAILABLE
    assert java.calls == [{"symbol": "BTC-USDT", "signal": "BUY", "horizon_minutes": 30}]
    assert response.net_spread_pct == 0.25
    assert response.evidence_refs[0].node_id == DEFAULT_EVIDENCE_NODE


@pytest.mark.asyncio
async def test_generate_brief_emits_stable_evidence_nodes_with_provenance_details(monkeypatch):
    stable_node = "brief:alert-1:3:query_kline"
    orchestrator = FakeOrchestrator(
        "价差扩大，需要人工复核。",
        steps=[
            ChatStep(
                step_index=3,
                action_name="query_kline",
                action_input={
                    "symbol": "BTC-USDT",
                    "timeframe": "1m",
                    "windowStart": 1781275800000,
                    "windowEnd": 1781275860000,
                },
                observation={
                    "count": 2,
                    "source": "clickhouse.dwd_kline",
                    "provenance": "DERIVED",
                    "observedAt": 1781275860000,
                    "freshnessMs": 250,
                    "klines": [
                        {
                            "interval": "1m",
                            "open_time": "2026-06-12T17:30:00",
                            "open": 63580,
                            "high": 63600,
                            "low": 63570,
                            "close": 63586.6,
                            "volume": 1,
                        },
                        {
                            "interval": "1m",
                            "open_time": "2026-06-12T17:31:00",
                            "open": 63586.6,
                            "high": 63600,
                            "low": 63570,
                            "close": 63590.0,
                            "volume": 1,
                        },
                    ],
                    "retrievedAt": "2026-06-12T17:32:00Z",
                },
                latency_ms=7,
                is_final=False,
            )
        ],
    )
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert stable_node in response.summary
    ref = response.evidence_refs[0]
    assert ref.node_id == stable_node
    assert ref.type == "query_kline"
    assert ref.tool_name == "query_kline"
    assert ref.source == "clickhouse.dwd_kline"
    assert ref.provenance == "DERIVED"
    assert ref.observed_at == 1781275860000
    assert ref.window_start == 1781275800000
    assert ref.window_end == 1781275860000
    assert ref.freshness_ms == 250
    assert len(ref.payload_hash) == 64
    assert response.model_dump(by_alias=True)["evidenceRefs"][0]["toolName"] == "query_kline"


@pytest.mark.asyncio
async def test_generate_brief_marks_failed_grounding_as_unavailable_not_observed(monkeypatch):
    orchestrator = FakeOrchestrator(
        "项目内证据不足。",
        steps=[
            ChatStep(
                step_index=0,
                action_name="query_alerts",
                action_input={"symbol": "BTC-USDT"},
                observation={"error": "RuntimeError: tool_execution_failed"},
                is_final=False,
            )
        ],
        grounded=False,
        evidence_count=0,
        data_missing_reason="project_evidence_unavailable",
    )
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert response.grounded is False
    assert response.evidence_count == 0
    assert response.data_missing_reason == "project_evidence_unavailable"
    assert all(ref.type != "query_alerts" for ref in response.evidence_refs)
    assert response.evidence_refs[0].type == "evidence_unavailable"
    assert response.evidence_refs[0].provenance == "UNKNOWN"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "payload",
    [
        {"count": 1},
        {
            "count": 1,
            "alerts": [{"symbol": "BTC-USDT", "alertType": "PRICE_SPIKE"}],
            "source": "test",
            "provenance": "SYNTHETIC",
        },
        {
            "count": 1,
            "alerts": [{"symbol": "ETH-USDT", "alertType": "PRICE_SPIKE"}],
            "source": "test",
            "provenance": "DERIVED",
        },
    ],
)
async def test_brief_cannot_publish_ineligible_tool_results_as_evidence(monkeypatch, payload):
    orchestrator = FakeOrchestrator(
        "需要人工复核。",
        steps=[
            ChatStep(
                step_index=0,
                action_name="query_alerts",
                action_input={"symbol": "BTC-USDT"},
                observation=payload,
            )
        ],
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    response = await generate_brief(_req())
    assert not response.grounded
    assert response.evidence_count == 0
    assert [ref.type for ref in response.evidence_refs] == ["evidence_unavailable"]


@pytest.mark.asyncio
async def test_generate_brief_returns_null_hit_rate_when_signal_unknown(monkeypatch):
    orchestrator = FakeOrchestrator(f"当前缺少可确定方向信号 [{DEFAULT_EVIDENCE_NODE}]。")
    java = FakeJavaClient(
        HistoricalOutcomeStatistics(
            horizon_minutes=30, sample_count=1, win_rate=1.0, average_aligned_return=0.01
        )
    )
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(spreadPct=0.1))

    assert response.historical_hit_rate is None
    assert response.historical_hit_rate_status is BriefHistoryStatus.NOT_APPLICABLE
    assert java.calls == []


@pytest.mark.asyncio
@pytest.mark.parametrize("failed", [False, True])
async def test_brief_preserves_its_summary_and_distinguishes_empty_from_unavailable_history(
    monkeypatch, failed, caplog
):
    orchestrator = FakeOrchestrator(f"需要人工复核 [{DEFAULT_EVIDENCE_NODE}]。")
    error = JavaApiError("/api/internal/model/outcome/hit-rate", 503, "sensitive-test-payload")
    java = FakeJavaClient(error=error if failed else None)
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)
    status = BriefHistoryStatus.UNAVAILABLE if failed else BriefHistoryStatus.EMPTY
    before = REGISTRY.get_sample_value(
        "cognition_brief_history_reads_total", {"status": status.value}
    )
    assert before is not None

    response = await generate_brief(_req(directionSignal="BUY"))

    assert response.summary.startswith("需要人工复核")
    assert response.grounded
    assert response.historical_hit_rate is None
    assert response.historical_hit_rate_status is status
    assert (
        response.model_dump(mode="json", by_alias=True)["historicalHitRateStatus"] == status.value
    )
    assert (
        REGISTRY.get_sample_value("cognition_brief_history_reads_total", {"status": status.value})
        == before + 1
    )
    assert "sensitive-test-payload" not in caplog.text


@pytest.mark.asyncio
async def test_generate_brief_sanitizes_executable_recommendations(monkeypatch):
    orchestrator = FakeOrchestrator(f"立即下单买入 BTC [{DEFAULT_EVIDENCE_NODE}]。")
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert "下单" not in response.recommendation
    assert "买入" not in response.recommendation
    assert response.is_advisory_only is True


@pytest.mark.asyncio
async def test_generate_brief_sanitizes_english_execution_words(monkeypatch):
    orchestrator = FakeOrchestrator(f"Place order to buy BTC now [{DEFAULT_EVIDENCE_NODE}].")
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert "Place order" not in response.recommendation
    assert "buy BTC" not in response.recommendation
    assert response.is_advisory_only is True


@pytest.mark.asyncio
async def test_generate_brief_does_not_over_sanitize_market_context_words(monkeypatch):
    orchestrator = FakeOrchestrator(
        f"Orderbook imbalance shows buyer pressure easing [{DEFAULT_EVIDENCE_NODE}]."
    )
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="HOLD"))

    assert "Orderbook imbalance" in response.recommendation
    assert "buyer pressure" in response.recommendation
    assert response.is_advisory_only is True


@pytest.mark.asyncio
async def test_generate_brief_degrades_uncited_summary_without_crashing(monkeypatch):
    orchestrator = FakeOrchestrator("价差扩大，需要人工复核。")
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert f"[{DEFAULT_EVIDENCE_NODE}]" in response.summary
    assert response.evidence_refs[0].provenance == "DERIVED"


@pytest.mark.asyncio
async def test_generate_brief_replaces_invalid_citation_with_valid_evidence(monkeypatch):
    orchestrator = FakeOrchestrator("价差扩大 [missing]。")
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert "[missing]" not in response.summary
    assert f"[{DEFAULT_EVIDENCE_NODE}]" in response.summary


@pytest.mark.asyncio
async def test_generate_brief_caps_summary_after_adding_required_citations(monkeypatch):
    orchestrator = FakeOrchestrator("价差扩大需要人工复核" * 40)
    java = FakeJavaClient()
    monkeypatch.setattr(
        "crypto_cognition_sidecar.api.routes.brief.get_agent_orchestrator", lambda: orchestrator
    )
    monkeypatch.setattr("crypto_cognition_sidecar.api.routes.brief.get_java_client", lambda: java)

    response = await generate_brief(_req(directionSignal="BUY"))

    assert len(response.summary) <= 300
    assert f"[{DEFAULT_EVIDENCE_NODE}]" in response.summary
