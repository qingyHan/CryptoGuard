from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "deploy" / "scripts" / "Test-K8sProductionReadiness.ps1"
PWSH = shutil.which("pwsh")
REVISION = "a" * 40
API_SOURCE_REVISION = "b" * 40
TAG = "refs/tags/crypto-prod-v1.2.3"
DIGESTS = {
    "CRYPTO_API_IMAGE_DIGEST": "sha256:" + "1" * 64,
    "CRYPTO_COLLECTOR_IMAGE_DIGEST": "sha256:" + "2" * 64,
    "CRYPTO_FRONTEND_IMAGE_DIGEST": "sha256:" + "3" * 64,
    "CRYPTO_COGNITION_PY_IMAGE_DIGEST": "sha256:" + "4" * 64,
    "CRYPTO_MYSQL_MIGRATOR_IMAGE_DIGEST": "sha256:" + "5" * 64,
}

if os.environ.get("CRYPTO_REQUIRE_PWSH") == "1" and PWSH is None:
    raise RuntimeError("CRYPTO_REQUIRE_PWSH=1 but pwsh is unavailable")

pytestmark = pytest.mark.skipif(
    PWSH is None,
    reason="production PowerShell behavior gate requires pwsh",
)

OVERLAY_RENDER = """apiVersion: apps/v1
kind: Deployment
metadata:
  name: crypto-api
spec:
  replicas: 1
  strategy:
    type: Recreate
  template:
    spec:
      containers:
        - name: crypto-api
          image: ${CRYPTO_IMAGE_REGISTRY}/crypto-api@${CRYPTO_API_IMAGE_DIGEST}
---
apiVersion: apps/v1
kind: Deployment
metadata:
  name: crypto-collector
spec:
  replicas: 2
  template:
    spec:
      containers:
        - name: crypto-collector
          image: ${CRYPTO_IMAGE_REGISTRY}/crypto-collector@${CRYPTO_COLLECTOR_IMAGE_DIGEST}
---
apiVersion: apps/v1
kind: Deployment
metadata:
  name: crypto-frontend
spec:
  replicas: 3
  template:
    spec:
      containers:
        - image: ${CRYPTO_IMAGE_REGISTRY}/crypto-frontend@${CRYPTO_FRONTEND_IMAGE_DIGEST}
          name: crypto-frontend
---
apiVersion: apps/v1
kind: Deployment
metadata:
  name: crypto-cognition-py
spec:
  replicas: 2
  template:
    spec:
      containers:
        - name: crypto-cognition-py
          image: ${CRYPTO_IMAGE_REGISTRY}/crypto-cognition-py@${CRYPTO_COGNITION_PY_IMAGE_DIGEST}
---
apiVersion: batch/v1
kind: Job
metadata:
  annotations:
    argocd.argoproj.io/hook: Sync
  name: crypto-mysql-migrator
spec:
  template:
    spec:
      containers:
        - args:
            - migrate
          image: ${CRYPTO_IMAGE_REGISTRY}/crypto-mysql-migrator@${CRYPTO_MYSQL_MIGRATOR_IMAGE_DIGEST}
          name: migrator
---
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: crypto-api-hpa
spec:
  scaleTargetRef:
    apiVersion: apps/v1
    kind: Deployment
    name: crypto-api
  minReplicas: 1
  maxReplicas: 1
---
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: crypto-collector-hpa
spec:
  scaleTargetRef:
    apiVersion: apps/v1
    kind: Deployment
    name: crypto-collector
  minReplicas: 2
  maxReplicas: 2
---
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: crypto-frontend-hpa
spec:
  scaleTargetRef:
    apiVersion: apps/v1
    kind: Deployment
    name: crypto-frontend
  minReplicas: 3
  maxReplicas: 6
"""

FAKE_KUBECTL = r"""
from __future__ import annotations

import json
import os
import sys
from pathlib import Path

import yaml

args = sys.argv[1:]
with Path(os.environ["FAKE_KUBECTL_LOG"]).open("a", encoding="utf-8") as log:
    log.write(json.dumps(args) + "\n")

if args[:1] == ["kustomize"]:
    if Path(args[1]).resolve() == Path(os.environ["FAKE_OVERLAY_PATH"]).resolve():
        print(os.environ["FAKE_OVERLAY_RENDER"], end="")
    else:
        application = Path(args[1], "application.yaml")
        if not application.is_file():
            print("missing generated application", file=sys.stderr)
            raise SystemExit(1)
        print(application.read_text(encoding="utf-8"), end="")
    raise SystemExit(0)

if args[:1] == ["apply"]:
    apply_count = 0
    for line in Path(os.environ["FAKE_KUBECTL_LOG"]).read_text(encoding="utf-8").splitlines():
        logged = json.loads(line)
        if logged[:1] == ["apply"]:
            apply_count += 1
    fail_number = os.environ.get("FAKE_FAIL_APPLY_NUMBER", "")
    if fail_number and apply_count == int(fail_number):
        print("injected dry-run failure", file=sys.stderr)
        raise SystemExit(1)
    manifest = Path(args[-1])
    if not manifest.is_file() or "@sha256:" not in manifest.read_text(encoding="utf-8"):
        print("invalid dry-run manifest", file=sys.stderr)
        raise SystemExit(1)
    if "-o" in args and args[args.index("-o") + 1] == "json":
        print(json.dumps({
            "apiVersion": "v1",
            "kind": "List",
            "items": list(yaml.safe_load_all(manifest.read_text(encoding="utf-8"))),
        }))
    else:
        print("dry-run accepted")
    raise SystemExit(0)

print("unsupported fake kubectl invocation: " + " ".join(args), file=sys.stderr)
raise SystemExit(2)
"""

FAKE_GIT = r"""
from __future__ import annotations

import json
import os
import sys
from pathlib import Path

args = sys.argv[1:]
with Path(os.environ["FAKE_GIT_LOG"]).open("a", encoding="utf-8") as log:
    log.write(json.dumps(args) + "\n")

if args[:1] == ["ls-remote"]:
    tag = os.environ["FAKE_RELEASE_TAG"]
    revision = os.environ["FAKE_REMOTE_REVISION"]
    if os.environ["FAKE_TAG_KIND"] == "annotated":
        print("b" * 40 + "\t" + tag)
        print(revision + "\t" + tag + "^{}")
    else:
        print(revision + "\t" + tag)
    raise SystemExit(0)

if len(args) >= 4 and args[0] == "-C" and args[2] == "show":
    selector = args[3]
    path = selector.split(":", 1)[1] if ":" in selector else ""
    if path == "deploy/releases/prod/manifests.yaml":
        print(os.environ["FAKE_COMMITTED_BUNDLE"], end="")
    elif path == "deploy/releases/prod/kustomization.yaml":
        print(
            "apiVersion: kustomize.config.k8s.io/v1beta1\n"
            "kind: Kustomization\n"
            "resources:\n"
            "  - manifests.yaml\n",
            end="",
        )
    elif path == "deploy/gitops/argocd-app.yaml":
        print(Path(os.environ["FAKE_GITOPS_TEMPLATE"]).read_text(encoding="utf-8"), end="")
    else:
        print("unknown committed path", file=sys.stderr)
        raise SystemExit(1)
    raise SystemExit(0)

print("unsupported fake git invocation: " + " ".join(args), file=sys.stderr)
raise SystemExit(2)
"""


def _materialized_render(render: str = OVERLAY_RENDER) -> str:
    replacements = {
        "${CRYPTO_IMAGE_REGISTRY}": "registry.prod.invalid/platform",
        **{f"${{{key}}}": value for key, value in DIGESTS.items()},
    }
    rendered = render
    for token, value in replacements.items():
        rendered = rendered.replace(token, value)
    return rendered.rstrip() + "\n"


def _write_wrapper(tmp_path: Path, command: str, script_env: str) -> None:
    if os.name == "nt":
        wrapper = tmp_path / f"{command}.cmd"
        wrapper.write_text(
            f'@echo off\r\n"%FAKE_READINESS_PYTHON%" "%{script_env}%" %*\r\n',
            encoding="utf-8",
        )
    else:
        wrapper = tmp_path / command
        wrapper.write_text(
            f'#!/bin/sh\nexec "$FAKE_READINESS_PYTHON" "${script_env}" "$@"\n',
            encoding="utf-8",
        )
        wrapper.chmod(0o700)


def _run(
    tmp_path: Path,
    *,
    tag_kind: str = "lightweight",
    remote_revision: str = REVISION,
    release_ref: str = TAG,
    committed_bundle: str | None = None,
    overlay_render: str = OVERLAY_RENDER,
    mysql_egress_cidr: str = "10.20.30.0/24",
    mysql_jdbc_url: str = (
        "jdbc:mysql://mysql.prod.invalid:3306/crypto_analysis?sslMode=VERIFY_IDENTITY"
    ),
    kafka_bootstrap_servers: str = "kafka.prod.invalid:9093",
    api_oci_overrides: dict[str, object] | None = None,
    api_oci_receipt_present: bool = True,
    api_oci_receipt_pin: str | None = None,
):
    overlay = tmp_path / "overlay"
    overlay.mkdir()
    output = tmp_path / "reports"
    kubectl_script = tmp_path / "fake_kubectl.py"
    git_script = tmp_path / "fake_git.py"
    kubectl_script.write_text(FAKE_KUBECTL, encoding="utf-8")
    git_script.write_text(FAKE_GIT, encoding="utf-8")
    _write_wrapper(tmp_path, "kubectl", "FAKE_KUBECTL_SCRIPT")
    _write_wrapper(tmp_path, "git", "FAKE_GIT_SCRIPT")
    receipt = {
        "schema": "cryptoguard.api-oci-release.v1",
        "status": "passed",
        "mode": "raw-clean",
        "releaseIndexDigest": DIGESTS["CRYPTO_API_IMAGE_DIGEST"],
        "sourceRevision": API_SOURCE_REVISION,
        "jarSha256": "6" * 64,
        "archiveSha256": "7" * 64,
        "rawScanSummarySha256": "8" * 64,
        "rawBlockingMatches": 0,
    } | (api_oci_overrides or {})
    receipt_path = tmp_path / "api-oci-release.json"
    receipt_bytes = json.dumps(receipt).encode("utf-8")
    if api_oci_receipt_present:
        receipt_path.write_bytes(receipt_bytes)

    env = os.environ.copy()
    env.update(DIGESTS)
    env.update(
        {
            "PATH": f"{tmp_path}{os.pathsep}{env['PATH']}",
            "FAKE_READINESS_PYTHON": sys.executable,
            "CRYPTO_IMAGE_REGISTRY": "registry.prod.invalid/platform",
            "CRYPTO_GIT_REPO_URL": "https://git.prod.invalid/platform/crypto.git",
            "CRYPTO_GIT_REVISION": REVISION,
            "CRYPTO_GIT_RELEASE_REF": release_ref,
            "CRYPTO_API_OCI_RELEASE_RECEIPT": str(receipt_path) if api_oci_receipt_present else "",
            "CRYPTO_API_OCI_RELEASE_RECEIPT_SHA256": (
                hashlib.sha256(receipt_bytes).hexdigest() if api_oci_receipt_pin is None else api_oci_receipt_pin
            ),
            "MYSQL_JDBC_URL": mysql_jdbc_url,
            "FLYWAY_URL": mysql_jdbc_url,
            "CORS_ALLOWED_ORIGINS": "https://crypto.prod.invalid",
            "COLLECTOR_CORS_ALLOWED_ORIGINS": "https://collector.prod.invalid",
            "MYSQL_USE_SSL": "true",
            "MYSQL_EGRESS_CIDR": mysql_egress_cidr,
            "MYSQL_MIGRATION_USER": "migration_runner",
            "MYSQL_MIGRATION_DEFINER": "migration_runner@%",
            "CLICKHOUSE_HOST": "clickhouse.prod.invalid",
            "CLICKHOUSE_EGRESS_CIDR": "10.21.0.0/24",
            "REDIS_HOST": "redis.prod.invalid",
            "REDIS_EGRESS_CIDR": "10.22.0.0/24",
            "KAFKA_BOOTSTRAP_SERVERS": kafka_bootstrap_servers,
            "KAFKA_EGRESS_CIDR": "10.23.0.0/24",
            "POSTGRES_HOST": "postgres.prod.invalid",
            "POSTGRES_EGRESS_CIDR": "10.24.0.0/24",
            "CRYPTO_INGRESS_HOST": "crypto.prod.invalid",
            "MODEL_ARTIFACTS_RWX_STORAGE_CLASS": "prod-rwx",
            "FAKE_KUBECTL_SCRIPT": str(kubectl_script),
            "FAKE_GIT_SCRIPT": str(git_script),
            "FAKE_KUBECTL_LOG": str(tmp_path / "kubectl.log"),
            "FAKE_GIT_LOG": str(tmp_path / "git.log"),
            "FAKE_OVERLAY_PATH": str(overlay),
            "FAKE_OVERLAY_RENDER": overlay_render,
            "FAKE_COMMITTED_BUNDLE": (
                _materialized_render(overlay_render)
                if committed_bundle is None
                else committed_bundle
            ),
            "FAKE_GITOPS_TEMPLATE": str(ROOT / "deploy" / "gitops" / "argocd-app.yaml"),
            "FAKE_RELEASE_TAG": TAG,
            "FAKE_REMOTE_REVISION": remote_revision,
            "FAKE_TAG_KIND": tag_kind,
        }
    )
    result = subprocess.run(
        [
            "pwsh",
            "-NoProfile",
            "-File",
            str(SCRIPT),
            "-OverlayPath",
            str(overlay),
            "-OutputDir",
            str(output),
        ],
        cwd=ROOT,
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )
    reports = sorted(output.glob("k8s-production-readiness-*.json"))
    report = (
        json.loads(reports[-1].read_text(encoding="utf-8-sig")) if reports else None
    )
    return result, report, output


@pytest.mark.parametrize("tag_kind", ["lightweight", "annotated"])
def test_readiness_accepts_release_tag_forms_that_resolve_to_exact_commit(
    tmp_path: Path, tag_kind: str
):
    result, report, output = _run(tmp_path, tag_kind=tag_kind)

    assert result.returncode == 0, result.stderr or result.stdout
    assert report["success"] is True
    assert report["inputs"]["GitRevision"] == REVISION
    assert report["apiOciRelease"]["sourceRevision"] == API_SOURCE_REVISION
    assert report["apiOciRelease"]["mode"] == "raw-clean"
    applications = list(output.glob("argocd-application-*.yaml"))
    assert len(applications) == 1
    application = applications[0].read_text(encoding="utf-8")
    assert f"targetRevision: {REVISION}" in application
    assert "path: deploy/releases/prod" in application


def test_readiness_accepts_receipt_for_approved_applicability(tmp_path: Path):
    result, report, output = _run(tmp_path, api_oci_overrides={
        "mode": "artifact-review", "rawBlockingMatches": 12, "reviewSha256": "9" * 64,
    })

    assert result.returncode == 0, result.stderr or result.stdout
    assert report["apiOciRelease"] == {
        "sha256": hashlib.sha256((tmp_path / "api-oci-release.json").read_bytes()).hexdigest(),
        "releaseIndexDigest": DIGESTS["CRYPTO_API_IMAGE_DIGEST"],
        "sourceRevision": API_SOURCE_REVISION,
        "mode": "artifact-review",
    }
    assert len(list(output.glob("argocd-application-*.yaml"))) == 1


@pytest.mark.parametrize(("inputs", "failure"), [
    ({"api_oci_receipt_present": False}, "independently approved SHA-256"),
    ({"api_oci_receipt_pin": ""}, "independently approved SHA-256"),
    ({"api_oci_receipt_pin": "0" * 64}, "does not match the approved SHA-256"),
    ({"api_oci_overrides": {"status": "pending"}}, "does not record release approval"),
    ({"api_oci_overrides": {"releaseIndexDigest": "sha256:" + "0" * 64}}, "must match CRYPTO_API_IMAGE_DIGEST"),
    ({"api_oci_overrides": {"mode": "artifact-review", "rawBlockingMatches": 2}}, "mode does not match"),
])
def test_readiness_requires_bound_api_oci_receipt(tmp_path: Path, inputs, failure):
    result, report, output = _run(tmp_path, **inputs)

    assert result.returncode != 0
    assert report["success"] is False
    assert report["apiOciRelease"] is None
    assert any(failure in diagnostic for diagnostic in report["failures"])
    assert not list(output.glob("argocd-application-*.yaml"))
    assert not (tmp_path / "git.log").exists()
    assert not (tmp_path / "kubectl.log").exists()


def test_readiness_rejects_remote_tag_commit_mismatch(tmp_path: Path):
    result, report, output = _run(tmp_path, remote_revision="c" * 40)

    assert result.returncode != 0
    assert report["success"] is False
    assert any(
        "must equal the commit selected" in failure for failure in report["failures"]
    )
    assert not list(output.glob("argocd-application-*.yaml"))


def test_readiness_rejects_committed_bundle_that_differs_from_verified_render(
    tmp_path: Path,
):
    result, report, output = _run(
        tmp_path,
        committed_bundle=_materialized_render().replace(
            "crypto-api", "crypto-api-stale", 1
        ),
    )

    assert result.returncode != 0
    assert report["success"] is False
    assert any(
        "bundle differs from the verified render" in failure
        for failure in report["failures"]
    )
    assert not list(output.glob("argocd-application-*.yaml"))


def test_readiness_rejects_non_release_ref_before_git_handoff(tmp_path: Path):
    result, report, output = _run(tmp_path, release_ref="refs/heads/main")

    assert result.returncode != 0
    assert report["success"] is False
    assert any(
        "explicit refs/tags/crypto-prod" in failure for failure in report["failures"]
    )
    assert not (tmp_path / "git.log").exists()
    assert not list(output.glob("argocd-application-*.yaml"))


@pytest.mark.parametrize(
    "cidr",
    [
        "999.20.30.0/24",
        "1.2.3.4/0",
        "10.20.30.5/24",
        "10.20.30.0/33",
        "0.0.0.0/1",
        "10.0.0.0/15",
    ],
)
def test_readiness_rejects_invalid_or_unbounded_mysql_egress_cidr(
    tmp_path: Path, cidr: str
):
    result, report, output = _run(tmp_path, mysql_egress_cidr=cidr)

    assert result.returncode != 0
    assert report["success"] is False
    assert any("between /16 and /32" in failure for failure in report["failures"])
    assert not (tmp_path / "git.log").exists()
    assert not list(output.glob("argocd-application-*.yaml"))


def test_readiness_rejects_invalid_mysql_hostname_or_port(tmp_path: Path):
    invalid_urls = [
        "jdbc:mysql://bad host:3306/crypto_analysis?sslMode=VERIFY_IDENTITY",
        "jdbc:mysql://mysql.prod.invalid:0/crypto_analysis?sslMode=VERIFY_IDENTITY",
        "jdbc:mysql://mysql.prod.invalid:65536/crypto_analysis?sslMode=VERIFY_IDENTITY",
        "jdbc:mysql://mysql.prod.invalid:99999999999999999999/crypto_analysis?sslMode=VERIFY_IDENTITY",
        "jdbc:mysql://mysql.prod.invalid:3307/crypto_analysis?sslMode=VERIFY_IDENTITY",
    ]

    for index, jdbc_url in enumerate(invalid_urls):
        case_path = tmp_path / str(index)
        case_path.mkdir()
        result, report, output = _run(case_path, mysql_jdbc_url=jdbc_url)

        assert result.returncode != 0
        assert report["success"] is False
        assert any(
            "invalid MySQL DNS hostname" in failure
            or "invalid MySQL TCP port" in failure
            or "must use MySQL TCP port 3306" in failure
            for failure in report["failures"]
        )
        assert not (case_path / "git.log").exists()
        assert not list(output.glob("argocd-application-*.yaml"))


def test_readiness_rejects_plaintext_kafka_port(tmp_path: Path):
    result, report, output = _run(
        tmp_path, kafka_bootstrap_servers="kafka.prod.invalid:9092"
    )

    assert result.returncode != 0
    assert report["success"] is False
    assert any("TLS port 9093" in failure for failure in report["failures"])
    assert not list(output.glob("argocd-application-*.yaml"))


def test_readiness_rejects_missing_required_hpa(tmp_path: Path):
    render = OVERLAY_RENDER.rsplit("---\napiVersion: autoscaling/v2", 1)[0]
    result, report, _ = _run(tmp_path, overlay_render=render)

    assert result.returncode != 0
    assert report["success"] is False
    assert any("HPA set differs" in failure for failure in report["failures"])


def test_readiness_rejects_deployment_replicas_outside_hpa_bounds(tmp_path: Path):
    render = OVERLAY_RENDER.replace(
        "name: crypto-frontend\nspec:\n  replicas: 3",
        "name: crypto-frontend\nspec:\n  replicas: 2",
        1,
    )
    result, report, _ = _run(tmp_path, overlay_render=render)

    assert result.returncode != 0
    assert report["success"] is False
    assert any("replicas must be within" in failure for failure in report["failures"])


@pytest.mark.parametrize(
    ("original", "changed", "message"),
    [
        ("    type: Recreate", "    type: RollingUpdate", "one replica and Recreate"),
        (
            "  replicas: 1\n  strategy:",
            "  replicas: 2\n  strategy:",
            "one replica and Recreate",
        ),
        (
            "    name: crypto-api\n  minReplicas: 1\n  maxReplicas: 1",
            "    name: crypto-api\n  minReplicas: 1\n  maxReplicas: 2",
            "minReplicas and maxReplicas both equal to 1",
        ),
    ],
)
def test_readiness_rejects_overlapping_api_release(
    tmp_path: Path, original: str, changed: str, message: str
) -> None:
    assert OVERLAY_RENDER.count(original) == 1
    result, report, _ = _run(tmp_path, overlay_render=OVERLAY_RENDER.replace(original, changed))

    assert result.returncode != 0
    assert report["success"] is False
    assert any(message in failure for failure in report["failures"])


def test_readiness_rejects_swapped_workload_digests(tmp_path: Path):
    render = (
        OVERLAY_RENDER.replace("${CRYPTO_API_IMAGE_DIGEST}", "${SWAP_DIGEST}", 1)
        .replace("${CRYPTO_COLLECTOR_IMAGE_DIGEST}", "${CRYPTO_API_IMAGE_DIGEST}", 1)
        .replace("${SWAP_DIGEST}", "${CRYPTO_COLLECTOR_IMAGE_DIGEST}", 1)
    )
    result, report, _ = _run(tmp_path, overlay_render=render)

    assert result.returncode != 0
    assert report["success"] is False
    assert any("assigned immutable image" in failure for failure in report["failures"])


def test_readiness_rejects_extra_container_with_image_as_first_field(tmp_path: Path):
    render = OVERLAY_RENDER.replace(
        "          name: crypto-frontend",
        "          name: crypto-frontend\n"
        "        - image: registry.prod.invalid/platform/unexpected:1\n"
        "          name: unexpected",
        1,
    )
    result, report, _ = _run(tmp_path, overlay_render=render)

    assert result.returncode != 0
    assert report["success"] is False
    assert any("image set differs" in failure for failure in report["failures"])


def test_readiness_rejects_extra_init_container_in_flow_yaml(tmp_path: Path):
    render = OVERLAY_RENDER.replace(
        "      containers:",
        "      initContainers: [{name: unexpected, image: registry.prod.invalid/platform/unexpected:1}]\n"
        "      containers:",
        1,
    )
    result, report, _ = _run(tmp_path, overlay_render=render)

    assert result.returncode != 0
    assert report["success"] is False
    assert any("image set differs" in failure for failure in report["failures"])


def test_readiness_rejects_unresolved_template_input(tmp_path: Path):
    render = OVERLAY_RENDER.replace(
        "${CRYPTO_API_IMAGE_DIGEST}", "${UNRESOLVED_IMAGE_DIGEST}", 1
    )
    result, report, _ = _run(tmp_path, overlay_render=render)

    assert result.returncode != 0
    assert report["success"] is False
    assert any("unresolved placeholders" in failure for failure in report["failures"])


def _run_materialize(tmp_path: Path, *, fail_apply_number: str = ""):
    repo = tmp_path / "repo"
    script = repo / "deploy" / "scripts" / SCRIPT.name
    script.parent.mkdir(parents=True)
    shutil.copy2(SCRIPT, script)
    overlay = repo / "overlay"
    overlay.mkdir()
    output = repo / "reports"
    bundle = repo / "deploy" / "releases" / "prod" / "manifests.yaml"
    bundle.parent.mkdir(parents=True, exist_ok=True)

    kubectl_script = tmp_path / "fake_kubectl.py"
    kubectl_script.write_text(FAKE_KUBECTL, encoding="utf-8")
    _write_wrapper(tmp_path, "kubectl", "FAKE_KUBECTL_SCRIPT")

    env = os.environ.copy()
    env.update(DIGESTS)
    env.update(
        {
            "PATH": f"{tmp_path}{os.pathsep}{env['PATH']}",
            "FAKE_READINESS_PYTHON": sys.executable,
            "CRYPTO_IMAGE_REGISTRY": "registry.prod.invalid/platform",
            "MYSQL_JDBC_URL": (
                "jdbc:mysql://mysql.prod.invalid:3306/crypto_analysis?sslMode=VERIFY_IDENTITY"
            ),
            "FLYWAY_URL": (
                "jdbc:mysql://mysql.prod.invalid:3306/crypto_analysis?sslMode=VERIFY_IDENTITY"
            ),
            "CORS_ALLOWED_ORIGINS": "https://crypto.prod.invalid",
            "COLLECTOR_CORS_ALLOWED_ORIGINS": "https://collector.prod.invalid",
            "MYSQL_USE_SSL": "true",
            "MYSQL_EGRESS_CIDR": "10.20.30.0/24",
            "MYSQL_MIGRATION_USER": "migration_runner",
            "MYSQL_MIGRATION_DEFINER": "migration_runner@%",
            "CLICKHOUSE_HOST": "clickhouse.prod.invalid",
            "CLICKHOUSE_EGRESS_CIDR": "10.21.0.0/24",
            "REDIS_HOST": "redis.prod.invalid",
            "REDIS_EGRESS_CIDR": "10.22.0.0/24",
            "KAFKA_BOOTSTRAP_SERVERS": "kafka.prod.invalid:9093",
            "KAFKA_EGRESS_CIDR": "10.23.0.0/24",
            "POSTGRES_HOST": "postgres.prod.invalid",
            "POSTGRES_EGRESS_CIDR": "10.24.0.0/24",
            "CRYPTO_INGRESS_HOST": "crypto.prod.invalid",
            "MODEL_ARTIFACTS_RWX_STORAGE_CLASS": "prod-rwx",
            "FAKE_KUBECTL_SCRIPT": str(kubectl_script),
            "FAKE_KUBECTL_LOG": str(tmp_path / "kubectl.log"),
            "FAKE_OVERLAY_PATH": str(overlay),
            "FAKE_OVERLAY_RENDER": OVERLAY_RENDER,
            "FAKE_FAIL_APPLY_NUMBER": fail_apply_number,
        }
    )
    result = subprocess.run(
        [
            "pwsh",
            "-NoProfile",
            "-File",
            str(script),
            "-OverlayPath",
            str(overlay),
            "-OutputDir",
            str(output),
            "-MaterializeOnly",
        ],
        cwd=repo,
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )
    reports = sorted(output.glob("k8s-production-readiness-*.json"))
    report = (
        json.loads(reports[-1].read_text(encoding="utf-8-sig")) if reports else None
    )
    return result, report, bundle


def test_materialize_only_persists_exact_validated_bytes_and_cleans_temporary_files(
    tmp_path: Path,
):
    result, report, bundle = _run_materialize(tmp_path)

    assert result.returncode == 0, result.stderr or result.stdout
    assert report["success"] is True
    assert bundle.read_text(encoding="utf-8") == _materialized_render()
    assert not list(bundle.parent.glob("manifests.yaml.*.tmp"))
    assert not (bundle.parent / "manifests.yaml.lock").exists()
    calls = [
        json.loads(line)
        for line in (tmp_path / "kubectl.log").read_text(encoding="utf-8").splitlines()
    ]
    assert sum(call[:1] == ["apply"] for call in calls) == 2


def test_materialize_only_does_not_replace_bundle_when_persisted_validation_fails(
    tmp_path: Path,
):
    expected_old_bundle = "previous reviewed bundle\n"
    bundle = tmp_path / "repo" / "deploy" / "releases" / "prod" / "manifests.yaml"
    bundle.parent.mkdir(parents=True, exist_ok=True)
    bundle.write_text(expected_old_bundle, encoding="utf-8")

    result, report, resulting_bundle = _run_materialize(tmp_path, fail_apply_number="2")

    assert result.returncode != 0
    assert report["success"] is False
    assert resulting_bundle.read_text(encoding="utf-8") == expected_old_bundle
    assert not list(resulting_bundle.parent.glob("manifests.yaml.*.tmp"))
    assert not (resulting_bundle.parent / "manifests.yaml.lock").exists()
