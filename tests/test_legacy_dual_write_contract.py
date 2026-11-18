from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


def test_b11_inventory_documents_every_direct_production_legacy_reference():
    design = read("docs/plans/b11-legacy-dual-write-migration-design.md")
    expected_paths = (
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/ClickHouseSink.java",
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/TradeClickHouseSink.java",
        "crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java",
        "docker/clickhouse/init/init.sql",
        "crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseKlineRepository.java",
        "crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseRepository.java",
        "crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseMetadataRepository.java",
        "crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java",
        "crypto-api-service/src/main/java/com/crypto/api/service/support/BacktestDataService.java",
        "crypto-api-service/src/main/java/com/crypto/api/tools/ReplayValidationTool.java",
        "crypto-flink-jobs/src/main/java/com/crypto/flink/job/HistoryBackfillJob.java",
        "crypto-api-service/src/main/java/com/crypto/api/repository/StorageStatsRepository.java",
        "crypto-api-service/src/main/java/com/crypto/api/service/DataFlowMonitorService.java",
        "crypto-api-service/src/main/java/com/crypto/api/service/LatencyMonitorService.java",
        "crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java",
        "crypto-api-service/src/main/java/com/crypto/api/service/RuntimeLineageService.java",
        "crypto-api-service/src/main/java/com/crypto/api/service/StorageGovernanceService.java",
    )

    missing = [path for path in expected_paths if path not in design]
    assert not missing, (
        "legacy inventory omits direct production legacy references: "
        + ", ".join(missing)
    )


def test_b11_preserves_dual_writers_and_distinguishes_tick_from_bars():
    kline_job = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java"
    )
    trade_sink = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/TradeClickHouseSink.java"
    )
    abstract_sink = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/AbstractClickHouseSinkWriter.java"
    )
    design = read("docs/plans/b11-legacy-dual-write-migration-design.md")

    assert "sinkTo(new ClickHouseSink(" in kline_job
    assert "sinkTo(new DwsKlineClickHouseSink(" in kline_job
    assert "INSERT INTO trade_details" in trade_sink
    assert "INSERT INTO ods_trade_raw" in trade_sink
    assert "writeSecondaryProjection(List<TradeEvent> committedRows)" in trade_sink
    assert (
        "Legacy trade_details projection skipped after canonical commit" in trade_sink
    )
    assert "legacyStatement.executeBatch()" in trade_sink
    assert "writeSecondaryProjection(List.copyOf(buffer));" in abstract_sink
    assert "Secondary projection failed" not in abstract_sink
    assert "绝不可用 `dws_kline_*` 代替逐笔成交" in design
    assert "`dwd_trade_norm`" in design


def test_b11_canonical_schema_and_characterization_rules_remain_explicit():
    schema = read("docker/clickhouse/init/schema-00-layered.sql")
    design = read("docs/plans/b11-legacy-dual-write-migration-design.md")

    for table in (
        "ods_trade_raw",
        "dwd_trade_norm",
        "dws_kline_1m",
        "dws_kline_5m",
        "dws_kline_15m",
        "dws_kline_1h",
    ):
        assert f"CREATE TABLE IF NOT EXISTS {table}" in schema
    for rule in (
        "`open_time >= start` 与 `open_time <= end`",
        "`close_time, open, high, low, close, volume, quote_volume, trades`",
        "`argMax(..., insert_time/updated_at)`",
        "ODS raw 的重复是审计事实",
        "同秒多笔交易",
        "不得宣称逐 tick 回放一致",
    ):
        assert rule in design


def test_b11_design_forbids_destructive_changes_and_requires_runtime_evidence():
    design = read("docs/plans/b11-legacy-dual-write-migration-design.md")

    for constraint in (
        "实际 reader 切换",
        "停止双写、删除/归档 legacy 数据、变更 legacy TTL",
        "`RUNTIME_PENDING`",
        "至少 30 天真实窗口",
        "单独批准",
        "`HistoryBackfillJob` 不得在任何迁移阶段回写 `kline_data`",
    ):
        assert constraint in design
