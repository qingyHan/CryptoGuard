from __future__ import annotations

import re
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[1]


def test_api_image_packages_controlled_trainer_and_locked_runtime() -> None:
    dockerfile = (ROOT / "crypto-api-service" / "Dockerfile").read_text(
        encoding="utf-8"
    )
    lock = (ROOT / "tools" / "model" / "requirements-runtime.lock").read_text(
        encoding="utf-8"
    )

    assert "COPY tools/model/requirements-runtime.lock" in dockerfile
    assert "--require-hashes --only-binary=:all:" in dockerfile
    assert "python3 -m pip check" in dockerfile
    assert (
        "COPY --chown=appuser:appgroup tools/model/train_signal_model.py" in dockerfile
    )
    assert "tools/model/generate_signal_model.py" in dockerfile
    assert "COPY --from=java-runtime /opt/java/openjdk /opt/java/openjdk" in dockerfile
    assert (
        "CRYPTO_MODEL_TRAINING_PYTHON_EXECUTABLE=/usr/local/bin/python3" in dockerfile
    )
    assert "CRYPTO_MODEL_TRAINING_ENABLED=false" in dockerfile
    assert "RUN java -version >/dev/null 2>&1" in dockerfile
    assert "python3 /app/tools/model/train_signal_model.py --help" in dockerfile
    python_base = re.search(
        r"^FROM python:3\.12\.\d+-slim-bookworm@sha256:[a-f0-9]{64} AS model-training-runtime$",
        dockerfile,
        re.MULTILINE,
    )
    assert python_base is not None
    targets = re.findall(r"^FROM .+ AS ([\w-]+)$", dockerfile, re.MULTILINE)
    assert targets[-1] == "api-runtime"

    requirements = lock.replace("\\\n", "").splitlines()
    entries = [line for line in requirements if line.strip() and not line.startswith("#")]
    assert entries
    assert all(
        re.fullmatch(r"[\w-]+==[\w.]+(?:\s+--hash=sha256:[a-f0-9]{64})+", line)
        for line in entries
    )


def test_api_image_context_includes_the_packaged_api_jar() -> None:
    dockerignore = (ROOT / ".dockerignore").read_text(encoding="utf-8")

    assert "**/target/" in dockerignore
    assert "!crypto-api-service/target/" in dockerignore
    assert "!crypto-api-service/target/crypto-api-service-*.jar" in dockerignore


def test_compose_uses_repository_context_and_writable_artifact_volume() -> None:
    compose = yaml.safe_load((ROOT / "docker-compose.yml").read_text(encoding="utf-8"))
    api = compose["services"]["crypto-api"]

    assert api["build"] == {
        "context": ".",
        "dockerfile": "crypto-api-service/Dockerfile",
        "target": "${CRYPTO_API_IMAGE_TARGET:-api-runtime}",
    }
    assert api["environment"]["CLICKHOUSE_JDBC_URL"] == (
        "jdbc:clickhouse://clickhouse:8123/${CLICKHOUSE_DB:-crypto_data}?serverTimezone=UTC"
    )
    assert api["environment"]["CRYPTO_MODEL_TRAINING_ENABLED"].endswith(":-false}")
    assert (
        api["environment"]["CRYPTO_MODEL_TRAINING_PYTHON_EXECUTABLE"]
        == "${CRYPTO_MODEL_TRAINING_PYTHON_EXECUTABLE:-/usr/local/bin/python3}"
    )
    assert (
        api["environment"]["CRYPTO_MODEL_TRAINING_ARTIFACT_ROOT"]
        == "var/model-training"
    )
    dockerfile = (ROOT / "crypto-api-service" / "Dockerfile").read_text(
        encoding="utf-8"
    )
    assert 'JAVA_OPTS="-Xms512m -Xmx1280m' in dockerfile
    assert "-Xmx2048m" not in dockerfile
    assert "-Xmx1280m" in api["environment"]["JAVA_OPTS"]
    assert api["environment"]["CRYPTO_MODEL_TRAINING_TIMEOUT_MS"].endswith(":-300000}")
    assert api["environment"]["SPRING_MVC_ASYNC_REQUEST_TIMEOUT_MS"].endswith(
        ":-240000}"
    )
    assert any(
        mount.startswith("model-training-artifacts:/app/var/model-training")
        for mount in api["volumes"]
    )
    assert "model-training-artifacts" in compose["volumes"]


def test_required_ci_builds_api_image_and_smokes_packaged_trainer() -> None:
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "API image build and packaged trainer smoke" in workflow
    assert 'mvn clean install "-Dbuild.revision=$revision"' in workflow
    assert "docker build --target api-runtime" in workflow
    assert "! command -v python3" in workflow
    assert "docker build --target model-training-runtime" in workflow
    for image in ("runtime-ci", "model-training-ci"):
        assert (
            f'bash tools/quality/verify_api_image_revision.sh "$revision" crypto-api:{image}'
            in workflow
        )
    assert "docker run --rm --network none" in workflow
    assert "--source synthetic" in workflow
    assert "python3 /app/tools/model/verify_signal_model.py --strict" in workflow

    backend_steps = yaml.safe_load(workflow)["jobs"]["backend"]["steps"]
    audit = next(step["run"] for step in backend_steps if step.get("name") == "API runtime multi-architecture OCI audit")
    assert "--platform linux/amd64,linux/arm64" in audit
    assert 'scan_api_oci.py "$archive"' in audit
    assert '--source-jar "${jars[0]}" --source-revision "$revision"' in audit
    assert '--release-index-digest "$release_digest"' in audit
    assert "raw-policy-exit.txt" in audit


def test_kubernetes_keeps_training_disabled_with_writable_artifact_mount() -> None:
    config = yaml.safe_load(
        (ROOT / "deploy/k8s/base/configmap.yaml").read_text(encoding="utf-8")
    )
    deployment = yaml.safe_load(
        (ROOT / "deploy/k8s/base/api-deployment.yaml").read_text(encoding="utf-8")
    )
    data = config["data"]
    container = deployment["spec"]["template"]["spec"]["containers"][0]
    volumes = deployment["spec"]["template"]["spec"]["volumes"]

    assert data["CRYPTO_MODEL_TRAINING_ENABLED"] == "false"
    assert not any(
        env.get("name") == "CRYPTO_MODEL_TRAINING_ENABLED"
        for env in container.get("env", [])
    )
    assert data["CLICKHOUSE_HTTP_URL"] == "http://clickhouse:8123"
    assert data["CRYPTO_MODEL_TRAINING_PYTHON_EXECUTABLE"] == "/usr/local/bin/python3"
    assert data["CRYPTO_MODEL_TRAINING_ARTIFACT_ROOT"] == "var/model-training"
    assert int(data["CRYPTO_MODEL_TRAINING_TIMEOUT_MS"]) == 300_000
    assert int(data["SPRING_MVC_ASYNC_REQUEST_TIMEOUT_MS"]) > int(
        data["COGNITION_PY_STREAM_IDLE_TIMEOUT_MS"]
    )
    assert {
        "name": "model-training-artifacts",
        "mountPath": "/app/var/model-training",
    } in container["volumeMounts"]
    assert any(
        volume["name"] == "model-training-artifacts"
        and volume.get("persistentVolumeClaim", {}).get("claimName")
        == "model-training-artifacts"
        for volume in volumes
    )
    pvc = yaml.safe_load(
        (ROOT / "deploy/k8s/base/model-training-artifacts-pvc.yaml").read_text(
            encoding="utf-8"
        )
    )
    assert pvc["metadata"]["name"] == "model-training-artifacts"
    assert "ReadWriteMany" in pvc["spec"]["accessModes"]
