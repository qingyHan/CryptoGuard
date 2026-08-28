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
    llm = settings.llm
    primary = (
        getattr(llm, "primary_base_url", ""),
        getattr(llm, "primary_model", ""),
        getattr(llm, "primary_api_key", ""),
    )
    secondary = (
        getattr(llm, "secondary_base_url", ""),
        getattr(llm, "secondary_model", ""),
        getattr(llm, "secondary_api_key", ""),
    )
    return any(
        all(str(value or "").strip() for value in provider) for provider in (primary, secondary)
    )
