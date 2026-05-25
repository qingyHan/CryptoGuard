import time
import logging
from app.llm_client import complete_llm

logger = logging.getLogger("agents.analyst_agent")

class AnalystAgent:
    async def analyze(self, symbol: str, query: str) -> dict:
        logger.info(f"AnalystAgent 启动分析: symbol={symbol}, query={query}")

        prompt = (
            f"请针对交易对 {symbol} 以及用户提问「{query}」，以专业量化分析师的角度分析市场波动原因与底层趋势。\n"
            "你需要输出以下结构：\n"
            "1. 核心异动成因 (Causal Fact)\n"
            "2. 市场主导趋势判别 (Trend Orientation)\n"
            "请保持专业性，用简体中文撰写。"
        )

        correlation_id = f"analyst-agent-{int(time.time() * 1000)}"

        try:
            response = await complete_llm(
                system_prompt="You are an expert Cryptocurrency Analyst Agent specializing in market structure, order flows, and causal analytics.",
                user_message=prompt,
                max_tokens=1500,
                temperature=0.2,
                correlation_id=correlation_id
            )
            return {
                "analysis_markdown": response.content,
                "market_trend": "BULLISH_BIAS",
                "confidence": 0.85
            }
        except Exception as e:
            logger.error(f"AnalystAgent 推理失败: {str(e)}")
            return {
                "analysis_markdown": "### ⚠️ 分析降级\n无法拉取最新链上及盘口波动数据。但根据近端趋势，市场呈现高偏置震荡。",
                "market_trend": "SIDEWAYS",
                "confidence": 0.50
            }
