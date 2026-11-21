# CryptoGuard 架构与数据全流程

> **本文定位**：项目的常青架构说明——讲"系统是什么、数据怎么流"。
> 当前任务和验收口径见 `../plans/roadmap.md`；历史审查证据见 `../reviews/`。
> 最近源码级核实：2026-08-29。凡与历史文档冲突处，以当前源码与可执行契约为准。
> 2026-09-17 局部更新：模型证据 reader、核心报价合同、Agent 证据来源/结构边界；不代表本文其他分支已在当日重新全量审计。

---

## 1. 项目定位

CryptoGuard 是一个端到端的加密资产实时智能分析平台：从多交易所实时接入，经流式计算与数据质量治理，到告警、信号、回测、模拟盘，再到带可追溯证据的 AI 解释。

**它不是行情看板，也不是自动交易系统。**

### 三条产品红线（代码级固化，非文档口号）

| 红线 | 固化方式 |
|---|---|
| **Agent 只建议、不执行** | `ToolRegistry` 当前默认注册工具均为只读事实、计算或回答终态工具；无下单、改风控参数、改配置、发消息等业务副作用。工具数量必须从当前 registry 重建，不在架构文档固化 |
| **无证据不下金融判断** | `AgentOrchestrator` 要求项目工具与问题数据面匹配，并通过 `agent/evidence.py` 的来源、记录结构、数量和嵌套标的校验；回答、SSE、图表与简报引用复用此门槛，否则返回证据不足 |
| **来源必须可追溯** | `DataProvenance{OBSERVED/DERIVED/SYNTHETIC/UNKNOWN}` 全链路透传至前端展示；缺失来源保持 UNKNOWN，合成证据明确标注 |

这些是当前护栏与产品约束，不是完整正确性证明：成功工具观测不等于合格事实，合法引用也不等于支持结论。
Java 声明来源，Python 客户端/工具保留原信封；编排器只记录读取时间，缺失来源保持 UNKNOWN。
证据图当前只把取证节点以 RELATED_TO 关联到调查事件；案例有实际有限 [0,1] 分数时才生成 SIMILAR_TO。
RELATED_TO 的 weight=null，不能解读为概率、同时发生、因果或真实输入血缘。Why 请求仅传 rankedNodes，不传这些边。
质量/时点资格和逐主张支持仍有已确认缺口，见 [AI 实施方案](../development/ai-upgrade-implementation-plan.md)。

### 价值分层

1. **实时数据工程** — 三所采集、Kafka 解耦、Flink ODS/DWD/DWS/ADS 分层
2. **可信度治理** — DQ 四级质量门、跨源证伪、滚动信任分、隔离台、自愈闭环
3. **分析产品化** — 行情/套利/告警/策略/回测/模拟盘/血缘/存储治理/监控
4. **可追溯智能** — Why 引擎、受限调查工作流、证据图谱、案例库 RAG、决策质量 KPI

---

## 2. 技术栈与模块

| 项 | 值 |
|---|---|
| 规模 | Maven 5 模块 + Python sidecar/SDK + Vue 工作台；精确文件数进入带日期审查，不在架构文档固化 |
| 构建 | Maven 5 模块；**JDK 21 强制**（enforcer 锁 `[21,24)`，Lombok 在 24+ 崩溃） |
| 后端 | Spring Boot 3.5.11、Flink 2.0.0、Kafka 3.9.0、MyBatis-Plus + Druid；学习型模型由 Python Sidecar 推断，Java 负责模型选择、结果校验与业务裁决 |
| AI 侧 | FastAPI + openai SDK + asyncpg + Redis + tenacity |
| 前端 | Vue 3.4 + Vite 8 + Pinia 2 + Element Plus 2.5 + ECharts 5 + STOMP/SockJS（纯 JS） |

| 模块 | 职责 |
|---|---|
| `crypto-common` | 共享 DTO、`KafkaTopics` 契约（topic 生命周期单一事实源）、`RedisKeys`、`SourceConstants` |
| `crypto-collector` | 三所 WebSocket 采集、源健康、融合定价、Kafka 生产 |
| `crypto-flink-jobs` | 实时 ETL / DQ 门禁 / K 线 / 特征 / 信任分 / 交叉证伪 |
| `crypto-api-service` | REST/WebSocket 门面、业务服务、模型选择/结果校验/业务裁决、认知网关 |
| `crypto-cognition` | Java 确定性认知能力、出站端口与迁移期降级实现 |
| `crypto-cognition-py` | Agent/LLM/Why/CEP/诊断/报告 AI 主路径（:8090）；K8s 独立 Deployment/ClusterIP Service |
| `crypto-cognition-sdk` | Java 公共认知 API 的类型化异步客户端 |
| `crypto-frontend` | 受保护工作台与登录、注册、404 等公开入口 |

---

## 3. 系统拓扑

```text
OKX / Binance / Bybit (WebSocket)
 │
 ▼ crypto-collector ── HA leader 租约 + fencing ──┐
 │ · TradeEventEnricher（DQ 打分） │
 │ · FusionPriceEngine（加权中位数融合，每 1s） ├─► Redis 热状态
 │ └─► ClickHouse dws_fused_ticker_1s
 ▼ Kafka（原始与派生 topic）
 │
 ▼ crypto-flink-jobs（核心流处理作业）
 │
 ├─► ClickHouse（ODS / DWD / DWS / ADS / COG）
 ├─► Redis（信任分、K 线、价格）
 └─► Kafka（下游 topic）
 │
 ▼ crypto-api-service ── 模型选择 / 结果校验 / 业务裁决 / 调度 / 风控 / 回测撮合
 │ ├── MySQL（Flyway 管理的业务状态与审计）
 │ ├── PostgreSQL pgvector（Java 拥有的案例库）
 │ ├── STOMP WebSocket 推送
 │ └── /api/internal/** ◄──┐
 │ │ X-Internal-Token（双向独立密钥，fail-closed）
 │ crypto-cognition-py ─────────┘
 │ └─ Python 原生线性模型推断、Agent/LLM 与认知编排
 │ └── PostgreSQL（Sidecar 拥有的对话会话）
 ▼
crypto-frontend (Vue3) / nginx
```

---

## 4. 数据处理全流程

### 4.1 采集层

**只采集两类数据**：trade（逐笔成交）与 depth（盘口，默认关闭）。

| 交易所 | 客户端 | 频道 |
|---|---|---|
| OKX | `OkxWebSocketClient` | `trades` |
| Binance | `BinanceWebSocketClient` | `<sym>@trade`（combined stream） |
| Bybit | `BybitWebSocketClient` | `publicTrade.<SYM>` |
| Binance（旁路） | `BinanceDepthWebSocketClient` | `@depth20@100ms`，`COLLECTOR_DEPTH_ENABLED=false` |

> **K 线不是采集来的，是 Flink 由 trade 聚合的。** collector 中不存在任何交易所 REST 客户端，也没有
> kline / ticker / funding rate 的直采链路。资金费率是 api-service 独立的低频公共 REST 事实源，不能与
> collector 的高频 WebSocket 数据面混为一层。

**资金费率旁路（默认关闭）**：`FundingRateScheduler` 通过 `ScheduledJobCoordinator` 获取调度所有权，
调用 Binance USDⓈ-M `premiumIndex`，严格校验观测时间与标的身份后按 UTC 小时写入
`dws_funding_rate_1h`。同一 `FUNDING_HISTORY_ENABLED` 同时控制采集与 ReleaseGate；不存在第二套 Docker、
Python 或部署级启停权威。

**主备协调**：`CollectorLeadershipCoordinator` 基于 Redis `SETNX` 租约（TTL 30s / 续约 10s），主要状态为 `STARTING / LEADER / STANDBY / STANDALONE / DEGRADED / SHUTDOWN`。当前 **fencing** 是写入前的本地所有权、保守有效期与运行代次检查；Kafka 消息带 `x-leadership-run-id` 头。它不是存储端拒绝旧代次的原子事务，检查后到实际副作用的失权窗口仍需处理，不能据此宣称完整高可用。

本地有效期使用 `System.nanoTime()` 单调时钟，从 Redis 请求发出时计算，不从响应抵达时延长。
即使续租线程阻塞，所有权查询和写入 gate 也在截止时失效；迟于旧截止时间的成功续租不能恢复旧授权，
只能经过失权、清理及重新抢锁。Redis 仍是授予/延长租约的唯一权威，本地时钟只提前拒绝不确定资格。
续租间隔最多为 TTL 的三分之一；状态接口在本地过期时呈现 STANDBY/lease-expired，不沿用旧状态镜像。

租约线程不执行慢连接：`DataCollectorService` 将获锁、失权、心跳自愈合并为独立串行生命周期任务。
所有权变化提升本地代次并立即关闭运行门闩；旧代次初始化即使迟到返回，也不能重新获得写入资格。
新代次启动前先清理旧连接；重复心跳不堆积初始化任务。续租失败先隔离写入，再查询远端持有者。

成交写入资格与连接全部就绪分离：当前所有权下已经连通的数据源无需等待其他源握手。
连接回调冻结创建时的代次；入队包装 `PendingTrade(event, generation, runId)` 保留该代次至出队。
处理器在富化前及去重记账前再次检查，过期代次拒绝后不留下去重命中；Kafka 头使用入队快照的 runId。
运行态状态字段仍在初始化完成后变为 true；被拒事件的自动补采不在此内存队列机制中实现。

**降级链**：`BinanceEndpointManager` 主备端点 + 端点惩罚 5min + symbol 惩罚 15min + 连续 3 次陈旧后抑制 30min；`CollectorLoadSheddingPolicy` 压力持续 30s 后只保 BTC/ETH，恢复需 120s；Redis 故障静默吞异常不阻断 Kafka 主链路。

负载档位切换采用“重建订阅 → 提交源覆盖基线与本地状态”的两阶段语义，任一步失败都会尝试恢复上一
档位。`CollectorLoadProfileMetrics` 同时保存最近结果并输出 Micrometer 计数器；`/collector/status` 的
`loadProfileApply` 明确给出 outcome、失败阶段、观测时间和 `runtimeConsistent`。成功应用或成功回滚才
能把运行态标记为一致；回滚失败不会随时间自动恢复为健康，ReleaseGate 以
`collector.ingress` 阻断发布，直至后续成功切换或人工恢复。这一硬故障不用时间窗口降噪，避免掩盖实际
订阅与内存状态可能分叉的问题。

### 4.2 融合定价（在 collector 内，非 Flink）

`FusionPriceEngine` 每秒计算一次加权中位数：

```text
effectiveWeight = staticBaseWeight × currentDq × rollingDq × deviationTrust
 静态权重：binance 1.05 / okx 1.00 / bybit 0.95
 rollingDq：TrustScoreRollingJob 的 1 分钟滑动均值
 deviationTrust：CrossSourceValidator 偏离 σ 的短期惩罚；无/旧/非法信号为 1.0
 rollingDq × deviationTrust ≤ 0.2 → 权重强制归零（闪崩阻断）
 Redis 未命中 → 对应动态因子回退 1.0
confidence = avgDq × coverage
```

输出 → Redis `market:price:fused:{symbol}` + ClickHouse `dws_fused_ticker_1s` + pub/sub `crypto:price`。
collector/API 共享的 source/fusion、DQ 汇总、source-health 与 last-seen key 全部由
`crypto-common.RedisKeys` 构建。market/fusion/DQ 值族使用显式字符串契约：对象是无 Jackson 类型元数据的 JSON，
价格、分数、计数和时间戳是普通数字字符串；collector 与 API 使用 `StringRedisTemplate`，Flink/Jedis 生产者
可直接互操作。Kafka/Flink/ClickHouse/throughput 监控同样使用公共 key 与字符串值；API 对 Flink 速率、
新鲜度和吞吐历史按 subtask 分桶聚合，不依赖不存在的全局派生键。价格短缓存、OKX 回退、策略冷却和
模型门控审计也使用显式 JSON/字符串；生产 Java 不再提供带类型元数据的 Redis 对象模板。

### 4.3 Kafka 主题

| Topic | 分区 / 保留 | 生产者 | 消费者 |
|---|---|---|---|
| `crypto-trades` | 12p / 1d | Collector | TradeIngestJob、DwdEtlJob |
| `crypto-trades-dwd` | 12p / 1d | DwdEtlJob | Kline / CrossSource / TrustScore / Arbitrage |
| `crypto-trades-late` | 12p / 14d | KlineAggregationJob、CrossSourceValidator | 无常驻消费者（补偿回放入口） |
| `crypto-trades-dq-quarantine` | 6p / 3d | DwdEtlJob | DqDiagnosticJob、API |
| `crypto-trades-suspect` | 6p / 3d | CrossSourceValidator | 无 Kafka 消费者（下游读 ClickHouse） |
| `crypto-kline` | 6p / 3d | KlineAggregationJob | FeatureSnapshotJob、CepRuleRuntimeJob（可选） |
| `crypto-kline-late` | 6p / 14d | KlineAggregationJob、CepRuleRuntimeJob | 无常驻消费者（补偿回放入口） |
| `crypto-alerts` | 3p / 7d | KlineAggregationJob、DepthLiquidityJob（可选）、FundingRateAlertPublisher、CepRuleRuntimeJob（可选） | API |
| `crypto-arbitrage` | 3p / 7d | ArbitrageJob（默认不提交） | API |
| `crypto-onchain-transfers` | 6p / 14d | 外部 | 外部 ETL |
| `crypto-depth` | 6p / 1d | DepthCollector（默认关） | DepthLiquidityJob（同一开关控制） |

### 4.4 Flink 流处理

由 `docker/flink/submit-jobs.sh` 幂等提交，`FLINK_EXPECTED_CORE_JOBS=7`，checkpoint 间隔 120s。

本地 Compose 默认一个 TaskManager、8 slots；Kline 并行度为 2，其余六个核心作业为 1，
七项并行度均由根级环境变量透传至提交器。不同作业不能共享 slot，不能将 REST 的
`jobs-running` 等同于全部任务部署成功。提高并行度或启用可选作业前须同步扩容
（例如启用 `scale` profile 的第二个 worker），并复核内存预算；该默认值不代表生产吞吐保证。

| # | 作业 | 消费 → 产出 |
|---|---|---|
| 1 | **KlineAggregationJob**（复合作业） | `crypto-trades-dwd` → `crypto-kline` + `crypto-alerts`；ClickHouse `dws_kline_1m/5m/15m/1h`；Redis 热状态。内含 1m 聚合、级联多周期、技术分析和 `EnhancedAlertEngine`；不再承担套利 |
| 2 | FeatureSnapshotJob | `crypto-kline` → `ads_feature_snapshot_1m` |
| 3 | TradeIngestJob | `crypto-trades` → `ods_trade_raw` |
| 4 | **DwdEtlJob**（质量门） | `crypto-trades` → `dwd_trade_norm` + `crypto-trades-dwd`；侧输出隔离事件 |
| 5 | DqDiagnosticJob | 隔离事件 5s 窗聚合 → 异步 LLM 归因 → `ads_dq_diagnosis` |
| 6 | TrustScoreRollingJob | `crypto-trades-dwd` → Redis `cognition:trust:{source}:{symbol}` |
| 7 | CrossSourceValidator | 5s 窗多源中位价证伪 → `crypto-trades-suspect` + `ads_dq_suspect_events` |
| 可选 | DepthLiquidityJob | `FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB`；`crypto-depth` → `dws_depth_liquidity_1m` + `crypto-alerts`，默认 **false** |
| 可选 | CrossExchangeArbitrageJob | `FLINK_INCLUDE_ARBITRAGE_JOB`，默认 **false** |
| 可选 | CepRuleRuntimeJob | `FLINK_INCLUDE_CEP_JOB`；`crypto-kline` → `crypto-alerts` + `crypto-kline-late`，默认 **false** |

常驻提交核心流处理作业；价格突破、波动率与量能告警统一由 `KlineAggregationJob` 内置
`EnhancedAlertEngine` 负责。原 `PriceAnomalyDetectionJob` / `VolumeAnalysisJob` / `PriceCepAlertJob`
已删除，避免保留不部署的重复实现。旧 `DwdToKlineAggJob` 会把查询结果整体装入 JVM
并在算子中直接写库，现已删除；有界 JDBC Source 的 `HistoryBackfillJob` 是唯一手动回填入口。

### 4.5 数据质量四级链路

```text
第一层 采集端打分 TradeEventEnricher
 price/qty ≤ 0 → dqScore = 0
 延迟 >2000 / >1000 / >500ms → -0.30 / -0.20 / -0.10（采集档位；DWD 缺失分数补算使用更保守的 -0.60 / -0.35 / -0.15，均由 DqScorePolicy 集中维护）
 + tradeId LRU 去重

第二层 结构有效性 TradeEvent.isValid()

第三层 DWD 质量门 DwdEtlJob 阈值 dqScore < 0.5 → 隔离
 reasonCode: INVALID_SYMBOL / PRICE / QUANTITY / EVENT_TIME / TRADE_TIME / LOW_DQ_SCORE
 TradeDeduplicator: key = symbol|tradeId，ValueState TTL 默认 48h（可配置，最长 30 天）
 Flink metrics: dwd_quality_gate.{input, passed, quarantined, late_event, reason.*}

L4 跨源证伪 CrossSourceValidator（生产至少 3 个源）
 每源中位价对比“其余来源”的中位共识
 deviationScale = max(peerStddev, |peerConsensus| × 0.5%)
 deviationSigma = deviation / deviationScale ≥ 3.0
```

**隔离事件流转与自愈闭环**：

```text
侧输出 dq-quarantine
 ├─► ads_dq_event_quarantine（含 rawEventJson 全量证据）
 ├─► Kafka → DqDiagnosticJob → 异步调 /api/cognition/diagnose（15s 熔断）
 │ └─ 失败降级本地规则：clock_skew(0.90/throttle) / latency_spike(0.85/warn) / seq_gap(0.80/quarantine)
 └─► API DqIncidentMonitorService（窗口 15min，warning 5 条 / alert 20 条）
 └─► Redis control:collector:dq:remediation:current（TTL 5min）
 └─► Collector 读取 → SUPPRESS_SYMBOLS / REDUCE_LOAD / PAUSE_EXCHANGE → 重建订阅
```

**信任分**：`TrustScoreRollingJob` 用 1 分钟滑窗（10s 步长）算 dqScore 均值，写 Redis（TTL 2h）；
异步写入使用 4 个 worker，Flink in-flight 和执行器等待队列共同引用上限 100。
完成回调释放 Flink 名额时仍可能占用 worker，因此队列容量不能扣除线程数；
Redis 故障仍按旁路降级，不代表当前评分已成功更新。
collector 单次 MGET 读取评分与窗口时间，依据 `TRUST_ROLLING_MAX_AGE_MS`（默认 300000ms，
必须为正数）判定新鲜度；缺失、非法、未来、过期和读取异常均不提供当前有效评分。
`sourceRollingTrust` 保留状态、原窗口时间、评估时刻与实际默认因子，API 原样透传并按来源过滤；
`sourceTrust` 只是实际参与权重计算的综合因子，不能当作已验证可信概率。旧缓存缺元信息时不补造。
`CrossSourceValidator` 把达到阈值的偏离 σ 写成短期热信号。`FusionPriceEngine` 在消费点合成滚动 DQ 与
偏离惩罚，逐源 `sourceTrust/sourceWeights` 随融合事实公开。断连不重复计入信任分：缺失报价已经是零权重，
覆盖率会独立降低 confidence；collector 内存中的端点惩罚也不跨运行时伪装成 Flink 输入。
既有事件/表字段 `stddev` 为兼容名称，当前保存的是实际用于复算 σ 的 `deviationScale`。

**行情时间契约**：融合 Redis 状态与 `crypto:price` 推送中的 `timestamp` 是融合快照生成时间，
每次已有融合调度成功后发布完整快照（默认每标的一秒一次），不按价格去重；同价时也传递
来源时间、权重和信任资格变化。API 保留既有 100ms 节流，发布失败后下一轮融合可重试。
该推送是可恢复的实时快照，不承诺每条中间状态必达；断线后仍需 HTTP 补读。
`sourceEventTimes` 是参与来源名称到原始报价事件时间（Unix 毫秒）的映射；API
`GET /api/market/price?source=fused` 原样保留事件时间，并随 `sources` 参数过滤来源。
顶部行情年龄按返回的参与来源中最早的事件时间计算；任一参与来源缺失或损坏时间时显示未知，
事件时间明显超前时提示时钟异常。重复融合或重复获取不能重置源数据年龄；该值也不证明缺席来源在线。
WebSocket 的 `LIVE` 单独表示连接状态。历史缓存没有逐源事件时间时，不用融合快照时间冒充源时间。

**报价生成路径**：`MarketDataDTO.PriceData.quoteOrigin` 在共享读取与缓存复制中保留实际路径：
FUSED_SNAPSHOT、SOURCE_SNAPSHOT、HISTORICAL_KLINE、UNKNOWN。`/api/market/price` 的 source
仍表示请求路由，不能据此断言实际数据来自融合器；前端多源对比使用 quoteOrigin 区分历史兜底。
生成路径本身不是时效性资格。模拟盘融合 tick 兜底拒绝非融合来源及缺失/未来时间，不补造当前时间；
其完整最大年龄策略、行情列表与策略监控的来源传播仍在实施台账跟踪。

### 4.6 存储分层

**ClickHouse `crypto_data`**（`schema-00-layered.sql` 定义分层主事实表；诊断、报告、LLM 审计与兼容表由同目录的后续 schema 文件补充）

| 层 | 表 | 引擎 |
|---|---|---|
| ODS | `ods_trade_raw`(30d)、`ods_onchain_transfer_raw`(90d) | MergeTree |
| DWD | `dwd_trade_norm`(60d)、`dwd_onchain_transfer_norm`(180d) | ReplacingMergeTree |
| DWS | `dws_fused_ticker_1s`、`dws_depth_liquidity_1m`、`dws_funding_rate_1h`、`dws_kline_{1m,5m,15m,1h}`(90d→730d)、`dws_onchain_exchange_flow_1h` | ReplacingMergeTree |
| ADS | `ads_feature_snapshot_1m`、`ads_model_signal_1m` / `_active_1m`、`ads_model_drift_1h`、`ads_signal_outcome_eval_1m`、`ads_dq_{event_quarantine,metrics_1m,diagnosis,suspect_events}`、`ads_source_health_1m`、`ads_arbitrage_alerts`、`ads_onchain_exchange_flow_1h` | 混合 |
| COG | `cog_evidence_nodes/edges`、`cog_llm_call_log`、`cog_feedback_log`、`cog_kpi_event` | MergeTree |
| VIEW | `ads_decision_trace_event`、`ads_paper_trading_fixed_horizon_outcome_1m`、`ads_decision_quality_fact`、`ads_decision_quality_horizon_fact` | 决策质量读模型；horizon fact 保留同一 trace 的多窗口 outcome |

> `ads_dq_metrics_1m` 与 `ads_source_health_1m` 由 **API 侧定时任务**写入，不是 Flink。

**其余存储**：MySQL（用户 / RBAC / 策略 / 告警 / 回测 / 模拟盘 / 模型注册、训练租约与审计 / 生命周期 / API 审计 / 决策日志）；Redis（JWT 撤销黑名单、限流、分布式调度锁、行情缓存、信任分、深度快照、DQ 处置指令）；PostgreSQL pgvector（`cog_case_library` 30 维 + `cog_chat_session/message/turn`）。MySQL 的唯一 schema 事实源是 `docker/mysql/migrations/`：全新环境使用不可变的 `B20260810_99__baseline_schema.sql`，已存在环境必须在核实快照后显式 baseline，再按序执行适用的 `V*` 迁移；表数量不在架构文档中固化。

### 4.7 API 服务层

**契约**：对外一律 `/api/{resource}`，**不存在 `/api/v1`、`/api/v2`**，由 `NoVersionedApiPathsTest` 扫描主源码守卫。`DeprecatedApiRegistry` 当前清单为空，仅作为 RFC 8594 Sunset 的可复用下线基建保留。

**ML 闭环**（当前决策质量 KPI 骨架）：

```text
FeatureSnapshotScheduler → ads_feature_snapshot_1m
 → RuleBasedSignalScheduler（确定性规则基线 + candidate sidecar 灰度采样）
 → ModelPredictionClient（将已校验快照送至 Python sidecar，核对工件/特征身份）
 → ads_model_signal_1m
 → SignalOutcomeEvaluationScheduler（5min）→ ads_signal_outcome_eval_1m
 → /api/analysis/model/outcomes（带 sampleCount / outcomeCoverage / syntheticExposure / provenance）
 → 前端 ModelOutcomePanel
```

`/api/cognition/kpi` 的 `decisionQualityHorizonBreakdown` 从独立 horizon fact 读取，按
`decision_source + outcome_horizon_minutes` 输出统计分布。统计样本明确排除 SYNTHETIC outcome；净收益按可配置
往返成本扣减，并与相同决策时间锚点的买入持有净收益比较。命中率使用 Wilson 95% 区间，平均净收益暴露
95% 区间；只有当前/上一等长窗口均达到最小样本量才判断均值漂移。所有状态只读，不触发发布、晋升或交易。
总体 fact、来源 breakdown 与 horizon 分布共享 symbol、signal source、strategy type、timeframe、account、
horizon 和 lookback 范围；响应回显规范化后的实际过滤值，避免报告把不同策略或账户的样本混为一体。

配套：`ModelVersionRegistry`（注册 → 审批 → 晋升 → 回滚，全事务 + 审计）、
`RuleBasedSignalScheduler` 的统计漂移记录、`ModelGateMonitorService`（发布闸门）。仓库内置的 baseline/线性模型
均是 synthetic/bootstrap 产物。默认关闭的 ADMIN/OPS 受控训练可从固定 ClickHouse 数据集生成并验证候选产物，
只注册 `CANDIDATE`；read-only shadow 会以受治理 packaged baseline 与候选 artifact 做 feature/window 对齐比较并写入
不可变审计。**未实现且禁止**的是自动调度训练、自动审批和自动晋升；任何 `APPROVED → ACTIVE` 仍需人工操作，
不得把注册表生命周期或 synthetic/bootstrap 产物等同于可自动发布的训练闭环。

**安全**：JWT（access 内存 / refresh localStorage）+ Redis 撤销黑名单；三档限流（auth 20 / heavy 60 / general 600 每分钟）；`ClientIpResolver` 仅在 TCP 对端落在可信代理 CIDR 时采信 XFF；`InternalApiAuthInterceptor` 常量时间比较且 **fail-closed**；18 个全局异常处理器；WebSocket 的 CONNECT 帧强制 JWT + SUBSCRIBE 目的地 ACL。

当前生产 `@Scheduled` 入口按副作用语义使用 Redis 调度租约、执行窗口或 collector leader
fencing；其余 4 处只做实例本地缓存清理、指标采样或本地映射刷新，不产生跨实例唯一副作用。
外部通知重试、告警邮件摘要、认知案例回标及日报/周报发送均已纳入同一运行时协调策略。告警摘要以
`alert_notification_deliveries` 的 `notification_type/payload_json/idempotency_key/window_*` 扩展现有送达
审计，不另建第二套通知表；先持久化再外送，失败可按原载荷恢复。Kafka 消费带
`DeadLetterPublishingRecoverer` + 3 次退避。

> **两处降级方向相反，且都是刻意的**：`InternalApiAuthInterceptor` fail-closed（内部接口只服务 sidecar，拒绝代价小）；`JwtRevocationService` fail-open（在用户主链路上，fail-closed 会让 Redis 抖动造成全站登出）。fail-open 的安全窗口由 `jwt.revocation.check.failures` / `jwt.revocation.write.failures` 指标与对应告警覆盖。

### 4.8 认知层与 Java/Python 边界

| 类型 | 路由 | 实际行为 |
|---|---|---|
| Python-primary | `/api/cognition/chat*` | Java 门面经 `CognitionSidecarGateway` 转发；Sidecar 不可用返回 503，无 Java 兜底 |
| Python-primary + Java deterministic fallback | `why/{alertId}`、`cep/compile`、`diagnose`、`ops/diagnose`、`report/monthly` | 应用服务先调用 Sidecar，传输失败或结构化响应越界时进入本地确定性降级 |
| Java-only | `feedback`、`kpi`、`cep/dryrun`、`sandbox/*`、模型只读评分/注册表/闸门、扩缩容建议 | 不涉及 LLM；CEP dry-run 是受限的 1–2 步近似器，不是 Flink 等价执行 |

HTTP 层遵循 ADR-0003：`CognitionController` 不持有 `JdbcTemplate`/SQL，也不解析 DQ 的 LLM 输出。
KPI read model 按 feedback、agent experience、decision quality、paper trading 四个 query provider 拆分，
`CognitionKpiQueryService` 只组合投影；DQ 结构校验与确定性降级由 `DqDiagnosisService` 负责；
LLM 返回越出受控 cause/action/置信度范围时不得直接成为 API 事实。
月报中的 feedback 指标只来自不含 `user_id`/outcome 的 `cog_feedback_log`，因此仅可称为全局建议接受率；
无样本/查询失败分别标记 `NO_SAMPLE`/`UNAVAILABLE`，不得派生个人胜率或“认知得分”。

> 不存在集中式业务路由器：是否降级仍由各应用服务决定，但所有 Java → Python 网络调用只允许经过
> `CognitionSidecarGateway` 的唯一适配器。适配器统一持有基础地址、出站令牌、超时与
> `cognition.sidecar.http.requests{method,route,outcome}` 传输握手指标；SSE 的 body 终态另由
> `cognition.sidecar.stream.lifecycle{outcome}` 计时器区分完成、idle timeout、读/关闭失败、中断与下游断连。应用服务通过独立观测端口记录
> `cognition.sidecar.semantic.outcomes{capability,execution,reason}`，明确区分 Sidecar 成功、禁用、
> 调用失败、响应越界和确定性降级。两个指标均只接受受控低基数标签，不写用户、会话或异常消息。
> HTTP 响应不再把“具备降级能力”错标为“本次已降级”。

**Python Agent**：基于 LangGraph StateGraph 的单 Agent 受限调查工作流（非多智能体；`/agent/federate` 四智能体已于 2026-06-08 退役）。护栏 = 最多 4 步 + 30k token/会话 + 单工具 15s + 历史窗口 4 条。项目事实工具经 `/api/internal/**` 读取 Java 数据；`recall_similar_cases` 也通过 Java 案例库端口召回。`query_funding_rate` 只读取 Java/ClickHouse 小时历史；历史不可用或无样本时返回明确缺失状态，不在 Sidecar 直连公共交易所。

**Sidecar LLM 调用统一经 Python gateway**：预算 → primary → secondary → 模板四步降级；不保留跨请求的
LLM 内容缓存，并写入
`cog_llm_call_log`。Java 中已无 LLM 客户端、Prompt 或模型密钥配置；CEP dry-run、扩缩容建议等确定性计算不调用
LLM。成本按 `COGNITION_LLM_PRICE_*_PER_1M_USD` 折算；**未配置单价时 `cost_usd` 保持 0 且
`status=unpriced`**，不用估算值冒充真实成本。

### 4.9 前端

**模型证据的共享读取**：Why 图与 Agent 内部接口复用
[`ModelPredictionSourceImpl.predictionAt`](../../crypto-api-service/src/main/java/com/crypto/api/cognition/impl/ModelPredictionSourceImpl.java)，
读取 active 信号的 `model_name/signal/score`，追加明确来源、DERIVED 与 UTC 时间；当前历史表未保存评分语义，
故返回 UNKNOWN。内部接口旧别名只由规范字段派生；Python 透传，前端 EvidenceCard/WhyDrawer 共用解析器。
无样本、源失败与未知字段不能靠默认模型名、方向或 50% 置信度填充。
详细字段及 404/503 约定见 [API 合同](../../crypto-api-service/API.md#模型信号证据合同)。

页面采用懒加载路由；views 已薄壳化（除 Login），实现下沉到
`features/<domain>/`。WebSocket 客户端有连接引用计数（避免单个 Workspace 卸载导致全员断线）、
指数退避 3s→30s + jitter、feature 级懒订阅。Pinia 的 app/market store 持有运行态，Copilot launch store
只传递下一次路由跳转的富上下文且消费即清空；Sidecar 仍是会话与消息唯一所有者。`realtimePrices` 用
`shallowRef + Map + triggerRef` 做高频优化。

Dashboard BTC/ETH 核心报价用 nullable 数值、读取状态与来源事件时间；空/拒绝清空，普通失败保留旧值并标为未更新。
HTTP 请求耗时独立记录；请求版本与事件时间防止迟到快照覆盖新推送。此约定尚未推广到所有管线与 DQ 指标。

Dashboard 的读取显式传入 `errorFeedback=inline`，由页面已有降级区展示各来源失败和恢复；
自动轮询不再重复弹窗，默认调用仍使用 toast。此 Axios 本地选项不发送给后端，不改变失败拒绝、
状态码、401 刷新或会话隔离；内部 token 刷新不单独弹错。概览、DQ、来源健康、发布门禁分别记录结果，
概览失败不阻断其他读取；预警总量复用预警列表，避免数据流刷新再读一遍。
趋势成功空集清除旧曲线，失败保留历史并明确未更新，401/403 清除曲线；其余指标权限清理和未知值仍待推广。

全局外壳每 30 秒分别读取 overview 与 sources，来源健康独立写入 Pinia `serviceStatus.sources`，
不把源覆盖率降级归因给 Kafka。任一已监测项异常阻止全健康结论，未知项保持待确认；源响应必须有
180 秒内的非未来数值 updatedAt。此处仅聚合已监测链路，不代表所有模型、数据库和业务流程健康；
后端共享来源服务保留生产 updatedAt、单列 retrievedAt，不再补造缺失时间；不可用快照返回
available=false/status=UNKNOWN，DQ 不以该快照得出 PASS。连接资格还要求逐源心跳有效。
该读取链路已通过隔离真实 Redis 负例、API 部署和 Python→Java 实际调用；未通过在线 HTTP 注入故障。
前端接收时间不构成来源时点证据，其他 AI 证据的时点资格仍须逐项验收。

**智能研判前端边界**：`/copilot` 是跨行情、预警、套利、DQ、分析与运行态的一级只读工作台；业务页通过
`CopilotContext` 只传稳定标识，完整启动提示不进入 URL。Alerts 继续拥有单告警 `WhyDrawer`，但不再持有
Chat 生命周期；Why 的证据继续对话会导航到工作台。工作台占用 AppLayout 剩余视口，消息区内部滚动，
不继承源页面高度。该决策见 ADR-0004。

Agent 的混合运行态按子系统取得证据资格：有效失败状态（如 FAIL/DEGRADED）仍是可用事实，
但 available=false、错误或不合格来源子树不能借用其他探针的成功进入摘要或模型上下文。
观察归一化将被拒绝子树替换为 UNKNOWN/不可用标识。当前状态图每轮初始化 messages/steps，
检查点持久化不等于已实现中间节点续跑；历史对话文本仍不具备当前证据资格。

---

## 5. 工程治理

### 告警持久化与通知恢复边界

Kafka 和本地策略统一进入 `AlertServiceImpl`：输入事件身份去重与活跃业务指纹聚合分开。
`alert_ingestion_receipts`、`alert_records`、逐用户/渠道 `alert_notification_deliveries` 共同提交；
通知接收人、载荷和幂等键在该事务固定，后续不得按变化后的告警内容重新生成重试消息。

```mermaid
flowchart LR
  K[Kafka 告警] --> I[AlertServiceImpl]
  S[本地策略] --> I
  I --> T[MySQL 事务: 输入凭据 + 告警 + 通知任务]
  T --> P[PENDING]
  P --> D[Dispatcher 单行锁 / SKIP LOCKED]
  D --> W[私有或租户实时主题 / 个人通知]
  D --> E[外部渠道: 稳定幂等键]
  D --> F[FAILED: 原始载荷 + 退避]
  F --> R[定时或手动重试]
  R --> D
  D --> Q[静默期: 延期至 UTC 07:00]
  Q --> P
```

`DELIVERED` 是 broker/提供方接受，不是用户阅读确认；只有站内成功记录可 `READ`。
私有告警的失败/跳过审计也保留 userId，内部广播任务不进入个人通知列表。
分发进程在发送成功、事务提交前退出仍可能重发，第三方无幂等支持时不能保证恰好一次。
接收人按接受时快照确定，订阅变更影响新事件。可选 LLM 简报仍为提交后的异步增强，不阻断通知投递。
新 API 要求 MySQL 至少 `20260912.2` 且通过结构检查；迁移必须先于应用启动。

当前迁移头为 `20260917`，额外固定视图/过程的创建字符集，消除 clean/adopted 的会话默认值差异；
兼容最低版本不等于已经应用全部迁移。旧 root-definer 接管需要显式管理员交接，不能给日常迁移主体永久
SYSTEM_USER，也不允许向未知结构直接套累计 baseline。流程和失败恢复以 [MySQL 迁移规范](../../docker/mysql/README.md) 为准。
Flyway 13.2 的 validate 不检查已应用 B baseline 本体的变更；冻结 SHA-256 与不可变镜像校验承担这一边界。

| 机制 | 实现 |
|---|---|
| OpenAPI 契约门禁 | 6 个域基线文件入库；`*OpenApiContractTest` 生成 head；`tools/api/openapi_diff.py --fail-on-risky` 拦破坏性变更。基线变更必须与代码变更同提交 |
| 仓库级治理测试 | `tests/` 下 pytest 反向锁定：API.md 与基线一致、CI 自身必须跑 e2e、生产配置红线、架构叙事一致、跨产物基础设施契约 |
| 源码规范门禁 | `tools/quality/source_conventions.py` 校验命名、中文注释、Python `src` 布局、SDK 公私边界和 Java LLM 禁入 |
| CI | backend（Java reactor、数据库迁移与契约）/ frontend（静态检查、单测、build、完整 Playwright）/ cognition-py（pytest、SDK）/ script-gates（Windows 治理与部署脚本）；以 `.github/workflows/ci.yml` 为准 |
| 部署 | k8s kustomize（base + dev/stage/prod）、NetworkPolicy default-deny、ArgoCD 模板、12 个 PowerShell 运维演练脚本 |
| 可观测 | Prometheus 6 抓取目标 + 9 条告警规则；Grafana 2 个面板（管道可观测 + LLM 成本审计） |

**构建前提**：必须 JDK 21 —— `export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`。

---

## 6. 已知边界

### 市场与实时边界

当前为本地 Docker 开发项目，尚无生产环境。核心市场 K 线按 symbol 汇总不同交易所成交，
与 Collector 的加权中位数融合报价不同；成交量是已接入来源的汇总，不能作为单交易所可执行容量。
来源未知的历史回灌不自动获得“可信复合来源”标签。
Java 实时通道仅推送，业务命令走 REST；Redis 只订阅价格，告警先经过 Kafka 摄取与 MySQL 生命周期。

- 融合权重为静态权重 × 当前 DQ × 滚动 DQ × 跨源偏离信任；`FusionPriceEngine` 使用加权中位数。
  这些权重来自观测规则，尚未经过长期样本校准，不应称为已验证的概率置信度。
- `crypto-trades-suspect` 刻意没有 Kafka 消费者，下游一律从 ClickHouse 读；`crypto-depth` 已有
 `DepthLiquidityJob`，但 producer/consumer 仍由统一开关默认关闭，真实连续运行尚未验收。
- 资金费率小时链路已离线实现但默认关闭；结算周期由配置显式声明，Market 页已消费公开历史 API 展示费率、简单年化、期现基差、观测来源与无样本/失败状态。30 天连续性、告警实际送达和交易所临时调整结算周期时的运维更新仍属于真实运行验收。
- `query_orderbook_snapshot` 通过 Java `/api/internal/orderbook` 只读取最新真实 top-N 盘口，不生成随机合成替代品。DepthEvent 新增 eventTimeSource=EXCHANGE/RECEIVED，旧消息 UNKNOWN 不作时间推断；窗口 eventTime 保持兼容时钟，只有 EXCHANGE 才可作为真实 observedAt 或采集出口交易所滞后指标。Java 共享来源和 Flink 聚合复用完整双边/全档位/有序/不交叉检查；Java 还验证 symbol、exchange、未来时间、事件锚点与新鲜度。不可用盘口提供 available=false/qualityStatus/missingReason，不进入 Why 节点或 Agent 共享资格；Redis 故障由内部接口返回脱敏 503。Python 保留 receivedAt/retrievedAt/observedAt/availableAt 等元信息，不将检索时间补成历史可见时间。此源未保存历史可见性，availableAt=null，全局 AS_OF/RETROSPECTIVE 仍未实现；真实 depth producer 默认关闭与连续运行另行验收。
- promptfoo provider 已与运行时统一为 OpenAI-compatible `LLM_PRIMARY_*` 配置，并有静态守卫；真实凭据下的 第三层 Golden Set 尚未重跑，因此当前只能证明配置一致，不能声称线上模型质量已重新验证。
- k8s HPA base 层 min=max=1（单节点模拟基线）；CI 运行完整无后端 Playwright 回归，真实服务联调仍单独验收。

## 维护任务的当前执行边界

全局存储策略、演练与清理仅允许 OPS，ADMIN 只读，不按默认租户 ID 升权。通知与生命周期任务用持久认领身份隔离迟到结果；中断清理按用户选择自动重跑，允许重复执行。前向迁移、停旧执行者的发布顺序、配置及恢复语义见[维护任务契约](../development/maintenance-ownership-and-recovery.md)。
