"""LLM 配置判定，保证所有入口对本地无模型模式使用同一语义。"""

from __future__ import annotations

import os
from typing import Any

_TRUE_VALUES = {"1", "true", "yes", "on"}


def llm_forced_off() -> bool:
    return os.getenv("COGNITION_LOCAL_NO_LLM", "").strip().lower() in _TRUE_VALUES


def llm_configured(settings: Any) -> bool:
    """只要主或备用 provider 的三元组完整，就认为可以尝试 LLM。"""
    if llm_forced_off():
        return False
    return any(
        provider_presence(settings.llm, slot)["configured"] for slot in ("primary", "secondary")
    )


def provider_presence(llm: Any, slot: str) -> dict[str, bool]:
    """共享三元组判定，仅暴露存在性，不输出密钥或可能含凭据的地址。"""
    present = {
        name: bool(str(getattr(llm, f"{slot}_{field}", "") or "").strip())
        for name, field in (
            ("hasEndpoint", "base_url"),
            ("hasModel", "model"),
            ("hasKey", "api_key"),
        )
    }
    return {**present, "configured": all(present.values())}


def configuration_snapshot(settings: Any) -> dict:
    """当前进程配置快照；不执行连接探测，不把配置齐全等同于模型可用。"""
    return {
        "configurationSource": "PROCESS_SETTINGS",
        "forcedOff": llm_forced_off(),
        "canAttemptLlm": llm_configured(settings),
        "connectivity": "NOT_TESTED",
        "evidenceValidation": "NOT_TESTED",
        "timeoutSeconds": settings.llm.llm_timeout_seconds,
        "maxRetries": settings.llm.llm_max_retries,
        "providers": [
            {"slot": slot, **provider_presence(settings.llm, slot)}
            for slot in ("primary", "secondary")
        ],
    }
