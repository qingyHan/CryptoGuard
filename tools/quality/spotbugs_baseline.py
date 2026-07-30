#!/usr/bin/env python3
"""SpotBugs 新增告警或突破递减基线时失败。"""

from __future__ import annotations

import argparse
import json
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path


def read_report(path: Path) -> tuple[Counter[str], Counter[str]]:
    bug_types: Counter[str] = Counter()
    priorities: Counter[str] = Counter()
    for bug in ET.parse(path).getroot().findall("BugInstance"):
        bug_types[bug.attrib.get("type", "UNKNOWN")] += 1
        priorities[bug.attrib.get("priority", "UNKNOWN")] += 1
    return bug_types, priorities


def compare(root: Path, baseline: dict[str, dict[str, int]]) -> list[str]:
    failures: list[str] = []
    for module, allowed in sorted(baseline.items()):
        report = root / module / "target" / "spotbugsXml.xml"
        if not report.is_file():
            failures.append(f"{module}: missing report {report}")
            continue
        actual, priorities = read_report(report)
        if priorities["1"] > 0:
            failures.append(f"{module}: priority-1 warnings={priorities['1']}")
        for bug_type in sorted(set(actual) | set(allowed)):
            current = actual[bug_type]
            ceiling = allowed.get(bug_type, 0)
            if current > ceiling:
                failures.append(
                    f"{module}: {bug_type} increased from ceiling {ceiling} to {current}"
                )
    return failures


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--baseline",
        type=Path,
        default=Path("tools/quality/spotbugs-baseline.json"),
    )
    parser.add_argument("--root", type=Path, default=Path("."))
    args = parser.parse_args()
    baseline = json.loads(args.baseline.read_text(encoding="utf-8"))
    failures = compare(args.root, baseline)
    if failures:
        print("SpotBugs ratchet failed:", file=sys.stderr)
        for failure in failures:
            print(f"  - {failure}", file=sys.stderr)
        return 1
    total = sum(
        sum(read_report(args.root / module / "target" / "spotbugsXml.xml")[0].values())
        for module in baseline
    )
    print(f"SpotBugs ratchet passed: {total} warnings, priority-1=0")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
