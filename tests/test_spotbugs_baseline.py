import importlib.util
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "tools" / "quality" / "spotbugs_baseline.py"
SPEC = importlib.util.spec_from_file_location("spotbugs_baseline", SCRIPT)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(MODULE)


def _write_report(root: Path, module: str, bugs: list[tuple[str, str]]) -> None:
    report = root / module / "target" / "spotbugsXml.xml"
    report.parent.mkdir(parents=True)
    body = "".join(
        f'<BugInstance type="{bug_type}" priority="{priority}" />'
        for bug_type, priority in bugs
    )
    report.write_text(f"<BugCollection>{body}</BugCollection>", encoding="utf-8")


def test_spotbugs_ratchet_accepts_decreases(tmp_path: Path) -> None:
    _write_report(tmp_path, "module-a", [("EI_EXPOSE_REP", "2")])

    assert MODULE.compare(tmp_path, {"module-a": {"EI_EXPOSE_REP": 2}}) == []


def test_spotbugs_ratchet_rejects_new_type_increase_and_priority_one(
    tmp_path: Path,
) -> None:
    _write_report(
        tmp_path,
        "module-a",
        [
            ("EI_EXPOSE_REP", "2"),
            ("EI_EXPOSE_REP", "2"),
            ("NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE", "1"),
        ],
    )

    failures = MODULE.compare(tmp_path, {"module-a": {"EI_EXPOSE_REP": 1}})

    assert any("priority-1" in failure for failure in failures)
    assert any("EI_EXPOSE_REP increased" in failure for failure in failures)
    assert any(
        "NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE increased" in failure
        for failure in failures
    )
