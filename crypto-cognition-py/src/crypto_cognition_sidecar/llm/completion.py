"""领域能力共用的 LLM 补全入口。

所有真实调用都经过 :class:`LlmGateway`。未配置模型时这里抛出稳定的
``LlmUnavailableError``，由 CEP、诊断、报告和 Why-Engine 使用各自的确定性降级，
不会伪造市场事实，也不会偷偷调用外部 provider。
"""

from __future__ import annotations

from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.gateway import get_llm_gateway
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmRequest, LlmResponse


async def complete_llm(
    system_prompt: str | None,
    user_message: str,
    max_tokens: int = 3000,
    temperature: float = 0.2,
    correlation_id: str = "none",
    purpose: LlmPurpose = LlmPurpose.GENERIC,
) -> LlmResponse:
    """经统一网关执行一次补全；无模型配置时明确报告不可用。"""
    request = LlmRequest(
        purpose=purpose,
        prompt=user_message,
        system_prompt=system_prompt,
        max_tokens=max_tokens,
        temperature=temperature,
        correlation_id=correlation_id,
        budget_tokens=max_tokens,
    )
    response = await get_llm_gateway().complete(request)
    if response.is_template:
        raise LlmUnavailableError(response.fallback_reason or "llm_provider_unavailable")
    return response
