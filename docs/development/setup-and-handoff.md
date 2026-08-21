# CryptoGuard 工程开发与接手指南

本文面向新增开发者和维护者，描述代码应放在哪里、怎样证明变更完整，以及哪些事实源不可重复定义。
AI 或代码代理首次接手时还必须阅读 [`ai-codebase-handoff.md`](ai-codebase-handoff.md)，按其中的工作树保护、
代码漂移检查和全景重建协议从最新源码恢复上下文。系统全貌见 `../architecture/system-overview.md`，当前规划见 `../plans/roadmap.md`，
带日期的审查和度量见 `../reviews/`。

## 1. 模块职责与依赖方向

```text
crypto-common
  ↑           ↑                 ↑
collector   flink-jobs      crypto-cognition（确定性能力与迁移期降级）
                                  ↑
Vue / Python SDK → crypto-api-service → crypto-cognition-py
                         ↑                  │
                         └── /api/internal ─┘
```

| 模块 | 唯一职责 | 不应承担 |
|---|---|---|
| `crypto-common` | 稳定、跨 Java 模块共享的值对象、协议常量和纯算法 | Spring、SQL、网络、业务编排 |
| `crypto-collector` | 交易所连接、规范化入口、采集侧 DQ/背压和原始事件发布 | 查询 API、模型决策 |
| `crypto-flink-jobs` | 有状态流处理、分层事实流、窗口聚合和实时派生数据 | 用户态业务和 HTTP 控制器 |
| `crypto-api-service` | 公共 API、安全、业务状态、持久化协调、运行控制 | 新 Prompt/Agent/LLM 实现 |
| `crypto-cognition` | Java 确定性能力（CEP 近似评估、反事实 sensitivity、scaling）和显式迁移期降级 | LLM 客户端、Prompt、Agent、新 AI 主路径 |
| `crypto-cognition-py` | Agent/Why/Prompt/LLM、案例召回编排、诊断与 AI 报告叙事 | 直接拥有用户权限、案例库或 Java 业务表写入 |
| `crypto-cognition-sdk` | 对公开 cognition API 的稳定 Python 客户端 | 复制服务端业务规则 |
| `crypto-frontend` | 用户工作台、状态呈现和交互编排 | 复制后端风控/撮合/指标口径 |

Java 模块依赖只允许指向 `crypto-common`；API 额外允许依赖迁移期 `crypto-cognition`。
包内目标方向是 `controller/adapter → application service → repository/port`。服务不得直接依赖
具体 WebSocket/HTTP 传输实现；发现包循环时先修所有权，不用新增“common/helper”掩盖。

## 2. 单一事实源

| 概念 | 权威来源 |
|---|---|
| Kafka topic、payload、producer/consumer 生命周期 | `KafkaTopics.contracts()` |
| MySQL schema 与升级顺序 | `docker/mysql/migrations/`（不可变 `B*` 基线 + 有序 `V*` 迁移；采用既有库必须显式 baseline） |
| ClickHouse 分层表 | `docker/clickhouse/init/*.sql` |
| 公共 HTTP 契约 | 按域 OpenAPI baseline + `crypto-api-service/API.md` |
| Java↔Python cognition 路由 | `CognitionRouteOwnership` + `test_sidecar_route_contract.py` |
| 源码命名、注释语言与目录边界 | `docs/development/standards.md` + `tools/quality/source_conventions.py` |
| 前端可访问页面 | `crypto-frontend/src/router/index.js` |
| 当前需求与状态 | `docs/plans/roadmap.md`；运行验收不得由静态测试代替 |

派生 JSON、覆盖率、浏览器截图、构建目录和运行报告不是源码事实，必须可重建且不得污染 Git。

## 3. 变更闭环

任何跨边界变更都按以下图核查：

```text
输入/配置 → 校验与规范化 → 内部模型/策略 → 存储或缓存
         → 序列化/公开投影 → Java/Python/前端/SDK 消费者 → 测试/文档/运维
```

新增字段要核查构造、默认值、校验、复制、持久化、序列化、反序列化和消费者。
删除功能要证明调用方、配置、路由、部署脚本、测试和文档均已清除。仅有测试、没有生产消费者的
实现视为删除候选；仅在部署脚本中标注“停用”不能算完成退役。

## 4. 本地质量门禁

```bash
# Java：测试、打包、JaCoCo 报告、模块覆盖率下限并安装 reactor 产物供 SpotBugs 解析
mvn clean install
mvn -q spotbugs:spotbugs
python3 tools/quality/spotbugs_baseline.py

# 仓库治理
python3 -m pytest -q

# Python sidecar
cd crypto-cognition-py
python -m pip install -e ".[dev]"
python -m ruff check src tests promptfoo
python -m ruff format --check src tests promptfoo
python -m pytest

# SDK
cd ../crypto-cognition-sdk
python -m pip install -e ".[dev]"
python -m ruff check src tests examples
python -m ruff format --check src tests examples
python -m pytest tests/ -q

# Frontend
cd ../crypto-frontend
npm run lint:check
npm run format:check
npm run test:unit
npm run build
npm run test:e2e:core
```

JaCoCo 下限是 ratchet，不是质量目标终点。`crypto-flink-jobs/pom.xml` 当前强制 line 和 branch coverage
下限均为 30%；这只是门槛，不是当前实测覆盖率。需要引用实际覆盖率时必须在当前代码上重新生成 JaCoCo 报告。
新增或重构作业应提高覆盖并禁止通过降低阈值合并。

需要运行门禁、故障注入、Kafka 压测或模型产物演练时，先查
[`deploy/INDEX.md`](../../deploy/INDEX.md)。该索引区分离线门禁、真实环境副作用与报告证据边界；
不要从过期命令猜测参数。

## 5. 评审规则

- P0：正在发生的安全、数据丢失或生产关键故障。
- P1：合并前必须解决的正确性、安全、契约或架构边界缺陷。
- P2：应解决的可维护性、可测试性、性能或可运维性缺陷。
- P3：局部一致性和清晰度。

每个阻塞问题必须记录证据、违反的不变量、失败方式、影响面和最低可接受修复。
文件超过 400–500 行、函数超过 40–60 行只是调查信号；按职责和变更原因拆分，不按数字拆分。

## 6. 弃用与删除

弃用项必须有真实消费者、替代路径、可观测使用量、owner 和删除条件。`@Deprecated` 不是永久仓库。
迁移注释必须链接 `docs/adr/` 内可版本化文件。没有生产引用、仅由测试引用的类默认删除；需要保留的
离线工具必须有明确命令、输入、输出、失败语义和维护者。

## 7. 接手顺序

1. 阅读 `docs/README.md`、架构说明、本指南、`docs/plans/roadmap.md`、实施证据台账和有效 ADR；
   带日期 review 只在核对当前源码/契约后作为历史证据阅读；
2. 执行离线门禁，确认本机 JDK 21、Python 3.12、Node 22；
3. 从 `docs/plans/roadmap.md` 选择一个具有验收口径的能力，并用
   `docs/plans/implementation-evidence-ledger.md` 核对状态和运行时边界，不直接从历史报告复制任务；
4. 先画完整变更面，再修改；运行态无法验证时明确标记，不伪造完成；
5. 提交前更新公共契约、ADR/架构或运行手册中真正受影响的部分。

## 8. 告警外送配置

告警外送由 Java API 持有，根目录 `.env.example` 是 Compose 的唯一输入模板。所有渠道默认关闭；
启用前必须同时配置渠道凭据，不能把真实 token、chat id 或带签名的 webhook URL 写入仓库。

| 渠道 | 必需配置 | 请求契约 |
|---|---|---|
| Webhook | `ALERT_WEBHOOK_ENABLED=true`、`ALERT_WEBHOOK_URL` | 通用告警 JSON；可选 Bearer secret |
| 邮件提供方 | `ALERT_EMAIL_ENABLED=true`、`ALERT_EMAIL_PROVIDER_URL` | 单条告警或 `ALERT_DIGEST` JSON；由外部提供方完成邮件发送 |
| Telegram | `ALERT_TELEGRAM_ENABLED=true`、`ALERT_TELEGRAM_BOT_TOKEN`、`ALERT_TELEGRAM_CHAT_ID` | 原生 Bot API `sendMessage`；token 仅进入 URL，不作为 Bearer header |

`ALERT_NOTIFICATION_RETRY_ENABLED` 控制单条失败投递重试。`ALERT_NOTIFICATION_DIGEST_ENABLED` 控制
上一 UTC 自然日的非 CRITICAL 邮件摘要，默认每天 00:05 UTC 触发；只有显式启用的 EMAIL 通知规则会进入
摘要。摘要按租户、用户和自然日生成幂等键，先保存完整 JSON 再外送，HTTP 同时携带
`Idempotency-Key`；提供方应按该键去重。候选上限、重试批量和 Top 交易对数量分别由
`ALERT_NOTIFICATION_DIGEST_CANDIDATE_LIMIT`、`ALERT_NOTIFICATION_DIGEST_RETRY_LIMIT` 和
`ALERT_NOTIFICATION_DIGEST_TOP_SYMBOL_LIMIT` 控制，载荷会公开是否因上限截断。

Compose 已显式映射全部变量；Kubernetes 的
开关和超时位于 ConfigMap，端点及凭据位于 Secret。生产环境应由 Vault、Sealed Secrets 或 CI/CD
注入 Secret。离线测试只能证明请求形状、失败分类和配置闭环；真实可达时间仍需受控 smoke test 验证。
