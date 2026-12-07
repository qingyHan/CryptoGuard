from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def test_local_up_bootstraps_env_before_starting_docker_services():
    script = (ROOT / "scripts" / "local-minimal-up.sh").read_text(encoding="utf-8")
    up = script.split("\nrun_up() {\n", 1)[1].split("\n}\n", 1)[0]
    steps = [line.strip() for line in up.splitlines()]

    assert steps.index("ensure_env") < steps.index("start_core_services")
    assert 'set_env_default COGNITION_PY_INTERNAL_TOKEN "$(random_secret)"' in script
    assert 'set_env_default JAVA_API_INTERNAL_TOKEN "$(random_secret)"' in script
    assert "JAVA_INTERNAL_TOKEN" not in script
