#!/usr/bin/env python3
"""校验跨语言源码命名、目录边界与注释语言约定。"""

from __future__ import annotations

import ast
import io
import json
import re
import sys
import tokenize
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
CHINESE_RE = re.compile(r"[\u3400-\u9fff]")
PYTHON_NAME_RE = re.compile(
    r"(?:__init__|__main__|conftest|test_[a-z0-9_]+|[a-z][a-z0-9_]*)\.py$"
)
JAVA_NAME_RE = re.compile(r"[A-Z][A-Za-z0-9]*\.java$")
VUE_NAME_RE = re.compile(r"[A-Z][A-Za-z0-9]*\.vue$")
COMMENT_DIRECTIVES = (
    "#!",
    "# -*-",
    "# coding",
    "# noqa",
    "# type:",
    "# nosec",
    "# fmt:",
)
JAVA_COMMENT_BASELINE = Path(__file__).with_name("comment-language-baseline.json")

PYTHON_SOURCE_ROOTS = (
    ROOT / "crypto-cognition-py" / "src",
    ROOT / "crypto-cognition-sdk" / "src",
)
PYTHON_NAMING_ROOTS = PYTHON_SOURCE_ROOTS + (
    ROOT / "crypto-cognition-py" / "tests",
    ROOT / "crypto-cognition-py" / "promptfoo",
    ROOT / "crypto-cognition-sdk" / "tests",
    ROOT / "crypto-cognition-sdk" / "examples",
    ROOT / "tests",
    ROOT / "tools",
)
PYTHON_COMMENT_ROOTS = PYTHON_NAMING_ROOTS
JAVA_COMMENT_ROOTS = (
    ROOT
    / "crypto-api-service"
    / "src"
    / "main"
    / "java"
    / "com"
    / "crypto"
    / "api"
    / "cognition"
    / "outbound",
    ROOT
    / "crypto-api-service"
    / "src"
    / "main"
    / "java"
    / "com"
    / "crypto"
    / "api"
    / "service"
    / "kpi",
    ROOT
    / "crypto-cognition"
    / "src"
    / "main"
    / "java"
    / "com"
    / "crypto"
    / "cognition"
    / "port"
    / "outbound",
)


def _relative(path: Path) -> str:
    # 基线文件使用仓库级 POSIX 路径；Windows 的 Path 字符串默认使用反斜杠，
    # 会令相同文件无法命中基线并被误判为“英文注释从 0 增长”。
    return path.relative_to(ROOT).as_posix()


def _python_files(roots: tuple[Path, ...]) -> list[Path]:
    return sorted(
        path for root in roots if root.exists() for path in root.rglob("*.py")
    )


def _java_files() -> list[Path]:
    roots = [
        path / "src" / "main" / "java"
        for path in ROOT.glob("crypto-*")
        if (path / "src" / "main" / "java").exists()
    ]
    return sorted(file for root in roots for file in root.rglob("*.java"))


def _check_names() -> list[str]:
    errors: list[str] = []
    for path in _python_files(PYTHON_NAMING_ROOTS):
        if not PYTHON_NAME_RE.fullmatch(path.name):
            errors.append(f"{_relative(path)}: Python 文件名必须使用 snake_case")

    for path in _java_files():
        if not JAVA_NAME_RE.fullmatch(path.name):
            errors.append(f"{_relative(path)}: Java 类型文件名必须使用 UpperCamelCase")

    vue_root = ROOT / "crypto-frontend" / "src"
    for path in sorted(vue_root.rglob("*.vue")):
        if not VUE_NAME_RE.fullmatch(path.name):
            errors.append(f"{_relative(path)}: Vue 组件文件名必须使用 UpperCamelCase")
    return errors


def _check_python_comments() -> list[str]:
    errors: list[str] = []
    for path in _python_files(PYTHON_COMMENT_ROOTS):
        source = path.read_text(encoding="utf-8")
        try:
            tokens = tokenize.generate_tokens(io.StringIO(source).readline)
            for token in tokens:
                if token.type != tokenize.COMMENT:
                    continue
                comment = token.string.strip()
                if comment.startswith(COMMENT_DIRECTIVES) or CHINESE_RE.search(comment):
                    continue
                errors.append(
                    f"{_relative(path)}:{token.start[0]}: 说明性注释必须使用中文"
                )
        except (IndentationError, tokenize.TokenError) as exc:
            errors.append(f"{_relative(path)}: 无法解析注释: {exc}")
            continue

        try:
            tree = ast.parse(source)
        except SyntaxError as exc:
            errors.append(f"{_relative(path)}:{exc.lineno}: Python 语法错误: {exc.msg}")
            continue
        nodes = [
            tree,
            *(
                node
                for node in ast.walk(tree)
                if isinstance(
                    node, (ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)
                )
            ),
        ]
        for node in nodes:
            docstring = ast.get_docstring(node, clean=False)
            if docstring and not CHINESE_RE.search(docstring):
                errors.append(
                    f"{_relative(path)}:{getattr(node, 'lineno', 1)}: 文档字符串必须使用中文"
                )
    return errors


def _english_java_comments(path: Path) -> list[int]:
    comment_re = re.compile(r"//[^\n]*|/\*.*?\*/", re.DOTALL)
    source = path.read_text(encoding="utf-8")
    lines: list[int] = []
    for match in comment_re.finditer(source):
        comment = match.group()
        line_start = source.rfind("\n", 0, match.start()) + 1
        if (
            comment.startswith("//")
            and source[line_start : match.start()].count('"') % 2 == 1
        ):
            continue
        if CHINESE_RE.search(comment):
            continue
        lines.append(source.count("\n", 0, match.start()) + 1)
    return lines


def _check_java_comments() -> list[str]:
    errors: list[str] = []
    for root in JAVA_COMMENT_ROOTS:
        if not root.exists():
            continue
        for path in sorted(root.rglob("*.java")):
            for line in _english_java_comments(path):
                errors.append(f"{_relative(path)}:{line}: 说明性注释必须使用中文")
    return errors


def _check_java_comment_ratchet() -> list[str]:
    if not JAVA_COMMENT_BASELINE.exists():
        return [f"{_relative(JAVA_COMMENT_BASELINE)}: 缺少 Java 注释语言债务基线"]
    baseline = json.loads(JAVA_COMMENT_BASELINE.read_text(encoding="utf-8"))
    errors: list[str] = []
    for path in _java_files():
        relative = _relative(path)
        current = len(_english_java_comments(path))
        ceiling = int(baseline.get(relative, 0))
        if current > ceiling:
            errors.append(f"{relative}: 英文说明注释由上限 {ceiling} 增至 {current}")
    return errors


def _check_architecture() -> list[str]:
    errors: list[str] = []
    # 项目把 LocalDateTime 作为 UTC 无时区存储值；裸 now() 会读取主机默认时区，
    # 在 Windows/macOS 与容器时区不同的环境中把审计时间写偏数小时。
    for path in _java_files():
        source = path.read_text(encoding="utf-8")
        if "LocalDateTime.now()" in source:
            errors.append(
                f"{_relative(path)}: 禁止使用依赖主机时区的 LocalDateTime.now()，请改用 DateTimeUtil.nowUtc()"
            )
    forbidden_directories = (
        ROOT / "crypto-cognition-py" / "app",
        ROOT / "crypto-cognition-py" / "src" / "crypto_cognition_sidecar" / "caselib",
        ROOT
        / "crypto-cognition-py"
        / "src"
        / "crypto_cognition_sidecar"
        / "data_access",
    )
    for path in forbidden_directories:
        if path.exists() and any(child.suffix == ".py" for child in path.rglob("*.py")):
            errors.append(f"{_relative(path)}: 禁止恢复旧 Python 目录或重复数据所有权")

    java_llm = (
        ROOT
        / "crypto-cognition"
        / "src"
        / "main"
        / "java"
        / "com"
        / "crypto"
        / "cognition"
        / "llm"
    )
    if java_llm.exists() and any(java_llm.rglob("*.java")):
        errors.append(f"{_relative(java_llm)}: Java 认知层不得恢复直连 LLM 实现")

    retired_suffix = "V" + str(2)
    forbidden_trade_contract_tokens = (
        "TradeEvent" + retired_suffix,
        "TradeEvent" + retired_suffix + "Mapper",
        "trade-event-" + retired_suffix.lower(),
        "com.crypto.common.entity." + retired_suffix.lower(),
    )
    for path in _java_files():
        source = path.read_text(encoding="utf-8")
        if any(token in source for token in forbidden_trade_contract_tokens):
            errors.append(
                f"{_relative(path)}: 成交链只能使用唯一 TradeEvent，禁止恢复版本化事件类型"
            )

    retired_trade_directory = (
        ROOT
        / "crypto-common"
        / "src"
        / "main"
        / "java"
        / "com"
        / "crypto"
        / "common"
        / "entity"
        / retired_suffix.lower()
    )
    if retired_trade_directory.exists() and any(
        retired_trade_directory.rglob("*.java")
    ):
        errors.append(
            f"{_relative(retired_trade_directory)}: 禁止恢复成交事件版本化子包"
        )

    sdk_root = ROOT / "crypto-cognition-sdk" / "src" / "crypto_cognition_sdk"
    for path in sorted(sdk_root.rglob("*.py")):
        source = path.read_text(encoding="utf-8")
        if "X-Internal-Token" in source or "/api/internal/" in source:
            errors.append(f"{_relative(path)}: 公共 SDK 不得调用内部接口或发送内部令牌")
    return errors


def main() -> int:
    errors = [
        *_check_names(),
        *_check_python_comments(),
        *_check_java_comments(),
        *_check_java_comment_ratchet(),
        *_check_architecture(),
    ]
    if errors:
        print("源码规范检查失败：", file=sys.stderr)
        for error in errors:
            print(f"- {error}", file=sys.stderr)
        return 1
    print("源码命名、注释语言与关键架构边界检查通过。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
