"""Example 2: Multi-Agent 联邦决策

场景：用户持有 50k USDT 网格策略，市场大跌时调三 Agent（分析/风险/操作）协同会商。

运行:
    export COGNITION_BASE_URL=http://localhost:8090
    python examples/02_agent_chat.py
"""
import asyncio

from crypto_cognition_sdk import CognitionClient


async def main() -> None:
    async with CognitionClient() as cli:
        # ─── A. 直接拉 ReAct 多轮对话 ───
        msg = await cli.agent.chat(
            symbol="BTC",
            message="为什么 BTC 在过去 30 分钟下跌了 3%？",
            max_steps=6,
        )
        print(f"[Agent ReAct] {msg.content[:300]}...")
        print(f"  trace: {len(msg.steps)} steps")

        # ─── B. 三角色联邦协同 ───
        fed = await cli.agent.federate(
            user_id=1001,
            symbol="BTC",
            query="市场大跌，网格策略是否安全？",
            position_size=50000.0,
        )
        print()
        print("=== Federated Multi-Agent Verdict ===")
        print(f"market_trend = {fed.market_trend}")
        print(f"risk_verdict = {fed.risk_verdict}")
        print(f"action_type  = {fed.action_type}")
        print(f"value_at_risk(5%) = {fed.value_at_risk_5pct:.2%}")
        print(f"--- consolidated ({len(fed.consolidated_analysis_markdown)} chars) ---")
        print(fed.consolidated_analysis_markdown[:500])

        # ─── C. 列工具签名（调试） ───
        tools = await cli.agent.list_tools()
        print(f"\nAvailable tools: {len(tools)}")
        for t in tools[:5]:
            print(f"  - {t.get('name')}: {t.get('description', '')[:80]}")


if __name__ == "__main__":
    asyncio.run(main())
