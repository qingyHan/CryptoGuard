"""平台与 Sidecar 环境模板的边界和唯一性契约。"""

from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
PLATFORM_ENV = ROOT / ".env.example"
SIDECAR_ENV = ROOT / "crypto-cognition-py" / ".env.example"
COMPOSE = ROOT / "docker-compose.yml"


def _declared_keys(path: Path) -> list[str]:
    keys: list[str] = []
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        keys.append(line.split("=", maxsplit=1)[0].strip())
    return keys


def test_environment_templates_do_not_repeat_keys():
    for path in (PLATFORM_ENV, SIDECAR_ENV):
        keys = _declared_keys(path)
        duplicates = sorted({key for key in keys if keys.count(key) > 1})
        assert not duplicates, f"{path} 存在重复环境变量: {duplicates}"


def test_environment_template_ownership_and_compose_mapping_are_documented():
    platform_text = PLATFORM_ENV.read_text(encoding="utf-8")
    sidecar_text = SIDECAR_ENV.read_text(encoding="utf-8")
    compose_text = COMPOSE.read_text(encoding="utf-8")

    assert "平台/Compose 输入模板" in platform_text
    assert "只供 Sidecar 独立启动" in sidecar_text
    assert "COGNITION_LLM_PRIMARY_BASE_URL: ${LLM_PRIMARY_BASE_URL" in compose_text
    assert "COGNITION_LLM_PRIMARY_MODEL: ${LLM_PRIMARY_MODEL" in compose_text
    assert "COGNITION_LLM_PRIMARY_KEY: ${LLM_PRIMARY_API_KEY" in compose_text


def test_alert_notification_configuration_is_mapped_to_compose_and_kubernetes():
    platform_text = PLATFORM_ENV.read_text(encoding="utf-8")
    compose_text = COMPOSE.read_text(encoding="utf-8")
    configmap_text = (ROOT / "deploy/k8s/base/configmap.yaml").read_text(
        encoding="utf-8"
    )
    secret_text = (ROOT / "deploy/k8s/base/secret.yaml").read_text(encoding="utf-8")
    materializer_text = (
        ROOT / "deploy/scripts/Set-K8sProductionSecrets.ps1"
    ).read_text(encoding="utf-8")
    prod_secret_deletions = (
        ROOT / "deploy/k8s/overlays/prod/secret-delete-patch.yaml"
    ).read_text(encoding="utf-8")

    non_secret_keys = {
        "ALERT_NOTIFICATION_RETRY_ENABLED",
        "ALERT_NOTIFICATION_DIGEST_ENABLED",
        "ALERT_NOTIFICATION_DIGEST_CANDIDATE_LIMIT",
        "ALERT_NOTIFICATION_DIGEST_RETRY_LIMIT",
        "ALERT_NOTIFICATION_DIGEST_TOP_SYMBOL_LIMIT",
        "ALERT_WEBHOOK_ENABLED",
        "ALERT_EMAIL_ENABLED",
        "ALERT_TELEGRAM_ENABLED",
        "ALERT_TELEGRAM_API_BASE_URL",
    }
    secret_keys = {
        "ALERT_WEBHOOK_URL",
        "ALERT_WEBHOOK_SECRET",
        "ALERT_EMAIL_PROVIDER_URL",
        "ALERT_EMAIL_PROVIDER_SECRET",
        "ALERT_TELEGRAM_BOT_TOKEN",
        "ALERT_TELEGRAM_CHAT_ID",
    }

    for key in non_secret_keys | secret_keys:
        assert f"{key}=" in platform_text, f"根环境模板缺少 {key}"
        assert f"{key}: ${{{key}" in compose_text, f"Compose 未映射 {key}"
    for key in non_secret_keys:
        assert f"{key}:" in configmap_text, f"Kubernetes ConfigMap 缺少 {key}"
    for key in secret_keys:
        assert f"{key}:" in secret_text, f"Kubernetes Secret 模板缺少 {key}"
        assert key in materializer_text, f"生产 Secret materializer 缺少 {key}"

    assert prod_secret_deletions.count("$patch: delete") == 2
    assert "name: crypto-secrets" in prod_secret_deletions
    assert not (ROOT / "deploy/k8s/overlays/prod/secret-patch.yaml").exists()

    assert "ALERT_NOTIFICATION_DIGEST_CRON=" in platform_text
    assert (
        'ALERT_NOTIFICATION_DIGEST_CRON: "${ALERT_NOTIFICATION_DIGEST_CRON'
        in compose_text
    )
    assert "ALERT_NOTIFICATION_DIGEST_CRON:" in configmap_text


def test_depth_liquidity_switch_is_explicitly_fail_closed_in_kubernetes_baseline():
    configmap_text = (ROOT / "deploy/k8s/base/configmap.yaml").read_text(
        encoding="utf-8"
    )

    assert 'COLLECTOR_DEPTH_ENABLED: "false"' in configmap_text
    assert 'FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB: "false"' in configmap_text
    assert 'RELEASE_GATE_DEPTH_LIQUIDITY_REQUIRED: "false"' in configmap_text
    assert "Kubernetes 基线未部署 Flink runtime" in configmap_text
