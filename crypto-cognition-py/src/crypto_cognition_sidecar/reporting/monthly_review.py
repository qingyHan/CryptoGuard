import logging

from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger("report.monthly_reviewer")


class MonthlyReviewer:
    async def generate_review(
        self,
        user_id: int,
        year: int,
        month: int,
        feedback_metric_status: str,
        feedback_sample_count: int,
        recommendation_acceptance_rate: float,
        decision_history_json: str,
    ) -> str:
        logger.info(f"MonthlyReviewer 启动月度认知复盘分析: userId={user_id}, date={year}-{month}")

        system_prompt = (
            "你是保守、证据优先的交易决策复盘助手。只可依据提供的决策记录描述可观察模式；"
            "不得把建议接受率称为胜率、收益率或个人表现，不得在缺少 outcome 和充分重复证据时"
            "诊断心理偏差、推断因果关系或给出确定性收益结论。"
        )

        metric_text = (
            f"{recommendation_acceptance_rate * 100.0:.2f}% (全局反馈样本 {feedback_sample_count})"
            if feedback_metric_status == "AVAILABLE" and feedback_sample_count > 0
            else f"不可用 ({feedback_metric_status}, 样本 {feedback_sample_count})"
        )
        user_message = (
            f"【用户 ID】: {user_id}\n"
            f"【时间周期】: {year} 年 {month} 月\n"
            f"【全局建议接受率】: {metric_text}\n"
            "【指标语义】: ACCEPT / 全部反馈；不是用户级胜率，也没有收益 outcome。\n"
            f"【决策快照历史数据 JSON】:\n```json\n{decision_history_json}\n```\n\n"
            "请生成一份证据可追溯的月度决策复盘（Markdown，简体中文）。"
            "报告必须包含以下核心部分：\n"
            "1. 数据完整性与样本限制\n"
            "2. 可观察的决策模式（逐条引用记录）\n"
            "3. 无法由当前数据回答的问题\n"
            "4. 下月可验证的复盘建议"
        )

        try:
            response = await complete_llm(
                system_prompt=system_prompt,
                user_message=user_message,
                max_tokens=3000,
                temperature=0.3,
                purpose=LlmPurpose.REPORT_MONTHLY,
            )
            return response.content
        except Exception as exc:
            logger.error(
                "MonthlyReviewer 诊断大模型调用失败: type=%s",
                type(exc).__name__,
            )
            return (
                f"# ⚠️ 月度认知复盘与诊断报告 (生成降级)\n\n"
                f"由于大模型复盘诊断服务繁忙，本月（{year}年{month}月）报告进行策略性本地降级处理。\n\n"
                f"### 📊 核心指标总结\n"
                f"- **用户ID**: `{user_id}`\n"
                f"- **全局建议接受率**: `{metric_text}`\n\n"
                "该指标不是个人收益或表现指标。当前降级报告不作心理诊断或因果判断；"
                "请按原始决策记录逐条复盘，并等待真实 outcome 样本后再评价质量。"
            )
