"""在独立 ClickHouse 测试库验证实际训练查询。"""

from __future__ import annotations

import argparse
import hashlib
import re
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

from tools.model import train_signal_model as trainer


def verify_dataset(url: str, user: str | None, password: str | None) -> None:
    database = f"training_contract_{uuid4().hex}"
    trainer.clickhouse_query_json_each_row(
        url, "default", f"CREATE DATABASE {database}", user=user, password=password
    )
    try:
        _verify_dataset(url, user, password, database)
    finally:
        trainer.clickhouse_query_json_each_row(
            url, "default", f"DROP DATABASE {database} SYNC", user=user, password=password
        )


def _verify_dataset(url: str, user: str | None, password: str | None, database: str) -> None:

    def query(sql: str, target: str = database) -> list[dict]:
        return trainer.clickhouse_query_json_each_row(
            url, target, sql, user=user, password=password
        )

    schema = (
        Path(__file__).resolve().parents[3] / "docker/clickhouse/init/schema-00-layered.sql"
    ).read_text(encoding="utf-8")
    for table in (
        "ads_feature_snapshot_1m",
        "dws_kline_1m",
        "dws_kline_5m",
        "dws_kline_15m",
        "dws_kline_1h",
    ):
        start = schema.index(f"CREATE TABLE IF NOT EXISTS {table} (")
        query(schema[start : schema.index(";", start) + 1])
    legacy = (
        Path(__file__).resolve().parents[3]
        / "docker/clickhouse/init/schema-99-legacy-compatibility.sql"
    ).read_text(encoding="utf-8")
    definition = re.search(r"CREATE TABLE IF NOT EXISTS kline_data\s*\(.*?;", legacy, re.S)
    assert definition
    query(definition.group(0))
    migration = (
        Path(__file__).resolve().parents[3]
        / "docker/clickhouse/init/schema-v202612010001-market-data-revisions.sql"
    ).read_text(encoding="utf-8")
    # 此固定迁移的语句仅以分号分隔；去掉整行注释，不解析或执行外部 SQL。
    for statement in re.sub(r"(?m)^\s*--[^\n]*", "", migration).split(";"):
        if statement.strip():
            query(statement)
    for table in ("ads_feature_snapshot_1m", "ads_feature_publication", "dws_kline_1m"):
        query(f"SYSTEM STOP MERGES {table}")

    base = datetime.now(UTC).replace(second=0, microsecond=0) - timedelta(days=2)

    def timestamp(seconds: int) -> str:
        return (base + timedelta(seconds=seconds)).strftime("%Y-%m-%d %H:%M:%S")

    def snapshot(
        symbol: str,
        source: int,
        available: int,
        revision: int,
        rsi: int,
        published: bool = True,
        valid_spec: bool = True,
    ) -> None:
        fingerprint = hashlib.sha256(f"{symbol}/{source}/{revision}/{rsi}".encode()).hexdigest()
        fact_id = hashlib.sha256((fingerprint + "/publication").encode()).hexdigest()
        spec = trainer.FEATURE_SPEC_DIGEST if valid_spec else "incompatible-specification"
        query(f"""
            INSERT INTO ads_feature_snapshot_1m
            (std_symbol, timeframe, ts, rsi, macd, vol, macd_ratio, realized_volatility_20, trend, feature_version,
             source_window_start, source_window_end, closed_at, available_at,
             lookback_bars, feature_spec_digest, feature_set_hash, source_revisions, fact_id)
            SETTINGS optimize_on_insert = 0
            SELECT '{symbol}', '1m', toDateTime('{timestamp(source)}', 'UTC'), {rsi}, 0, 0, 0.002, 0.01, 'UP', 'technical-1m',
                   toDateTime('{timestamp(source - 119 * 60)}', 'UTC'),
                   toDateTime('{timestamp(source + 60)}', 'UTC'),
                   toDateTime('{timestamp(source + 60)}', 'UTC'), toDateTime64('{timestamp(available)}', 3, 'UTC'),
                   120, '{spec}', '{fingerprint}', arrayMap(x -> toUInt64({revision}), range(120)), '{fact_id}'
        """)
        if published:
            query(
                f"INSERT INTO ads_feature_publication (fact_id, feature_ts, acknowledged_at) "
                f"VALUES ('{fact_id}', '{timestamp(source)}', '{timestamp(available)}')"
            )

    def bar(symbol: str, seconds: int, price: int, version: int) -> None:
        query(f"""
            INSERT INTO dws_kline_1m (std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume,
                                      trades, version, source_times, source_revisions)
            SETTINGS optimize_on_insert = 0
            SELECT '{symbol}', toDateTime('{timestamp(seconds)}', 'UTC'),
                   toDateTime('{timestamp(seconds + 60)}', 'UTC'), {price}, {price}, {price}, {price}, 0, 0, 0,
                   {version}, [toUnixTimestamp64Milli(toDateTime64('{timestamp(seconds)}', 3, 'UTC'))], [{version}]
        """)

    snapshot("BTC-USDT", -60, 62, 64, 30)
    snapshot("BTC-USDT", 0, 62, 64, 10)
    snapshot("BTC-USDT", 0, 62, 65, 90)
    snapshot("BTC-USDT", 0, 125, 66, 20)
    snapshot("BTC-USDT", 0, 80, 65, 90)
    for seconds, old_price, new_price in ((120, 200, 100), (1920, 50, 110)):
        bar("BTC-USDT", seconds, old_price, 1)
        bar("BTC-USDT", seconds, new_price, 2)
    bar("BTC-USDT", 180, 200, 2)
    bar("BTC-USDT", 1980, 180, 2)
    snapshot("ETH-USDT", 0, 125, 125, 20)
    bar("ETH-USDT", 180, 200, 1)
    bar("ETH-USDT", 1980, 180, 1)
    snapshot("LATE-USDT", 0, 1861, 1862, 40)
    for seconds, price in ((0, 100), (1800, 200), (1920, 200), (3720, 180)):
        bar("LATE-USDT", seconds, price, 1)
    snapshot("INVALID-USDT", 0, 62, 65, 50, valid_spec=False)
    snapshot("UNKNOWN-USDT", 0, 62, 65, 50, published=False)
    snapshot("MISSING-USDT", 0, 62, 65, 50)
    for symbol in ("INVALID-USDT", "UNKNOWN-USDT", "MISSING-USDT"):
        bar(symbol, 120, 100, 1)
        if symbol != "MISSING-USDT":
            bar(symbol, 1920, 110, 1)

    args = argparse.Namespace(
        timeframe="1m",
        horizon_minutes=30,
        feature_processing_delay_ms=120_000,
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

    by_identity = {(row["stdSymbol"], row["decisionTs"]): row for row in captured}
    assert len(captured) == len(by_identity) == 3, captured
    earlier = by_identity[("BTC-USDT", timestamp(120))]
    later = by_identity[("BTC-USDT", timestamp(180))]
    assert earlier["rsi"] == 90 and later["rsi"] == 20, captured
    assert earlier["entryPrice"] == 100 and earlier["exitPrice"] == 110
    assert later["entryPrice"] == 200 and later["exitPrice"] == 180
    assert dataset.labels.tolist() == [1, 0, 0]
    assert dataset.timestamps.tolist() == [
        timestamp(120),
        timestamp(180),
        timestamp(180),
    ]
    assert dataset.metadata["sampleCount"] == 3
    assert dataset.metadata["featureProcessingDelayMs"] == 120_000
    args.feature_processing_delay_ms = 31 * 60_000
    captured.clear()
    with patch.object(trainer, "clickhouse_query_json_each_row", record):
        extended = trainer.load_clickhouse_training_data(args)
    assert len(captured) == 4 and extended.metadata["sampleCount"] == 4, captured
    late = next(row for row in captured if row["stdSymbol"] == "LATE-USDT")
    assert late["decisionTs"] == timestamp(1920) and late["entryPrice"] == 200
    print(
        "Training SQL passed as-of revisions, replay, publication, configurable age and winning-label checks"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", required=True)
    parser.add_argument("--user")
    parser.add_argument("--password")
    options = parser.parse_args()
    verify_dataset(options.url, options.user, options.password)
