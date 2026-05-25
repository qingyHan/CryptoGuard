"""crypto-cognition-sdk — Official Python client for the Crypto Cognition Platform.

Quick start:

    from crypto_cognition_sdk import CognitionClient

    client = CognitionClient(base_url="http://localhost:8090")

    # 1. Why-Engine 因果分析
    result = await client.why.analyze(event_id="evt-123")

    # 2. Agent 多轮对话
    answer = await client.agent.chat(symbol="BTC", message="What drove the recent drop?")

    # 3. Case Library 召回相似历史事件
    cases = await client.caselib.recall(feature_dict={"rsi": 78, "macd_hist": 0.012, ...}, k=5)

    # 4. CEP 自然语言编译
    rule_json = await client.cep.compile("alert when SOL drops 5% in 30s")

详细使用见 examples/ 目录。
"""
from crypto_cognition_sdk.client import CognitionClient
from crypto_cognition_sdk.exceptions import (
    CognitionAPIError,
    CognitionConfigError,
    CognitionRateLimitError,
    CognitionTimeoutError,
)
from crypto_cognition_sdk.models import (
    AgentMessage,
    CaseRecord,
    EvidenceNode,
    FederatedAgentResponse,
    WhyResponse,
)

__version__ = "0.1.0"

__all__ = [
    "CognitionClient",
    "CognitionAPIError",
    "CognitionConfigError",
    "CognitionRateLimitError",
    "CognitionTimeoutError",
    "WhyResponse",
    "EvidenceNode",
    "CaseRecord",
    "AgentMessage",
    "FederatedAgentResponse",
    "__version__",
]
