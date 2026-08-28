"""LLM 网关子包。

对外暴露：
- LlmGateway: 统一调用入口（三级降级链）
- LlmRequest / LlmResponse: 调用契约
- LlmPurpose: 调用目的枚举（用于成本/缓存分桶）
"""

from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.gateway import LlmGateway, get_llm_gateway
from crypto_cognition_sidecar.llm.schemas import (
    FallbackStrategy,
    LlmPurpose,
    LlmRequest,
    LlmResponse,
    ToolCall,
)

__all__ = [
    "LlmGateway",
    "get_llm_gateway",
    "LlmRequest",
    "LlmResponse",
    "LlmPurpose",
    "FallbackStrategy",
    "ToolCall",
    "LlmUnavailableError",
]
