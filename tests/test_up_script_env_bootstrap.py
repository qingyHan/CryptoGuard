from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def test_full_stack_up_bootstraps_env_before_compose_up():
    script = (ROOT / "scripts" / "up.sh").read_text(encoding="utf-8")
    lines = script.splitlines()

    ensure_call = next(
        (index for index, line in enumerate(lines) if line.strip() == "ensure_env"),
        None,
    )
    first_compose_up = next(
        (index for index, line in enumerate(lines) if "$COMPOSE up" in line),
        None,
    )

    assert ensure_call is not None, "scripts/up.sh should bootstrap .env before compose"
    assert first_compose_up is not None, (
        "scripts/up.sh should still start compose services"
    )
    assert ensure_call < first_compose_up
    assert 'set_env_default COGNITION_PY_INTERNAL_TOKEN "$(random_secret)"' in script
    assert 'set_env_default JAVA_API_INTERNAL_TOKEN "$(random_secret)"' in script
    assert "JAVA_INTERNAL_TOKEN" not in script
