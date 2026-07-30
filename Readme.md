# CryptoGuard

CryptoGuard 是一个加密货币实时分析平台，当前聚焦“证据可信、运行可信、决策可复盘”，
暂不以横向增加工作台数量作为主要目标。

## 当前运行形态

- Java API：`crypto-api-service` 作为对外 HTTP/WebSocket 门面，保持无版本号 `/api/{resource}` 契约。
- Python Agent Sidecar：`crypto-cognition-py` 承担 Agent/LLM 推理主路径；Java 不再持有 LLM 客户端，只保留公共网关、确定性能力与显式迁移期降级。
- Flink：`crypto-flink-jobs` 负责实时 ETL、质量门禁、聚合与信号链路。
- ClickHouse：承载 ODS/DWD/DWS/ADS 分层分析数据。
- Vue3：`crypto-frontend` 提供行情、套利、告警、数据质量、Agent 与模拟盘工作台。

## 项目文档入口

- 文档总入口与治理规则：`docs/README.md`
- 系统架构与数据流：`docs/architecture/system-overview.md`
- 工程开发与接手规则：`docs/development/setup-and-handoff.md`
- 命名、中文注释与跨语言边界：`docs/development/standards.md`
- 当前可执行规划：`docs/plans/roadmap.md`
- 架构决策：`docs/adr/`

## 本地最小启动

```bash
cd /Users/hanqingyang.3/Desktop/project/crypto
./scripts/local-minimal-up.sh
```

全量容器启动入口：

```bash
cd /Users/hanqingyang.3/Desktop/project/crypto
bash scripts/up.sh
```

## 生产配置红线

`local-minimal-up.sh` 与默认 compose 只服务本地开发。生产启动前必须以 `.env.example` 为清单，通过密钥管理或部署环境注入真实配置，并显式设置 `COGNITION_PY_ENV=prod`。

生产环境禁止复用本地默认值：`admin123456`、`local-placeholder`、`POSTGRES_HOST_AUTH_METHOD=trust`、`changeme*`、`replace_with*`、空 internal token、空 LLM 凭据。必须注入真实 `JWT_SECRET`、`COGNITION_PY_INTERNAL_TOKEN`、`JAVA_API_INTERNAL_TOKEN`、数据库密码和 LLM base/model/key；两个方向的内部令牌不得复用，本地脚本里的便利默认值不得作为生产推荐路径。
