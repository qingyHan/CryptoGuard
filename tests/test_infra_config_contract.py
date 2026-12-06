"""跨产物基础设施契约。

这几条都属于"单看一个文件完全正常、跨文件才暴露"的缺口，
单元测试覆盖不到，只能靠仓库级契约测试守住。
"""

from __future__ import annotations

import hashlib
import http.client
import json
import re
import shutil
import subprocess
from pathlib import Path, PurePosixPath
from unittest.mock import Mock
from urllib.parse import parse_qs, urlsplit
from xml.etree import ElementTree

import yaml
import pytest

ROOT = Path(__file__).resolve().parents[1]


def test_local_acceptance_invokes_registered_frontend_scripts():
    gate = (ROOT / "deploy/scripts/Run-LocalAcceptanceGate.ps1").read_text(encoding="utf-8")
    manifest = ROOT / "crypto-frontend/package.json"
    scripts = json.loads(manifest.read_text(encoding="utf-8"))["scripts"]
    dispatch = r'-Executable \$npmExecutable\s+`\s+-Arguments @\("run", "([^"]+)"\)'
    commands = set(re.findall(dispatch, gate))
    unregistered = commands - scripts.keys()

    assert commands
    assert not unregistered, f"Unregistered npm scripts: {sorted(unregistered)}"


def test_prometheus_discovers_optional_worker_without_static_down_target():
    compose = yaml.safe_load((ROOT / "docker-compose.yml").read_text(encoding="utf-8"))
    config = yaml.safe_load(
        (ROOT / "docker/prometheus/prometheus.yml").read_text(encoding="utf-8")
    )
    worker = next(
        job
        for job in config["scrape_configs"]
        if job["job_name"] == "flink-taskmanager"
    )
    assert compose["services"]["flink-taskmanager-2"]["profiles"] == ["scale"]
    assert worker["static_configs"] == [{"targets": ["flink-taskmanager:9249"]}]
    assert worker["dns_sd_configs"] == [
        {
            "names": ["flink-taskmanager-2"],
            "type": "A",
            "port": 9249,
            "refresh_interval": "30s",
        }
    ]


LAYERED_SCHEMA = ROOT / "docker" / "clickhouse" / "init" / "schema-00-layered.sql"
K8S_BASE = ROOT / "deploy" / "k8s" / "base"
COLLECTOR_YML = (
    ROOT / "crypto-collector" / "src" / "main" / "resources" / "application.yml"
)
API_YML = ROOT / "crypto-api-service" / "src" / "main" / "resources" / "application.yml"
KAFKA_TOPICS = (
    ROOT
    / "crypto-common"
    / "src"
    / "main"
    / "java"
    / "com"
    / "crypto"
    / "common"
    / "constants"
    / "KafkaTopics.java"
)
COMPOSE = ROOT / "docker-compose.yml"
FLINK_SUBMITTER = ROOT / "docker" / "flink" / "submit-jobs.sh"
FLINK_CONFIG = ROOT / "docker" / "flink" / "config.yaml"
PLATFORM_ENV = ROOT / ".env.example"
STAGE_OVERLAY = ROOT / "deploy" / "k8s" / "overlays" / "stage"
PRODUCTION_SECRET_MATERIALIZER = (
    ROOT / "deploy" / "scripts" / "Set-K8sProductionSecrets.ps1"
)
LOCAL_API_SCRIPT = ROOT / "deploy" / "scripts" / "Start-LocalApiConstrained.ps1"


WORKLOAD_SECRET_ALLOWLISTS = {
    "api-deployment.yaml": {
        "MYSQL_PASSWORD": ("MYSQL_PASSWORD", False),
        "CLICKHOUSE_PASSWORD": ("CLICKHOUSE_PASSWORD", False),
        "REDIS_PASSWORD": ("REDIS_PASSWORD", False),
        "COGNITION_CASELIB_DATASOURCE_PASSWORD": ("POSTGRES_PASSWORD", False),
        "JWT_SECRET": ("JWT_SECRET", False),
        "JWT_SECRET_ROTATION": ("JWT_SECRET_ROTATION", True),
        "COGNITION_PY_INTERNAL_TOKEN": ("COGNITION_PY_INTERNAL_TOKEN", False),
        "COGNITION_PRINCIPAL_SIGNING_SECRET": (
            "COGNITION_PRINCIPAL_SIGNING_SECRET",
            False,
        ),
        "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION": (
            "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION",
            True,
        ),
        "JAVA_API_INTERNAL_TOKEN": ("JAVA_API_INTERNAL_TOKEN", False),
        "JAVA_API_INTERNAL_TOKEN_ROTATION": ("JAVA_API_INTERNAL_TOKEN_ROTATION", True),
        "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD": (
            "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD",
            False,
        ),
        "ALERT_WEBHOOK_URL": ("ALERT_WEBHOOK_URL", True),
        "ALERT_WEBHOOK_SECRET": ("ALERT_WEBHOOK_SECRET", True),
        "ALERT_EMAIL_PROVIDER_URL": ("ALERT_EMAIL_PROVIDER_URL", True),
        "ALERT_EMAIL_PROVIDER_SECRET": ("ALERT_EMAIL_PROVIDER_SECRET", True),
        "ALERT_TELEGRAM_BOT_TOKEN": ("ALERT_TELEGRAM_BOT_TOKEN", True),
        "ALERT_TELEGRAM_CHAT_ID": ("ALERT_TELEGRAM_CHAT_ID", True),
    },
    "cognition-py-deployment.yaml": {
        "PG_PASSWORD": ("POSTGRES_PASSWORD", False),
        "REDIS_PASSWORD": ("REDIS_PASSWORD", False),
        "CLICKHOUSE_PASSWORD": ("CLICKHOUSE_PASSWORD", False),
        "COGNITION_LLM_PRIMARY_BASE_URL": ("COGNITION_LLM_PRIMARY_BASE_URL", False),
        "COGNITION_LLM_PRIMARY_MODEL": ("COGNITION_LLM_PRIMARY_MODEL", False),
        "COGNITION_LLM_PRIMARY_KEY": ("COGNITION_LLM_PRIMARY_KEY", False),
        "COGNITION_LLM_SECONDARY_BASE_URL": ("COGNITION_LLM_SECONDARY_BASE_URL", True),
        "COGNITION_LLM_SECONDARY_MODEL": ("COGNITION_LLM_SECONDARY_MODEL", True),
        "COGNITION_LLM_SECONDARY_KEY": ("COGNITION_LLM_SECONDARY_KEY", True),
        "JAVA_API_INTERNAL_TOKEN": ("JAVA_API_INTERNAL_TOKEN", False),
        "COGNITION_PY_INTERNAL_TOKEN": ("COGNITION_PY_INTERNAL_TOKEN", False),
        "COGNITION_PY_INTERNAL_TOKEN_ROTATION": (
            "COGNITION_PY_INTERNAL_TOKEN_ROTATION",
            True,
        ),
        "COGNITION_PRINCIPAL_SIGNING_SECRET": (
            "COGNITION_PRINCIPAL_SIGNING_SECRET",
            False,
        ),
        "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION": (
            "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION",
            True,
        ),
    },
    "collector-deployment.yaml": {
        "CLICKHOUSE_PASSWORD": ("CLICKHOUSE_PASSWORD", False),
        "REDIS_PASSWORD": ("REDIS_PASSWORD", False),
        "SYMBOL_MAPPING_AUTH_TOKEN": ("JAVA_API_INTERNAL_TOKEN", False),
    },
}


def test_token_rotation_reads_only_directional_token_inputs():
    """令牌轮换不得把数据库、LLM、通知或迁移凭据读入 PowerShell 内存。"""
    source = PRODUCTION_SECRET_MATERIALIZER.read_text(encoding="utf-8")
    marker = (
        "# 轮换只读取鉴权与主体签名凭据，避免把数据库、LLM 与通知凭据带入当前进程。"
    )
    assert source.count(marker) == 1, "token-only 输入分支必须保持唯一且可审计"
    token_branch = source.split(marker, 1)[1].split("} elseif ($clearOnly) {", 1)[0]
    resolved_names = set(
        re.findall(r'Resolve-EnvironmentValue -Name "([A-Z0-9_]+)"', token_branch)
    )

    assert resolved_names == {
        "JWT_SECRET",
        "JWT_SECRET_ROTATION",
        "COGNITION_PY_INTERNAL_TOKEN",
        "COGNITION_PY_INTERNAL_TOKEN_ROTATION",
        "COGNITION_PRINCIPAL_SIGNING_SECRET",
        "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION",
        "JAVA_API_INTERNAL_TOKEN",
        "JAVA_API_INTERNAL_TOKEN_ROTATION",
    }


def test_token_retirement_window_matches_deployed_refresh_lifetime():
    """生产 refresh token 寿命与 overlap 最短保留窗口必须是同一固定不变量。"""
    configmap = yaml.safe_load(
        (K8S_BASE / "configmap.yaml").read_text(encoding="utf-8")
    )
    source = PRODUCTION_SECRET_MATERIALIZER.read_text(encoding="utf-8")
    match = re.search(r"\$JwtRefreshLifetimeMs\s*=\s*(\d+)L", source)

    assert match, "Secret materializer 必须声明可审计的 JWT refresh 等待窗口"
    assert int(configmap["data"]["JWT_REFRESH_EXPIRATION"]) == int(match.group(1))
    assert "Assert-LiveConfigMatches `" in source
    assert '-Name "JWT_REFRESH_EXPIRATION" `' in source
    assert "-RequirePresent $true" in source


def test_production_token_weak_pattern_policy_is_aligned_across_runtimes():
    java_policy = (
        ROOT
        / "crypto-api-service/src/main/java/com/crypto/api/security/ProductionTokenPolicy.java"
    ).read_text(encoding="utf-8")
    python_policy = (
        ROOT / "crypto-cognition-py/src/crypto_cognition_sidecar/config.py"
    ).read_text(encoding="utf-8")
    powershell_policy = PRODUCTION_SECRET_MATERIALIZER.read_text(encoding="utf-8")
    required_patterns = {
        "admin123456",
        "changeme",
        "replace_with",
        "local-dev",
        "local_dev",
        "local-placeholder",
        "default",
        "test-secret",
        "test_secret",
        "test-token",
        "test_token",
        "example",
    }

    for pattern in required_patterns:
        assert f'"{pattern}"' in java_policy
        assert f'"{pattern}"' in python_policy
        assert pattern in powershell_policy


def _deployment_container(path: Path) -> dict:
    deployment = yaml.safe_load(path.read_text(encoding="utf-8"))
    containers = deployment["spec"]["template"]["spec"]["containers"]
    assert len(containers) == 1, f"{path.name} 的契约需要显式处理每个容器"
    return containers[0]


def test_kubernetes_workloads_use_exact_secret_key_allowlists():
    """工作负载只能读取其职责需要的 Secret 键，禁止整包注入。"""
    for filename, expected in WORKLOAD_SECRET_ALLOWLISTS.items():
        container = _deployment_container(K8S_BASE / filename)
        env_from = container.get("envFrom", [])
        assert all("secretRef" not in item for item in env_from), (
            f"{filename} 禁止通过 envFrom.secretRef 获取整个 Secret"
        )

        env = container.get("env", [])
        names = [item["name"] for item in env]
        assert len(names) == len(set(names)), f"{filename} 存在重复环境变量"

        actual = {}
        for item in env:
            secret_ref = item.get("valueFrom", {}).get("secretKeyRef")
            if secret_ref is None:
                continue
            assert secret_ref["name"] == "crypto-secrets"
            actual[item["name"]] = (
                secret_ref["key"],
                secret_ref.get("optional", False),
            )

        assert actual == expected, f"{filename} 的 Secret 暴露白名单发生漂移"


def _clickhouse_db_from_jdbc(yml_path: Path) -> str:
    """取 application.yml 里 ClickHouse JDBC 默认 URL 上的库名。"""
    for line in yml_path.read_text(encoding="utf-8").splitlines():
        if "jdbc:clickhouse" not in line:
            continue
        match = re.search(r"jdbc:clickhouse://[^/\s]+/(\w+)", line)
        if match:
            return match.group(1)
    raise AssertionError(f"{yml_path} 中未找到 ClickHouse JDBC URL")


def test_local_clickhouse_jdbc_defaults_match_the_deployment_default():
    services = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    database_config = services["clickhouse-migrator"]["environment"]["CLICKHOUSE_DB"]
    match = re.fullmatch(r"\$\{CLICKHOUSE_DB:-(\w+)\}", database_config)
    assert match
    expected = match.group(1)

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
            r"CREATE TABLE IF NOT EXISTS\s+([\w.]+)",
            sql_file.read_text(encoding="utf-8"),
        ):
            definitions.setdefault(table, []).append(sql_file.name)

    duplicates = {
        table: files for table, files in definitions.items() if len(files) > 1
    }

    assert not duplicates, "以下 ClickHouse 表被重复定义：" + "; ".join(
        f"{table} -> {files}" for table, files in duplicates.items()
    )


def test_clickhouse_datetime_epoch_millis_conversion_is_24_11_compatible():
    """DateTime 字段不得使用只接受 DateTime64 的毫秒转换函数。"""
    schema_text = LAYERED_SCHEMA.read_text(encoding="utf-8")

    assert "toUnixTimestamp64Milli(evaluated_at)" not in schema_text
    assert "toInt64(toUnixTimestamp(evaluated_at) * 1000)" in schema_text


def test_local_flink_runtime_is_safe_for_a_low_memory_java21_host():
    """默认只启动一个 worker，并保留挂载配置丢失时必需的 Java 21 opens。"""
    compose = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    config = yaml.safe_load(FLINK_CONFIG.read_text(encoding="utf-8"))

    assert compose["flink-taskmanager-2"]["profiles"] == ["scale"]
    assert "flink-taskmanager-2" not in compose["flink-job-submitter"]["depends_on"]
    assert (
        compose["flink-jobmanager"]["deploy"]["resources"]["limits"]["memory"] == "896M"
    )
    assert (
        compose["flink-taskmanager"]["deploy"]["resources"]["limits"]["memory"]
        == "1280M"
    )
    assert config["jobmanager"]["memory"]["process"]["size"] == "768m"
    assert config["taskmanager"]["memory"]["process"]["size"] == "1152m"
    assert config["taskmanager"]["numberOfTaskSlots"] == 8
    java_opts = config["env"]["java"]["opts"]["all"]
    assert "--add-opens=java.base/java.lang=ALL-UNNAMED" in java_opts
    assert "--add-opens=java.base/java.util=ALL-UNNAMED" in java_opts


def test_flink_container_dependencies_match_the_maven_reactor():
    pom = ElementTree.parse(ROOT / "pom.xml")
    version = pom.findtext("{*}properties/{*}flink.version")
    log4j_version = pom.findtext("{*}properties/{*}log4j2.version")
    assert version and log4j_version

    dockerfile = (ROOT / "docker/flink/Dockerfile").read_text(encoding="utf-8")
    base_stage = re.search(
        rf"^FROM flink:{re.escape(version)}-scala_2[.]12-java21@sha256:[a-f0-9]{{64}}"
        r" AS (?P<stage>[a-z][a-z0-9-]*)$",
        dockerfile,
        re.MULTILINE,
    )
    assert base_stage
    assert f"COPY --from={base_stage['stage']} / /" in dockerfile
    verified_archives = re.findall(
        r"^ADD --checksum=sha256:[a-f0-9]{64} --chmod=0644 "
        r"https://repo[.]maven[.]apache[.]org/maven2/org/apache/logging/log4j/"
        r"(log4j-[a-z0-9.-]+)/([0-9.]+)/\1-\2[.]jar /log4j/\1-\2[.]jar$",
        dockerfile,
        re.MULTILINE,
    )
    assert sorted(verified_archives) == [
        (component, log4j_version)
        for component in ("log4j-1.2-api", "log4j-api", "log4j-core", "log4j-slf4j-impl")
    ]
    services = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    java_version = re.search(
        r"^ENV JAVA_VERSION=jdk-(21[.][0-9.]+)[+]([0-9]+)$", dockerfile, re.MULTILINE
    )
    assert java_version
    java_tag = "_".join(java_version.groups())
    expected_image = f"crypto-flink-runtime:{version}-java{java_tag}-log4j{log4j_version}"
    assert all(
        services[name]["image"] == expected_image
        for name in (
            "flink-volume-init", "flink-jobmanager", "flink-taskmanager",
            "flink-taskmanager-2", "flink-job-submitter",
        )
    )


def test_default_core_flink_parallelism_fits_the_default_worker():
    """跨作业不能共享 slot；默认提交预算必须能装入默认 worker。"""
    services = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    config = yaml.safe_load(FLINK_CONFIG.read_text(encoding="utf-8"))
    environment = services["flink-job-submitter"]["environment"]
    script = FLINK_SUBMITTER.read_text(encoding="utf-8")
    names = (
        "KLINE_AGGREGATION_PARALLELISM",
        "FEATURE_SNAPSHOT_PARALLELISM",
        "TRADE_INGEST_PARALLELISM",
        "DWD_ETL_PARALLELISM",
        "DQ_DIAGNOSTIC_PARALLELISM",
        "TRUST_SCORE_PARALLELISM",
        "CROSS_SOURCE_VALIDATOR_PARALLELISM",
    )
    defaults = {}
    for name in names:
        match = re.search(rf'{name}="\$\{{{name}:-([1-9][0-9]*)\}}"', script)
        assert match, f"{name} 缺少有效默认值"
        defaults[name] = int(match.group(1))
    assert sum(defaults.values()) <= config["taskmanager"]["numberOfTaskSlots"]
    for name, value in defaults.items():
        assert environment[name] == f"${{{name}:-{value}}}"


def test_rolling_trust_age_is_wired_across_runtime_inputs():
    """评分新鲜度是窗口年龄，不是 Redis TTL；各部署输入保持同一默认值。"""
    services = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    config = yaml.safe_load((K8S_BASE / "configmap.yaml").read_text(encoding="utf-8"))[
        "data"
    ]
    assert services["crypto-collector"]["environment"]["TRUST_ROLLING_MAX_AGE_MS"] == (
        "${TRUST_ROLLING_MAX_AGE_MS:-300000}"
    )
    assert config["TRUST_ROLLING_MAX_AGE_MS"] == "300000"
    assert "rolling-trust-max-age-ms: ${TRUST_ROLLING_MAX_AGE_MS:300000}" in (
        COLLECTOR_YML.read_text(encoding="utf-8")
    )


def test_postgres_password_is_shared_by_compose_and_local_api_runtime():
    """移除 trust 认证后，Compose 与 Windows 宿主 API 必须使用同一密码。"""
    compose = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    api_env = compose["crypto-api"]["environment"]
    local_api = LOCAL_API_SCRIPT.read_text(encoding="utf-8")

    assert api_env["COGNITION_CASELIB_DATASOURCE_PASSWORD"] == (
        "${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}"
    )
    assert (
        "$env:COGNITION_CASELIB_DATASOURCE_PASSWORD = $env:POSTGRES_PASSWORD"
        in local_api
    )
    assert 'throw "POSTGRES_PASSWORD must be set in $envPath' in local_api


def test_flink_state_volume_permissions_and_kline_parallelism_are_wired():
    """命名卷必须先交给 flink-user，Kline 并行度必须从 Compose 传到提交器。"""
    compose_text = COMPOSE.read_text(encoding="utf-8")
    submitter_text = FLINK_SUBMITTER.read_text(encoding="utf-8")

    assert 'user: "0:0"' in compose_text
    assert (
        "chown -R flink-user:flink-user /opt/flink/checkpoints /opt/flink/savepoints"
        in compose_text
    )
    assert "condition: service_completed_successfully" in compose_text
    assert (
        "KLINE_AGGREGATION_PARALLELISM: ${KLINE_AGGREGATION_PARALLELISM:-2}"
        in compose_text
    )
    assert (
        'KLINE_AGGREGATION_PARALLELISM="${KLINE_AGGREGATION_PARALLELISM:-2}"'
        in submitter_text
    )
    assert '--parallelism "${KLINE_AGGREGATION_PARALLELISM}"' in submitter_text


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
    assert (
        "FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB: ${COLLECTOR_DEPTH_ENABLED:-false}"
        in compose_text
    )
    assert (
        "RELEASE_GATE_DEPTH_LIQUIDITY_REQUIRED: ${COLLECTOR_DEPTH_ENABLED:-false}"
        in compose_text
    )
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
    compose_text = COMPOSE.read_text(encoding="utf-8")
    submitter_text = FLINK_SUBMITTER.read_text(encoding="utf-8")

    assert (
        "CROSS_SOURCE_SIGMA_THRESHOLD: ${CROSS_SOURCE_SIGMA_THRESHOLD:-3.0}"
        in compose_text
    )
    assert "CROSS_SOURCE_MIN_SOURCES: ${CROSS_SOURCE_MIN_SOURCES:-3}" in compose_text
    assert (
        "TRUST_DEVIATION_PENALTY_PER_SIGMA: ${TRUST_DEVIATION_PENALTY_PER_SIGMA:-0.25}"
        in compose_text
    )
    assert '--redis.host "${REDIS_HOST}"' in submitter_text
    assert (
        '--deviation.signal.ttl.seconds "${CROSS_SOURCE_DEVIATION_SIGNAL_TTL_SECONDS}"'
        in submitter_text
    )
    assert compose_text.count("CROSS_SOURCE_SIGMA_THRESHOLD:") >= 2
    assert "TRUST_DEVIATION_MAX_SIGNAL_AGE_MS:" in compose_text


def test_decision_quality_statistical_assumptions_are_explicitly_configured():
    compose_text = COMPOSE.read_text(encoding="utf-8")

    assert (
        "DECISION_QUALITY_MIN_HORIZON_SAMPLE_COUNT: ${DECISION_QUALITY_MIN_HORIZON_SAMPLE_COUNT:-30}"
        in compose_text
    )
    assert (
        "DECISION_QUALITY_ASSUMED_ROUND_TRIP_COST_BPS: ${DECISION_QUALITY_ASSUMED_ROUND_TRIP_COST_BPS:-10.0}"
        in compose_text
    )
    assert (
        "DECISION_QUALITY_MAX_MEAN_RETURN_DRIFT_BPS: ${DECISION_QUALITY_MAX_MEAN_RETURN_DRIFT_BPS:-20.0}"
        in compose_text
    )


def test_mysql_migrator_connector_matches_the_maven_reactor():
    pom = ElementTree.parse(ROOT / "pom.xml")
    version = pom.findtext("{*}properties/{*}mysql.version")
    assert version

    dockerfile = (ROOT / "docker/mysql/Dockerfile.migrator").read_text(encoding="utf-8")
    verified_archives = re.findall(
        r"^ADD --checksum=sha256:[a-f0-9]{64} --chmod=0644 "
        r"https://repo[.]maven[.]apache[.]org/maven2/com/mysql/mysql-connector-j/"
        r"([0-9.]+)/mysql-connector-j-\1[.]jar /flyway/drivers/mysql-connector-j-\1[.]jar$",
        dockerfile,
        re.MULTILINE,
    )
    assert verified_archives == [version]
    assert "ENV FLYWAY_DRIVER=com.mysql.cj.jdbc.Driver" in dockerfile.splitlines()


def test_kubernetes_mysql_migrations_are_ordered_before_api_writers():
    kustomization = (K8S_BASE / "kustomization.yaml").read_text(encoding="utf-8")
    job = (K8S_BASE / "mysql-migration-job.yaml").read_text(encoding="utf-8")
    migration_secret = (K8S_BASE / "mysql-migration-secret.yaml").read_text(
        encoding="utf-8"
    )
    policy = (K8S_BASE / "network-policy.yaml").read_text(encoding="utf-8")
    configmap = (K8S_BASE / "configmap.yaml").read_text(encoding="utf-8")
    compose = COMPOSE.read_text(encoding="utf-8")
    migrator_image = (ROOT / "docker/mysql/Dockerfile.migrator").read_text(
        encoding="utf-8"
    )
    migration_readme = (ROOT / "docker/mysql/README.md").read_text(encoding="utf-8")
    api_deployment = (K8S_BASE / "api-deployment.yaml").read_text(encoding="utf-8")
    api_application = API_YML.read_text(encoding="utf-8")
    schema_health = (
        ROOT
        / "crypto-api-service"
        / "src"
        / "main"
        / "java"
        / "com"
        / "crypto"
        / "api"
        / "config"
        / "MysqlSchemaHealthIndicator.java"
    ).read_text(encoding="utf-8")
    principal_script = (
        ROOT / "docker/mysql/init/reconcile-app-principal.sh"
    ).read_text(encoding="utf-8")
    prod_overlay = (ROOT / "deploy/k8s/overlays/prod/kustomization.yaml").read_text(
        encoding="utf-8"
    )
    prod_secret_deletions = (
        ROOT / "deploy/k8s/overlays/prod/secret-delete-patch.yaml"
    ).read_text(encoding="utf-8")

    assert "- mysql-migration-secret.yaml" in kustomization
    assert "- mysql-migration-job.yaml" in kustomization
    assert "argocd.argoproj.io/hook: Sync" in job
    assert 'argocd.argoproj.io/sync-wave: "-1"' in job
    assert "BeforeHookCreation,HookSucceeded" in job
    assert "image: crypto-mysql-migrator:1.0.0" in job
    assert "name: crypto-migration-secrets" in job
    assert "name: FLYWAY_URL" in job
    assert "name: FLYWAY_USER" in job
    assert "name: FLYWAY_PASSWORD" in job
    assert "key: MYSQL_MIGRATION_USER" in job
    assert "key: MYSQL_MIGRATION_PASSWORD" in job
    assert 'argocd.argoproj.io/sync-wave: "-2"' in configmap
    assert 'argocd.argoproj.io/sync-wave: "-2"' in migration_secret
    assert 'MYSQL_MIGRATION_USER: ""' in migration_secret
    assert 'MYSQL_MIGRATION_PASSWORD: ""' in migration_secret
    assert "name: allow-mysql-migrator" in policy
    assert "app: crypto-mysql-migrator" in policy
    assert "port: 3306" in policy
    assert "name: crypto-mysql-migrator" in prod_overlay
    assert "- path: secret-delete-patch.yaml" in prod_overlay
    assert "- path: secret-patch.yaml" not in prod_overlay
    assert prod_secret_deletions.count("$patch: delete") == 2
    assert "name: crypto-secrets" in prod_secret_deletions
    assert "name: crypto-migration-secrets" in prod_secret_deletions

    assert "dockerfile: docker/mysql/Dockerfile.migrator" in compose
    assert "image: crypto-mysql-migrator:1.0.0" in compose
    assert "mysql-principal-init:" in compose
    assert "container_name: crypto-mysql-principal-init" in compose
    assert (
        "mysql-principal-init:\n        condition: service_completed_successfully"
        in compose
    )
    assert "FLYWAY_URL: jdbc:mysql://mysql:3306/crypto_analysis" in compose
    assert (
        "FLYWAY_USER: ${MYSQL_MIGRATION_USER:?Set MYSQL_MIGRATION_USER in .env}"
        in compose
    )
    assert (
        "FLYWAY_PASSWORD: ${MYSQL_MIGRATION_PASSWORD:?Set MYSQL_MIGRATION_PASSWORD in .env}"
        in compose
    )
    assert "FLYWAY_USER: root" not in compose
    assert "FLYWAY_PASSWORD: ${MYSQL_ROOT_PASSWORD}" not in compose
    assert "MYSQL_ADMIN_PASSWORD: ${MYSQL_ROOT_PASSWORD}" in compose
    assert (
        "MYSQL_MIGRATION_USER: ${MYSQL_MIGRATION_USER:?Set MYSQL_MIGRATION_USER in .env}"
        in compose
    )
    assert (
        "MYSQL_MIGRATION_PASSWORD: ${MYSQL_MIGRATION_PASSWORD:?Set MYSQL_MIGRATION_PASSWORD in .env}"
        in compose
    )
    assert "condition: service_completed_successfully" in compose
    assert "FROM_BASE64" in principal_script
    assert "QUOTE(@migration_password)" in principal_script
    assert "CREATE USER IF NOT EXISTS '${mysql_migration_user}'@'%'" in principal_script
    assert "ALTER USER '${mysql_migration_user}'@'%'" in principal_script
    assert "GRANT ALL PRIVILEGES ON ${mysql_database}.*" in principal_script
    assert "WITH GRANT OPTION" not in principal_script
    assert "GRANT ALL PRIVILEGES ON *.*" not in principal_script
    assert "QUOTE(@app_password)" in principal_script
    assert "ALTER USER 'crypto_app'@'%'" in principal_script
    assert "GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE" in principal_script
    assert (
        "flyway/flyway:13.13.0-alpine@"
        "sha256:ebea270d71794bf0fd2bd4d0282dd12be324d0efc0a55a81c0f654180591c124"
        in migrator_image
    )
    assert "FLYWAY_VALIDATE_MIGRATION_NAMING=true" in migrator_image
    assert "FLYWAY_BASELINE_ON_MIGRATE=false" in migrator_image
    assert "FLYWAY_CLEAN_DISABLED=true" in migrator_image
    assert 'CMD ["migrate"]' in migrator_image
    assert "Never enable `baselineOnMigrate`" in migration_readme
    assert "Do not automate repair" in migration_readme
    assert "path: /actuator/health/readiness" in api_deployment
    assert "path: /actuator/health/liveness" in api_deployment
    assert "include: readinessState,db,mysqlSchema" in api_application
    # FR-13：API 需要 V20261104 的 backtest_jobs；低于它的迁移头不得就绪
    assert "MINIMUM_COMPATIBLE_VERSION = 20261104L" in schema_health
    assert "MINIMUM_COMPATIBLE_MINOR = 0L" in schema_health
    assert "minor >= MINIMUM_COMPATIBLE_MINOR" in schema_health
    assert "backtest_jobs_ready" in schema_health
    assert "alert_outbox_ready" in schema_health
    assert "alert_receipt_ready" in schema_health
    assert "alert_optional_price_ready" in schema_health
    assert "VERSION_PATTERN" in schema_health
    assert "major > MINIMUM_COMPATIBLE_VERSION" in schema_health
    assert "alert_view_ownership_ready" in schema_health
    assert "cleanup_routine_ownership_ready" in schema_health
    assert "schema_object_common_owner_ready" in schema_health
    assert "expected-migration-definer" in schema_health
    assert "BINARY DEFINER = BINARY ?" in schema_health
    assert "BINARY object_owner = BINARY ?" in schema_health
    assert "CRYPTO_MYSQL_SCHEMA_EXPECTED_MIGRATION_DEFINER" in configmap
    assert (
        "CRYPTO_MYSQL_SCHEMA_EXPECTED_MIGRATION_DEFINER" in api_deployment
        or "envFrom:" in api_deployment
    )
    assert "schema_contract_mismatch" in schema_health
    assert not (ROOT / "docker/mysql/run-migrations.sh").exists()


def test_mysql_legacy_adoption_uses_frozen_snapshot_and_mysql_compatible_ddl():
    fixture = (
        ROOT
        / "crypto-api-service"
        / "src"
        / "test"
        / "resources"
        / "db"
        / "mysql"
        / "legacy-20260807"
        / "V20260807__released_schema.sql"
    )
    assert hashlib.sha256(fixture.read_bytes()).hexdigest() == (
        "dc371a02b6c57dcdebf4a6593e844ae7de8cae3c264c7a7b4ad5f5e954c80cdf"
    )

    migrations = "\n".join(
        path.read_text(encoding="utf-8")
        for path in sorted((ROOT / "docker" / "mysql" / "migrations").glob("V*.sql"))
    )
    assert "ADD COLUMN IF NOT EXISTS" not in migrations.upper()
    assert "SIGNAL SQLSTATE '45000'" in migrations
    assert "incompatible index: uk_paper_source_owner_run" in migrations
    assert "incompatible training lease index" in migrations

    definer_migration = (
        ROOT
        / "docker"
        / "mysql"
        / "migrations"
        / "V20260811__normalize_schema_object_definers.sql"
    ).read_text(encoding="utf-8")
    assert definer_migration.count("DEFINER = CURRENT_USER") == 3
    assert definer_migration.count("SQL SECURITY DEFINER") == 3
    assert "DROP PROCEDURE IF EXISTS sp_cleanup_old_alerts" in definer_migration
    assert "DROP PROCEDURE IF EXISTS sp_cleanup_storage_data" in definer_migration
    assert definer_migration.count("SIGNAL SQLSTATE '45000'") == 2
    assert "days IS NULL OR days < 1" in definer_migration
    assert "p_alert_days IS NULL OR p_alert_days < 1" in definer_migration
    assert "p_audit_days IS NULL OR p_audit_days < 1" in definer_migration
    assert "p_backtest_days IS NULL OR p_backtest_days < 1" in definer_migration


def test_mysql_legacy_adoption_requires_explicit_verified_snapshot_and_supports_dry_run():
    script = ROOT / "deploy/scripts/Invoke-LegacyMysqlFlywayAdoption.ps1"
    content = script.read_text(encoding="utf-8")
    assert "UnversionedCumulative" not in content
    assert "finally" in content and "$previousEnvironment" in content
    assert "release-legacy-definers.sql" in content
    assert content.index("$source --check") < content.index("-e $releaseSql")
    runner = (ROOT / "deploy/scripts/java/LegacyMysqlFlywayAdoption.java").read_text(
        encoding="utf-8"
    )
    assert 'baselineVersion.equals("20260807")' in runner
    assert 'baselineVersion.equals("20260810.99")' not in runner
    assert "flyway.info().applied().length != 0" in runner
    release = (ROOT / "docker/mysql/adoption/release-legacy-definers.sql").read_text(
        encoding="utf-8"
    )
    statements = [line for line in release.splitlines() if line.startswith("DROP ")]
    assert statements == [
        "DROP VIEW IF EXISTS v_unread_alerts_summary;",
        "DROP PROCEDURE IF EXISTS sp_cleanup_old_alerts;",
        "DROP PROCEDURE IF EXISTS sp_cleanup_storage_data;",
    ]
    pwsh = shutil.which("pwsh")
    if not pwsh:
        pytest.skip("PowerShell runtime unavailable")
    fixture = (
        ROOT
        / "crypto-api-service/src/test/resources/db/mysql/legacy-20260807/V20260807__released_schema.sql"
    )
    args = [
        pwsh,
        "-NoProfile",
        "-NonInteractive",
        "-File",
        str(script),
        "-BackupPath",
        str(fixture),
    ]
    refused = subprocess.run(args + ["-WhatIf"], capture_output=True, timeout=30)
    assert refused.returncode != 0
    dry_run = subprocess.run(
        args + ["-VerifiedReleasedSnapshot", "-WhatIf"], capture_output=True, timeout=30
    )
    assert dry_run.returncode == 0, dry_run.stderr.decode(errors="replace")


def test_alert_dedup_migration_is_self_contained_after_baseline_procedure_cleanup():
    migration = (
        ROOT / "docker/mysql/migrations/V20260901__alert_active_dedup_key.sql"
    ).read_text(encoding="utf-8")
    baseline = (
        ROOT / "docker/mysql/migrations/B20260810_99__baseline_schema.sql"
    ).read_text(encoding="utf-8")

    assert "DROP PROCEDURE IF EXISTS sp_add_column_if_missing" in baseline
    assert "DROP PROCEDURE IF EXISTS sp_add_index_if_missing" in baseline
    assert "sp_add_column_if_missing" not in migration
    assert "sp_add_index_if_missing" not in migration
    assert "ALTER TABLE alert_records" in migration
    assert "ADD COLUMN active_dedup_key" in migration
    assert "ADD UNIQUE KEY uk_alert_active_dedup" in migration


def test_mysql_migration_versions_cannot_be_added_below_the_baseline_cutover():
    migration_dir = ROOT / "docker" / "mysql" / "migrations"
    immutable_cutover_files = {
        "B20260810_99__baseline_schema.sql": (
            "54c2d1016490f388f77394c669c2590011134b8ed5ec1bd4b7deff6b56536607"
        ),
        "V20260808__paper_trading_provenance.sql": (
            "f47906303645b9df604d45e731e45e54a6e101f79467caea6430513b714f5ea8"
        ),
        "V20260809__model_training_run_lease.sql": (
            "5eeee1d9877a49b2e981b4bc525c3bb9b6442050876dbb79cd62998fddf98ed1"
        ),
        "V20260810__model_training_lifecycle_deadline.sql": (
            "30a3fff332e81e58de32e91441604dd433f55601e5bf247db34b03f4600cf6bc"
        ),
    }
    frozen_legacy_versions = {
        name for name in immutable_cutover_files if name.startswith("V")
    }
    versioned = {path.name for path in migration_dir.glob("V*.sql")}

    def version_key(name: str) -> tuple[int, int]:
        match = re.match(r"V(\d+)(?:_(\d+))?__", name)
        assert match, f"invalid Flyway migration name: {name}"
        return int(match.group(1)), int(match.group(2) or 0)

    legacy_or_cutover = {
        name for name in versioned if version_key(name) <= (20260810, 99)
    }

    assert legacy_or_cutover == frozen_legacy_versions
    for name, expected_sha256 in immutable_cutover_files.items():
        migration = migration_dir / name
        assert migration.is_file(), name
        assert hashlib.sha256(migration.read_bytes()).hexdigest() == expected_sha256, (
            name
        )


def test_mysql_migration_job_security_contract_matches_ci_runtime_smoke():
    job = yaml.safe_load(
        (K8S_BASE / "mysql-migration-job.yaml").read_text(encoding="utf-8")
    )
    pod_spec = job["spec"]["template"]["spec"]
    container = pod_spec["containers"][0]

    assert pod_spec["automountServiceAccountToken"] is False
    assert pod_spec["securityContext"]["seccompProfile"]["type"] == "RuntimeDefault"
    assert container["securityContext"] == {
        "allowPrivilegeEscalation": False,
        "capabilities": {"drop": ["ALL"]},
        "readOnlyRootFilesystem": True,
        "runAsNonRoot": True,
        "runAsUser": 10001,
    }
    assert container["volumeMounts"] == [
        {"name": "temporary-files", "mountPath": "/tmp"}
    ]
    assert pod_spec["volumes"] == [
        {"name": "temporary-files", "emptyDir": {"sizeLimit": "32Mi"}}
    ]


def test_clickhouse_release_sql_uses_the_database_selected_by_the_migrator():
    init_dir = ROOT / "docker" / "clickhouse" / "init"
    for migration in init_dir.glob("schema-*.sql"):
        sql = migration.read_text(encoding="utf-8")
        assert not re.search(r"(?im)^\s*(?:USE|CREATE DATABASE)\b", sql), migration.name
        assert not re.search(r"\bcrypto_data\.", sql), migration.name


def test_production_release_is_digest_pinned_and_argocd_consumes_the_committed_bundle():
    prod_overlay = (ROOT / "deploy/k8s/overlays/prod/kustomization.yaml").read_text(
        encoding="utf-8"
    )
    gitops = (ROOT / "deploy/gitops/argocd-app.yaml").read_text(encoding="utf-8")
    readiness = (ROOT / "deploy/scripts/Test-K8sProductionReadiness.ps1").read_text(
        encoding="utf-8"
    )

    image_contracts = {
        "crypto-api": "${CRYPTO_API_IMAGE_DIGEST}",
        "crypto-collector": "${CRYPTO_COLLECTOR_IMAGE_DIGEST}",
        "crypto-frontend": "${CRYPTO_FRONTEND_IMAGE_DIGEST}",
        "crypto-cognition-py": "${CRYPTO_COGNITION_PY_IMAGE_DIGEST}",
        "crypto-mysql-migrator": "${CRYPTO_MYSQL_MIGRATOR_IMAGE_DIGEST}",
    }
    parsed_overlay = yaml.safe_load(prod_overlay)
    assert {
        image["name"]: image["digest"] for image in parsed_overlay["images"]
    } == image_contracts
    assert all("newTag" not in image for image in parsed_overlay["images"])
    assert "path: deploy/releases/prod" in gitops
    release_kustomization = yaml.safe_load(
        (ROOT / "deploy/releases/prod/kustomization.yaml").read_text(encoding="utf-8")
    )
    assert release_kustomization["resources"] == ["manifests.yaml"]
    assert "[switch]$MaterializeOnly" in readiness
    assert 'BundlePath = "deploy/releases/prod/manifests.yaml"' in readiness
    assert "^[0-9a-f]{40}$" in readiness
    assert '[string]$GitReleaseRef = ""' in readiness
    assert 'EnvName "CRYPTO_GIT_RELEASE_REF"' in readiness
    assert "refs/tags/crypto-prod-v<semver>" in readiness
    assert "& git -C $repoRoot show" in readiness
    assert (
        "git ls-remote $resolved.GitRepoUrl $resolved.GitReleaseRef $peeledReleaseRef"
        in readiness
    )
    assert (
        "CRYPTO_GIT_REVISION must equal the commit selected by CRYPTO_GIT_RELEASE_REF"
        in readiness
    )
    assert "committed production bundle differs from the verified render" in readiness
    assert (
        "committed release kustomization must reference only manifests.yaml"
        in readiness
    )
    assert "rendered manifest must not contain Secret resources" in readiness
    assert "$expectedImages = @(" in readiness
    assert "rendered manifest image set differs" in readiness
    assert "rendered manifest HPA set differs" in readiness
    assert "temporary production bundle bytes differ" in readiness
    assert "persisted production bundle failed client dry-run" in readiness


def test_production_secrets_are_materialized_only_in_memory_with_explicit_apply():
    materializer = (ROOT / "deploy/scripts/Set-K8sProductionSecrets.ps1").read_text(
        encoding="utf-8"
    )
    application_secret = yaml.safe_load(
        (K8S_BASE / "secret.yaml").read_text(encoding="utf-8")
    )
    migration_secret = yaml.safe_load(
        (K8S_BASE / "mysql-migration-secret.yaml").read_text(encoding="utf-8")
    )
    api_deployment = yaml.safe_load(
        (K8S_BASE / "api-deployment.yaml").read_text(encoding="utf-8")
    )

    def ordered_map_keys(variable: str) -> set[str]:
        matches = list(
            re.finditer(
                rf"^(?P<indent>[ \t]*)\${variable}\s*=\s*\[ordered\]@\{{"
                rf"(?P<body>.*?)^(?P=indent)\}}",
                materializer,
                re.MULTILINE | re.DOTALL,
            )
        )
        key_sets = [
            set(
                re.findall(
                    r"^[ \t]+([A-Z][A-Z0-9_]*)\s*=",
                    match.group("body"),
                    re.MULTILINE,
                )
            )
            for match in matches
        ]
        nonempty_key_sets = [keys for keys in key_sets if keys]
        assert len(nonempty_key_sets) == 1, (
            f"PowerShell ordered map {variable} must have one non-empty definition"
        )
        return nonempty_key_sets[0]

    optional_match = re.search(
        r"\$optionalCredentialKeys\s*=\s*@\((?P<body>.*?)^\)",
        materializer,
        re.MULTILINE | re.DOTALL,
    )
    assert optional_match
    optional_keys = set(
        re.findall(r'"([A-Z][A-Z0-9_]*)"', optional_match.group("body"))
    )
    rotation_match = re.search(
        r"\$rotationTokenKeys\s*=\s*@\((?P<body>.*?)^\)",
        materializer,
        re.MULTILINE | re.DOTALL,
    )
    assert rotation_match
    rotation_keys = set(
        re.findall(r'"([A-Z][A-Z0-9_]*)"', rotation_match.group("body"))
    )

    assert set(application_secret["stringData"]) == (
        ordered_map_keys("applicationValues") | optional_keys | rotation_keys
    )
    assert set(migration_secret["stringData"]) == ordered_map_keys("migrationValues")
    assert (
        "COGNITION_CASELIB_DATASOURCE_PASSWORD" not in application_secret["stringData"]
    )
    api_container = api_deployment["spec"]["template"]["spec"]["containers"][0]
    case_password = next(
        item
        for item in api_container["env"]
        if item["name"] == "COGNITION_CASELIB_DATASOURCE_PASSWORD"
    )
    assert case_password["valueFrom"]["secretKeyRef"] == {
        "name": "crypto-secrets",
        "key": "POSTGRES_PASSWORD",
    }

    assert materializer.startswith("#requires -Version 7.2")
    assert "[switch]$Apply" in materializer
    assert "if (-not $Apply)" in materializer
    assert "[switch]$RestartWorkloads" in materializer
    assert "-RestartWorkloads is required with -Apply" in materializer
    assert "CRYPTO_KUBE_CONTEXT (or -Context) is required" in materializer
    assert "CRYPTO_EXPECTED_CLUSTER_SERVER" in materializer
    assert "CRYPTO_EXPECTED_NAMESPACE_UID" in materializer
    assert "config view --minify" in materializer
    assert "get namespace $Namespace" in materializer
    assert "ConvertTo-Json" in materializer
    assert "& kubectl --context $Context" in materializer
    assert "--ignore-not-found -o json" in materializer
    assert "absence was not assumed" in materializer
    assert "replace -f -" in materializer
    assert '"argocd.argoproj.io/sync-options" = "Prune=false"' in materializer
    assert '"argocd.argoproj.io/compare-options" = "IgnoreExtraneous"' in materializer
    assert "[switch]$TakeOverExistingSecrets" in materializer
    assert "[switch]$PrepareTokenRotation" in materializer
    assert "[switch]$ActivateTokenRotation" in materializer
    assert "[switch]$FinalizeTokenRotation" in materializer
    assert "only one token rotation phase can be selected" in materializer
    assert (
        "Secret ownership takeover and token rotation must be separate operations"
        in materializer
    )
    assert "I_HAVE_WAITED_FOR_OLD_JWT_TOKENS_TO_EXPIRE" in materializer
    assert "unfinished token rotation detected" in materializer
    assert "I_HAVE_PAUSED_ARGO_SECRET_MANAGEMENT" in materializer
    assert "Argo automated sync must be removed or set to enabled=false" in materializer
    assert "not tracked by the exact Argo identity" in materializer
    assert "crypto-prod:/Secret:$Namespace/$Name" in materializer
    assert "compare-and-swap failed to update Secret" in materializer
    assert "token-rotation-activated-at-epoch-ms" in materializer
    assert "maximum refresh-token lifetime has elapsed" in materializer
    assert "ownerReferences" in materializer
    assert "--patch-file" not in materializer
    assert "Out-File" not in materializer
    assert "Set-Content" not in materializer
    assert "[string]$JwtSecret" not in materializer
    assert 'Resolve-EnvironmentValue -Name "MYSQL_APP_PASSWORD"' in materializer
    assert "Assert-RandomToken" in materializer
    assert ".IsWellFormedOriginalString()" in materializer
    assert "encoding at least 256 generated bits" not in materializer
    assert "[switch]$ClearWebhookCredentials" in materializer
    assert "[switch]$ClearEmailCredentials" in materializer
    assert "[switch]$ClearTelegramCredentials" in materializer
    assert "[string[]]$RemoveKeys = @()" in materializer
    assert "-CreateIfMissing $false" in materializer
    assert "-Authoritative $true" in materializer
    assert "Assert-LiveConfigDisabled" in materializer
    assert "Assert-LiveConfigMatches" in materializer
    assert "must be false in the live crypto-config" in materializer
    assert "Clear-ApplicationSecretEnvironment" in materializer
    assert "-ExpectedValues $applicationValues" in materializer
    assert "Get-ExistingWorkloads" in materializer
    assert "rollout restart $workload" in materializer
    assert "rollout status $workload" in materializer
    assert 'kind = "Namespace"' not in materializer
    assert "argocd.argoproj.io/sync-options: Prune=false" not in (
        K8S_BASE / "secret.yaml"
    ).read_text(encoding="utf-8")
    assert "argocd.argoproj.io/sync-options: Prune=false" not in (
        K8S_BASE / "mysql-migration-secret.yaml"
    ).read_text(encoding="utf-8")

    for channel, flag in (
        ("Webhook", "ALERT_WEBHOOK_ENABLED"),
        ("Email", "ALERT_EMAIL_ENABLED"),
        ("Telegram", "ALERT_TELEGRAM_ENABLED"),
    ):
        assert (
            f"Clear{channel}Credentials requires {flag}=false to be supplied explicitly"
            in materializer
        )
    for optional_key in optional_keys:
        assert f'$optionalKeysToRemove.Add("{optional_key}")' in materializer


def test_compose_wires_temporary_rotation_tokens_to_validating_services():
    compose = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))
    api_env = compose["services"]["crypto-api"]["environment"]
    sidecar_env = compose["services"]["crypto-cognition-py"]["environment"]

    assert api_env["JWT_SECRET_ROTATION"] == "${JWT_SECRET_ROTATION:-}"
    assert api_env["JAVA_API_INTERNAL_TOKEN_ROTATION"] == (
        "${JAVA_API_INTERNAL_TOKEN_ROTATION:-}"
    )
    assert sidecar_env["COGNITION_PY_INTERNAL_TOKEN_ROTATION"] == (
        "${COGNITION_PY_INTERNAL_TOKEN_ROTATION:-}"
    )
    assert "JAVA_API_INTERNAL_TOKEN_ROTATION" not in sidecar_env


def test_collector_symbol_mapping_uses_internal_service_token_without_admin_login():
    compose = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))
    collector_env = compose["services"]["crypto-collector"]["environment"]
    configmap = yaml.safe_load(
        (K8S_BASE / "configmap.yaml").read_text(encoding="utf-8")
    )

    assert collector_env["SYMBOL_MAPPING_API_URL"].endswith(
        "/api/internal/symbol-mappings"
    )
    assert collector_env["SYMBOL_MAPPING_AUTH_TOKEN"] == (
        "${JAVA_API_INTERNAL_TOKEN:?Set JAVA_API_INTERNAL_TOKEN in .env}"
    )
    assert not any(key.startswith("SYMBOL_MAPPING_AUTH_USER") for key in collector_env)
    assert "SYMBOL_MAPPING_AUTH_PASSWORD" not in collector_env
    assert "SYMBOL_MAPPING_AUTH_URL" not in collector_env
    assert configmap["data"]["SYMBOL_MAPPING_API_URL"].endswith(
        "/api/internal/symbol-mappings"
    )


def test_production_readiness_materializes_flyway_url_with_identity_verified_tls():
    readiness = (ROOT / "deploy/scripts/Test-K8sProductionReadiness.ps1").read_text(
        encoding="utf-8"
    )
    prod_config = (ROOT / "deploy/k8s/overlays/prod/configmap-patch.yaml").read_text(
        encoding="utf-8"
    )

    assert 'FLYWAY_URL: "${FLYWAY_URL}"' in prod_config
    assert 'SPRING_DATASOURCE_URL: "${MYSQL_JDBC_URL}"' in prod_config
    assert 'MYSQL_USE_SSL: "true"' in prod_config
    assert '[string]$MysqlJdbcUrl = ""' in readiness
    assert '[string]$FlywayUrl = ""' in readiness
    assert 'EnvName "MYSQL_JDBC_URL"' in readiness
    assert 'EnvName "FLYWAY_URL"' in readiness
    assert 'Test-MysqlJdbcUrl -Name "MYSQL_JDBC_URL"' in readiness
    assert 'Test-MysqlJdbcUrl -Name "FLYWAY_URL"' in readiness
    assert "must target the same host, port, and database" in readiness
    assert "sslMode=VERIFY_IDENTITY" in readiness
    assert "must not embed database credentials" in readiness
    assert "must not disable or weaken TLS authentication" in readiness
    assert "'${MYSQL_JDBC_URL}' = $resolved.MysqlJdbcUrl" in readiness
    assert "'${FLYWAY_URL}' = $resolved.FlywayUrl" in readiness
    assert "FlywayUrl = Get-MaskedFlywayUrl -Value $resolved.FlywayUrl" in readiness


def test_documentation_has_no_deleted_mysql_init_schema_reference():
    stale_reference = "docker/mysql/init/init.sql"
    offenders = [
        str(path.relative_to(ROOT))
        for path in (ROOT / "docs").rglob("*.md")
        if stale_reference in path.read_text(encoding="utf-8")
    ]

    assert not offenders, (
        "documentation still points to deleted MySQL init schema: "
        + ", ".join(offenders)
    )


def test_chat_turn_budget_is_shared_by_api_and_sidecar():
    key = "COGNITION_CHAT_TURN_TIMEOUT_MS"
    data = yaml.safe_load((K8S_BASE / "configmap.yaml").read_text(encoding="utf-8"))["data"]
    assert 0 < int(data[key]) <= 105_000

    compose = yaml.safe_load((ROOT / "docker-compose.yml").read_text(encoding="utf-8"))
    for service, deployment in (
        ("crypto-api", "api-deployment.yaml"),
        ("crypto-cognition-py", "cognition-py-deployment.yaml"),
    ):
        assert compose["services"][service]["environment"][key] == f"${{{key}:-{data[key]}}}"
        resource = yaml.safe_load((K8S_BASE / deployment).read_text(encoding="utf-8"))
        container = resource["spec"]["template"]["spec"]["containers"][0]
        assert {"configMapRef": {"name": "crypto-config"}} in container["envFrom"]
        assert key not in {entry["name"] for entry in container.get("env", [])}


def test_kubernetes_cognition_sidecar_has_runtime_service_and_least_privilege_networking():
    kustomization = (K8S_BASE / "kustomization.yaml").read_text(encoding="utf-8")
    deployment = (K8S_BASE / "cognition-py-deployment.yaml").read_text(encoding="utf-8")
    service = (K8S_BASE / "cognition-py-service.yaml").read_text(encoding="utf-8")
    policy = (K8S_BASE / "network-policy.yaml").read_text(encoding="utf-8")
    configmap = (K8S_BASE / "configmap.yaml").read_text(encoding="utf-8")
    secret = (K8S_BASE / "secret.yaml").read_text(encoding="utf-8")
    prod_overlay = (ROOT / "deploy/k8s/overlays/prod/kustomization.yaml").read_text(
        encoding="utf-8"
    )

    for resource in [
        "cognition-py-deployment.yaml",
        "cognition-py-service.yaml",
        "cognition-py-pdb.yaml",
    ]:
        assert f"- {resource}" in kustomization
    assert "image: crypto-cognition-py:1.0.0" in deployment
    assert "runAsUser: 10001" in deployment
    assert "readOnlyRootFilesystem: true" in deployment
    assert "allowPrivilegeEscalation: false" in deployment
    assert "path: /health" in deployment
    container = _deployment_container(K8S_BASE / "cognition-py-deployment.yaml")
    token = next(
        entry for entry in container["env"] if entry["name"] == "COGNITION_PY_INTERNAL_TOKEN"
    )
    assert token["valueFrom"]["secretKeyRef"] == {
        "name": "crypto-secrets",
        "key": "COGNITION_PY_INTERNAL_TOKEN",
    }
    assert "name: crypto-config" in deployment
    assert "name: crypto-secrets" in deployment
    assert "name: crypto-cognition-py" in service
    assert "port: 8090" in service
    assert "app: crypto-cognition-py" in service
    assert "name: allow-cognition-py" in policy
    assert policy.count("app: crypto-cognition-py") >= 3
    assert "app: crypto-api" in policy
    assert "app: redis" in policy
    assert "app: postgres" in policy
    assert "app: clickhouse" in policy
    assert "COGNITION_PY_BASE_URL: http://crypto-cognition-py:8090" in configmap
    assert "JAVA_API_BASE_URL: http://crypto-api" in configmap
    assert "JAVA_API_BASE_URL: http://crypto-api:8080" not in configmap
    assert "POSTGRES_PASSWORD:" in secret
    assert "name: PG_PASSWORD" in deployment
    assert "key: POSTGRES_PASSWORD" in deployment
    assert "name: crypto-cognition-py\n    count: 2" in prod_overlay
    assert (
        "name: crypto-cognition-py\n    newName: ${CRYPTO_IMAGE_REGISTRY}/crypto-cognition-py"
        in prod_overlay
    )


@pytest.mark.parametrize(
    ("token", "status", "body", "exit_code"),
    [
        ("synthetic-token", 200, b'{"ready": true}', 0),
        ("synthetic-token", 200, b'{"ready": false}', 1),
        ("synthetic-token", 200, b'{"ready": "true"}', 1),
        ("synthetic-token", 200, b'{"ready": 1}', 1),
        ("synthetic-token", 200, b'[]', 1),
        ("synthetic-token", 200, b'invalid JSON', 1),
        ("synthetic-token", 200, OSError(), 1),
        ("synthetic-token", 200, http.client.HTTPException(), 1),
        ("synthetic-token", 302, b'{"ready": true}', 1),
        ("synthetic-token", 401, b'{"ready": true}', 1),
        (None, 200, b'{"ready": true}', 1),
        ("", 200, b'{"ready": true}', 1),
    ],
)
def test_cognition_sidecar_readiness_exec_keeps_token_on_loopback(
    monkeypatch, token, status, body, exit_code
):
    container = _deployment_container(K8S_BASE / "cognition-py-deployment.yaml")
    executable, flag, source = container["readinessProbe"]["exec"]["command"]
    assert (executable, flag) == ("python", "-c")
    if token is None:
        monkeypatch.delenv("COGNITION_PY_INTERNAL_TOKEN", raising=False)
    else:
        monkeypatch.setenv("COGNITION_PY_INTERNAL_TOKEN", token)
    response = Mock(spec=http.client.HTTPResponse, status=status)
    response.getheader.return_value = "http://127.0.0.1:1024/would-leak"
    if isinstance(body, Exception):
        response.read.side_effect = body
    else:
        response.read.return_value = body
    connection = Mock(spec=http.client.HTTPConnection)
    connection.getresponse.return_value = response
    connect = Mock(return_value=connection)
    monkeypatch.setattr(http.client, "HTTPConnection", connect)

    with pytest.raises(SystemExit) as result:
        exec(compile(source, "<cognition-py readiness>", "exec"), {})
    assert result.value.code == exit_code

    if not token:
        connect.assert_not_called()
        return
    connect.assert_called_once_with("127.0.0.1", 8090, timeout=4)
    connection.request.assert_called_once_with(
        "GET", "/ready", headers={"X-Internal-Token": token}
    )
    connection.getresponse.assert_called_once_with()
    connection.close.assert_called_once_with()
    if status == 200:
        response.read.assert_called_once_with()
    else:
        response.read.assert_not_called()
        response.getheader.assert_not_called()


def test_stage_replica_targets_fit_within_hpa_bounds():
    """stage 副本目标必须落在 HPA 范围内，并保持 API 单副本 broker 门禁。"""
    kustomization = (STAGE_OVERLAY / "kustomization.yaml").read_text(encoding="utf-8")
    expected = {
        "crypto-api": ("api-hpa-patch.yaml", 1),
        "crypto-collector": ("collector-hpa-patch.yaml", 1),
        "crypto-frontend": ("frontend-hpa-patch.yaml", 2),
    }

    for workload, (patch_name, desired_replicas) in expected.items():
        assert f"name: {workload}\n    count: {desired_replicas}" in kustomization
        assert f"path: {patch_name}" in kustomization
        patch = (STAGE_OVERLAY / patch_name).read_text(encoding="utf-8")
        min_replicas = int(re.search(r"minReplicas:\s*(\d+)", patch).group(1))
        max_replicas = int(re.search(r"maxReplicas:\s*(\d+)", patch).group(1))
        assert min_replicas <= desired_replicas <= max_replicas


def test_k8s_public_gateway_routes_cover_public_api_families():
    gateway = yaml.safe_load((K8S_BASE / "gateway.yaml").read_text(encoding="utf-8"))
    gateway_class = yaml.safe_load(
        (K8S_BASE.parent / "platform/gatewayclass.yaml").read_text(encoding="utf-8")
    )
    routes = {
        route["metadata"]["name"]: route["spec"]
        for route in yaml.safe_load_all(
            (K8S_BASE / "http-routes.yaml").read_text(encoding="utf-8")
        )
    }
    stream_policy = yaml.safe_load(
        (K8S_BASE / "stream-timeouts.yaml").read_text(encoding="utf-8")
    )
    api_service = yaml.safe_load((K8S_BASE / "api-service.yaml").read_text(encoding="utf-8"))
    frontend_service = yaml.safe_load(
        (K8S_BASE / "frontend-service.yaml").read_text(encoding="utf-8")
    )
    java_source = ROOT / "crypto-api-service/src/main/java/com/crypto/api"
    mapping = re.compile(
        r'(?m)^\s*@(?:Request|Get|Post|Put|Patch|Delete)Mapping\(\s*'
        r'(?:(?:value|path)\s*=\s*)?"/api/([a-z][a-z-]*)(?=[/"])'
    )
    public_families = {
        f"/api/{family}"
        for source in java_source.rglob("*Controller.java")
        for family in mapping.findall(source.read_text(encoding="utf-8"))
        if family != "internal"
    }
    assert public_families

    listeners = {listener["name"]: listener for listener in gateway["spec"]["listeners"]}
    assert gateway["spec"]["gatewayClassName"] == gateway_class["metadata"]["name"]
    assert gateway_class["spec"]["controllerName"] == "gateway.envoyproxy.io/gatewayclass-controller"
    assert (listeners["http"]["protocol"], listeners["http"]["port"]) == ("HTTP", 80)
    assert (listeners["https"]["protocol"], listeners["https"]["port"]) == ("HTTPS", 443)
    assert listeners["https"]["tls"]["mode"] == "Terminate"
    assert all(
        listener["allowedRoutes"]["namespaces"]["from"] == "Same"
        for listener in listeners.values()
    )
    gateway_name = gateway["metadata"]["name"]
    assert set(routes) == {"crypto-api", "crypto-streams", "crypto-frontend", "crypto-https-redirect"}
    for name, spec in routes.items():
        listener = "http" if name == "crypto-https-redirect" else "https"
        assert spec["parentRefs"] == [{"name": gateway_name, "sectionName": listener}]
    assert routes["crypto-https-redirect"]["rules"] == [
        {"filters": [{"type": "RequestRedirect", "requestRedirect": {"scheme": "https", "statusCode": 308}}]}
    ]

    api_backend = {
        "name": api_service["metadata"]["name"],
        "port": api_service["spec"]["ports"][0]["port"],
    }
    frontend_backend = {
        "name": frontend_service["metadata"]["name"],
        "port": frontend_service["spec"]["ports"][0]["port"],
    }
    public_rules = routes["crypto-api"]["rules"]
    matches = [match["path"] for rule in public_rules for match in rule["matches"]]
    assert len(matches) == len(public_families)
    assert {path["value"] for path in matches} == public_families
    assert all(path["type"] == "PathPrefix" for path in matches)
    assert all(rule["backendRefs"] == [api_backend] for rule in public_rules)
    assert all(rule["timeouts"]["request"] == "0s" for rule in public_rules)
    assert routes["crypto-streams"]["rules"] == [
        {
            "matches": [
                {"path": {"type": "PathPrefix", "value": "/ws"}},
                {"path": {"type": "Exact", "value": "/api/cognition/chat/stream"}, "method": "POST"},
            ],
            "timeouts": {"request": "0s"},
            "backendRefs": [api_backend],
        }
    ]
    targets = stream_policy["spec"]["targetRefs"]
    assert all(
        item["group"] == "gateway.networking.k8s.io" and item["kind"] == "HTTPRoute"
        for item in targets
    )
    assert {item["name"] for item in targets} == routes.keys() - {"crypto-https-redirect"}
    assert stream_policy["spec"]["timeout"]["http"]["streamIdleTimeout"] == "3600s"
    assert routes["crypto-frontend"]["rules"] == [
        {
            "matches": [{"path": {"type": "PathPrefix", "value": "/"}}],
            "timeouts": {"request": "0s"},
            "backendRefs": [frontend_backend],
        }
    ]

    namespace = yaml.safe_load(
        (K8S_BASE / "kustomization.yaml").read_text(encoding="utf-8")
    )["namespace"]
    gateway_peer = {
        "namespaceSelector": {
            "matchLabels": {"kubernetes.io/metadata.name": "envoy-gateway-system"}
        },
        "podSelector": {
            "matchLabels": {
                "gateway.envoyproxy.io/owning-gateway-name": gateway_name,
                "gateway.envoyproxy.io/owning-gateway-namespace": namespace,
            }
        },
    }
    policies = {
        policy["metadata"]["name"]: policy["spec"]
        for policy in yaml.safe_load_all(
            (K8S_BASE / "network-policy.yaml").read_text(encoding="utf-8")
        )
    }
    assert policies["allow-frontend"]["ingress"] == [
        {
            "from": [gateway_peer],
            "ports": [{"protocol": "TCP", "port": frontend_service["spec"]["ports"][0]["targetPort"]}],
        }
    ]
    assert policies["allow-acme-http01-solver"]["podSelector"]["matchLabels"] == {
        "acme.cert-manager.io/http01-solver": "true"
    }
    assert policies["allow-acme-http01-solver"]["ingress"] == [
        {"from": [gateway_peer], "ports": [{"protocol": "TCP", "port": 8089}]}
    ]
    api_ingress = policies["allow-api-service"]["ingress"]
    assert api_ingress[0]["ports"] == [
        {"protocol": "TCP", "port": api_service["spec"]["ports"][0]["targetPort"]}
    ]
    assert gateway_peer in api_ingress[0]["from"]
    assert all(
        {"podSelector": policies["allow-frontend"]["podSelector"]} not in rule.get("from", [])
        for rule in api_ingress
    )


@pytest.mark.parametrize("environment", ["stage", "prod"])
def test_k8s_gateway_certificate_matches_listener(environment):
    overlay = K8S_BASE.parent / "overlays" / environment
    kustomization = yaml.safe_load((overlay / "kustomization.yaml").read_text(encoding="utf-8"))
    assert "certificate.yaml" in kustomization["resources"]
    certificate = yaml.safe_load((overlay / "certificate.yaml").read_text(encoding="utf-8"))
    changes = {
        patch["path"]: patch["value"]
        for patch in yaml.safe_load((overlay / "gateway-patch.yaml").read_text(encoding="utf-8"))
    }
    assert certificate["spec"]["dnsNames"] == [changes["/spec/listeners/1/hostname"]]
    assert changes["/spec/listeners/0/hostname"] == changes["/spec/listeners/1/hostname"]
    assert certificate["spec"]["secretName"] == changes["/spec/listeners/1/tls/certificateRefs/0/name"]
    assert certificate["spec"]["issuerRef"]["kind"] == "ClusterIssuer"


def test_stage_and_production_networking_are_explicit_and_production_like():
    configmap = yaml.safe_load(
        (K8S_BASE / "configmap.yaml").read_text(encoding="utf-8")
    )
    policies = list(
        yaml.safe_load_all(
            (K8S_BASE / "network-policy.yaml").read_text(encoding="utf-8")
        )
    )
    stage = yaml.safe_load(
        (STAGE_OVERLAY / "kustomization.yaml").read_text(encoding="utf-8")
    )
    stage_config = yaml.safe_load(
        (STAGE_OVERLAY / "configmap-patch.yaml").read_text(encoding="utf-8")
    )
    stage_secret_patch = (STAGE_OVERLAY / "secret-delete-patch.yaml").read_text(
        encoding="utf-8"
    )
    prod = yaml.safe_load(
        (ROOT / "deploy/k8s/overlays/prod/kustomization.yaml").read_text(
            encoding="utf-8"
        )
    )
    readiness = (ROOT / "deploy/scripts/Test-K8sProductionReadiness.ps1").read_text(
        encoding="utf-8"
    )

    assert configmap["data"]["JAVA_API_BASE_URL"] == "http://crypto-api"
    assert configmap["data"]["SYMBOL_MAPPING_API_URL"] == (
        "http://crypto-api/api/internal/symbol-mappings"
    )
    assert "SYMBOL_MAPPING_AUTH_URL" not in configmap["data"]
    assert "SYMBOL_MAPPING_AUTH_USERNAME" not in configmap["data"]
    guard = 'if ($uri ~* "^/api/internal(?:/|$)") {'
    compose_proxy = (ROOT / "docker/nginx/nginx.conf").read_text(encoding="utf-8")
    assert re.search(re.escape(guard) + r"\s*return 404;\s*}", compose_proxy)

    collector_policy = next(
        policy for policy in policies if policy["metadata"]["name"] == "allow-collector"
    )
    api_policy = next(
        policy for policy in policies if policy["metadata"]["name"] == "allow-api-service"
    )
    api_service = yaml.safe_load((K8S_BASE / "api-service.yaml").read_text(encoding="utf-8"))
    api_port = api_service["spec"]["ports"][0]["targetPort"]
    api_ports = [{"protocol": "TCP", "port": api_port}]
    assert api_policy["spec"]["podSelector"] == {
        "matchLabels": api_service["spec"]["selector"]
    }
    assert any(
        {"podSelector": collector_policy["spec"]["podSelector"]} in rule["from"]
        and rule["ports"] == api_ports
        for rule in api_policy["spec"]["ingress"]
    )
    collector_egress = collector_policy["spec"]["egress"]
    assert any(
        {"podSelector": api_policy["spec"]["podSelector"]} in rule.get("to", [])
        and rule["ports"] == api_ports
        for rule in collector_egress
    )
    assert any(
        rule.get("to", [{}])[0].get("ipBlock", {}).get("cidr") == "0.0.0.0/0"
        and {port["port"] for port in rule["ports"]} == {443, 8443, 9443}
        for rule in collector_egress
    )

    assert stage_config["data"]["SPRING_PROFILES_ACTIVE"] == "prod"
    assert stage_config["data"]["ENV"] == "prod"
    assert stage_secret_patch.count("$patch: delete") == 2
    assert all("newTag" not in image and "digest" in image for image in stage["images"])
    assert {
        patch["path"] if isinstance(patch, dict) else patch
        for patch in stage["patches"]
    } >= {
        "configmap-patch.yaml",
        "secret-delete-patch.yaml",
        "collector-hpa-patch.yaml",
        "model-artifacts-pvc-patch.yaml",
        "gateway-patch.yaml",
        "external-mysql-egress-patch.yaml",
        "external-clickhouse-egress-patch.yaml",
        "external-redis-egress-patch.yaml",
        "external-kafka-egress-patch.yaml",
        "external-postgres-egress-patch.yaml",
    }
    prod_patch_paths = {
        patch["path"] if isinstance(patch, dict) else patch for patch in prod["patches"]
    }
    assert {
        "model-artifacts-pvc-patch.yaml",
        "gateway-patch.yaml",
        "external-mysql-egress-patch.yaml",
        "external-clickhouse-egress-patch.yaml",
        "external-redis-egress-patch.yaml",
        "external-kafka-egress-patch.yaml",
        "external-postgres-egress-patch.yaml",
    } <= prod_patch_paths
    for data, prefix in ((stage_config["data"], "STAGE_"),):
        assert data["CLICKHOUSE_HOST"] == f"${{{prefix}CLICKHOUSE_HOST}}"
        assert data["REDIS_HOST"] == f"${{{prefix}REDIS_HOST}}"
        assert (
            data["KAFKA_BOOTSTRAP_SERVERS"] == f"${{{prefix}KAFKA_BOOTSTRAP_SERVERS}}"
        )
        assert data["PG_HOST"] == f"${{{prefix}POSTGRES_HOST}}"
    prod_config = yaml.safe_load(
        (ROOT / "deploy/k8s/overlays/prod/configmap-patch.yaml").read_text(
            encoding="utf-8"
        )
    )["data"]
    assert prod_config["CLICKHOUSE_HOST"] == "${CLICKHOUSE_HOST}"
    assert prod_config["REDIS_HOST"] == "${REDIS_HOST}"
    assert prod_config["KAFKA_BOOTSTRAP_SERVERS"] == "${KAFKA_BOOTSTRAP_SERVERS}"
    assert prod_config["PG_HOST"] == "${POSTGRES_HOST}"
    assert prod_config["KAFKA_BOOTSTRAP_SERVERS"] == "${KAFKA_BOOTSTRAP_SERVERS}"
    assert (
        stage_config["data"]["KAFKA_BOOTSTRAP_SERVERS"]
        == "${STAGE_KAFKA_BOOTSTRAP_SERVERS}"
    )
    trust_component = "../../components/postgres-trust"
    assert trust_component in stage["components"] and trust_component in prod["components"]
    trust_dir = ROOT / "deploy/k8s/components/postgres-trust"
    trust_manifest = yaml.safe_load((trust_dir / "kustomization.yaml").read_text())
    [trust_patch] = trust_manifest["patches"]
    config, *workloads = yaml.safe_load_all((trust_dir / trust_patch["path"]).read_text())
    assert config["kind"] == "ConfigMap" and config["metadata"]["name"] == "crypto-config"
    assert {item["metadata"]["name"] for item in workloads} == {"crypto-api", "crypto-cognition-py"}
    ca_file = PurePosixPath(config["data"]["PGSSLROOTCERT"])
    assert ca_file.is_absolute()
    for workload in workloads:
        assert workload["kind"] == "Deployment"
        spec = workload["spec"]["template"]["spec"]
        [volume] = spec["volumes"]
        [container] = spec["containers"]
        [mount] = container["volumeMounts"]
        assert container["name"] == workload["metadata"]["name"]
        assert mount == {"name": volume["name"], "mountPath": str(ca_file.parent), "readOnly": True}
        assert volume["configMap"] == {
            "name": "crypto-postgres-trust",
            "items": [{"key": "ca.crt", "path": ca_file.name}],
        }
    for data in (stage_config["data"], prod_config):
        assert data["CLICKHOUSE_PORT"] == "8443"
        assert data["CLICKHOUSE_SECURE"] == "true"
        assert data["CLICKHOUSE_HTTP_URL"].startswith("https://")
        assert data["CLICKHOUSE_URL"].startswith("jdbc:clickhouse:https://")
        assert "sslmode=strict" in data["CLICKHOUSE_JDBC_URL"]
        assert data["REDIS_PORT"] == "6380"
        assert data["REDIS_SSL_ENABLED"] == "true"
        assert data["KAFKA_SECURITY_PROTOCOL"] == "SSL"
        assert data["PG_SSLMODE"] == "verify-full"
        jdbc_url = data["COGNITION_CASELIB_DATASOURCE_URL"].removeprefix("jdbc:")
        assert urlsplit(jdbc_url).netloc == f"{data['PG_HOST']}:{data['PG_PORT']}"
        assert parse_qs(urlsplit(jdbc_url).query) == {
            "sslmode": ["verify-full"],
            "sslrootcert": [str(ca_file)],
        }
    for overlay in ("stage", "prod"):
        overlay_dir = ROOT / "deploy/k8s/overlays" / overlay
        assert yaml.safe_load(
            (overlay_dir / "external-clickhouse-egress-patch.yaml").read_text()
        )[0]["value"]["ports"] == [{"protocol": "TCP", "port": 8443}]
        assert yaml.safe_load(
            (overlay_dir / "external-redis-egress-patch.yaml").read_text()
        )[0]["value"]["ports"] == [{"protocol": "TCP", "port": 6380}]
        assert yaml.safe_load(
            (overlay_dir / "external-kafka-egress-patch.yaml").read_text()
        )[0]["value"]["ports"] == [{"protocol": "TCP", "port": 9093}]

    api_application = (
        ROOT / "crypto-api-service/src/main/resources/application.yml"
    ).read_text()
    collector_application = (
        ROOT / "crypto-collector/src/main/resources/application.yml"
    ).read_text()
    sidecar_config = (
        ROOT / "crypto-cognition-py/src/crypto_cognition_sidecar/config.py"
    ).read_text()
    assert "${CLICKHOUSE_JDBC_URL:" in api_application
    assert "enabled: ${REDIS_SSL_ENABLED:false}" in api_application
    assert "security.protocol: ${KAFKA_SECURITY_PROTOCOL:PLAINTEXT}" in api_application
    assert "enabled: ${REDIS_SSL_ENABLED:false}" in collector_application
    assert (
        "security.protocol: ${KAFKA_SECURITY_PROTOCOL:PLAINTEXT}"
        in collector_application
    )
    assert 'scheme = "rediss" if self.redis_ssl_enabled else "redis"' in sidecar_config
    assert "pg_sslmode: Literal[" in sidecar_config
    assert "clickhouse_secure: bool = False" in sidecar_config

    assert "function Test-BoundedIpv4Cidr" in readiness
    assert "between /16 and /32" in readiness
    assert "invalid MySQL DNS hostname" in readiness
    assert "invalid MySQL TCP port" in readiness
    assert "MYSQL_MIGRATION_DEFINER must contain" in readiness
    assert "CLICKHOUSE_HOST" in readiness
    assert "REDIS_HOST" in readiness
    assert "KAFKA_BOOTSTRAP_SERVERS" in readiness
    assert "POSTGRES_HOST" in readiness
    assert readiness.count("EgressCidr") >= 5
    dns_egress = [
        rule
        for policy in policies
        for rule in policy["spec"].get("egress", [])
        if {port["port"] for port in rule.get("ports", [])} == {53}
    ]
    assert len(dns_egress) == 5
    assert all(rule.get("to") for rule in dns_egress)
    assert all(
        rule["to"][0]["namespaceSelector"]["matchLabels"]["kubernetes.io/metadata.name"]
        == "kube-system"
        and rule["to"][0]["podSelector"]["matchLabels"]["k8s-app"] == "kube-dns"
        for rule in dns_egress
    )
    assert "CRYPTO_INGRESS_HOST must be a non-placeholder" in readiness
    assert "MODEL_ARTIFACTS_RWX_STORAGE_CLASS must be an explicit" in readiness

    stage_readiness = (ROOT / "deploy/scripts/Test-K8sStageReadiness.ps1").read_text(
        encoding="utf-8"
    )
    assert "kubectl kustomize" in stage_readiness
    assert "--dry-run=client --validate=strict" in stage_readiness
    assert "stage render contains unresolved placeholders" in stage_readiness
    assert "stage render must not contain Secret resources" in stage_readiness
    assert "GetRelativePath($reportsRoot, $OutputPath)" in stage_readiness
    assert "must be a file under deploy/reports" in stage_readiness
    assert "function Assert-MysqlJdbcUrl" in stage_readiness
    assert "must set exactly one sslMode=VERIFY_IDENTITY" in stage_readiness
    assert "must not disable or weaken TLS authentication" in stage_readiness
    assert "must target the same host, port, and database" in stage_readiness
    assert "-notmatch 'sslMode=VERIFY_IDENTITY'" not in stage_readiness
    stage_tokens = set(
        re.findall(
            r"\$\{[^}]+\}",
            "\n".join(
                path.read_text(encoding="utf-8")
                for path in (ROOT / "deploy/k8s/overlays/stage").glob("*.yaml")
            ),
        )
    )
    assert all(token in stage_readiness for token in stage_tokens)


def test_production_logging_uses_real_structured_json_encoder():
    """手写 pattern 无法可靠转义换行、反斜杠和异常栈，生产日志必须使用结构化编码器。"""
    logback = (
        ROOT
        / "crypto-api-service"
        / "src"
        / "main"
        / "resources"
        / "logback-spring.xml"
    ).read_text(encoding="utf-8")

    assert "org.springframework.boot.logging.logback.StructuredLogEncoder" in logback
    assert "<format>logstash</format>" in logback
    assert 'name="prod"' in logback


def test_mysql_mapped_entities_exist_in_the_schema_source_of_truth():
    """MyBatis 实体不能只有 mock 测试而没有真实建表定义。"""
    java_root = ROOT / "crypto-api-service" / "src" / "main" / "java"
    mysql_schema = (
        ROOT / "docker" / "mysql" / "migrations" / "B20260810_99__baseline_schema.sql"
    ).read_text(encoding="utf-8")
    mapped_tables: dict[str, Path] = {}

    for java_file in java_root.rglob("*.java"):
        match = re.search(
            r'@TableName\((?:value\s*=\s*)?"([^"]+)"',
            java_file.read_text(encoding="utf-8"),
        )
        if match:
            mapped_tables[match.group(1)] = java_file

    missing = [
        f"{table} ({path.relative_to(ROOT)})"
        for table, path in sorted(mapped_tables.items())
        if not re.search(
            rf"CREATE\s+TABLE\s+IF\s+NOT\s+EXISTS\s+`?{re.escape(table)}`?",
            mysql_schema,
            re.IGNORECASE,
        )
    ]

    assert not missing, "MyBatis 实体缺少 MySQL 初始化表：\n" + "\n".join(missing)


def test_long_running_compose_services_restart_after_docker_restart() -> None:
    """N-05：Docker 重启后只有声明了重启策略的容器会回来。

    数据层（kafka、mysql、redis、clickhouse、postgres）曾不声明 restart，Docker Desktop 重启后
    一直停着，API 因依赖不可达崩溃循环、Flink 作业全部 FAILED。一次性初始化服务显式写 "no"。
    """
    services = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    missing = sorted(
        name
        for name, service in services.items()
        if service.get("restart") not in {"unless-stopped", "always", "no"}
    )
    assert missing == []
    for name in ("kafka", "mysql", "redis", "clickhouse", "postgres"):
        assert services[name]["restart"] == "unless-stopped", name


def test_flink_job_secrets_are_not_passed_as_program_arguments():
    """C-10：程序参数会作为 GlobalJobParameters 出现在 Flink /jobs/{id}/config，密钥只能经环境变量传入。"""
    submitter = (ROOT / "docker" / "flink" / "submit-jobs.sh").read_text(
        encoding="utf-8"
    )
    assert "--clickhouse.password" not in submitter
    assert "--diagnose.api.token" not in submitter
    # 作业 main 在提交容器内执行，System.getenv 只看得到导出的变量
    assert re.search(r"^export DQ_DIAGNOSE_API_TOKEN\b", submitter, re.M)
    diagnostic_job = (
        ROOT
        / "crypto-flink-jobs"
        / "src"
        / "main"
        / "java"
        / "com"
        / "crypto"
        / "flink"
        / "job"
        / "DqDiagnosticJob.java"
    ).read_text(encoding="utf-8")
    assert '"DQ_DIAGNOSE_API_TOKEN"' in diagnostic_job


def _pipeline_alert(name: str) -> dict:
    rules = yaml.safe_load(
        (ROOT / "docker/prometheus/rules/pipeline-alerts.yml").read_text(
            encoding="utf-8"
        )
    )
    for group in rules["groups"]:
        for rule in group["rules"]:
            if rule.get("alert") == name:
                return rule
    raise AssertionError(f"pipeline-alerts.yml 缺少告警 {name}")


def test_collector_lag_alert_uses_the_source_label_from_the_published_histogram():
    # TradeEventProcessorTest 通过注册表核对每个来源实际记录的滞后。
    rule = _pipeline_alert("CollectorEventTimeLagHigh")
    assert "sum by (le, source)" in rule["expr"]
    assert "collector_event_time_lag_ms_bucket" in rule["expr"]
    assert "{{ $labels.source }}" in rule["annotations"]["summary"]


def test_dwd_late_event_ratio_alert_uses_the_metric_names_the_flink_job_registers():
    job = (
        ROOT / "crypto-flink-jobs/src/main/java/com/crypto/flink/job/DwdEtlJob.java"
    ).read_text(encoding="utf-8")
    group = re.search(r'DQ_METRIC_GROUP = "([a-z_]+)"', job).group(1)
    late = re.search(r'DQ_METRIC_LATE_EVENT_TOTAL = "([a-z_]+)"', job).group(1)
    total = re.search(r'DQ_METRIC_INPUT_TOTAL = "([a-z_]+)"', job).group(1)
    rule = _pipeline_alert("DwdLateEventRatioHigh")
    prefix = "flink_taskmanager_job_task_operator_"
    assert f"{prefix}{group}_{late}" in rule["expr"]
    assert f"{prefix}{group}_{total}" in rule["expr"]
    assert "> 0.2" in rule["expr"]


def test_compose_runs_java_services_with_an_explicit_profile_at_info_level():
    # 此前 compose 未设置 SPRING_PROFILES_ACTIVE，落到 application.yml 的默认 dev，com.crypto 为 DEBUG：
    # 每条 Redis 价格消息、每笔回测成交都打一行
    compose = yaml.safe_load((ROOT / "docker-compose.yml").read_text(encoding="utf-8"))
    for service in ("crypto-api", "crypto-collector"):
        environment = compose["services"][service]["environment"]
        assert environment.get("SPRING_PROFILES_ACTIVE"), service
        assert environment.get("LOGGING_LEVEL_COM_CRYPTO", "").endswith("INFO}"), (
            service
        )


def test_only_nginx_can_publish_to_a_configurable_host_address():
    services = yaml.safe_load(COMPOSE.read_text(encoding="utf-8"))["services"]
    assert services["crypto-frontend"]["ports"] == [
        "${HOST_BIND_IP:-127.0.0.1}:38000:8080"
    ]
    for name, service in services.items():
        if name != "crypto-frontend":
            assert all(
                port.startswith("127.0.0.1:") for port in service.get("ports", [])
            ), name


def test_ops_diagnosis_archive_alert_is_independent_of_diagnosis_outcomes():
    rule = _pipeline_alert("OpsDiagnosisArchiveDegraded")
    assert rule["expr"] == (
        "sum by (reason) (increase(cognition_ops_archive_degraded_total[15m])) > 0"
    )
    assert rule["labels"]["severity"] == "warning"
    assert "for" not in rule


def test_sidecar_audit_write_failure_alert_reads_the_published_counter():
    # test_llm_call_log_write_failures.py 核对两种写入失败实际产生的日志级别与计数。
    rule = _pipeline_alert("LlmCallAuditWriteFailing")
    assert "cognition_llm_call_log_write_failures_total" in rule["expr"]


def test_concentrated_login_failures_alert_reads_the_published_counter():
    # LoginAttemptLimiterTest 执行记录分支，核对阈值前后实际计数。
    rule = _pipeline_alert("LoginFailuresConcentratedOnOneAccount")
    assert "auth_login_account_failure_alerts_total" in rule["expr"]
