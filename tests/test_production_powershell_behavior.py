from __future__ import annotations

import base64
import json
import os
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "deploy" / "scripts" / "Set-K8sProductionSecrets.ps1"
PWSH = shutil.which("pwsh")

if os.environ.get("CRYPTO_REQUIRE_PWSH") == "1" and PWSH is None:
    raise RuntimeError("CRYPTO_REQUIRE_PWSH=1 but pwsh is unavailable")

pytestmark = pytest.mark.skipif(
    PWSH is None,
    reason="production PowerShell behavior gate requires pwsh",
)

REQUIRED_ENV = {
    "JWT_SECRET": "Q0xhdWRlX3Byb2R1Y3Rpb25fand0XzIwMjZfcmFuZG9tXzAx",
    "MYSQL_APP_PASSWORD": "mysql-app-password-2026",
    "CLICKHOUSE_PASSWORD": "clickhouse-password-2026",
    "REDIS_PASSWORD": "redis-password-2026",
    "POSTGRES_PASSWORD": "postgres-password-2026",
    "COGNITION_PY_INTERNAL_TOKEN": "Q29nbml0aW9uX3B5X2ludGVybmFsX3Rva2VuXzIwMjZfMDE",
    "COGNITION_PRINCIPAL_SIGNING_SECRET": "UHJpbmNpcGFsX3NpZ25pbmdfc2VjcmV0XzIwMjZfMDE",
    "JAVA_API_INTERNAL_TOKEN": "SmF2YV9hcGlfaW50ZXJuYWxfdG9rZW5fMjAyNl8wMl94eXo",
    "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD": "bootstrap-admin-password-2026",
    "LLM_PRIMARY_BASE_URL": "https://llm.test.invalid/v1",
    "LLM_PRIMARY_MODEL": "test-model",
    "LLM_PRIMARY_API_KEY": "llm-provider-key-2026",
    "MYSQL_MIGRATION_USER": "crypto_migrator",
    "MYSQL_MIGRATION_PASSWORD": "mysql-migration-password-2026",
    "ALERT_WEBHOOK_ENABLED": "false",
    "ALERT_EMAIL_ENABLED": "false",
    "ALERT_TELEGRAM_ENABLED": "false",
}

ROTATION_ENV = {
    "JWT_SECRET_ROTATION": "bmV3X2p3dF9yb3RhdGlvbl90b2tlbl8yMDI2XzAxX2FiY2Q",
    "COGNITION_PY_INTERNAL_TOKEN_ROTATION": "bmV3X2NvZ25pdGlvbl9yb3RhdGlvbl8yMDI2XzAyX3h5eg",
    "JAVA_API_INTERNAL_TOKEN_ROTATION": "bmV3X2phdmFfcm90YXRpb25fdG9rZW5fMjAyNl8wM19xcXI",
    "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION": "bmV3X3ByaW5jaXBhbF9yb3RhdGlvbl90b2tlbl8yMDI2XzA0X2FiYw",
}

FAKE_KUBECTL = r"""
from __future__ import annotations

import base64
import json
import os
import sys
from pathlib import Path

state_path = Path(os.environ["FAKE_KUBECTL_STATE"])
log_path = Path(os.environ["FAKE_KUBECTL_LOG"])
state = json.loads(state_path.read_text(encoding="utf-8"))
args = sys.argv[1:]
stdin = sys.stdin.read()
leaked = [
    name for name in os.environ["FAKE_SENSITIVE_NAMES"].split(",")
    if os.environ.get(name)
]
if leaked:
    state["leakedEnvironmentNames"] = sorted(set(state.get("leakedEnvironmentNames", [])) | set(leaked))
    state_path.write_text(json.dumps(state), encoding="utf-8")
with log_path.open("a", encoding="utf-8") as log:
    log.write(json.dumps(args) + "\n")

if args[:2] != ["--context", "prod-context"]:
    print("unexpected context", file=sys.stderr)
    raise SystemExit(2)
args = args[2:]

if args[:3] == ["config", "view", "--minify"]:
    print(state["clusterServer"], end="")
    raise SystemExit(0)

if args[:2] == ["get", "namespace"]:
    print(state["namespaceUid"], end="")
    raise SystemExit(0)

if args[:1] == ["get"] and args[1].startswith("deployment/"):
    name = args[1].removeprefix("deployment/")
    if name in state.get("deployments", []):
        print(f"deployment.apps/{name}", end="")
    raise SystemExit(0)

if args[:3] == ["get", "applications.argoproj.io", "crypto-prod"]:
    application = state.get("application")
    if application is not None:
        print(json.dumps(application), end="")
    raise SystemExit(0)

if args[:3] == ["get", "configmap", "crypto-config"]:
    config = state.get("config")
    if config is None:
        raise SystemExit(0)
    outputs = [value for value in args if value.startswith("jsonpath=")]
    if outputs:
        key = outputs[0].removeprefix("jsonpath={.data.").removesuffix("}")
        print(config[key], end="")
    else:
        print(json.dumps({"apiVersion": "v1", "kind": "ConfigMap", "data": config}), end="")
    raise SystemExit(0)

if args[:2] == ["get", "secret"]:
    if state.get("failSecretRead"):
        print("forbidden", file=sys.stderr)
        raise SystemExit(1)
    name = args[2]
    secret = state["secrets"].get(name)
    if secret is not None:
        print(json.dumps(secret), end="")
    raise SystemExit(0)

if args[:1] == ["create"] and "--dry-run=server" in args:
    payload = json.loads(stdin)
    payload["metadata"]["name"] = payload["metadata"].pop("generateName") + "probe"
    payload["metadata"]["creationTimestamp"] = state["clusterTime"]
    print(json.dumps(payload), end="")
    raise SystemExit(0)

if args[0] in {"create", "replace"}:
    payload = json.loads(stdin)
    name = payload["metadata"]["name"]
    if args[0] == "replace" and name not in state["secrets"]:
        print("not found", file=sys.stderr)
        raise SystemExit(1)
    if args[0] == "replace":
        current_version = state["secrets"][name]["metadata"]["resourceVersion"]
        if state.get("conflictOnReplace") == name:
            current_version = str(int(current_version) + 1)
            state["secrets"][name]["metadata"]["resourceVersion"] = current_version
            state["conflictOnReplace"] = None
            state_path.write_text(json.dumps(state), encoding="utf-8")
        if payload["metadata"].get("resourceVersion") != current_version:
            print("Conflict: object has been modified", file=sys.stderr)
            raise SystemExit(1)
    data = dict(payload.get("data") or {})
    for key, value in (payload.get("stringData") or {}).items():
        data[key] = base64.b64encode(value.encode("utf-8")).decode("ascii")
    if state.get("mutateSecretValue") == name and data:
        data[next(iter(data))] = ""
    mutation = state.get("mutateSecretAnnotation")
    if mutation and mutation.get("name") == name:
        annotations = payload["metadata"].setdefault("annotations", {})
        if mutation.get("value") is None:
            annotations.pop(mutation["key"], None)
        else:
            annotations[mutation["key"]] = mutation["value"]
        state["mutateSecretAnnotation"] = None
    payload.pop("stringData", None)
    payload["data"] = data
    payload["metadata"]["resourceVersion"] = str(
        int(state["secrets"].get(name, {}).get("metadata", {}).get("resourceVersion", "0")) + 1
    )
    state["secrets"][name] = payload
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(f"secret/{name} {args[0]}d")
    raise SystemExit(0)

if args[:2] == ["rollout", "restart"]:
    if state.get("failRolloutRestart"):
        print("restart failed", file=sys.stderr)
        raise SystemExit(1)
    state.setdefault("rollouts", []).append({"action": "restart", "resources": args[2:]})
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print("restarted")
    raise SystemExit(0)

if args[:2] == ["rollout", "status"]:
    if state.get("failRolloutStatus"):
        print("status failed", file=sys.stderr)
        raise SystemExit(1)
    state.setdefault("rollouts", []).append({"action": "status", "resource": args[2]})
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print("rollout complete")
    raise SystemExit(0)

print("unsupported fake kubectl invocation: " + " ".join(args), file=sys.stderr)
raise SystemExit(2)
"""


def _state(*, with_workloads: bool = True) -> dict:
    return {
        "clusterServer": "https://prod.cluster.invalid:6443",
        "namespaceUid": "12345678-1234-4abc-8def-1234567890ab",
        "clusterTime": "2026-08-01T00:00:00Z",
        "config": {
            "ALERT_WEBHOOK_ENABLED": "false",
            "ALERT_EMAIL_ENABLED": "false",
            "ALERT_TELEGRAM_ENABLED": "false",
            "JWT_REFRESH_EXPIRATION": "604800000",
        },
        "secrets": {},
        "deployments": (
            ["crypto-api", "crypto-cognition-py", "crypto-collector"]
            if with_workloads
            else []
        ),
        "rollouts": [],
    }


def _decoded(secret: dict) -> dict[str, str]:
    return {
        key: base64.b64decode(value).decode("utf-8")
        for key, value in secret["data"].items()
    }


def _run(
    tmp_path: Path,
    state: dict,
    *arguments: str,
    extra_env: dict[str, str] | None = None,
):
    state_path = tmp_path / "state.json"
    log_path = tmp_path / "kubectl.log"
    state_path.write_text(json.dumps(state), encoding="utf-8")
    fake_path = tmp_path / "fake_kubectl.py"
    fake_path.write_text(FAKE_KUBECTL, encoding="utf-8")
    if os.name == "nt":
        wrapper = tmp_path / "kubectl.cmd"
        wrapper.write_text(
            '@echo off\r\npython "%FAKE_KUBECTL_SCRIPT%" %*\r\n', encoding="utf-8"
        )
    else:
        wrapper = tmp_path / "kubectl"
        wrapper.write_text(
            '#!/bin/sh\nexec python3 "$FAKE_KUBECTL_SCRIPT" "$@"\n', encoding="utf-8"
        )
        wrapper.chmod(0o700)

    env = os.environ.copy()
    for key in ROTATION_ENV:
        env.pop(key, None)
    env.update(REQUIRED_ENV)
    env.update(
        {
            "PATH": f"{tmp_path}{os.pathsep}{env['PATH']}",
            "FAKE_KUBECTL_SCRIPT": str(fake_path),
            "FAKE_KUBECTL_STATE": str(state_path),
            "FAKE_KUBECTL_LOG": str(log_path),
            "FAKE_SENSITIVE_NAMES": ",".join(
                [key for key in REQUIRED_ENV if not key.startswith("ALERT_")]
                + list(ROTATION_ENV)
                + [
                    "ALERT_WEBHOOK_URL",
                    "ALERT_WEBHOOK_SECRET",
                    "ALERT_EMAIL_PROVIDER_URL",
                    "ALERT_EMAIL_PROVIDER_SECRET",
                    "ALERT_TELEGRAM_BOT_TOKEN",
                    "ALERT_TELEGRAM_CHAT_ID",
                    "PY_SIDECAR_INTERNAL_TOKEN",
                    "PY_SIDECAR_INTERNAL_TOKEN_ROTATION",
                    "COGNITION_LLM_PRIMARY_KEY",
                    "COGNITION_LLM_SECONDARY_KEY",
                    "OPENAI_API_KEY",
                ]
            ),
            "CRYPTO_KUBE_CONTEXT": "prod-context",
            "CRYPTO_EXPECTED_CLUSTER_SERVER": state["clusterServer"],
            "CRYPTO_EXPECTED_NAMESPACE_UID": state["namespaceUid"],
        }
    )
    if extra_env:
        env.update(extra_env)
    result = subprocess.run(
        ["pwsh", "-NoProfile", "-File", str(SCRIPT), *arguments],
        cwd=ROOT,
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )
    return result, json.loads(state_path.read_text(encoding="utf-8")), log_path


def _legacy_argo_secret(name: str, *, manager: str | None = None) -> dict:
    labels = {}
    if manager is not None:
        labels["app.kubernetes.io/managed-by"] = manager
    return {
        "apiVersion": "v1",
        "kind": "Secret",
        "metadata": {
            "name": name,
            "namespace": "crypto",
            "resourceVersion": "1",
            "annotations": {
                "argocd.argoproj.io/tracking-id": f"crypto-prod:/Secret:crypto/{name}"
            },
            "labels": labels,
        },
        "type": "Opaque",
    }


def test_secret_materializer_bootstraps_before_workloads_exist(tmp_path: Path):
    initial = _state(with_workloads=False)
    initial["config"] = None
    applied, state, _ = _run(tmp_path, initial, "-Apply", "-RestartWorkloads")

    assert applied.returncode == 0, applied.stderr
    assert set(state["secrets"]) == {"crypto-secrets", "crypto-migration-secrets"}
    assert state["rollouts"] == []
    assert "no Secret-consuming Deployments exist yet" in applied.stdout


def test_secret_materializer_uses_three_phase_token_rotation(tmp_path: Path):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr

    prepared, state, _ = _run(
        tmp_path,
        state,
        "-PrepareTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=ROTATION_ENV,
    )
    assert prepared.returncode == 0, prepared.stderr
    prepared_values = _decoded(state["secrets"]["crypto-secrets"])
    assert prepared_values["JWT_SECRET"] == REQUIRED_ENV["JWT_SECRET"]
    assert prepared_values["JWT_SECRET_ROTATION"] == ROTATION_ENV["JWT_SECRET_ROTATION"]

    activated_env = {
        "JWT_SECRET": ROTATION_ENV["JWT_SECRET_ROTATION"],
        "COGNITION_PY_INTERNAL_TOKEN": ROTATION_ENV[
            "COGNITION_PY_INTERNAL_TOKEN_ROTATION"
        ],
        "COGNITION_PRINCIPAL_SIGNING_SECRET": ROTATION_ENV[
            "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION"
        ],
        "JAVA_API_INTERNAL_TOKEN": ROTATION_ENV["JAVA_API_INTERNAL_TOKEN_ROTATION"],
        "JWT_SECRET_ROTATION": REQUIRED_ENV["JWT_SECRET"],
        "COGNITION_PY_INTERNAL_TOKEN_ROTATION": REQUIRED_ENV[
            "COGNITION_PY_INTERNAL_TOKEN"
        ],
        "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION": REQUIRED_ENV[
            "COGNITION_PRINCIPAL_SIGNING_SECRET"
        ],
        "JAVA_API_INTERNAL_TOKEN_ROTATION": REQUIRED_ENV["JAVA_API_INTERNAL_TOKEN"],
    }
    activated, state, _ = _run(
        tmp_path,
        state,
        "-ActivateTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=activated_env,
    )
    assert activated.returncode == 0, activated.stderr
    activated_values = _decoded(state["secrets"]["crypto-secrets"])
    assert activated_values["JWT_SECRET"] == ROTATION_ENV["JWT_SECRET_ROTATION"]
    assert activated_values["JWT_SECRET_ROTATION"] == REQUIRED_ENV["JWT_SECRET"]
    activated_annotations = state["secrets"]["crypto-secrets"]["metadata"][
        "annotations"
    ]
    assert activated_annotations["crypto.guard/token-rotation-phase"] == "activated"
    assert (
        int(activated_annotations["crypto.guard/token-rotation-activated-at-epoch-ms"])
        > 0
    )
    assert (
        "crypto.guard/token-rotation-finalized-at-epoch-ms" not in activated_annotations
    )
    state["clusterTime"] = "2026-08-08T00:00:01Z"

    finalized, state, _ = _run(
        tmp_path,
        state,
        "-FinalizeTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            **activated_env,
            "CRYPTO_CONFIRM_TOKEN_RETIREMENT": "I_HAVE_WAITED_FOR_OLD_JWT_TOKENS_TO_EXPIRE",
        },
    )
    assert finalized.returncode == 0, finalized.stderr
    finalized_values = _decoded(state["secrets"]["crypto-secrets"])
    assert finalized_values["JWT_SECRET"] == ROTATION_ENV["JWT_SECRET_ROTATION"]
    assert not set(ROTATION_ENV) & set(finalized_values)


def test_secret_materializer_rejects_ordinary_active_token_mutation(tmp_path: Path):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr
    original_version = state["secrets"]["crypto-secrets"]["metadata"]["resourceVersion"]

    rejected, state, _ = _run(
        tmp_path,
        state,
        "-Apply",
        "-RestartWorkloads",
        extra_env={"JWT_SECRET": ROTATION_ENV["JWT_SECRET_ROTATION"]},
    )

    assert rejected.returncode != 0
    assert "cannot change during ordinary Secret reconciliation" in rejected.stderr
    assert (
        state["secrets"]["crypto-secrets"]["metadata"]["resourceVersion"]
        == original_version
    )
    assert (
        _decoded(state["secrets"]["crypto-secrets"])["JWT_SECRET"]
        == REQUIRED_ENV["JWT_SECRET"]
    )


def test_secret_materializer_normalizes_blank_overlap_keys_as_absent(tmp_path: Path):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr
    for key in ROTATION_ENV:
        state["secrets"]["crypto-secrets"]["data"][key] = ""

    reconciled, state, _ = _run(tmp_path, state, "-Apply", "-RestartWorkloads")

    assert reconciled.returncode == 0, reconciled.stderr
    assert not set(ROTATION_ENV) & set(_decoded(state["secrets"]["crypto-secrets"]))


def test_secret_materializer_fails_closed_on_resource_version_conflict(tmp_path: Path):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr
    rollout_count_before_conflict = len(state["rollouts"])
    state["conflictOnReplace"] = "crypto-secrets"

    rejected, state, _ = _run(
        tmp_path,
        state,
        "-PrepareTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=ROTATION_ENV,
    )

    assert rejected.returncode != 0
    assert "compare-and-swap failed" in rejected.stderr
    assert not set(ROTATION_ENV) & set(_decoded(state["secrets"]["crypto-secrets"]))
    assert len(state["rollouts"]) == rollout_count_before_conflict


def test_secret_materializer_rejects_admission_mutated_rotation_annotations(
    tmp_path: Path,
):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr
    rollout_count = len(state["rollouts"])
    state["mutateSecretAnnotation"] = {
        "name": "crypto-secrets",
        "key": "crypto.guard/token-rotation-phase",
        "value": "unexpected",
    }

    rejected, state, _ = _run(
        tmp_path,
        state,
        "-PrepareTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=ROTATION_ENV,
    )

    assert rejected.returncode != 0
    assert "annotation verification failed" in rejected.stderr
    assert len(state["rollouts"]) == rollout_count


def test_token_rotation_ignores_unrelated_enabled_alert_configuration(tmp_path: Path):
    enabled_state = _state()
    enabled_state["config"]["ALERT_WEBHOOK_ENABLED"] = "true"
    created, state, _ = _run(
        tmp_path,
        enabled_state,
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "ALERT_WEBHOOK_ENABLED": "true",
            "ALERT_WEBHOOK_URL": "https://hooks.test.invalid/crypto",
            "ALERT_WEBHOOK_SECRET": "webhook-secret-2026",
        },
    )
    assert created.returncode == 0, created.stderr

    prepared, state, _ = _run(
        tmp_path,
        state,
        "-PrepareTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=ROTATION_ENV,
    )

    assert prepared.returncode == 0, prepared.stderr
    assert _decoded(state["secrets"]["crypto-secrets"])["ALERT_WEBHOOK_SECRET"] == (
        "webhook-secret-2026"
    )


def test_secret_materializer_preflights_both_secret_owners_before_writing(
    tmp_path: Path,
):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr
    app_version = state["secrets"]["crypto-secrets"]["metadata"]["resourceVersion"]
    migration_version = state["secrets"]["crypto-migration-secrets"]["metadata"][
        "resourceVersion"
    ]
    state["secrets"]["crypto-migration-secrets"]["metadata"]["labels"][
        "app.kubernetes.io/managed-by"
    ] = "Helm"

    rejected, state, _ = _run(tmp_path, state, "-Apply", "-RestartWorkloads")

    assert rejected.returncode != 0
    assert "not owned by crypto-secret-materializer" in rejected.stderr
    assert (
        state["secrets"]["crypto-secrets"]["metadata"]["resourceVersion"] == app_version
    )
    assert (
        state["secrets"]["crypto-migration-secrets"]["metadata"]["resourceVersion"]
        == migration_version
    )


def test_secret_materializer_rotation_phases_resume_after_rollout_failure(
    tmp_path: Path,
):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr

    state["failRolloutStatus"] = True
    prepared, state, _ = _run(
        tmp_path,
        state,
        "-PrepareTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=ROTATION_ENV,
    )
    assert prepared.returncode != 0
    assert (
        state["secrets"]["crypto-secrets"]["metadata"]["annotations"][
            "crypto.guard/token-rotation-phase"
        ]
        == "prepared"
    )
    state["failRolloutStatus"] = False
    prepared_retry, state, _ = _run(
        tmp_path,
        state,
        "-PrepareTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=ROTATION_ENV,
    )
    assert prepared_retry.returncode == 0, prepared_retry.stderr

    activated_env = {
        "JWT_SECRET": ROTATION_ENV["JWT_SECRET_ROTATION"],
        "COGNITION_PY_INTERNAL_TOKEN": ROTATION_ENV[
            "COGNITION_PY_INTERNAL_TOKEN_ROTATION"
        ],
        "COGNITION_PRINCIPAL_SIGNING_SECRET": ROTATION_ENV[
            "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION"
        ],
        "JAVA_API_INTERNAL_TOKEN": ROTATION_ENV["JAVA_API_INTERNAL_TOKEN_ROTATION"],
        "JWT_SECRET_ROTATION": REQUIRED_ENV["JWT_SECRET"],
        "COGNITION_PY_INTERNAL_TOKEN_ROTATION": REQUIRED_ENV[
            "COGNITION_PY_INTERNAL_TOKEN"
        ],
        "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION": REQUIRED_ENV[
            "COGNITION_PRINCIPAL_SIGNING_SECRET"
        ],
        "JAVA_API_INTERNAL_TOKEN_ROTATION": REQUIRED_ENV["JAVA_API_INTERNAL_TOKEN"],
    }
    state["failRolloutStatus"] = True
    activated, state, _ = _run(
        tmp_path,
        state,
        "-ActivateTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=activated_env,
    )
    assert activated.returncode != 0
    failed_activation_annotations = state["secrets"]["crypto-secrets"]["metadata"][
        "annotations"
    ]
    assert (
        failed_activation_annotations["crypto.guard/token-rotation-phase"]
        == "activated"
    )
    assert (
        "crypto.guard/token-rotation-activated-at-epoch-ms"
        not in failed_activation_annotations
    )
    state["failRolloutStatus"] = False
    activated_retry, state, _ = _run(
        tmp_path,
        state,
        "-ActivateTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=activated_env,
    )
    assert activated_retry.returncode == 0, activated_retry.stderr
    retry_annotations = state["secrets"]["crypto-secrets"]["metadata"]["annotations"]
    assert (
        int(retry_annotations["crypto.guard/token-rotation-activated-at-epoch-ms"]) > 0
    )
    state["clusterTime"] = "2026-08-08T00:00:01Z"

    finalize_env = {
        **activated_env,
        "CRYPTO_CONFIRM_TOKEN_RETIREMENT": "I_HAVE_WAITED_FOR_OLD_JWT_TOKENS_TO_EXPIRE",
    }
    state["failRolloutStatus"] = True
    finalized, state, _ = _run(
        tmp_path,
        state,
        "-FinalizeTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=finalize_env,
    )
    assert finalized.returncode != 0
    assert (
        state["secrets"]["crypto-secrets"]["metadata"]["annotations"][
            "crypto.guard/token-rotation-phase"
        ]
        == "finalized"
    )
    state["failRolloutStatus"] = False
    finalized_retry, state, _ = _run(
        tmp_path,
        state,
        "-FinalizeTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=finalize_env,
    )
    assert finalized_retry.returncode == 0, finalized_retry.stderr
    for value in list(ROTATION_ENV.values()) + list(REQUIRED_ENV.values()):
        assert value not in finalized_retry.stdout
        assert value not in finalized_retry.stderr


def test_secret_materializer_rejects_premature_token_finalization(tmp_path: Path):
    created, state, _ = _run(tmp_path, _state(), "-Apply", "-RestartWorkloads")
    assert created.returncode == 0, created.stderr
    prepared, state, _ = _run(
        tmp_path,
        state,
        "-PrepareTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=ROTATION_ENV,
    )
    assert prepared.returncode == 0, prepared.stderr
    activated_env = {
        "JWT_SECRET": ROTATION_ENV["JWT_SECRET_ROTATION"],
        "COGNITION_PY_INTERNAL_TOKEN": ROTATION_ENV[
            "COGNITION_PY_INTERNAL_TOKEN_ROTATION"
        ],
        "COGNITION_PRINCIPAL_SIGNING_SECRET": ROTATION_ENV[
            "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION"
        ],
        "JAVA_API_INTERNAL_TOKEN": ROTATION_ENV["JAVA_API_INTERNAL_TOKEN_ROTATION"],
        "JWT_SECRET_ROTATION": REQUIRED_ENV["JWT_SECRET"],
        "COGNITION_PY_INTERNAL_TOKEN_ROTATION": REQUIRED_ENV[
            "COGNITION_PY_INTERNAL_TOKEN"
        ],
        "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION": REQUIRED_ENV[
            "COGNITION_PRINCIPAL_SIGNING_SECRET"
        ],
        "JAVA_API_INTERNAL_TOKEN_ROTATION": REQUIRED_ENV["JAVA_API_INTERNAL_TOKEN"],
    }
    activated, state, _ = _run(
        tmp_path,
        state,
        "-ActivateTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env=activated_env,
    )
    assert activated.returncode == 0, activated.stderr

    rejected, state, _ = _run(
        tmp_path,
        state,
        "-FinalizeTokenRotation",
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            **activated_env,
            "CRYPTO_CONFIRM_TOKEN_RETIREMENT": "I_HAVE_WAITED_FOR_OLD_JWT_TOKENS_TO_EXPIRE",
        },
    )

    assert rejected.returncode != 0
    assert "maximum refresh-token lifetime" in rejected.stderr
    assert set(ROTATION_ENV) <= set(_decoded(state["secrets"]["crypto-secrets"]))


def test_secret_materializer_rejects_target_config_value_and_rollout_failures(
    tmp_path: Path,
):
    target_failed, target_state, _ = _run(
        tmp_path,
        _state(),
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "CRYPTO_EXPECTED_CLUSTER_SERVER": "https://wrong.cluster.invalid:6443"
        },
    )
    assert target_failed.returncode != 0
    assert target_state["secrets"] == {}

    config_state = _state()
    config_state["config"]["ALERT_WEBHOOK_ENABLED"] = "true"
    config_failed, config_state, _ = _run(
        tmp_path, config_state, "-Apply", "-RestartWorkloads"
    )
    assert config_failed.returncode != 0
    assert "does not match the live crypto-config value" in config_failed.stderr
    assert config_state["secrets"] == {}

    mutation_state = _state()
    mutation_state["mutateSecretValue"] = "crypto-secrets"
    mutation_failed, _, _ = _run(
        tmp_path, mutation_state, "-Apply", "-RestartWorkloads"
    )
    assert mutation_failed.returncode != 0
    assert "value verification failed" in mutation_failed.stderr

    rollout_state = _state()
    rollout_state["failRolloutStatus"] = True
    rollout_failed, _, _ = _run(tmp_path, rollout_state, "-Apply", "-RestartWorkloads")
    assert rollout_failed.returncode != 0
    assert "did not complete its Secret refresh rollout" in rollout_failed.stderr


def test_secret_materializer_limits_takeover_to_paused_argo_resources(tmp_path: Path):
    paused_application = {
        "apiVersion": "argoproj.io/v1alpha1",
        "kind": "Application",
        "spec": {"syncPolicy": {"automated": {"enabled": False, "prune": True}}},
    }
    takeover_state = _state()
    takeover_state["application"] = paused_application
    application_secret = _legacy_argo_secret("crypto-secrets")
    application_secret["data"] = {
        key: base64.b64encode(REQUIRED_ENV[key].encode("utf-8")).decode("ascii")
        for key in (
            "JWT_SECRET",
            "COGNITION_PY_INTERNAL_TOKEN",
            "COGNITION_PRINCIPAL_SIGNING_SECRET",
            "JAVA_API_INTERNAL_TOKEN",
        )
    }
    takeover_state["secrets"] = {
        "crypto-secrets": application_secret,
        "crypto-migration-secrets": _legacy_argo_secret("crypto-migration-secrets"),
    }
    taken_over, state, _ = _run(
        tmp_path,
        takeover_state,
        "-TakeOverExistingSecrets",
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "CRYPTO_CONFIRM_SECRET_HANDOFF": "I_HAVE_PAUSED_ARGO_SECRET_MANAGEMENT"
        },
    )
    assert taken_over.returncode == 0, taken_over.stderr
    assert all(
        secret["metadata"]["labels"]["app.kubernetes.io/managed-by"]
        == "crypto-secret-materializer"
        for secret in state["secrets"].values()
    )

    mutating_state = json.loads(json.dumps(takeover_state))
    mutation_rejected, mutation_state, _ = _run(
        tmp_path,
        mutating_state,
        "-TakeOverExistingSecrets",
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "CRYPTO_CONFIRM_SECRET_HANDOFF": "I_HAVE_PAUSED_ARGO_SECRET_MANAGEMENT",
            "JWT_SECRET": ROTATION_ENV["JWT_SECRET_ROTATION"],
        },
    )
    assert mutation_rejected.returncode != 0
    assert "ownership takeover" in mutation_rejected.stderr
    assert (
        _decoded(mutation_state["secrets"]["crypto-secrets"])["JWT_SECRET"]
        == (REQUIRED_ENV["JWT_SECRET"])
    )

    foreign_state = _state()
    foreign_state["application"] = paused_application
    foreign_state["secrets"]["crypto-secrets"] = _legacy_argo_secret(
        "crypto-secrets", manager="Helm"
    )
    foreign_state["secrets"]["crypto-secrets"]["metadata"]["annotations"] = {}
    foreign_state["secrets"]["crypto-secrets"]["metadata"]["labels"][
        "app.kubernetes.io/instance"
    ] = "crypto-prod"
    rejected, _, _ = _run(
        tmp_path,
        foreign_state,
        "-TakeOverExistingSecrets",
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "CRYPTO_CONFIRM_SECRET_HANDOFF": "I_HAVE_PAUSED_ARGO_SECRET_MANAGEMENT"
        },
    )
    assert rejected.returncode != 0
    assert "not tracked by the exact Argo identity" in rejected.stderr


def test_secret_materializer_does_not_restart_when_clear_target_is_missing(
    tmp_path: Path,
):
    clear_env = {key: "" for key in REQUIRED_ENV}
    clear_env["ALERT_WEBHOOK_ENABLED"] = "false"
    cleared, state, _ = _run(
        tmp_path,
        _state(),
        "-ClearWebhookCredentials",
        "-Apply",
        "-RestartWorkloads",
        extra_env=clear_env,
    )
    assert cleared.returncode == 0, cleared.stderr
    assert state["secrets"] == {}
    assert state["rollouts"] == []


def test_secret_materializer_rejects_malformed_https_urls(tmp_path: Path):
    rejected, state, _ = _run(
        tmp_path,
        _state(),
        "-Apply",
        "-RestartWorkloads",
        extra_env={"ALERT_WEBHOOK_URL": "https://hooks.test.invalid/file name"},
    )

    assert rejected.returncode != 0
    assert "must be a single-line https URL" in rejected.stderr
    assert state["secrets"] == {}
    assert state["rollouts"] == []


def test_secret_materializer_dry_run_reconcile_retain_clear_and_read_failure(
    tmp_path: Path,
):
    dry_run, dry_state, dry_log = _run(tmp_path, _state())
    assert dry_run.returncode == 0, dry_run.stderr
    assert dry_state["secrets"] == {}
    assert not dry_log.exists() or not dry_log.read_text(encoding="utf-8")
    assert all(value not in dry_run.stdout for value in REQUIRED_ENV.values())

    applied, state, _ = _run(
        tmp_path,
        _state(),
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "PY_SIDECAR_INTERNAL_TOKEN": "legacy-sidecar-token-alias",
            "PY_SIDECAR_INTERNAL_TOKEN_ROTATION": "legacy-sidecar-rotation-alias",
            "COGNITION_LLM_PRIMARY_KEY": "legacy-primary-key-alias",
            "COGNITION_LLM_SECONDARY_KEY": "legacy-secondary-key-alias",
            "OPENAI_API_KEY": "legacy-openai-key-alias",
        },
    )
    assert applied.returncode == 0, applied.stderr
    assert "leakedEnvironmentNames" not in state
    app_values = _decoded(state["secrets"]["crypto-secrets"])
    assert app_values["MYSQL_PASSWORD"] == REQUIRED_ENV["MYSQL_APP_PASSWORD"]
    assert "COGNITION_CASELIB_DATASOURCE_PASSWORD" not in app_values
    assert set(_decoded(state["secrets"]["crypto-migration-secrets"])) == {
        "MYSQL_MIGRATION_USER",
        "MYSQL_MIGRATION_PASSWORD",
    }
    assert all(value not in applied.stdout for value in REQUIRED_ENV.values())
    assert {
        entry["resource"] for entry in state["rollouts"] if entry["action"] == "status"
    } == {
        "deployment/crypto-api",
        "deployment/crypto-cognition-py",
        "deployment/crypto-collector",
    }

    state["config"]["ALERT_WEBHOOK_ENABLED"] = "true"
    with_optional, state, _ = _run(
        tmp_path,
        state,
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "ALERT_WEBHOOK_ENABLED": "true",
            "ALERT_WEBHOOK_URL": "https://hooks.test.invalid/crypto",
            "ALERT_WEBHOOK_SECRET": "webhook-secret-2026",
        },
    )
    assert with_optional.returncode == 0, with_optional.stderr
    assert (
        _decoded(state["secrets"]["crypto-secrets"])["ALERT_WEBHOOK_SECRET"]
        == "webhook-secret-2026"
    )

    retained, state, _ = _run(
        tmp_path,
        state,
        "-Apply",
        "-RestartWorkloads",
        extra_env={
            "ALERT_WEBHOOK_ENABLED": "true",
            "ALERT_WEBHOOK_URL": "https://hooks.test.invalid/crypto",
            "ALERT_WEBHOOK_SECRET": "webhook-secret-2026",
        },
    )
    assert retained.returncode == 0, retained.stderr
    assert (
        _decoded(state["secrets"]["crypto-secrets"])["ALERT_WEBHOOK_SECRET"]
        == "webhook-secret-2026"
    )

    clear_env = {key: "" for key in REQUIRED_ENV}
    clear_env["ALERT_WEBHOOK_ENABLED"] = "false"
    state["config"]["ALERT_WEBHOOK_ENABLED"] = "false"
    cleared, state, _ = _run(
        tmp_path,
        state,
        "-ClearWebhookCredentials",
        "-Apply",
        "-RestartWorkloads",
        extra_env=clear_env,
    )
    assert cleared.returncode == 0, cleared.stderr
    cleared_values = _decoded(state["secrets"]["crypto-secrets"])
    assert "ALERT_WEBHOOK_URL" not in cleared_values
    assert "ALERT_WEBHOOK_SECRET" not in cleared_values
    assert cleared_values["JWT_SECRET"] == REQUIRED_ENV["JWT_SECRET"]

    state["failSecretRead"] = True
    failed, failed_state, _ = _run(tmp_path, state, "-Apply", "-RestartWorkloads")
    assert failed.returncode != 0
    assert "absence was not assumed" in failed.stderr
    assert failed_state["secrets"] == state["secrets"]
