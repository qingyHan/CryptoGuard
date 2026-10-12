"""显式启用的本地容器链路验收；仅清理本测试创建的会话，不修改行情样本。"""

from __future__ import annotations

import os
import uuid
from copy import deepcopy
from urllib.parse import urlparse

import httpx
import pytest

from crypto_cognition_sidecar.agent.evidence import qualification_reason
from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator
from crypto_cognition_sidecar.agent.tools.base import Observation

pytestmark = [
    pytest.mark.integration,
    pytest.mark.skipif(
        os.getenv("COGNITION_RUNTIME_SMOKE") != "true",
        reason="需要显式启用本地真实容器链路验收",
    ),
]


def test_runtime_kline_shape_and_rejected_context_are_consistent():
    """只读真实 Java 数据；坏样本仅在内存副本中构造，不改行情或会话。"""
    api_url = os.environ["COGNITION_RUNTIME_API_URL"]
    assert urlparse(api_url).hostname in {"localhost", "127.0.0.1", "::1"}
    symbol = os.environ["COGNITION_RUNTIME_SAMPLE_SYMBOL"]
    response = httpx.get(
        f"{api_url}/api/internal/kline",
        params={"symbol": symbol, "tf": "1m", "limit": 120},
        headers={"X-Internal-Token": os.environ["COGNITION_RUNTIME_JAVA_TOKEN"]},
        timeout=30,
        trust_env=False,
    )
    response.raise_for_status()
    raw = response.json()
    assert raw["count"] > 0
    qualified = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=raw), symbol
    )
    assert qualification_reason("query_kline", qualified, symbol) is None
    assert qualified["klines"] == raw["klines"]
    malformed = deepcopy(raw)
    malformed["klines"][0]["high"] = None
    rejected = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=malformed), symbol
    )
    assert rejected["reason"] == "invalid_records"
    assert "klines" not in rejected
    assert raw["klines"][0]["high"] is not None
    wrong_scope = AgentOrchestrator._observation_payload(
        Observation(tool_name="query_kline", success=True, result=raw), "OTHER-USDT"
    )
    assert wrong_scope["reason"] == "invalid_scope_or_payload"
    assert "klines" not in wrong_scope


@pytest.mark.parametrize("has_sample", [True, False])
def test_facts_chain_persists_replays_and_rejects_conflicts(has_sample):
    api_url = os.environ["COGNITION_RUNTIME_API_URL"]
    sidecar_url = os.environ["COGNITION_RUNTIME_SIDECAR_URL"]
    for url in (api_url, sidecar_url):
        assert urlparse(url).hostname in {"localhost", "127.0.0.1", "::1"}, "仅允许本地验收入口"
    sample_symbol = os.environ["COGNITION_RUNTIME_SAMPLE_SYMBOL"]
    session_id = f"runtime-facts-{uuid.uuid4().hex}"
    symbol = sample_symbol if has_sample else f"EMPTY{uuid.uuid4().hex[:12].upper()}-USDT"
    with httpx.Client(timeout=60, trust_env=False) as client:
        ready = client.get(
            f"{sidecar_url}/ready",
            headers={"X-Internal-Token": os.environ["COGNITION_RUNTIME_INTERNAL_TOKEN"]},
        )
        ready.raise_for_status()
        assert ready.json()["ready"] is True
        assert ready.json()["checks"]["llm_configured"] is False
        assert client.get(f"{sidecar_url}/ready").status_code == 401
        login = client.post(
            f"{api_url}/api/auth/login",
            json={"username": "admin", "password": os.environ["COGNITION_RUNTIME_ADMIN_PASSWORD"]},
        )
        login.raise_for_status()
        client.headers["Authorization"] = f"Bearer {login.json()['data']['accessToken']}"
        try:
            payload = {
                "sessionId": session_id,
                "requestId": f"runtime-turn-{uuid.uuid4().hex}",
                "symbol": symbol,
                "mode": "facts_only",
                "message": "仅查看项目已有 K 线事实，不生成交易建议。",
            }
            response = client.post(f"{api_url}/api/cognition/chat", json=payload)
            response.raise_for_status()
            assert response.json()["code"] == 200
            data = response.json()["data"]
            assert data["mode"] == "facts_only"
            assert data["totalTokens"] == 0
            assert data["grounded"] is has_sample
            observations = [
                step for step in data["steps"] if step.get("actionName") == "query_kline"
            ]
            assert len(observations) == 1
            observation = observations[0]["observation"]
            assert observation["provenance"] == "DERIVED"
            assert (observation["count"] > 0) is has_sample
            replay = client.post(f"{api_url}/api/cognition/chat", json=payload)
            replay.raise_for_status()
            assert replay.json()["data"] == data
            conflict = client.post(
                f"{api_url}/api/cognition/chat", json={**payload, "message": "不同的请求内容"}
            )
            assert conflict.status_code == 409
            history = client.get(f"{api_url}/api/cognition/chat/sessions/{session_id}/messages")
            history.raise_for_status()
            assert [message["role"] for message in history.json()["data"]] == ["user", "assistant"]
        finally:
            # 只删除本用例唯一命名的会话；不触碰已有用户会话或行情数据。
            cleanup = client.delete(f"{api_url}/api/cognition/chat/sessions/{session_id}")
            assert cleanup.status_code in {200, 404}
            client.post(f"{api_url}/api/auth/logout", json={}).raise_for_status()
