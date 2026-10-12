"""依据受限运行证据生成运维故障诊断。"""

from __future__ import annotations

import json
import logging

from pydantic import ValidationError

from crypto_cognition_sidecar.api.contracts import OpsDiagnoseRequest, OpsDiagnoseResponse
from crypto_cognition_sidecar.diagnostics.data_quality import _strip_code_fence
from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger(__name__)


class OperationsDiagnoser:
    """仅依据调用方提供的运行证据生成结构化诊断。"""

    async def diagnose(self, request: OpsDiagnoseRequest) -> OpsDiagnoseResponse:
        if not _is_verified_runtime_evidence(request.runtime_evidence):
            logger.info("运维诊断缺少带来源的运行证据，使用确定性路径")
            return _deterministic_diagnosis(request)
        try:
            response = await complete_llm(
                system_prompt=(
                    "你是系统稳定性诊断助手。只能依据异常、JVM 指标和带来源的部署运行证据判断；"
                    "不得臆测代码提交、根因或已执行的修复。只返回 cause、confidence、"
                    "suggestedAction、remediationSteps 四个字段的 JSON。"
                ),
                user_message=(
                    f"服务={request.service_name}\n错误={request.error_message}\n"
                    f"堆栈摘要={request.stack_trace}\nCPU={request.cpu_usage:.2f}%\n"
                    f"物理内存={request.physical_memory_usage:.2f}%\n"
                    f"JVM 堆={request.jvm_heap_usage:.2f}%\n"
                    f"运行证据={json.dumps(request.runtime_evidence, ensure_ascii=False)}"
                ),
                max_tokens=2200,
                temperature=0.2,
                purpose=LlmPurpose.OPS_DIAGNOSE,
            )
            payload = json.loads(_strip_code_fence(response.content))
            return OpsDiagnoseResponse.model_validate(payload)
        except (
            LlmUnavailableError,
            json.JSONDecodeError,
            ValidationError,
            TypeError,
            ValueError,
        ) as exc:
            logger.info("运维诊断使用确定性路径: %s", type(exc).__name__)
            return _deterministic_diagnosis(request)


def _is_verified_runtime_evidence(evidence: dict) -> bool:
    if not isinstance(evidence, dict):
        return False
    source = evidence.get("source")
    provenance = evidence.get("provenance")
    observed_at = evidence.get("observedAt", evidence.get("observed_at"))
    return (
        isinstance(source, str)
        and bool(source.strip())
        and provenance == "OBSERVED"
        and isinstance(observed_at, int)
        and not isinstance(observed_at, bool)
        and observed_at > 0
    )


def _deterministic_diagnosis(request: OpsDiagnoseRequest) -> OpsDiagnoseResponse:
    """只根据数值门槛返回保守诊断，不捏造根因。"""
    if request.physical_memory_usage >= 90 or request.jvm_heap_usage >= 90:
        cause = "resource_pressure"
        action = "CAPTURE_RUNTIME_EVIDENCE"
        steps = ["保存运行时指标和线程/堆证据", "确认容器内存上限与最近重启记录"]
        confidence = 0.8
    elif request.error_message or request.stack_trace:
        cause = "runtime_error_observed"
        action = "MANUAL_CHECK"
        steps = ["核对异常时间窗口内的日志和依赖状态", "确认是否可稳定复现"]
        confidence = 0.5
    else:
        cause = "insufficient_runtime_evidence"
        action = "COLLECT_EVIDENCE"
        steps = ["补充带来源的部署运行证据", "在证据完整后重新诊断"]
        confidence = 0.0
    return OpsDiagnoseResponse(
        cause=cause,
        confidence=confidence,
        suggested_action=action,
        remediation_steps=steps,
    )
