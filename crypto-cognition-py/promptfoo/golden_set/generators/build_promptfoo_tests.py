"""把 cases.jsonl 转换为 promptfoo tests yaml。

促使 promptfoo CLI 能直接 file:// 引用单文件；同时把 assertions 中的
must_cite_any / banned_phrases / min_drivers 等暴露成每个 test 的 vars。
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import yaml

ROOT = Path(__file__).resolve().parent.parent
CASES_PATH = ROOT / "cases.jsonl"
OUT_PATH = ROOT / "promptfoo_tests.yaml"


def _fmt_nodes(nodes: list[dict[str, Any]]) -> str:
    lines = []
    for n in nodes:
        lines.append(
            f"- [{n['node_id']}] Type: {n['node_type']}, "
            f"Relevance: {n['relevance_score']:.2f}, Payload: {n['payload']}"
        )
    return "\n".join(lines)


def main() -> None:
    if not CASES_PATH.exists():
        raise SystemExit("Run case_factory.py first")
    tests: list[dict[str, Any]] = []
    with CASES_PATH.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            c = json.loads(line)
            tests.append(
                {
                    "description": c["case_id"],
                    "vars": {
                        "EVENT_JSON": json.dumps(c["trigger"], ensure_ascii=False),
                        "EVIDENCE_NODES": _fmt_nodes(c["ranked_nodes"]),
                        "valid_node_ids": [n["node_id"] for n in c["ranked_nodes"]],
                        "must_cite_any": c["assertions"].get("must_cite_any", []),
                        "banned_phrases": c["assertions"].get("banned_phrases", []),
                        "min_drivers": c["assertions"].get("min_drivers", 0),
                    },
                }
            )
    OUT_PATH.write_text(yaml.safe_dump({"tests": tests}, allow_unicode=True, sort_keys=False))
    print(f"Wrote {len(tests)} tests → {OUT_PATH}")


if __name__ == "__main__":
    main()
