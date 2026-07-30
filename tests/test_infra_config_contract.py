"""跨产物基础设施契约。

这几条都属于"单看一个文件完全正常、跨文件才暴露"的缺口，
单元测试覆盖不到，只能靠仓库级契约测试守住。
"""
from __future__ import annotations

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

LAYERED_SCHEMA = ROOT / "docker" / "clickhouse" / "init" / "20-layered-schema.sql"
COLLECTOR_YML = ROOT / "crypto-collector" / "src" / "main" / "resources" / "application.yml"
API_YML = ROOT / "crypto-api-service" / "src" / "main" / "resources" / "application.yml"
KAFKA_TOPICS = (
    ROOT / "crypto-common" / "src" / "main" / "java" / "com" / "crypto" / "common"
    / "constants" / "KafkaTopics.java"
)
COMPOSE = ROOT / "docker-compose.yml"
FLINK_SUBMITTER = ROOT / "docker" / "flink" / "submit-jobs.sh"
PLATFORM_ENV = ROOT / ".env.example"


def _clickhouse_database_from_ddl() -> str:
    match = re.search(r"CREATE DATABASE IF NOT EXISTS\s+(\w+)", LAYERED_SCHEMA.read_text(encoding="utf-8"))
    assert match, "分层建表脚本必须声明 CREATE DATABASE"
    return match.group(1)


def _clickhouse_db_from_jdbc(yml_path: Path) -> str:
    """取 application.yml 里 ClickHouse JDBC 默认 URL 上的库名。"""
    for line in yml_path.read_text(encoding="utf-8").splitlines():
        if "jdbc:clickhouse" not in line:
            continue
        match = re.search(r"jdbc:clickhouse://[^/\s]+/(\w+)", line)
        if match:
            return match.group(1)
    raise AssertionError(f"{yml_path} 中未找到 ClickHouse JDBC URL")


def test_collector_clickhouse_default_database_matches_ddl():
    """collector 的 ClickHouse 默认库必须和建表脚本一致。

    历史缺口：collector 默认写的是 MySQL 的库名 crypto_analysis，而建表脚本用 crypto_data。
    容器里靠 CLICKHOUSE_JDBC_URL 覆盖掩盖了问题，但本地裸跑 collector 会连到一个不存在的库。
    """
    expected = _clickhouse_database_from_ddl()

    assert _clickhouse_db_from_jdbc(COLLECTOR_YML) == expected
    assert _clickhouse_db_from_jdbc(API_YML) == expected


def test_clickhouse_tables_are_defined_exactly_once():
    """同一张表不得在多个 init 脚本里各定义一份。

    重复定义靠 IF NOT EXISTS 暂时无害，但改动其中一份时另一份不会跟着变，
    新环境与既有环境会静默拿到不同的表结构。
    """
    init_dir = ROOT / "docker" / "clickhouse" / "init"
    definitions: dict[str, list[str]] = {}

    for sql_file in sorted(init_dir.glob("*.sql")):
        for table in re.findall(
            r"CREATE TABLE IF NOT EXISTS\s+([\w.]+)", sql_file.read_text(encoding="utf-8")
        ):
            definitions.setdefault(table, []).append(sql_file.name)

    duplicates = {table: files for table, files in definitions.items() if len(files) > 1}

    assert not duplicates, "以下 ClickHouse 表被重复定义：" + "; ".join(
        f"{table} -> {files}" for table, files in duplicates.items()
    )


def test_every_kafka_topic_constant_is_registered_in_contracts():
    """KafkaTopics 的每个 topic 常量都必须登记进 contracts()。

    contracts() 是 topic 生命周期的单一事实源（ReleaseGate 与契约测试都读它）；
    漏登记的 topic 不会被任何门禁覆盖。
    """
    source = KAFKA_TOPICS.read_text(encoding="utf-8")

    constants = set(re.findall(r"public static final String (CRYPTO_\w+)\s*=", source))
    assert constants, "未解析到任何 topic 常量，测试可能因文件结构变化而空转"

    contracts_start = source.index("contracts()")
    contracts_body = source[contracts_start:]
    registered = {name for name in constants if name in contracts_body}

    missing = sorted(constants - registered)
    assert not missing, "以下 topic 常量未登记进 contracts()：" + ", ".join(missing)


def test_depth_liquidity_feature_uses_one_root_switch_across_runtime_layers():
    """盘口 producer、consumer 与发布门禁必须由同一个根开关派生。"""
    env_text = PLATFORM_ENV.read_text(encoding="utf-8")
    compose_text = COMPOSE.read_text(encoding="utf-8")
    submitter_text = FLINK_SUBMITTER.read_text(encoding="utf-8")

    assert "COLLECTOR_DEPTH_ENABLED=false" in env_text
    assert "FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB: ${COLLECTOR_DEPTH_ENABLED:-false}" in compose_text
    assert "RELEASE_GATE_DEPTH_LIQUIDITY_REQUIRED: ${COLLECTOR_DEPTH_ENABLED:-false}" in compose_text
    assert "com.crypto.flink.job.DepthLiquidityJob" in submitter_text
    assert 'FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB}" == "true"' in submitter_text


def test_depth_liquidity_storage_and_topic_contract_are_replay_safe_and_wired():
    schema_text = LAYERED_SCHEMA.read_text(encoding="utf-8")
    topic_text = KAFKA_TOPICS.read_text(encoding="utf-8")

    assert "CREATE TABLE IF NOT EXISTS dws_depth_liquidity_1m" in schema_text
    assert "ReplacingMergeTree(processed_at)" in schema_text
    assert "ORDER BY (exchange, std_symbol, window_start)" in schema_text
    assert 'List.of("DepthLiquidityJob")' in topic_text


def test_funding_history_storage_is_canonical_and_replay_safe():
    schema_text = LAYERED_SCHEMA.read_text(encoding="utf-8")

    assert "CREATE TABLE IF NOT EXISTS dws_funding_rate_1h" in schema_text
    assert "ReplacingMergeTree(processed_at)" in schema_text
    assert "ORDER BY (exchange, std_symbol, bucket_time)" in schema_text


def test_funding_history_uses_one_switch_for_collection_and_release_gate():
    env_text = PLATFORM_ENV.read_text(encoding="utf-8")
    compose_text = COMPOSE.read_text(encoding="utf-8")
    api_text = API_YML.read_text(encoding="utf-8")

    assert "FUNDING_HISTORY_ENABLED=false" in env_text
    assert "FUNDING_HISTORY_ENABLED: ${FUNDING_HISTORY_ENABLED:-false}" in compose_text
    assert "funding-history-required: ${FUNDING_HISTORY_ENABLED:false}" in api_text
    assert "RELEASE_GATE_FUNDING_HISTORY_REQUIRED" not in compose_text


def test_cross_source_deviation_signal_is_wired_to_flink_and_collector():
    env_text = PLATFORM_ENV.read_text(encoding="utf-8")
    compose_text = COMPOSE.read_text(encoding="utf-8")
    submitter_text = FLINK_SUBMITTER.read_text(encoding="utf-8")

    assert "CROSS_SOURCE_SIGMA_THRESHOLD=3.0" in env_text
    assert "CROSS_SOURCE_MIN_SOURCES=3" in env_text
    assert "TRUST_DEVIATION_PENALTY_PER_SIGMA=0.25" in env_text
    assert '--redis.host "${REDIS_HOST}"' in submitter_text
    assert '--deviation.signal.ttl.seconds "${CROSS_SOURCE_DEVIATION_SIGNAL_TTL_SECONDS}"' in submitter_text
    assert compose_text.count("CROSS_SOURCE_SIGMA_THRESHOLD:") >= 2
    assert "TRUST_DEVIATION_MAX_SIGNAL_AGE_MS:" in compose_text


def test_decision_quality_statistical_assumptions_are_explicitly_configured():
    env_text = PLATFORM_ENV.read_text(encoding="utf-8")
    compose_text = COMPOSE.read_text(encoding="utf-8")

    assert "DECISION_QUALITY_MIN_HORIZON_SAMPLE_COUNT=30" in env_text
    assert "DECISION_QUALITY_ASSUMED_ROUND_TRIP_COST_BPS=10.0" in env_text
    assert "DECISION_QUALITY_MAX_MEAN_RETURN_DRIFT_BPS=20.0" in env_text
    assert "DECISION_QUALITY_MIN_HORIZON_SAMPLE_COUNT:" in compose_text
    assert "DECISION_QUALITY_ASSUMED_ROUND_TRIP_COST_BPS:" in compose_text
    assert "DECISION_QUALITY_MAX_MEAN_RETURN_DRIFT_BPS:" in compose_text
