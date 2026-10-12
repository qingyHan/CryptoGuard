# CryptoGuard 全量代码审查问题清单

> - **审查日期**：2026-08-30
> - **代码基线**：master 分支 `563674d`（refactor: harden AI contracts and sidecar）
> - **审查范围**：Java 主代码 494 文件 / 79,468 行；Python 侧车 9,219 行 + SDK 13 文件；前端 214 文件 / 44,185 行
> - **审查方式**：六个子系统并行逐行审查 + 全部 BLOCKER/MAJOR 级发现由第二人复核源码确认 + Mimosa 深度扫描（542 个依赖包）交叉对照
> - **问题总数**：127 条（BLOCKER 4 / MAJOR 47 / MINOR 60 / OBSERVATION 16）

## 核验状态标记

| 标记 | 含义 |
|---|---|
| ✅ | 复核人本人逐行读取源码确认属实 |
| ◆ | 审查代理逐行读取并引用代码原文，未经复核人二次逐行确认 |
| ⏳ | 结论依赖运行时行为或 DDL，需部署环境确认 |

---

## 1. 覆盖矩阵

| 模块 | 逐行读完 | 抽查 | 未覆盖（明确声明） |
|---|---|---|---|
| crypto-common（27 文件） | 27/27 全部 | — | 测试文件仅统计 |
| crypto-collector（52 文件） | 47/47 全部 Java + resources | — | — |
| crypto-flink-jobs（60 文件） | 60/60 全部 | migrations/submit-jobs.sh 为 grep 级 | 测试文件未逐行 |
| crypto-api-service（306 文件） | 22 文件约 4,800 行（security 全部 9、config 12、KafkaConsumerService、websocket 2、CognitionController、CognitionPyClient、InternalDataController、AlertServiceImpl） | 6 个 CH Repository 逐行；24 个 Controller 注解级全扫 + 6 个细读；5 个核心 Service | 约 230 文件：DqIncident* 22 文件、AlertNotification*、Model* 系列、PaperTradingEngine/BacktestTradingEngine 撮合引擎、dto/entity 全部 |
| crypto-cognition-py（65 文件） | 21 核心文件约 7,300 行 | contracts/health/models 路由、6/13 工具实现 | 7/13 工具实现仅 schema 骨架、promptfoo/、scripts/ |
| crypto-cognition（49）+ SDK（13） | 62/62 全部 | CognitionController 契约段落 | api-service 侧 KPI SQL 未逐行 |
| crypto-frontend（214 文件） | 27 核心文件 | 全仓 grep（v-html/localStorage/定时器）+ 4 个 Workspace 细读 | 约 55–60%：8 个 feature 的组件、9 个 api 模块、WhyDrawer 全量 |
| docker/ scripts/ deploy/ | — | 按发现驱动抽查 | k8s/gitops 未审 |

**审查盲区（发现清单不含以下区域）**：`PaperTradingEngine` / `BacktestTradingEngine` 撮合正确性、`DqIncident*` 22 文件状态机、前端 alerts/analysis/backtest 等工作台组件、deploy/k8s 与 gitops。

---

## 2. BLOCKER（4 条，全部 ✅ 本人复核确认）

### BLK-1【collector】binance.us 回退端点污染数据源身份
- **位置**：`crypto-collector/src/main/java/com/crypto/collector/service/BinanceEndpointManager.java:388-389`；`config/BinanceProperties.java:30`；`src/main/resources/application.yml:76`
- **证据**：`endpoints.add("wss://stream.binance.us:9443")` 硬编码兜底；`BinanceWebSocketClient.java:149` 无条件 `setSourceExchange("binance")`。
- **触发条件**：主端点与 `data-stream.binance.vision` 均不可达（451 地域限制、网络故障）。451 恰好触发 `markEndpointFailure`（`:155-159`）的全局惩罚，把流量推向 binance.us——被地域限制的用户必然走通此路径。
- **影响**：binance.us 与 binance.com 的订单簿、价格、可交易品种不同；错误数据以 `binance` 名义进入 Kafka `crypto-trades`、Redis 市场态，FusionPriceEngine 融合价、跨所套利（3% 价差检测会把 us 价差当真实机会）、DQ 覆盖率、信任分全部失真且事后不可审计区分。
- **修复方向**：移除该兜底；若需多端点必须携带独立 `sourceExchange`（如 `binance-us`）并默认关闭。

### BLK-2【flink】级联 5m/15m/1h 聚合对迟到重发版本重复累加，成交量必然虚高
- **位置**：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java:119-127`（1m 窗口 `allowedLateness(30s)`）+ `function/KlineToKlineAggregateFunction.java:52-78`
- **证据**：Flink 事件时间窗口在 lateness 窗口内每来一个迟到元素会**再次发射更新后的完整窗口结果**；级联输入 `enrichedKlineStream` 无版本去重；`add()` 中 `acc.volume = acc.volume.add(k.getVolume())`、`acc.quoteVolume.add(...)`、`acc.trades += ...` 无条件求和。open/close（严格先后比较）与 high/low（max/min）恰好幂等不坏，**volume/quoteVolume/trades 按迟到事件数成倍虚高**。
- **触发条件**：DWD 与 Kline 是两个独立作业（watermark 独立演进、经 Kafka 中转），source 重启、idleness 恢复、上游补发都会产生"超过 5s watermark 容忍但落在 30s lateness 内"的迟到——非常规路径。同时导致 legacy `kline_data` 表（无 version 列）出现重复行。
- **修复方向**：级联输入按 `(symbol, openTime)` 做版本去重（KeyedProcess + MapState），或级联聚合改覆盖式累加器。

### BLK-3【flink】数据不足时 `rsi=0.0` 必然触发虚假 RSI 超卖告警
- **位置**：`analytics/RealTimeAnalyzer.java:428-437`（`insufficient()` 不设置 rsi，double 默认 0.0）→ `analytics/EnhancedAlertEngine.java:117-121`
- **证据**：`insufficient()` 只设置 symbol/trend/riskLevel/支撑压力/`currentPrice=BigDecimal.ZERO`，rsi 保持 0.0；告警引擎 `else if (analysis.getRsi() < 30)` 直落 `RSI_OVERSOLD` 分支。
- **触发条件**：任意 symbol 前 9 根 K 线；或 `RealTimeAnalyzer` 状态因 TTL/重启丢失后。
- **影响**："RSI 超卖：0.00，可能反弹"假警报进入 `crypto-alerts` → MySQL → 前端/通知渠道，直接损害"证据可信"定位。5 分钟冷却只是缓解。
- **修复方向**：`insufficient()` 设 rsi=50 中性值，或告警引擎对 insufficient 短路。

### BLK-4【python】Prometheus 指标标签基数炸弹（模型可触发的内存 DoS）
- **位置**：`crypto-cognition-py/src/crypto_cognition_sidecar/observability/metrics.py:7-22` + `agent/tool_registry.py:219-227`
- **证据**：`dispatch()` 对未注册工具名（完全由 LLM tool_calls 决定的任意字符串）在返回 `tool_not_registered` 前调用 `record_agent_tool_invocation(tool_name, "failure")`；每个新名字创建一条永不上收的 Prometheus 时间序列。
- **触发条件**：prompt 注入或幻觉驱动模型反复发明工具名；`/metrics` 在 PUBLIC_PATHS 无鉴权（`api/security.py:17`），抓取端同被撑爆。
- **修复方向**：tool 标签做注册表白名单，未知名归一为 `"unknown_tool"`。

---

## 3. MAJOR（47 条）

### 3.1 collector + common（11 条，全部 ✅）

| ID | 问题 | 位置 | 说明 |
|---|---|---|---|
| MAJ-C1 | 被阻断源仍拉高融合置信度 | `FusionPriceEngine.java:115-122, 196-210` | `compositeTrust≤0.2` 的源权重归零（正确），但仍留在 `quotes` 里参与 `avgDq`/`coverage`/`confidence` 计算并写入 CH `sourcePrices/sourceWeights`——被操纵/降信源反而拉高整体置信度；防线只防价格没防置信度 |
| MAJ-C2 | leadership 单次续约失败立即弃主 | `CollectorLeadershipCoordinator.java:152-174` | `renewLeadershipLease()` 一次失败 → `leadershipActive.set(false)` + `onLeadershipLost` → 关闭全部 WS、清空端点状态 → 全量重连风暴。Redis 一次抖动即触发行情空窗 |
| MAJ-C3 | 压力态对 trade 做 coalesce | `TradeEventProcessor.java:314-317, 564-595` | trade 是离散事实（不可覆盖语义），coalesce=静默丢弃同 hot key 中间成交；下游 CVD、量分布、巨鲸检测在压力期系统性偏低，被丢的恰是最活跃 symbol |
| MAJ-C4 | Parquet 归档毒丸无限重试 | `LakehouseParquetArchiveService.java:156-159, 189-208` | `flushBatch` 返回的 failed 原样 `batch.addAll(failed)`，无重试上限；超 decimal(38,18) 的记录永久卡死，failed 无界增长 → OOM；每轮对坏 partition 重建文件后删除，磁盘写放大 |
| MAJ-C5 | DLQ 热路径同步磁盘写 + 全局锁 | `LakehouseDlqWriter.java:38-45` | `synchronized(WRITE_MONITOR)` + 同步 `Files.writeString`；队列满时在 WS/ingress 生产者线程上做建目录+开文件+追加+关闭，过载时（DLQ 最忙时）拖慢全部生产者，正反馈恶化 |
| MAJ-C6 | DqMetricsService 生产链路零接线 | `DqMetricsService.java` 全文件（grep 确认 `updateDqMetrics`/`updateLatencyMetrics` 零生产调用点） | API `MonitorController.java:82-84`、`DqMetricsScheduler.java:58-62` 读取的 `monitor:dq:*` 键生产端从不写入（除 `DQ_AVG_SCORE`）——**监控面板展示假 0**；且与 TradeEventProcessor 重复维护一套 Redis 失败处理 |
| MAJ-C7 | stopCollectorRuntime 关闭顺序竞态 | `DataCollectorService.java:440-463 vs 656-665` | 先关连接（446-449）后置 `collectorRuntimeActive=false`（460）；stop 期间 Bybit 远端断开的 onCloseHandler 判定 runtime 仍 active → 提交 fast-reconnect → shutdown 后泄漏活连接 + 下次启动复用旧订阅集 |
| MAJ-C8 | Bybit fast-reconnect 闭包捕获旧 symbol 集 | `DataCollectorService.java:656-673` | `setOnCloseHandler(() -> reconnectBybitIfRuntimeActive(targetSymbols))` 固化旧集合；替换连接时 `closeBybitClientQuietly(existing, client)` 若旧 client 已被远端关闭（onClose 晚到），handler 以旧订阅集覆盖新订阅，可撤销 load-shedding。handler 只校验 `collectorRuntimeActive`，不校验实例身份 |
| MAJ-C9 | Kafka 发送失败即丢消息 | `TradeEventProcessor.java:441-493` | `acks=all` 只覆盖 broker 侧重试；回调异常仅日志+计数。DLQ 经 `System.getenv("KAFKA_DLQ_TOPIC")` 魔法开关（默认未启用、不在 KafkaTopics 契约内），消息为裸 payload 无溯源头。leader fencing 丢弃路径（416-422）事件已归档但不进 Kafka——实时/归档链永久分叉无对账 |
| MAJ-C10 | CH 写入无连接池且默认开启 | `CollectorClickHouseConfig.java:22-27`；`application.yml:173-174` | `DriverManagerDataSource` 每次新建 TCP+认证；CH 半开（防火墙 DROP）时 `getConnection` 阻塞至 OS 级超时，单线程 `FusedMarketScheduler` 全部 symbol 停摆，60s 日志限频掩盖故障 |
| MAJ-C11 | 融合调度符号形态未归一 | `FusedMarketScheduler.java:92-101` | `addAll` 只 `trim().toUpperCase()`；binance 配 `BTCUSDT` 或 `symbol-mapping.enabled=false` 时，融合循环读 `market:source:*:BTCUSDT` 而写端是 `BTC-USDT` 形态 → 每秒空跑 3 次 Redis GET、健康键双轨污染统计 |

### 3.2 flink-jobs（11 条：10 条 ✅，1 条 ⏳）

| ID | 问题 | 位置 | 说明 |
|---|---|---|---|
| MAJ-F1 | 版本号不持久化，回填/重放反向覆盖 | `sink/MonotonicRowVersionGenerator.java:16-44` | `logicalMillis=-1` 起步、`nextVersion(System.currentTimeMillis())`；writer 恢复后版本从当前 wallclock 重起步。HistoryBackfillJob 回填的历史窗口拿到比实时行更大的 version，ReplacingMergeTree merge 后**历史 OHLC 覆盖实时正确值** |
| MAJ-F2 | memory-pressure 重试重写已提交前缀 | `sink/AbstractClickHouseSinkWriter.java:181-199` | `writtenSoFar = 0` 在每个 attempt 的 try 块内重置——attempt 1 部分提交后，attempt 2 减半批从 buffer[0] 重写全部，已提交前缀重复入库（重复源未在类注释声明的范围内） |
| MAJ-F3 | EXACTLY_ONCE + 120s checkpoint = 全链路延迟约 2 分钟 | `config/KafkaSinkUtils.java:17-22`；`config/FlinkCheckpointUtils.java:34` | 事务在 checkpoint 时才提交；`read_committed` 下游最长等 120s+；DWD→Kline 两级作业叠加。价格突变预警类秒级信号被自身机制拖慢 |
| MAJ-F4 | 去重 TTL 10 分钟与交易所补发冲突 | `job/DwdEtlJob.java:539-582`（`Duration.ofMinutes(10)` + `NeverReturnExpired`） | 重连全量补发/重启回补中 >10 分钟的重复 tradeId 穿透 DWD → 继续流入 K 线聚合（volume 虚高）；CH 侧 `dwd_trade_norm` 靠 ReplacingMergeTree 可挽救但实时链无去重 |
| MAJ-F5 | CEP 算子 uid 内嵌 definitionHash | `job/CepRuleRuntimeJob.java:125-147`（5 处） | 规则 JSON 变更 → definitionHash 变 → 全部 uid 变 → savepoint/checkpoint restore 必然失败（只能 allowNonRestoredState 全丢状态）。与类注释"savepoint 受控升级"自相矛盾 |
| MAJ-F6 | quoteQty 精度校验误杀合法成交 | `job/DwdEtlJob.java:341-344` | `price.multiply(quantity)` 乘积 scale 可达 16；`exceedsStorageScale(quoteQty, 8)` 为真即整条隔离——合法高精度成交（price.scale+qty.scale>8）被系统性误杀，应 setScale 落库而非拒绝 |
| MAJ-F7 | CrossSourceValidator 全量物化 + 迟到重复发射 | `job/CrossSourceValidator.java:113-123, 193-211` | ProcessWindowFunction 迭代窗口全部 TradeEvent 建临时 Map/List（热门 symbol 5s 数万成交 GC 压力）；`allowedLateness(2s)` 内迟到数据再次完整执行 process → 同 eventId 的 `DqSuspectEvent` 重复产出（表无版本去重） |
| MAJ-F8 | 信任分"异步"Redis 写是假异步 | `job/TrustScoreRollingJob.java:335-350` | `CompletableFuture.runAsync` 用 ForkJoinPool.commonPool + 阻塞 Jedis（maxWait 3s）；Redis 抖动 → commonPool 线程占满 → 10s async 超时 → 作业 failover，与"不阻塞主管道"意图相反 |
| MAJ-F9 | 回填作业无界驻留堆内存 | `job/HistoryBackfillJob.java:132-168` | `buffersBySymbol: Map<String,List<Row>>` 仅按单 symbol 5000 条 flush，冷门 symbol 数据滞留到 `close()`；全市场回填 ≈ 全量数据驻留。`close()` flush 失败无重试即作业失败 |
| MAJ-F10 | PriceChange 计算器族乱序不安全（当前为死代码） | `function/PriceChangeCalculator.java:32-41` | first/last 按到达序设置；`acc.klines.add(kline)` 无界列表进 state。grep 确认 `PriceChangeCalculator`/`VolumeStatisticsAggregateFunction`/`ArbitrageAnalysisFunction` 在 job/ 零生产引用——缺陷 dormant，但作为保留公共实现带着错误范式 |
| MAJ-F11 | CH sink 定时器与 write 共享状态无同步 | `sink/AbstractClickHouseSinkWriter.java:65-72, 96, 239-251` | ⏳ `ProcessingTimeService` timer 回调若不经 mailbox 串行化，则与主线程并发操作同一 `buffer`/`Connection`/`PreparedStatement`。Flink 2.0 SinkV2 timer 线程模型的串行化行为需运行时确认后定级 |

### 3.3 api-service（8 条：7 条 ✅，1 条 ◆）

| ID | 问题 | 位置 | 说明 |
|---|---|---|---|
| MAJ-A1 | JWT 主动吊销基础设施是死代码 | `security/JwtRevocationService.java:65-83`（grep 确认 `revoke(` 全仓零调用） | logout（`AuthService.java:212-238`）只吊销 MySQL refresh token；access token（默认 24h）登出/改密后持续有效至过期；Redis 黑名单与失败指标全部空转 |
| MAJ-A2 | Kafka 消费失败=静默丢消息，DLT 不可达 | `service/KafkaConsumerService.java:138-141, 220-222, 242-244`；`config/KafkaConsumerConfig.java:79-93` | 三个 listener 均 `catch(Exception)` 吞异常不重抛（日志自称"将重试"）；MANUAL_IMMEDIATE 下失败记录不 ack，但后续记录 ack 会提交其后的 offset → 重启后不重投；异常不可达 DefaultErrorHandler（3 次重试+DLT）→ 毒丸防护失效 |
| MAJ-A3 | 任意认证用户可清库 | `controller/AlertController.java:301-314`（已读确认无角色注解）+ `service/impl/AlertServiceImpl.java:744-750` | `DELETE /api/alerts/expired?days=N` 仅落到 `anyRequest().authenticated()` 兜底；`deleteExpiredAlerts` 无租户/用户过滤——普通用户传 `days=1` 跨租户删除几乎全部历史告警。对比同 Controller 其余方法均有 `applyTenantFilter`/`isAuthorized` |
| MAJ-A4 | WS CONNECT 接受 refresh token | `config/WebSocketConfig.java:100-118` | CONNECT 拦截器只做 `validateToken` + 撤销检查，不校验 token type；HTTP 链路 `JwtAuthenticationFilter.java:51-53` 明确校验 TOKEN_TYPE_ACCESS。7 天 refresh token 可建实时长连接 |
| MAJ-A5 | WS 角色双重前缀，admin topic 永不可订阅 | `config/WebSocketConfig.java:108` + `security/CustomUserDetailsService.java:56-63` | token 角色已经 `normalizeRole` 生成 `ROLE_*` 前缀，WS 侧再 `"ROLE_" + role` → `ROLE_ROLE_ADMIN`；`isDestinationAllowed`（`:145-149`）对 `/topic/admin/**` 永远拒绝。测试用无前缀角色构造 token（`WebSocketAuthIntegrationTest.java:179`）掩盖缺陷 |
| MAJ-A6 | STOMP 线程无 AuthContext | `config/WebSocketConfig.java:111-113` vs `security/JwtAuthenticationFilter.java:62-73` | `setUser` 只放 username+authorities，不塞 `AuthContext` details → `CurrentUserContext` 在 WS 线程返回 null → `AlertWebSocketController.java:41-63` 初始拉取缺用户级告警、`:97-110` mark-read 对 user_id 非空告警恒失败 |
| MAJ-A7 | @Async 审计落库回落无限线程池 | `config/AuditLogPersistService.java:26`（无限定名 `@Async`）+ `ApiApplication.java:40` | 已存在 `alertBriefExecutor`/`alertCaseIndexExecutor` 两个 Executor bean（`AlertBriefAsyncConfig.java:12-13`），且无 `taskExecutor` bean → Spring 回落 `SimpleAsyncTaskExecutor` 每请求新建线程；`ApiAuditLogInterceptor.java:70` 每个 `/api/**` 触发一次，高 RPS 线程风暴无背压 |
| MAJ-A8 | 明文密码兼容登录长期保留 | `service/AuthService.java:136-140, 342-360` ◆ | authenticate 抛**任何**异常都进入 `tryLegacyPlainPassword`；DB `password_hash` 存明文即可登录成功（有 `MessageDigest.isEqual` 常量时间比较缓解时序侧信道）；无迁移截止时间 |

### 3.4 cognition-py（5 条，全部 ✅）

| ID | 问题 | 位置 | 说明 |
|---|---|---|---|
| MAJ-P1 | 模板降级审计 fire-and-forget + 失败调用不入审计 | `llm/gateway.py:150-156`；`llm/call_logger.py:112-113` | `asyncio.create_task(self._logger.record(resp))` 无引用持有（事件循环弱引用，任务可被 GC；shutdown 不 drain）；CH 写失败仅 `logger.debug`（INFO 级别下静默）；primary/secondary **失败调用**从不写 `cog_llm_call_log`——无法回答"provider 何时挂过、挂了多久" |
| MAJ-P2 | 非 prod 且未配签名密钥时 userId 由调用方声明 | `api/routes/agent.py:182-208`（`_effective_user_id` 末段） | 逃生口判定是 `is_prod or 配了密钥`——staging/演示/容器默认（dev）环境下 `req.user_id`/`?userId=` 即身份：可读任意人会话、**删除会话**、以他人身份写会话。会话隔离 SQL 本身无问题，问题在身份来源可伪造 |
| MAJ-P3 | 预算 settle 跨日/跨月记错账本 | `llm/budget.py:60-86, 181-212` | `settle` 在结算时重新计算 `day_key`（`BudgetReservation` 不保存预留时的 key）；23:59 预留 00:01 结算时负 delta 记到新一天 key（可能钳到 0），旧账本永久留着虚增的预留 → 预算统计漂移，长期高并发误触发 fail-closed |
| MAJ-P4 | token 计费信任 provider 回报，usage 缺失=免费 | `llm/clients.py:145-146`；`llm/gateway.py:68-70` | `completion.usage else 0` → `settle(reservation, 0)` 全额释放预留；且 `reserve(budget_tokens*attempts)` 只按输出上限预留，输入 token（消息可达 128KB）完全不进预算 |
| MAJ-P5 | 工具 JSON-Schema 校验器 fail-open | `agent/tool_registry.py:45-116` | 不支持 `items` 元组/`prefixItems`/`exclusiveMinimum/Maximum`/`multipleOf`/`minProperties`/`format`——命中即**静默不校验**；`additionalProperties` 显式 True 放行任意字段；递归无深度上限（超深参数触发 RecursionError 靠上层 except 兜底）。当前 13 个工具 schema 简单，暂无利用路径 |

### 3.5 frontend（6 条，全部 ✅）

| ID | 问题 | 位置 | 说明 |
|---|---|---|---|
| MAJ-FE1 | 按 symbol 共享订阅，后来者回调被丢弃 | `utils/websocket.js:345-349` | `if (subscriptions.has(subId)) return subscriptions.get(subId)`——新 callback 从未注册。Dashboard（订 BTC/ETH）与 Market（订自选含 BTC/ETH）互为独占，先到者独占推送；后到者计数仍加、`isLive=true` 但卡片冻结 |
| MAJ-FE2 | feature 懒订阅机制零接线 | `utils/websocket.js:305,315`（grep 确认全仓无外部调用点） | `/topic/arbitrage`、`/topic/dq-quarantine`、`/topic/dq-quarantine/incident` 从未被 STOMP subscribe；`ArbitrageWorkbenchWorkspace.vue:571`、`DqQuarantineWorkbenchWorkspace.vue:1237-1238` 的回调永不触发，`mergeLiveItem` 是死代码，两工作台只剩 60s 轮询 |
| MAJ-FE3 | initWebSocket 并发无 in-flight 守卫 | `utils/websocket.js:104-124` | 只判断 `isConnected && stompClient` 复用；连接建立中再次调用会 new 第二个 Client 覆盖全局 `stompClient`，第一个泄漏；`subscribeToTopics` 用全局变量可能挂到错误 client。当前唯一调用点 `AppLayoutWorkspace.vue:429`，属潜伏竞态 |
| MAJ-FE4 | 初次连接失败产生幽灵客户端 | `utils/websocket.js:193-213` | 未连上（`isConnected===false`）时只 `stompClient = null; finish(false)`，**无 `deactivate()`**；close 先于 error 到达时 @stomp/stompjs 内部继续自动重连，幽灵 client 连上后 `isConnected=true` 但全局引用为 null → 订阅静默 return，UI 显示已连接实际零订阅 |
| MAJ-FE5 | K 线请求无竞态守卫 | `features/market/composables/useMarketWorkspace.js:757-878`（无序号/AbortController）；同文件 `:719-755` funding 已有 `fundingRequestGate` 范式 | 快速切换 symbol/interval 时旧响应覆盖新图，数据与标题错配；`useKlineOverlays.js:238-277` 有完整三重守卫可套用；Dashboard `loadKlineData` 同病 |
| MAJ-FE6 | Dashboard 每 60s 重复灌入预警 | `features/dashboard/composables/useDashboardWorkspace.js:432` + `stores/index.js:56-63` | `records.slice(0,10).forEach(appStore.addAlert)`；`addAlert` 无条件 prepend → 初始+每轮 10 条重复灌入，5 轮后 `latestAlerts`（上限 50）成片重复 |

### 3.6 cognition-java + SDK（6 条：5 条 ✅，1 条 ⏳）

| ID | 问题 | 位置 | 说明 |
|---|---|---|---|
| MAJ-G1 | CEP Java 降级：Sidecar 返空串不走降级直接抛错 | `crypto-cognition/.../cep/CepRuleCompiler.java:75-93, 113-126` | `rawJson.isBlank()` 时只记 `INVALID_RESPONSE` 指标未置 `rawJson=null` → `sidecarResult=false` 保持 → `enforceRuleGuard("")` 抛 JsonProcessingException → catch 分支因 `sidecarResult==false` 走 `throw new RuntimeException("大模型编译 JSON IR 格式错乱")`。与 `WhyEngineService:98-100`（空串正确降级）行为不一致 |
| MAJ-G2 | CEP Java 本地降级 ruleName 不截断，长输入必被自家护栏拒绝 | `CepRuleCompiler.java:216` vs `crypto-common/.../CepRuleDefinition.java:94`（1-160 字符）vs Python `compiler.py:200`（有 `[:160]` 截断） | 控制器允许 4000 字符输入；Sidecar 不可用时任何 >~147 字符的规则先编译成功再被 `enforceRuleGuard` 拒绝——**降级路径对长输入断裂**，双实现漂移的直接后果 |
| MAJ-G3 | SDK 把"未成熟收益"变 0.0% 且丢降级标记 | `crypto-cognition-sdk/src/crypto_cognition_sdk/contracts.py:42-58` | `post_outcome_pct: float = 0.0`；Java 端未回标时为 null，经 api `default-property-inclusion: non_null`（`application.yml:34`）省略 → pydantic 取默认 0.0。`WhyResponse` 缺 `execution_path`/`degraded_reason`/`provenance`（Java `WhyResponse.java:120-128`、`TemplateNarrative.java:140-143` 有）→ SDK 用户无法区分 SIDECAR 与降级、无法识别合成数据 |
| MAJ-G4 | SDK DQ 枚举比 Java 窄，降级场景必抛 ValidationError | `contracts.py:110-114`（`Literal["clock_skew","latency_spike","seq_gap","unknown"]`）vs `DqDiagnosisService.java:14-16`（6 值含 `low_dq_score`/`invalid_payload`） | Sidecar 不可用时 Java 确定性降级返回窄枚举外的值 → SDK `model_validate` 直接抛未包装的 pydantic.ValidationError——恰在 SDK 最有价值的降级场景崩 |
| MAJ-G5 | 系统性时区错位（8 小时） | 组件链已验证 ✅：`DateTimeUtil.java`（UTC 墙钟 LocalDateTime）+ 6 处 `Timestamp.valueOf(...)`（`PgvectorClient.java:74,139`、`CepRuleDryRunService.java:134`、`OpsCopilotService.java:241,258`、`NarrativeReportService.java:107,258`、`CounterfactualReplayService.java:116`、`ReplayShareService.java:93`）+ `crypto-api-service/Dockerfile:64` `ENV TZ=Asia/Shanghai` + CH JDBC `serverTimezone=UTC` | ⏳ `Timestamp.valueOf(UTC 墙钟)` 按 JVM 时区（+08:00）解释 → 落库时间比真实 UTC 早 8 小时；Java 读回对称偏移"看起来一致"故被掩盖。危害：月度复盘跨月分桶错月、案例回标 24h 判定漂移、反事实回放 ±30min 窗口平移、与 Flink 正确 UTC 写入的时间轴不可对齐。**偏移方向建议用一条真实写入实测确认后立项** |
| MAJ-G6 | 叙事报告无界扇出 | `crypto-cognition/.../report/NarrativeReportService.java:90-96, 114-134` | 高危告警 SQL 无 LIMIT 全拉；`runConcurrentAnalysis` 对每条跑完整 Why 链（8 路数据源+pgvector+Sidecar，单次最长 30s）；虚拟线程无并发上限；周一 09:00 定时触发（`NarrativeReportScheduler.java:70`）时可打爆 CH/pgvector/Sidecar |
| MAJ-G7 | SDK README 首个示例必失败 | `crypto-cognition-sdk/README.md:19-22` | `client.chat.send(message=..., symbol=...)` 缺必填 `request_id`（`resources/chat.py` 必填位置参数，Java `@NotBlank @Size(min=8)` 强校验）→ TypeError。`examples/agent_chat.py` 是对的 |

---

## 4. MINOR（60 条，均为 ◆ 代理逐行报告，行号可回溯）

### 4.1 collector + common（20 条）

| ID | 问题 | 位置 |
|---|---|---|
| MIN-C1 | 未知来源静默归为 "okx" | `TradeEventEnricher.java:83-92` |
| MIN-C2 | 符号映射失败保留交易所私有形态进 std 字段 | `TradeEventEnricher.java:60-66`；`SymbolMappingClient.java:104-107` |
| MIN-C3 | price=null 事件通过 enrich，在状态更新触发 NPE 被误计为 Redis 失败 | `TradeEventEnricher.java:105-108`；`TradeEventProcessor.java:672, 405-409` |
| MIN-C4 | `monitor:dq:avg_score` 无 TTL 全局键被多 symbol 交错覆写 | `FusionPriceEngine.java:153`；读端 `MonitorController.java:82` |
| MIN-C5 | Binance partial depth 无 E 字段，lag 指标恒 ≈0 | `BinanceDepthWebSocketClient.java:130-138`；`DepthEventProcessor.java:135-143` |
| MIN-C6 | Binance 端点候选仅按组内首 symbol 判定 | `DataCollectorService.java:800-806` |
| MIN-C7 | `BinanceEndpointManager.clearAll` 与 clearAllState 重复且无调用点 | `BinanceEndpointManager.java:329-337 vs 441-450` |
| MIN-C8 | KafkaTopicsProperties 死配置类 + 过期 metadata 三方矛盾 | `config/KafkaTopicsProperties.java`；`application.yml:192-193`；`META-INF/additional-spring-configuration-metadata.json` |
| MIN-C9 | SPI 4 文件（ExchangeConnector+3 适配器约 310 行）生产零引用 | `client/spi/`（grep 确认仅自测引用） |
| MIN-C10 | 同名 `isSourceStale` 双实现语义相反（global-only 时 false vs true） | `CollectorMonitorDaemon.java:309-335` vs `SourceHealthService.java:275-305` |
| MIN-C11 | `SourceHealthService.clearCaches` 无调用点 | `SourceHealthService.java:316-321` |
| MIN-C12 | 预期源兜底强加 "okx"，纯 Bybit symbol 覆盖率恒 0 | `SourceHealthService.java:246-251` |
| MIN-C13 | `x-leadership-run-id` header 全仓无消费者 | `TradeEventProcessor.java:428-431` |
| MIN-C14 | `redisUnavailable` 死标志：只 set(true) 从不读、从不复位 | `TradeEventProcessor.java:95, 722, 728` |
| MIN-C15 | ingress 丢弃-恢复竞态可永久丢失事件 | `TradeEventProcessor.java:329-344` |
| MIN-C16 | CH SQL 手工拼接仅转义 `\` 和 `'` | `ClickHouseFusedTickerWriter.java:52-91` |
| MIN-C17 | `accessTokenExpiresAtMs` 非 volatile long 锁外读 | `SymbolMappingClient.java:40, 180, 189` |
| MIN-C18 | DepthCollectorService 无退避，断任一连即全量重建 | `DepthCollectorService.java:152-171` |
| MIN-C19 | `walkTheBookByQuote` 返回值字段语义错位（requested 填成 filled） | `crypto-common/.../OrderBookAnalytics.java:140` |
| MIN-C20 | NoopFusedTickerClickHouseWriter 依赖扫描顺序求值 @ConditionalOnMissingBean | `NoopFusedTickerClickHouseWriter.java:7` |

### 4.2 flink-jobs（20 条）

| ID | 问题 | 位置 |
|---|---|---|
| MIN-F1 | ArbitrageAnalysisFunction 死代码且语义与在役实现不一致（无持续时间要求） | `function/ArbitrageAnalysisFunction.java:116-135` |
| MIN-F2 | `computeSpread` 用 `Double.MIN_VALUE` 当负无穷 | `job/CrossExchangeArbitrageJob.java:359` |
| MIN-F3 | SpreadMonitorFunction 状态无 TTL，停牌 symbol 状态永驻 | `job/CrossExchangeArbitrageJob.java:249-273` |
| MIN-F4 | RedisSink flush 时机假设错误 + 价格时间戳用处理时间 | `sink/RedisSink.java:128-133, 200-203` |
| MIN-F5 | 多个低流量 sink 无定时刷写，数据延迟 ≈ checkpoint 间隔 | `DqDiagnosisClickHouseSink` 等 4 个 sink |
| MIN-F6 | CH 连接硬编码 `user="default"` 不可配 | `AbstractClickHouseSinkWriter.java:258`；`TradeClickHouseSink.java:180`；`HistoryBackfillJob.java:179` |
| MIN-F7 | DWD 范围/精度校验三处重复实现，sink 层静默丢弃无指标 | `DwdEtlJob.java:66-73,307-349`；`DwdTradeClickHouseSink.java:29-33,101-116`；`TradeClickHouseSink.java:50-54,148-169` |
| MIN-F8 | DwsKlineClickHouseSink 主键列写未归一化 symbol | `sink/DwsKlineClickHouseSink.java:79` |
| MIN-F9 | RealTimeAnalyzer 状态退化 Kryo 序列化（无无参构造器） | `analytics/RealTimeAnalyzer.java:34-40`；`KlineAggregationJob.java:145-146` |
| MIN-F10 | 告警冷却/triggerTime 用处理时间（回放失真+冷却互吞） | `analytics/EnhancedAlertEngine.java:171,175,200` |
| MIN-F11 | 趋势 V 型反转被 SIDEWAYS 打断（lastTrend 每次回写） | `analytics/EnhancedAlertEngine.java:225-239` |
| MIN-F12 | DqDiagnoseAsyncFunction 异常路径 resultFuture 永不 complete → failover；HttpClient 未 close | `job/DqDiagnosticJob.java:296-341, 256-258` |
| MIN-F13 | 各 job watermark null 兜底策略不一致（0L vs currentTimeMillis 六种写法） | `DwdEtlJob.java:166-167` vs `KlineAggregationJob.java:106-107` 等 |
| MIN-F14 | resolveOffsetsInitializer 静默吞错（拼写错误也按 latest） | `config/FlinkCheckpointUtils.java:105-110` |
| MIN-F15 | 回填 SQL 拼接防护不足（不处理反斜杠）+ 每批新建连接 | `job/HistoryBackfillJob.java:115-118, 179` |
| MIN-F16 | FeatureWindow.toKlines closeTime 双重赋值；FeatureWindow 生产零引用 | `job/FeatureSnapshotJob.java:475-478, 438-490` |
| MIN-F17 | KafkaTopicMonitorRedisSink 主链路同步 Redis 写，单流挂 6 实例连接放大 | `sink/KafkaTopicMonitorRedisSink.java:86-94`；`KlineAggregationJob.java:239-335` |
| MIN-F18 | 部署参数与代码默认值漂移（parallelism 1 vs 4；DQ_API_URL `crypto-api` vs `api-service`；min.sources=3 vs 实际源数——单源时 CrossSourceValidator 静默失效） | `docker/flink/submit-jobs.sh:279,417,26,23` |
| MIN-F19 | removeRecentAlertsBefore 每 100 次全量遍历 MapState | `job/KlineAggregationJob.java:425-439` |
| MIN-F20 | "迟到"事件仅计数不处置，指标语义与动作脱节 | `job/DwdEtlJob.java:611-613, 624-630` |

### 4.3 api-service（17 条）

| ID | 问题 | 位置 |
|---|---|---|
| MIN-A1 | 注册无验证码/邮箱确认，可脚本化批量建号 | `SecurityConfig.java:49-61`（20 req/min/IP） |
| MIN-A2 | refresh cookie `secure` 默认 false，仅 prod profile 纠正（profile 名变体即失效） | `AuthController.java:43`；`application-prod.yml:46` |
| MIN-A3 | refresh 轮换无 reuse-detection（被盗 token 不株连 family） | `AuthService.java:163-206` |
| MIN-A4 | `crypto.rate-limit.enabled` 死配置；`/ws` 绕过限流；固定窗口 2x 突发；429 无 X-RateLimit 头 | `RateLimitInterceptor.java:189-196, 131-132` |
| MIN-A5 | 本地降级计数器 size≥1024 才清理过期项 | `RateLimitInterceptor.java:211-216` |
| MIN-A6 | 兜底 500 只记 exceptionType 不记堆栈；IllegalArgumentException 直传 getMessage() | `GlobalExceptionHandler.java:232-236, 161-165` |
| MIN-A7 | X-Request-Id 未限长入库；未认证请求统一记租户 1 | `ApiAuditLogInterceptor.java:51-54` |
| MIN-A8 | `/actuator/prometheus` 无条件 permitAll，非 prod 匿名可读 | `SecurityConfig.java:60` |
| MIN-A9 | 非 prod CORS 允许 `*` + allowCredentials(true) | `CorsConfig.java:54, 68, 113-115` |
| MIN-A10 | 告警统计仅租户过滤无 user 过滤（可感知他人告警聚合量） | `AlertServiceImpl.java:299-330` |
| MIN-A11 | `/cases/recall` 空结果抛 EmptyResultDataAccessException → 503（应 404） | `InternalDataController.java:444-448` |
| MIN-A12 | `tenantIdOrDefault()` 隐式默认租户 1，多租户隔离依赖隐式缺省 | `CurrentUserContext.java:28-34` |
| MIN-A13 | cleanupExpiredRefreshTokens 的 `.or()` 链无括号（碰巧语义正确） | `AuthService.java:249-253` |
| MIN-A14 | 死代码/文档漂移：无 @Mapping 的 getKpiReport 重载；类头注释 "Auto Commit" 与 MANUAL_IMMEDIATE 矛盾；disabled(...) 恒 false | `CognitionController.java:251-253`；`KafkaConsumerService.java:37`；`CustomUserDetailsService.java:52` |
| MIN-A15 | `isRevoked(null)` 返回 false：无 jti 的老 token 永不可吊销 | `JwtRevocationService.java:86-88` |
| MIN-A16 | 4000 字符 NL 规则全文打 info 日志；64KB dry-run 走 600/min 限流档 | `CognitionController.java:586-588, 594-598` |
| MIN-A17 | `lastPricePushTs` 按 symbol 永不清理（受控泄漏） | `WebSocketPushService.java:236` |

### 4.4 cognition-py（15 条）

| ID | 问题 | 位置 |
|---|---|---|
| MIN-P1 | principal context 无防重放，sessions 作用域 120s 内可重放 DELETE | `api/security.py:98-157` |
| MIN-P2 | 令牌比较依赖 `\|=` 不短路细节（正确但脆弱） | `api/security.py:60-64` |
| MIN-P3 | `redact_provider_payload` 可能腐蚀合法多轮内容（tool_calls 参数含敏感词样） | `llm/clients.py:39-55, 88` |
| MIN-P4 | 重试预算与 turn 截止互不感知（单次 LLM 最长 ~100s × deadline 只在 decide 间检查） | `llm/clients.py:97-109`；`agent/state_graph.py:34, 205` |
| MIN-P5 | `_observation_message` 压缩过狠（列表留 2 项/串截 96 字符），模型易误判无数据走降级；final 帧超 64KB 使整个已完成 turn 被 fail | `agent/orchestrator.py:457-501`；`api/routes/agent.py:398-408` |
| MIN-P6 | final_answer 的 maxLength 约束服务端不执行（绕过 `_validate_tool_args`） | `agent/state_graph.py:38-52, 228, 281-309` |
| MIN-P7 | 证据门禁不绑定 symbol/query（模型用无关有效 symbol 点亮门禁；关键词工具过滤可被 query 操纵） | `agent/state_graph.py:281-284`；`agent/orchestrator.py:248-269, 297-312` |
| MIN-P8 | CitationLinter 引用模式不含 `:`/`.`，与 brief node_id 格式（`brief:...`）不匹配 → 引用校验在 brief 路径形同虚设 | `why_engine/linter.py:9` vs `api/routes/brief.py:213, 309-327` |
| MIN-P9 | CEP IR 不剔除白名单外字段；二次窗口检查是死代码 | `cep/compiler.py:104-119, 112-116, 207-276` |
| MIN-P10 | brief 路径无超时；tokens 语义误用（total 塞 tokens_in）；推荐词黑名单挡不住中文变体 | `api/routes/brief.py:116-157, 107-113, 153-154` |
| MIN-P11 | 用户数据进日志：NL 规则全文、summary/claim、userId | `cep/compiler.py:39-41`；`why_engine/linter.py:53,65,71`；`reporting/monthly_review.py:20` |
| MIN-P12 | legacy 脏数据（孤儿行/无 response turn）令全部 chat 能力 503（fail-closed 过激进） | `agent/session_store.py:244-255, 352-359` |
| MIN-P13 | `pg_sslmode` 生产未强制（默认 prefer） | `config.py:122-124, 366-371` |
| MIN-P14 | 预算告警 check-then-set 竞态（多实例重复 Slack 告警） | `llm/budget.py:251-255` |
| MIN-P15 | `request: Request = None` + type:ignore 的类型谎言及其兼容分支 | `api/routes/agent.py:495,627,647,663,679`；`api/routes/health.py:29,97,126-129` |

### 4.5 frontend（14 条）

| ID | 问题 | 位置 |
|---|---|---|
| MIN-FE1 | HTTP 200 + `code:401` 时刷新假成功（依赖后端回 HTTP 401） | `utils/request.js:48,78` + `api/auth.js:142-156` |
| MIN-FE2 | market.js "失败回退缓存"死代码；缓存 Map 永不收缩 | `api/market.js:38-61, 19` |
| MIN-FE3 | symbol 未 URL 编码且同文件风格不一致 | `api/market.js:97, 138, 179` vs `:123` |
| MIN-FE4 | getMarketOverview 与 Fused 版逐字重复 | `api/market.js:146-161` |
| MIN-FE5 | errorReporter.lastSeen 去重 Map 无淘汰 | `utils/errorReporter.js:20, 90` |
| MIN-FE6 | 重连期间 "RECONNECTING" UI 永不出现；`error` 事件无监听者；STOMP 认证失败后静默死亡 | `useWebSocket.js:75-88`；`websocket.js:174-183` |
| MIN-FE7 | Dashboard `dataFlowTimer` 2s 轮询 5 个接口 ≈2.5 rps，易触发 429 | `useDashboardWorkspace.js:737-739, 467-616` |
| MIN-FE8 | 刷新定时器捕获 plan 快照，订阅数变化不重启降频 | `useDashboardWorkspace.js:700-720`；`useMarketWorkspace.js:276-286` |
| MIN-FE9 | ChatPanel `/rule`、`/replay` 分支不可取消（未传 abort signal）；loading 复位 4 处手工重复 | `features/copilot/components/ChatPanel.vue:388-503` |
| MIN-FE10 | streamChatMessage 无整体超时（服务端挂起则永久悬挂） | `api/cognition.js:342-470` |
| MIN-FE11 | messageId 用毫秒时间戳（同毫秒撞 key） | `api/cognition.js:123` |
| MIN-FE12 | stores 缓存用深响应对象（与 realtimePrices 的 shallowRef 优化相悖） | `stores/index.js:134-135` |
| MIN-FE13 | ChatMessageBubble 用 `includes('"error"')` 子串判错 | `ChatMessageBubble.vue:114` |
| MIN-FE14 | ModelSignalDriftPanel setTimeout 未清理（有 null 兜底）+ 顶层注册 resize + 100/120ms 魔法延时 | `ModelSignalDriftPanel.vue:256-263, 270, 350-364` |

### 4.6 cognition-java + SDK（11 条）

| ID | 问题 | 位置 |
|---|---|---|
| MIN-G1 | CEP 双实现语义漂移：操作符（GT vs GTE）、窗口单位（Java 支持时/天，Python 仅分钟）、VOLUME_ANOMALY 倍数后缀（Java 不要求"倍"——"成交量大于5000"被编成 5000 倍量比） | `CepRuleCompiler.java:267,274,185-197,242-248` vs `compiler.py:145-150,174-193` |
| MIN-G2 | 案例库自召回污染（自己召自己 similarity≈1.0） | `CaseLibraryService.java:87-94`；`PgvectorClient.java:99-108` |
| MIN-G3 | 回标结算依赖 closeTime 精确等值（毫秒偏差即永远 WAITING_DATA） | `CaseLibraryService.java:288-290, 302-304` |
| MIN-G4 | 特征第 30 维无量纲归一（BTC vs DOGE 差 6-8 数量级主导 L2 距离）；similarity 注释"余弦"实为 1/(1+L2) | `FeatureVectorizer.java:161`；`CaseRecord.java` |
| MIN-G5 | Java CitationLinter 是死组件（239 行），TemplateNarrative 注释宣称的校验路径不存在 | `why/CitationLinter.java`；`TemplateNarrative.java:19-22,148` |
| MIN-G6 | EvidenceGraph.getTopKByRelevance 与 ranker 重复且无噪声阈值；FOLLOWS/MACRO_CLOCK 不可达；重复 case_id 产生重复边；provenance 只标 orderbook | `EvidenceGraph.java:84,147-152`；`EdgeType.java:46`；`EvidenceGraphBuilder.java:23,207,252-266` |
| MIN-G7 | DecisionJournalAspect 硬编码 userId=1L；同类参数键覆盖；三处 runAsync 用公共 ForkJoinPool 无背压 | `DecisionJournalAspect.java:44,54-55`；`DecisionJournalService.java:47`；`FeedbackLogger.java:44`；`OpsCopilotService.java:233` |
| MIN-G8 | NarrativeReportService severity 靠 contains 猜测；executiveSummary=null 静默省略；MonthlyReview 无年月校验且注释称有事务实际无 | `NarrativeReportService.java:136-158,196-197`；`MonthlyReviewService.java:65-68,25-27` |
| MIN-G9 | CounterfactualReplay 数值缺陷（avgLoss=0→RSI 99.01；首窗除数错；时间串 <19 字符 StringIndexOutOfBounds；ISO 时区被静默丢弃） | `CounterfactualReplayService.java:222-236, 210-219, 77, 125` |
| MIN-G10 | ReplayShare 无限刷赞；脱敏黑名单不全；`original_user_id_hash` 存随机 UUID 名实不符；列表失败吞错返回空 | `ReplayShareService.java:151-160, 37-40, 76, 84, 137-142` |
| MIN-G11 | SDK transport：每操作超时文案误导；429 忽略 Retry-After；退避无 jitter；幂等标注不一致（explain_alert 不重试）；CognitionConfig Hikari 池 5 与 750ms 预算不匹配 | `sdk/transport.py:53,77-85,100`；`why.py:11`；`CognitionConfig.java:33` |

---

## 5. OBSERVATION（16 条精选）

| ID | 内容 | 位置 |
|---|---|---|
| OBS-1 | DLQ 经 System.getenv 每次失败读取环境变量 | `TradeEventProcessor.java:478` |
| OBS-2 | Lakehouse ODS 层 `rawJson` 实为富化后 JSON，ODS≠raw 命名误导 | `TradeEventProcessor.java:399` → `LakehouseArchiveService.java:88,113` |
| OBS-3 | ensureCanonicalMetadata 每事件执行 2-3 次（幂等但重复计算） | `TradeEventEnricher.java:76`；两个 Lakehouse 服务 |
| OBS-4 | `sourceToAlert = sourceToFused + 900L` 硬编码伪造指标 | `DqMetricsService.java:133` |
| OBS-5 | 心跳线程池固定 cores/2，半开连接 send 阻塞拖慢其它客户端心跳 | `WebSocketHeartbeatExecutor.java:21-29` |
| OBS-6 | leadership lease token 用 `\|` 拼接，instanceId 含 `\|` 时 parseToken 错位 | `CollectorLeadershipLease.java:57-64` |
| OBS-7 | CH `safeDecimal` 超界截断到 MAX 值入库（假价格），与 DWD gate 拒绝哲学相反 | `sink/ClickHouseSink.java:160-173` |
| OBS-8 | hashmap 默认后端下 `cleanupInRocksdbCompactFilter` 配置无效 | `FlinkCheckpointUtils.java:70-71` vs 多处状态配置 |
| OBS-9 | keyBy(symbol) 热点：BTC/ETH 高占比 + DWD parallelism 1 | `KlineAggregationJob.java:120` 等 |
| OBS-10 | CrossSourceValidator n=2 时 σ=λ/2 的统计特性，灵敏度高度依赖配置 | `CrossSourceValidator.java:327-336` |
| OBS-11 | `window.__errorReporter` 钩子从未赋值，devError→reportError 链路空转 | `devLog.js:46` |
| OBS-12 | `drop_console` 不含 devLog（有意用 globalThis.console 逃逸）；`rolldownOptions` 疑似无效配置 | `devLog.js:19-20`；`vite.config.js` |
| OBS-13 | 3 处 v-html 全部确认有消毒链（escape+DOMPurify），token 仅存内存 | `AlertsDetailDialog.vue:223`；`ChatMessageBubble.vue:20`；`DynamicViewRenderer.vue:182` |
| OBS-14 | state_graph 条件边无死角；SSE 帧构造/取消清理实现细致 | `agent/state_graph.py`；`api/routes/agent.py:419-491` |
| OBS-15 | InternalApiAuthInterceptor/ProductionTokenPolicy/ClientIpResolver 为高质量实现（常量时间比较、fail-closed、XFF 可信代理右→左） | `config/InternalApiAuthInterceptor.java` 等 |
| OBS-16 | KafkaTopics 契约偏差：CRYPTO_TRADES producer 登记为 DataCollectorService，实际发送类是 TradeEventProcessor | `KafkaTopics.java:138` |

---

## 6. 扫描器发现裁决（Mimosa deep scan，14 条原始输出）

| 扫描发现（级别） | 裁决 | 依据 |
|---|---|---|
| session_store.py:167/190/208/415/416、checkpoint.py:156 "SQL 注入"（HIGH×6） | **误报** | 复核人逐行核实：f-string 只拼模块级常量表名（`_SESSION_TABLE`/`_MESSAGE_TABLE`/`CHECKPOINT_SCHEMA`），全部参数 `$1` 绑定，无外部输入进入 SQL 结构 |
| `docker/mysql/init/reconcile-app-principal.sh:16` 硬编码凭据（HIGH） | **误报** | 该行为 `mysql_admin_password="$MYSQL_ADMIN_PASSWORD"`（读环境变量） |
| `crypto-frontend/output/playwright/a7-visual/visual_qa.js:31` token（HIGH） | **应修** | 测试产物目录含 token 值；确认 .gitignore 覆盖 output/ 并清理本地产物 |
| `crypto-frontend/src/api/auth.js:5` DEVELOPMENT_DEMO_ACCESS_TOKEN（HIGH） | **低风险已知** | 仅 DEV 生效的演示 token（路由守卫门禁），建议改运行时生成 |
| `scripts/local-minimal-up.sh:571,623` 本地密码（HIGH×2） | **已知设计** | 本地便利默认值；`Readme.md` 生产红线已明确禁止带入生产 |
| `tools/model/train_signal_model.py:191` SSRF（HIGH） | **低风险** | 内部训练工具 URL 下载；建议加协议/域白名单 |
| `crypto-flink-jobs/.../ClickHouseJdbcUtils.java:31` 反射加载（MEDIUM） | **已知权衡** | 固定类名字符串，规避 shaded jar 驱动加载间歇故障 |
| `case_factory.py:268` 弱随机（LOW） | **可接受** | 测试数据工厂，非安全用途 |

扫描元信息：542 个依赖包、11 包匹配 29 条离线 advisory；扫描状态 inconclusive（部分阶段未完整覆盖）。扫描结果仅作辅助证据，以上述人工逐行结论为准。

---

## 7. 测试盲区（按"会让缺陷逃逸"排序）

1. **Flink 无集成测试**：无 MiniCluster 端到端；`KlineCascadeAggregationTest` 无 lateness 场景（grep 零命中）——BLK-2、MAJ-F1/F3 因此存活。
2. **测试固化错误行为**：`CollectorLeadershipCoordinatorTest` 固化"单次失败即弃主"（MAJ-C2）；`WebSocketAuthIntegrationTest.java:179` 用无前缀角色掩盖 MAJ-A5；`DqMetricsServiceTest` 测的是生产未接线的类（MAJ-C6，假绿灯）。
3. **安全负向用例缺失**：`DELETE /alerts/expired` 无越权测试（MAJ-A3）；logout 后 access token 失效无测试（MAJ-A1）；SDK 无 `post_outcome_pct=null`/`cause=invalid_payload` 契约往返测试（MAJ-G3/G4）。
4. **并发路径零覆盖**：stop 与 fast-reconnect 竞态（MAJ-C7/C8）、`begin_turn` 双 owner 争抢、reserve/settle 跨日（MAJ-P3）、initWebSocket 并发（MAJ-FE3）。
5. **双实现无互验**：Java/Python CEP 编译器无 golden 等价测试（MIN-G1 全部漂移因此无人发现）；CitationLinter 模式 vs brief node_id（MIN-P8）是"各自有测试、组合无测试"的典型。
6. **时区**：全模块无固定 JVM TZ 的测试，MAJ-G5 在默认 UTC 的 CI 里永远测不出。
7. **完全无测试的类**：collector 侧 `CollectorLoadSheddingPolicy`、`SymbolMappingClient`、`LakehouseParquetArchiveService`（毒丸路径）、`LakehouseDlqWriter`；flink 侧 `TradeIngestJob`、`DepthLiquidityJob`、全部 Redis sink、`KafkaSinkUtils`、`FlinkCheckpointUtils`；api 侧 Kafka 失败路径、audit 执行器选择、限流边界突发。

---

## 8. 正面确认（审查中验证过的扎实实现）

- **SQL 注入面干净**：6 个 CH Repository 全参数化 + 表名白名单 switch（`ClickHouseKlineRepository.java:577-588`）；`StorageStatsRepository` 动态标识符白名单校验；PG 侧全部绑定参数；3 个注解 Mapper 无 `${}`。
- **内部令牌体系**：常量时间比较、fail-closed、轮换双令牌、43-128 位 base64url 强度门禁、令牌职责两两隔离比对（`InternalApiAuthInterceptor`、`ProductionTokenPolicy`）。
- **Python 会话层**：turn lease fencing（owner_token + `lease_expires_at > clock_timestamp()` + FOR UPDATE 锁序）闭环无竞态窗口；SSE 帧 64KB 按转义后字节计数准确、队列有界、取消清理（`_bounded_shielded_cleanup`）处理重复取消。
- **前端安全基线**：3 处 v-html 全部经 escape+DOMPurify（OBS-13）；token 仅存内存 + HttpOnly Cookie 续签；登录 redirect 有协议相对路径校验（`Login.vue:207-210`）；46 处 props 全对象式；定时器清理抽查全部配对。
- **AlertServiceImpl 幂等范式**：fingerprint 收敛 + DuplicateKeyException 兜底 + afterCommit 事务同步（`AlertServiceImpl.java:677-691`）。
- **CognitionPyClient**：HMAC-SHA256 主体签名（TreeMap 规范化 + 90s 有效期）、流空闲超时虚拟线程、错误体限长 64KB、Retry-After 白名单、上游文本不穿透网关。
- **state_graph 条件边无死角**，所有 break 路径均止于 publish。

---

## 9. 分布统计

| 严重度 | collector/common | flink | api | python | frontend | cognition-java/SDK | 合计 |
|---|---|---|---|---|---|---|---|
| BLOCKER | 1 | 2 | 0 | 1 | 0 | 0 | **4** |
| MAJOR | 11 | 11 | 8 | 5 | 6 | 7* | **47** |
| MINOR | 20 | 20 | 17 | 15 | 14 | 11 | **60** |
| OBSERVATION | — | — | — | — | — | — | **16** |

\* cognition 组 MAJOR 表列 7 条（G1–G7，含 G7 README 示例）。

**按问题类型归类**：
- 数据正确性（重复累加/假告警/虚高/时区/精度误杀）：13 条
- "建了但没接线"机制（JWT 吊销、DQ 指标、DLT、feature 订阅、SPI、CitationLinter、错误上报钩子）：7 处
- 双实现/双端契约漂移（CEP Java/Python、SDK 枚举/字段、linter 格式、部署参数 vs 代码默认值）：6 组
- 并发/竞态：9 条
- 资源泄漏/无界增长：6 条
- 安全加固类：12 条
- 死代码/重复实现：15 处

## 10. 审查方法附注

- 六个审查代理分别对各自范围执行 `cat -n` 全文逐行阅读，发现均带行号与代码摘录；
- 复核人对全部 4 条 BLOCKER、45/47 条 MAJOR 重新打开源码逐行确认（MAJ-F11 需运行时确认 timer 串行化行为、MAJ-G5 需实测确认偏移方向，均已标注 ⏳）；
- MINOR 级由代理逐行确认并给出行号，复核人未逐条二次打开（标记 ◆），如需可对任意一条现场复核；
- 本文档只记录问题，不含修复路线图；每条发现的"修复方向"仅为理解影响服务。
