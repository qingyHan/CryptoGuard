# crypto-cognition-sdk

Official Python SDK for the **Crypto Cognition Platform** — Why-Engine, Multi-Agent ReAct, Case Library, CEP Compiler, Ops Copilot, Counterfactual Replay, Monthly Review.

对应 1.3 战略规划 §16 / 阶段 4 卡 4.4 "Cognition SDK 对外开放"。

## 设计目标

- **Pythonic**: 全 async / await，httpx 底层；可作为 `async with` 上下文管理器
- **Typed**: pydantic v2 模型，IDE 自动补全 + 校验
- **Pluggable**: 7 个 Resource 一一对应后端 router；新增能力只加 Resource 不破坏现有
- **Honest**: 网络/重试/限流明确暴露异常（不吞错），调用方易处理降级

## 安装

```bash
# 从 monorepo 本地路径
pip install -e ./crypto-cognition-sdk

# 或从 wheel
pip install crypto_cognition_sdk-0.1.0-py3-none-any.whl
```

依赖：`httpx>=0.27`、`pydantic>=2.5`。Python ≥ 3.10。

## 快速开始

```python
import asyncio
from crypto_cognition_sdk import CognitionClient

async def main():
    async with CognitionClient(base_url="http://localhost:8090") as cli:
        # Why-Engine 因果分析
        why = await cli.why.analyze(
            trigger={"event_id": "evt-1", "event_type": "FLASH_CRASH",
                     "symbol": "BTC", "trigger_time": "2026-05-24T10:00:00Z",
                     "message": "BTC -4.3% in 30s", "payload_json": "{}"},
            ranked_nodes=[
                {"node_id": "kline-1", "node_type": "kline-window",
                 "payload": "ret=-0.043", "relevance_score": 0.95},
            ],
        )
        print(why.summary)

asyncio.run(main())
```

支持环境变量配置：

```bash
export COGNITION_BASE_URL=http://crypto-cognition-py:8090
export COGNITION_API_TOKEN=...     # X-Internal-Token，可选
```

## 资源（Resource）总览

| 资源 | 后端路径前缀 | 主方法 |
|------|------------|--------|
| `client.why`     | `/api/v1/cognition/why`     | `analyze` |
| `client.agent`   | `/api/v1/cognition/agent`   | `chat`, `federate`, `list_tools` |
| `client.caselib` | `/api/v1/cognition/caselib` | `index`, `recall`, `backfill` |
| `client.cep`     | `/api/v1/cognition/cep`     | `compile` |
| `client.ops`     | `/api/v1/cognition/ops`     | `diagnose` |
| `client.sandbox` | `/api/v1/cognition/sandbox` | `replay` |
| `client.review`  | `/api/v1/cognition/review`  | `monthly` |
| `client.health`  | `/health`                   | exec |

## 示例

`examples/` 三个独立可执行：

| 文件 | 场景 |
|-----|-----|
| `01_why_analyze.py`   | 单条告警触发 Why-Engine，输出引用化叙事 |
| `02_agent_chat.py`    | ReAct 多轮对话 + 多 Agent 联邦协同 |
| `03_case_library.py`  | 索引 → 召回 → 回标全闭环 |

运行：

```bash
export COGNITION_BASE_URL=http://localhost:8090
python examples/01_why_analyze.py
```

## 错误处理

```python
from crypto_cognition_sdk import (
    CognitionClient,
    CognitionAPIError,        # 4xx/5xx 通用
    CognitionRateLimitError,  # 429 子类
    CognitionTimeoutError,    # 网络/读超时
    CognitionConfigError,     # 缺 base_url 等
)

try:
    await client.why.analyze(...)
except CognitionRateLimitError:
    # 退避或降级到本地
    ...
except CognitionAPIError as e:
    print(f"server returned {e.status} on {e.endpoint}: {e.detail}")
```

## 测试

```bash
cd crypto-cognition-sdk
pip install -e ".[dev]"
pytest tests/ -v
```

冒烟测试用 `respx` mock 后端，覆盖 7 个资源的 round-trip 与错误传播。

## 版本与兼容

- v0.1.x：与 crypto-cognition-py FastAPI v1 路径对齐
- 服务端 API 路径变更（v2 等）将通过 SDK minor 升级跟进；客户端代码不会自动破坏
- 模型类字段宽松（`extra="ignore"`），后端新增字段不影响旧 SDK

## 设计纪律（与 1.3 规划保持）

1. **不做缓存** —— 缓存归 LlmGateway / 业务层管理；SDK 只是传输层
2. **不做降级链** —— Resource 仅暴露单一端点；fallback 由调用方决定
3. **不做客户端 prompt 拼装** —— 所有 prompt 模板归服务端
4. **强类型 in, 强类型 out** —— pydantic 强约束，避免 dict 漂移

## License

Apache-2.0
