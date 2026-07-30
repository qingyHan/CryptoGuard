"""数据访问层：Python AI 大脑通过 HTTP 回调 Java 业务系统获取数据。

设计原则：
- Java 拥有数据；Python 拥有 AI 逻辑
- Python 不直接连业务数据库；通过 Java 的 /api/internal/* 接口
- 这一层是契约边界，所有跨语言调用必须经此
"""

from crypto_cognition_sidecar.integrations.java_api.client import JavaApiClient, get_java_client

__all__ = ["JavaApiClient", "get_java_client"]
