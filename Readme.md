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

默认使用本机 Vite（`http://127.0.0.1:5173`），前端代理连接 Windows 宿主机的 API
（`http://127.0.0.1:18080`）。若希望前端也运行在 Docker/Nginx 中：

```bash
FRONTEND_MODE=docker bash scripts/start-local.sh
```

本机 Vite、API 直连和 Compose 运维端口仅在回环地址监听。需要从其他设备访问时，使用 Docker/Nginx 前端，并将 `HOST_BIND_IP` 设为所需的宿主机地址。该变量只控制 Nginx 的 38000 端口。若本机仍在运行旧配置启动的实例，应重新创建相应容器并重启开发进程。

脚本会自动创建缺失的 `.env` 本地配置、构建 Java/Flink 产物、启动必要容器，
并复用已有数据卷。已构建产物明确无需重建时可设置
`SKIP_MAVEN_BUILD=true`；跳过 Flink 作业提交可设置 `SKIP_FLINK_SUBMIT=true`。

停止服务（保留数据卷）：

```bash
bash scripts/start-local.sh down
```

旧的 Podman 全量恢复脚本仍保留用于兼容已有流程，但不建议作为 Docker Desktop
本地开发的默认入口：

```bash
bash scripts/up.sh
```

## 生产配置红线

`local-minimal-up.sh` 与默认 compose 只服务本地开发。生产启动前必须以 `.env.example` 为清单，通过密钥管理或部署环境注入真实配置，并显式设置 `COGNITION_PY_ENV=prod`。

生产环境禁止复用本地默认值：`admin123456`、`local-placeholder`、`POSTGRES_HOST_AUTH_METHOD=trust`、`changeme*`、`replace_with*`、空 internal token、空 LLM 凭据。必须注入真实 `JWT_SECRET`、`COGNITION_PY_INTERNAL_TOKEN`、`JAVA_API_INTERNAL_TOKEN`、`COGNITION_PRINCIPAL_SIGNING_SECRET`、数据库密码和 LLM base/model/key；两个方向的内部令牌不得复用，主体签名密钥也必须独立。本地脚本里的便利默认值不得作为生产推荐路径。四组对应的 `*_ROTATION` 值平时必须为空，只能按 `deploy/releases/prod/README.md` 的 prepare → activate → finalize 协议临时使用；禁止原地单阶段替换 JWT、跨运行时令牌或主体签名密钥。
