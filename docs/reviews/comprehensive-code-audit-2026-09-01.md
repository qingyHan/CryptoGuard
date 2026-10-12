# 当前工作树全面代码审查记录

审查日期：2026-09-01
审查基线：`HEAD=716da6f`（`fix: close verified cross-layer contract gaps`）+ 当前工作树全部未提交变更
审查性质：本文件的第 0～9 节记录首次只读审查；第 10 节记录同日修复后的复核结论，并覆盖首次审查中的状态声明。

## 0. 结论摘要

当前代码已经具备较完整的 Java API、采集器、Flink 流处理、Python 认知侧车、SDK、Vue 前端和部署配置，但仍存在若干可由静态调用链直接证明的问题。最需要优先处理的是：

1. `FeatureSnapshotJob` 的状态重建丢弃 `open/high/low/trades`，导致实时特征快照无法由状态窗口生成；这是模型训练/推断主链路的确定性断点。
2. `DqDiagnosticJob` 调用已受保护的 Java `/api/cognition/diagnose` 时没有携带任何认证头，因此智能诊断路径会失败并始终降级到本地规则。
3. Flink 多个 source 在反序列化失败时返回 `null`，但时间戳提取器安装在 `filter(Objects::nonNull)` 之前，多个 lambda 未做 null 防护；坏消息可能使算子失败，且没有统一死信记录。
4. 采集器关闭时直接 interrupt worker，worker 的 interrupt 分支会在队列非空时退出；湖仓 writer 刷写失败后也清空待处理计数，均有明确的数据丢失分支。
5. WebSocket 的 DQ 推送主题不在订阅 ACL 白名单内，且生产/阶段环境将 API 扩展为多副本而仍使用进程内 simple broker，实时事件会出现无法订阅或跨副本丢失。
6. JWT 撤销检查在 Redis 异常时 fail-open；JWT 认证过滤器还只信任签发时的用户状态/角色。两者叠加形成撤销和权限变更的有效窗口。

本报告只把能够由当前代码、配置、DDL、测试结果或确定性调用路径证明的问题列入“已确认问题”。没有把“可能存在”“需要生产数据才能判断”的事项伪装成缺陷；这类事项列在“边界与待确认项”。

## 1. 审查范围、方法和覆盖度

### 1.1 范围

纳入范围：

- Git 提交历史、当前工作树差异、已提交和未提交的生产源码；
- `crypto-api-service`、`crypto-collector`、`crypto-flink-jobs`、`crypto-common`；
- `crypto-cognition-py`、`crypto-cognition-sdk`、`crypto-cognition`；
- `crypto-frontend` 的 API、状态、WebSocket、关键工作台和对应单元测试；
- ClickHouse/MySQL/PostgreSQL DDL、Docker Compose、Kubernetes overlay、Flink 提交脚本、CI 配置；
- 单元测试、治理测试、静态检查、前端构建和当前工作树可运行的契约门禁。

排除或不能等价覆盖的范围：

- `target/`、`node_modules/`、`dist/`、`coverage/`、`.git/`、虚拟环境缓存和生成报告；
- 外部交易所、Kafka、Redis、ClickHouse、MySQL、PostgreSQL 的真实生产运行状态；
- 没有凭据或外部服务时无法执行的真实网络时序、跨 Pod 消息分发和真实数据一致性。

### 1.2 LOC 统计

对当前工作树使用 `rg --files`，按源码、配置、DDL、文档和测试常见文本扩展名逐文件计数，并排除上列生成目录，结果为 **1,350 个文件、339,950 行**。其中按顶层目录统计如下：

| 范围 | 文件数 | LOC |
|---|---:|---:|
| `crypto-api-service` | 486 | 87,322 |
| `crypto-frontend` | 239 | 56,891 |
| `crypto-cognition-py` | 118 | 24,855 |
| `crypto-collector` | 86 | 14,622 |
| `crypto-flink-jobs` | 95 | 14,513 |
| `crypto-cognition` | 75 | 10,392 |
| `crypto-common` | 49 | 6,019 |
| `deploy` + `docker` + `scripts` + `.github` | 118 | 15,415 |
| `tests` | 18 | 98,205 |
| `docs` + `tools` + SDK/根配置 | 66 | 11,716 |
| **合计** | **1,350** | **339,950** |

上述分项与总计均来自当前工作树的实际命令输出。由于当前仓库包含大体量 JSON fixture/快照，LOC 统计不等于每一行都具有相同的业务复杂度；核心生产源码、配置和问题相关调用链进行了逐行核对，四个并行分片完成了各自模块的逐行复核，全仓其余文件完成了逐行机械扫描、引用搜索和测试/构建验证。但静态逐行审查不能替代外部系统真实运行时演练，报告不把未执行的 Kafka/Redis/ClickHouse/PostgreSQL/跨 Pod 行为写成已验证事实。

### 1.3 Git 历史变化

当前最近提交为：

- `716da6f fix: close verified cross-layer contract gaps`
- `563674d refactor: harden AI contracts and sidecar`
- `a67e680 docs: add AI architecture review`
- `d776e1f chore: consolidate governance and runtime hardening`
- `88c6bb9 chore: finalize runtime cleanup and local startup entrypoint`

当前工作树仍有大规模未提交变更，包含安全、AI 合同、Flink、采集器、前端和部署文件。因此本报告不把 `HEAD` 视为唯一真实状态，而是按“当前工作树实际文件”审查。

## 2. 严重程度定义

- **P0**：可直接导致核心数据大面积破坏、任意访问或系统无法启动；应立即阻断发布。
- **P1**：核心功能失效、确定性数据丢失、权限/认证绕过、严重可用性或资源耗尽；应优先处理。
- **P2**：局部功能错误、数据质量/运营一致性问题、可控安全或成本风险；应纳入近期修复。
- **P3**：质量门禁、可维护性、文档或低影响边界问题；应在发布前或正常迭代处理。

## 3. 已确认问题清单

| ID | 严重度 | 类别 | 问题摘要 | 当前证据 |
|---|---|---|---|---|
| CR-01 | P1 | Flink/数据正确性 | 特征快照状态重建丢失必需字段，实时快照被过滤 | `FeatureSnapshotJob.java:404-429`、`KlineData.java:143-155` |
| CR-02 | P2 | Flink/运行时错误 | 启用非 `1m` timeframe 时特征 builder 对 null 指标无条件 `setScale` | `FeatureSnapshotJob.java:160-195` |
| CR-03 | P1 | Flink/数据可靠性 | malformed/null 记录在时间戳提取前未过滤，多个作业可能 NPE 且无 DLQ | 各 deserializer、`CrossSourceValidator.java:102-118` 等 |
| CR-04 | P1 | 服务间认证 | DQ 诊断作业调用受保护接口但不发送 JWT 或内部令牌 | `DqDiagnosticJob.java:62,286-300`、`SecurityConfig.java:79-80,93` |
| CR-05 | P1 | 采集器/数据丢失 | shutdown interrupt 使非空 ingress 队列不能排空 | `TradeEventProcessor.java:178-184,327-340` |
| CR-06 | P1 | 文件归档/数据丢失 | Lakehouse flush/close 失败后丢弃 pending 状态且不重试/恢复 | `LakehouseArchiveService.java:273-297` |
| CR-07 | P1 | WebSocket 合同 | DQ quarantine 推送/前端订阅主题不在后端 ACL 白名单 | `WebSocketPushService.java:211,228-246`、`WebSocketConfig.java:171-183` |
| CR-08 | P1 | WebSocket/部署 | 多副本 API 仍用进程内 simple broker，跨 Pod 推送不可达 | `WebSocketConfig.java:69`、K8s stage/prod replicas |
| CR-09 | P1 | 认证安全 | Redis 撤销检查失败时放行 JWT，撤销 token 可继续使用 | `JwtRevocationService.java:85-98`、`JwtAuthenticationFilter.java:50-76` |
| CR-10 | P1 | 认证安全 | access JWT 不重新检查用户 status/当前角色，禁用/降权有 token 生命周期窗口 | `JwtAuthenticationFilter.java:48-76` |
| CR-11 | P1 | 授权/租户隔离 | alert 记录 tenant/user 为空时授权 helper 可能对非管理员放行 | `AlertServiceImpl.java:917-934`、baseline migration:172-184 |
| CR-12 | P2 | KPI 完整性/多租户 | 已认证客户端可伪造 KPI 事件和结果 JSON，查询按全局表聚合且无租户/用户字段 | `CognitionController.java:256-292`、`KpiEventService.java:60-77`、KPI query/DDL |
| CR-13 | P1 | Sidecar 安全 | DELETE session 的 nonce 只绑定 URL path+签名主体，未绑定 requestId/目标 session | `security.py:83-88,179-192`、`agent.py:676-691` |
| CR-14 | P2 | SDK 凭证边界 | 显式空 token 会回退读取环境 token 并发送到 caller 指定 URL | `crypto_cognition_sdk/client.py:29-36` |
| CR-15 | P2 | LLM 成本/预算 | token 预估不包含 tools 等实际请求内容，预算预留可能系统性低估 | `llm/gateway.py:81-86,203-212`、`llm/clients.py:122-155` |
| CR-16 | P1 | API/资源耗尽 | 回测 KLINE canonical 和 TRADE 查询可在无 limit 时读取整段请求时间范围，DTO 无跨度上限 | `BacktestDataService.java:86-91,121-133`、`BacktestParams.java:30-97`、`ClickHouseKlineRepository.java:120-130` |
| CR-17 | P2 | 双写一致性 | canonical 成功后 legacy trade projection 失败被吞掉，缺少可重放队列/补偿路径 | `TradeClickHouseSink.java:117-132`、`AbstractClickHouseSinkWriter.java:202-208` |
| CR-18 | P2 | CI/文档合同 | 当前治理测试失败，legacy inventory 漏记 `docker/clickhouse/init/init.sql` | `tests/test_legacy_dual_write_contract.py:11-34` |
| CR-19 | P2 | 前端合同 | 当前前端单元测试与 `ProvenanceBadge` 实现对 unknown provenance 的约定冲突 | `ProvenanceBadge.test.js:18-23`、`ProvenanceBadge.vue:20-23` |
| CR-20 | P3 | CI/格式质量 | 前端 Prettier 和 Python Ruff format 检查当前失败 | CI `ci.yml:207-214,264-270`、实际命令输出 |
| CR-21 | P1 | 采集器/数据丢失 | Kafka `send()` 同步抛错时绕过 DLQ/恢复处理，仅记录日志 | `TradeEventProcessor.java:423-441` |
| CR-22 | P1 | 部署/灾备 | Kubernetes 只读根文件系统与默认本地恢复路径冲突 | `collector-deployment.yaml:23-33`、`application.yml:187-198`、`TradeEventProcessor.java:479-487` |
| CR-23 | P1 | 时间/归档 | 正数但越界的外部时间戳可使 Parquet/本地 DLQ 分区转换失败 | `TradeEvent.java:249-259`、`LakehouseParquetArchiveService.java:169-178`、`LakehouseDlqWriter.java:64-74` |
| CR-24 | P2 | 去重正确性 | Bybit 非数字原生交易 ID 退化为内容键，重复内容会产生相同事件 ID | `BybitWebSocketClient.java:199-207`、`TradeEvent.java:182-206` |
| CR-25 | P1 | 传输安全 | 采集器通过明文 HTTP 向 API 登录并发送 bootstrap admin 密码 | K8s `configmap.yaml:37-40`、Compose `docker-compose.yml:512-515`、`SymbolMappingClient.java:205-218` |
| CR-26 | P1 | 回填正确性 | HistoryBackfill 未过滤 interval，可能将非 1m 数据写入 `dws_kline_1m` | `HistoryBackfillJob.java:116-126,305-325`、legacy DDL:35、DWS DDL:127-140 |
| CR-27 | P1 | 配置合同 | 自定义 DWD/DQ topic 只传给 ETL，诊断/交叉校验仍订阅固定常量 topic | `submit-jobs.sh:9-15,313-315`、`DqDiagnosticJob.java:74-80`、`CrossSourceValidator.java:94-100` |
| CR-28 | P1 | ODS 数据保真 | TradeIngest 在 ODS sink 前过滤无效交易，违背“原始不丢弃”代码合同 | `TradeIngestJob.java:59-69`、`TradeClickHouseSink.java:54-89`、`DwdEtlJob.java:52-59` |
| CR-29 | P1 | 乱序/指标 | 允许迟到的 K 线修正被当作新样本追加到指标窗口，并可回写旧 Redis 价格 | `KlineAggregationJob.java:119-124,138-166`、`RedisSink.java:210-226`、`RealTimeAnalyzer.java:45-51` |
| CR-30 | P1 | 乱序/状态 | TrustScore 异步 Redis 写入不比较 windowEnd，旧窗口完成后可覆盖新评分 | `TrustScoreRollingJob.java:96-109,411-427` |
| CR-31 | P2 | 乱序/套利 | CrossExchange MapState 按到达顺序覆盖价格，不拒绝旧 eventTime | `CrossExchangeArbitrageJob.java:281-307` |
| CR-32 | P2 | Flink/数据质量 | DQ 5 秒窗口没有 allowed lateness 或 late side output，迟到隔离事件静默丢失 | `DqDiagnosticJob.java:82-94` |
| CR-33 | P1 | 服务间认证 | 受限本地模式关闭主体签名，但真实 HTTP Agent 路由仍强制要求 principal context | `Start-LocalCognitionConstrained.ps1:109-116`、`CognitionController.java:490-501`、`agent.py:205-209` |
| CR-34 | P1 | SDK 合同 | SDK 默认发送 `sessionId: null`，而 Java chat API 要求 8–64 字符非空 sessionId | SDK `chat.py:12-26`、`CognitionController.java:299-309` |
| CR-35 | P2 | SSE/幂等 | SSE 首帧前断流触发同 requestId JSON fallback，原 turn 仍运行时返回 409 | `cognition.js:370-385`、`ChatPanel.vue:565-573`、`agent.py:212-225`、`session_store.py:595-605` |
| CR-36 | P2 | 预算一致性 | 预算 reserve 成功但 settle 失败不释放、不重试，预留量可占用至 TTL | `llm/budget.py:162-182,194-228` |
| CR-37 | P2 | CEP 合同 | 小数 `windowSizeMinutes` 被 `int()` 静默截断而非拒绝 | `cep/compiler.py:259-265` |
| CR-38 | P2 | SDK schema | SDK `extra="ignore"` 丢弃后端 AgentResponse 的新增运行指标字段 | Python `contracts.py:67-70`、SDK `contracts.py:83-96` |
| CR-39 | P2 | 前端 schema | cognition adapter 不传递 correlation、token、延迟和 truncation 元数据 | `crypto-frontend/src/api/cognition.js:129-143,277-284` |
| CR-40 | P2 | 前端错误语义 | K 线 API 将 401/403/429/5xx/空数据统一为“空图表” | `crypto-frontend/src/api/market.js:104-128`、`useAnalysisWorkbench.js:720-727` |
| CR-41 | P2 | 多租户统计 | 告警/策略统计仅按 tenant 统计，未复用用户可见性条件 | `AlertRecordMapper.xml:17-69`、`AlertServiceImpl.java:311-340`、`StrategyConfigMapper.java:20-21` |
| CR-42 | P2 | 输入上限 | 告警批量读/删 ID 列表没有最大长度，直接构造 `IN (...)` | `AlertServiceImpl.java:236-248,283-305` |
| CR-43 | P2 | 并发/幂等 | 告警查后插入缺少唯一约束或锁，重复告警可并发落库/通知 | `AlertServiceImpl.java:463-496,588-603`、baseline DDL:47-55 |
| CR-44 | P1 | API/资源耗尽 | anomaly、overview、correlation 接口缺少时间窗口/符号数量上限 | `AnalysisController.java:80-86,159-164,205-222`、`AnalysisService.java:198-200,687-700,768-796,1146-1164` |
| CR-45 | P1 | 授权/租户隔离 | StrategyConfig 的 `tenant_id IS NULL` 与 `user_id IS NULL` 被详情/更新/删除授权 helper 放行 | `StrategyServiceImpl.java:340-355`、baseline DDL:163-169 |
| CR-46 | P2 | 恢复可靠性 | Lakehouse DLQ 异步写入最多重试两次，失败后明确记录 dropped 且无二级持久化 | `LakehouseDlqWriter.java:205-215` |
| CR-47 | P1 | 采集器/领导权 | Redis 续约失败的 grace 逻辑可能让旧 leader 在租约过期后继续产生副作用 | `CollectorLeadershipCoordinator.java:168-189,234-261`、prod replicas |

## 4. 问题逐项证据与触发路径

### CR-01 — 特征快照状态重建丢失必需字段

位置：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/FeatureSnapshotJob.java:396-431`；有效性定义：`crypto-common/src/main/java/com/crypto/common/entity/KlineData.java:143-155`。

证据链：

1. `processElement` 收到 source 的有效 Kline 后，只向 `windowState` 写入 `KlinePoint(symbol,timeframe,openTime,close,volume,closeTime)`（404-405）。
2. 随后从 state 重建 `KlineData` 时只填 `symbol`、`interval`、`openTime`、`closeTime`、`close`、`volume`（422-429）。`open`、`high`、`low`、`trades` 没有保存也没有恢复。
3. `toFeatureSnapshot` 先用 `isUsableKline` 过滤（121-124）。而 `KlineData.isValid()` 明确要求 `open/high/low/close`、非负 volume 和非空 `trades`（143-155）。
4. 因此状态重建出的每根 Kline 都会被 `isUsableKline` 排除，无法达到 `MIN_REQUIRED_BARS`；主流程没有输出 FeatureSnapshot（125-126）。

影响：`FeatureSnapshotJob` 是 `crypto-kline` 到 `ads_feature_snapshot_1m` 的实时主写入方。当前状态路径会使实时特征生成断链，训练查询和在线模型输入无法得到持续的真实快照。静态代码已经足以证明，不依赖外部数据。

严重度：P1。修复优先级：立即。修复方向：state value 必须保存并恢复与 `KlineData.isValid()` 一致的完整字段，或改为使用专门且契约完整的 state model，并补充由 state 重建后成功生成快照的测试。

### CR-02 — 非 1m timeframe 的 null 指标无条件调用 `setScale`

位置：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/FeatureSnapshotJob.java:158-195`。

证据：`macdRatio` 和 `realizedVolatility20` 仅在 `"1m".equals(timeframe)` 时计算，否则显式设为 `null`（160-165）。null guard 也只在 timeframe 为 `1m` 时检查（166-168），但 builder 对这两个变量无条件调用 `setScale`（194-195）。

触发：任何向 `toFeatureSnapshot` 传入足够数量、且经 `isUsableKline` 通过的 `5m/15m/1h` Kline；调用会在 builder 处抛 `NullPointerException`。当前 CR-01 会先阻断 live state 重建，所以生产是否已经到达该分支取决于其他调用方/未来修复；这不改变该方法对合法非 1m 输入的确定性错误。

影响：启用非 1m 特征 timeframe 时 Flink operator 可能失败；即使非 1m 不需要这些指标，也不能在输出构造阶段解引用 null。严重度：P2；修复方向：为非 1m 使用显式 nullable schema/分支 builder，或禁止非 1m 输入并在配置启动时明确拒绝。

### CR-03 — malformed/null Flink 记录在 timestamp assigner 前未过滤

位置：`crypto-flink-jobs/src/main/java/com/crypto/flink/schema/TradeEventDeserializationSchema.java:22-44`、`KlineDataDeserializationSchema.java:22-43`、`DepthEventDeserializationSchema.java:22-32`；代表性作业：`CrossSourceValidator.java:102-118`、`DepthLiquidityJob.java:81-89`、`KlineAggregationJob.java:104-114`、`TradeIngestJob.java:59-68`、`TrustScoreRollingJob.java:89-100`、`FeatureSnapshotJob.java:90-98`。

证据链：deserializer 对空 payload、非 JSON 和解析异常返回 `null`，没有统一 DLQ 或异常 envelope。代表性 source 先注册 `WatermarkStrategy.withTimestampAssigner`，其中 lambda 直接访问 `event.getEventTime()`（CrossSourceValidator:105-106），然后才连接 `.filter(event -> event != null ... )`（114-117）。其他列出的作业具有同样的“timestamp assigner 在 filter 前、lambda 无 null guard”结构。

触发：Kafka 中出现空值、非 JSON 或字段解析异常记录。记录从 deserializer 进入流后，在到达 downstream null filter 前需要执行 timestamp extraction；无 null guard 的 lambda 会对 null 解引用，导致 task/operator 失败或反复重启。即使具体运行版本将其丢弃而未抛错，deserializer 也没有把原始 payload 和原因写入 DLQ，因此坏消息会被静默丢失，不能审计和重放。

影响：消息坏数据可引发流处理抖动；静默丢弃时无法量化数据损失，且 Kafka offset 继续前进后缺少修复入口。严重度：P1；修复方向：在反序列化层输出带错误原因的 envelope/DLQ，或在 source 级先过滤 null，再安装时间戳策略；所有 timestamp assigner 也应有统一的 null/非法时间处理。

### CR-04 — DQ 诊断作业调用受保护接口但不发送认证

位置：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/DqDiagnosticJob.java:62,284-300`；服务端：`crypto-api-service/src/main/java/com/crypto/api/config/SecurityConfig.java:79-80,93`、`CognitionController.java:695-699`。

证据链：作业默认 URL 是 `http://api-service:8080/api/cognition/diagnose`（62），构造 HTTP request 时只有 `Content-Type`，没有 `Authorization`、`X-Internal-Token` 或主体上下文（286-291）。Java API security 将 `/api/cognition/**` 配置为 authenticated（SecurityConfig:93），Controller 的 POST `/diagnose` 属于该路径。作业把非 200 一律视为失败（296-300），随后无条件走 `executeRuleBasedDiagnostics`（336-340）。

影响：在当前服务安全配置下，远程智能诊断请求将无法通过认证；文档声称的“先智能诊断、失败再本地规则”实际上会固定变成“本地规则”。这不是正常的 provider 降级，而是服务间合同未接通。严重度：P1；修复方向：使用专用、轮换的服务认证并在作业配置/secret 中传入；同时对 401/403、超时和真正 provider 失败分开计数。

### CR-05 — 采集器 shutdown 会遗失已排队交易

位置：`crypto-collector/src/main/java/com/crypto/collector/service/TradeEventProcessor.java:178-184,327-344`。

证据：`shutdown()` 先将 `ingressRunning=false`，随后立即 `worker.interrupt()`（180-184）。worker 循环虽然写成“运行中或队列非空则继续”（328），但在 `pollFirst` 被 interrupt 后，catch 分支先恢复 interrupt 状态，再因 `!ingressRunning` 直接 `break`（336-340）。此时队列可以仍然非空，循环条件也没有机会再次检查；已入队但尚未处理的交易没有转入 durable recovery 或等待 drain。

触发：生产者已成功将事件放入 `ingressQueue`，随后应用收到停机/重启信号。worker 正在等待或处理间隙被 interrupt，即退出；这些事件既未发送 Kafka、也未进入恢复文件。

影响：优雅关闭和滚动部署会丢失队列中的交易。严重度：P1；修复方向：停止接收后等待 worker drain，并在超时后把剩余队列转入 durable recovery；interrupt 分支在关闭期间不应直接 break，除非已明确转移剩余队列。

### CR-06 — Lakehouse flush/close 失败后丢弃 pending 状态

位置：`crypto-collector/src/main/java/com/crypto/collector/service/LakehouseArchiveService.java:273-297`。

证据：`flush()` 调用 writer.flush()，IOException 只记录“可能丢失 pending 条数据”（280-282），没有重试、重开 writer 或把记录转移到恢复队列；`pending=0` 在成功路径之外的语义也没有与实际已持久化记录绑定（273-280）。更明确的是 `close()` 在 flush/close IOException 后进入 finally，把 writer、path 和 `pending` 全部清零（291-297）。

触发：本地文件系统、Parquet/底层 writer 或磁盘发生一次 IOException。close 返回后服务丢失未成功提交记录的内存状态，也没有可供补偿的索引。

影响：归档数据可能丢失，且日志中的 pending 数字不能成为恢复依据。严重度：P1；修复方向：失败状态必须保留或转移到 durable recovery/DLQ；close 需要把 flush 失败向上报告，不能在 finally 无条件清空未确认记录。

### CR-07 — DQ quarantine 主题与 WebSocket ACL 不一致

位置：推送：`crypto-api-service/src/main/java/com/crypto/api/websocket/WebSocketPushService.java:205-246`；ACL：`crypto-api-service/src/main/java/com/crypto/api/config/WebSocketConfig.java:171-183,212-214`；前端：`crypto-frontend/src/utils/websocket.js:260-275`。

证据：后端发布 `/topic/dq-quarantine`、`/topic/dq-quarantine/{symbol}` 和 `/topic/dq-quarantine/incident`（211、228-246）；前端订阅 `/topic/dq-quarantine`（270）。ACL 对普通 `/topic` 只允许若干 `topicMatches`，包含 `/topic/dq` 但不包含 `/topic/dq-quarantine`（171-183）。`topicMatches` 只接受完全相等或以 `topic + "/"` 开头（212-214），所以 `/topic/dq-quarantine` 不是 `/topic/dq` 的子主题。

影响：前端 DQ 隔离工作台的订阅会被拒绝；该主题的实时事件不能稳定到达 UI。严重度：P1；修复方向：以明确的完整主题常量共享推送端、ACL 和前端订阅端，并增加 STOMP SUBSCRIBE contract test。

### CR-08 — 多副本 API 使用进程内 simple broker

位置：`crypto-api-service/src/main/java/com/crypto/api/config/WebSocketConfig.java:64-72`；部署：`deploy/k8s/overlays/stage/kustomization.yaml:64-66`、`deploy/k8s/overlays/prod/kustomization.yaml:5-7`。

证据：WebSocket 配置调用 `registry.enableSimpleBroker("/topic", "/queue")`（69），这是 API 进程内 broker。推送服务通过本机 `SimpMessagingTemplate` 发布。stage API 副本为 2，prod 为 3；仓库内没有 broker relay、Redis pub/sub 或其他跨副本事件总线接入该 STOMP broker。

触发：客户端连接到 Pod B，产生事件的请求或监听器在 Pod A 发布主题消息。

影响：Pod B 的连接没有订阅到 Pod A 进程内 broker 的消息，实时告警、价格、DQ 或通知出现按连接落点随机缺失。严重度：P1；修复方向：引入受支持的 broker relay/共享消息总线，或明确将 WebSocket API 固定为单副本并验证滚动发布语义。仅增加 sticky session 不能解决发布者与连接者不在同一 Pod 的情形。

### CR-09 — JWT 撤销检查 Redis 异常时 fail-open

位置：`crypto-api-service/src/main/java/com/crypto/api/security/JwtRevocationService.java:85-98`、`JwtAuthenticationFilter.java:50-56`；默认 access TTL：`crypto-api-service/src/main/resources/application.yml:182-185`。

证据：`isRevoked()` 在 Redis 检查异常时明确返回 `false`（93-98），而过滤器把 `false` 解释为“没有被撤销”，继续创建认证（50-76）。配置默认 access token 有效期为 86,400,000 ms，即 24 小时。

触发：用户已 logout 或 token 已被安全事件撤销，但 Redis 暂时不可用；请求携带该 token。

影响：撤销 token 在 Redis 故障窗口内继续访问受保护接口，最长接近 token 剩余生命周期。代码注释将其定义为可用性优先的有意设计，但这仍是可验证的安全缺陷/降级属性，不能按“已有指标”视为不存在问题。严重度：P1；修复方向：高风险接口 fail-closed，或采用本地短 TTL deny cache/版本化 session 状态；至少缩短 access TTL 并在安全策略中明确接受该窗口。

### CR-10 — access JWT 不重新检查当前用户状态和角色

位置：`crypto-api-service/src/main/java/com/crypto/api/security/JwtAuthenticationFilter.java:48-76`；对照登录/refresh 的数据库检查：`crypto-api-service/src/main/java/com/crypto/api/service/AuthService.java:163-170,202-224`。

证据：认证过滤器只解析签名 claims、检查 token type/JTI/revocation，然后直接用 claims 中的 username、userId、tenantId、roles 建立 `Authentication`（50-76），没有查询 `users.status`，也没有重新加载角色。`AuthService` 只在登录和 refresh 时检查用户 active 状态（163-170、202-205）。

触发：管理员禁用用户、移除角色或改变租户归属后，旧 access token 仍在有效期内，且没有成功写入/命中 JWT 撤销黑名单。

影响：旧 token 继续享有签发时权限；默认 24 小时 TTL 使窗口可达一天。严重度：P1；修复方向：关键请求重新校验用户会话版本/status/role，或在权限变更时可靠撤销该用户所有 access token，并将 Redis 异常策略纳入设计。

### CR-11 — alert 空 tenant/user 数据导致授权放行

位置：`crypto-api-service/src/main/java/com/crypto/api/service/impl/AlertServiceImpl.java:917-934`；schema：`docker/mysql/migrations/B20260810_99__baseline_schema.sql:172-184`。

证据：非管理员授权先比较 tenant，但只有在当前 tenant 和记录 tenant 都非 null 时才拒绝不匹配（924-927）。随后如果 `alertRecord.userId == null` 就直接返回 true（929-933）。migration 对既有 `alert_records` 追加的 `tenant_id`、`user_id` 都允许为空（172-173），因此旧数据/导入数据可以形成空 scope 记录。

触发：非管理员用户请求一个 `tenant_id IS NULL` 且 `user_id IS NULL` 的 alert；`getAlertById`、`getAlertByExternalId` 和更新/删除路径都经过该 helper。

影响：该记录会被当作所有用户可见，而不是拒绝访问；若 NULL tenant 记录包含租户专属告警，会造成跨租户读取，更新/删除路径还可能扩大影响。严重度：P1；修复方向：数据迁移前拒绝/隔离空 scope；非管理员授权必须要求记录 tenant 非空且等于当前 tenant，再按 user/visibility 判断。不要用“NULL user 代表公共”替代“NULL tenant 代表公共”。

### CR-12 — KPI 事件可由客户端伪造且全局聚合

位置：写入口：`crypto-api-service/src/main/java/com/crypto/api/controller/CognitionController.java:256-292`、`KpiEventService.java:60-77`；查询：`service/kpi/FeedbackKpiQuery.java:29-37`、`AgentExperienceKpiQuery.java:33-73`、`PaperTradingKpiQuery.java:68-153`；DDL：`docker/clickhouse/init/schema-00-layered.sql:509-541`。

证据：POST `/api/cognition/kpi/event` 对已认证请求直接接收 event type、alertId、symbol、clientTs 和任意 JSON `extra`，服务端只做长度/JSON object 规范化，随后按客户端提供的 event type/字段写入 `cog_kpi_event`（60-77）。表没有 user/tenant/provenance 字段。KPI 查询对整张表执行 `FROM cog_kpi_event`，并从客户端可控的 `extra_json` 读取 `resultTotalReturnPct`、`resultMaxDrawdownPct`、`signal` 等字段。

触发：任意已认证客户端提交 `eventType=paper_trading_signal` 并在 `extra` 中提供任意收益、回撤和 signal；或提交 agent/feedback 事件及其统计字段。

影响：KPI 会被伪造数据污染；由于查询没有租户/用户过滤，多租户场景下还会把不同主体混合，无法将报表解释为可信的服务端行为指标。严重度：P2（若 KPI 直接用于发布/风控门禁则升级 P1）；修复方向：客户端只上报不可伪造的交互事实，结果字段由服务端从真实 paper-trading/decision 记录生成；写入主体、tenant、request correlation 和 server timestamp，并在查询中明确 scope。

### CR-13 — session DELETE 的主体 nonce 未绑定目标 session

位置：`crypto-cognition-py/src/crypto_cognition_sidecar/api/security.py:83-88,179-192`、`api/routes/agent.py:676-691`。

证据：破坏性请求使用 nonce key `cognition:principal:nonce:{request.url.path}:{encoded}`（187-188），因此同一主体在不同 URL path 上有不同 nonce。DELETE `/sessions/{session_id}` 调用 `_effective_user_id(request,user_id,"agent.sessions")`，没有传 `expected_request_id`，随后直接用主体 userId 删除 path 中的 session（676-691）。签名 principal 虽然包含 requestId，但该路由没有把 requestId 与 session 目标绑定。

触发：攻击者在主体有效的 120 秒窗口内捕获/转发一次合法 USER principal，并将其用于另一个同用户 session path；由于 path 不同，nonce 不冲突，scope/user 校验仍可通过。

影响：签名主体的删除权限可被重放到同一用户的其他 session，而不是只作用于签发请求的目标。严重度：P1；修复方向：将 sessionId/requestId/操作绑定到签名 payload 并在 DELETE 强制校验，nonce key 也应包含规范化的目标资源和 requestId；对不同 session 的重放应有独立测试。

### CR-14 — SDK 显式空 token 意外继承环境 token

位置：`crypto-cognition-sdk/src/crypto_cognition_sdk/client.py:29-36`。

证据：`resolved_token = access_token or os.getenv("CRYPTO_API_TOKEN")`（32）。Python 中空字符串会触发环境变量 fallback。因此调用者显式传 `access_token=""` 时，SDK 仍可能向 `base_url` 发送机器环境中的 token。

触发：测试、本地 mock 或多环境调用显式使用空 token，同时进程环境存在 `CRYPTO_API_TOKEN`，且 `base_url` 指向非预期服务。

影响：凭证可能泄露到 caller 指定的自定义 URL；同时调用者无法用空字符串表达“明确无 token”。严重度：P2；修复方向：用 `access_token if access_token is not None else env`，并为“显式禁用认证”提供明确 API。

### CR-15 — LLM budget token 估算不含 tools

位置：`crypto-cognition-py/src/crypto_cognition_sidecar/llm/gateway.py:81-86,203-212`、`llm/clients.py:122-155`。

证据：预算预留使用 `(req.budget_tokens + estimated_input_tokens) * attempts`（81-86）。估算函数只序列化 `req.messages` 或 system/prompt（203-212）；实际 client request 明确把 `tools` 也发送给 provider（122-132）。工具 schema、系统附加元数据和 provider tokenizer overhead 不在预估中。provider 不返回 usage 时 settle 仍依赖相同类型的启发式估算（147-155）。

影响：并发预算控制可能低估真实输入 token，导致实际 provider 成本/限额超出内部预测，指标也失真。当前代码的 settle 机制可能在 provider 返回 usage 时部分纠正，因此本报告不声称一定绕过硬预算；确定的问题是预留模型与实际请求不一致。严重度：P2；修复方向：统一 request serialization/tokenizer 估算，至少计入 tools 和所有发送字段，并对 usage 缺失设置保守上界。

### CR-16 — 回测查询无请求跨度/数量上限

位置：入口：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestRunController.java:88-116`；DTO：`BacktestParams.java:30-97`；加载：`BacktestDataService.java:86-91,121-133`；repository：`ClickHouseKlineRepository.java:96-130`。

证据链：`BacktestParams` 只校验 start/end 为正数以及 start < end，没有最大时间跨度或最大样本数字段/约束。KLINE 回测传 `limit=null` 给 `queryCanonicalKlineData`（86-91），canonical repository 只有在 limit 为正数时才拼接 LIMIT（120-130）。TRADE/tick 回测的 SQL 直接按时间范围查询 `trade_details`，没有 LIMIT（121-133）。Controller 随后把完整数据加载进 JVM 并运行策略（101-116）。

触发：已认证用户提交一个跨越多年、或极高频交易细节的回测时间范围。

影响：ClickHouse 返回量、JVM 内存、排序和策略执行时间随用户输入无上界增长，可造成 API worker 长时间占用、内存压力或服务级资源耗尽。严重度：P1；修复方向：服务端按 interval/engineMode 设置最大时间跨度和硬样本上限，查询使用参数化 LIMIT/分页或异步任务；不能只依赖前端限制。

### CR-17 — canonical 成功后 legacy projection 失败只记日志

位置：`crypto-flink-jobs/src/main/java/com/crypto/flink/sink/TradeClickHouseSink.java:117-132`、`AbstractClickHouseSinkWriter.java:202-208`。

证据：主表 `ods_trade_raw` 批次成功后调用 `writeSecondaryProjection`；legacy `trade_details` 写入异常被 catch 后只 warn（128-132）。抽象 sink 又再次吞掉 RuntimeException 并清空主 buffer（202-208）。没有 outbox、重试 topic、失败批次文件或 reconciliation job 与该失败点相连。

影响：主表和 legacy 表出现永久性缺口。当前文档明确把 legacy projection 定义为 best-effort，所以这不是“代码违背自身注释”；但在 dual-write 迁移窗口内，未补偿的 best-effort 是真实的数据一致性/回测可用性问题。严重度：P2；修复方向：至少把失败批次写入可重放 DLQ/outbox，建立 pending/reconciled 指标和补偿流程；在没有补偿前不能宣称双写一致。

### CR-18 — legacy inventory 治理测试当前失败

位置：`tests/test_legacy_dual_write_contract.py:11-34`、`docs/plans/b11-legacy-dual-write-migration-design.md:37-50`。

复现：当前工作树执行 `python -m pytest --no-cov -q`，结果为 `165 passed, 1 failed`。唯一失败为 `test_b11_inventory_documents_every_direct_production_legacy_reference`，错误明确为文档漏记 `docker/clickhouse/init/init.sql`。文档目前写的是 `schema-99-legacy-compatibility.sql`，但测试 expected_paths 仍要求 `init.sql`。

影响：仓库治理门禁失败，且 legacy 生产引用清单与测试合同不一致；在该测试修复前不能把 CI 视为全绿。严重度：P2；修复方向：确认真实初始化入口后同步测试和文档，不能为了让测试通过而盲目添加不存在或非生产路径。

### CR-19 — ProvenanceBadge 测试与实现对 unknown 语义冲突

位置：`crypto-frontend/src/components/ProvenanceBadge.vue:20-23`、`ProvenanceBadge.test.js:18-23`。

复现：当前执行 `npm run test:unit`，结果为 `81 passed, 1 failed` 测试文件、`417 passed, 1 failed` 测试。失败断言期望输入 `external` 显示 `DERIVED`，而实现明确把未知值归一化为 `UNKNOWN`。失败输出为期望 `DERIVED`、实际 `? UNKNOWN`。

影响：前端发布门禁不通过；更重要的是，测试与实现对未知来源是否应当被视为“推导证据”存在相反安全语义。严重度：P2；修复方向：由产品/数据合同明确 unknown 的语义，再同步实现和测试。对 provenance 来说，默认降级为 UNKNOWN 通常更安全，但本报告不替用户选择产品合同。

### CR-20 — CI 要求的格式检查当前失败

位置：`.github/workflows/ci.yml:207-214,264-270`；命令定义：`crypto-frontend/package.json:10-19`。

复现：`npm run format:check` 报告 6 个文件不符合 Prettier：`src/api/cognition.js`、`EvidenceCard.vue`、`useDashboardWorkspace.js`、`useMarketWorkspace.js`、`stores/index.js`、`utils/websocket.js`。`ruff format --check src tests` 报告 12 个 Python 文件将被重新格式化。CI 显式执行这些检查，因此这是当前工作树的真实质量门禁失败。

影响：即使编译和功能测试通过，CI 仍会失败；格式漂移增加后续 diff 噪音。严重度：P3；修复方向：在确认当前未提交代码归属后执行格式化并复跑检查，不要把格式化结果误写成业务修复。

## 4A. 并行分片复核后新增的已确认问题

以下问题是在四个并行分片完成后，由主审重新回到当前工作树逐项核对调用关系、配置来源和下游消费后补入。与上表相同，只有具备直接代码依据和明确触发条件的项目才列入。

### CR-21 — Kafka `send()` 同步抛错绕过恢复链

`TradeEventProcessor.processInternal` 在 `TradeEventProcessor.java:423-431` 调用 `kafkaTemplate.send(...).whenComplete(...)`；只有成功返回 future 后，异步回调里的异常才会进入 `handleKafkaSendFailure`。如果序列化器、Producer 状态或调用入口同步抛出异常，控制流直接进入 `438-441` 的总 catch，仅记录日志。该事件已经从 ingress queue 取出，且没有执行 DLQ handler。触发条件是 Kafka producer 在 `send()` 调用点同步失败；结果是本次交易没有 Kafka 主消息，也没有对应 DLQ/本地恢复记录。严重度 P1。

### CR-22 — Kubernetes 的本地恢复路径不可写

`deploy/k8s/base/collector-deployment.yaml:23-33` 将 collector 根文件系统设为只读，只挂载 `/tmp` 和 `/app/logs`。collector 的默认 `lakehouse.dlq-path` 是相对路径 `lakehouse/dlq`（`crypto-collector/src/main/resources/application.yml:187-198`），工作目录由镜像设为 `/app`；Kafka 主发送失败时 `TradeEventProcessor.java:479-487` 调用 `persistDurableRecovery` 写该路径。生产 overlay 同时将 collector 扩为 2 个副本。发生 Kafka 主通道故障且进入本地恢复分支时，默认 `/app/lakehouse/dlq` 没有可写挂载，会使本地屏障失败；若 Kafka/DLQ 同时不可用，交易无恢复副本。严重度 P1。

### CR-23 — 正数越界时间戳可击穿归档和恢复路径

`TradeEvent.isValid()` 只要求 `eventTime` 和 `tradeTime > 0`（`crypto-common/src/main/java/com/crypto/common/entity/TradeEvent.java:249-259`），没有上界或与当前时间的合理偏差校验。Parquet 归档在 `LakehouseParquetArchiveService.java:174-179,246-257` 用该时间构造日期/小时分区；本地 DLQ 在 `LakehouseDlqWriter.java:64-74` 走同一时间转换。`DateTimeUtil.timestampToUtcDateTime` 直接调用 `Instant.ofEpochMilli`。输入 `Long.MAX_VALUE` 等正数越界时间会抛时间转换异常：Parquet shutdown 的最终 flush 位于主 try/catch 外（169-171），恢复快照也会在持久化前失败。结果是事件既不能正常归档，也可能不能进入本地恢复。严重度 P1。

### CR-24 — Bybit 非数字交易 ID 的内容键存在确定性碰撞

Bybit converter 对非纯数字 `tradeId` 返回 null（`BybitWebSocketClient.java:199-207`），随后 `TradeEvent.stableEventId` 使用交易所、symbol、时间、价格、数量、订单 ID 和方向生成内容键（`TradeEvent.java:192-206`）。两个不同的交易若这些字段完全相同，就会生成同一个 UUID；该 ID 会被 collector/DWD 的去重路径当作同一事件。此项不依赖概率假设，碰撞条件在代码定义上明确存在；严重度 P2，需保留原始交易 ID 或使用不会丢失源标识的字符串命名空间。

### CR-25 — 采集器向 API 明文发送管理员密码

Kubernetes ConfigMap 与 Compose 都把 `SYMBOL_MAPPING_AUTH_URL` 配置为 `http://crypto-api/api/auth/login`（`deploy/k8s/base/configmap.yaml:37-40`、`docker-compose.yml:512-515`），collector 还从 Secret 读取 bootstrap admin password。`SymbolMappingClient.login()` 在 `205-218` 直接把 username/password 作为 JSON POST 到该 URL，未配置 TLS 或证书校验。能够观察内部网络的实体可读取凭证或重放请求；这不是“外部交易所 TLS”推断，而是当前服务间 URL 明确使用 HTTP。严重度 P1。

### CR-26 — HistoryBackfill 把未过滤的 interval 写入 1m DWS

`HistoryBackfillJob.buildOdsQuery()` 选择 `kline_data` 的 `interval` 但 WHERE 只有时间和可选 symbol（`HistoryBackfillJob.java:116-126`）；`toDwsInsert()` 也不读取或校验 interval（305-325），而 `INSERT_DWS_SQL` 的目标固定为 `dws_kline_1m`。legacy `kline_data` DDL 明确允许 `1m,5m,15m,1h,1d`（`schema-99-legacy-compatibility.sql:33-45`），目标表固定为 1m（`schema-00-layered.sql:127-140`）。只要 ODS 中存在非 1m 记录，回填就会把它们写入 1m 表，污染粒度语义。严重度 P1。

### CR-27 — 可配置 topic 没有贯穿所有 Flink 作业

`docker/flink/submit-jobs.sh:9-15` 允许通过 `DWD_TRADE_TOPIC` 和 `DQ_QUARANTINE_TOPIC` 改写 topic，并在 ETL 提交时传入 `--trade.output.topic`、`--trade.quarantine.topic`（313-315）。但 `DqDiagnosticJob` 仍在 `74-80` 固定订阅 `KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE`，`CrossSourceValidator` 在 `94-100` 固定订阅 `KafkaTopics.CRYPTO_TRADES_DWD`，提交脚本也没有为它们传入对应 source topic。启用非默认 topic 时，ETL 写入的 topic 与诊断/交叉校验读取的 topic 不一致，后两条链路收不到数据。严重度 P1。

### CR-28 — TradeIngest 在 ODS 入口丢弃无效事件

`TradeIngestJob` 的 source 后先执行 `filter(Objects::nonNull).filter(TradeEvent::isValid)`，再接 `TradeClickHouseSink`（`TradeIngestJob.java:59-69`）。该 sink 的 ODS SQL 是 `ods_trade_raw`（`TradeClickHouseSink.java:54-89`）。同一仓库对该作业的合同注释却明确写着 “原封不动落盘 ODS（含 raw_json），不做任何过滤”，并将质量过滤归于 DWD ETL（`DwdEtlJob.java:52-59`）。因此缺少价格、时间或其他 `isValid` 字段的、但已经成功反序列化的原始事件永远不会进入 ODS，也不会进入后续 DWD 的隔离统计。严重度 P1。

### CR-29 — 迟到 K 线修正被当作新样本处理

1m 窗口允许 30 秒迟到并会重新聚合（`KlineAggregationJob.java:119-124`）；同一条 enriched stream 随后按到达顺序直接调用 `RealTimeAnalyzer.analyze`（138-166）。`RealTimeAnalyzer.analyze` 无 openTime 索引或替换逻辑，只是 `dataWindow.add(newData)`（`RealTimeAnalyzer.java:45-51`）。同一 stream 还把每条 K 线直接写入 Redis price key（`RedisSink.java:210-226`），没有 eventTime/version 比较。于是同一分钟的晚到修正可能被计为第二个指标样本，并且晚到旧价格可以回写覆盖更新价格。严重度 P1。

### CR-30 — TrustScore 异步完成顺序导致旧窗口覆盖新窗口

TrustScore 使用滑动事件时间窗口产生结果，再通过 `AsyncDataStream.unorderedWait` 写 Redis（`TrustScoreRollingJob.java:96-109`）。异步任务只按 source/symbol 生成 key，并直接 `jedis.setex`，不携带或比较 `windowEnd`（411-427）。当新窗口先完成、旧窗口后完成时，旧结果会覆盖 Redis 中的新评分，TTL 也会从旧结果重新计算。严重度 P1。

### CR-31 — CrossExchange 不拒绝旧 eventTime

`SpreadMonitorFunction.processElement` 以到达事件的 `nowMs = event.eventTime`，直接 `pricesByExchange.put(exchange, price)` 和 `timestampsByExchange.put(exchange, nowMs)`（`CrossExchangeArbitrageJob.java:281-307`）。没有“仅当 eventTime 大于已有时间才更新”的比较。乱序输入中较旧事件到达较晚即可覆盖较新价格，随后按错误价格计算价差和持续时间。严重度 P2。

### CR-32 — DQ 窗口的迟到数据没有回放出口

DQ source 的 watermark 只设置 5 秒乱序容忍，随后直接进入 5 秒 tumbling window；代码没有 `allowedLateness`、`sideOutputLateData` 或 late topic（`DqDiagnosticJob.java:82-94`）。Flink 对超过窗口 watermark 的记录不会再进入主窗口；此作业也没有其他路径保存它们。隔离事件迟到超过允许范围时会从诊断统计中消失，严重度 P2。

### CR-33 — 受限本地模式的 cognition principal 合同断裂

本地启动脚本明确把 `COGNITION_PRINCIPAL_SIGNING_SECRET` 设为空（`Start-LocalCognitionConstrained.ps1:109-116`）。Java 转发 helper 在 signing 未配置时调用不带 principal 的 `post/postStream`（`CognitionController.java:490-501`），而 Python Agent 路由对任何真实 HTTP request 在没有 `request.state.principal_context` 时直接返回 401（`agent.py:205-209`）。因此本地受限模式通过真实 HTTP 调用聊天/流式聊天会失败；body 中的 userId 不会被当作身份补救。严重度 P1。

### CR-34 — SDK 默认 chat 调用缺少必填 sessionId

SDK `ChatResource.send` 将默认 `session_id=None` 原样写成 `"sessionId": null`（`crypto-cognition-sdk/src/crypto_cognition_sdk/resources/chat.py:12-26`），但 Java `ChatRequest.sessionId` 有 `@NotBlank`、长度 8–64 和 pattern 校验（`CognitionController.java:299-309`）。按 SDK README 的省略参数示例调用时，请求在 Java Bean Validation 阶段返回 400，无法到达 sidecar。严重度 P1。

### CR-35 — SSE fallback 与正在运行的 turn 冲突

前端在 stream fetch 失败或没有 response body 时允许 fallback（`crypto-frontend/src/api/cognition.js:370-385`），ChatPanel 立即用同一 `sessionId/requestId` 调用 JSON API（`ChatPanel.vue:565-573`）。但 Python stream 路由在发送响应前已经 claim/persist turn（`agent.py:212-225`）；session store 对仍为 RUNNING 的同 request 返回 `IN_PROGRESS`（`session_store.py:595-605`）。首帧前断流的触发条件下，fallback 得到 409，原 turn 可能稍后完成但前端没有重连/状态查询路径。严重度 P2。

### CR-36 — settle 失败会长期占用预算预留

预算 reserve 通过 Redis Lua 原子增加日/月/用途计数（`llm/budget.py:162-182`），settle 通过反向 delta 调整（194-225）。但 settle 异常只在 `227-228` 记录 warning，没有补偿释放、重试队列或失败状态。reserve 成功、模型调用完成、Redis 在 settle 时失败的情况下，预留量会保留到约 48 小时/35 天 TTL，后续请求可能错误触发预算耗尽。严重度 P2。

### CR-37 — CEP 窗口小数被静默改写

CEP compiler 对 `windowSizeMinutes` 执行 `int(root.get(...))`（`crypto-cognition-py/src/crypto_cognition_sidecar/cep/compiler.py:259-265`）。输入 JSON 数值 `1.5` 会成功转成 `1`，随后通过范围校验；代码没有拒绝非整数或报告变更。规则从 1.5 分钟变成 1 分钟，属于可复现的语义改变。严重度 P2。

### CR-38 — SDK 静默丢弃后端 AgentResponse 字段

Python cognition contract 暴露 `tokens_in`、`tokens_out` 等运行指标（`crypto-cognition-py/src/crypto_cognition_sidecar/agent/contracts.py:67-70`），Java gateway 基本原样转发 sidecar JSON；SDK 的 `ApiModel` 将额外字段配置为 `extra="ignore"`（`crypto-cognition-sdk/src/crypto_cognition_sdk/contracts.py:12-19`），`AgentResponse` 又未定义这些字段（83-96）。SDK 调用者解析成功响应时不会报错，但无法取得后端已经产生的指标，形成静默 schema 漂移。严重度 P2。

### CR-39 — 前端 cognition adapter 丢失可观测性字段

`normalizeAgentResponse` 只生成 UI 消息字段（`crypto-frontend/src/api/cognition.js:129-143`），未映射 `correlationId`、token 统计、总延迟和 `truncated`；JSON 与 SSE 最终响应都经过该函数（277-284 及 422-426）。调用方因此无法从归一化消息取得 trace、成本和截断状态。严重度 P2。

### CR-40 — K 线错误被伪装为空数据

`getKlineData` 捕获所有异常并返回 `{data: [], status: 'UNAVAILABLE', errorCode: ...}`（`crypto-frontend/src/api/market.js:104-128`），调用方工作台只消费 `res.data` 并在 catch 时也转为空数组（`useAnalysisWorkbench.js:720-727`）。token 失效、403、429、5xx、协议错误和真实无数据最终都呈现为空图表，调用方无法触发重新认证、限流等待或服务错误提示。严重度 P2。

### CR-41 — 统计接口越过用户可见性边界

告警统计 SQL 只按时间和可选 tenant 过滤，不包含 `user_id IS NULL OR user_id = currentUser`（`AlertRecordMapper.xml:17-69`）；服务层直接把 tenant 传入统计 mapper（`AlertServiceImpl.java:311-340`）。策略类型统计同样只按 tenant 分组（`StrategyConfigMapper.java:20-21`）。普通用户可推断同租户其他用户的告警总量、类型/严重级别和策略类型分布。严重度 P2。

### CR-42 — 告警批量 ID 无上限

`batchMarkAsRead` 和 `batchDeleteAlerts` 只检查列表非空，再把完整列表放入 MyBatis-Plus `IN` 条件（`AlertServiceImpl.java:236-248,283-305`）。Controller/DTO 没有最大长度约束。大数组会放大 JSON、SQL 构造和数据库参数解析，并可触发数据库长度/参数上限。严重度 P2。

### CR-43 — 告警去重查后插入存在竞态

`ingestAlert` 先执行 `findActiveAlert`，无结果后再 insert（`AlertServiceImpl.java:463-496`）；查询没有锁，DDL 的 `idx_alert_fingerprint` 只是普通索引，未建立 fingerprint/lifecycle 的唯一约束（baseline DDL:47-55）。两个并发消费者可以同时看不到 active 并插入两条记录，随后分别被视为 CREATED 并触发通知；并发 resolve/merge 也可能以旧对象覆盖状态。严重度 P2。

### CR-44 — Analysis 接口允许无界历史和批量计算

`/analysis/anomaly` 的 `window` 直接传给 `queryRecentKlinesLatestFirst(..., window, null)`（`AnalysisController.java:80-86`、`AnalysisService.java:198-200,1146-1154`），无最大窗口；overview 对逗号分隔 symbol 逐一查询（`AnalysisService.java:687-700`）；correlation 先对所有 symbol 查询数据，再构造 N×N 矩阵（768-796），Controller 也无 symbol 数量上限（205-222）。认证用户可以通过极大 window 或大量 symbol 放大 ClickHouse 行数、查询次数和 Java 端计算，严重度 P1。

### CR-45 — StrategyConfig 空租户/空用户记录被授权 helper 放行

策略详情、更新、删除和 toggle 都先 `selectById` 再调用 `isAuthorized`。该 helper 在 tenant 不为空且不匹配时才拒绝，在 `strategy.getTenantId()==null` 时继续；user 为空时也直接返回 true（`StrategyServiceImpl.java:340-355`）。数据库迁移允许 strategy `tenant_id`/`user_id` 为空（baseline DDL:163-169）。因此非管理员用户可操作未分配租户且未绑定用户的策略记录，且与列表查询的严格 tenant 过滤不一致。严重度 P1。

### CR-46 — DLQ 写入重试耗尽后丢弃记录

异步 Lakehouse DLQ writer 在写入失败后只在 attempts 小于 2 且队列有空间时重试；否则记录 `record dropped` 并返回（`LakehouseDlqWriter.java:205-215`）。没有第二存储、阻塞告警或人工恢复文件。该路径本身就是主 Kafka/归档失败后的恢复链，重试耗尽会再次丢失关键故障信封。严重度 P2。

### CR-47 — Redis 续约 grace 可能造成双 leader 副作用

`CollectorLeadershipCoordinator` 在续约失败后先读取当前锁；当没有观察到其他 leader 且本地最近一次续约尚未超过 TTL 时，保持 `leadershipActive=true` 并只标记 `DEGRADED`（`CollectorLeadershipCoordinator.java:168-189`）。Redis 租约可能已经因网络分区在服务端过期，另一个 prod collector 副本随后获得租约；旧实例在本地 grace 窗口内仍会通过 `TradeEventProcessor.java:382-390` 的 leadership gate，并继续写 Redis、湖仓和 Kafka（392-431）。两个实例可短时同时产生外部副作用，造成重复交易消息、状态覆盖和监控归属抖动。生产 overlay 当前把 collector 配为 2 副本（`deploy/k8s/overlays/prod/kustomization.yaml:5-9`），因此该竞态具备现行拓扑的触发前提。严重度 P1。

## 5. 已检查但不计为缺陷的事项

以下项目在审查中被专门核对，但当前证据不足以称为缺陷，故不放入上面的“真实问题”清单：

- `signal_model.json` 的 `bootstrap`/`promotionEligible=false`：`inference.py` 会拒绝不可部署工件，README 也把 bootstrap 定义为本地 smoke 用途；这是明确的运行限制，不是被遗漏的生产模型。
- `AbstractClickHouseSinkWriter` 的主表 flush 失败：当前实现会抛 `IOException` 让 Flink 恢复，并在注释中明确 at-least-once/重复写约束；不能仅凭“可能重复”指责为当前 bug。
- `CrossSourceValidator` 的负价格输入：窗口方法在聚合后过滤 median <= 0，当前静态路径不会把该值发成 suspect；没有足够证据证明会产生错误告警。
- 访问 monitor 的 GET 权限：当前配置明确要求 authenticated，而是否应进一步限制为 admin/ops 取决于产品安全边界；代码本身未给出该端点必须 admin-only 的合同，因此不计入确认缺陷。
- 真实 ClickHouse/Redis/Kafka/外部交易所的数据质量、网络 TLS 和跨 Pod 实际丢包：仓库静态代码只能证明连接配置/拓扑风险，不能替代真实环境演练；除 CR-08 这种部署拓扑与 broker 实现直接冲突的情形外，未作无证据推断。
- MyBatis-Plus 全局配置已经设置 `logic-delete-field: is_deleted`（`crypto-api-service/src/main/resources/application.yml:128-140`），因此没有把“缺少 `@TableLogic` 注解”单独列为逻辑删除缺陷；只保留了有明确自定义 SQL/授权条件证据的 CR-41、CR-45。
- collector 的 leader 续约重叠风险不是根据“未来可能扩容”臆测：生产 overlay 当前确实将 collector 配为 2 副本（`deploy/k8s/overlays/prod/kustomization.yaml:5-9`），所以把 Redis 续约 grace 与租约失效的竞态列为 CR-47；stage 的 HPA 仍为单副本，不据此扩大影响范围。

## 6. 验证结果

以下结果是在当前工作树、没有修改业务代码的前提下得到：

| 检查 | 结果 |
|---|---|
| 根目录 `python -m pytest --no-cov -q` | **失败**：165 passed, 1 failed（CR-18） |
| `crypto-frontend/npm run test:unit` | **失败**：417 passed, 1 failed（CR-19） |
| `crypto-frontend/npm run lint:check` | 通过 |
| `crypto-frontend/npm run format:check` | **失败**：6 个文件（CR-20） |
| `crypto-frontend/npm run build` | 通过 |
| `crypto-cognition-py/python -m pytest --no-cov -q` | 通过；1 个 golden LLM、11 个 PostgreSQL 集成测试因环境未配置而跳过 |
| `crypto-cognition-py/ruff check src tests` | 通过 |
| `crypto-cognition-py/ruff format --check src tests` | **失败**：12 个文件（CR-20） |
| 根 Maven `mvn clean test -q` | 通过 |
| `docker compose config --quiet` | 通过 |
| `git diff --check` | 通过；仅有换行符提示 |

通过不等于业务正确：例如 CR-01/CR-04 是跨算子/服务契约问题，现有单元测试没有覆盖 live state 重建或带认证的 DQ HTTP 调用，因此需要新增针对性测试。

## 7. 修复优先级

### 第一批：阻断发布或先修复

1. CR-01、CR-03：恢复实时特征和 Flink 坏消息的可控性；补充 state round-trip、malformed Kafka、timestamp assigner 测试。
2. CR-04：建立 DQ Flink → Java API 的服务认证合同，验证真实 HTTP 200 路径。
3. CR-05、CR-06、CR-17、CR-21、CR-22、CR-23、CR-46、CR-47：明确所有数据写入的“已确认持久化”边界，补充关闭、IOException、重启、只读文件系统、领导权切换和补偿演练。
4. CR-07、CR-08、CR-27、CR-32：修复主题 ACL、topic 配置贯通和迟到事件回放合同，并为多副本部署选择共享 broker/relay。
5. CR-09、CR-10、CR-11、CR-13、CR-25、CR-33、CR-45、CR-47：完成认证撤销、权限变更、租户空值、明文凭证、主体资源绑定和 leader fencing 的安全复测。
6. CR-16、CR-26、CR-28、CR-29、CR-30、CR-44：先修复数据粒度、ODS 保真、乱序状态和查询资源边界。

### 第二批：近期修复

1. CR-02、CR-12、CR-14、CR-15、CR-24、CR-31、CR-36、CR-37：补全 timeframe、KPI、SDK token、LLM budget、ID 去重和乱序窗口合同。
2. CR-34、CR-35、CR-38、CR-39、CR-40、CR-41、CR-42、CR-43：同步 SDK、前端、统计和用户 API 的错误/可见性语义。
3. CR-18、CR-19：先确认产品/文档合同，再同步测试和实现。
4. CR-20：修复格式门禁并将其纳入提交前检查。

## 8. 最小复测清单

修复后至少应执行：

1. `FeatureSnapshotJob`：完整 Kline state 写入/恢复，1m 与非 1m 输入，缺字段和乱序窗口。
2. Flink deserializer：空消息、非法 JSON、缺 event time、非法 event time，验证既不 NPE 也不静默丢失，DLQ 有原文和原因。
3. DQ 诊断：无 token 得 401；合法 service token 得 200；401/403、timeout、provider 5xx 分别计数；本地 fallback 只能在真正失败时触发。
4. 采集器和 Lakehouse：队列非空 shutdown、flush IOException、重启恢复、重复写和补偿后的 exactly-once/at-least-once 口径。
5. WebSocket：每一个推送目标都有 ACL 和订阅测试；两个 API 实例间验证消息到达所有连接。
6. Auth：Redis down、logout 后 access token、禁用用户、降权用户、跨租户 alert、重复/跨资源 principal。
7. 回测：最小和最大允许跨度、KLINE/TRADE 两种 engine、超限请求、并发请求和取消。
8. 采集器：Kafka `send()` 同步异常、只读根文件系统、越界时间戳、非数字 Bybit ID、HTTP 登录、DLQ 重试耗尽。
9. Flink：非 1m 回填、topic 覆盖、ODS invalid event、迟到 K 线修正、异步 TrustScore/套利乱序覆盖。
10. SDK/Sidecar/前端：无签名本地 HTTP、默认 sessionId、SSE fallback、budget settle、CEP 小数、响应元数据和错误分类。
11. 全部门禁：根 pytest、Maven、前端 lint/format/unit/build、Python ruff/pytest、Compose/K8s render。

## 9. 持续更新规则

每次后续提交或工作树出现大规模未提交变更时，应重新记录：

- Git HEAD、工作树状态和审查时间；
- 生产源码/测试/配置 LOC 以及新增、删除文件；
- 以上 CR 编号的状态：`OPEN`、`FIXED`、`RETEST_REQUIRED`、`ACCEPTED_RISK`；
- 与每个修复对应的回归测试和实际命令输出；
- 外部系统演练是否真的执行，不得把静态检查结果写成运行时一致性证明。

首次只读审查状态：CR-01 至 CR-47 均为 OPEN。该快照已由下面的修复复核状态取代。

## 10. 修复后复核（2026-09-01）

### 10.1 结论与状态口径

本节按当前工作树重新逐项读取实现、测试和部署配置。状态定义如下：

- `FIXED_LOCAL`：缺陷触发分支已从根因消除，且对应模块测试、编译或静态门禁通过；不等价于生产运行验证。
- `RETEST_REQUIRED`：代码合同已修复，但结论依赖真实 Kafka/Flink/ClickHouse/Redis/HTTP 时序，仍须在集成环境复验。
- `PARTIAL_OPEN`：只消除了部分触发路径，仍存在明确的未完成分支。
- `NOT_REPRODUCED`：重新沿当前实现验证后，报告原结论与实际控制流不符。

此前的 44 项统计已失效，不能继续作为当前结论：后续反向审查发现其中若干“已修复”只完成了表层门禁，未闭合数据一致性或事实来源边界。当前报告以下补充结论优先于旧表格，旧表格仅保留为历史快照。

### 10.2 CR-01～CR-47 逐项状态

| ID | 状态 | 修复或复核证据 |
|---|---|---|
| CR-01 | FIXED_LOCAL | `FeatureSnapshotJob.KlinePoint` 保存并恢复完整 OHLC、quoteVolume、trades；`FeatureSnapshotJobTest` 覆盖 state window 重建。 |
| CR-02 | FIXED_LOCAL | 非 1m 指标在 builder 前执行 null 分支，不再对 null `setScale`。 |
| CR-03 | FIXED_LOCAL | timestamp assigner 全部 null-safe；Trade/Kline/Depth 指定入口改用 record-aware 解码，失败 envelope 保存 topic、partition、offset、timestamp、key、原始 bytes、目标 schema 与原因，并写入 `crypto-ingest-malformed`。 |
| CR-04 | RETEST_REQUIRED | DQ Job 改走 `/api/internal/dq/diagnose` 并携带内部 token，Java 内部端点已实现；仍需真实 Flink→API HTTP 200/401 演练。 |
| CR-05 | FIXED_LOCAL | shutdown 先停止摄取、等待 worker 排空；关闭中断不再跳过非空队列，测试覆盖排空路径。 |
| CR-06 | FIXED_LOCAL | 每条归档记录只有在 writer flush 成功后才确认；异常把当前 payload 转入恢复队列，删除了无真实语义的 pending 计数/定时 flush 状态。 |
| CR-07 | FIXED_LOCAL | STOMP ACL 明确允许 `/topic/dq-quarantine` 及子主题。 |
| CR-08 | FIXED_LOCAL | 在共享 broker relay 未接入前，stage/prod API Deployment 与 HPA 均固定单副本；扩容限制已显式记录。 |
| CR-09 | FIXED_LOCAL | JWT revoke Redis 异常默认 fail-closed，仅可通过显式配置接受 fail-open。 |
| CR-10 | FIXED_LOCAL | JWT filter 重新加载当前用户 status 与角色，禁用/降权不再只信任旧 claims。 |
| CR-11 | FIXED_LOCAL | 非管理员要求记录 tenant 非空且匹配；空 tenant 不再作为公共数据放行。 |
| CR-12 | FIXED_LOCAL | 浏览器事件经 `recordClientEvent` 清除收益、回撤、signal、trace 等服务端结果字段并标记 `CLIENT_INTERACTION`；模拟盘 KPI 排除该来源，KPI 查询限制为 ADMIN/OPS。 |
| CR-13 | NOT_REPRODUCED | nonce key 包含完整 `request.url.path`，其中已有目标 sessionId；签名 encoded payload 又包含 requestId。跨 session path 重放会使用不同 nonce key，原报告所述“未绑定目标 session”不成立。 |
| CR-14 | FIXED_LOCAL | SDK 仅在 `access_token is None` 时读取环境 token，显式空值不再继承环境凭证。 |
| CR-15 | FIXED_LOCAL | token 估算覆盖 messages、tools 和 tool_choice，与真实 provider request 对齐。 |
| CR-16 | FIXED_LOCAL | 回测限制 31 天与 1,000,000 行，所有查询带 LIMIT；跨度使用 `Math.subtractExact` 拒绝 long overflow。 |
| CR-17 | FIXED_LOCAL | legacy projection 失败不再吞掉，flush 失败使 Flink 恢复并重试同批；治理合同同步为可重试语义。 |
| CR-18 | FIXED_LOCAL | legacy inventory 补齐真实初始化入口；治理测试 51/51 通过。 |
| CR-19 | FIXED_LOCAL | unknown provenance 统一为 `UNKNOWN`，实现和测试不再误标 `DERIVED`。 |
| CR-20 | FIXED_LOCAL | Ruff/Prettier 已格式化；Python Ruff check/format 与前端 format/lint 均通过。 |
| CR-21 | FIXED_LOCAL | `KafkaTemplate.send()` 同步异常进入与异步异常相同的 durable recovery + DLQ 路径。 |
| CR-22 | FIXED_LOCAL | collector 挂载可写 `/app/lakehouse`，只读根文件系统不再阻断本地恢复。 |
| CR-23 | FIXED_LOCAL | TradeEvent 时间戳限制在 2000-01-01 至 3000-01-01，可归档性在入口即校验。 |
| CR-24 | FIXED_LOCAL | 保留 Bybit 字符串原生 trade ID；稳定 ID 优先使用 sourceTradeId。 |
| CR-25 | FIXED_LOCAL | `SymbolMappingClient` 支持静态 token；K8s collector 从 Secret 注入 `JAVA_API_INTERNAL_TOKEN`，生产路径不再需要用管理员密码登录。非本地密码登录同时拒绝 HTTP。 |
| CR-26 | FIXED_LOCAL | HistoryBackfill ODS 查询强制 `interval='1m'`。 |
| CR-27 | FIXED_LOCAL | DQ 诊断和交叉校验 source topic 参数已贯穿 submit 脚本与作业。 |
| CR-28 | FIXED_LOCAL | 已解析但不满足 TradeEvent 合同的记录进入交易 DLQ；无法反序列化的原始 bytes 进入不可自动重放的 `crypto-ingest-malformed`，ODS 前不再静默丢失证据。 |
| CR-29 | FIXED_LOCAL | 指标窗口按 openTime 替换修正 K 线并排序；Redis 价格用 eventTime Lua compare-and-set 防旧值覆盖。 |
| CR-30 | FIXED_LOCAL | TrustScore Redis Lua 仅接受不早于当前 windowEnd 的结果。 |
| CR-31 | FIXED_LOCAL | 跨交易所状态拒绝 eventTime 早于现存 source 状态的事件。 |
| CR-32 | RETEST_REQUIRED | DQ 窗口配置 late side output 并写入 `crypto-trades-dq-late`；需真实 watermark/迟到数据演练确认 offset 与 topic 流量。 |
| CR-33 | FIXED_LOCAL | 两个受限本地脚本均生成非空 principal signing secret，Java→Python 主体合同一致。 |
| CR-34 | FIXED_LOCAL | SDK 未传 sessionId 时生成合法 UUID hex，会通过 Java 8～64 字符校验。 |
| CR-35 | FIXED_LOCAL | JSON 回退对同 requestId 的 IN_PROGRESS claim 做 5 秒有界等待，等待 SSE 取消清理或直接重放已完成结果，不再立即 409。 |
| CR-36 | FIXED_LOCAL | 预算 reservation 具有唯一 key；settle Lua 幂等；未结算 reservation 在 10 分钟后由下一次 reserve 原子回收，进程故障不再占用到月度 TTL。 |
| CR-37 | FIXED_LOCAL | Python 与 Java CEP 合同均拒绝非整数 windowSizeMinutes，不再静默截断。 |
| CR-38 | FIXED_LOCAL | SDK AgentResponse 显式定义 mode、tokensIn、tokensOut 等字段。 |
| CR-39 | FIXED_LOCAL | 前端 adapter 保留 correlation、token、延迟和 truncated 元数据。 |
| CR-40 | FIXED_LOCAL | Analysis workbench 保留每个 symbol 的 `UNAVAILABLE` 错误并在 UI 显示，不再伪装为空行情。 |
| CR-41 | FIXED_LOCAL | alert 与 strategy 统计同时应用 tenant 和当前用户可见性条件，管理员路径显式放行。 |
| CR-42 | FIXED_LOCAL | 告警批量读/删硬限制 500 个 ID，Controller 与 Service 双层校验。 |
| CR-43 | FIXED_LOCAL | MySQL 新增活跃 fingerprint 生成列唯一键；服务捕获 DuplicateKey 后重读 winner 并合并。 |
| CR-44 | FIXED_LOCAL | analysis 窗口、小时、symbol 数量和底层查询行数均有服务端硬上限。 |
| CR-45 | FIXED_LOCAL | 非管理员遇到空 tenant 直接拒绝；空 user 只在 tenant 已匹配时作为共享策略。 |
| CR-46 | FIXED_LOCAL | DLQ writer 不再在固定两次重试后 drop；失败记录保留并退避重试，队列满时同步 `force(true)` 落盘。 |
| CR-47 | FIXED_LOCAL | 在跨 Kafka/Redis/归档 fencing 完成前，prod collector Deployment 与 HPA 均固定单副本，当前部署拓扑不再触发双 leader。 |

### 10.3 新发现问题

#### CR-48 — HPA 会撤销 Deployment 的单副本安全门禁（P1，已修复）

首次修复只修改 `kustomization.yaml` 的 replica count 时，prod `collector-hpa-patch.yaml` 仍设置 `minReplicas=2,maxReplicas=2`，stage/prod API HPA 也仍允许多副本。Kubernetes 运行后 HPA 会覆盖 Deployment 副本数，使 CR-08/CR-47 看似修复但实际重新出现。现已同时固定 Deployment 和 HPA：API stage/prod 为 1，collector prod 为 1。共享 broker relay 或完整副作用 fencing 落地前，不允许提高这些上限。

#### CR-49 — Topic 合同变化未同步文档，新增注释违反源码门禁（P2，已修复）

在新增 malformed 与 DQ late Topic 后，`KafkaTopics.contracts()` 已有 14 条合同，但 canonical 文档和计数测试仍停留在 11/12；本轮修复代码还新增了多处英文说明注释，违反项目“说明性注释使用中文”的源码门禁。完整治理套件真实复现为 2 failed、164 passed。现已从 `KafkaTopics.contracts()` 核对生命周期分布为 `ACTIVE 5、PRODUCER_ONLY 5、MANUAL_REPLAY 1、OPTIONAL 2、EXTERNAL_ACCEPTANCE 1`，同步 canonical 文档、计数合同，并将本轮新增说明注释统一为中文；针对性治理测试 4/4 通过。

### 10.4 本轮验证证据

| 检查 | 修复后结果 |
|---|---|
| 根 Maven `mvn -q test` | 通过（exit 0） |
| Java KPI/Controller 目标测试 | 通过 |
| Python Sidecar `pytest -q --no-cov` | 通过；仅 live LLM 与真实 PostgreSQL 条件测试按环境跳过 |
| Python Ruff check + format check | 通过（112 files formatted） |
| SDK pytest | 通过（8 passed） |
| 前端 Vitest | 通过（82 files，418 tests） |
| 前端 Prettier / ESLint / production build | 全部通过（Vite 2517 modules） |
| 根治理/基础设施/生产配置合同 | 通过（`python -m pytest -q tests`：168 passed；含迁移自洽性门禁） |
| `docker compose config --quiet` | 通过（仅静态解析，Docker daemon 未运行） |
| `git diff --check` | 通过；仅现有行尾转换提示 |

### 10.5 尚未关闭的真实边界

1. CR-04/CR-32：静态合同和单元测试已通过，但必须在真实 Kafka + Flink + Java API 环境中验证内部 token、watermark、late side output、checkpoint/restart 和 offset 恢复。
2. 本节没有执行生产多 Pod、真实外部交易所、在线 LLM、真实 PostgreSQL case store 或托管 TLS 环境；这些仍属于部署验收，不得用本地绿灯替代。

旧复核快照曾记录“可由当前工作树直接修复的缺陷均已落地”，该表述已被 2026-09-02 的反向复核修正；不能将旧快照当作当前完成声明。CR-13 经复核不成立；所有依赖真实中间件时序的结论均必须保持 `RETEST_REQUIRED`。

### 10.6 反向复核新增的真实缺口（2026-09-02）

以下问题由逐条追踪当前控制流后确认，不是对历史审计的重复描述：

| 编号 | 触发链与影响 | 当前处理 | 证据边界 |
|---|---|---|---|
| CR-50 | 告警去重乐观更新解决了并发计数覆盖，但成功重试后的严重级别仍曾用第一次读取结果回写；通知状态可被并发事件误判。 | 已修复：合并函数返回最终持久化记录及最终升级结果，并新增并发回归测试。 | Java 单测已通过；真实 MySQL 并发仍需集成复验。 |
| CR-51 | 活跃去重唯一索引迁移直接建索引，历史重复活跃行会使迁移失败，且失败时没有保留主记录的确定性收敛策略。 | 已修复：迁移先按活跃键保留 `id` 最大的主记录、汇总计数/时间/最高严重级别，将其余记录转为已解除后再建唯一索引。 | SQL 已静态审查；真实 MySQL 8.0.46 升级演练仍未运行。 |
| CR-52 | 恢复日志原实现把“进入内存队列”当作成功；文件系统持续不可写时后台重试会阻塞且退出丢失内存记录。 | 已修复：异常路径改为同步 `force(true)` 持久化，失败向调用方传播；删除无意义后台队列状态。 | Java Windows 临时目录测试已通过；磁盘满/只读挂载需运行时演练。 |
| CR-53 | K 线修正写入 Redis 时只更新 `latest` 值，没有相同的事件时间条件，旧修正可能覆盖新 K 线缓存。 | 已修复：K 线和价格均通过 Redis Lua 原子比较事件时间后写入。 | Lua/键契约单测已通过；真实 Redis 顺序并发需复验。 |
| CR-54 | 客户端可伪造 `grounded`、证据数量和反馈，虽已清理收益字段，但仍会污染 Agent 质量 KPI。 | 已修复：Agent/简报质量查询只接受 `SERVER_AGENT` 事实；Java JSON 对话成功响应写入服务端事实，浏览器埋点仅保留交互来源。 | Java 单测已通过；SSE 服务端事实补写和 ClickHouse 查询需集成验证。 |
| CR-55 | SSE 首帧前网络结果不确定时自动 JSON 重试，可能与已在 Sidecar 执行的同一 turn 并发或产生 409。 | 已修复：只有服务端明确返回可降级的 5xx 才允许 JSON；网络断流、HTTP 200 后断流一律禁止自动重试。 | 前端 cognition 单测 27 项通过；真实代理/断网时序仍需验收。 |
| CR-56 | ODS sink 对 Decimal/UInt32 不可投影事件直接返回，作业上游只按 `isValid` 分流，特定合法但越界事件会静默消失。 | 已修复：`isPersistable` 提升为 ODS 共享合同，合格与 DLQ 分流使用同一判断。 | Flink sink 单测通过；真实 Kafka→ODS/DLQ 流量需复验。 |
| CR-57 | 迟到重复预警会把活跃记录的 `trigger_time`/`last_seen_at` 回退，影响抑制窗口、排序和统计。 | 已修复：去重合并取现存时间与入站事件时间的最大值，并加入迟到重复事件回归测试。 | Java 单测已通过；真实 MySQL 乱序并发仍需复验。 |

因此当前不能再写“所有问题均已完成”。截至本补充完成时，CR-50～CR-57 的本地证据已具备，但 CR-04、CR-32、CR-43、CR-51、CR-53、CR-54、CR-55、CR-56、CR-57 仍有依赖真实中间件或跨服务时序的 `RETEST_REQUIRED` 项；CR-12 的旧“固定”结论应以 CR-54 的事实来源修复替代。

### 10.7 当前工作树状态覆写（2026-09-02）

10.2 的逐项表格是上一轮快照，不能覆盖本次反向复核得到的证据边界。当前应按下面的规则读取状态：

- **已完成本地根因修复**：CR-01、CR-02、CR-03、CR-05、CR-06、CR-07、CR-09～CR-12、CR-14～CR-16、CR-18～CR-24、CR-26、CR-27、CR-29～CR-31、CR-33～CR-42、CR-44～CR-46、CR-48、CR-49、CR-50、CR-52、CR-55～CR-57。这里的“完成”仅表示当前源码、单元测试和静态门禁已经闭合，不代表生产依赖验证。
- **代码已有修复但必须运行时复验**：CR-04、CR-08、CR-17、CR-25、CR-28、CR-32、CR-43、CR-51、CR-53、CR-54、CR-57。它们分别依赖真实 Flink/Kafka/ClickHouse/Redis/MySQL、代理断流、乱序并发或多副本拓扑，现阶段不能标记为无条件 `FIXED`。
- **原报告结论不成立**：CR-13 保持 `NOT_REPRODUCED`；其余 CR-01～CR-47 未发现新的确定性回归，但均应以本节证据边界为准，而不是沿用旧的“44 项固定”统计。

本轮还修复了一个迁移脚本自身的确定性缺陷：`V20260901__alert_active_dedup_key.sql` 曾调用基线末尾已删除的 `sp_add_column_if_missing` / `sp_add_index_if_missing`，干净数据库执行必然失败；现在改为一次性、显式的 `ALTER TABLE`，并由治理测试锁定该合同。该迁移仍需在真实 MySQL 8.0.46 上执行一次升级演练，确认历史重复数据收敛、唯一索引建立和回滚告警符合预期。

### 10.8 为什么之前会反复出现“没有问题”后又发现问题

此前结论的问题不在于软件永远不能出现新缺陷，而在于审查口径失真：

1. 把某一模块测试通过等同于整个跨模块合同闭合，漏掉 HPA 与 Deployment、Topic 常量与文档、Producer 与 ACL 等交叉约束。
2. 修复后只复跑目标测试，没有立即重跑仓库级治理门禁，导致新增代码本身引入的文档漂移和注释违规未被同步发现。
3. 用“当前搜索未再命中”表达“项目已经没有问题”，没有区分已证明修复、尚待运行复验和本次未覆盖三个集合。
4. 报告状态没有与当前工作树建立单调证据台账；工作树继续变化后，旧的绿色结果仍被沿用。

后续结论必须满足四个条件：每项问题有确定触发链；每项修复能指向根因和回归测试；跨配置不变量由治理测试覆盖；任何依赖真实中间件时序的结论保持 `RETEST_REQUIRED`，直到对应演练产出可复核证据。今后只能陈述“在声明的覆盖范围内未发现新的确定性缺陷”，不得再使用无范围的“没有问题”。

### 10.9 历史收尾验证记录（早于 Docker 恢复）

- Java 多模块 `mvn -q test`：通过（包括此前失败的 `SymbolMappingControllerIntegrationTest`）。
- 根治理套件 `python -m pytest -q tests`：`168 passed`。
- Python Sidecar：`pytest --no-cov -q` 通过；1 个在线 LLM 用例和 11 个 PostgreSQL 条件用例因未配置外部依赖而跳过；Ruff 检查与格式检查通过（107 个文件已格式化）。
- Python SDK：`8 passed`。
- 前端：Vitest `82 files / 418 tests passed`，Prettier、ESLint 和 Vite production build 均通过。
- `docker compose config --quiet`：通过；`git diff --check`：通过（仅 CRLF/LF 转换提示）。
- 当时 `docker info` 失败，Windows Docker daemon 未运行；该快照仅说明当时没有伪造运行时绿灯，现已由下面的 10.10 真实运行记录覆盖。

### 10.10 Docker 真实运行复核（2026-09-02）

本节覆盖当前工作树重新启动的本地依赖，不覆盖生产多节点拓扑、外部交易所或在线 LLM。

| 检查 | 结果 | 证据与边界 |
|---|---|---|
| MySQL 8.0.46 | 通过 | 全新卷健康；独立 `mysql-principal-init` 成功创建账号；Flyway 8 个迁移全部成功至 `20260901`，重复执行报告 up to date。 |
| ClickHouse 24.11 | 通过 | 全新卷初始化与独立迁移器均退出 0，`crypto_data` 建立 41 张表；此前因各 SQL 文件使用独立 client 导致数据库上下文丢失的问题已修复并加静态门禁。 |
| PostgreSQL 16/pgvector | 通过 | 容器健康，`pg_isready` 返回 accepting connections；初始化脚本成功。 |
| Redis 7 | 通过 | 密码认证模式下 `redis-cli ping` 返回 `PONG`。 |
| Java API Windows 受限运行 | 通过（Kafka 降级） | 当前源码重新打包；连接上述真实数据库；`/actuator/health/readiness`、登录、`/api/auth/me`、监控 freshness/latency 均返回 200。Kafka 镜像未就绪时消费者持续重连但不阻断 API readiness；实时消息链路未通过。 |
| Windows PowerShell + npm 前端 | 通过 | Vite 在 `127.0.0.1:5173` 启动；首页、静态资源和同源管理员登录校验通过；生产构建成功。 |
| Kafka 7.8.0 | 未完成 | `docker manifest inspect confluentinc/cp-kafka:7.8.0` 仍因访问 `registry-1.docker.io` 返回 EOF；未创建可运行容器，不得标记为通过。 |
| Flink JobManager/TaskManager | 未完成 | 依赖 Kafka 镜像及 Flink 镜像尚未在本机落地，未启动作业；checkpoint、watermark、DLQ 等条目保持 `RETEST_REQUIRED`。 |
| Python Sidecar Windows 受限运行 | 通过（确定性模式） | 已补齐 `psycopg` 与 `langgraph` 运行依赖；`/health`、带内部令牌的 `/ready`、`/capabilities` 和 facts-only `/api/cognition/brief/generate` 均取得真实 HTTP 响应。当前未配置 LLM，Agent/预测能力按合同显示不可用；Docker 化 Sidecar 镜像尚未启动。 |

本次运行新增三个确定性问题并已处理：

- **CR-58（已修复）**：MySQL 服务把需要迁移凭据的账号脚本错误挂到官方初始化目录，导致全新卷必然退出；已移除重复挂载，账号初始化只由 `mysql-principal-init` 负责。
- **CR-59（已修复）**：`FeedbackLogger` 与 `DecisionJournalService` 存在测试兼容重载构造函数但缺少生产构造注入标记，Spring 启动时按无参构造失败；已为生产构造函数增加 `@Autowired`，API 重新打包后真实启动通过。
- **CR-60（已修复）**：ClickHouse 官方入口逐个文件启动独立客户端，`schema-00` 的 `USE crypto_data` 不会传递给后续文件，增量脚本因此在默认库中查找业务表并退出；已在三个依赖未限定表名的脚本中显式选择数据库，并通过全新卷初始化、迁移器重放和回归门禁验证。
- **CR-61（已修复）**：Windows 启动入口误选系统 WSL `bash.exe`，无法发现 Windows npm；默认前端端口也与当前 Windows/CORS 运行约定不一致。入口现优先使用 Git Bash，npm 默认端口统一为 `5173`，并完成 PowerShell 真实启动与同源登录校验。

本轮追加镜像获取复核（2026-09-02）：

- `docker pull confluentinc/cp-kafka:7.8.0` 在 Docker Registry manifest 请求处返回 `EOF`；`docker manifest inspect flink:2.0.0-scala_2.12-java21` 同样返回 `EOF`。
- 因 Kafka 与 Flink 基础镜像均未落地，本机没有启动伪造替代品；Kafka broker、topic initializer、Flink JobManager/TaskManager、作业提交和端到端数据流继续保持 `NOT_RUN`，等待镜像仓库网络恢复后再执行。
- 进一步诊断显示 Docker daemon 使用 `http.docker.internal:3128` 转发到主机 Mihomo 代理 `127.0.0.1:7890`；三次 manifest 重试分别得到 `EOF`、`TLS handshake timeout`、`context deadline exceeded`。主机经代理访问 Registry 也出现间歇性 TLS 失败，故该阻塞属于外部代理/网络链路，不是镜像标签或项目配置。

修复后的验证补充：`FeedbackLoggerTest` 通过真实 Spring 容器注册两个日志 Bean，确认使用受管 executor；两个日志服务目标测试通过。根治理套件首次为 168 通过、1 失败（新增测试英文 docstring），修改为中文后源码规范门禁及 35 项相关测试全部通过；该失败不再遗留。

因此，当前可以严谨地声明：存储层、迁移链路、Java API、Windows npm 前端以及 Windows 受限运行的 Python Sidecar（确定性模式）已取得真实运行证据；Kafka/Flink、Docker 化 Sidecar 以及 Kafka→Flink→存储的全链路证据仍受镜像获取与资源条件限制，不能宣称全链路无条件完成。

### 10.11 当前工作树 Docker 复验补充（2026-09-03）

本节覆盖 2026-09-03 在当前工作树重新执行的运行结果，优先于 10.10 中“镜像未落地”的历史快照。

| 检查 | 结果 | 证据与边界 |
|---|---|---|
| Kafka | 通过 | `confluentinc/cp-kafka:7.8.0` healthy；topic-init exit 0；15 个主题可列出。 |
| Flink | 通过（需双 TaskManager） | JobManager 与两个 TaskManager healthy；7 个核心作业持续 `RUNNING`，checkpoint 正常。单 TaskManager 时 Trust Score/Cross Source 曾真实触发 `NoResourceAvailableException`，增加第二个 TaskManager 后恢复；本地默认并行度下必须启用 scale profile。 |
| Kafka→Flink→ClickHouse/Redis | 通过 | 注入当前容器时钟交易后，`dws_kline_1m`、`dws_kline_5m`、`dws_kline_15m`、`kline_data` 均出现对应 K 线；Redis latest/trust/监控键更新。ODS/DWD/明细表亦有真实记录。 |
| 容器化 API | 通过（CR-62） | 首次启动暴露 Compose 未传 `CLICKHOUSE_JDBC_URL`，API 错误访问 `localhost:8123`；已补齐 `clickhouse:8123` JDBC URL，重建后 readiness 200，日志确认目标正确。`COGNITION_PY_BASE_URL` 已改为可覆盖变量，本次运行临时指向宿主机 Sidecar。 |
| 采集器 | 通过运行态，外部源部分受限 | 容器 healthy，`/collector/health`=`LEADER/UP`，消息计数持续增长，Kafka producer 已发送 2000+ 条；当前网络 Binance 返回 451、Bybit 被远端关闭，OKX 的 BNB-BTC/BNB-ETH/SOL-ETH 被交易所拒绝，不能据此宣称三所全源实时通过。 |
| 容器化前端 | 通过（CR-63/CR-64） | `/health` 与 `/login` 返回 200；修复了 IPv6 `localhost` 探针误报，并将 Nginx 动态 upstream resolver 从错误的 `172.25.0.1` 改为 Docker DNS `127.0.0.11`；经 `/api/market/price` 代理实测 200，登录与 `/api/auth/me` 也经代理实测成功。 |
| Prometheus | 通过 | 容器运行，`/-/ready` 返回 200。 |
| Grafana | 通过（替代宿主端口） | `grafana/grafana:10.4.0` 已启动并经 `http://127.0.0.1:33001/api/health` 验证 `database=ok`、版本 10.4.0；默认 3001 被 Windows 端口策略拒绝，Compose 已支持 `GRAFANA_HOST_PORT` 覆盖。 |

本次运行保留的服务为上述核心 Docker 集；Python Sidecar 仍使用已验证的 Windows 实例，未再启动重复容器。当前 API 容器通过本次启动注入的 `COGNITION_PY_BASE_URL=http://host.docker.internal:18090` 访问该实例；若重新执行 Compose，必须继续提供该环境变量，或改为启动 Docker 化 Sidecar，不能直接依赖默认的 `crypto-cognition-py:8090`。当前结论是核心数据链路、容器 API/前端与 Prometheus/Grafana 已真实通过，但外部交易所可达性、在线 LLM 和 Python Sidecar 容器化仍未完成本机验收，不能写成“所有外部能力均无条件通过”。
### 10.12 当前工作树前端复验与交互修复（2026-09-03）

本节记录在 10.11 运行环境不变的前提下，对容器化前端进行浏览器级复验后发现并修复的问题。

| 编号 | 问题与根因 | 修复与证据 |
|---|---|---|
| CR-65 | 总览价格通过 HTTP 轮询刷新，但顶部实时状态只由 WebSocket `updatePrice` 更新；因此价格变化时仍显示“数据等待”。 | 在 `useDashboardWorkspace.loadMarketData` 将有效轮询结果统一写入 `appStore.updatePrice`，浏览器实测总览显示“最后一条实时数据于 3 秒前”；HTTP 轮询被明确视为有效到达路径。 |
| CR-66 | 数据血缘 ECharts 外层容器有动态高度，但内部画布初始化为 0 高度，导致页面出现空白图区域。 | 以布局模式和计算高度作为组件 key，延迟到节点数据完成后挂载，并将图表根容器设为纵向 flex 以保证内部画布继承可用高度；浏览器实测拓扑图 canvas `1234×866`，图形和标签可见。 |
| CR-67 | 40 个血缘节点在固定高度和固定间距下发生遮挡；桑基图节点集中在窄区域。 | 拓扑图按最大层节点数计算高度、增加横纵间距并截断超长标签；桑基图单独使用更大的动态高度（本次实测 1294px）、节点间距 22px。拓扑图与桑基图均可切换且无初始化空白。 |
| CR-68 | 深度分析“数据管道体征”和 DQ 面板由内容高度决定，左右高度不一致。 | `ops-section` 及两侧列改为 stretch/flex，管道卡片和 DQ 面板统一填满行高；浏览器实测两侧高度均为 `668.4px`。 |

前端回归结果：`npm run test:unit -- --run`（82 个测试文件、418 个测试）通过；`npm run lint:check`、`npm run format:check`、`npm run build` 均通过；容器重建后 `/health`、总览、深度分析、数据血缘路由均可访问。智能研判的 Java→Windows Sidecar 主体签名已在当前运行实例同步，聊天请求能够返回受控模板降级结果；由于本地未配置 LLM 密钥，不能将模板降级结果描述为在线模型推理成功。
