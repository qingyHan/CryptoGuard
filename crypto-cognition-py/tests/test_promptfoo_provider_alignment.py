"""Promptfoo 评测 provider 与运行时对齐守卫。

评测配置一旦硬编码厂商模型（历史上是 anthropic:messages:*），Golden Set 结论就
无法外推到线上行为——运行时客户端（src/crypto_cognition_sidecar/llm/clients.py）
是 OpenAI-compatible，模型/端点由 LLM_PRIMARY_* 环境变量决定。本守卫锁定：
provider 必须经环境变量注入，与运行时同源。
"""

from pathlib import Path

CONFIG = Path(__file__).resolve().parents[1] / "promptfoo" / "promptfooconfig.yaml"


def read_config() -> str:
    return CONFIG.read_text(encoding="utf-8")


def test_no_hardcoded_vendor_providers():
    content = read_config()
    assert "anthropic:" not in content, (
        "promptfoo provider 不得硬编码 anthropic 厂商模型——评测必须打到与运行时相同的"
        " OpenAI-compatible 端点，否则评测结论不代表线上行为"
    )
    for stale_model in ("claude-sonnet", "claude-haiku"):
        assert stale_model not in content, f"发现残留的硬编码模型: {stale_model}"


def test_provider_is_injected_from_runtime_env():
    content = read_config()
    for env_var in ("LLM_PRIMARY_MODEL", "LLM_PRIMARY_BASE_URL", "LLM_PRIMARY_API_KEY"):
        assert env_var in content, (
            f"promptfoo provider 必须从运行时同源环境变量 {env_var} 注入"
            "（与 app/settings.py 的 LlmSettings 对齐）"
        )
    assert "openai:chat" in content, "provider 家族必须是 openai:chat（与运行时客户端同形态）"


def test_prompt_template_path_exists():
    content = read_config()
    prompt_line = next(line for line in content.splitlines() if "file://" in line)
    relative_path = prompt_line.split("file://", maxsplit=1)[1].strip()
    prompt_path = (CONFIG.parent / relative_path).resolve()

    assert prompt_path.is_file(), f"Promptfoo 引用的模板不存在: {prompt_path}"
