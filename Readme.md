# CryptoGuard

CryptoGuard 是一个加密货币实时分析平台，当前聚焦“证据可信、运行可信、决策可复盘”，
暂不以横向增加工作台数量作为主要目标。

## 当前运行形态

- Java API：`crypto-api-service` 作为对外 HTTP/WebSocket 门面，保持无版本号 `/api/{resource}` 契约。
- Python Agent Sidecar：`crypto-cognition-py` 承担 Agent/LLM 推理、自然语言编译与解释主路径；Java 负责认证授权、业务事实、执行校验、状态与持久化。
- Flink：`crypto-flink-jobs` 负责实时 ETL、质量门禁、聚合、CEP 规则匹配与信号链路。
- ClickHouse：承载 ODS/DWD/DWS/ADS 分层分析数据。
- React 19 + TypeScript 7：`crypto-frontend` 提供行情、套利、告警、数据质量、Agent、回测与模拟盘工作台。

## 项目文档入口

- 协作者与 Agent 最高规范入口：`AGENTS.md`、`docs/git-workflow.md`
- 系统全景架构与数据流：`docs/architecture/system-overview.md`
- 前端重建架构与领域契约：`docs/frontend-rebuild/`（`01-目标与原则.md` 至 `10-复盘与改进.md` 及 `domains/`）
- 后端可靠性审查与整改交接：`docs/backend-review/06-全面审查.md`、`docs/backend-review/07-可靠性优化推进.md`、`docs/backend-review/08-可靠性整改交接.md`、`docs/backend-review/09-最终全面审查报告.md`
- 当前逐项复核、阶段验收与剩余范围：`docs/backend-review/10-整改后全面复审.md`、`docs/backend-review/11-新增问题整改推进.md`、`docs/backend-review/12-项目整体收尾.md`。整体仍在收尾，历史报告标题不代表最终验收。

## 本地最小启动

推荐使用仓库根目录下的一键入口。脚本会按资源受限顺序启动 Docker Compose
基础设施、Kafka/Flink、API、采集器、Python 认知侧车和本机 Vite 前端，并在结束前
执行健康检查、静态资源检查和默认管理员登录检查。

Windows PowerShell：

```powershell
.\scripts\Start-LocalProject.ps1
```

Git Bash / WSL / macOS / Linux：

```bash
bash scripts/start-local.sh
```

开发脚本默认使用本机 Vite（`http://127.0.0.1:5173`），前端代理连接宿主机的 API
（`http://127.0.0.1:18080`）。需要调试时可以停掉前端容器，继续使用 Vite。
如需通过脚本准备前端镜像和容器，可使用：

```bash
FRONTEND_MODE=docker bash scripts/start-local.sh
```

默认 Compose 栈包含 Nginx 前端 `crypto-frontend`，入口为 `http://127.0.0.1:38000`。
已有 Java/Flink 产物及前端 `dist` 时，首次用 `docker compose up -d` 创建整组容器。之后可在 Docker Desktop 中启停 `cryptoguard` 项目组。
需要从其他设备访问时，可设置 `HOST_BIND_IP` 并重新创建前端容器。Vite、API 直连和 Compose 运维端口保持回环监听。

认知侧车通过 Compose 读取 `.env` 中的 `LLM_PRIMARY_BASE_URL`、`LLM_PRIMARY_MODEL`、`LLM_PRIMARY_API_KEY` 及对应备用配置。
地址、模型和密钥齐备时会尝试调用模型。修改后运行 `docker compose up -d --no-deps crypto-cognition-py` 使容器读取新配置，Docker Desktop 的启停会复用容器已有的配置。

脚本会自动创建缺失的 `.env` 本地配置、构建 Java/Flink 产物、启动必要容器，
并复用已有数据卷。已构建产物明确无需重建时可设置
`SKIP_MAVEN_BUILD=true`；跳过 Flink 作业提交可设置 `SKIP_FLINK_SUBMIT=true`。

MySQL、ClickHouse 和 PostgreSQL 从空卷启动时载入当前表结构与初始设置。开发期间若表结构变化，停止受影响的服务，删掉对应的本地旧卷后重新启动。若行情处理口径变化，一并重置相关 Kafka 数据和 Flink 检查点，从交易所重新采集。应用运行中的重启仍沿用当前检查点恢复。

停止服务（保留数据卷）：

```bash
bash scripts/start-local.sh down
```

## 生产配置红线

`local-minimal-up.sh` 与默认 compose 只服务本地开发。生产启动前必须以 `.env.example` 为清单，通过密钥管理或部署环境注入真实配置，并显式设置 `COGNITION_PY_ENV=prod`。

生产环境禁止复用本地默认值：`admin123456`、`local-placeholder`、`POSTGRES_HOST_AUTH_METHOD=trust`、`changeme*`、`replace_with*`、空 internal token、空 LLM 凭据。必须注入真实 `JWT_SECRET`、`COGNITION_PY_INTERNAL_TOKEN`、`JAVA_API_INTERNAL_TOKEN`、`COGNITION_PRINCIPAL_SIGNING_SECRET`、数据库密码和 LLM base/model/key；两个方向的内部令牌不得复用，主体签名密钥也必须独立。本地脚本里的便利默认值不得作为生产推荐路径。四组对应的 `*_ROTATION` 值平时必须为空，只能按 `deploy/releases/prod/README.md` 的 prepare → activate → finalize 协议临时使用；禁止原地单阶段替换 JWT、跨运行时令牌或主体签名密钥。
