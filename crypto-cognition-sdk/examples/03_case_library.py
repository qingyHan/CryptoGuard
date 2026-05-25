"""Example 3: Case Library 索引 + 召回 + 回标全闭环

场景：每次告警入库 → 30 分钟后定时任务回填实际收益 → 下次相似告警召回历史样本。

运行:
    export COGNITION_BASE_URL=http://localhost:8090
    python examples/03_case_library.py
"""
import asyncio
from datetime import datetime, timezone

from crypto_cognition_sdk import CognitionClient


SAMPLE_FEATURES = {
    "rsi": 78.5,
    "macd_hist": 0.012,
    "vol_zscore": 2.3,
    "price_return": -0.018,
    "trade_intensity_1m": 145.0,
    "spread_to_max_exchange": 0.0015,
    "onchain_flow_5m_signed": 1_200_000.0,
    "regime": "volatile",
}


async def main() -> None:
    async with CognitionClient() as cli:
        # 1. 索引一个新案例
        case_id = await cli.caselib.index(
            symbol="BTC",
            event_type="RSI_OVERHEAT",
            feature_dict=SAMPLE_FEATURES,
            message="BTC 5m RSI sustained > 75 for 12m",
            trigger_time=datetime.now(timezone.utc).isoformat(),
        )
        print(f"indexed case_id = {case_id}")

        # 2. 召回 K=5 相似历史案例
        cases = await cli.caselib.recall(feature_dict=SAMPLE_FEATURES, k=5)
        print(f"\nRecalled {len(cases)} similar cases:")
        for c in cases:
            print(
                f"  • {c.case_id} sym={c.symbol} sim={c.similarity:.3f} "
                f"post30m={c.post_return_30m or 'N/A'} status={c.status}"
            )

        # 3. 模拟 30 分钟后回标实际收益（生产场景由 cron 调）
        if case_id:
            ok = await cli.caselib.backfill(
                case_id=case_id,
                post_return_30m=-0.014,
                max_drawdown_30m=-0.022,
                post_return_2h=-0.008,
                max_drawdown_2h=-0.022,
                new_status="COMPLETED",
            )
            print(f"\nbackfill updated = {ok}")


if __name__ == "__main__":
    asyncio.run(main())
