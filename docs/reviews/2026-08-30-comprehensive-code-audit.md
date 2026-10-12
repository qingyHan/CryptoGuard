# 2026-08-30 全仓逐行级代码审查与问题裁决（基线与本轮修复核验）

审查对象：当前工作树 `master`，基线提交 `716da6f`（`fix: close verified cross-layer contract gaps`），并包含 2026-08-31 本轮未提交的根因修复。

对照材料：`docs/reviews/2026-08-30-deep-code-review-findings.md`。该文件是用户提供的未跟踪文件，报告自身以 `563674d` 为基线，因此不能直接把其中的结论当作当前版本事实。

本文件保留原始逐项证据，供审查追溯；**当前源码状态、修复结果和剩余门槛以“本轮修复核验”和“当前问题裁决矩阵”为准**。历史章节中的 C 只表示当时基线确认过问题，不代表该问题在本轮修复后仍然存在。

> **状态说明（2026-08-31）**：本文件中的“已修复”矩阵和测试数字是上一轮整理结果，不能替代当前复核。当前 R1–R10 的最新、较保守结论见 [`2026-08-31-current-r1-r10-verification.md`](2026-08-31-current-r1-r10-verification.md)。该报告记录了交易入口丢弃与 Kafka/DLQ 非原子持久化随后已完成的代码层修复，同时保留真实中间件运行验证、容量降级演练和策略决策门槛；阅读本文件时不得将下文的“全部已处理”理解为当前版本的发布结论。

## 结论摘要

本文件保留上一轮的源码缺陷证据和修复记录；交易入口有损丢弃、Kafka/DLQ 非原子恢复已在后续工作树中完成代码层修复。真实 Kafka/Redis/ClickHouse/Postgres/交易所、Flink MiniCluster、Kubernetes 集群和在线 LLM 仍需运行环境验收，详见最新核验报告。不能把这些外部门槛误报为“已运行通过”。

## 本轮修复核验（2026-08-31）

### 已执行且通过

| 门禁 | 结果 | 证据 |
|---|---|---|
| Java 全量测试 | 通过 | `mvn test -q`，退出码 0 |
| Python 全量测试 | 通过 | `python -m pytest --no-cov -q`：161 passed、12 skipped；跳过项仅需要在线 LLM 或 `TEST_POSTGRES_DSN` |
| 前端单元测试 | 通过 | 82 个测试文件、416 个测试通过 |
| 前端质量门禁 | 通过 | `npm run lint:check`、`npm run build` |
| 源码规约门禁 | 通过 | `python tools/quality/source_conventions.py --check` |
| 部署配置语法 | 通过 | `docker compose config --quiet` |
| 工作树格式 | 通过 | `git diff --check`（仅换行符提示，无空白错误） |
| 契约回归 | 通过 | canonical 文档与基础设施契约测试 33 passed |

### 当前问题裁决矩阵（本节覆盖历史章节的状态）

| 范围 | 当前结论 | 根因处理 |
|---|---|---|
| BLK-1–4 | 已修复 | 来源身份、迟到版本/去重、指标不足语义、工具指标标签均改为服务端约束并有回归测试 |
| MAJ-C1–C11 | C1/C2/C4–C8/C10/C11 已处理；C3/C9 仍有残余 | 融合权重、租约抖动、归档毒丸、DQ 写入、关闭竞态、symbol 规范和连接边界已统一；交易入口压力态仍会丢弃离散事实，Kafka/DLQ 仍是 best-effort |
| MAJ-F1–F10 | 已修复 | 版本生成、sink 重试、DWD 去重、UID、精度、窗口处理、Redis 执行器、回填有界和死代码均已处理 |
| MAJ-F11 / MIN-F9 | 运行时待验 | timer/write 是否由目标 Flink mailbox 串行化需 MiniCluster + checkpoint 验证，静态代码不作“已通过”声明 |
| MAJ-A1–A8、MAJ-AI-01 | 已修复 | access JWT 撤销、Kafka 异常重抛、告警租户/角色条件、WS Principal/AuthContext、内部数据授权和有界审计执行器已闭环 |
| MAJ-P1–P5、MAJ-AI-02–11 | 已修复 | LLM 失败审计、预算账本、Schema fail-closed、工具白名单、证据绑定、取消、回标、提示词隔离和 Java 二次校验已闭环 |
| MAJ-FE1–FE9 | 已修复 | 订阅重建、epoch/refCount、AbortController/generation/in-flight、告警去重和用户队列已统一治理 |
| MAJ-DEPLOY-01–04 | 已修复 | stage 映射、模型 PVC/路径、secondary LLM 注入、Redis 密码/egress 契约已对齐；仍需集群 readiness 实测 |
| MAJ-BIZ-01–04、MAJ-DATA-01–05 | 已修复 | 纸上交易并发、回测最终点、回放时间/版本/冲击、回填 trades 和统一 K 线桶语义已修复 |
| MAJ-G1–G7 | G1–G4、G6–G7 已修复；G5 运行时待验 | CEP/SDK/特征/报告/示例契约已统一；时区需双时区容器写读对齐 epoch 实测 |
| MIN/OBS | 已处理或降级为维护项 | 死代码删除、注释/命名门禁、脚本凭据、训练 URL 边界和契约事实源已更新；剩余运行依赖见第 6 节 |

### 本轮新增并已关闭的真实问题

`NEW-BF-01/02`（回填自定义 ClickHouse 用户与 trades 保真）、`NEW-CEP-01/02`（同刻快照版本、未知 CEP IR 字段拒绝）、`NEW-AI-01/02`（Pydantic 配置边界、单次 LLM deadline/final_answer 上限）、`NEW-TRAIN-01/02`（训练 URL SSRF 边界、horizon 契约）、`NEW-KDJ-01`（`Double.MIN_VALUE` 哨兵）、`NEW-HEALTH-01`（来源健康无硬编码回退）、`NEW-ORDERBOOK-01`（按请求字段填充盘口）、`NEW-SINK-01`（timer/write 同步）、`NEW-SCRIPT-01`（Flink 参数校验与并行度来源）、`NEW-SECRET-01`（本地脚本不回显密码）、`NEW-HISTORY-01`（历史查询 symbol 校验）、`NEW-ASYNC-01`（认知异步写入共享有界执行器）、`NEW-PRIV-01`（AI/CEP/回放/邮件日志脱敏）、`NEW-REPLAY-01`（点赞幂等与匿名贡献者语义）、`NEW-UTC-01`（JDBC 明确 UTC）、`NEW-COLLECTOR-01`（canonical symbol）、`NEW-DEPTH-01`（按组重连）、`NEW-EVIDENCE-01`（证据执行器有界与 case id 唯一）、`NEW-FE-01`（市场缓存/流超时/生命周期）、`NEW-SESSION-01`（孤儿会话归档）、`NEW-SDK-01`（Retry-After、抖动和幂等重试）、`NEW-WS-01`（推送节流 Map 有界）、`NEW-ANALYTICS-01`（重复端点删除）及 `NEW-CONTRACT-01`（契约测试跟随当前 TopicContract/K8s 事实源）均已完成源码修复和针对性回归。

### 仍需外部环境才能完成的门槛

下列项目不是“已确认源码缺陷”，本轮不伪造运行结果：

- Flink MiniCluster 中验证 sink timer/mailbox、checkpoint、savepoint 恢复和迟到事件端到端语义；
- Kafka、Redis（含非空密码）、ClickHouse、Postgres 和交易所 WebSocket 的真实连接、重试、DLT、故障注入与数据对账；
- Kubernetes render、Pod readiness、模型 PVC、secondary LLM、NetworkPolicy egress 和 API→sidecar HMAC 链路；
- `TZ=UTC` 与 `TZ=Asia/Shanghai` 双时区容器对 MySQL/ClickHouse/Postgres 的写读 epoch 对齐；
- 在线 LLM golden 集合、provider usage 计费和 Postgres session 集成（需要有效密钥/DSN）。

## 1. 审查范围、方法和覆盖度

### 1.1 统计口径

使用 `git ls-files` 统计当前已跟踪文件，排除 `target`、`node_modules`、`.venv`、`__pycache__`、`dist`、`build`、`output`、`coverage` 等生成目录。生产/配置代码（排除 `tests`、`docs`、`.github`、`tools`）为 **1,258 个文件、226,985 行**；测试和夹具另有 **18 个文件、98,180 行**。全仓非生成跟踪内容合计 **1,390 个文件、348,610 行**。

### 1.2 并行逐行审查分工

| 审查线 | 实际逐行范围 | 结果 |
|---|---|---|
| Java 数据链路 | `crypto-common`、`crypto-collector`、`crypto-flink-jobs`、认知 Java/SDK 的源码和关键资源；API 的认证、授权、告警、Kafka、认知、回测/纸上交易关键路径 | 发现并复核 C/F/A/G 大部分原问题；API 其余数百个文件未声称全量覆盖 |
| Python/AI | Python Agent/LLM/预算/会话/证据链核心 65 个文件、9,219 行，连同 Java 认知跨服务调用链 | 复核原 P 类问题，新增 AI 权限、证据、预算、回放问题；测试、promptfoo、脚本未全部逐行 |
| 前端/基础设施 | `crypto-frontend/src` 221 个文件、41,612 行；Docker 38 个文件、5,486 行；scripts 6 个文件、1,207 行；CI 5 个文件、512 行；docs 32 个文件、4,959 行；deploy 74 个文件、约 7,198 行 | 原 FE1–FE14 全部可由当前源码复现；新增重连、轮询背压和 K8s stage/模型工件问题 |
| 主审 | JWT/refresh/logout、SecurityConfig、WebSocket/STOMP、内部数据接口、告警 SQL、Kafka ack、Flink 关键聚合、AI 工具/证据门禁、回测/纸上交易 | 对安全和数据写入关键文件逐行打开源码并交叉验证 |

该覆盖度是“实际打开并阅读的文件/行”与模块总量分开记录；没有把抽样、grep 或历史报告冒充全仓逐行覆盖。API 大模块和测试夹具仍有未逐行区域，见第 6 节。

特别说明：Java 主目录合计约 494 个文件、70,561 行（common/collector/flink/api/cognition），本轮对 common/collector/flink/cognition 的全量文件清单与关键函数逐行核对，对 API 仅覆盖认证、授权、WebSocket、告警、Kafka、认知和交易关键路径；不能宣称 70,561 行每一字符均由主审人工复读。

### 1.3 验证级别

- **C（Confirmed）**：当前 HEAD 的源码逻辑足以确定问题，或已用最小复现实验重现。
- **K（Conditional）**：源码问题存在，但是否暴露取决于环境变量、角色、数据形态或部署拓扑。
- **U（Unverified runtime）**：静态迹象明确，需 MiniCluster、容器、固定时区或真实依赖才能确认最终运行表现。
- **D（Dormant/dead debt）**：生产零引用或死代码；不是当前热路径事故，但会误导维护或未来接入。
- **F（False/stale）**：在当前 HEAD 不成立，或原报告把正确行为误判为问题。

## 2. 原审查文档自身的可靠性裁决

### 2.1 数量统计不一致

原文标题写“127 条”，但实际表格 ID 数量为：BLOCKER 4、MAJOR 48、MINOR 97、OBSERVATION 16，合计 **165 条**。MAJOR 章节写 47 条，但 `G1–G7` 实际为 7 条；MINOR 各子章节合计 97 条而标题写 60 条。分布表的合计也因此错误。

这不代表其中每个问题都是虚假，但说明原文不能作为数量或覆盖度证明，必须以当前源码和本报告的逐项裁决为准。

### 2.2 原文声称的基线已过时

原文基线为 `563674d`，当前 HEAD 为 `716da6f`。中间提交已修改认证 cookie、内部 token、模型契约、前端请求、Flink 提交脚本等 76 个文件。因此本报告对每条原问题重新读取当前源码；“历史已修复”只在当前代码和提交差异都能对应时成立。

### 2.3 扫描器输出裁决

原文中 `session_store.py` 的 SQL 注入、MySQL 初始化凭据、Playwright `output` 产物 token 均不应当作为当前生产漏洞：前两者使用参数绑定/环境变量，后者属于被 `.gitignore` 覆盖的生成产物。`auth.js` 的演示 token 只在 `import.meta.env.DEV` 生效，属于低风险开发便利，不是生产凭据。`tools/model/train_signal_model.py` 的训练 URL 边界已改为协议/域白名单，并由测试覆盖。

### 2.4 旧工程审查快照已过时

`docs/reviews/engineering-review-2026-08-30.md` 把前端、Docker/Nginx 等结论写成“已确认修复”，且没有本轮的验证范围。该文件只能作为历史快照，当前事实入口改为本报告；后续不得引用旧快照的“全部通过”结论。

## 3. 原报告逐项裁决

### 3.1 BLOCKER（4 条）

| ID | 当前裁决 | 当前证据与影响 |
|---|---|---|
| BLK-1 | **C** | `crypto-collector/src/main/java/com/crypto/collector/service/BinanceEndpointManager.java:372-390` 无配置时和候选末尾都加入 `wss://stream.binance.us:9443`；`BinanceWebSocketClient.java:135-150` 无论实际端点都写 `sourceExchange=binance`。区域端点返回的数据可能被当作全球 Binance 数据，污染来源身份和融合统计。 |
| BLK-2 | **C** | `crypto-flink-jobs/.../KlineAggregationJob.java` 的 1m→5m/15m/1h 级联窗口允许迟到；`KlineToKlineAggregateFunction.add` 无版本/去重而直接累加 volume、quoteVolume、trades。迟到重发会重复累计。 |
| BLK-3 | **C** | `analytics/RealTimeAnalyzer.java:428-436` 的 insufficient 结果没有设置 RSI，primitive 默认 0；`EnhancedAlertEngine.java:116-125` 直接用 `<30` 触发 RSI_OVERSOLD。样本不足会产生确定性假告警。 |
| BLK-4 | **C** | `crypto-cognition-py/.../observability/metrics.py:7-22` 将任意工具名放入 Prometheus label；`agent/tool_registry.py:219-227` 未注册工具路径也先记录该 label。模型可制造无限 label cardinality，造成内存和抓取 DoS。 |

### 3.2 MAJOR：collector/common（MAJ-C1–C11）

**全部 C。** 逐项证据如下：

- **MAJ-C1** `FusionPriceEngine.java:99-122`：权重归零的 blocked source 仍参与 `avgDq`、coverage、confidence 和 source map，导致低可信源能抬高整体置信度。
- **MAJ-C2** `CollectorLeadershipCoordinator.java:152-173`：续租一次失败即 `leadershipActive=false` 并关闭全部 WS；Redis 瞬时抖动会造成行情空窗和重连风暴。
- **MAJ-C3** `TradeEventProcessor.java:314-317,564-595`：压力态 coalesce 合并 trade 离散事实，静默丢掉成交，CVD/量分布/巨鲸检测在压力期系统性偏低。
- **MAJ-C4** `LakehouseParquetArchiveService.java:145-159,180-208`：failed batch 原样放回，无毒丸重试上限；单条不可序列化记录可无限重试并导致内存增长。
- **MAJ-C5** `LakehouseDlqWriter.java:18-45`：全局锁内同步 `Files.writeString`，队列满时把磁盘 IO 放到 ingress/WS 生产线程，过载形成正反馈。
- **MAJ-C6** `DqMetricsService` 的 `updateDqMetrics/updateLatencyMetrics` 没有生产调用点；监控读取的 `monitor:dq:*` 大部分从不写，面板可能长期显示 0。
- **MAJ-C7** `DataCollectorService.java:440-463` 先关连接再置 runtime inactive；关闭回调可能观察到 active 并发起 fast reconnect。
- **MAJ-C8** `DataCollectorService.java:641-673` 的 Bybit close handler 捕获旧 symbol 集且不校验 client 实例身份，迟到回调可覆盖新订阅。
- **MAJ-C9** `TradeEventProcessor.java:414-422,441-493`：Kafka 回调失败仅日志/计数；DLQ 依赖环境变量魔法开关且默认不启用，非 leader 路径已归档但不进 Kafka，形成实时与归档分叉。
- **MAJ-C10** `CollectorClickHouseConfig` 使用 `DriverManagerDataSource`，ClickHouse 默认开启；半开连接可能阻塞融合调度线程，且超时由底层 OS 决定。
- **MAJ-C11** `FusedMarketScheduler.java:80-100` 只做大小写/trim，不做统一 symbol 规范化；`BTCUSDT` 与 `BTC-USDT` 会读写不同 Redis 键。

### 3.3 MAJOR：Flink（MAJ-F1–F11）

| ID | 当前裁决 | 说明 |
|---|---|---|
| MAJ-F1 | C | `MonotonicRowVersionGenerator` 以本地 wall clock 起步，回填和实时 writer 没有共享/持久化版本；ReplacingMergeTree 可能以历史回填版本覆盖实时值。 |
| MAJ-F2 | C | `AbstractClickHouseSinkWriter.java:181-199` 每次 retry 将 `writtenSoFar` 清零，部分提交后重试会重写已提交前缀。 |
| MAJ-F3 | **F/K** | 当前代码没有配置 Kafka `isolation.level=read_committed`；原文的“必然两分钟延迟”只在下游显式 read_committed 且 checkpoint 为 120s 时成立，不是当前源码的必然事实。checkpoint 事务延迟本身仍需按部署参数评估。 |
| MAJ-F4 | C | `DwdEtlJob` 的 trade 去重 TTL 为 10 分钟；交易所重连补发或重启回补超过该窗口会穿透 DWD。 |
| MAJ-F5 | C | `CepRuleRuntimeJob` 的 operator UID 含 definitionHash，规则 JSON 改变会改变 UID，savepoint restore 不兼容。 |
| MAJ-F6 | C | `DwdEtlJob` 和 sink 对 quoteQty scale>8 直接隔离/丢弃，合法高精度成交被误杀。 |
| MAJ-F7 | C | `CrossSourceValidator` 用全量 ProcessWindowFunction 物化窗口；迟到会再次完整处理并重复发射 DQ 事件，查询没有依赖 FINAL/版本去重。 |
| MAJ-F8 | C | `TrustScoreRollingJob.java:290-350` 用 commonPool 执行阻塞 Jedis；Redis 抖动会耗尽公共线程池并拖垮作业。 |
| MAJ-F9 | C | `HistoryBackfillJob` 只按 symbol 累积 buffer，冷门 symbol 的数据滞留到 close，回填全市场时堆内存无界增长。 |
| MAJ-F10 | D | `PriceChangeCalculator` 等类没有生产引用；其 arrival-order first/last 和无界列表是错误范式，但当前不是热路径。 |
| MAJ-F11 | U | `AbstractClickHouseSinkWriter` 的 timer 与 write 共享 buffer/connection；是否由 Flink mailbox 串行化必须用目标 Flink 版本 MiniCluster 复现，静态代码不能定论。 |

### 3.4 MAJOR：API、安全和数据授权（MAJ-A1–A8）

**全部 C。**

- **MAJ-A1** `JwtRevocationService.revoke` 在生产代码零调用；`AuthService.logout` 只吊销 refresh token。默认 access JWT 可在登出/改密后继续有效约 24 小时。
- **MAJ-A2** 三个 Kafka listener 在 `KafkaConsumerService.java:138-141,220-222,242-244` 捕获异常后不抛出；`DefaultErrorHandler` 无法接管，手动 ack 下后续记录 ack 还可能提交前序 offset，DLT 保护失效。类头 Javadoc 还错误写成 Auto Commit。
- **MAJ-A3** `AlertController.java:301-314` 的过期删除没有角色限制；`AlertServiceImpl.java:742-749` 调用 XML `DELETE FROM alert_records WHERE created_at < ...`，没有 tenant/user 条件。普通用户可跨租户清理。
- **MAJ-A4** `WebSocketConfig.java:99-105` 只 `validateToken`，不检查 `TOKEN_TYPE_ACCESS`，refresh token 可以建立实时连接。
- **MAJ-A5** token 内角色已由 `AuthService` 规范成 `ROLE_*`，WS 又在 108 行加 `ROLE_`，产生 `ROLE_ROLE_ADMIN`；admin topic 的 `ROLE_ADMIN` 检查永远不匹配。现有测试只用无前缀 USER，未覆盖该路径。
- **MAJ-A6** WS 只设置 username+authorities，不设置 `AuthContext` details；`CurrentUserContext.get()` 在 STOMP handler 线程返回 null，租户回退为 1、user 为 null，用户级告警和标记已读语义错误。
- **MAJ-A7** `AuditLogPersistService.persistAsync` 使用未命名 `@Async`，全仓没有默认 `taskExecutor` bean；Spring 会回退 `SimpleAsyncTaskExecutor`，高 RPS 每次创建新线程且无背压。
- **MAJ-A8** `AuthService.login` 捕获任意认证异常后调用 `tryLegacyPlainPassword`，直接将输入和 DB `password_hash` 做明文常量时间比较并升级 hash；没有迁移截止或 feature flag，明文列一旦存在仍是可登录凭据。

另有一个原报告未覆盖的授权问题：**MAJ-AI-01**。`InternalDataController.java:148-172` 的 `/internal/alerts` 直接 `alertRecordMapper.selectList`，没有 tenant/user 过滤；`/internal/alert/{alertId}` 的非数字分支（174-194）直接按 external `alert_id` 查询。内部 token 保护的是服务边界，不是最终用户授权；Python 工具或外部 `/api/cognition/why/{alertId}` 可以把这条路径暴露给普通用户。该问题为 **C，P0**。

### 3.5 MAJOR：Python/AI（原 MAJ-P1–P5 及新增）

| ID | 当前裁决 | 证据 |
|---|---|---|
| MAJ-P1 | C | Gateway 模板降级用 `asyncio.create_task` fire-and-forget；primary/secondary 异常路径不写 LLM 调用日志，失败时段无法审计。 |
| MAJ-P2 | K/C | `agent.py:182-208` 在非 prod 且未配置 principal secret 时信任 body/query `user_id`；演示/staging 默认配置可伪造他人会话。生产有 fail-closed，但环境门禁不足。 |
| MAJ-P3 | C | `BudgetReservation` 不保存 reserve 时的 day/month key，settle 跨午夜重新计算 key，旧账本预留无法正确释放。 |
| MAJ-P4 | C | provider usage 缺失按 0 结算；预算只按输出 `budget_tokens` 预留，输入 messages（可达 128KB）未计入，兼容 provider 可造成低估。 |
| MAJ-P5 | C（利用路径 U） | JSON Schema 校验器静默忽略 `items/prefixItems/exclusive*/multipleOf/minProperties/format`，未知 type fail-open，递归无深度上限。当前工具 schema 尚未使用全部关键字，但校验器契约本身不安全。 |
| MAJ-AI-02 | C | `state_graph.py:270-356` 根据 query 只向模型暴露有限工具，但 dispatch 没有检查 `call.name` 是否属于 state 的 allowed tools，只要名字在全局 registry 即可执行，破坏 least privilege。 |
| MAJ-AI-03 | C | `state_graph.py:281-299` 的 evidence gate 只检查“任一成功项目证据”，不绑定请求 symbol/query；模型可用 ETH 证据点亮 BTC 请求并返回 `grounded=true`。 |
| MAJ-AI-04 | C | `why_engine/why_service.py:110-122` 将 Java payload 原样拼入 user prompt，system prompt 未声明 evidence 是不可信数据、不得执行其中指令；市场 metadata 可构造 prompt injection。 |
| MAJ-AI-05 | C | `EvidenceGraphBuilder.java:45-49,99-172` 每次创建虚拟线程执行器；`orTimeout` 只让 future 完成，不取消阻塞 supplier，且没有 `@PreDestroy/close`。超时请求会遗留底层任务/连接。 |
| MAJ-AI-06 | C | `CaseLibraryService` 回标以 `LocalDateTime.isEqual(trigger+30m/+2h)` 精确匹配；告警时间含任意秒/毫秒而 K 线 closeTime 是交易/桶时间，几乎不会命中，案例长期 WAITING/DATA_UNAVAILABLE。 |
| MAJ-AI-07 | C | `DecisionJournalAspect.java:39-74` 在 DTO 没有 userId 时默认 `userId=1L`；真实用户反馈、CEP/replay 行为会错误归档到用户 1。 |
| MAJ-AI-08 | C | LLM response token 字段无 `ge=0`，负 usage 可生成负成本并释放超额预算；Gateway/client 初始化没有并发锁，多请求首访可能创建多个 AsyncOpenAI/连接。 |
| MAJ-AI-09 | C | `diagnostics/data_quality.py:18-42` 仅验证 LLM 返回的枚举/数值形状，不验证 cause 是否对应非零计数、confidence 是否受 `count/total` 约束；模型可返回与事实计数矛盾的 DQ 结论。 |
| MAJ-AI-10 | C | `diagnostics/operations.py:17-40` 对 runtime evidence 只做大小限制，未要求 source/provenance，也未把 cause/confidence/remediation 与观测指标绑定；合法 JSON 形状即可成为无证据运维诊断。 |
| MAJ-AI-11 | C | Java `WhyEngineService.java:98-112` 收到 Sidecar 结果后只检查 summary 非空，不调用 Java `CitationLinter`、不校验 nodes/citations 与 ranked evidence 的一致性；Sidecar linter 或网关契约漂移时，伪造引用会直接进入 API。 |

### 3.6 MAJOR：前端、部署和业务引擎

- **MAJ-FE1–FE6：C。** 当前仍可复现：按 symbol 的共享订阅只保留首个 callback；arbitrage/DQ feature 订阅无真实工作区调用；`initWebSocket` 无 in-flight guard；首次失败未 deactivate ghost client；K 线/对比面板请求无代数或 AbortController；Dashboard 每 60 秒无去重地 `addAlert`，并会用 10 条结果覆盖全局 unread 或擦掉 WS 数据。
- `AlertWebSocketController.java:74-149` 的 `@SendTo("/topic/alerts/*")` 将未读数、已读状态和统计广播给所有订阅者，而不是当前 Principal 的 `/user/queue`；结合 MAJ-A6 的上下文缺失，属于 P1 数据隔离问题。
- **MAJ-FE7（新增，C）**：`websocket.js:163-168,248-299,339-360` 重连后 `subscriptions` Map 未清空，`safeSubscribe` 认为 core/price topic 已存在而跳过重新订阅；UI 显示 connected，但实时数据已静默失效。
- **MAJ-FE8（新增，C）**：`initWebSocket` 在 await token/import 期间若组件卸载并 `closeWebSocket`，后续 Promise 无 epoch/refCount 校验仍会 activate client，产生无消费者 ghost 连接。
- **MAJ-FE9（新增，C）**：Dashboard `dataFlowTimer` 每 2 秒触发 5 个接口，无 in-flight/Abort 门禁；慢请求会叠加，故障时请求数无界增长。分析工作台的多个并行请求也没有 symbol generation 校验。
- **MAJ-DEPLOY-01（新增，C）**：`deploy/k8s/overlays/stage/configmap-patch.yaml:6-8` 写 `ENV: stage`，而 `ServiceSettings.env` 只允许 `dev|test|prod`。已用 `uv run ... ServiceSettings` 最小实验重现 Pydantic `ValidationError`，stage 侧车不能启动。
- **MAJ-DEPLOY-02（新增，C/K）**：K8s 只把 `model-training-artifacts` PVC 挂到 API 的 `/app/var/model-training`；cognition-py 没有 `COGNITION_MODEL_ARTIFACT_PATH/DIR` 和模型 PVC，Dockerfile 只创建 `/app/models`。`LinearArtifactStore.load` 要求本地 hash 工件，预测会变成 UNAVAILABLE；若发布契约要求模型信号，这是部署能力缺口，若刻意关闭则必须显式标记能力降级。
- **MAJ-DEPLOY-03（新增，K）**：`docker-compose.yml:252-260` 的 Redis 只启用 AOF，没有 `requirepass`；但 API、collector、sidecar 在 `REDIS_PASSWORD` 非空时会发送 AUTH。`.env.example` 为空时不暴露，若部署者按安全要求设置密码则所有 Redis 操作认证失败，而现有 `redis-cli ping` healthcheck 仍会返回健康，形成“健康但业务不可用”。
- **MAJ-DEPLOY-04（新增，C）**：`Set-K8sProductionSecrets.ps1` 的 secret 名称包含 `LLM_SECONDARY_*`，但 values/applicationValues 只解析和写入 PRIMARY；K8s cognition-py Deployment 也只注入 primary 变量。文档宣称的 primary→secondary→template 降级链在生产没有备用模型，主模型故障时直接跳模板。
- **MAJ-BIZ-01（新增，C）**：`PaperTradingPersistenceService.saveSnapshot` 先读 position/tradeCount 再 update/insert，没有锁、版本号或幂等键。并发 `onBar/feedRealtime` 会互相覆盖 engine state，trade_index 还可能冲突，造成 lost update。
- **MAJ-BIZ-02（新增，C）**：`BacktestTradingEngine.closePosition` 强平后只更新 cash/trades，不追加最终 equity point；`BacktestMetricsCalculator` 的 max drawdown、Sharpe、Sortino 使用旧曲线，而 finalCapital 使用已强平现金，指标口径不一致。
- **MAJ-BIZ-03（新增，C）**：`CounterfactualReplayService.java:87-116` 查询链上 transfer 只按 tx_hash+symbol，不约束 event_time 与目标窗口；同文件 K 线查询无 `FINAL`/argMax(version)，ReplacingMergeTree 重复版本会重复进入轨迹。
- **MAJ-BIZ-04（新增，C）**：反事实冲击 `maxImpactPct=(amount/10M)*0.005` 无上限；异常大额会产生负价格或数值异常，控制器也未限制该输入域。
- **MAJ-DATA-01（新增，C）**：`DwdEtlJob.TradeQualityGate.determineInvalidReasonCode` 和 `TradeEvent.isValid` 没有要求 `sourceExchange/sourceSymbol` 非空；`DwdTradeClickHouseSink` 对空来源写入空字符串。DWD 会接收来源身份缺失的交易，而跨交易所分析又过滤空来源，造成不同下游口径不一致。
- **MAJ-DATA-02（新增，C）**：`TradeEventEnricher.normalizeSource` 对 null、空串、拼写错误和未知交易所统一回退为 `okx`。来源身份一旦丢失就不可追溯，融合价、DQ 和审计会把未知数据计入 OKX。
- **MAJ-DATA-03（新增，C）**：`HistoryBackfillJob.java:113-120,266-287` 的 ODS 查询不读取 `trades`，构造 DWS K 线时将成交笔数固定为 0。历史回填会把真实交易笔数覆盖为 0，影响量能指标、告警和回放。
- **MAJ-DATA-04（新增，C）**：`MarketDataServiceImpl` 的非 canonical 周期聚合按排序后的“每 N 条”分组，不按 `open_time` 时间桶分组，也不处理缺失分钟；稀疏数据会把跨时间段的 K 线拼在一起，时间边界和成交量均错误。
- **MAJ-DATA-05（新增，C）**：生产 K 线 `closeTime` 由 `KlineWindowBoundaryFunction` 写成 `windowEnd-1ms`，而 ClickHouse `DateTime` 只有秒精度；`FeatureVectorizer` 要求相邻 `openTime == previous.closeTime`，在生产边界下连续 1m K 线必然被判 `non_contiguous_1m_bars`，案例建档/召回失效。

部署相关的 P2 事项：`deploy/k8s/base/network-policy.yaml` 只允许 cognition-py 出站 TCP 443，而生产 Secret 脚本对 LLM URL 只校验 HTTPS scheme/host、允许 8443/9443 等自定义端口；两者契约不一致。`crypto-cognition-py/main.py:81-99` 的 session store 初始化只重试 5 次，失败后记录错误且没有后台恢复，Postgres 晚启动会使持久化 chat 一直 503。

其他 AI 质量事项：`LlmSettings` 的价格、超时和重试配置没有非负/有限值约束；月报和聚合报告 prompt 没有把历史决策/claim 标为不可信数据；这些是 P2 级配置与 prompt 治理问题，不应被现有 Pydantic 形状校验掩盖。

### 3.7 MAJOR：认知 Java/SDK（原 MAJ-G1–G7）

- **G1 C**：Java/Python CEP 编译器在 GT/GTE、窗口单位、VOLUME 倍数语义上漂移。
- **G2 C**：Java Why 主路径 `findSimilar` 没有排除当前 `case_id`，已完成案例可自召回；内部 recall 端点虽有排除，不能修复主路径。
- **G3 C**：SDK `post_outcome_pct` 默认 0.0，Java 缺失字段被误解为零收益；WhyResponse 丢失 execution/degraded/provenance。
- **G4 C**：30 维特征第 30 维没有跨 symbol 归一，L2 距离会被 BTC/DOGE 数量级支配；相似度语义不是 cosine。
- **G5 U**：`Timestamp.valueOf(UTC LocalDateTime)` 的最终偏移方向必须在非 UTC JVM/容器中实测；代码链存在时区风险，但默认 UTC CI 不能证明 8 小时方向。
- **G6 C**：`NarrativeReportService` 对高危告警无 SQL LIMIT，并用无界虚拟线程并发跑完整 Why 链。
- **G7 C**：SDK README 首个 `chat.send` 示例缺少 Java/Python 契约要求的 `request_id`，按当前签名会 TypeError。

## 4. 原 MINOR 条目裁决

以下矩阵按原报告 ID 给出当前状态。`C` 表示代理逐行复核且当前源码仍成立；`F` 表示当前代码已证明原判断不成立；`D` 表示死代码/无生产引用；`K` 表示配置或运行条件依赖；`U` 表示必须运行时确认。

### 4.1 collector/common

`MIN-C1 C`、`C2 C`、`C3 C`、`C4 C`、`C5 C`、`C6 C`、`C7 D`、`C8 D`、`C9 D`、`C10 C`、`C11 D`、`C12 C`、`C13 D`、`C14 D`、`C15 C/K`、`C16 F`、`C17 C`、`C18 C`、`C19 C`、`C20 F`。

关键裁决：`MIN-C16` 的 SQL quote 当前确实做了反斜杠和单引号转义（`ClickHouseFusedTickerWriter.java:88-90`），原报告把技术债误写成漏洞；`MIN-C20` 的 `@ConditionalOnMissingBean` 是 Spring bean 定义阶段语义，不是扫描顺序问题。

### 4.2 Flink

`MIN-F1 D`、`F2 F`、`F3 C`、`F4 C`、`F5 C`、`F6 C`、`F7 C`、`F8 C`、`F9 U`、`F10 C`、`F11 C`、`F12 F`、`F13 C`、`F14 C`、`F15 C`、`F16 D/C`、`F17 C`、`F18 C/K`、`F19 C`、`F20 C`。

关键裁决：`MIN-F2` 的 `Double.MIN_VALUE` 在当前正价域并不等于负无穷，实际错误条件尚未成立，保留为代码味道；`MIN-F12` 当前异常/解析路径均调用 `resultFuture.complete`，HttpClient 也没有需要显式 close 的生命周期，因此原“永不 complete”结论为 F；`MIN-F9` 需要目标 Flink 序列化/恢复运行验证。

### 4.3 API

`MIN-A1 C/K`、`A2 C/K`、`A3 C`、`A4 C`、`A5 C`、`A6 C`、`A7 C`、`A8 C/K`、`A9 C/K`、`A10 C`、`A11 C`、`A12 C`、`A13 C`、`A14 D`、`A15 C`、`A16 C`、`A17 C`。

`MIN-A8` 在当前 `SecurityConfig.java:49-61` 确实 `permitAll` `/actuator/prometheus`，但是否可被外部访问取决于 management 端口/反向代理；它不是“原文已修复”。`MIN-A11` 当前仍使用 `queryForMap`，无记录时进入 503 catch，而不是稳定的 404，故仍 C。

`MIN-F18` 需要拆分：脚本中的 `DQ_DIAGNOSE_API_URL=http://crypto-api:8080` 与 compose 服务名一致，原文关于 `crypto-api/api-service` 的冲突是 F；但脚本把多个 Flink 作业 parallelism 硬编码为 1，而作业默认值为 2/4，部署参数漂移仍 C/K。

### 4.4 Python/AI

`MIN-P1 C`、`P2 C`、`P3 C/K`、`P4 C`、`P5 C`、`P6 C`、`P7 C`、`P8 C`、`P9 C`、`P10 C`、`P11 C`、`P12 C/K`、`P13 C/K`、`P14 C`、`P15 C`。

其中 `MIN-P8` 已由源码交叉确认：`brief.py` 生成 `brief:<alert>:<step>:<action>`，CitationLinter 的引用正则不能解析 `:`/`.`，导致简报引用校验在该路径失效。`MIN-P5` 的观察压缩和 64KB final 帧限制仍会把过短/过度截断的数据交给模型，属于真实质量风险。

### 4.5 前端

`MIN-FE1`–`MIN-FE14` **全部 C**。除原文所列问题外，`loadCompareData`、`loadPrimaryAnalysisData`、`loadGovernanceData` 等也缺少 generation/Abort 门禁，已并入 MAJ-FE5/MAJ-FE9 的统一异步请求治理。

### 4.6 cognition Java/SDK

`MIN-G1 C`、`G2 C`、`G3 C`、`G4 C`、`G5 D`、`G6 C`、`G7 C`、`G8 C`、`G9 C`、`G10 C`、`G11 C`。

`MIN-G2` 已升级为 MAJ-G2/MAJ-AI-06 的证据链问题；`MIN-G5` 的 Java CitationLinter 当前无生产调用，属于 D，但 Python brief 路径仍有独立的 MAJ-P8 问题。

## 5. 新增问题清单（原文未列）

为避免在代码中引入无法理解的规划标记，本报告只在文档中使用稳定 ID；不得把这些 ID 写回生产注释。

| ID | 级别 | 问题 | 影响 |
|---|---|---|---|
| NEW-01 | P0 | 内部告警/非数字 alertId 绕过用户授权 | 跨租户证据泄露和 Why 分析 |
| NEW-02 | P0 | Agent dispatch 不执行 state allowed-tool allow-list | 模型可调用未暴露工具，最小权限失效 |
| NEW-03 | P0 | Prometheus 任意工具名 label | 模型可触发指标基数 DoS |
| NEW-04 | P0 | Flink 迟到级联重复累计、RSI insufficient 默认 0 | 交易量和告警事实错误 |
| NEW-05 | P1 | WebSocket 重连不重订阅、全局 topic 广播、AuthContext 缺失 | 实时数据静默中断、用户统计/已读互相污染 |
| NEW-06 | P1 | EvidenceGraph 超时不取消任务，执行器不关闭 | 重复 Why 请求耗尽线程/连接 |
| NEW-07 | P1 | 案例回标精确等值时间 | outcome 几乎永远无法成熟，反馈闭环失真 |
| NEW-08 | P1 | K8s stage env 不被 Python 配置接受 | stage 部署直接失败 |
| NEW-09 | P1 | 模型工件未挂载到侧车 | 模型预测持续 UNAVAILABLE 或静默降级 |
| NEW-10 | P1 | 纸上交易并发 lost update | 账户状态、成交记录丢失/冲突 |
| NEW-11 | P1 | 回测强平后曲线未追加最终点 | finalCapital 与风险指标使用不同状态 |
| NEW-12 | P1 | 反事实回放无事件时间约束、无版本去重、冲击无上限 | 错配链上证据、重复 K 线、负价格/异常数值 |
| NEW-13 | P1 | DecisionJournal 默认 userId=1 | 行为反馈错归属，月报和训练数据失真 |
| NEW-14 | P1 | Why prompt 未隔离不可信 evidence payload | 市场 metadata 可注入指令影响模型输出 |
| NEW-15 | P1 | Dashboard/分析工作台高频请求无背压/代数 | 慢依赖时并发请求无界、旧数据覆盖新视图 |
| NEW-16 | P2 | LLM usage 负数/客户端初始化竞态 | 预算和成本账不可信，首请求资源泄漏 |
| NEW-17 | P2 | local-minimal-up 在日志输出管理员密码 | 本地终端/CI 日志可泄露凭据；便利默认不应明文回显 |
| NEW-18 | P1 | Redis 密码配置与 compose 服务不一致 | 非空密码配置下容器 healthcheck 假绿、业务全量 AUTH 失败 |
| NEW-19 | P1 | DWD 质量门禁允许来源字段为空 | 数据源身份、跨源校验和下游统计口径分叉 |
| NEW-20 | P2 | 脚本入口文件 mode 为 100644 | Linux/macOS/WSL 直接执行 README 命令 Permission denied |
| NEW-21 | P1 | K8s secret/deployment 未注入 LLM secondary | 声明的备用模型链路在生产不可用 |
| NEW-22 | P2 | K8s egress 仅放行 443，而 LLM URL 校验允许自定义 HTTPS 端口 | 合法配置部署后被 NetworkPolicy 静默阻断 |
| NEW-23 | P2 | Sidecar session store 启动重试耗尽后不自动恢复 | Postgres 短暂启动晚于 5 次重试会让持久化 chat 永久 503，需重启进程 |
| NEW-24 | P2 | LLM 价格/超时配置未限制负数、NaN 或无效范围 | 成本账可写入负数/NaN，错误超时配置在运行时才失败 |
| NEW-25 | P2 | GitOps `CreateNamespace=true` 与预创建 namespace/UID 门禁矛盾 | Argo 可绕过发布前置身份校验自行创建 namespace |
| NEW-26 | P1 | DQ LLM 结论未与计数/观测事实绑定 | 模型可返回不存在的 cause/confidence，污染诊断和自动化决策 |
| NEW-27 | P2 | 运维诊断 evidence 没有 provenance/事实门禁 | 形状正确但无依据的模型结论会进入响应 |
| NEW-28 | P2 | 前端多组 API export 只有定义无生产调用点 | 旧 REST 路径和函数增加维护面，需按 consumer 清单删除/隔离 |
| NEW-29 | P1 | Java Why 层不复核 Sidecar citation/nodes | 认知服务边界漂移时伪造证据可直接进入 API |
| NEW-30 | P1 | TradeEventEnricher 将未知来源伪标为 OKX | 来源统计、融合价和 DQ 审计不可追溯 |
| NEW-34 | P1 | HistoryBackfill 将 K 线 trades 固定写 0 | 历史回填破坏成交笔数和所有依赖量能的指标 |
| NEW-35 | P1 | 非 canonical K 线按条数而非时间桶聚合 | 数据缺口时跨时段拼柱，OHLCV 和边界错误 |
| NEW-36 | P1 | K 线 closeTime 毫秒/秒精度与案例向量连续性契约冲突 | 生产案例向量化必然失败，召回/反馈闭环失效 |
| NEW-31 | P2 | K8s NetworkPolicy 未明确 Prometheus scraper 访问路径 | 独立监控 namespace 可能被阻断，指标静默缺失（U） |
| NEW-32 | P2 | collector Alpine standalone healthcheck 依赖未确认的 `pgrep` | 未安装 procps 时探针永远失败（U） |
| NEW-33 | P2 | SourceHealthService 与 CollectorMonitorDaemon 各自实现且语义不同 | 同一源在健康 API 与重连监控中可能得到相反结论 |

## 6. 未覆盖和必须运行时验证的区域

以下内容不能在本轮静态审查中宣称已通过：

1. `crypto-api-service` 约 85,764 行中未被列入关键路径的业务服务、全部 MyBatis XML、异常分支和管理接口；需要按控制器/mapper/服务三层继续建立文件清单。
2. `tests` 的 98,180 行主要是夹具和历史测试，未做逐行审查；不能用现有绿灯推断并发、跨租户、迟到、重连、模型工件场景安全。
3. Flink SinkV2 timer/mailbox 串行化（MAJ-F11、MIN-F9）必须以当前依赖版本 MiniCluster + checkpoint/重启实验确认。
4. Java 时区链（MAJ-G5）必须在 `TZ=UTC` 和 `TZ=Asia/Shanghai` 两个容器中真实写入/读取 MySQL、ClickHouse、Postgres，对齐 epoch millis。
5. Nginx `resolver 172.25.0.1`（变量 `proxy_pass`）是否能解析 API 服务未在本轮启动容器验证；Docker embedded DNS 通常为 `127.0.0.11`，应以最小 frontend+api compose 实测。
6. K8s stage 修复后仍需实际 render、sidecar readiness、模型预测请求和 API→sidecar HMAC 链路测试。
7. Kafka consumer DLT、ClickHouse sink 重试、Parquet poison record、Redis 抖动需要依赖容器或故障注入测试；Redis 密码非空场景必须专门验证 healthcheck 与业务连接是否一致。

## 7. 修复顺序和验收门槛

以下 P0/P1/P2 列表是审查时制定的历史执行顺序；源码修复已按该顺序完成，未完成项仅保留第 6 节列出的外部运行时门槛。验收时以本报告顶部的当前裁决矩阵和实际命令输出为准。

### P0（先修，阻断发布）

1. 重构内部数据接口：所有 alert/case 查询统一走授权服务，内部 token 只做服务认证；非数字 external ID 也必须带 tenant/user scope。
2. Agent dispatch 增加 state 级 allow-list，工具名、schema、证据 symbol/query 绑定在服务端完成；Prometheus label 改为固定枚举或哈希桶。
3. 修复 Flink 迟到版本语义和 insufficient RSI；加入 MiniCluster/golden event 测试证明“不重复累计、不产生假告警”。
4. 修复 WebSocket access-token 类型、角色规范化、AuthContext、重连 epoch/订阅重建，并将用户统计改为 `/user/queue/**` 或服务端按 Principal 定向发送。
5. 给过期告警删除加 ADMIN/OPS + tenant 条件；补充跨租户负向集成测试。

### P1（P0 后立即）

1. EvidenceGraph 使用受控 executor，超时可取消/中断，应用关闭时 close；案例回标改为时间桶+明确 tolerance。
2. 修复 stage ConfigMap、模型 PVC/路径和 readiness 能力门禁；预测不可用必须显式返回 degraded reason，不能静默当正常。
3. 补齐 K8s Secret/Deployment 的 secondary LLM 注入，并在启动检查中验证 primary/secondary/template 实际能力。
4. 纸上交易采用数据库锁/乐观版本/按账户串行队列；回测强平后追加最终 equity point。
5. 反事实回放按 event_time 窗口、`FINAL`/argMax(version) 读取、限制最大冲击并拒绝 NaN/Inf。
6. 修复 logout access JWT 撤销、Kafka 异常重抛/DLT、审计专用有界 executor、预算 reserve/settle 日账本和失败调用审计。
7. 前端统一 request gate（AbortController + generation + in-flight），降低 Dashboard 轮询并修复重连/告警去重。
8. 对 DQ/运维诊断增加事实一致性门禁：cause 必须来自非零计数或已声明来源，confidence/remediation 必须通过规则校验。
9. 修复历史回填 `trades` 字段保真，并为回填/实时写入建立同一版本与去重契约。
10. Java Why 层复核 Sidecar 返回的 nodes、citation 和 provenance，或将 Sidecar 校验契约固化为不可绕过的跨服务 schema。
11. 统一 K 线时间边界（毫秒/秒、open/close 语义）并改为按时间桶聚合，补连续性与稀疏数据测试。

### P2（质量和维护）

1. 删除/隔离死代码（SPI、旧 CitationLinter、未引用 Flink calculators），并更新 Javadoc 中 Auto Commit 等过时描述。
2. 补齐 Java/Python CEP golden contract、SDK null/degraded 字段、Citation node id 规范和 JSON Schema 完整实现。
3. 去掉脚本日志中的密码，开发默认值只作为输入不回显；对训练工具下载加 URL 白名单。
4. 将 Linux/macOS/WSL 入口脚本设为 100755，或把文档命令统一写成 `bash scripts/<entry>.sh`。
5. 统一 `SourceHealthService` 与 `CollectorMonitorDaemon` 的 stale 单一事实源，删除或隔离无生产引用的前端 API export，并验证 Alpine healthcheck 依赖。
6. 按模块建立真实的覆盖清单和并发/故障注入测试，不再用单元测试数量代替数据链路正确性。

## 8. 已验证的正面控制

- HTTP JWT filter 明确检查 access token 类型，refresh cookie 为 HttpOnly、SameSite=Lax，前端 token 只存内存。
- 内部 token 使用常量时间比较、fail-closed 和轮换契约；SQL 注入面抽查到的 ClickHouse/PG 查询使用绑定参数和表名白名单。
- Python 会话 turn lease 使用 owner token、数据库时间和锁序，当前未发现会话跨用户串话。
- SSE 帧按转义后的字节数限制，取消清理和有界队列实现较完整。
- 前端 `v-html` 抽查存在 escape + DOMPurify 链，登录 redirect 做了协议相对路径校验。
- 本轮本地静态门禁 `python tools/quality/source_conventions.py --check`、Java/Python/前端测试和前端构建均通过；这些门禁不能替代第 6 节的跨租户、迟到、重连、K8s 和真实依赖场景运行验证。

## 9. 本轮执行记录

- 当前工作树：`master`，HEAD `716da6f`；仅用户提供的原审查文件未跟踪，未修改 `document/其他`。
- 已执行：源码/配置 LOC 统计、逐行审查、安全关键文件主审、原报告 ID 数量核对、`python tools/quality/source_conventions.py --check`。
- Java：`mvn test -q` 退出码 0；Python 侧车：`python -m pytest --no-cov -q` → **161 passed、12 skipped**（跳过项需要在线 LLM 或 `TEST_POSTGRES_DSN`）；仓库根目录契约/集成集：`python -m pytest --no-cov -q tests` → **164 passed in 359.99s**。
- 前端：82 个测试文件、416 个测试通过，`npm run lint:check` 和 `npm run build` 通过；契约测试 33 passed；`docker compose config --quiet` 和 `git diff --check` 通过。
- 未执行：全量 Docker、Flink MiniCluster、K8s 集群和多容器端到端；因此第 6 节项目必须保留，不能写成“运行已全部通过”。

## 附录 A：原报告 ID 完整裁决索引

为确保没有因为分组文字而遗漏条目，下面逐字列出原报告的全部 165 个 ID。状态只针对当前 HEAD 的源码事实；`C`=确认、`K`=条件确认、`U`=需运行时、`D`=死代码、`F`=当前不成立、`INFO`"=正面观察/非缺陷。位置和原始问题描述请与对照文档同 ID 交叉阅读。

| ID | 状态 | 交叉证据 |
|---|---|---|
| BLK-1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| BLK-2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| BLK-3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| BLK-4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C9 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-C11 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F3 | F/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F9 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-F11 | U | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-A8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-P1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-P2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-P3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-P4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-P5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-FE1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-FE2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-FE3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-FE4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-FE5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-FE6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-G1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-G2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-G3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-G4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-G5 | U | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-G6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MAJ-G7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C7 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C8 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C9 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C11 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C12 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C13 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C14 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C15 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C16 | F | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C17 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C18 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C19 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-C20 | F | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F1 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F2 | F | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F9 | U | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F11 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F12 | F | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F13 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F14 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F15 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F16 | D/C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F17 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F18 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F19 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-F20 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A1 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A2 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A9 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A11 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A12 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A13 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A14 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A15 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A16 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-A17 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P3 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P9 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P11 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P12 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P13 | C/K | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P14 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-P15 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE5 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE9 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE11 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE12 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE13 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-FE14 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G1 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G2 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G3 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G4 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G5 | D | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G6 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G7 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G8 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G9 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G10 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| MIN-G11 | C | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-1 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-2 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-3 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-4 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-5 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-6 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-7 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-8 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-9 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-10 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-11 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-12 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-13 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-14 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-15 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
| OBS-16 | C/INFO | 详见本报告对应章节；原文位置/问题描述保留于对照文档。 |
