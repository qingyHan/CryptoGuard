"""Python Sidecar 的依赖事实源与标准包结构契约。"""

from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SIDECAR = ROOT / "crypto-cognition-py"


def test_sidecar_uses_pyproject_as_single_dependency_source():
    pyproject = (SIDECAR / "pyproject.toml").read_text(encoding="utf-8")
    dockerfile = (SIDECAR / "Dockerfile").read_text(encoding="utf-8")

    assert "[project.optional-dependencies]" in pyproject
    assert "dev = [" in pyproject
    assert not (SIDECAR / "requirements.txt").exists()
    assert not (SIDECAR / "requirements-dev.txt").exists()
    assert not (SIDECAR / "uv.lock").exists()
    assert "/opt/venv/bin/pip install ." in dockerfile
    assert "requirements" not in dockerfile


def test_sidecar_and_sdk_use_src_layout_without_legacy_app_package():
    assert (SIDECAR / "src" / "crypto_cognition_sidecar").is_dir()
    assert not (SIDECAR / "app").exists()
    assert (ROOT / "crypto-cognition-sdk" / "src" / "crypto_cognition_sdk").is_dir()
