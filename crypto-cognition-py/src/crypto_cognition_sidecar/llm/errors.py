"""LLM 网关的稳定错误契约。"""

from __future__ import annotations


class LlmUnavailableError(RuntimeError):
    """当前运行未配置可用模型，调用方应进入确定性能力或显式降级。"""

    code = "llm_not_configured"
