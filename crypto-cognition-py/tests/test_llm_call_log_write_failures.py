"""LLM 调用审计写入失败必须可见。

历史问题：写 ``cog_llm_call_log`` 失败只打 debug，默认 INFO 级别下完全看不见，
审计轨迹静默缺失。修复口径：失败记 warning，并按写入类型计数，供告警读取。
"""

from __future__ import annotations

import asyncio
import logging

from prometheus_client import REGISTRY

from crypto_cognition_sidecar.llm.call_logger import LlmCallLogger
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmResponse


class _FailingClient:
    async def insert(self, *_args, **_kwargs):
        raise ConnectionError("clickhouse down")


def _logger_with_failing_client() -> LlmCallLogger:
    call_logger = LlmCallLogger()
    call_logger._client = _FailingClient()  # noqa: SLF001 - 注入失败的客户端
    return call_logger


def _failures(kind: str) -> float:
    value = REGISTRY.get_sample_value("cognition_llm_call_log_write_failures_total", {"kind": kind})
    return value or 0.0


def test_a_failed_call_record_is_a_warning_and_is_counted(caplog):
    before = _failures("call")
    response = LlmResponse(text="ok", model="m", purpose=LlmPurpose.GENERIC, correlation_id="corr")

    with caplog.at_level(logging.INFO, logger="crypto_cognition_sidecar.llm.call_logger"):
        asyncio.run(_logger_with_failing_client().record(response))

    warnings = [r for r in caplog.records if r.levelno == logging.WARNING]
    assert len(warnings) == 1
    assert "clickhouse down" in warnings[0].getMessage()
    assert _failures("call") == before + 1


def test_a_failed_failure_record_is_a_warning_and_is_counted(caplog):
    before = _failures("failure")

    with caplog.at_level(logging.INFO, logger="crypto_cognition_sidecar.llm.call_logger"):
        asyncio.run(
            _logger_with_failing_client().record_failure(
                purpose=LlmPurpose.GENERIC,
                correlation_id="corr",
                provider="p",
                model="m",
                reason="timeout",
            )
        )

    warnings = [r for r in caplog.records if r.levelno == logging.WARNING]
    assert len(warnings) == 1
    assert _failures("failure") == before + 1
