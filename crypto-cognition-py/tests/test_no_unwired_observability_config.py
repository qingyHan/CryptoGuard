"""禁止保留"只有配置、没有实现"的可观测性能力。

历史问题：requirements 装了 langfuse 与 4 个 opentelemetry 包，settings 里有
``otel_enabled`` / ``langfuse_*`` 字段，compose 还注入了 ``OTEL_ENABLED``，
但 ``src/crypto_cognition_sidecar/`` 下没有任何 Instrumentor 或 TracerProvider 初始化代码——
链路追踪从未生效。这类"配置装点"会让接手者以为 tracing 已就绪，
排障时白白浪费时间，也拖着 4 个没用的依赖进镜像。

规则：要么真接线，要么不要留配置。本测试保证两者不脱节。
"""

from __future__ import annotations

import tomllib
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "src" / "crypto_cognition_sidecar"
PYPROJECT = Path(__file__).resolve().parents[1] / "pyproject.toml"
# parents[1] = crypto-cognition-py，parents[2] = 仓库根
COMPOSE = Path(__file__).resolve().parents[2] / "docker-compose.yml"

# 只认"真的把 tracing 接起来"的标记。注意不能用裸的 "langfuse"：
# 那会命中 settings.py 里的 langfuse_* 配置字段本身，把"只有配置"误判成"已接线"。
TRACING_MARKERS = (
    "Instrumentor",
    "TracerProvider",
    "set_tracer_provider",
    "import langfuse",
    "from langfuse",
)


def _tracing_is_actually_wired() -> bool:
    for path in APP.rglob("*.py"):
        if path.name == "config.py":
            continue  # 配置声明不算接线
        source = path.read_text(encoding="utf-8")
        if any(marker in source for marker in TRACING_MARKERS):
            return True
    return False


def test_tracing_dependencies_only_exist_when_wired():
    project = tomllib.loads(PYPROJECT.read_text(encoding="utf-8"))["project"]
    dependency_lines = [str(item).lower() for item in project["dependencies"]]
    for extra_dependencies in project.get("optional-dependencies", {}).values():
        dependency_lines.extend(str(item).lower() for item in extra_dependencies)
    declared = [
        name
        for name in (
            "langfuse",
            "opentelemetry-api",
            "opentelemetry-sdk",
            "opentelemetry-instrumentation",
        )
        if any(line.startswith(name) for line in dependency_lines)
    ]

    if _tracing_is_actually_wired():
        return

    assert not declared, (
        "pyproject.toml 声明了链路追踪依赖，但 Sidecar 源码没有任何初始化代码："
        + ", ".join(declared)
    )


def test_tracing_settings_only_exist_when_wired():
    settings_lines = [
        line.strip().lower()
        for line in (APP / "config.py").read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.strip().startswith("#")
    ]
    declared = [
        name
        for name in ("otel_enabled", "langfuse_enabled")
        if any(line.startswith(name) for line in settings_lines)
    ]

    if _tracing_is_actually_wired():
        return

    assert not declared, (
        "config.py 声明了链路追踪配置项，但 Sidecar 源码没有任何初始化代码：" + ", ".join(declared)
    )


def test_compose_does_not_inject_unwired_tracing_env():
    # 不允许因为路径写错而静默跳过——那会让这条断言变成空转。
    assert COMPOSE.exists(), f"docker-compose.yml 未找到，路径可能写错: {COMPOSE}"

    if _tracing_is_actually_wired():
        return

    compose = COMPOSE.read_text(encoding="utf-8")
    declared = [name for name in ("OTEL_ENABLED", "LANGFUSE_ENABLED") if name in compose]

    assert not declared, (
        "docker-compose.yml 注入了链路追踪环境变量，但 sidecar 并未接线：" + ", ".join(declared)
    )
