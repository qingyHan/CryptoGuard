import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def test_source_conventions_gate_passes():
    """源码命名、中文注释和跨运行时边界必须通过统一门禁。"""
    result = subprocess.run(
        [sys.executable, "tools/quality/source_conventions.py"],
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=False,
    )

    assert result.returncode == 0, result.stdout + result.stderr
