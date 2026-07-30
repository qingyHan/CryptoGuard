"""通过 Java 公共 API 获取一条已存在告警的 Why 分析。"""

import asyncio

from crypto_cognition_sdk import CognitionClient


async def main() -> None:
    async with CognitionClient() as client:
        result = await client.why.explain_alert("alert-123")
        print(result.summary)
        for driver in result.drivers:
            print(driver.claim, driver.confidence, driver.evidence_ids)


if __name__ == "__main__":
    asyncio.run(main())
