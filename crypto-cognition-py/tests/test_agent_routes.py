from __future__ import annotations

import pytest

from crypto_cognition_sidecar.agent.contracts import AgentResponse, ChatStep
from crypto_cognition_sidecar.api.routes import agent as agent_router


class FakeStore:
    def __init__(self) -> None:
        self.messages: list[dict] = []

    async def upsert_session(self, *args, **kwargs) -> None:
        return None

    async def get_history(self, session_id: str) -> list:
        return []

    async def add_message(self, session_id: str, role: str, content: str, **kwargs) -> None:
        self.messages.append(
            {
                "session_id": session_id,
                "role": role,
                "content": content,
                "kwargs": kwargs,
            }
        )


class FakeOrchestrator:
    async def run(self, **kwargs) -> AgentResponse:
        return AgentResponse(
            sessionId=kwargs["session_id"],
            answer="基于项目证据的回答",
            steps=[
                ChatStep(
                    stepIndex=0,
                    actionName="query_kline",
                    observation={"count": 1},
                )
            ],
            correlationId="corr-1",
            grounded=True,
            evidenceCount=1,
            dataMissingReason=None,
        )


@pytest.mark.asyncio
async def test_chat_persists_agent_grounding_metadata(monkeypatch):
    store = FakeStore()
    monkeypatch.setattr(agent_router, "get_session_store", lambda: store)
    monkeypatch.setattr(agent_router, "get_agent_orchestrator", lambda: FakeOrchestrator())

    response = await agent_router.chat(
        agent_router.AgentChatRequest(
            sessionId="session-1",
            symbol="BTC-USDT",
            query="现在可以买吗",
            userId=7,
        )
    )

    assert response.grounded is True
    assistant_message = next(
        message for message in store.messages if message["role"] == "assistant"
    )
    assert assistant_message["kwargs"]["grounded"] is True
    assert assistant_message["kwargs"]["evidence_count"] == 1
    assert assistant_message["kwargs"]["data_missing_reason"] is None
