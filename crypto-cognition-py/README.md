# crypto-cognition-py

CryptoGuard 的内部 AI 编排 Sidecar。Java API 是唯一公共入口和主要业务数据所有者；Sidecar 负责
Agent、Prompt、LLM Gateway、Why/CEP 生成、受约束诊断与报告叙事，通过受控的
`/api/internal/**` 端口读取 Java 业务事实。对话会话是明确的例外：由 Sidecar 独占写入 PostgreSQL，
Java 只负责认证并透传服务端派生的用户身份。

K线证据门禁要求有限正OHLC、正确高低价关系、非负成交量、Java合同的UTC `open_time`、
明确支持的 `interval` 和无重复开盘时刻。按开盘时间加周期计算的排他结束时刻须不晚于带偏移的
`retrievedAt`。来源已声明且计数一致的空集合仍是空结果，
不改成工具失败；其他不合格K线以失败原因替代，原价格不进入模型观察文本或动态视图。
这不证明窗口连续、当前新鲜、来源质量合格或历史可见时刻正确；这些资格与逐主张校验仍需补齐。

会话存储的 JSON 编解码统一由 asyncpg 连接执行：写入 `response/steps/view_spec` 必须传入
Python 字典或列表，禁止提前 `json.dumps`。启动兼容迁移在事务中还原旧版双重编码与重复信封，
保留原回答、步骤及图表快照；无效 JSON 导致事务回滚并拒绝初始化，不以空证据替代。
已有数据升级前应备份三个 `cog_chat_*` 会话表；生产发布应先在备份恢复库演练迁移。

架构边界见 [`docs/architecture/system-overview.md`](../docs/architecture/system-overview.md)。

## 目录与职责

生产包采用标准 `src` 布局：

```text
src/crypto_cognition_sidecar/
├── api/                 # HTTP 契约、鉴权和路由适配器
├── agent/               # 受限调查编排、会话与只读工具
├── cep/                 # 自然语言到受限 CEP IR
├── diagnostics/         # 数据质量与运维结构化诊断
├── integrations/java_api/ # Java 内部只读数据端口客户端
├── llm/                 # 受控模型调用、预算、日志与降级（不做跨请求内容缓存）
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

python -m crypto_cognition_sidecar
python -m ruff check src tests promptfoo
python -m ruff format --check src tests promptfoo
python -m pytest
```

Windows 使用 `py -3.12 -m venv .venv` 创建环境，并以
`py -3.12 -m crypto_cognition_sidecar` 启动；启动入口固定为单 worker，避免
Windows 事件循环和会话连接池被多进程重复初始化。

`pyproject.toml` 声明依赖，`uv.lock` 固定传递依赖与制品哈希。更新依赖后须重新锁定并运行完整门禁。
开发和 CI 使用 `dev` extra 安装测试工具和预编译 Psycopg。省略 extra 直接安装时，
Psycopg 的 Python 实现需要宿主机提供 libpq。生产 Dockerfile 使用锁定的 `postgres-native` extra 编译 Psycopg，
与 LZ4 一同链接镜像中的系统库。根目录 `docker/` 与 `docker-compose.yml` 负责整个平台的运行编排。

根目录 `.env.example` 是 Compose/平台部署的输入，Compose 会把 `LLM_PRIMARY_*` 等平台变量映射为
Sidecar 进程内的 `COGNITION_LLM_*`；本目录 `.env.example` 只用于脱离 Compose 单独启动 Sidecar，
不得把两套变量名直接合并。

`COGNITION_PY_INTERNAL_TOKEN` 用于 Java → Sidecar 入站鉴权；`JAVA_API_INTERNAL_TOKEN` 用于
Sidecar → Java 内部数据端口，两者职责不同且不得复用。轮换期间，接收方同时校验 active 与对应
`*_ROTATION`，发送方始终只发送 active；临时 overlap 只能按
`deploy/releases/prod/README.md` 的 prepare → activate → finalize 协议建立和清除。除 `/health` 和
`/metrics` 外，Sidecar 路由需携带 `X-Internal-Token`，网络层仍应限制为内部可达。

有状态 Agent 路由还要求 Java 网关提供独立的 `X-Cognition-Principal` 主体上下文。该头部是由
`COGNITION_PRINCIPAL_SIGNING_SECRET` 生成的规范化 HMAC 信封，包含请求标识、主体类型、用户标识、
scope 和有限有效期；Python 只采信签名中的 `userId`，不采信请求体或查询参数中的同名字段。
`COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION` 仅用于轮换 overlap，发送方仍只使用 active。生产环境
必须同时配置 active 签名密钥和内部令牌，并通过部署脚本的三阶段轮换流程更新；本地直接启动 Sidecar
的受限脚本会显式关闭主体签名，避免绕过 Java 网关时误把开发参数当作可信身份。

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
| `POST /internal/models/predict` | 校验工件身份后执行批量线性推断（不启动训练） |
| `POST /internal/models/training-jobs` | 训练任务接纳入口；未配置独立 worker 时明确返回 `NOT_SCHEDULED` |
| `GET /capabilities` | 各 AI 能力及其缺失原因（服务间鉴权） |
| `GET /internal/configuration/llm` | 服务间鉴权的只读配置存在性快照：主/备用三元组存在性、强制关闭、能否尝试、超时/重试；不返回端点、模型原文或密钥，不探测外部连接。Java 管理员代理 `/api/admin/settings/ai` 与设置页已接入；配置写入、应用与回滚尚未实现 |
| `GET /health`、`/ready`、`/metrics` | 存活、就绪和指标 |

不存在公共案例库、反事实回放或交易执行路由。所有 LLM 调用必须经过 `llm/gateway.py`；所有外部
调用必须有超时和有限重试，非幂等请求不得由传输层盲目重试。

模型兼容客户端关闭 SDK 内置重试，由项目客户端统一执行 `llm_max_retries + 1` 次以内的尝试（每个 provider）。主备降级另计一次 provider 选择；显式 `SECONDARY_ONLY` 成功不标记主模型失败。此次数上限不是整次调查的耗时或费用保证。

### PostgreSQL 初始化

Compose 在 PostgreSQL 空卷上执行 [案例库](../docker/postgres/init/case-library-schema.sql) 和 [会话库](../docker/postgres/init/chat-session-schema.sql) 的当前定义。使用外部 PostgreSQL 时，在启动侧车前将两份初始化 SQL 应用到目标空库，并向侧车账号授予会话表的读写权限。侧车启动只验证会话定义。
