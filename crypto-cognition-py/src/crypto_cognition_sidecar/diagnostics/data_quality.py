"""使用受控词汇执行数据质量诊断。"""

from __future__ import annotations

import json
import logging

from pydantic import ValidationError

from crypto_cognition_sidecar.api.contracts import DqDiagnoseRequest, DqDiagnoseResponse
from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger(__name__)


class DataQualityDiagnoser:
    """生成数据质量诊断；无 LLM 时使用计数驱动的确定性路径。"""

    async def diagnose(self, request: DqDiagnoseRequest) -> DqDiagnoseResponse:
        try:
            response = await complete_llm(
                system_prompt=(
                    "你是加密市场数据质量诊断引擎。只返回 JSON；cause 只能是 clock_skew、"
                    "latency_spike、seq_gap、low_dq_score、invalid_payload、unknown，"
                    "suggestedAction 只能是 quarantine、throttle、warn、ignore，"
                    "confidence 必须在 0 到 1 之间。"
                ),
                user_message=(
                    f"交易对={request.symbol}\n来源={request.source}\n事件时间={request.event_time}\n"
                    f"总数={request.total_count}\n时钟偏移={request.clock_skew_count}\n"
                    f"延迟尖峰={request.latency_spike_count}\n序列缺口={request.seq_gap_count}\n"
                    f"低质量分={request.low_dq_score_count}\n非法载荷={request.invalid_payload_count}\n"
                    f"未知原因={request.unknown_reason_count}\n平均质量分={request.avg_dq_score:.4f}\n"
                    f"原因码={request.reason_codes or []}\n原因详情={request.reason_details or []}"
                ),
                max_tokens=1200,
                temperature=0.1,
                purpose=LlmPurpose.DQ_DIAGNOSE,
            )
            payload = json.loads(_strip_code_fence(response.content))
            result = DqDiagnoseResponse.model_validate(payload)
            count_by_cause = {
                "clock_skew": request.clock_skew_count,
                "latency_spike": request.latency_spike_count,
                "seq_gap": request.seq_gap_count,
                "low_dq_score": request.low_dq_score_count,
                "invalid_payload": request.invalid_payload_count,
                "unknown": request.unknown_reason_count,
            }
            cause_count = count_by_cause[result.cause]
            # 模型不得凭空创造原因；置信度可以表达影响程度，不能替代事实计数。
            if cause_count == 0:
                raise ValueError("llm diagnosis is inconsistent with observed counts")
            return result
        except (
            LlmUnavailableError,
            json.JSONDecodeError,
            ValidationError,
            TypeError,
            ValueError,
        ) as exc:
            logger.info("数据质量诊断使用确定性路径: %s", type(exc).__name__)
            return _deterministic_diagnosis(request)


def _deterministic_diagnosis(request: DqDiagnoseRequest) -> DqDiagnoseResponse:
    """按计数优先级给出可审计事实，不把阈值包装成模型置信度。"""
    total = max(1, request.total_count)
    checks = (
        ("invalid_payload", request.invalid_payload_count, "quarantine"),
        ("seq_gap", request.seq_gap_count, "warn"),
        ("clock_skew", request.clock_skew_count, "throttle"),
        ("latency_spike", request.latency_spike_count, "throttle"),
        ("low_dq_score", request.low_dq_score_count, "warn"),
        ("unknown", request.unknown_reason_count, "ignore"),
    )
    cause, count, action = next((item for item in checks if item[1] > 0), ("unknown", 0, "ignore"))
    confidence = min(1.0, count / total) if count else 0.0
    reason = (
        f"确定性诊断：{cause} 计数={count}，总数={request.total_count}，"
        f"占比={confidence:.4f}；未使用 LLM。"
    )
    return DqDiagnoseResponse(
        cause=cause,
        confidence=confidence,
        suggested_action=action,
        reason=reason,
    )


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
