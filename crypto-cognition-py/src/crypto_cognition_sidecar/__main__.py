"""Python Sidecar 的跨平台启动入口。

Windows 上 psycopg 异步连接要求 SelectorEventLoop；同时固定单 worker、关闭
reload，避免开发热重载重复创建连接池和检查点实例。Linux 与容器使用同一入口，
不把事件循环切换写入业务模块的 import 副作用。
"""

from __future__ import annotations

import asyncio
import os

import uvicorn

from crypto_cognition_sidecar.config import get_settings


def run() -> None:
    settings = get_settings()
    config = uvicorn.Config(
        "crypto_cognition_sidecar.main:app",
        host=settings.service.host,
        port=settings.service.port,
        # Windows 的 SelectorEventLoop 与多进程 worker 不兼容；容器/Linux
        # 可通过 WORKERS 显式扩容，默认仍为单 worker。
        workers=1 if os.name == "nt" else settings.service.workers,
        reload=False,
        log_level=settings.service.log_level.lower(),
    )
    server = uvicorn.Server(config)
    if os.name == "nt":
        with asyncio.Runner(loop_factory=asyncio.SelectorEventLoop) as runner:
            runner.run(server.serve())
    else:
        asyncio.run(server.serve())


if __name__ == "__main__":
    run()
