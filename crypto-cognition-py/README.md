# crypto-cognition-py

CryptoGuard 的内部 AI 编排 Sidecar。Java API 是唯一公共入口和主要业务数据所有者；Sidecar 负责
Agent、Prompt、LLM Gateway、Why/CEP 生成、受约束诊断与报告叙事，通过受控的
`/api/internal/**` 端口读取 Java 业务事实。对话会话是明确的例外：由 Sidecar 独占写入 PostgreSQL，
Java 只负责认证并透传服务端派生的用户身份。

架构决策见 [`docs/adr/0002-python-sidecar.md`](../docs/adr/0002-python-sidecar.md)。

## 目录与职责

生产包采用标准 `src` 布局：

```text
src/crypto_cognition_sidecar/
├── api/                 # HTTP 契约、鉴权和路由适配器
├── agent/               # ReAct 编排、会话与只读工具
├── cep/                 # 自然语言到受限 CEP IR
├── diagnostics/         # 数据质量与运维结构化诊断
├── integrations/java_api/ # Java 内部只读数据端口客户端
├── llm/                 # 模型客户端、预算、缓存、日志与降级
├── observability/       # Prometheus 指标
├── reporting/           # 月度复盘与报告聚合
├── why_engine/          # 证据约束的 Why 叙事
├── config.py            # 分层配置
└── main.py              # FastAPI 装配与生命周期
```

案例库表和读写生命周期由 Java 拥有；Sidecar 的 `recall_cases` 工具只能通过 Java 内部召回端口读取。
对话表 `cog_chat_session/message` 由 Sidecar 独占，并在继续对话、查询和删除三条路径上统一校验所有者；
不得恢复 Python 直连案例库或重复建表。公共 Python SDK 位于 `crypto-cognition-sdk`，它只调用 Java
公共 API，不属于 Sidecar 包。

## 运行与验证

```bash
cd crypto-cognition-py
python3.12 -m venv .venv
source .venv/bin/activate
pip install -e ".[dev]"
cp .env.example .env

uvicorn crypto_cognition_sidecar.main:app --app-dir src --reload --port 8090
python -m ruff check src tests promptfoo
python -m ruff format --check src tests promptfoo
python -m pytest
```

依赖只在 `pyproject.toml` 声明：`project.dependencies` 是运行时依赖，`dev` extra 是测试与静态检查依赖。
Dockerfile 是 Sidecar 镜像的构建入口；根目录 `docker/` 与 `docker-compose.yml` 负责整个平台的运行编排，
两者不是重复配置。

根目录 `.env.example` 是 Compose/平台部署的输入，Compose 会把 `LLM_PRIMARY_*` 等平台变量映射为
Sidecar 进程内的 `COGNITION_LLM_*`；本目录 `.env.example` 只用于脱离 Compose 单独启动 Sidecar，
不得把两套变量名直接合并。

`COGNITION_PY_INTERNAL_TOKEN` 用于 Java → Sidecar 入站鉴权；`JAVA_API_INTERNAL_TOKEN` 用于
Sidecar → Java 内部数据端口，两者职责不同且不得复用。轮换期间，接收方同时校验 active 与对应
`*_ROTATION`，发送方始终只发送 active；临时 overlap 只能按
`deploy/releases/prod/README.md` 的 prepare → activate → finalize 协议建立和清除。除 `/health` 和
`/metrics` 外，Sidecar 路由需携带 `X-Internal-Token`，网络层仍应限制为内部可达。

## 内部端点

| 路径 | 所有权 |
|---|---|
| `POST /api/cognition/agent/run`、`/agent/chat` | Agent 推理与有状态对话 |
| `GET/DELETE /api/cognition/agent/sessions/**` | 会话读取与删除 |
| `POST /api/cognition/why/analyze` | Why 生成 |
| `POST /api/cognition/cep/compile` | CEP IR 编译 |
| `POST /api/cognition/brief/generate` | 告警简报 |
| `POST /api/cognition/review/monthly`、`/report/aggregate` | 报告叙事 |
| `POST /api/cognition/dq/diagnose`、`/ops/diagnose` | 受控结构化诊断 |
| `GET /health`、`/ready`、`/metrics` | 存活、就绪和指标 |

不存在公共案例库、反事实回放或交易执行路由。所有 LLM 调用必须经过 `llm/gateway.py`；所有外部
调用必须有超时和有限重试，非幂等请求不得由传输层盲目重试。
