import logging

from app.llm.schemas import LlmPurpose
from app.llm_client import complete_llm

logger = logging.getLogger("ops.ops_diagnoser")

class OpsDiagnoser:
    async def diagnose(self, jvm_metrics_json: str, git_log_json: str) -> str:
        logger.info("OpsDiagnoser 启动故障诊断")

        system_prompt = (
            "你是一个顶尖的系统稳定性专家与故障运维分析智能体。你的唯一任务是分析 JVM 指标和 Git 日志，"
            "诊断根本原因，给出置信度与系统自愈/处置建议。请将结果整理为一份高质量、层次分明的专业 Markdown 格式报告。"
        )

        user_message = (
            f"以下为当前微服务收集到的系统与 JVM 实时运行指标 JSON:\n"
            f"```json\n{jvm_metrics_json}\n```\n\n"
            f"以下为系统最近的 Git 提交日志:\n"
            f"```json\n{git_log_json}\n```\n\n"
            "请针对以上运行指标与变更日志，从故障归因、内存泄漏排查、CPU过高排查、垃圾回收(GC)表现及代码逻辑风险等维度，"
            "撰写一份内容详实、格式精美的系统诊断与运维处置自愈建议报告（使用 Markdown 语法，简体中文书写）。"
        )

        try:
            response = await complete_llm(
                system_prompt=system_prompt,
                user_message=user_message,
                max_tokens=2500,
                temperature=0.3,
                purpose=LlmPurpose.OPS_DIAGNOSE
            )
            return response.content
        except Exception as e:
            logger.error(f"OpsDiagnoser 诊断大模型调用失败: {str(e)}")
            return (
                f"### ⚠️ 运维诊断服务降级\n"
                f"由于大模型网关暂时繁忙，无法执行高深度系统归因。以下为系统实时指标备份：\n\n"
                f"- **系统/JVM指标**: `{jvm_metrics_json}`\n"
                f"- **最近提交日志**: `{git_log_json}`\n\n"
                f"**临时排查指令**：请运维工程师人工排查最近的系统提交或使用 `jstat -gcutil` 检查堆内存增长偏置。"
            )
