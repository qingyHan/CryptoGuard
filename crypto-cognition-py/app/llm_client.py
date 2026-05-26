import os
import time
import asyncio
import httpx
import logging
from typing import Optional

from app.settings import get_settings

logger = logging.getLogger("llm_client")

PRIMARY_MODEL = os.getenv("COGNITION_LLM_PRIMARY_MODEL", "")
PRIMARY_API_URL = os.getenv("COGNITION_LLM_PRIMARY_BASE_URL", "")
PRIMARY_KEY = os.getenv("COGNITION_LLM_PRIMARY_KEY", "")

SECONDARY_MODEL = os.getenv("COGNITION_LLM_SECONDARY_MODEL", "")
SECONDARY_API_URL = os.getenv("COGNITION_LLM_SECONDARY_BASE_URL", "")
SECONDARY_KEY = os.getenv("COGNITION_LLM_SECONDARY_KEY", "")

def _chat_completions_url(base_url: str) -> str:
    normalized = (base_url or "").strip().rstrip("/")
    if normalized.endswith("/chat/completions"):
        return normalized
    return f"{normalized}/chat/completions"

class LlmResponse:
    def __init__(self, content: str, model: str, tokens_in: int, tokens_out: int, latency_ms: int, fallback_used: bool = False):
        self.content = content
        self.model = model
        self.tokens_in = tokens_in
        self.tokens_out = tokens_out
        self.latency_ms = latency_ms
        self.fallback_used = fallback_used

async def call_openai_compatible_api(
    client: httpx.AsyncClient,
    model: str,
    base_url: str,
    api_key: str,
    system_prompt: Optional[str],
    user_message: str,
    max_tokens: int,
    temperature: float,
    timeout: float,
    max_retries: int,
    correlation_id: str
) -> LlmResponse:
    headers = {
        "Content-Type": "application/json",
        "Authorization": f"Bearer {api_key}",
    }

    messages = []
    if system_prompt:
        messages.append({"role": "system", "content": system_prompt})
    messages.append({"role": "user", "content": user_message})
    body = {
        "model": model,
        "max_tokens": max_tokens,
        "temperature": temperature,
        "messages": messages,
    }

    last_exception = None
    for attempt in range(max_retries + 1):
        if attempt > 0:
            backoff_seconds = 2 ** (attempt - 1)
            logger.info(f"LLM 调用重试 [{attempt}/{max_retries}]，退避等待 {backoff_seconds}s，模型: {model}，关联ID: {correlation_id}")
            await asyncio.sleep(backoff_seconds)

        try:
            start_time = time.perf_counter()
            response = await client.post(_chat_completions_url(base_url), headers=headers, json=body, timeout=timeout)
            latency_ms = int((time.perf_counter() - start_time) * 1000)

            if response.status_code == 429:
                logger.warning(f"LLM 调用被限流 (429)，模型: {model}，关联ID: {correlation_id}")
                last_exception = Exception("Rate limited by model provider")
                continue
            elif response.status_code >= 500:
                logger.warning(f"LLM 服务端错误 (5xx)，状态码: {response.status_code}，模型: {model}，关联ID: {correlation_id}")
                last_exception = Exception(f"Server error: {response.status_code}")
                continue
            elif response.status_code >= 400:
                logger.error(f"LLM 客户端错误 (4xx)，状态码: {response.status_code}，响应: {response.text}，关联ID: {correlation_id}")
                raise Exception(f"Client error {response.status_code}: {response.text}")

            res_json = response.json()
            choices = res_json.get("choices") or []
            content = choices[0].get("message", {}).get("content", "") if choices else ""
            
            usage = res_json.get("usage", {})
            tokens_in = usage.get("prompt_tokens", 0)
            tokens_out = usage.get("completion_tokens", 0)

            return LlmResponse(
                content=content,
                model=model,
                tokens_in=tokens_in,
                tokens_out=tokens_out,
                latency_ms=latency_ms
            )

        except httpx.RequestError as e:
            logger.warning(f"LLM 请求异常，模型: {model}，关联ID: {correlation_id} : {str(e)}")
            last_exception = e
        except Exception as e:
            logger.warning(f"LLM 未知调用异常，模型: {model}，关联ID: {correlation_id} : {str(e)}")
            last_exception = e

    raise last_exception or Exception("LLM call failed after all retries")

async def complete_llm(
    system_prompt: Optional[str],
    user_message: str,
    max_tokens: int = 3000,
    temperature: float = 0.2,
    correlation_id: str = "none"
    ) -> LlmResponse:
    # Set default values if keys/urls are not loaded via environment
    settings = get_settings()
    primary_model = os.getenv("COGNITION_LLM_PRIMARY_MODEL") or settings.llm.primary_model or PRIMARY_MODEL
    primary_base_url = os.getenv("COGNITION_LLM_PRIMARY_BASE_URL") or settings.llm.primary_base_url or PRIMARY_API_URL
    primary_key = os.getenv("COGNITION_LLM_PRIMARY_KEY") or settings.llm.primary_api_key or PRIMARY_KEY
    secondary_model = os.getenv("COGNITION_LLM_SECONDARY_MODEL") or settings.llm.secondary_model or SECONDARY_MODEL
    secondary_base_url = os.getenv("COGNITION_LLM_SECONDARY_BASE_URL") or settings.llm.secondary_base_url or SECONDARY_API_URL
    secondary_key = os.getenv("COGNITION_LLM_SECONDARY_KEY") or settings.llm.secondary_api_key or SECONDARY_KEY

    primary_ready = bool(primary_model and primary_base_url and primary_key)
    secondary_ready = bool(secondary_model and secondary_base_url and secondary_key)

    if not primary_ready and not secondary_ready:
        if settings.is_prod:
            raise RuntimeError("LLM base_url, model and api_key are required when ENV=prod")

        logger.warning("未检测到 API 密钥，使用本地 Mock 响应（仅用于开发测试）")
        
        # 1. CEP Compiler
        if system_prompt and ("Flink CEP" in system_prompt or "ruleName" in system_prompt):
            mock_content = '{"ruleName": "BTC价格突破6万且5分钟放量突破", "symbol": "BTCUSDT", "windowSizeMinutes": 5, "steps": [{"patternName": "prev", "conditionType": "PRICE_ABOVE", "operator": "GREATER_THAN", "value": "60000"}]}'
        # 2. CoordinatingAgent Decision Fusion
        elif system_prompt and ("CoordinatingAgent" in system_prompt or "冲突消解" in system_prompt or "联邦" in system_prompt):
            mock_content = "# 🛡️ 联邦决策协调会商报告\n\n## 1. 联邦冲突消解与决策平衡\n市场看涨但已击穿风控防线，建议网格紧急熔断离场保护本金。"
        # 3. Ops Copilot
        elif system_prompt and ("系统稳定性" in system_prompt or "运维分析" in system_prompt):
            mock_content = "# ⚙️ 系统自愈与故障诊断报告\n\n发现 CPU 使用率过高与 JVM 堆占比过大，建议重启或优化 GC 策略。"
        # 4. Monthly Review
        elif system_prompt and ("交易心理学" in system_prompt or "认知偏差" in system_prompt):
            mock_content = "# 📊 月度认知复盘与诊断报告\n\n用户表现出轻微的损失厌恶偏误，建议调低单笔暴露额度。"
        # 5. Data Quality Diagnostics
        elif system_prompt and ("data quality" in system_prompt.lower() or "diagnostic engine" in system_prompt.lower()):
            mock_content = '{"cause": "clock_skew", "confidence": 0.95, "suggestedAction": "throttle", "reason": "Aggregated metrics suggest high clock skew anomalous packets."}'
        # 6. Narrative Report Synthesis
        elif system_prompt and ("causal reports" in system_prompt.lower() or "synthesis" in system_prompt.lower()):
            mock_content = (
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
        # 7. Default Why-Engine
        else:
            mock_content = '{"summary": "Mock summary explaining the market movement [node_1].", "drivers": [{"claim": "Mock whale dump claim [node_1].", "evidence_ids": ["node_1"], "confidence": 0.9}], "counter_evidence": [], "analogies": []}'

        return LlmResponse(
            content=mock_content,
            model="mock-model",
            tokens_in=100,
            tokens_out=100,
            latency_ms=50,
            fallback_used=False
        )

    async with httpx.AsyncClient() as client:
        # Try Primary LLM if primary API key exists
        if primary_ready:
            try:
                logger.info(f"使用 Primary LLM 开始调用: model={primary_model}, base_url={primary_base_url}")
                return await call_openai_compatible_api(
                    client=client,
                    model=primary_model,
                    base_url=primary_base_url,
                    api_key=primary_key,
                    system_prompt=system_prompt,
                    user_message=user_message,
                    max_tokens=max_tokens,
                    temperature=temperature,
                    timeout=30.0,
                    max_retries=2,
                    correlation_id=correlation_id
                )
            except Exception as e:
                logger.warning(f"Primary LLM 调用失败，尝试 Secondary LLM。错误: {str(e)}，关联ID: {correlation_id}")
        
        # Try Secondary LLM if secondary API key exists
        if secondary_ready:
            try:
                logger.info(f"使用 Secondary LLM 开始调用: model={secondary_model}, base_url={secondary_base_url}")
                response = await call_openai_compatible_api(
                    client=client,
                    model=secondary_model,
                    base_url=secondary_base_url,
                    api_key=secondary_key,
                    system_prompt=system_prompt,
                    user_message=user_message,
                    max_tokens=max_tokens,
                    temperature=temperature,
                    timeout=15.0,
                    max_retries=1,
                    correlation_id=correlation_id
                )
                response.fallback_used = True
                return response
            except Exception as e:
                logger.error(f"Secondary LLM 调用也失败。错误: {str(e)}，关联ID: {correlation_id}")
                raise e
        else:
            raise Exception("Primary LLM failed and no complete Secondary LLM config is configured")
