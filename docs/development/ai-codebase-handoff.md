# CryptoGuard AI 全景交接与代码重建指南

> **面向对象**：任何新 AI 会话、代码代理、审查代理或维护者。
>
> **目标**：即使会话上下文全部丢失、时间已经过去、分支与工作树发生变化，也能从仓库最新源码、可执行契约和验证入口重新掌握 CryptoGuard 的项目定位、架构、数据流、所有权、状态、边界与安全规则。
>
> **核心原则**：本文是“重建项目理解的方法和导航”，不是永远正确的源码快照。**当前源码与可执行契约永远优先于本文。**

---

## 0. 先读：事实优先级与绝对禁忌

### 0.1 事实优先级

发生冲突时，按以下顺序判断：

1. **当前工作树中的生产源码、schema、配置、部署清单和构建文件**；
2. **当前测试、OpenAPI baseline、CI workflow、治理脚本等可执行契约**；
3. **当前治理文档**：`docs/architecture/`、`docs/development/`、`docs/plans/`、有效 ADR；
4. 模块 README；
5. 带日期的 `docs/reviews/` 审查快照；
6. `document/` 下的演示、面试、历史和教学材料。

任何日期、文件数、测试数、模块数、路由数、Controller 数、作业数、表数和状态描述都会漂移。使用前必须从最新代码重建，不能只抄本文或历史报告。

### 0.2 新会话绝不能先做的事

未完成工作树检查前，不得执行：

- `git reset`、`git reset --hard`、`git clean`；
- `git checkout -- <path>`、`git restore`、`git restore --staged`；
- `git add .`、`git add -A` 或其他全量暂存；
- rebase、squash、amend、commit、push；
- 覆盖或删除未跟踪文件；
- 启动真实部署、Kubernetes/Argo apply/sync、Secret apply；
- 启动 Podman machine 或执行破坏性数据库/数据操作；
- 开启真实交易、自动训练、自动审批或自动模型晋升；
- 停止 B11 双写、切换 reader、修改 TTL、删除或归档 legacy 数据。

必须把已有修改视为用户资产。一个文件同时处于 staged/unstaged 状态（`MM`）时，不能只看一种 diff。

### 0.3 本文不授予外部副作用权限

本文描述的发布、Secret、迁移、训练、回滚和演练流程，不等于授权执行。真实外部写入、发布、模型激活、数据删除和不可逆操作仍需当前用户明确批准。

---

## 1. 任意新 AI 会话的强制启动协议

### 1.1 捕获仓库身份和漂移

从当前环境已经提供的 checkout 开始，不要先跳转到另一个固定路径或“主工作树”。先执行：

```bash
REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"

# Identity and drift
git rev-parse --show-toplevel
git branch --show-current
git rev-parse HEAD
git status --porcelain=v2 --branch

git diff --stat
git diff --cached --stat
git diff --name-status
git diff --cached --name-status
git ls-files --others --exclude-standard

git diff --check
git diff --cached --check
```

记录：

- 当前 checkout 的绝对根路径；未经用户要求不得跳到另一个 checkout/worktree；
- 当前分支和完整 HEAD；
- staged、unstaged、added、deleted、renamed、untracked；
- 与本次任务相关的文件是否已经有前置修改；
- 是否存在真实 `.env`、密钥、构建输出、运行报告或生成 bundle；
- 工具版本和当前环境缺失项。

如果分支、HEAD 或 dirty 文件集合与历史交接不同，则所有历史行号、计数和完成结论都必须重新验证。

### 1.2 当前写作时的工作树事实（仅作锚点，不是未来真相）

本文创建时：

- 分支：`codex/frontend-optimization`；
- 工作树存在大规模 staged + unstaged + added/deleted/renamed/untracked 修改，覆盖所有主要子系统；
- 不能 reset、discard、stage-all 或假设 staged 内容已经构成完整提交；
- 特别注意未跟踪文件可能包含当前实现，未来必须以最新 `git status` 为准。

### 1.3 必须按顺序阅读

完整接手建议按下列顺序：

1. `docs/README.md`：文档治理和事实源优先级；
2. 根 `Readme.md`：短项目定位和当前运行形态；
3. `docs/architecture/system-overview.md`：系统拓扑与数据全流程；
4. 本文 `docs/development/ai-codebase-handoff.md`；
5. `docs/development/setup-and-handoff.md`：模块职责、依赖方向和变更闭环；
6. `docs/development/standards.md`：命名、注释、目录和跨语言规则；
7. `docs/plans/roadmap.md`：当前规划、优先级和状态入口；
8. `docs/plans/implementation-evidence-ledger.md`：A1–A7、B1–B12 的实施和证据台账；
9. `docs/adr/README.md`，再读当前 Accepted ADR；
10. 涉及部署时读 `deploy/INDEX.md` 和 `deploy/releases/prod/README.md`；
11. 读 `.github/workflows/ci.yml`、`pytest.ini` 和根 `tests/` 中对应治理契约；
12. 最后才读本次任务相关模块的 README、生产源码、测试、配置和 manifest。

不要为了“全面”盲目把所有文件塞进上下文。先用文件树、symbol graph 和检索确定入口，再沿调用链和契约读取。

### 1.4 推荐的代码重建工具顺序

1. 文件树：`codegraph_files` 或文件列表；
2. “某能力如何工作”：先 `codegraph_context`；
3. 调用路径：`codegraph_trace`；
4. 影响面：`codegraph_impact`；
5. 相关源码批量阅读：`codegraph_explore`；
6. 再用 `rg`/Read 核对无法由图覆盖的 YAML、SQL、Markdown、环境变量和动态路由；
7. 修改前读取生产代码和对应测试；修改后查 callers/consumers、契约、部署、文档和治理测试。

Codegraph 可能短暂滞后于刚写入的文件；对刚修改或未跟踪文件，以直接 Read/检索为准。

---

## 2. 项目定位、价值与非目标

CryptoGuard 是一个端到端加密资产实时智能分析平台：多交易所实时接入 → Kafka/Flink 流处理 → 数据质量治理 → 行情、告警、套利、策略、回测、模拟盘 → 带项目内证据的 AI 解释和复盘。

它的核心价值分为四层：

1. **实时数据工程**：多源采集、解耦、分层事实数据和实时派生；
2. **可信度治理**：四级 DQ、跨源证伪、滚动信任、隔离和处置闭环；
3. **分析产品化**：工作台、回测、模拟盘、血缘、治理、监控和通知；
4. **可追溯智能**：Why、ReAct Agent、证据图、案例召回、KPI 和决策质量。

### 2.1 产品红线

- **不是自动交易系统**：Agent 只建议；模拟盘只仿真；不得增加真实交易执行。
- **无项目证据不下金融判断**：Agent 必须成功调用项目事实工具后才能形成 grounded 结论。
- **合成数据必须自曝**：`OBSERVED`、`DERIVED`、`SYNTHETIC` 必须贯穿存储/API/前端；不能把 fallback 标成真实事实。
- **浏览器不成为业务事实权威**：回测结果、交易明细、风控口径和证据判断由服务端拥有。
- **Python Sidecar 是 Agent 权威**：Java 不重建第二套 Agent、session/message/turn ledger、Prompt 或 LLM 客户端。
- **模型不自动上线**：训练默认关闭，只能生成 `CANDIDATE`；`APPROVED → ACTIVE` 必须人工显式执行。

---

## 3. 仓库全貌与依赖方向

### 3.1 主要模块

| 路径 | 运行时/语言 | 唯一职责 | 不应承担 |
|---|---|---|---|
| `crypto-common` | Java library | Kafka/Redis/source 常量、共享 DTO、纯算法和值对象 | Spring、网络、SQL、业务编排 |
| `crypto-collector` | Spring Boot | OKX/Binance/Bybit WebSocket、规范化、采集侧 DQ、leader/fencing、Kafka 原始发布和融合价 | 查询 API、Agent、模型决策 |
| `crypto-flink-jobs` | Flink | 事件时间流处理、ODS/DWD/DWS/ADS 派生、质量门、K线、特征、信任、跨源证伪 | 用户 HTTP、权限和业务状态 |
| `crypto-api-service` | Spring Boot | 公共 REST/STOMP、安全、业务状态、持久化协调、ONNX、回测/模拟盘、Sidecar 网关 | 新 Prompt/LLM/Agent 权威 |
| `crypto-cognition` | Java library | 确定性认知能力、outbound port、迁移期受控 fallback | LLM 客户端、Prompt、Python Agent 复制 |
| `crypto-cognition-py` | FastAPI | Agent/LLM/Why/CEP/诊断/报告叙事、Sidecar 自有 chat ledger | 用户/RBAC/交易状态/Java 案例库写权威 |
| `crypto-cognition-sdk` | Python SDK | Java 公共 cognition API 的类型化异步客户端 | 内部 token、服务端业务规则复制 |
| `crypto-frontend` | Vue 3 | 用户工作台、状态语义、交互和可视化 | 后端风控/撮合/统计口径复制 |
| `docker/` | SQL/config/image | ClickHouse/PostgreSQL/MySQL schema、Flink/observability 配置 | 当前状态文档 |
| `deploy/` | Compose/K8s/Argo/PS1 | 环境编排、发布输入、Secret 协调、演练 | 把报告当长期健康事实 |
| `tests/` | pytest governance | 跨模块架构、部署、CI、文档、迁移和安全契约 | 替代各模块行为测试 |
| `tools/` | Python | API diff、模型生成/训练/校验、源码和 SpotBugs 门禁 | 隐式生产服务 |

### 3.2 Java 依赖规则

根 `pom.xml` 是 Java reactor 事实源。模块通常只依赖 `crypto-common`；API 额外依赖 `crypto-cognition`。目标方向：

```text
controller / transport adapter
        ↓
application service / domain policy
        ↓
repository / outbound port
```

控制器不得持有 SQL；服务不得依赖具体 WebSocket/HTTP 传输实现；不要用无边界的 `common/helper/utils` 掩盖循环依赖。

### 3.3 入口重建

从这些位置确认实际入口，而不是信任计数：

- API：`crypto-api-service/src/main/java/com/crypto/api/ApiApplication.java`；
- Collector：`crypto-collector/src/main/java/com/crypto/collector/CollectorApplication.java`；
- Flink 作业：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/*Job.java` 和 `CrossSourceValidator.java`；
- Sidecar：`crypto-cognition-py/src/crypto_cognition_sidecar/main.py`；
- Frontend：`crypto-frontend/src/main.js`、`src/router/index.js`；
- 本地全栈：`docker-compose.yml`；
- Kubernetes：`deploy/k8s/base/` + `overlays/{dev,stage,prod}`。

---

## 4. 端到端系统拓扑

```text
OKX / Binance / Bybit WebSocket
        │ trade；depth 默认关闭
        ▼
crypto-collector
  ├─ source health / load shedding / DQ enrichment
  ├─ leader lease + fencing
  ├─ FusionPriceEngine ──────────────► Redis 热状态
  │                                  ► ClickHouse fused ticker
  └─ raw events ─────────────────────► Kafka
                                         │
                                         ▼
                                  crypto-flink-jobs
                                  ├─ ODS/DWD/DWS/ADS → ClickHouse
                                  ├─ trust/Kline/price → Redis
                                  └─ downstream topics → Kafka
                                         │
                                         ▼
                              crypto-api-service
                              ├─ MySQL 业务状态/审计
                              ├─ ClickHouse 分析查询
                              ├─ Java-owned PostgreSQL case library
                              ├─ Redis locks/cache/rate limit/revocation
                              ├─ STOMP WebSocket
                              ├─ ONNX / backtest / paper trading
                              └─ cognition gateway
                                    │ 双向独立内部 token
                                    ▼
                             crypto-cognition-py
                             ├─ Agent/LLM/Why/report
                             ├─ Java internal fact ports
                             └─ Sidecar-owned PostgreSQL chat ledger
                                         │
                                         ▼
                              Vue frontend / Python SDK
```

关键纠偏：

- K线由 Flink 从 trade 聚合，不由 collector 采集；
- 资金费率是 API 侧默认关闭的低频公共 REST 旁路，不属于高频 collector 数据面；
- 融合定价在 collector，不在 Flink；
- Java 拥有业务案例库，Python 只拥有 chat session/message/turn；
- `/api/internal/**` 是 Sidecar 读取 Java 权威事实的端口，不是公共 SDK 接口。

---

## 5. 数据链路重建方法

### 5.1 采集和融合

优先读取：

- `crypto-collector/src/main/java/com/crypto/collector/`；
- `crypto-common/.../KafkaTopics.java`、`RedisKeys.java`、`SourceConstants.java`；
- Collector 对应测试和 `application.yml`。

当前设计要点：

- 交易所主采集为逐笔 trade；depth 是统一开关控制的可选链；
- leader 才写 Kafka，非 leader 保持受控降级，依赖 fencing 避免重复主链；
- `FusionPriceEngine` 综合静态权重、当前 DQ、滚动 DQ 和跨源偏离 trust；
- Redis 失败不能无界阻断 Kafka 主链，但必须有指标/状态；
- 负载档位变更是“重建订阅 → 提交状态”的两阶段语义，失败回滚且回滚失败硬阻断 ReleaseGate。

### 5.2 Kafka

唯一事实源：

`crypto-common/src/main/java/com/crypto/common/constants/KafkaTopics.java`

必须从 `KafkaTopics.contracts()` 重建 topic 名称、分区、保留期和生命周期。新增/修改 topic 时同时查：

- producer 和 consumer；
- Compose topic-init；
- Flink submit；
- 监控、文档和 contract tests；
- 消息 headers、幂等和 DLQ。

不要从架构表格直接复制 topic 数量。

### 5.3 Flink

读取 `docker/flink/submit-jobs.sh` 确认实际默认提交集合，再读对应 `job/` 类。核心职责包括：

- raw trade → ODS；
- DWD 规范化、去重、DQ 隔离；
- Kline 聚合与告警；
- Feature snapshot；
- DQ diagnosis；
- rolling trust；
- cross-source suspect；
- depth liquidity 和 cross-exchange arbitrage 为可选作业。

历史/手工作业不能被误写为默认常驻生产作业。

### 5.4 DQ 四级语义

从代码重建，不固化阈值快照：

1. Collector enrichment 和 tradeId 本地去重；
2. `TradeEvent.isValid()` 结构校验；
3. `DwdEtlJob` 质量门、Flink state TTL、quarantine side output；
4. `CrossSourceValidator` 多源 peer consensus 证伪。

隔离事件还会进入 ClickHouse、诊断、API incident monitor、Redis remediation control，最终由 Collector 执行 `SUPPRESS_SYMBOLS`、`REDUCE_LOAD` 或 `PAUSE_EXCHANGE` 等受控处置。

### 5.5 存储所有权

| 存储 | 权威定义 | 主要内容 |
|---|---|---|
| MySQL | `docker/mysql/migrations/` | 用户/RBAC、策略、告警、回测、模拟盘、模型注册/训练/审计、API/决策业务状态 |
| ClickHouse | `docker/clickhouse/init/*.sql` | ODS/DWD/DWS/ADS/COG 分析事实和视图 |
| PostgreSQL | `docker/postgres/init/case-library-schema.sql` + Sidecar lifespan migration | Java-owned pgvector case library；Sidecar-owned chat ledger |
| Redis | `RedisKeys.java` +生产消费者 | 热行情、融合、DQ、信任、锁、调度、限流、JWT revocation、深度快照和处置控制 |

MySQL 关键规则：

- Flyway 是唯一 schema owner；
- `B20260810_99__baseline_schema.sql` 是冻结 cutover baseline；
- 新迁移版本必须严格在 cutover 之后；
- 不自动 repair，不启用 `baselineOnMigrate`；
- migration principal 与 runtime application principal 分离；
- persistent view/routine definer 需精确匹配预期 migration definer；
- migration password 不进入 API runtime。

### 5.6 B11 legacy/canonical 双写

权威设计：`docs/plans/b11-legacy-dual-write-migration-design.md`；守卫：`tests/test_legacy_dual_write_contract.py`。

当前是 `PARTIAL + RUNTIME_PENDING`。在真实 parity 和单独审批前：

- 不切 reader；
- 不停双写；
- 不改 TTL；
- 不删除/归档；
- 不把 DWS bar 当 tick；
- 不把 ODS raw `count(*)` 相等当去重语义。

任何实际收敛都必须按 reader 清单、相同时间窗、逻辑键、重放/late-event、query latency、fills/fees/slippage/equity parity 分项证明。

---

## 6. API、认知与 Agent 所有权

### 6.1 公共 API

- 对外路径一律 `/api/{resource}`；不存在 `/api/v1`、`/api/v2`；
- 文档入口：`crypto-api-service/API.md`；
- 六域 OpenAPI baseline：`crypto-api-service/api-baseline/`；
- head 由 `*OpenApiContractTest` 生成；
- `tools/api/openapi_diff.py --fail-on-risky` 阻止 breaking/risky 漂移。

变更公共 API 时必须同步：Controller/DTO/service → API.md → baseline/head test → frontend/SDK consumer → scoped diff gate。

### 6.2 Java ↔ Python 路由

唯一 ownership 表：

`crypto-api-service/src/main/java/com/crypto/api/cognition/routing/CognitionRouteOwnership.java`

Owner 语义：

- `PYTHON_PRIMARY`：Python 主路径，无 Java Agent 兜底；
- `JAVA_FALLBACK`：Python 优先，只有受控传输/结构失败才进入确定性 Java fallback；
- `JAVA_ONLY`：确定性能力，不涉及 LLM。

Java → Python 网络调用只能经 `CognitionSidecarGateway` 适配器；Python → Java 只能经 `integrations/java_api`。新增路由必须同步 ownership、双方 route contract、认证、timeout、metrics、API/ADR。

### 6.3 身份和 token

- 用户身份由 Java 安全边界认证后传递；Sidecar 不自行信任浏览器 userId；
- `COGNITION_PY_INTERNAL_TOKEN`：Java → Python；
- `JAVA_API_INTERNAL_TOKEN`：Python → Java；
- 两个方向不得复用；outbound 只使用 active；inbound 在轮换窗口可接受 active + rotation；
- 浏览器 token 只进入内存 `Authorization` header，不得放 URL/query；
- 公共 SDK 不携带内部 token。

### 6.4 Agent

入口：

- `crypto-cognition-py/src/crypto_cognition_sidecar/agent/orchestrator.py`；
- `agent/tool_registry.py`；
- `api/routes/agent.py`；
- `agent/session_store.py`。

当前是单循环原生 function-calling ReAct，不是多智能体。工具集合必须从 `ToolRegistry` 当前代码读取；工具原则上只读。关键不变量：

- 最大步数、token budget、工具 timeout 和上下文窗口受配置限制；
- 至少一次成功项目事实工具观测才能生成 grounded 金融结论；
- `final_answer` 不能绕过 evidence gate；
- OBSERVED/SYNTHETIC 必须一致；
- `query_orderbook_snapshot` 是 latest-only，拒绝历史 `ts`，避免把当前盘口标为历史证据；
- Sidecar session/message/turn 原子 claim、owner 校验、版本化完成 envelope 和失败清理不能退化。

### 6.5 Agent SSE

ADR：`docs/adr/0005-agent-authenticated-sse.md`。

协议和失败语义必须从三端当前代码/测试共同读取：

- Java `CognitionController` / `CognitionPyClient` / stream admission；
- Python agent route / session store；
- Vue `src/api/cognition.js` / `ChatPanel.vue`。

必须保持：header auth、稳定 `sessionId/requestId`、严格 sequence/envelope、坏帧失败关闭、只在首帧前明确 transport failure 时 JSON fallback、reader cancel、Java 透明字节代理、Sidecar 唯一 Agent 权威。

### 6.6 LLM

Sidecar gateway 负责 cache → budget → primary → secondary → template 降级和成本审计。Java 不应再出现 LLM client、Prompt 或模型密钥。未配置价格时 `cost_usd=0` 且必须显式标记 `unpriced`，不能伪造估算成本。

---

## 7. 模型、回测和模拟盘

### 7.1 模型推理与注册

读取：

- `OnnxInferenceService`、`ModelVersionRegistry`、`BaselineWeightProvider`；
- `crypto-api-service/src/main/resources/models/`；
- `tools/model/verify_signal_model.py`；
- Analysis OpenAPI/API.md 和模型测试。

注册状态机和训练状态不能混用。runtime lineage 只能读取 `ACTIVE`；candidate 不能污染线上 signal metadata。

### 7.2 受控训练与 shadow

读取：

- `ModelTrainingGovernanceService`；
- `ModelTrainingPersistenceService`；
- `ControlledModelTrainingExecutor`；
- `ReadOnlyShadowComparisonExecutor`；
- `tools/model/train_signal_model.py`、`requirements-runtime.lock`；
- `tests/test_model_training_deployment_contract.py`。

硬边界：

- 默认关闭；
- ADMIN/OPS 人工触发；
- 固定可执行文件和 argv，不接受 shell command string；
- 真实候选必须 ClickHouse + `--no-fallback-synthetic`；
- synthetic/bootstrap 不可晋升；
- 训练成功只注册 `CANDIDATE`；
- shadow 只读同一 feature/window 并写 immutable audit；
- 不自动训练、审批、晋升、激活；
- `APPROVED → ACTIVE` 只能人工操作。

### 7.3 回测 → 模拟盘

- `BacktestTradingEngine` 是撮合内核；`PaperTradingEngine` 是受控薄封装；
- 前端不能上传完整回测结果或交易明细创建模拟盘；
- 连续旅程只接受服务端持久化、当前用户可访问、状态成功的 run ID；
- 模拟账户从干净 REALTIME 状态开始，不复制历史 trades/equity/positions；
- 仅模拟和历史不代表未来表现的披露不得删除；
- 绝不接入真实交易。

设计入口：`docs/plans/b10-backtest-paper-trading-design.md`。

---

## 8. 前端全貌与状态语义

实际页面以 `crypto-frontend/src/router/index.js` 为准。当前主要受保护工作台位于 `src/features/<domain>/`，`views/` 应保持薄壳。

主要领域包括：Dashboard、Market、Alerts、Copilot、Arbitrage、Strategies、Analysis、DQ Quarantine、Backtest、Paper Trading、Symbol Management、Storage Governance、Data Lineage。

### 8.1 所有权

- `src/api/`：Java 公共 API 客户端；
- `src/stores/`：跨页面长期运行态；
- `src/features/`：领域工作台；
- `src/components/`：真正跨领域组件；
- `src/utils/websocket`：共享连接与订阅；
- Copilot launch store 只传稳定上下文，完整 prompt/token 不进入 URL。

### 8.2 统一状态语义

权威矩阵：`docs/design/workbench-state-matrix.md`。

每个工作台必须区分：

- 初次加载；
- 成功空态；
- 主数据错误；
- 多源部分失败；
- WebSocket 离线/陈旧；
- mutation 事务失败。

禁止：

- 用全零 KPI 冒充已加载；
- 请求失败后显示“暂无数据”；
- 隐藏失败来源；
- 把 synthetic/fallback 标成 observed；
- 断线后继续显示 LIVE；
- toast 替代持久错误和重试入口。

### 8.3 高频与竞态

- 实时价格使用共享连接和 feature 级订阅；
- 高频集合更新需遵循现有 `shallowRef + Map + triggerRef` 模式；
- symbol 切换的异步请求必须防旧请求回写新状态；资金费率使用 generation gate，新增旁路时应复用同类模式；
- 页面销毁必须取消/失效未完成请求、timer、subscription。

### 8.4 Copilot

`/copilot` 是全局只读研判工作台；Alerts 的 Why Drawer 保留单告警解释，但 Chat 生命周期属于 Copilot/Sidecar。业务页只传稳定 `CopilotContext`，不复制 Agent authority。

---

## 9. 安全模型

### 9.1 用户和网络边界

- JWT access token 在内存，refresh token 按当前前端实现管理；
- Redis revocation 在用户主链路采用刻意 fail-open，并用指标/告警覆盖；
- internal API auth 必须 fail-closed、常量时间比较；
- Client IP 仅在 TCP 对端位于可信代理 CIDR 时采信 XFF；
- STOMP CONNECT 强制 JWT，SUBSCRIBE 有目的地 ACL；
- 三档限流和 Agent stream 独立并发准入不能删除。

### 9.2 Secret

- 根 `.env.example` 是 Compose 清单，Sidecar `.env.example` 只供脱离 Compose 单进程；
- 真实 `.env`、JWT、DB、LLM、Webhook、bot token、私钥不得提交；
- 生产 bundle 不含 Secret；
- 生产 Secret 只能有一个 writer；
- workload 必须逐键 `secretKeyRef`，禁止整包 `envFrom.secretRef`；
- rotation 使用 prepare → activate → finalize、CAS、awaited rollout 和固定退役窗口；
- Secret 写成功不等于 Pod 已刷新。

`.claude/settings.local.json`、launch 配置、本地 `.env`、缓存和权限不是项目架构事实，也不得复制进文档或提交。

### 9.3 Managed dependencies TLS

Stage/prod 不部署本地 stateful platform service，必须提供 managed endpoint 和 network-aligned egress CIDR。当前固定安全合同：

- ClickHouse HTTPS 8443；
- Redis TLS 6380；
- Kafka SSL 9093；
- PostgreSQL TLS 5432 + `verify-full`；
- MySQL 3306，API/Flyway JDBC URL 各自且仅有一个 `sslMode=VERIFY_IDENTITY`，endpoint 必须相同。

私有 CA/trust material 仍属于 Secret/平台配置。离线配置测试不证明真实证书、DNS 或连通性。

---

## 10. 本地、Stage 与生产部署

### 10.1 本地

- 一键入口（推荐）：`scripts/start-local.sh`；Windows PowerShell 使用
  `scripts/Start-LocalProject.ps1`。两者都委托同一个实现脚本，避免维护两套启动逻辑；
- 实现脚本：`scripts/local-minimal-up.sh`。默认按资源受限顺序启动 Docker Compose 基础设施、
  Kafka/Flink、API、采集器、Python 认知侧车和本机 Vite 前端，并执行 API、前端资源、
  ClickHouse 和默认管理员登录校验；`FRONTEND_MODE=docker` 时改用 Docker/Nginx 前端；
- `scripts/start-local.sh check|ps|logs|down` 分别用于复核、查看状态、查看日志和停止服务（保留数据卷）；
- `scripts/up.sh` 是面向旧 Podman machine 流程的全量恢复兼容入口，不作为 Docker Desktop
  受限本地开发的默认命令；
- Compose 中的本地弱默认值绝不能当生产建议；
- Compose service 数和容器关系从当前 YAML 重建。

### 10.2 Kubernetes 结构

- `deploy/k8s/base/`：公共 Deployment/Service/HPA/PDB/NetworkPolicy/config；
- `overlays/dev`：开发差异；
- `overlays/stage`：生产相似输入模板；
- `overlays/prod`：生产发布输入模板，不是 Argo 直接 source；
- default-deny NetworkPolicy；DNS egress 只到 kube-system 的 kube-dns selector；
- migration Job 使用独立 DDL secret/principal 和 hardened securityContext。

### 10.3 Stage

必须使用 `deploy/scripts/Test-K8sStageReadiness.ps1` 传入显式非敏感参数，输出只能进入 `deploy/reports` 供人工 review。禁止直接 apply 带 `${STAGE_*}` 的 overlay。

Stage readiness 必须：

- 校验每个 immutable digest；
- 校验 MySQL JDBC/Flyway exact TLS 和 endpoint parity；
- 校验 managed hosts/CIDRs/TLS ports；
- 替换全部 token；
- 拒绝 Secret 和未解析占位；
- strict client dry-run；
- 明确不代表 admission/RBAC/部署成功。

### 10.4 Production GitOps

权威：`deploy/releases/prod/README.md`。物化和完整发布门禁入口是
`deploy/scripts/Test-K8sProductionReadiness.ps1`；Secret 协调入口是
`deploy/scripts/Set-K8sProductionSecrets.ps1`。

- Argo 只读取 `deploy/releases/prod`；
- `deploy/k8s/overlays/prod` 只是输入；
- `manifests.yaml` 只在真实 image digests/ref 准备后物化；
- bundle 不手工编辑、不含 Secret；
- 五个 workload 使用独立 immutable digest；
- 物化后人工 review、提交、创建专用 `refs/tags/crypto-prod-v<semver>`，再以完整 SHA 校验 committed bundle；
- 报告/临时 Application 只进 `deploy/reports`，不得提交；
- 普通分支、任意 ref、placeholder bundle 不授权生产。

### 10.5 什么不构成部署成功

以下只能证明离线合同，不是 target-cluster 证据：

- kustomize render；
- fake discovery/OpenAPI；
- `kubectl apply --dry-run=client --validate=strict`；
- HPA/PDB/NetworkPolicy YAML；
- 生成 bundle；
- source-level tests；
- CI workflow 文本。

真实 admission、RBAC、pull、DNS/TLS、NetworkPolicy 流量、RWX、rollout、fencing 和 takeover 仍需真实环境。

---

## 11. 可观测性和运行门禁

从当前代码和配置重建：

- Prometheus scrape：`docker/prometheus/prometheus.yml`；
- alerts：`docker/prometheus/rules/`；
- Grafana provisioning：`docker/grafana/provisioning/`；
- ReleaseGate：API service 中对应 monitor/release gate 服务和测试；
- Sidecar transport、semantic outcome、stream lifecycle metrics；
- DQ、collector ingress consistency、model gate、Kafka/Flink/ClickHouse freshness。

不要把 fallback 算 primary success；不要把 report 文件当长期健康；每次运行证据必须记录 commit、环境、时间窗、样本量和失败项。

---

## 12. 当前状态词汇与运行时边界

权威台账：`docs/plans/implementation-evidence-ledger.md`。

### 12.1 状态词汇

- `PLANNED`：有设计但未形成完整实现；
- `PARTIAL`：部分链路存在，尚有可实现缺口；
- `IMPLEMENTED_OFFLINE`：实现、RED/GREEN、扩展审查和可复现离线契约已完成；
- `RUNTIME_PENDING`：必须由真实工具、服务、数据、凭据、平台或长期观察证明；
- `OPTIONAL`：只有触发业务收益条件后才进入队列。

`IMPLEMENTED_OFFLINE + RUNTIME_PENDING` 表示代码交付完成，但真实运行结论未完成。它不是“真实验证通过”。

### 12.2 严禁伪装成运行证据

- mock/fake；
- source string assertion；
- 普通离线单测；
- client dry-run；
- fixture schema；
- 静态 verifier；
- 旧报告；
- 未实际执行的 CI 配置。

### 12.3 当前应从台账逐项重建的运行时集合

不要在本文复制易漂移的所有细节；打开台账每个 A/B 条目的“运行时后续”。主要类别包括：

- 真实 depth/funding/notification/case/Agent 数据；
- managed MySQL/PostgreSQL/ClickHouse/Redis/Kafka；
- 真实 LLM golden set；
- 代理缓冲、背压、断连传播；
- target Kubernetes admission/RBAC/NetworkPolicy/RWX/DNS/TLS/image pull；
- 多副本、leader/fencing、24h/30d 观察；
- 真实训练、shadow、人工 promotion；
- B11 30 天 parity 和另行批准的 destructive transition。

### 12.4 本文创建前最近一次离线证据

最近台账记录过完整 Maven、root governance、Sidecar、SDK、frontend、Playwright、OpenAPI、model verifier 和 source/hygiene 通过；PowerShell 行为因本机无 `pwsh` 有跳过。**这些只是当时证据。新会话必须重跑与当前任务匹配的门禁，不能继承“通过”。**

---

## 13. 测试、CI 与完成声明

### 13.1 工具链

从构建文件和 CI 当前值确认。当前基准：JDK 21、CI Python 3.12、Node 22、Windows kubectl v1.33.3。JDK enforcer 是硬约束；不要用不兼容 JDK 解释构建失败。

### 13.2 本地门禁

```bash
# Java reactor
JAVA_HOME=/path/to/jdk-21 mvn clean install
mvn -q spotbugs:spotbugs
python3 tools/quality/spotbugs_baseline.py

# Root governance；pytest.ini 只收集根 tests/
python3 -m pytest tests -q

# Python Sidecar
cd crypto-cognition-py
python -m ruff check src tests promptfoo
python -m ruff format --check src tests promptfoo
python -m pytest

# SDK
cd ../crypto-cognition-sdk
python -m ruff check src tests examples
python -m ruff format --check src tests examples
python -m pytest tests -q

# Frontend
cd ../crypto-frontend
npm run lint:check
npm run format:check
npm run test:unit
npm run build
npm run test:e2e:core
npm run test:e2e:journeys

# Hygiene
cd ..
python3 tools/quality/source_conventions.py
git diff --check
git diff --cached --check
```

注意：前端 `npm run lint` 带 `--fix`，验证时优先 `lint:check`，避免无意扩大 diff。

### 13.3 CI 四类 job

以 `.github/workflows/ci.yml` 为准：

1. backend：reactor、MySQL migration、hardened migrator、multi-arch OCI、model artifacts、API image trainer smoke、SpotBugs、六域 OpenAPI diff；
2. frontend：lint、format、unit、test-file floor、build、core 和 journey Playwright；
3. cognition-py：PostgreSQL 16 service、完整 Sidecar、SDK；
4. script-gates：Windows PowerShell、pinned kubectl、生产/Stage strict render、Secret/readiness behavior、source conventions、脚本语法。

### 13.4 完成声明规则

声称完成前必须：

1. 明确什么命令证明该声明；
2. 在当前代码上运行完整命令；
3. 阅读退出码、失败、错误和 skip；
4. 明确没有运行的真实环境项；
5. 检查 diff 和工作树；
6. 对重要变更做独立 adversarial review；
7. reviewer 超时/失败必须恢复或替换，不能把不完整输出当 clean；
8. 文档、测试和 CI 配置不能替代运行结果。

---

## 14. 按任务类型快速读取配方

### 14.1 Collector / 交易所接入

读：`KafkaTopics`、`RedisKeys` → exchange client → event processor/enricher → leadership/fencing → producer → source health/load shedding → tests → Compose/K8s/monitor。

核查：消息身份、事件时间、DQ、重复、leader、背压、重连、metrics、ReleaseGate。

### 14.2 Flink / 数据表

读：submit script → job main → function/process/window → serializer → sink/source → ClickHouse schema → topic contract → tests。

核查：event time/watermark、state TTL、checkpoint、idempotency、natural key、late/replay、side output、schema mapping。

### 14.3 API

读：router/controller → service → repository/port → DTO → security → API.md/OpenAPI → frontend/SDK → tests。

核查：tenant/user ownership、validation、idempotency、transaction、error mapping、rate limit、audit、serialization。

### 14.4 Agent / Why / LLM

读：route ownership → Java gateway/adapter → Python route → orchestrator/tool registry/session store → Java internal ports → frontend/SDK → ADR/tests。

核查：双向 token、用户归属、evidence gate、provenance、fallback、timeout/cancel、SSE sequence、低基数 metrics。

### 14.5 Frontend

读：router → feature workspace → composable/store → API client/WebSocket → component → unit/E2E → state matrix/design plan。

核查：loading/empty/error/partial/offline、stale async response、cleanup、token 不进 URL、后端口径不复制、a11y/responsive/theme。

### 14.6 模型

读：feature source/preprocessor → training governance/executor → artifacts/manifest/hash → registry state machine → inference/shadow → API/UI → deployment/test contracts。

核查：真实/synthetic、固定 executable、路径逃逸、transaction/lease/fencing、candidate-only、人工 promotion、immutable audit。

### 14.7 MySQL migration

读：baseline README/contract → 全部 migration bytes → migration Job/image → health indicator → integration tests → readiness/Secret docs。

核查：版本顺序、冻结 hash、clean/adopted parity、definer、DDL principal、TLS、DB-time、无 repair/baselineOnMigrate。

### 14.8 Kubernetes / release / Secret

先读 `deploy/INDEX.md` 和 prod README，再读 base → overlay → readiness/materializer → CI behavior tests。

核查：是否只是离线；immutable digests；Secret 排除；TLS/CIDR；HPA/PDB/NetworkPolicy；temp-file atomicity；tag/SHA；one writer；CAS；rollout await。

### 14.9 B11

只从 B11 design + contract + 当前 reader/writer code 开始。未经真实 parity 和单独批准，不做任何 reader/writer/TTL/delete/archive 修改。

---

## 15. 跨边界变更闭环

任何字段或能力变更都沿完整链检查：

```text
输入/环境变量
  → 配置绑定/默认值/生产门禁
  → 校验与规范化
  → domain/service
  → storage/cache/message
  → serialization/public projection
  → Java/Python/frontend/SDK consumers
  → metrics/audit/error semantics
  → tests/OpenAPI/CI/deployment/docs
```

### 新增字段

检查构造、默认、校验、复制、持久化、schema migration、序列化、反序列化、前端显示、SDK、历史兼容、OpenAPI 和日志脱敏。

### 删除功能

证明 caller、route、config、bean、schema、deployment、tests、docs 和 metrics 均已清除。只被测试引用的生产实现通常是删除候选。

### 异步/并发

检查：generation/abort、幂等键、lease/fencing、DB time、terminal state、cleanup、retry ownership、duplicate completion、shutdown。

### 降级

必须确定、可观测、provenance 清楚；不能把“具备 fallback”写成“本次已经 fallback”，更不能把 fallback 算 primary success。

---

## 16. 过时文档和误读黑名单

### 16.1 `document/`

整个 `document/` 默认是历史、演示、教学或面试材料，除非逐条用最新代码复核。已知风险：

- 旧模块拓扑、旧表名、旧作业数；
- 曾把 pgvector case library 错归 Python；
- 旧 deployment guide 把 Rootless Podman 写成生产路径并含清理命令；
- 早期 deep review 发生在多项迁移和删除之前。

生产部署权威是 `deploy/`，不是 `document/development/deployment-guide.md`。

### 16.2 dated reviews

`docs/reviews/` 是带日期证据快照，不是当前状态入口。`runtime-verification-2026-06-12.md` 不能证明当前健康。历史测试数、文件数和状态必须重跑。

### 16.3 当前文档也可能滞后

- `system-overview.md` 的“最近源码核实日期”可能早于当前修改；
- evidence ledger 的页首日期可能落后于后续编辑；
- roadmap、frontend plan、planning review 可能对 P4 等状态有重叠描述；
- 模块 README 可能晚于或早于生产代码。

遇到冲突：看当前 route、source、tests、CI 和 git diff，不按文档投票。

---

## 17. 当前高风险且必须长期保留的治理规则

1. 不接入真实交易。
2. 不自动晋升模型。
3. Synthetic/bootstrap 不产生可晋升模型。
4. `APPROVED → ACTIVE` 必须人工。
5. Java 不重建第二 Agent 权威。
6. Browser token 不进 URL。
7. 内部双向 token 不复用。
8. 非幂等 POST 默认不重试。
9. B11 不在无 parity/无审批下切 reader、停写、改 TTL、删或归档。
10. 不用 fake/mock/static/client dry-run 冒充真实运行。
11. 不用旧报告冒充当前健康。
12. 不降低 coverage/SpotBugs/contract ratchet 以通过。
13. 不提交真实 `.env`、credential、private key、`settings.local.json`、`target`、`dist`、`node_modules`、运行报告或临时 bundle。
14. 不在大脏工作树中 stage-all/reset/discard。
15. 不在未授权下 commit/push/deploy/apply/sync。

---

## 18. 生成物、Secret 邻接文件与 Git 卫生

开始和结束时检查：

```bash
git status --short
git diff --check
git diff --cached --check
git ls-files --others --exclude-standard
```

重点排除：

- `.env`、本地环境变体；
- `.pem`、`.key`、`.p12`、`.pfx`、SSH key；
- `.claude/settings.local.json`；
- `target/`、`dist/`、`node_modules/`；
- `.pytest_cache/`、coverage、Playwright report/results；
- `deploy/reports/`、`deploy/runtime/`；
- promptfoo last-run report；
- 临时模型输出。

生产 `deploy/releases/prod/manifests.yaml` 是特殊发布 artifact：只有真实 digest/ref、物化、人工 review、提交和 tag 流程齐备时才进入 Git；不能以 placeholder 生成来“补齐仓库”。

---

## 19. AI 会话交付模板

每个新 AI 会话结束时，至少交代：

### 仓库状态

- branch、HEAD；
- 工作树是否 dirty；
- 哪些是会话前已有修改；
- 本会话修改文件；
- 未跟踪/生成/secret-adjacent 文件。

### 实现

- 解决的问题和失败场景；
- 关键不变量；
- 所有权和跨运行时影响；
- 明确未做事项。

### 证据

- 实际运行的完整命令；
- pass/fail/error/skip；
- 跳过原因；
- reviewer 结果；
- 未运行的 runtime 项。

### 状态词汇

- `IMPLEMENTED_OFFLINE`、`PARTIAL`、`RUNTIME_PENDING` 分开写；
- 不使用“全面完成”暗示真实服务已经验证；
- 发现新的可离线缺陷时，必须把“无遗留”声明撤回，直到修复并复核。

### 禁止省略

- 没有 commit/push 时明确写；
- 没有部署/Secret apply/数据库破坏操作时明确写；
- 如果工作树很大，明确不能用 reset/stage-all/discard。

---

## 20. 本文维护规则

本文应在以下变化时更新：

- 新增/删除模块或改变依赖方向；
- 数据所有权、Java/Python/前端边界变化；
- 新存储、topic、schema authority 或发布路径；
- Agent、SSE、模型 promotion、真实交易边界变化；
- CI job、工具链或核心验证命令变化；
- Stage/prod/Secret/rotation/B11 规则变化；
- 文档权威入口变化。

维护原则：

1. 优先更新“如何从代码重建”，少固化易漂移计数；
2. 同步 `docs/README.md` 导航；
3. 架构事实进 `system-overview.md`，开发流程进本目录，规划状态进 roadmap/ledger，决策理由进 ADR，运行证据进 dated review；
4. 不把聊天记录、逐日流水、截图、测试输出或真实凭据写入本文；
5. 修改后至少执行：
   `python3 -m pytest tests/test_architecture_contract.py tests/test_api_docs_contract.py tests/test_source_conventions.py -q`、
   `python3 tools/quality/source_conventions.py` 和 `git diff --check`；仓库当前没有独立 Markdown link checker，
   新增或修改链接时应逐一验证目标路径，若以后引入自动工具再把命令写入 CI 与本文；
6. 若本文与源码冲突，先纠正文档，不通过改代码迎合过时叙述。

---

## 21. 一页式接手清单

```text
[ ] 捕获 branch / HEAD / porcelain v2 / staged / unstaged / untracked
[ ] 确认没有 reset / clean / restore / stage-all / commit / push 权限
[ ] 阅读 docs 治理 → 架构 → 人工接手 → 标准 → roadmap → ledger → ADR
[ ] 对任务执行 codegraph context/trace/impact，再读当前源码和测试
[ ] 明确唯一 owner、事实源、输入输出、存储、consumer 和失败语义
[ ] 检查 Java/Python/frontend/SDK/API/schema/config/deploy/CI/doc 的完整变更面
[ ] 先写或确认能复现原缺陷的 RED，再最小实现，再 GREEN
[ ] 运行 focused gate，再运行受影响的完整门禁
[ ] 做独立 adversarial review；失败 reviewer 必须恢复或替换
[ ] 区分 IMPLEMENTED_OFFLINE 与 RUNTIME_PENDING
[ ] 检查 secret/generated artifacts 和最终 git diff
[ ] 不把 mock/static/client dry-run/旧报告写成真实运行成功
[ ] 输出会话交付模板，保留所有禁止项和未执行项
```

只要遵循这套协议，即使本文中的局部事实已经过时，新的 AI 也能从最新仓库重建可信的项目全貌，而不是继承一个静态、不可验证的历史叙述。
