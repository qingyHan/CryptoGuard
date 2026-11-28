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
        if not _is_verified_runtime_evidence(request.runtime_evidence, request.service_name):
            logger.info("运维诊断缺少带来源的运行证据，使用确定性路径")
            return _deterministic_diagnosis(request, degraded_reason="unverified_runtime_evidence")
        try:
            response = await complete_llm(
                system_prompt=(
                    "你是系统稳定性诊断助手。只能依据异常、JVM 指标和带来源的部署运行证据判断；"
                    "不得臆测代码提交、根因或已执行的修复。只返回 cause、confidence、"
                    "suggestedAction、remediationSteps 四个字段的 JSON。"
                ),
                user_message=(
                    f"服务={request.service_name}\n错误={request.error_message}\n"
                    f"堆栈摘要={request.stack_trace}\n"
                    f"CPU={request.cpu_usage}%，物理内存={request.physical_memory_usage}%，"
                    f"JVM 堆={request.jvm_heap_usage}%（None 表示未观测，不能当作零）\n"
                    f"运行证据={json.dumps(request.runtime_evidence, ensure_ascii=False)}"
                ),
                max_tokens=2200,
                temperature=0.2,
                purpose=LlmPurpose.OPS_DIAGNOSE,
            )
            payload = json.loads(_strip_code_fence(response.content))
            result = OpsDiagnoseResponse.model_validate(payload)
            result.execution_path = "SIDECAR"
            result.degraded_reason = None
            return result
        except (
            LlmUnavailableError,
            json.JSONDecodeError,
            ValidationError,
            TypeError,
            ValueError,
        ) as exc:
            logger.info("运维诊断使用确定性路径: %s", type(exc).__name__)
            return _deterministic_diagnosis(request, degraded_reason=type(exc).__name__)


def _is_verified_runtime_evidence(evidence: dict, target_service: str) -> bool:
    if not isinstance(evidence, dict):
        return False
    source = evidence.get("source")
    provenance = evidence.get("provenance")
    observed_at = evidence.get("observedAt", evidence.get("observed_at"))
    return (
        isinstance(source, str)
        and bool(source.strip())
        and evidence.get("schemaVersion", evidence.get("schema_version"))
        == "ops-runtime-evidence-v2"
        and provenance == "OBSERVED"
        and evidence.get("serviceName", evidence.get("service_name")) == target_service
        and isinstance(observed_at, int)
        and not isinstance(observed_at, bool)
        and observed_at > 0
    )


def _deterministic_diagnosis(
    request: OpsDiagnoseRequest, degraded_reason: str = "llm_unavailable"
) -> OpsDiagnoseResponse:
    """Python 独占规则；只将同一目标服务的已观测指标用于阈值判断。"""
    verified = _is_verified_runtime_evidence(request.runtime_evidence, request.service_name)
    heap = request.jvm_heap_usage if verified else None
    cpu = request.cpu_usage if verified else None
    physical = request.physical_memory_usage if verified else None
    normalized_error = (request.error_message or "").lower()
    if "outofmemory" in normalized_error or (heap is not None and heap >= 90):
        cause = "JVM 堆内存压力达到危险区间；当前证据不足以断言具体泄漏点。"
        action = "CAPTURE_HEAP_DUMP"
        steps = [
            "先保存堆转储与 GC 日志，再决定是否重启实例。",
            "核对服务内存上限、堆参数和最近一次稳定构建。",
        ]
        confidence = 0.85
    elif "timeout" in normalized_error or (cpu is not None and cpu >= 90):
        cause = "运行指标显示依赖超时或 CPU 饱和，需要先确认瓶颈边界。"
        action = "LIMIT_TRAFFIC_AND_INSPECT"
        steps = [
            "限制新请求并核对依赖延迟、线程池和 CPU 火焰图。",
            "确认告警窗口恢复后再解除限流。",
        ]
        confidence = 0.75
    elif physical is not None and physical >= 90:
        cause = "宿主机或容器物理内存压力达到危险区间，需要先保存运行时证据。"
        action = "CAPTURE_RUNTIME_EVIDENCE"
        steps = ["保存运行时指标和线程/堆证据。", "确认容器内存上限与最近重启记录。"]
        confidence = 0.80
    elif request.error_message or request.stack_trace:
        cause = "现有运行证据不足以自动判定根因。"
        action = "MANUAL_CHECK"
        steps = [
            f"人工核对服务 {request.service_name} 的受控日志与指标。",
            "核对异常时间窗口内的依赖状态与部署实例证据。",
        ]
        confidence = 0.50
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
        execution_path="DETERMINISTIC_FALLBACK",
        degraded_reason=degraded_reason[:256],
    )
