"""SDK 异常体系"""
from __future__ import annotations


class CognitionError(Exception):
    """SDK 顶层异常基类"""


class CognitionConfigError(CognitionError):
    """配置错误（缺 base_url / API key）"""


class CognitionAPIError(CognitionError):
    """服务端返回 4xx/5xx"""

    def __init__(self, status: int, endpoint: str, detail: str | None = None):
        super().__init__(
            f"Cognition API {endpoint} returned HTTP {status}"
            + (f": {detail}" if detail else "")
        )
        self.status = status
        self.endpoint = endpoint
        self.detail = detail


class CognitionRateLimitError(CognitionAPIError):
    """429 / 配额耗尽"""


class CognitionTimeoutError(CognitionError):
    """网络层超时（与 httpx.TimeoutException 区分包装）"""
