"""执行一次 LangGraph PostgreSQL 检查点迁移。

该脚本使用迁移账号运行，应用 worker 不会在启动时创建或修改检查点表。
"""

from __future__ import annotations

import asyncio
import os

from crypto_cognition_sidecar.agent.checkpoint import AgentCheckpointManager


def main() -> None:
    setup = AgentCheckpointManager().setup()
    if os.name == "nt":
        # psycopg 异步连接在 Windows 需要 SelectorEventLoop；不要依赖 Uvicorn
        # 启动入口的循环设置，因为该脚本是独立迁移命令。
        with asyncio.Runner(loop_factory=asyncio.SelectorEventLoop) as runner:
            runner.run(setup)
    else:
        asyncio.run(setup)


if __name__ == "__main__":
    main()
