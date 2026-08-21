"""通过 Java 公共 API 发起有状态 Agent 对话。"""

import asyncio

from crypto_cognition_sdk import CognitionClient


async def main() -> None:
    async with CognitionClient() as client:
        response = await client.chat.send(
            message="为什么 BTC 在过去 30 分钟下跌了 3%？",
            request_id="example-agent-chat-0001",
            symbol="BTC-USDT",
        )
        print(response.answer)
        print("grounded:", response.grounded, "evidence:", response.evidence_count)


if __name__ == "__main__":
    asyncio.run(main())
