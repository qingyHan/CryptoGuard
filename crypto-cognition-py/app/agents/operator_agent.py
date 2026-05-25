import time
import hashlib
import logging
from app.llm_client import complete_llm

logger = logging.getLogger("agents.operator_agent")

class OperatorAgent:
    def __init__(self):
        self.salt = "CRYPTO_COGNITION_SECURE_SALT_2026"

    async def analyze_action(self, user_id: int, symbol: str, risk_verdict: str, max_historical_drawdown: float) -> dict:
        logger.info(f"OperatorAgent 开始推演安全执行决策: userId={user_id}, symbol={symbol}, riskVerdict={risk_verdict}")

        timestamp = int(time.time() * 1000)

        # 1. 基于确定性风控规则库确定基础操作建议
        if risk_verdict.upper() == "CRITICAL":
            action_type = "GRID_MELTDOWN"
            action_name = "网格紧急熔断 (强制离场)"
        elif risk_verdict.upper() == "HIGH":
            action_type = "MITIGATE_EXPOSURE"
            action_name = "主动减轻风险敞口 (平仓50%)"
        elif risk_verdict.upper() == "MEDIUM":
            action_type = "WIDEN_GRID_INTERVAL"
            action_name = "策略防抖调宽 (网格区间扩大 1.5 倍)"
        else:
            action_type = "NO_ACTION"
            action_name = "暂无防御性动作建议 (继续观察)"

        # 2. 生成抗伪造安全签名哈希: SHA-256(actionType + userId + timestamp + SALT)
        signature = self._compute_signature(action_type, user_id, timestamp)

        # 3. 询问大模型生成关于该策略调整动作的详细说明
        prompt = (
            f"针对用户 {user_id} 在交易对 {symbol} 的量化交易状态，当前风控智能体定级为「{risk_verdict}」，最大历史价格回撤为 {max_historical_drawdown * 100.0:.2f}%%。\n"
            f"操作智能体已触发规则，建议执行动作: 「{action_name}」 (代码: {action_type})。\n"
            f"请为用户撰写一份专业的 Markdown 格式操作指南，详细解释：\n"
            f"1. 为何必须执行该防御动作（结合风险定级与最大回撤）\n"
            f"2. 具体的操作调参建议及执行步骤\n"
            f"请提醒用户该动作需要二次手动安全码验证（签名校验码: {signature}）。保持专业性，使用简体中文撰写。"
        )

        correlation_id = f"operator-agent-{timestamp}"

        try:
            response = await complete_llm(
                system_prompt="You are an expert Cryptocurrency Trade Executor Agent specializing in grid strategy adjustment, safe execution, and signature validation.",
                user_message=prompt,
                max_tokens=1500,
                temperature=0.3,
                correlation_id=correlation_id
            )
            return {
                "action_type": action_type,
                "signature": signature,
                "timestamp": timestamp,
                "explanation_markdown": response.content
            }
        except Exception as e:
            logger.error(f"OperatorAgent 推理失败，降级为本地操作模板: {str(e)}")
            fallback_explanation = (
                f"### 🛡️ 操作动作建议二次确认\n"
                f"**建议动作**：`{action_name}`\n\n"
                f"**决策缘由**：\n"
                f"- 当前系统风险评级为 `{risk_verdict}`，历史极端回撤达到 {max_historical_drawdown * 100.0:.2f}%。\n"
                f"- 触发风控主动防御线。建议调宽网格安全边际，以避免遭遇高频行情插针导致仓位爆破。\n\n"
                f"**安全签名校验信息**：\n"
                f"- **签名哈希 (SHA-256)**: `{signature}`\n"
                f"- **操作时间戳**: `{timestamp}`\n"
                f"*请点击下方「确认执行」按钮，系统将校验安全哈希并向网格引擎派发指令。*"
            )
            return {
                "action_type": action_type,
                "signature": signature,
                "timestamp": timestamp,
                "explanation_markdown": fallback_explanation
            }

    def _compute_signature(self, action_type: str, user_id: int, timestamp: int) -> str:
        message = f"{action_type}{user_id}{timestamp}{self.salt}"
        return hashlib.sha256(message.encode("utf-8")).hexdigest()
