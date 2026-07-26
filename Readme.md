# CryptoGuard

CryptoGuard 是一个加密货币实时分析平台，当前 P4 阶段聚焦“证据可信、运行可信、决策可复盘”的生产级闭环，不继续横向扩展新功能。

## 当前运行形态

- Java API：`crypto-api-service` 作为对外 HTTP/WebSocket 门面，保持无版本号 `/api/{resource}` 契约。
- Python Agent sidecar：`crypto-cognition-py` 承担 Agent/LLM 推理主路径，Java 只保留网关、确定性能力与 legacy fallback。
- Flink：`crypto-flink-jobs` 负责实时 ETL、质量门禁、聚合与信号链路。
- ClickHouse：承载 ODS/DWD/DWS/ADS 分层分析数据。
- Vue3：`crypto-frontend` 提供行情、套利、告警、数据质量、Agent 与模拟盘工作台。

## P4 优化入口

P4 核心报告见：

```text
docs/P4-CORE-OPTIMIZATION-REPORT.md
```

执行顺序优先从架构事实源统一、生产配置门禁、Agent 严格证据化开始。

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

生产环境禁止复用本地默认值：`admin123456`、`local-placeholder`、`POSTGRES_HOST_AUTH_METHOD=trust`、`changeme*`、`replace_with*`、空 internal token、空 LLM 凭据。必须注入真实 `JWT_SECRET`、`JAVA_INTERNAL_TOKEN`、Python sidecar internal token、Java callback token、数据库密码、LLM base/model/key；本地脚本里的便利默认值不得作为生产推荐路径。
