"""通过 Java 公共 API 诊断五秒数据质量聚合。"""

import asyncio

from crypto_cognition_sdk import CognitionClient


async def main() -> None:
    async with CognitionClient() as client:
        result = await client.diagnostics.diagnose_data_quality(
            symbol="BTC-USDT",
            source="BINANCE",
            eventTime=1_785_340_000_000,
            totalCount=100,
            clockSkewCount=12,
            latencySpikeCount=2,
            seqGapCount=0,
            avgDqScore=0.78,
        )
        print(result.model_dump())


if __name__ == "__main__":
    asyncio.run(main())
