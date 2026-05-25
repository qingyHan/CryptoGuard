"""SDK 冒烟测试 — 用 respx mock 服务端，验证 7 个 Resource 全部能 round-trip"""
from __future__ import annotations

import pytest
import respx
import httpx

from crypto_cognition_sdk import CognitionClient, CognitionAPIError, CognitionConfigError

BASE = "http://test.local"


def test_config_error_when_base_url_missing(monkeypatch):
    monkeypatch.delenv("COGNITION_BASE_URL", raising=False)
    with pytest.raises(CognitionConfigError):
        CognitionClient()


@pytest.mark.asyncio
async def test_why_analyze_round_trip():
    fake = {
        "summary": "Sell pressure dominated [n1].",
        "drivers": [{"claim": "x [n1]", "evidenceIds": ["n1"], "confidence": 0.7}],
        "counterEvidence": [],
        "analogies": [],
        "model": "claude-sonnet",
        "tokensIn": 100,
        "tokensOut": 200,
        "latencyMs": 500,
    }
    with respx.mock(base_url=BASE) as router:
        route = router.post("/api/v1/cognition/why/analyze").mock(
            return_value=httpx.Response(200, json=fake)
        )
        async with CognitionClient(base_url=BASE) as cli:
            resp = await cli.why.analyze(trigger={"event_id": "x"}, ranked_nodes=[])
        assert route.called
        assert resp.summary.startswith("Sell pressure")
        assert resp.drivers[0].confidence == 0.7
        assert resp.tokens_in == 100
        assert resp.latency_ms == 500


@pytest.mark.asyncio
async def test_agent_chat_and_federate():
    with respx.mock(base_url=BASE) as router:
        router.post("/api/v1/cognition/agent/run").mock(
            return_value=httpx.Response(200, json={
                "messageId": "m1", "sessionId": "s1", "sender": "agent",
                "content": "Hello", "steps": [],
            })
        )
        router.post("/api/v1/cognition/agent/federate").mock(
            return_value=httpx.Response(200, json={
                "symbol": "BTC", "marketTrend": "BEARISH", "confidence": 0.8,
                "currentExposure": 50000, "valueAtRisk5pct": 2500,
                "maxHistoricalDrawdown": -0.15, "riskVerdict": "HIGH",
                "actionType": "REDUCE", "signature": "abc", "timestamp": 1,
                "consolidatedAnalysisMarkdown": "report",
            })
        )
        router.get("/api/v1/cognition/agent/tools").mock(
            return_value=httpx.Response(200, json=[{"name": "query_kline"}])
        )
        async with CognitionClient(base_url=BASE) as cli:
            msg = await cli.agent.chat(symbol="BTC", message="hi")
            fed = await cli.agent.federate(user_id=1, symbol="BTC", query="?", position_size=1.0)
            tools = await cli.agent.list_tools()
        assert msg.content == "Hello"
        assert fed.risk_verdict == "HIGH"
        assert fed.market_trend == "BEARISH"
        assert tools == [{"name": "query_kline"}]


@pytest.mark.asyncio
async def test_caselib_round_trip():
    with respx.mock(base_url=BASE) as router:
        router.post("/api/v1/cognition/caselib/index").mock(
            return_value=httpx.Response(200, json={"case_id": "C123"})
        )
        router.post("/api/v1/cognition/caselib/recall").mock(
            return_value=httpx.Response(200, json={
                "cases": [{"caseId": "C1", "symbol": "BTC", "similarity": 0.92}],
                "count": 1,
            })
        )
        router.post("/api/v1/cognition/caselib/backfill").mock(
            return_value=httpx.Response(200, json={"updated": True})
        )
        async with CognitionClient(base_url=BASE) as cli:
            cid = await cli.caselib.index(symbol="BTC", event_type="X", feature_dict={"rsi": 70})
            cases = await cli.caselib.recall(feature_dict={"rsi": 70}, k=1)
            ok = await cli.caselib.backfill(case_id=cid, post_return_30m=0.01)
        assert cid == "C123"
        assert cases[0].case_id == "C1"
        assert cases[0].similarity == 0.92
        assert ok is True


@pytest.mark.asyncio
async def test_cep_and_ops_and_sandbox_and_review():
    with respx.mock(base_url=BASE) as router:
        router.post("/api/v1/cognition/cep/compile").mock(
            return_value=httpx.Response(200, json={"compiled_rule_json": "{\"rule\":1}"})
        )
        router.post("/api/v1/cognition/ops/diagnose").mock(
            return_value=httpx.Response(200, json={"diagnosis_markdown": "# Root cause"})
        )
        router.post("/api/v1/cognition/sandbox/replay").mock(
            return_value=httpx.Response(200, json={"baseline": {}, "counterfactual": {}, "elapsedMs": 1234})
        )
        router.post("/api/v1/cognition/review/monthly").mock(
            return_value=httpx.Response(200, json={"report_markdown": "## June"})
        )
        async with CognitionClient(base_url=BASE) as cli:
            rule = await cli.cep.compile("alert when BTC drops 5%")
            diag = await cli.ops.diagnose("{}", "[]")
            rep = await cli.sandbox.replay("BTC", "2026-05-01T10:00:00Z")
            md = await cli.review.monthly(user_id=1, year=2026, month=6,
                                          verdict_win_rate=0.7, decision_history_json="[]")
        assert "rule" in rule
        assert diag.startswith("# Root")
        assert rep["elapsedMs"] == 1234
        assert "June" in md


@pytest.mark.asyncio
async def test_5xx_raises_api_error():
    with respx.mock(base_url=BASE) as router:
        router.post("/api/v1/cognition/why/analyze").mock(
            return_value=httpx.Response(500, text="boom")
        )
        async with CognitionClient(base_url=BASE, max_retries=0) as cli:
            with pytest.raises(CognitionAPIError) as exc_info:
                await cli.why.analyze(trigger={"event_id": "x"})
            assert exc_info.value.status == 500


@pytest.mark.asyncio
async def test_health_endpoint():
    with respx.mock(base_url=BASE) as router:
        router.get("/health").mock(
            return_value=httpx.Response(200, json={"status": "ok", "version": "1.0"})
        )
        async with CognitionClient(base_url=BASE) as cli:
            h = await cli.health()
        assert h["status"] == "ok"
