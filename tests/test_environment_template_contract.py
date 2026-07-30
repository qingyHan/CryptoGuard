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
