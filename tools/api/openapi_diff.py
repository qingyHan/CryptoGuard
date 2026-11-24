#!/usr/bin/env python3
"""用于 API 迁移审查的轻量 OpenAPI 差异门禁。

脚本只使用 Python 标准库，因此 CI 不需要额外安装 npm 或 Maven 插件。
"""

from __future__ import annotations

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any


HTTP_METHODS = {"get", "post", "put", "delete", "patch", "head", "options", "trace"}


@dataclass(frozen=True)
class OperationKey:
    method: str
    path: str

    def label(self) -> str:
        return f"{self.method.upper()} {self.path}"


def load_json(path: Path) -> dict[str, Any]:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise SystemExit(f"OpenAPI file not found: {path}") from None
    except json.JSONDecodeError as exc:
        raise SystemExit(f"Invalid JSON in {path}: {exc}") from None
    if not isinstance(value, dict):
        raise SystemExit(f"OpenAPI root must be a JSON object: {path}")
    return value


def collect_operations(
    openapi: dict[str, Any],
    path_prefixes: set[str] | None = None,
    excluded_paths: set[str] | None = None,
) -> dict[OperationKey, dict[str, Any]]:
    operations: dict[OperationKey, dict[str, Any]] = {}
    path_prefixes = path_prefixes or set()
    excluded_paths = excluded_paths or set()
    paths = openapi.get("paths") or {}
    if not isinstance(paths, dict):
        return operations
    for path, path_item in paths.items():
        if path in excluded_paths:
            continue
        if path_prefixes and not any(
            path.startswith(prefix) for prefix in path_prefixes
        ):
            continue
        if not isinstance(path_item, dict):
            continue
        for method, operation in path_item.items():
            if method not in HTTP_METHODS or not isinstance(operation, dict):
                continue
            operations[OperationKey(method=method, path=path)] = operation
    return operations


def required_parameters(
    operation: dict[str, Any],
) -> dict[tuple[str, str], dict[str, Any]]:
    result: dict[tuple[str, str], dict[str, Any]] = {}
    for parameter in operation.get("parameters") or []:
        if not isinstance(parameter, dict) or not parameter.get("required"):
            continue
        name = str(parameter.get("name", ""))
        location = str(parameter.get("in", ""))
        result[(location, name)] = parameter
    return result


def request_body_required(operation: dict[str, Any]) -> bool:
    body = operation.get("requestBody")
    return isinstance(body, dict) and bool(body.get("required"))


def canonical_schema(value: Any) -> str:
    return json.dumps(value or {}, sort_keys=True, separators=(",", ":"))


def response_schema(operation: dict[str, Any]) -> str:
    responses = operation.get("responses") or {}
    if not isinstance(responses, dict):
        return "{}"
    response = (
        responses.get("200") or responses.get("201") or responses.get("default") or {}
    )
    if not isinstance(response, dict):
        return "{}"
    content = response.get("content") or {}
    if not isinstance(content, dict):
        return "{}"
    media = content.get("application/json") or next(iter(content.values()), {})
    if not isinstance(media, dict):
        return "{}"
    return canonical_schema(media.get("schema"))


def classify(
    base: dict[OperationKey, dict[str, Any]], head: dict[OperationKey, dict[str, Any]]
) -> dict[str, list[str]]:
    report = {
        "breaking": [],
        "risky": [],
        "non_breaking": [],
        "info": [],
    }

    base_keys = set(base)
    head_keys = set(head)

    for key in sorted(base_keys - head_keys, key=lambda item: item.label()):
        report["breaking"].append(f"removed operation: {key.label()}")
    for key in sorted(head_keys - base_keys, key=lambda item: item.label()):
        report["non_breaking"].append(f"added operation: {key.label()}")

    for key in sorted(base_keys & head_keys, key=lambda item: item.label()):
        old = base[key]
        new = head[key]

        old_required = required_parameters(old)
        new_required = required_parameters(new)
        for parameter_key in sorted(set(new_required) - set(old_required)):
            location, name = parameter_key
            report["breaking"].append(
                f"new required parameter on {key.label()}: {location}.{name}"
            )
        for parameter_key in sorted(set(old_required) - set(new_required)):
            location, name = parameter_key
            report["non_breaking"].append(
                f"required parameter relaxed on {key.label()}: {location}.{name}"
            )

        if not request_body_required(old) and request_body_required(new):
            report["breaking"].append(f"request body became required: {key.label()}")
        if request_body_required(old) and not request_body_required(new):
            report["non_breaking"].append(
                f"request body no longer required: {key.label()}"
            )

        if response_schema(old) != response_schema(new):
            report["risky"].append(f"response schema changed: {key.label()}")

        if not old.get("deprecated") and new.get("deprecated"):
            report["info"].append(f"operation marked deprecated: {key.label()}")
        if old.get("deprecated") and not new.get("deprecated"):
            report["risky"].append(f"deprecated flag removed: {key.label()}")

    return report


def print_report(report: dict[str, list[str]]) -> None:
    for section in ("breaking", "risky", "non_breaking", "info"):
        items = report[section]
        print(f"{section}: {len(items)}")
        for item in items:
            print(f"  - {item}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Diff two OpenAPI JSON files.")
    parser.add_argument(
        "--base", required=True, type=Path, help="Baseline OpenAPI JSON"
    )
    parser.add_argument(
        "--head", required=True, type=Path, help="Candidate OpenAPI JSON"
    )
    parser.add_argument(
        "--fail-on-risky",
        action="store_true",
        help="Exit non-zero on risky changes as well as breaking changes.",
    )
    parser.add_argument(
        "--path-prefix",
        action="append",
        default=[],
        help="Only compare paths starting with this prefix. Can be passed multiple times.",
    )
    parser.add_argument(
        "--exclude-path",
        action="append",
        default=[],
        help="Exclude an exact OpenAPI path from the comparison. Can be passed multiple times.",
    )
    args = parser.parse_args()

    base = collect_operations(
        load_json(args.base),
        path_prefixes=set(args.path_prefix),
        excluded_paths=set(args.exclude_path),
    )
    head = collect_operations(
        load_json(args.head),
        path_prefixes=set(args.path_prefix),
        excluded_paths=set(args.exclude_path),
    )
    report = classify(base, head)
    print_report(report)

    if report["breaking"] or (args.fail_on_risky and report["risky"]):
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
