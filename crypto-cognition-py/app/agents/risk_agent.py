import time
import math
import logging
from typing import List, Optional
from app.llm_client import complete_llm
from app.schemas import CaseRecordSchema

logger = logging.getLogger("agents.risk_agent")

class RiskAgent:
    async def analyze_risk(self, user_id: int, symbol: str, position_size: float, similar_cases: Optional[List[CaseRecordSchema]]) -> dict:
        logger.info(f"RiskAgent 启动风险评估: userId={user_id}, symbol={symbol}, positionSize={position_size}")

        # Filter out cases for symbol (case-insensitive)
        filtered_cases = []
        if similar_cases:
            filtered_cases = [r for r in similar_cases if r.symbol.lower() == symbol.lower()]
            if not filtered_cases:
                filtered_cases = list(similar_cases)

        max_drawdown = 0.0
        value_at_risk_5pct = -0.05
        returns_list = []

        if filtered_cases:
            for r in filtered_cases:
                if r.max_drawdown_30m is not None:
                    max_drawdown = max(max_drawdown, r.max_drawdown_30m)
                if r.max_drawdown_2h is not None:
                    max_drawdown = max(max_drawdown, r.max_drawdown_2h)
                if r.post_return_30m is not None:
                    returns_list.append(r.post_return_30m)

            if returns_list:
                returns_list.sort()
                var_index = int(math.ceil(len(returns_list) * 0.05)) - 1
                if var_index < 0:
                    var_index = 0
                value_at_risk_5pct = returns_list[var_index]

        current_exposure = position_size * abs(value_at_risk_5pct)

        # Risk level assessment
        risk_verdict = "LOW"
        abs_var = abs(value_at_risk_5pct)
        if abs_var > 0.15 or max_drawdown > 0.25:
            risk_verdict = "CRITICAL"
        elif abs_var > 0.08 or max_drawdown > 0.15:
            risk_verdict = "HIGH"
        elif abs_var > 0.03 or max_drawdown > 0.08:
            risk_verdict = "MEDIUM"

        prompt = (
            f"请针对用户 {user_id} 在交易对 {symbol} 的持仓 (当前名义仓位价值: {position_size:.2f} USDT)，结合以下历史统计指标，"
            "从量化风控角度分析极端尾部风险并给出规避建议：\n"
            f"- 5% 极端尾部 Value-at-Risk (30m VaR): {value_at_risk_5pct * 100.0:.2f}%\n"
            f"- 历史相似案例中最大价格回撤 (Max Drawdown): {max_drawdown * 100.0:.2f}%\n"
            f"- 当前名义 VaR 损失暴露额度: {current_exposure:.2f} USDT\n"
            f"- 评定风险等级: {risk_verdict}\n"
            "请给出针对性的风险规避、对冲或减仓建议，保持专业，使用 Markdown 格式以及简体中文书写。"
        )

        correlation_id = f"risk-agent-{int(time.time() * 1000)}"

        try:
            response = await complete_llm(
                system_prompt="You are an expert Cryptocurrency Risk Controller Agent specializing in portfolio tail risk, VaR calculation, and capital preservation strategies.",
                user_message=prompt,
                max_tokens=1500,
                temperature=0.2,
                correlation_id=correlation_id
            )
            return {
                "current_exposure": current_exposure,
                "value_at_risk_5pct": value_at_risk_5pct,
                "max_historical_drawdown": max_drawdown,
                "risk_verdict": risk_verdict,
                "risk_analysis_markdown": response.content
            }
        except Exception as e:
            logger.error(f"RiskAgent 大模型推理失败，使用本地降级方案: {str(e)}")
            fallback_markdown = (
                f"### ⚠️ 风险控制诊断降级\n"
                f"无法调用大模型风控服务。当前检测到该标的历史最大波动剧烈，30m 5% 极值 VaR 为 {value_at_risk_5pct * 100.0:.2f}%，最大回撤达 {max_drawdown * 100.0:.2f}%。\n"
                f"**风控建议**：\n"
                f"- 风险评级处于 **{risk_verdict}** 状态。\n"
                f"- 建议启动主动性风控，对策略仓位设置 {max_drawdown * 100.0:.2f}% 比例的硬熔断保护阈值。"
            )
            return {
                "current_exposure": current_exposure,
                "value_at_risk_5pct": value_at_risk_5pct,
                "max_historical_drawdown": max_drawdown,
                "risk_verdict": risk_verdict,
                "risk_analysis_markdown": fallback_markdown
            }
