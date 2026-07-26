import json
import logging

from app.llm.schemas import LlmPurpose
from app.llm_client import complete_llm

logger = logging.getLogger("ops.dq_diagnoser")

class DqDiagnoser:
    async def diagnose(
        self,
        symbol: str,
        source: str,
        event_time: int,
        total_count: int,
        clock_skew_count: int,
        latency_spike_count: int,
        seq_gap_count: int,
        avg_dq_score: float,
        reason_codes: list = None,
        reason_details: list = None
    ) -> dict:
        logger.info(f"DqDiagnoser 启动数据质量诊断: symbol={symbol}, source={source}")

        system_prompt = (
            "You are an expert crypto data quality diagnostic engine. Analyze the given 5-second aggregated data quality metrics for a symbol and source, and diagnose the most likely root cause.\n"
            "Return ONLY a valid JSON object matching this schema:\n"
            "{\n"
            '  "cause": "clock_skew" | "latency_spike" | "seq_gap" | "unknown",\n'
            "  \"confidence\": float (between 0.0 and 1.0),\n"
            '  "suggestedAction": "quarantine" | "throttle" | "warn" | "ignore",\n'
            '  "reason": "Brief explanation of the diagnosis"\n'
            "}"
        )

        user_message = (
            f"Metrics for symbol: {symbol}, source: {source}\n"
            f"Event time: {event_time}\n"
            f"Total items: {total_count}\n"
            f"Clock skew anomalies: {clock_skew_count}\n"
            f"Latency spike anomalies: {latency_spike_count}\n"
            f"Sequence gap anomalies: {seq_gap_count}\n"
            f"Average DQ Score: {avg_dq_score:.4f}\n"
            f"Distinct reason codes: {reason_codes if reason_codes else []}\n"
            f"Reason details: {reason_details if reason_details else []}"
        )

        try:
            response = await complete_llm(
                system_prompt=system_prompt,
                user_message=user_message,
                max_tokens=2000,
                temperature=0.1,
                purpose=LlmPurpose.OPS_DIAGNOSE
            )
            content = response.content.strip()

            # Clean markdown formatting if present
            if content.startswith("```json"):
                content = content[7:]
            elif content.startswith("```"):
                content = content[3:]
            if content.endswith("```"):
                content = content[:-3]
            content = content.strip()

            parsed = json.loads(content)
            # Align with CamelCase in suggestedAction
            suggested_action = parsed.get("suggestedAction", parsed.get("suggested_action", "ignore"))
            return {
                "cause": parsed.get("cause", "unknown"),
                "confidence": parsed.get("confidence", 0.5),
                "suggestedAction": suggested_action,
                "reason": parsed.get("reason", "LLM Diagnosis generated.")
            }
        except Exception as e:
            logger.error(f"DqDiagnoser 诊断大模型调用或解析失败: {str(e)}")
            # Fallback
            if clock_skew_count > 0 and clock_skew_count >= latency_spike_count and clock_skew_count >= seq_gap_count:
                cause = "clock_skew"
                confidence = 0.90
                suggested_action = "throttle"
                reason = "规则自愈退避防线：检测到大量时钟偏置异常 (clock_skew)。"
            elif latency_spike_count > 0 and latency_spike_count >= clock_skew_count and latency_spike_count >= seq_gap_count:
                cause = "latency_spike"
                confidence = 0.85
                suggested_action = "warn"
                reason = "规则自愈退避防线：检测到网路延迟大 (latency_spike)。"
            elif seq_gap_count > 0 and seq_gap_count >= clock_skew_count and seq_gap_count >= latency_spike_count:
                cause = "seq_gap"
                confidence = 0.80
                suggested_action = "quarantine"
                reason = "规则自愈退避防线：检测到序列递增不连续异常 (seq_gap)。"
            else:
                cause = "unknown"
                confidence = 0.50
                suggested_action = "ignore"
                reason = "规则自愈退避防线：未识别出明显的数据异常特征模式。"

            return {
                "cause": cause,
                "confidence": confidence,
                "suggestedAction": suggested_action,
                "reason": reason
            }
