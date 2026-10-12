"""提供 Agent 对话与会话资源。"""

from uuid import uuid4
from urllib.parse import quote

from pydantic import TypeAdapter

from crypto_cognition_sdk.contracts import AgentResponse, ChatSession, StoredChatMessage
from crypto_cognition_sdk.resources.base import ApiResource


class ChatResource(ApiResource):
    async def send(
        self,
        message: str,
        request_id: str,
        symbol: str = "BTC-USDT",
        session_id: str | None = None,
    ) -> AgentResponse:
        effective_session_id = session_id or uuid4().hex
        body = {
            "message": message,
            "symbol": symbol,
            "sessionId": effective_session_id,
            "requestId": request_id,
        }
        data = await self._data("POST", "/api/cognition/chat", json_body=body)
        return AgentResponse.model_validate(data)

    async def list_sessions(self) -> list[ChatSession]:
        data = await self._data("GET", "/api/cognition/chat/sessions", retryable=True)
        return TypeAdapter(list[ChatSession]).validate_python(data)

    async def list_messages(self, session_id: str) -> list[StoredChatMessage]:
        path = f"/api/cognition/chat/sessions/{quote(session_id, safe='')}/messages"
        data = await self._data("GET", path, retryable=True)
        return TypeAdapter(list[StoredChatMessage]).validate_python(data)

    async def delete_session(self, session_id: str) -> bool:
        path = f"/api/cognition/chat/sessions/{quote(session_id, safe='')}"
        data = await self._data("DELETE", path)
        return bool(data and data.get("deleted"))
