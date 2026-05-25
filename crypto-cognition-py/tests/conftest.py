"""pytest 共享 fixtures + 路径配置

让 `tests/` 可以 `from app.xxx import ...`，不需要安装包。
"""
from __future__ import annotations

import sys
from pathlib import Path

# 把 crypto-cognition-py 根目录加入 sys.path（让 tests/ 中可以 import app.*）
ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
