"""在独立 ClickHouse 测试库验证实际训练查询。"""

from __future__ import annotations

import argparse
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

from tools.model import train_signal_model as trainer


def verify_dataset(url: str, user: str | None, password: str | None) -> None:
    database = f"training_contract_{uuid4().hex}"

    def query(sql: str, target: str = database) -> list[dict]:
        return trainer.clickhouse_query_json_each_row(
            url, target, sql, user=user, password=password
        )

    query(f"CREATE DATABASE {database}", "default")
    schema = (
        Path(__file__).resolve().parents[3]
        / "docker/clickhouse/init/schema-00-layered.sql"
    ).read_text(encoding="utf-8")
    for table in ("ads_feature_snapshot_1m", "dws_kline_1m"):
        start = schema.index(f"CREATE TABLE IF NOT EXISTS {table} (")
        query(schema[start : schema.index(";", start) + 1])
        query(f"SYSTEM STOP MERGES {table}")

    base = datetime.now(UTC).replace(second=0, microsecond=0) - timedelta(days=2)

    def timestamp(seconds: int) -> str:
        return (base + timedelta(seconds=seconds)).strftime("%Y-%m-%d %H:%M:%S")

    def snapshot(
        symbol: str,
        source: int,
        available: int | None,
        revision: int,
        rsi: int,
        valid: bool = True,
    ) -> None:
        available_sql = (
            "NULL"
            if available is None
            else f"toDateTime('{timestamp(available)}', 'UTC')"
        )
        macd_sql = "0.002" if valid else "NULL"
        query(f"""
            INSERT INTO ads_feature_snapshot_1m
            (std_symbol, ts, rsi, macd_ratio, realized_volatility_20, trend,
             source_window_start, source_window_end, closed_at, available_at,
             updated_at, lookback_bars, feature_spec_digest)
            SETTINGS optimize_on_insert = 0
            SELECT '{symbol}', toDateTime('{timestamp(source)}', 'UTC'), {rsi}, {macd_sql}, 0.01, 'UP',
                   toDateTime('{timestamp(source - 119 * 60)}', 'UTC'),
                   toDateTime('{timestamp(source + 60)}', 'UTC'),
                   toDateTime('{timestamp(source + 60)}', 'UTC'), {available_sql},
                   toDateTime('{timestamp(revision)}', 'UTC'), 120, '{trainer.FEATURE_SPEC_DIGEST}'
        """)

    def bar(symbol: str, seconds: int, price: int, version: int) -> None:
        query(f"""
            INSERT INTO dws_kline_1m (std_symbol, open_time, close_time, open, close, version)
            SETTINGS optimize_on_insert = 0
            SELECT '{symbol}', toDateTime('{timestamp(seconds)}', 'UTC'),
                   toDateTime('{timestamp(seconds + 60)}', 'UTC'), {price}, {price}, {version}
        """)

    snapshot("BTC-USDT", -60, 62, 64, 30)
    snapshot("BTC-USDT", 0, 62, 64, 10)
    snapshot("BTC-USDT", 0, 62, 65, 90)
    for seconds, old_price, new_price in ((120, 200, 100), (1920, 50, 110)):
        bar("BTC-USDT", seconds, old_price, 1)
        bar("BTC-USDT", seconds, new_price, 2)
    snapshot("ETH-USDT", 0, 62, 125, 20)
    bar("ETH-USDT", 180, 200, 1)
    bar("ETH-USDT", 1980, 180, 1)
    snapshot("LATE-USDT", 0, 1861, 1862, 40)
    for seconds, price in ((0, 100), (1800, 200), (1920, 200), (3720, 180)):
        bar("LATE-USDT", seconds, price, 1)
    snapshot("INVALID-USDT", 0, 62, 64, 50)
    snapshot("INVALID-USDT", 0, 62, 65, 50, valid=False)
    snapshot("UNKNOWN-USDT", 0, None, 65, 50)
    snapshot("MISSING-USDT", 0, 62, 65, 50)
    for symbol in ("INVALID-USDT", "UNKNOWN-USDT", "MISSING-USDT"):
        bar(symbol, 120, 100, 1)
        if symbol != "MISSING-USDT":
            bar(symbol, 1920, 110, 1)

    args = argparse.Namespace(
        timeframe="1m",
        horizon_minutes=30,
        lookback_days=3,
        limit=100,
        symbols="BTC-USDT,ETH-USDT,LATE-USDT,INVALID-USDT,UNKNOWN-USDT,MISSING-USDT",
        neutral_bps=5,
        regime_vol_threshold=0.04,
        regime_trend_threshold=0.002,
        regime_aware_labels=False,
        clickhouse_url=url,
        database=database,
        clickhouse_user=user,
        clickhouse_password=password,
        clickhouse_timeout=30,
    )
    captured: list[dict] = []
    original_query = trainer.clickhouse_query_json_each_row

    def record(*args, **kwargs) -> list[dict]:
        rows = original_query(*args, **kwargs)
        captured.extend(rows)
        return rows

    with patch.object(trainer, "clickhouse_query_json_each_row", record):
        dataset = trainer.load_clickhouse_training_data(args)

    by_symbol = {row["stdSymbol"]: row for row in captured}
    assert len(captured) == 3, captured
    assert set(by_symbol) == {"BTC-USDT", "ETH-USDT", "LATE-USDT"}, captured
    assert by_symbol["BTC-USDT"]["rsi"] == 90
    assert by_symbol["BTC-USDT"]["entryPrice"] == 100
    assert by_symbol["BTC-USDT"]["exitPrice"] == 110
    assert by_symbol["BTC-USDT"]["decisionTs"] == timestamp(120)
    assert by_symbol["ETH-USDT"]["decisionTs"] == timestamp(180)
    assert by_symbol["LATE-USDT"]["decisionTs"] == timestamp(1920)
    assert by_symbol["LATE-USDT"]["entryPrice"] == 200
    assert dataset.labels.tolist() == [1, 0, 0]
    assert dataset.timestamps.tolist() == [
        timestamp(120),
        timestamp(180),
        timestamp(1920),
    ]
    assert dataset.metadata["sampleCount"] == 3
    print(
        "Training SQL passed replay, nullable revision, availability, decision identity and missing-bar checks"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", required=True)
    parser.add_argument("--user")
    parser.add_argument("--password")
    options = parser.parse_args()
    verify_dataset(options.url, options.user, options.password)
