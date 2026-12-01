from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


def test_dual_write_topology_keeps_tick_and_candle_sinks_separate():
    """只检查作业接线；提交、失败和重试行为由实际 Java writer 测试固定。"""
    kline_job = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java"
    )
    trade_sink = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/TradeClickHouseSink.java"
    )

    assert "sinkTo(new ClickHouseSink(" in kline_job
    assert "sinkTo(new DwsKlineClickHouseSink(" in kline_job
    assert "INSERT INTO trade_details" in trade_sink
    assert "INSERT INTO ods_trade_raw" in trade_sink


def test_b11_canonical_schema_tables_remain_explicit():
    schema = read("docker/clickhouse/init/schema-00-layered.sql")

    for table in (
        "ods_trade_raw",
        "dwd_trade_norm",
        "dws_kline_1m",
        "dws_kline_5m",
        "dws_kline_15m",
        "dws_kline_1h",
    ):
        assert f"CREATE TABLE IF NOT EXISTS {table}" in schema
