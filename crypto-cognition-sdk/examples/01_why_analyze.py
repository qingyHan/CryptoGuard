"""Example 1: Why-Engine 因果分析

场景：业务侧收到一条 BTC 闪崩告警，调 SDK 拿到带引用的结构化叙事。

运行:
    export COGNITION_BASE_URL=http://localhost:8090
    python examples/01_why_analyze.py
"""
import asyncio

from crypto_cognition_sdk import CognitionClient


async def main() -> None:
    async with CognitionClient() as cli:
        trigger = {
            "event_id": "evt-demo-001",
            "event_type": "PRICE_FLASH_CRASH",
            "symbol": "BTC",
            "trigger_time": "2026-05-24T10:00:00Z",
            "message": "BTC dropped 4.3% within 30 seconds",
            "payload_json": "{\"pct\":-0.043}",
        }
        ranked_nodes = [
            {
                "node_id": "kline-window-btc-01",
                "node_type": "kline-window",
                "payload": "open=68000; close=65080; ret_pct=-0.043",
                "relevance_score": 0.95,
            },
            {
                "node_id": "trade-burst-btc-02",
                "node_type": "trade-burst",
                "payload": "burst_count=3200; aggressor_side=sell",
                "relevance_score": 0.88,
            },
        ]
        result = await cli.why.analyze(trigger=trigger, ranked_nodes=ranked_nodes)
        print("=== Why-Engine output ===")
        print("summary:", result.summary)
        print("drivers:", len(result.drivers))
        for d in result.drivers:
            print(f"  - {d.claim} (confidence={d.confidence}, evidence={d.evidence_ids})")
        print(f"model={result.model} tokens_in={result.tokens_in} tokens_out={result.tokens_out} latency={result.latency_ms}ms")


if __name__ == "__main__":
    asyncio.run(main())
