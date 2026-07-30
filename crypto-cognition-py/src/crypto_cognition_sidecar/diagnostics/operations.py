"""依据受限运行证据生成运维故障诊断。"""

from __future__ import annotations

import json
import logging

from crypto_cognition_sidecar.api.contracts import OpsDiagnoseRequest, OpsDiagnoseResponse
from crypto_cognition_sidecar.diagnostics.data_quality import _strip_code_fence
from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger(__name__)


class OperationsDiagnoser:
    """仅依据调用方提供的运行证据生成结构化诊断。"""

    async def diagnose(self, request: OpsDiagnoseRequest) -> OpsDiagnoseResponse:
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
