# crypto-cognition-sdk

Python SDK for the CryptoGuard cognition sidecar. The SDK is a typed async transport client for `crypto-cognition-py`; it does not own prompts, caching, fallback policy, Agent execution, or product decisions.

## Current Contract

- Current Agent/LLM reasoning is owned by `crypto-cognition-py`.
- Public Java API chat/session routes are proxied to Python by `crypto-api-service`.
- Protected sidecar resources require `X-Internal-Token`.
- Business API paths stay unversioned and use `/api/cognition/*`.
- Agent behavior remains advisory-only; SDK calls must not place orders, change strategy parameters, send messages, transfer funds, or perform other side effects.

## Install

```bash
pip install -e ./crypto-cognition-sdk
```

Dependencies: `httpx>=0.27`, `pydantic>=2.5`, Python >= 3.10.

## Quick Start

```python
import asyncio
from crypto_cognition_sdk import CognitionClient


async def main():
    async with CognitionClient(
        base_url="http://crypto-cognition-py:8090",
        token="replace-with-internal-token",
    ) as client:
        response = await client.agent.chat(
            session_id="demo-session",
            symbol="BTC-USDT",
            query="基于项目内数据解释最近的 BTC 风险状态",
        )
        print(response.answer)


asyncio.run(main())
```

Environment variables:

```bash
export COGNITION_BASE_URL=http://crypto-cognition-py:8090
export COGNITION_API_TOKEN=replace-with-internal-token
```

## Resources

| Resource | Path prefix | Main methods |
| --- | --- | --- |
| `client.why` | `/api/cognition/why` | `analyze` |
| `client.agent` | `/api/cognition/agent` | `chat`, `list_tools` |
| `client.caselib` | `/api/cognition/caselib` | `index`, `recall`, `backfill` |
| `client.cep` | `/api/cognition/cep` | `compile` |
| `client.ops` | `/api/cognition/ops` | `diagnose` |
| `client.sandbox` | `/api/cognition/sandbox` | `replay` |
| `client.review` | `/api/cognition/review` | `monthly` |
| `client.health` | `/health` | `exec` |

## Error Handling

```python
from crypto_cognition_sdk import (
    CognitionAPIError,
    CognitionConfigError,
    CognitionRateLimitError,
    CognitionTimeoutError,
)

try:
    await client.agent.chat(session_id="s1", symbol="BTC-USDT", query="解释风险")
except CognitionRateLimitError:
    ...
except CognitionTimeoutError:
    ...
except CognitionAPIError as exc:
    print(f"server returned {exc.status} on {exc.endpoint}: {exc.detail}")
except CognitionConfigError as exc:
    print(exc)
```

## Tests

```bash
cd crypto-cognition-sdk
pip install -e ".[dev]"
pytest tests/ -v
```

## Design Discipline

1. No client-side prompt construction.
2. No SDK-owned cache.
3. No SDK-owned fallback chain.
4. No side-effecting trading or notification actions.
5. Strong typed input and output with tolerant reads for newly added response fields.

## License

Apache-2.0
