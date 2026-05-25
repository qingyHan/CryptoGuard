import time
import asyncio
import logging
from typing import Optional, List
from app.agents.analyst_agent import AnalystAgent
from app.agents.risk_agent import RiskAgent
from app.agents.operator_agent import OperatorAgent
from app.llm_client import complete_llm
from app.schemas import CaseRecordSchema

logger = logging.getLogger("agents.coordinating_agent")

class CoordinatingAgent:
    def __init__(self):
        self.analyst_agent = AnalystAgent()
        self.risk_agent = RiskAgent()
        self.operator_agent = OperatorAgent()

    async def federate(
        self,
        user_id: int,
        symbol: str,
        query: str,
        position_size: float,
        similar_cases: Optional[List[CaseRecordSchema]] = None
    ) -> dict:
        logger.info(f"CoordinatingAgent 启动多智能体联邦协同会商: userId={user_id}, symbol={symbol}, query={query}, positionSize={position_size}")

        # 1. 并发调度 Analyst 与 Risk 智能体
        try:
            analyst_task = self.analyst_agent.analyze(symbol, query)
            risk_task = self.risk_agent.analyze_risk(user_id, symbol, position_size, similar_cases)

            analyst_res, risk_res = await asyncio.gather(analyst_task, risk_task)
        except Exception as e:
            logger.error(f"联邦协同并发调度子智能体失败，进行保底降级: {str(e)}")
            analyst_res = {
                "analysis_markdown": "### ⚠️ 分析降级\n并发调度遭遇异常，无法提取实时因果图谱。",
                "market_trend": "SIDEWAYS",
                "confidence": 0.50
            }
            risk_res = {
                "current_exposure": position_size * 0.05,
                "value_at_risk_5pct": -0.05,
                "max_historical_drawdown": 0.10,
                "risk_verdict": "MEDIUM",
                "risk_analysis_markdown": "### ⚠️ 风控评估降级\n并发调度异常，使用基础安全限制指标。"
            }

        # 2. 根据风控判定，串行调度 Operator 产生操作指令与签名
        operator_res = await self.operator_agent.analyze_action(
            user_id,
            symbol,
            risk_res["risk_verdict"],
            risk_res["max_historical_drawdown"]
        )

        # 3. 协同主脑汇聚三方结果，利用 LLM 进行联邦冲突消解与决策融合
        prompt = (
            "请作为区块链量化交易平台的「联邦协同编排主脑智能体 (CoordinatingAgent)」，"
            "对以下三个专业子智能体的评估结论进行统筹归纳与冲突消解，并输出一份终极决策综合综述报告。\n\n"
            "### 1. 分析智能体结论 (AnalystAgent)\n"
            f"- 市场趋势判定: {analyst_res['market_trend']}\n"
            f"- 趋势置信度: {analyst_res['confidence'] * 100.0:.2f}%\n"
            f"- 波动与因果详情:\n{analyst_res['analysis_markdown']}\n\n"
            "### 2. 风险控制智能体结论 (RiskAgent)\n"
            f"- 风险定级: {risk_res['risk_verdict']}\n"
            f"- 5% 极值 Value-at-Risk (VaR): {risk_res['value_at_risk_5pct'] * 100.0:.2f}%\n"
            f"- 历史极端回撤: {risk_res['max_historical_drawdown'] * 100.0:.2f}%\n"
            f"- 资金风险损失暴露额度: {risk_res['current_exposure']:.2f} USDT\n"
            f"- 风控详情:\n{risk_res['risk_analysis_markdown']}\n\n"
            "### 3. 操作执行智能体结论 (OperatorAgent)\n"
            f"- 推荐网格防御指令: {operator_res['action_type']}\n"
            f"- 安全哈希授权证书: {operator_res['signature']}\n"
            f"- 操作指南与调参路径:\n{operator_res['explanation_markdown']}\n\n"
            "**撰写要求**：\n"
            "1. 全局融合：将这三份报告提炼为逻辑严密、层次清晰的 Markdown 综述。\n"
            "2. 冲突消解（关键点）：仔细评估 Analyst 给出的上涨/下跌趋势偏置，与 Risk/Operator 的防御动作之间是否存在物理冲突。例如，如果 Analyst 判别为“极度看涨”，但 Operator 触发了“网格紧急熔断”，主脑需要解释如何在这种矛盾中达成平衡（如：虽然长周期极度看涨，但近期盘口波动已击穿 5% 极值 VaR 风险防御线，从资本留存第一性原理出发，熔断离场为当前唯一理性的安全选择）。\n"
            "3. 必须包含【联邦冲突消解与决策平衡】独立小节。\n"
            "请保持极高专业水准，使用简体中文输出整份报告。"
        )

        correlation_id = f"coordinating-agent-{int(time.time() * 1000)}"

        try:
            response = await complete_llm(
                system_prompt="You are the master Coordinating Agent and conflict resolver of a cryptocurrency quant trading federation system.",
                user_message=prompt,
                max_tokens=2500,
                temperature=0.3,
                correlation_id=correlation_id
            )
            consolidated_markdown = response.content
        except Exception as e:
            logger.error(f"联邦决策报告整合失败，退回至预置模板拼接: {str(e)}")
            consolidated_markdown = (
                f"# ⚠️ 联邦决策协调会商报告 (集成降级)\n\n"
                f"由于大模型聚合服务繁忙，以下为子智能体原始会商数据拼装：\n\n"
                f"## 📈 市场趋势分析 (Analyst)\n"
                f"- 趋势判定: **{analyst_res['market_trend']}** (置信度: {analyst_res['confidence'] * 100.0:.2f}%)\n\n"
                f"## 🛡️ 尾部风险暴露诊断 (Risk)\n"
                f"- 风险评级: **{risk_res['risk_verdict']}**\n"
                f"- 5% 极值 VaR 暴露比例: {risk_res['value_at_risk_5pct'] * 100.0:.2f}%\n"
                f"- 历史最大回撤: {risk_res['max_historical_drawdown'] * 100.0:.2f}%\n\n"
                f"## ⚙️ 防御性执行建议 (Operator)\n"
                f"- 推荐动作: `{operator_res['action_type']}`\n"
                f"- **二次确认哈希**: `{operator_res['signature']}`\n\n"
                f"**[联邦冲突消解建议]**：市场趋势虽偏置为 `{analyst_res['market_trend']}`，但由于极端波动已侵蚀风控防线，建议严格按照操作智能体建议的 `{operator_res['action_type']}` 进行安全对冲，以保护本金安全。"
            )

        return {
            "symbol": symbol,
            "market_trend": analyst_res["market_trend"],
            "confidence": analyst_res["confidence"],
            "current_exposure": risk_res["current_exposure"],
            "value_at_risk_5pct": risk_res["value_at_risk_5pct"],
            "max_historical_drawdown": risk_res["max_historical_drawdown"],
            "risk_verdict": risk_res["risk_verdict"],
            "action_type": operator_res["action_type"],
            "signature": operator_res["signature"],
            "timestamp": operator_res["timestamp"],
            "consolidated_analysis_markdown": consolidated_markdown
        }
