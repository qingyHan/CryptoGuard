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

- 当前技术解释体系：`document/README.md`
- 项目定位、模块边界与真实数据流：`document/01-快速入门/`
- Flink、存储、API、AI 与前端源码深析：`document/02-技术深析/`
- 构建、部署、排障与模型发布：`document/03-实战指南/`
- 面试表达与专项问答：`document/04-面试手册/`
- 首要任务、技术债与运行验收：`document/05-治理与演进/`
- AI 源码重建交接清单：`docs/development/ai-codebase-handoff.md`（接手入口，仍以当前源码为最高事实）。
- 其余历史材料保留在 `docs/`，只作为检索线索，不能覆盖当前源码事实。

## 本地最小启动

```bash
REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
./scripts/local-minimal-up.sh
```

全量容器启动入口：

```bash
REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
bash scripts/up.sh
```

## 生产配置红线

`local-minimal-up.sh` 与默认 compose 只服务本地开发。生产启动前必须以 `.env.example` 为清单，通过密钥管理或部署环境注入真实配置，并显式设置 `COGNITION_PY_ENV=prod`。

生产环境禁止复用本地默认值：`admin123456`、`local-placeholder`、`POSTGRES_HOST_AUTH_METHOD=trust`、`changeme*`、`replace_with*`、空 internal token、空 LLM 凭据。必须注入真实 `JWT_SECRET`、`COGNITION_PY_INTERNAL_TOKEN`、`JAVA_API_INTERNAL_TOKEN`、数据库密码和 LLM base/model/key；两个方向的内部令牌不得复用，本地脚本里的便利默认值不得作为生产推荐路径。三个对应的 `*_ROTATION` 值平时必须为空，只能按 `deploy/releases/prod/README.md` 的 prepare → activate → finalize 协议临时使用；禁止原地单阶段替换 JWT 或跨运行时令牌。
