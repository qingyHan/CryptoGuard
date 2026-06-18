# crypto-cognition-py

**Crypto Cognition Python AI Sidecar**

> AI 大脑层 — 与 Java 业务系统通过 HTTP/JSON 解耦。
> 实现 LLM Gateway、Why-Engine、Agent ReAct、Multi-Agent、Counterfactual Replay、NL→CEP Compiler、Case Library、Narrative Report、Ops Copilot。

完整决策背景见 [ADR-002-python-sidecar.md](../plandoc/ADR-002-python-sidecar.md)。

---

## 1. 架构

```
                    HTTP/JSON
[Java crypto-api]  ◄────────►  [Python crypto-cognition-py]
       │                                  │
       └── /api/internal/* ◄──────────────┘  (Tool 回调拉数据)
       
       ↑                                  ↑
       │                                  │
   Redis / Postgres / ClickHouse / Kafka 等基础设施
```

## 2. 关键模块（app/）

| 路径 | 职责 |
|------|------|
| `app/main.py` | FastAPI 入口、路由集成、生命周期 |
| `app/settings.py` | 集中配置（pydantic-settings） |
| `app/security.py` | 入站 `X-Internal-Token` 鉴权 middleware |
| `app/llm/` | LLM Gateway（3 级降级 + Budget + Cache + 调用日志） |
| `app/why_engine/` | Why-Engine（Prompt + Citation Linter + 模板降级） |
| `app/agent/` | ReAct Orchestrator + ToolRegistry + 10 Tool |
| `app/caselib/` | Case Library（pgvector + 30 维 FeatureVectorizer） |
| `app/sandbox/` | Counterfactual Replay（编排 + 调 Java Flink Mini Job） |
| `app/cep/` | NL → CEP IR 编译器 |
| `app/report/` | NarrativeReport / MonthlyReview |
| `app/ops/` | Ops Copilot 故障归因 |
| `app/data_access/` | Java 回调客户端（`/api/internal/*`） |
| `app/routers/` | FastAPI 路由层 |

## 3. 本地开发

```bash
# 1. 安装依赖
python3.12 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

# 2. 准备环境变量
cp .env.example .env
# 编辑 .env，至少填 COGNITION_LLM_PRIMARY_BASE_URL / MODEL / KEY
export COGNITION_PY_INTERNAL_TOKEN=local-dev-token

# 3. 启动（开发模式 + 热重载）
uvicorn app.main:app --reload --port 8090

# 4. 健康检查
curl http://localhost:8090/health
curl -H "X-Internal-Token: $COGNITION_PY_INTERNAL_TOKEN" http://localhost:8090/ready

# 5. 列出可用工具
curl -H "X-Internal-Token: $COGNITION_PY_INTERNAL_TOKEN" \
  http://localhost:8090/api/cognition/agent/tools | jq

# 6. 一次 Agent 推理（需要先启动 Java 端）
curl -X POST http://localhost:8090/api/cognition/agent/run \
  -H 'Content-Type: application/json' \
  -H "X-Internal-Token: $COGNITION_PY_INTERNAL_TOKEN" \
  -d '{"symbol":"BTC-USDT","query":"BTC 今早为什么跳水？"}' | jq
```

## 4. 测试

```bash
# 单元测试
pytest tests/ -v

# 覆盖率
pytest --cov=app --cov-report=html
open htmlcov/index.html

# 仅 mock 跑（无网络/无 Redis/无 PG）
pytest tests/ -m "not integration"
```

## 5. 部署（Docker / Podman）

```bash
# 用 docker-compose 一键拉起整套（含本服务）
cd /Users/hanqingyang.3/Desktop/project/crypto
docker-compose up -d crypto-cognition-py

# Podman 等价
podman-compose up -d crypto-cognition-py

# 查看日志
docker logs -f crypto-cognition-py
```

## 6. 关键端点

| 路径 | 用途 |
|------|------|
| `GET /health` | Liveness |
| `GET /ready` | Readiness（含依赖检查，需要 `X-Internal-Token`） |
| `GET /metrics` | Prometheus 指标（公开，依赖网络边界限制） |
| `POST /api/cognition/why/analyze` | Why-Engine 因果叙事 |
| `POST /api/cognition/agent/run` | Agent ReAct 推理 |
| `GET /api/cognition/agent/tools` | 列出全部工具签名 |
| `POST /api/cognition/cep/compile` | NL → CEP 编译 |
| `POST /api/cognition/caselib/index` | Case Library 索引 |
| `POST /api/cognition/caselib/recall` | Case Library 召回 |
| `POST /api/cognition/caselib/backfill` | Case Library 回填走势标签 |
| `POST /api/cognition/sandbox/replay` | Counterfactual Replay |
| `POST /api/cognition/review/monthly` | 月度个人决策复盘 |
| `POST /api/cognition/ops/diagnose` | 运维故障归因 |

## 7. 工程纪律

- **新功能必须 Python**，Java cognition 模块已 `@Deprecated`
- `/api/cognition/**` 与 `/ready` 入站请求必须带 `X-Internal-Token`
- 所有 LLM 调用必须经 `LlmGateway`（保证 fallback / budget / cache / 调用日志）
- Tool 必须继承 `AbstractTool`，schema 必须显式声明
- Prompt 模板放 `app/*/prompts/*.tmpl`，不在 Python 代码内 hardcode
- 任何外部网络调用必须有超时（默认 30s）+ 退避重试 + 异常包装

## 8. 监控/可观测

- Prometheus：`/metrics` 端点（fastapi-prometheus-instrumentator）
- Langfuse：`LANGFUSE_ENABLED=true` 时自动 trace 所有 LLM 调用
- OpenTelemetry：`OTEL_ENABLED=true` 时导出 trace 到 OTel Collector
- 结构化日志：JSON 格式（structlog），含 correlation_id

## 9. 与 Java 端的契约

详见 [ADR-002](../plandoc/ADR-002-python-sidecar.md) § 7.3 与
[CognitionPyClient.java](../crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/CognitionPyClient.java)。
