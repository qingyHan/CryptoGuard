from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


def test_compose_defaults_python_sidecar_to_dev_for_local_stack():
    compose = read("docker-compose.yml")

    assert "ENV: ${COGNITION_PY_ENV:-dev}" in compose
    assert "ENV: ${COGNITION_PY_ENV:-prod}" not in compose


def test_compose_requires_postgres_password_authentication():
    compose = read("docker-compose.yml")

    assert (
        "POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}"
        in compose
    )
    assert "POSTGRES_HOST_AUTH_METHOD" not in compose


def test_local_postgres_host_port_is_configurable_and_avoids_default_service_port_collision():
    postgres = yaml.safe_load(read("docker-compose.yml"))["services"]["postgres"]
    script = read("scripts/local-minimal-up.sh")

    assert postgres["ports"] == ["127.0.0.1:${POSTGRES_HOST_PORT:-15432}:5432"]
    assert 'set_env_default POSTGRES_HOST_PORT "15432"' in script


def test_local_minimal_skip_build_requires_all_runtime_jars():
    script = read("scripts/local-minimal-up.sh")

    for artifact in (
        "crypto-api-service/target/crypto-api-service-*.jar",
        "crypto-collector/target/crypto-collector-*.jar",
        "crypto-flink-jobs/target/crypto-flink-jobs-*.jar",
    ):
        assert artifact in script
    assert "SKIP_MAVEN_BUILD=true 但缺少运行产物" in script


def test_complete_local_startup_requires_flink_submission_unless_explicitly_relaxed():
    script = read("scripts/local-minimal-up.sh")
    assert "${STRICT_FLINK_SUBMIT:-true}" in script
    assert "STRICT_FLINK_SUBMIT=false 仅保留前端/API 调试" in script


def test_python_sidecar_image_excludes_local_virtualenv_from_build_context():
    dockerignore = read("crypto-cognition-py/.dockerignore")

    assert ".venv/" in dockerignore
    assert "__pycache__/" in dockerignore


def test_compose_uses_a_single_clickhouse_schema_target_before_consumers_start():
    services = yaml.safe_load(read("docker-compose.yml"))["services"]
    database = services["clickhouse"]["environment"]["CLICKHOUSE_DB"]
    migrator = services["clickhouse-migrator"]
    assert database == "${CLICKHOUSE_DB:-crypto_data}"
    assert all(
        "/docker-entrypoint-initdb.d" not in mount
        for mount in services["clickhouse"]["volumes"]
    )
    assert migrator["build"]["dockerfile"] == "docker/clickhouse/Dockerfile.migrator"
    assert migrator["environment"]["CLICKHOUSE_DB"] == database
    assert (
        migrator["environment"]["CLICKHOUSE_PASSWORD"]
        == "${CLICKHOUSE_PASSWORD:?Set CLICKHOUSE_PASSWORD in .env}"
    )
    for consumer in ("crypto-api", "crypto-cognition-py", "flink-jobmanager"):
        assert (
            services[consumer]["depends_on"]["clickhouse-migrator"]["condition"]
            == "service_completed_successfully"
        )
    for service, variable in (
        ("crypto-api", "CLICKHOUSE_JDBC_URL"),
        ("crypto-collector", "CLICKHOUSE_JDBC_URL"),
        ("flink-job-submitter", "CLICKHOUSE_URL"),
    ):
        assert f"/{database}" in services[service]["environment"][variable]
    assert (
        services["crypto-cognition-py"]["environment"]["CLICKHOUSE_DATABASE"]
        == database
    )
    assert not {
        "CLICKHOUSE_HOST",
        "CLICKHOUSE_PORT",
        "CLICKHOUSE_HTTP_URL",
        "CLICKHOUSE_DATABASE",
    } & (services["crypto-api"]["environment"].keys())
    user = services["clickhouse"]["environment"]["CLICKHOUSE_USER"]
    for service in (
        "clickhouse-migrator",
        "crypto-api",
        "crypto-collector",
        "crypto-cognition-py",
        "flink-job-submitter",
        "flink-taskmanager",
        "flink-taskmanager-2",
    ):
        assert services[service]["environment"]["CLICKHOUSE_USER"] == user


def test_agent_runtime_budget_is_bounded_and_exceeds_java_gateway_timeout():
    compose = read("docker-compose.yml")
    settings = read("crypto-cognition-py/src/crypto_cognition_sidecar/config.py")

    assert "AGENT_MAX_STEPS: ${AGENT_MAX_STEPS:-4}" in compose
    assert "COGNITION_PY_TIMEOUT_MS: ${COGNITION_PY_TIMEOUT_MS:-60000}" in compose
    assert "agent_max_steps: int = Field(default=4, ge=1, le=32)" in settings


def test_paper_trading_persists_the_applied_signal_for_outcome_replay():
    mysql_schema = read("docker/mysql/migrations/B20260810_99__baseline_schema.sql")

    assert "last_signal VARCHAR(16)" in mysql_schema
    assert (
        "sp_add_column_if_missing('paper_trading_position', 'last_signal'"
        in mysql_schema
    )


def test_clickhouse_runtime_uses_the_project_utc_time_contract():
    compose = read("docker-compose.yml")
    clickhouse_service = compose[
        compose.index("  clickhouse:") : compose.index("  clickhouse-migrator:")
    ]

    assert "TZ: UTC" in clickhouse_service
    assert "TZ: Asia/Shanghai" not in clickhouse_service


def test_local_minimal_bootstrap_defaults_are_marked_local_only():
    script = read("scripts/local-minimal-up.sh")

    assert 'set_env_default COGNITION_PY_ENV "dev"' in script
    assert "以下默认值只用于本地启动" in script
    assert 'set_env_default APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD "admin123456"' in script
    assert 'set_env_default LLM_PRIMARY_MODEL "local-placeholder"' in script


def test_readme_documents_production_config_redlines():
    readme = read("Readme.md")

    required_terms = [
        "生产配置红线",
        ".env.example",
        "COGNITION_PY_ENV=prod",
        "admin123456",
        "local-placeholder",
        "POSTGRES_HOST_AUTH_METHOD=trust",
    ]
    missing = [term for term in required_terms if term not in readme]

    assert not missing, (
        "Readme.md must document production config redlines; missing: "
        + ", ".join(missing)
    )


def test_env_example_documents_prod_required_secrets_and_forbidden_defaults():
    env_example = read(".env.example")

    required_terms = [
        "production required secrets",
        "COGNITION_PY_ENV",
        "POSTGRES_PASSWORD",
        "JWT_SECRET",
        "COGNITION_PY_INTERNAL_TOKEN",
        "JAVA_API_INTERNAL_TOKEN",
        "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD",
        "LLM_PRIMARY_BASE_URL",
        "LLM_PRIMARY_MODEL",
        "LLM_PRIMARY_API_KEY",
        "Forbidden in production",
        "admin123456",
        "local-placeholder",
        "POSTGRES_HOST_AUTH_METHOD=trust",
        "changeme",
        "replace_with",
    ]
    missing = [term for term in required_terms if term not in env_example]

    assert not missing, (
        ".env.example must list production secrets and forbidden defaults; missing: "
        + ", ".join(missing)
    )
    assert "JAVA_INTERNAL_TOKEN" not in env_example


def test_k8s_prod_excludes_secrets_and_materializer_declares_p4_runtime_values():
    materializer = read("deploy/scripts/Set-K8sProductionSecrets.ps1")
    prod_overlay = read("deploy/k8s/overlays/prod/kustomization.yaml")
    secret_deletions = read("deploy/k8s/overlays/prod/secret-delete-patch.yaml")

    required_terms = [
        "JWT_SECRET",
        "MYSQL_PASSWORD",
        "CLICKHOUSE_PASSWORD",
        "REDIS_PASSWORD",
        "COGNITION_PY_INTERNAL_TOKEN",
        "JAVA_API_INTERNAL_TOKEN",
        "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD",
        "LLM_PRIMARY_BASE_URL",
        "LLM_PRIMARY_MODEL",
        "LLM_PRIMARY_API_KEY",
    ]
    missing = [term for term in required_terms if term not in materializer]

    assert not missing, (
        "prod Secret materializer must declare runtime values; missing: "
        + ", ".join(missing)
    )
    assert "- path: secret-delete-patch.yaml" in prod_overlay
    assert secret_deletions.count("$patch: delete") == 2
    assert "name: crypto-secrets" in secret_deletions
    assert "name: crypto-migration-secrets" in secret_deletions
    assert not (ROOT / "deploy/k8s/overlays/prod/secret-patch.yaml").exists()
    assert "JAVA_INTERNAL_TOKEN" not in materializer


def test_k8s_secret_template_documents_no_blank_prod_secrets():
    secret_template = read("deploy/k8s/base/secret.yaml")

    required_terms = [
        "Non-production placeholder schema",
        "production overlay deletes this object",
        "out-of-band materializer",
        "COGNITION_PY_INTERNAL_TOKEN",
        "JAVA_API_INTERNAL_TOKEN",
        "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD",
        "COGNITION_LLM_PRIMARY_BASE_URL",
        "COGNITION_LLM_PRIMARY_MODEL",
        "COGNITION_LLM_PRIMARY_KEY",
    ]
    missing = [term for term in required_terms if term not in secret_template]

    assert not missing, (
        "base k8s secret template must document all production secret placeholders; missing: "
        + ", ".join(missing)
    )
    assert "JAVA_INTERNAL_TOKEN" not in secret_template


def test_k8s_prod_overlay_forces_java_prod_profile():
    configmap_patch = read("deploy/k8s/overlays/prod/configmap-patch.yaml")

    assert 'SPRING_PROFILES_ACTIVE: "prod"' in configmap_patch


def test_java_prod_profile_disables_local_scheduler_fallback_by_default():
    production = read("crypto-api-service/src/main/resources/application-prod.yml")

    assert (
        "fallback-local-on-error: ${SCHEDULED_JOB_COORDINATOR_FALLBACK_LOCAL_ON_ERROR:false}"
        in production
    )
