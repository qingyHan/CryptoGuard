# crypto-cognition-sdk

CryptoGuard 公开认知 API 的类型化异步 Python 客户端。SDK 只访问
`crypto-api-service`：Java 负责 JWT、安全、业务数据与公开 API，是否转发 Python Sidecar
由服务端路由所有权策略决定。SDK 不持有内部令牌、Prompt、缓存、降级或交易规则。

## 安装与认证

```bash
pip install -e ./crypto-cognition-sdk
export CRYPTO_API_BASE_URL=http://localhost:8080
export CRYPTO_API_TOKEN='<登录后取得的 JWT>'
```

```python
from crypto_cognition_sdk import CognitionClient

async with CognitionClient() as client:
    response = await client.chat.send(
        message="解释最近的 BTC 风险状态",
        symbol="BTC-USDT",
        request_id="client-request-20260831-0001",
    )
    print(response.answer)
```

## 资源边界

| 资源 | Java 公共路径 | 主要方法 |
|---|---|---|
| `client.why` | `/api/cognition/why/{alertId}` | `explain_alert` |
| `client.chat` | `/api/cognition/chat/**` | `send`、会话查询与删除 |
| `client.cep` | `/api/cognition/cep/**` | `compile`、`dry_run` |
| `client.diagnostics` | `/api/cognition/diagnose`、`/ops/diagnose` | 两类诊断 |
| `client.sandbox` | `/api/cognition/sandbox/**` | `replay`、`gallery` |
| `client.reports` | `/api/cognition/report/monthly` | `generate_monthly` |

案例库索引、Sidecar `/api/internal/**` 和 Agent 工具注册表都不是公共 SDK 契约；它们由服务端内部
编排。非幂等 POST 默认不重试，避免网络失败后重复创建业务副作用。

## 质量门禁

```bash
cd crypto-cognition-sdk
python -m ruff check src tests examples
python -m ruff format --check src tests examples
python -m pytest tests -q
```
