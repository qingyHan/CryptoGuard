"""使用受控词汇执行数据质量诊断。"""

from __future__ import annotations

import json
import logging

from crypto_cognition_sidecar.api.contracts import DqDiagnoseRequest, DqDiagnoseResponse
from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger(__name__)


class DataQualityDiagnoser:
    """生成数据质量诊断，并拒绝越界的模型词汇。"""

    async def diagnose(self, request: DqDiagnoseRequest) -> DqDiagnoseResponse:
        response = await complete_llm(
            system_prompt=(
                "你是加密市场数据质量诊断引擎。只返回 JSON；cause 只能是 clock_skew、"
                "latency_spike、seq_gap、low_dq_score、invalid_payload、unknown，"
                "suggestedAction 只能是 quarantine、"
                "throttle、warn、ignore，confidence 必须在 0 到 1 之间。"
            ),
            user_message=(
                f"交易对={request.symbol}\n来源={request.source}\n事件时间={request.event_time}\n"
                f"总数={request.total_count}\n时钟偏移={request.clock_skew_count}\n"
                f"延迟尖峰={request.latency_spike_count}\n序列缺口={request.seq_gap_count}\n"
                f"低质量分={request.low_dq_score_count}\n非法载荷={request.invalid_payload_count}\n"
                f"未知原因={request.unknown_reason_count}\n"
                f"平均质量分={request.avg_dq_score:.4f}\n原因码={request.reason_codes or []}\n"
                f"原因详情={request.reason_details or []}"
            ),
            max_tokens=1200,
            temperature=0.1,
            purpose=LlmPurpose.DQ_DIAGNOSE,
        )
        payload = json.loads(_strip_code_fence(response.content))
        return DqDiagnoseResponse.model_validate(payload)


def _strip_code_fence(content: str) -> str:
    """移除模型偶尔附加的 Markdown 代码围栏。"""
    normalized = content.strip()
    if normalized.startswith("```json"):
        normalized = normalized[7:]
    elif normalized.startswith("```"):
        normalized = normalized[3:]
    if normalized.endswith("```"):
        normalized = normalized[:-3]
    return normalized.strip()
