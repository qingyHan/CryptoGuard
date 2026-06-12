"""Example 2: Agent 对话与工具清单

场景：对一次行情波动发起 Agent 多步推理（原生 tool-calling 单循环），
并列出服务端可用工具签名。

运行:
    export COGNITION_BASE_URL=http://localhost:8090
    python examples/02_agent_chat.py
"""
import asyncio

from crypto_cognition_sdk import CognitionClient


async def main() -> None:
    async with CognitionClient() as cli:
        # ─── A. Agent 多轮对话 ───
        msg = await cli.agent.chat(
            symbol="BTC",
            message="为什么 BTC 在过去 30 分钟下跌了 3%？",
            max_steps=6,
        )
        print(f"[Agent] {msg.content[:300]}...")
        print(f"  trace: {len(msg.steps)} steps")

        # ─── B. 列工具签名（调试） ───
        tools = await cli.agent.list_tools()
        print(f"\nAvailable tools: {len(tools)}")
        for t in tools[:5]:
            print(f"  - {t.get('name')}: {t.get('description', '')[:80]}")


if __name__ == "__main__":
    asyncio.run(main())
