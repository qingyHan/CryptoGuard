import logging

from app.llm.schemas import LlmPurpose
from app.llm_client import complete_llm

logger = logging.getLogger("report.monthly_reviewer")

class MonthlyReviewer:
    async def generate_review(
        self,
        user_id: int,
        year: int,
        month: int,
        verdict_win_rate: float,
        decision_history_json: str
    ) -> str:
        logger.info(f"MonthlyReviewer 启动月度认知复盘分析: userId={user_id}, date={year}-{month}")

        system_prompt = (
            "你是一个极其专业的加密货币交易心理学家、量化风控专家和用户行为学家。\n"
            "你的任务是结合用户当月的 Verdict 决策胜率以及其决策历史快照轨迹，"
            "深度评估该用户的决策偏好偏离，诊断其是否存在诸如「损失厌恶」、「过度自信」、「羊群效应」、「近期偏误」等行为金融学认知偏差，"
            "并提供针对性的量化风控调参和认知修正建议。"
        )

        user_message = (
            f"【用户 ID】: {user_id}\n"
            f"【时间周期】: {year} 年 {month} 月\n"
            f"【当月决策 Verdict 胜率】: {verdict_win_rate * 100.0:.2f}%\n"
            f"【决策快照历史数据 JSON】:\n```json\n{decision_history_json}\n```\n\n"
            "请针对以上数据，生成一份结构优美、深度剖析、极具科学洞察的「月度认知复盘与诊断报告」（使用 Markdown 格式，简体中文书写）。"
            "报告必须包含以下核心部分：\n"
            "1. 整体决策胜率与资金收益归因分析 (Monthly Overview & Attribution)\n"
            "2. 行为金融学认知偏差深度诊断 (Cognitive Biases Diagnosis - 核心重点)\n"
            "3. 典型决策失误/高光表现案例剖析 (Key Decisions Deep Dive)\n"
            "4. 下月量化模型参数设置与心智自愈建议 (Remediation & Strategy Tuning)"
        )

        try:
            response = await complete_llm(
                system_prompt=system_prompt,
                user_message=user_message,
                max_tokens=3000,
                temperature=0.3,
                purpose=LlmPurpose.REPORT_MONTHLY
            )
            return response.content
        except Exception as e:
            logger.error(f"MonthlyReviewer 诊断大模型调用失败: {str(e)}")
            return (
                f"# ⚠️ 月度认知复盘与诊断报告 (生成降级)\n\n"
                f"由于大模型复盘诊断服务繁忙，本月（{year}年{month}月）报告进行策略性本地降级处理。\n\n"
                f"### 📊 核心指标总结\n"
                f"- **用户ID**: `{user_id}`\n"
                f"- **当月胜率**: `{verdict_win_rate * 100.0:.2f}%`\n\n"
                f"**认知修正建议**：当月决策记录已全量归档。建议用户根据 `{verdict_win_rate * 100.0:.2f}%` 胜率表现，"
                f"回顾高回撤决策节点，手动检查是否存在止损不坚决或盲目追高的倾向。"
            )
