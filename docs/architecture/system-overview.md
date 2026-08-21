# CryptoGuard 架构与数据全流程

> **本文定位**：项目的常青架构说明——讲"系统是什么、数据怎么流"。
> 当前任务和验收口径见 `../plans/roadmap.md`；历史审查证据见 `../reviews/`。
> 最近源码级核实：2026-08-13。凡与历史文档冲突处，以当前源码与可执行契约为准。

---

## 1. 项目定位

CryptoGuard 是一个端到端的加密资产实时智能分析平台：从多交易所实时接入，经流式计算与数据质量治理，到告警、信号、回测、模拟盘，再到带可追溯证据的 AI 解释。

**它不是行情看板，也不是自动交易系统。**

### 三条产品红线（代码级固化，非文档口号）

| 红线 | 固化方式 |
|---|---|
| **Agent 只建议、不执行** | `ToolRegistry` 当前默认注册工具均为只读事实、计算或回答终态工具；无下单、改风控参数、改配置、发消息等业务副作用。工具数量必须从当前 registry 重建，不在架构文档固化 |
| **无证据不下金融判断** | `AgentOrchestrator` 硬约束：模型未发起 `tool_calls` 即判 `missing_project_tool_call`；`final_answer` 必须建立在至少一次成功的项目工具观测之上，否则返回"项目内证据不足" |
| **合成数据必须自曝** | `DataProvenance{OBSERVED/DERIVED/SYNTHETIC}` 全链路透传至前端展示，降级证据明确标注 |

### 价值分层

1. **实时数据工程** — 三所采集、Kafka 解耦、Flink ODS/DWD/DWS/ADS 分层
2. **可信度治理** — DQ 四级质量门、跨源证伪、滚动信任分、隔离台、自愈闭环
3. **分析产品化** — 行情/套利/告警/策略/回测/模拟盘/血缘/存储治理/监控
4. **可追溯智能** — Why 引擎、ReAct Agent、证据图谱、案例库 RAG、决策质量 KPI

---

## 2. 技术栈与模块

| 项 | 值 |
|---|---|
| 规模 | Maven 5 模块 + Python sidecar/SDK + Vue 工作台；精确文件数进入带日期审查，不在架构文档固化 |
| 构建 | Maven 5 模块；**JDK 21 强制**（enforcer 锁 `[21,24)`，Lombok 在 24+ 崩溃） |
| 后端 | Spring Boot 3.5.11、Flink 2.0.0、Kafka 3.9.0、MyBatis-Plus + Druid、ONNX Runtime |
| AI 侧 | FastAPI + openai SDK + asyncpg + Redis + tenacity |
| 前端 | Vue 3.4 + Vite 8 + Pinia 2 + Element Plus 2.5 + ECharts 5 + STOMP/SockJS（纯 JS） |

| 模块 | 职责 |
|---|---|
| `crypto-common` | 共享 DTO、`KafkaTopics` 契约（topic 生命周期单一事实源）、`RedisKeys`、`SourceConstants` |
| `crypto-collector` | 三所 WebSocket 采集、源健康、融合定价、Kafka 生产 |
| `crypto-flink-jobs` | 实时 ETL / DQ 门禁 / K 线 / 特征 / 信任分 / 交叉证伪 |
| `crypto-api-service` | REST/WebSocket 门面、业务服务、ONNX 推理、认知网关（27 个 Controller） |
| `crypto-cognition` | Java 确定性认知能力、出站端口与迁移期降级实现 |
| `crypto-cognition-py` | Agent/LLM/Why/CEP/诊断/报告 AI 主路径（:8090）；K8s 独立 Deployment/ClusterIP Service |
| `crypto-cognition-sdk` | Java 公共认知 API 的类型化异步客户端 |
| `crypto-frontend` | 13 个受保护工作台 + 登录/注册/404 三个公开入口 |

---

## 3. 系统拓扑

```text
OKX / Binance / Bybit  (WebSocket)
   │
   ▼  crypto-collector  ── HA leader 租约 + fencing ──┐
   │   · TradeEventEnricher（DQ 打分）                 │
   │   · FusionPriceEngine（加权中位数融合，每 1s）     ├─► Redis 热状态
   │                                                  └─► ClickHouse dws_fused_ticker_1s
   ▼  Kafka（9 topic）
   │
   ▼  crypto-flink-jobs（7 个核心作业）
   │
   ├─► ClickHouse（ODS / DWD / DWS / ADS / COG）
   ├─► Redis（信任分、K 线、价格）
   └─► Kafka（下游 topic）
   │
   ▼  crypto-api-service  ── ONNX 推理 / 调度 / 风控 / 回测撮合
   │        ├── MySQL（Flyway 管理的业务状态与审计）
   │        ├── PostgreSQL pgvector（Java 拥有的案例库）
   │        ├── STOMP WebSocket 推送
   │        └── /api/internal/**  ◄──┐
   │                                 │ X-Internal-Token（双向独立密钥，fail-closed）
   │   crypto-cognition-py  ─────────┘
   │        └── PostgreSQL（Sidecar 拥有的对话会话）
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

**高可用**：`CollectorLeadershipCoordinator` 基于 Redis `SETNX` 租约（TTL 30s / 续约 10s），状态机 `STARTING → ACTIVE / STANDBY / STANDALONE`。关键设计是 **fencing**——非 leader 只落 Redis 与 Lakehouse，**不写 Kafka**，消息带 `x-leadership-run-id` 头。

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

常驻提交 7 个核心作业；价格突破、波动率与量能告警统一由 `KlineAggregationJob` 内置
`EnhancedAlertEngine` 负责。原 `PriceAnomalyDetectionJob` / `VolumeAnalysisJob` / `PriceCepAlertJob`
已删除，避免保留不部署的重复实现。旧 `DwdToKlineAggJob` 会把查询结果整体装入 JVM
并在算子中直接写库，现已删除；有界 JDBC Source 的 `HistoryBackfillJob` 是唯一手动回填入口。

### 4.5 数据质量四级链路

```text
L1 采集端打分  TradeEventEnricher
     price/qty ≤ 0 → dqScore = 0
     延迟 >2000 / >1000 / >500ms → -0.30 / -0.20 / -0.10（基线 1.0）
     + tradeId LRU 去重

L2 结构有效性  TradeEvent.isValid()

L3 DWD 质量门  DwdEtlJob    阈值 dqScore < 0.5 → 隔离
     reasonCode: INVALID_SYMBOL / PRICE / QUANTITY / EVENT_TIME / TRADE_TIME / LOW_DQ_SCORE
     TradeDeduplicator: key = symbol|tradeId，ValueState TTL 10min
     Flink metrics: dwd_quality_gate.{input, passed, quarantined, late_event, reason.*}

L4 跨源证伪   CrossSourceValidator（生产至少 3 个源）
     每源中位价对比“其余来源”的中位共识
     deviationScale = max(peerStddev, |peerConsensus| × 0.5%)
     deviationSigma = deviation / deviationScale ≥ 3.0
```

**隔离事件流转与自愈闭环**：

```text
侧输出 dq-quarantine
  ├─► ads_dq_event_quarantine（含 rawEventJson 全量证据）
  ├─► Kafka → DqDiagnosticJob → 异步调 /api/cognition/diagnose（15s 熔断）
  │       └─ 失败降级本地规则：clock_skew(0.90/throttle) / latency_spike(0.85/warn) / seq_gap(0.80/quarantine)
  └─► API DqIncidentMonitorService（窗口 15min，warning 5 条 / alert 20 条）
        └─► Redis control:collector:dq:remediation:current（TTL 5min）
              └─► Collector 读取 → SUPPRESS_SYMBOLS / REDUCE_LOAD / PAUSE_EXCHANGE → 重建订阅
```

**信任分**：`TrustScoreRollingJob` 用 1 分钟滑窗（10s 步长）算 dqScore 均值，写 Redis（TTL 2h）；
`CrossSourceValidator` 把达到阈值的偏离 σ 写成短期热信号。`FusionPriceEngine` 在消费点合成滚动 DQ 与
偏离惩罚，逐源 `sourceTrust/sourceWeights` 随融合事实公开。断连不重复计入信任分：缺失报价已经是零权重，
覆盖率会独立降低 confidence；collector 内存中的端点惩罚也不跨运行时伪装成 Flink 输入。
既有事件/表字段 `stddev` 为兼容名称，当前保存的是实际用于复算 σ 的 `deviationScale`。

### 4.6 存储分层

**ClickHouse `crypto_data`**（`docker/clickhouse/init/20-layered-schema.sql` 为唯一建表事实源）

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
  → RuleBasedSignalScheduler（baseline stat-v1 / canary dl-v1 灰度采样）
     → OnnxInferenceService（读写锁热换模 + 输入输出契约校验）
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
`RuleBasedSignalScheduler` 的统计漂移记录、`ModelGateMonitorService`（发布闸门）。仓库内置的 baseline/ONNX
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

**Python Agent**：单循环原生 function-calling ReAct（非多智能体；`/agent/federate` 四智能体已于 2026-06-08 退役）。护栏 = 最多 4 步 + 30k token/会话 + 单工具 15s + 历史窗口 4 条。项目事实工具经 `/api/internal/**` 读取 Java 数据；`recall_similar_cases` 也通过 Java 案例库端口召回。`query_funding_rate` 先读 Java/ClickHouse 小时历史，只有历史不可用或无样本时才降级读取 Binance 公共接口，并显式返回降级原因。

**Sidecar LLM 调用统一经 Python gateway**：缓存 → 预算 → primary → secondary → 模板五步降级，并写入
`cog_llm_call_log`。Java 中已无 LLM 客户端、Prompt 或模型密钥配置；CEP dry-run、扩缩容建议等确定性计算不调用
LLM。成本按 `COGNITION_LLM_PRICE_*_PER_1M_USD` 折算；**未配置单价时 `cost_usd` 保持 0 且
`status=unpriced`**，不用估算值冒充真实成本。

### 4.9 前端

16 条页面懒加载路由（13 个受保护工作台 + 3 个公开入口）；views 已薄壳化（除 Login），实现下沉到
`features/<domain>/`。WebSocket 客户端有连接引用计数（避免单个 Workspace 卸载导致全员断线）、
指数退避 3s→30s + jitter、feature 级懒订阅。Pinia 的 app/market store 持有运行态，Copilot launch store
只传递下一次路由跳转的富上下文且消费即清空；Sidecar 仍是会话与消息唯一所有者。`realtimePrices` 用
`shallowRef + Map + triggerRef` 做高频优化。

**智能研判前端边界**：`/copilot` 是跨行情、预警、套利、DQ、分析与运行态的一级只读工作台；业务页通过
`CopilotContext` 只传稳定标识，完整启动提示不进入 URL。Alerts 继续拥有单告警 `WhyDrawer`，但不再持有
Chat 生命周期；Why 的证据继续对话会导航到工作台。工作台占用 AppLayout 剩余视口，消息区内部滚动，
不继承源页面高度。该决策见 ADR-0004。

---

## 5. 工程治理

| 机制 | 实现 |
|---|---|
| OpenAPI 契约门禁 | 6 个域基线文件入库；`*OpenApiContractTest` 生成 head；`tools/api/openapi_diff.py --fail-on-risky` 拦破坏性变更。基线变更必须与代码变更同提交 |
| 仓库级治理测试 | `tests/` 下 pytest 反向锁定：API.md 与基线一致、CI 自身必须跑 e2e、生产配置红线、架构叙事一致、跨产物基础设施契约 |
| 源码规范门禁 | `tools/quality/source_conventions.py` 校验命名、中文注释、Python `src` 布局、SDK 公私边界和 Java LLM 禁入 |
| CI（4 个 job） | backend（5 模块 + 6 域契约 diff + ReleaseGate 子集）/ frontend（单测 + 文件数门禁 + build + core e2e）/ cognition-py（pytest + SDK smoke）/ script-gates（windows：治理测试 + PS1 语法 + 模型脚本编译） |
| 部署 | k8s kustomize（base + dev/stage/prod）、NetworkPolicy default-deny、ArgoCD 模板、12 个 PowerShell 运维演练脚本 |
| 可观测 | Prometheus 6 抓取目标 + 9 条告警规则；Grafana 2 个面板（管道可观测 + LLM 成本审计） |

**构建前提**：必须 JDK 21 —— `export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`。

---

## 6. 已知边界

- 信任分只有 dqScore 单一维度（见 §4.5）。
- `crypto-trades-suspect` 刻意没有 Kafka 消费者，下游一律从 ClickHouse 读；`crypto-depth` 已有
  `DepthLiquidityJob`，但 producer/consumer 仍由统一开关默认关闭，真实连续运行尚未验收。
- 资金费率小时链路已离线实现但默认关闭；结算周期由配置显式声明，Market 页已消费公开历史 API 展示费率、简单年化、期现基差、观测来源与无样本/失败状态。30 天连续性、告警实际送达和交易所临时调整结算周期时的运维更新仍属于真实运行验收。
- `query_orderbook_snapshot` 已接通 Java canonical `/api/internal/orderbook`：只查询 latest canonical snapshot，优先返回 Redis 中的新鲜真实深度并标记 `OBSERVED`，缺失时只返回明确 `SYNTHETIC` 的合成盘口；工具拒绝历史 `ts`，严格校验 symbol、盘口档位和 provenance 一致性，合成数据不得暴露真实盘口专属 liquidity 指标。真实 depth producer 默认关闭及连续运行仍属于运行时验收。
- promptfoo provider 已与运行时统一为 OpenAI-compatible `LLM_PRIMARY_*` 配置，并有静态守卫；真实凭据下的 L3 Golden Set 尚未重跑，因此当前只能证明配置一致，不能声称线上模型质量已重新验证。
- k8s HPA base 层 min=max=1（单节点模拟基线）；全量 e2e 未进 CI，CI 只跑 core 子集。
