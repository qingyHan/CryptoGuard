# CryptoGuard 架构与数据流程

本文是接手入口，按源码说明职责和调用关系，不代替运行验收。代码与本文冲突时以代码为准；阶段门禁、失败记录和开放项见 [项目整体收尾](../backend-review/12-项目整体收尾.md)。

## 1. 项目定位与能力边界

CryptoGuard 围绕加密资产行情建设实时异常检测和研判工作台：多交易所采集、流式质量处理、告警与 CEP、策略回测和模拟盘，以及利用业务证据的 AI 解释。Java 持有业务事实、权限和状态，Python 承担 Agent/LLM 编排及自然语言规则编译。当前代码不提供实盘账户下单能力，模拟盘结果不代表实盘执行效果。

Python `agent/tool_registry.py` 的默认工具是事实查询工具；Agent 通过工具观察辅助回答。`agent/evidence.py` 校验来源、载荷结构、有效记录与标的等资格，并明确声明不替代逐主张校验或全局历史时点校验。因此，有合格工具证据不等于模型的每一句解释都已被事实证明。

来源、未知与降级是显式合同的一部分，但不能据此宣称所有链路都已完成审查。剩余读链、可观测性和全部署拓扑仍须按收尾矩阵复核。

## 2. 技术栈与模块

Java 聚合构建包含 common、collector、flink-jobs、cognition、api-service 五个模块；JDK 版本约束见根 `pom.xml`。Python 侧车和 SDK 使用各自的 `pyproject.toml` 与锁文件。前端使用 React 19、TypeScript 7，准确依赖版本以 `crypto-frontend/package.json` 和锁文件为准。部署镜像标签以 Compose/K8s 为准，标签并不保证所有实际运行版本已锁定。

| 模块 | 当前职责与入口 | 边界及待审事项 |
|---|---|---|
| `crypto-common` | 公共实体、Kafka/Redis 合同、CEP IR、指标及完整特征工厂；`lineage/MarketDataJdbc` 共享 JDBC 列绑定 | 公共绑定器使用 JDK SQL 接口，连接创建和生命周期由调用方持有；不能再描述为“不含 JDBC” |
| `crypto-collector` | 交易所 WebSocket、租约领导权、DQ、融合报价、Kafka 生产与归档 | `CollectorLeadershipCoordinator` 用 Redis 租约和本地单调时钟限制失权外发；启用 DQ 控制时启动读取失败须等待恢复 |
| `crypto-flink-jobs` | `src/main/java/com/crypto/flink/job/` 中带 main 的 10 个类 | 默认提交 7 个，3 个可选；没有历史回填作业，清单见下文 |
| `crypto-cognition` | Java 证据端口、`EvidenceGraphBuilder`、确定性 Why/Ops/叙事降级及案例库访问 | 不持有 Agent 多轮会话；自然语言 CEP 编译由 Python 承担 |
| `crypto-api-service` | 公共 REST/STOMP、认证与租户授权、业务状态、回测/模拟盘、模型及存储治理；侧车网关与内部事实接口 | `cognition/sidecar/InternalDataController` 仍直接查询 JDBC，是边界未完全收敛的事实，不把“控制器无 SQL”写成已达成结论 |
| `crypto-cognition-py` | FastAPI 侧车、LangGraph Agent、LLM 网关、CEP 编译、解释与线性模型推断 | 通过 Java 内部事实接口查询业务；直接维护会话账本并写 LLM 调用审计 |
| `crypto-cognition-sdk` | Python 研究脚本使用的 Java 公共认知 API 客户端 | 公共用户凭据；不以内部令牌调用 `/api/internal/**` |
| `crypto-frontend` | React 工作台；`app / routes / pages / domains / shared` 分层 | HTTP 防腐层、实时 Hub、内存 access token、HttpOnly refresh Cookie；详细契约见 [前端方案](../frontend-rebuild/README.md) |

## 3. 真实主链与运行依赖

```mermaid
flowchart TD
    EX["OKX / Binance / Bybit WebSocket"] --> COL["collector：来源报价、DQ、融合"]
    COL --> REDIS[("Redis：报价、源状态、控制")]
    COL -->|"原始成交/盘口与隔离事件"| KAFKA[["Kafka"]]
    COL -->|"融合快照"| CH[("ClickHouse")]
    COL --> LAKE["Parquet 湖仓文件"]
    KAFKA --> FLINK["Flink 作业"]
    FLINK --> CH
    FLINK --> REDIS
    FLINK -->|"K 线、告警及 DQ 事件"| KAFKA
    KAFKA --> API["Java API"]
    API <--> MYSQL[("MySQL：业务与维护任务")]
    API <--> PG_CASE[("PostgreSQL：案例库")]
    API <--> CH
    API <--> REDIS
    API <-->|"独立内部令牌；用户请求附主体签名"| PY["Python 侧车"]
    PY <--> PG_CHAT[("PostgreSQL：会话账本")]
    PY -->|"LLM 调用审计"| CH
    API -->|"REST / SSE / STOMP"| FE["React 前端"]
```

### 3.1 Kafka、K 线与特征

- `KafkaTopics.contracts()` 登记主题合同；具体主题与保留配置查该类和主题初始化工具。输入解码通过 `KafkaDecodedSource`，畸形消息路由至 `crypto-ingest-malformed`；不能把解码器的毒消息处置等同任意业务算子都不会失败。
- `docker/flink/submit-jobs.sh` 默认提交 `TradeIngestJob`、`DwdEtlJob`、`KlineAggregationJob`、`FeatureSnapshotJob`、`DqDiagnosticJob`、`TrustScoreRollingJob` 和 `CrossSourceValidator`。`DepthLiquidityJob`、`CepRuleRuntimeJob`、`CrossExchangeArbitrageJob` 分别受 `FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB`、`FLINK_INCLUDE_CEP_JOB`、`FLINK_INCLUDE_ARBITRAGE_JOB` 控制，脚本缺省均为 false；实际环境可覆盖。
- 原始成交进入 ODS，DWD 规范化后的成交驱动 K 线聚合。`KlineAggregationJob` 同时写规范 DWS、Kafka K 线和兼容 `kline_data`。来源 topic UUID/分区合同和逐分钟来源修订限制版本胜出；冷启动缺前缀窗口隔离，checkpoint 恢复保留已确认边界。
- `FeatureSnapshotJob` 与 API 当前窗口补偿共用 `TechnicalFeatureSnapshotFactory` 和 `MarketDataJdbc`。1m 正式观察窗为 120 根，其他周期读取相应配置。事实同步写成功后追加发布确认，读取按来源修订收敛；历史证据先按决策时点限制确认，再挑选胜出版本。
- `HistoryBackfillJob` 已移除。开发期合同变更按用户 D32 清理受影响旧数据并重新采集，不迁移或回算旧数据。新合同发布要求写入方、读取方、Kafka 格式和状态一起协调；当前未在项目环境执行数据清理或部署。

### 3.2 存储模式所有者

| 存储 | 当前模式维护方式 | 版本和边界 |
|---|---|---|
| MySQL | 独立 Flyway migrator 执行 `docker/mysql/migrations/`；API 查询业务表 | `flyway_schema_history` 记录迁移。`MysqlSchemaHealthIndicator.health()` 是 readiness 读取检查，配置进入 readiness 组，不是启动失败钩子；不能用最低版本检查代替完整迁移核验 |
| ClickHouse | 独立 migrator 执行 `docker/clickhouse/init/schema-*.sql` | `docker/clickhouse/migrate.sh` 核对已应用文件、顺序和 SHA-256，写 `schema_migration_history`；DDL 多语句不提供跨语句事务。API `ClickHouseSchemaInitializer` 启动只读校验，当前同时包含替换表、追加事实表及收敛视图，不能概括为全是 ReplacingMergeTree |
| PostgreSQL | 初始化 SQL/Java `PgvectorClient` 维护案例库；Python `agent/session_store.py` 建表、补列和建索引 | 两个应用有各自的启动/运行时 DDL；不具备与 MySQL 等价的统一迁移版本账本，不能宣称全存储统一回滚 |
| Redis | 生产代码、Lua 和键/载荷协议维护运行状态 | 无关系表迁移账本。DQ v2 等载荷升级需协调生产者、消费者和旧临时状态 |
| Kafka / 湖仓 | 主题合同与初始化工具；collector 归档代码和部署路径 | 不把 Kafka checkpoint 或 Parquet 文件当成数据库迁移版本 |

新 ClickHouse 行情迁移只允许受影响旧表为空后建立新合同，不复制旧行、不在 API 启动时换表；具体停写、数据和旧状态边界见收尾记录。保留策略控制清理任务，表 TTL 是独立 schema 约束，策略修改不会自动修改 TTL。

### 3.3 Java ↔ Python 与执行闭环

Java 的公共 `/api/cognition/**` 经 `CognitionSidecarGateway` 调用 Python；Python 通过 Java `/api/internal/**` 取得业务证据。Java → Python 使用 `COGNITION_PY_INTERNAL_TOKEN`，反向使用独立 `JAVA_API_INTERNAL_TOKEN`；用户请求另附 `COGNITION_PRINCIPAL_SIGNING_SECRET` 签名的主体与 scope。轮换接收窗口、代理封锁及多租户边界分别需要对应验收，不因存在配置名就视为有效。

`AlertServiceImpl` 把摄取凭据、告警和通知任务放入 MySQL 事务；`AlertNotificationDispatcher` 先短事务认领，事务外 HTTP，再短事务按凭据写回。它不承诺外部渠道 exactly-once。ADMIN 的告警/策略管理限本租户，跨租户存储维护要求 OPS；详见 [维护任务合同](../development/maintenance-ownership-and-recovery.md)。

CEP IR v2 区分同一时点 `ALL` 与先后 `SEQUENCE`，独立输出 `CEP_RULE_MATCH` 和条件证据。`BacktestDataService` 为实际有序输入建立摘要，回测任务/结果/标签联合提交。`PaperTradingFeedPlanner` 逐根恢复已收盘 K 线、标记恢复计算，遇缺口停喂。上述是代码实现边界，不替代真实数据库、故障竞争和部署验收。

## 4. 门禁命令与证据边界

| 检查 | 命令/入口 | 实际范围 |
|---|---|---|
| 源码规范 | `python tools/quality/source_conventions.py` | 约定的命名、注释、时区和边界规则；不是一般正确性证明 |
| 根契约 | `python -m pytest tests -q` | 跨模块静态合同和脚本行为；假 CLI/合成响应不等于已在真实集群部署 |
| Java | `python3 tools/quality/bootstrap_mybatis_backport.py` 后运行 `mvn verify spotbugs:check`，另执行 `python tools/quality/spotbugs_baseline.py` | verify 才包含原 JaCoCo 下限；SpotBugs 插件和递减基线分别检查。默认排除/条件跳过的基础设施测试须另行统计并实际执行 |
| OpenAPI | `tools/api/openapi_diff.py`，按 CI 参数调用 | 独立契约步骤，不由普通 Maven test 自动覆盖 |
| Python | 各项目 `ruff check`、`ruff format --check`、`pytest`，参数见项目/CI 配置 | 锁定依赖、测试选择和覆盖率按项目配置；PostgreSQL 条件测试需要真实隔离实例，不将 skip 当通过 |
| 前端 | 在 `crypto-frontend` 执行 `npm run verify:full` | 静态、覆盖率、契约、构建/产物/性能、E2E、Docker 视觉；快照更新须人工批准。具体测试数量与候选哈希记录在对应实际验收中 |

门禁必须对应同一候选输入；旧通过记录不自动覆盖新改动。完整收尾尚需供应链安全扫描、隔离部署验收与全矩阵复审，不能据此页面标题或局部门禁宣称生产就绪。
