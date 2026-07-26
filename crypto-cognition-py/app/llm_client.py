"""确定性认知能力（CEP / Ops / DQ / 报告）的 LLM 调用入口。

本模块**不再自建 LLM 通道**：所有真实调用都委托给 :mod:`app.llm.gateway` 的
``LlmGateway``，从而与 Why-Engine、Agent 共享同一套响应缓存、预算控制、
降级链与 ClickHouse ``cog_llm_call_log`` 审计。

历史实现直接用 httpx 打模型接口，导致 cep_compiler / ops_diagnoser / dq_diagnoser /
monthly_reviewer / report_aggregator 五个模块的调用完全不受预算约束、也不进成本审计，
Grafana 的 LLM 成本面板因此长期漏统计这部分开销。

保留的两处行为（调用方依赖）：

1. **本地无密钥时返回领域 mock**——让本地开发与离线测试不被降级占位符卡住。
2. **配置了 LLM 却全部失败时抛错**——五个调用点各自的 ``except`` 分支会产出带真实指标的
   领域降级文案；若把网关的 ``[fallback] LLM unavailable`` 当正常结果返回，
   这些分支永远不会触发，用户只会看到一句无意义的占位符。
"""
from __future__ import annotations

import logging
import os

from app.llm.gateway import get_llm_gateway
from app.llm.schemas import LlmPurpose, LlmRequest
from app.settings import get_settings

logger = logging.getLogger("llm_client")

PRIMARY_MODEL = os.getenv("COGNITION_LLM_PRIMARY_MODEL", "")
PRIMARY_API_URL = os.getenv("COGNITION_LLM_PRIMARY_BASE_URL", "")
PRIMARY_KEY = os.getenv("COGNITION_LLM_PRIMARY_KEY", "")

SECONDARY_MODEL = os.getenv("COGNITION_LLM_SECONDARY_MODEL", "")
SECONDARY_API_URL = os.getenv("COGNITION_LLM_SECONDARY_BASE_URL", "")
SECONDARY_KEY = os.getenv("COGNITION_LLM_SECONDARY_KEY", "")


class LlmResponse:
    """调用方沿用的轻量响应对象（五个模块都读 ``.content``）。"""

    def __init__(
        self,
        content: str,
        model: str,
        tokens_in: int,
        tokens_out: int,
        latency_ms: int,
        fallback_used: bool = False,
    ):
        self.content = content
        self.model = model
        self.tokens_in = tokens_in
        self.tokens_out = tokens_out
        self.latency_ms = latency_ms
        self.fallback_used = fallback_used


def _dev_mock_content(system_prompt: str | None) -> str:
    """按 system prompt 特征返回对应领域的 mock 响应（仅本地无密钥时使用）。"""
    # 1. CEP Compiler
    if system_prompt and ("Flink CEP" in system_prompt or "ruleName" in system_prompt):
        return (
            '{"ruleName": "BTC价格突破6万且5分钟放量突破", "symbol": "BTCUSDT", '
            '"windowSizeMinutes": 5, "steps": [{"patternName": "prev", '
            '"conditionType": "PRICE_ABOVE", "operator": "GREATER_THAN", "value": "60000"}]}'
        )
    # 2. Ops Copilot
    if system_prompt and ("系统稳定性" in system_prompt or "运维分析" in system_prompt):
        return "# ⚙️ 系统自愈与故障诊断报告\n\n发现 CPU 使用率过高与 JVM 堆占比过大，建议重启或优化 GC 策略。"
    # 3. Monthly Review
    if system_prompt and ("交易心理学" in system_prompt or "认知偏差" in system_prompt):
        return "# 📊 月度认知复盘与诊断报告\n\n用户表现出轻微的损失厌恶偏误，建议调低单笔暴露额度。"
    # 4. Data Quality Diagnostics
    if system_prompt and ("data quality" in system_prompt.lower() or "diagnostic engine" in system_prompt.lower()):
        return (
            '{"cause": "clock_skew", "confidence": 0.95, "suggestedAction": "throttle", '
            '"reason": "Aggregated metrics suggest high clock skew anomalous packets."}'
        )
    # 5. Narrative Report Synthesis
    if system_prompt and ("causal reports" in system_prompt.lower() or "synthesis" in system_prompt.lower()):
        return (
            "# 加密货币市场异常每日叙事性分析报告\n\n"
            "## 1. 全局宏观执行摘要 (Executive Summary)\n"
            "全球市场整体呈现由于杠杆头寸清算引发的剧烈价格波动，局部交易量呈现爆发现象。\n\n"
            "## 2. 市场主导驱动因子整合分析 (Core Market Drivers)\n"
            "- 核心因素包括巨鲸资金大单砸盘以及盘口委托买单大量撤销。\n\n"
            "## 3. 尾部风险暴露与冲突反面论证 (Risks & Counter-Evidence)\n"
            "- 随着主力撤单，短时间内空头积聚可能会导致踩踏，但底部流动性支持依然强劲。\n\n"
            "## 4. 针对当前异动的量化套利/风控策略操作建议 (Actionable Recommendations)\n"
            "- 建议调宽套利监控阈值，建议以保守运行为主。"
        )
    # 6. Default Why-Engine
    return (
        '{"summary": "Mock summary explaining the market movement [node_1].", '
        '"drivers": [{"claim": "Mock whale dump claim [node_1].", "evidence_ids": ["node_1"], '
        '"confidence": 0.9}], "counter_evidence": [], "analogies": []}'
    )


def _llm_configured(settings) -> bool:
    primary_ready = bool(
        (os.getenv("COGNITION_LLM_PRIMARY_MODEL") or settings.llm.primary_model or PRIMARY_MODEL)
        and (os.getenv("COGNITION_LLM_PRIMARY_BASE_URL") or settings.llm.primary_base_url or PRIMARY_API_URL)
        and (os.getenv("COGNITION_LLM_PRIMARY_KEY") or settings.llm.primary_api_key or PRIMARY_KEY)
    )
    secondary_ready = bool(
        (os.getenv("COGNITION_LLM_SECONDARY_MODEL") or settings.llm.secondary_model or SECONDARY_MODEL)
        and (os.getenv("COGNITION_LLM_SECONDARY_BASE_URL") or settings.llm.secondary_base_url or SECONDARY_API_URL)
        and (os.getenv("COGNITION_LLM_SECONDARY_KEY") or settings.llm.secondary_api_key or SECONDARY_KEY)
    )
    return primary_ready or secondary_ready


async def complete_llm(
    system_prompt: str | None,
    user_message: str,
    max_tokens: int = 3000,
    temperature: float = 0.2,
    correlation_id: str = "none",
    purpose: LlmPurpose = LlmPurpose.GENERIC,
) -> LlmResponse:
    """经 :class:`~app.llm.gateway.LlmGateway` 执行一次补全。

    Args:
        system_prompt: 系统提示词，可为 None。
        user_message: 用户消息。
        max_tokens: 生成上限，同时作为本次调用的预算上限。
        temperature: 采样温度。
        correlation_id: 关联 ID，用于串联审计日志。
        purpose: 调用目的，决定预算分桶与成本归集口径。

    Raises:
        RuntimeError: 生产环境缺少必需配置，或已配置 LLM 但全链路失败降级为模板。
    """
    settings = get_settings()

    if not _llm_configured(settings):
        if settings.is_prod:
            raise RuntimeError("LLM base_url, model and api_key are required when ENV=prod")

        logger.warning("未检测到 API 密钥，使用本地 Mock 响应（仅用于开发测试）")
        return LlmResponse(
            content=_dev_mock_content(system_prompt),
            model="mock-model",
            tokens_in=100,
            tokens_out=100,
            latency_ms=50,
            fallback_used=False,
        )

    request = LlmRequest(
        purpose=purpose,
        prompt=user_message,
        system_prompt=system_prompt,
        max_tokens=max_tokens,
        temperature=temperature,
        correlation_id=correlation_id,
        budget_tokens=max_tokens,
    )

    # 不传 template_fallback：网关的通用占位符对这些领域没有意义，
    # 抛错让各调用点跑自己的降级文案（含真实指标），语义更诚实。
    response = await get_llm_gateway().complete(request)

    if response.is_template:
        raise RuntimeError(
            f"LLM degraded to template for purpose={purpose}: {response.fallback_reason or 'unknown'}"
        )

    return LlmResponse(
        content=response.text,
        model=response.model,
        tokens_in=response.tokens_in,
        tokens_out=response.tokens_out,
        latency_ms=response.latency_ms,
        fallback_used=response.fallback_used,
    )
