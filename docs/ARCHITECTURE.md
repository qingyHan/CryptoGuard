# CryptoGuard 架构与数据全流程

> **本文定位**：项目的常青架构说明——讲"系统是什么、数据怎么流"。
> 阶段性优化任务与验收记录不在这里，见 `docs/P4-CORE-OPTIMIZATION-REPORT.md`（P4 唯一状态入口）。
> 最近源码级核实：2026-07-26。凡与历史文档冲突处，以本文为准。

---

## 1. 项目定位

CryptoGuard 是一个端到端的加密资产实时智能分析平台：从多交易所实时接入，经流式计算与数据质量治理，到告警、信号、回测、模拟盘，再到带可追溯证据的 AI 解释。

**它不是行情看板，也不是自动交易系统。**

### 三条产品红线（代码级固化，非文档口号）

| 红线 | 固化方式 |
|---|---|
| **Agent 只建议、不执行** | 13 个工具全部只读；无下单、改风控参数、改配置、发消息等任何副作用 |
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
| 规模 | 668 Java 文件（不含 target）、68 Python、91 Vue |
| 构建 | Maven 5 模块；**JDK 21 强制**（enforcer 锁 `[21,24)`，Lombok 在 24+ 崩溃） |
| 后端 | Spring Boot 3.5.11、Flink 2.0.0、Kafka 3.9.0、MyBatis-Plus + Druid、ONNX Runtime |
| AI 侧 | FastAPI + openai SDK + asyncpg + pgvector + tenacity |
| 前端 | Vue 3.4 + Vite 8 + Pinia 2 + Element Plus 2.5 + ECharts 5 + STOMP/SockJS（纯 JS） |

| 模块 | 职责 |
|---|---|
| `crypto-common` | 共享 DTO、`KafkaTopics` 契约（topic 生命周期单一事实源）、`RedisKeys`、`SourceConstants` |
| `crypto-collector` | 三所 WebSocket 采集、源健康、融合定价、Kafka 生产 |
| `crypto-flink-jobs` | 实时 ETL / DQ 门禁 / K 线 / 特征 / 信任分 / 交叉证伪 |
| `crypto-api-service` | REST/WebSocket 门面、业务服务、ONNX 推理、认知网关（25 个 Controller） |
| `crypto-cognition` | Java 认知 legacy（why/cep/evidence/caselib/ops/report/sandbox） |
| `crypto-cognition-py` | Agent/LLM 推理主路径（:8090） |
| `crypto-cognition-sdk` | Python sidecar 的类型化异步客户端 |
| `crypto-frontend` | 13 路由 Vue3 工作台 |

---

## 3. 系统拓扑

```text
OKX / Binance / Bybit  (WebSocket)
   │
   ▼  crypto-collector  ── HA leader 租约 + fencing ──┐
   │   · TradeEventEnricher（DQ 打分）                 │
   │   · FusionPriceEngine（加权中位数融合，每 1s）     ├─► Redis 热状态
   │                                                  └─► ClickHouse dws_fused_ticker_1s
   ▼  Kafka（10 topic）
   │
   ▼  crypto-flink-jobs（7 个核心作业）
   │
   ├─► ClickHouse（ODS / DWD / DWS / ADS / COG）
   ├─► Redis（信任分、K 线、价格）
   └─► Kafka（下游 topic）
   │
   ▼  crypto-api-service  ── ONNX 推理 / 调度 / 风控 / 回测撮合
   │        ├── MySQL（27 张表）
   │        ├── STOMP WebSocket 推送
   │        └── /api/internal/**  ◄──┐
   │                                 │ X-Internal-Token（双向 fail-closed）
   │   crypto-cognition-py  ─────────┘
   │        └── PostgreSQL pgvector（案例库 + 会话）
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

> **K 线不是采集来的，是 Flink 由 trade 聚合的。** collector 中不存在任何交易所 REST 客户端，也没有 kline / ticker / funding rate 的直采链路。

**高可用**：`CollectorLeadershipCoordinator` 基于 Redis `SETNX` 租约（TTL 30s / 续约 10s），状态机 `STARTING → ACTIVE / STANDBY / STANDALONE`。关键设计是 **fencing**——非 leader 只落 Redis 与 Lakehouse，**不写 Kafka**，消息带 `x-leadership-run-id` 头。

**降级链**：`BinanceEndpointManager` 主备端点 + 端点惩罚 5min + symbol 惩罚 15min + 连续 3 次陈旧后抑制 30min；`CollectorLoadSheddingPolicy` 压力持续 30s 后只保 BTC/ETH，恢复需 120s；Redis 故障静默吞异常不阻断 Kafka 主链路。

### 4.2 融合定价（在 collector 内，非 Flink）

`FusionPriceEngine` 每秒计算一次加权中位数：

```text
effectiveWeight = staticBaseWeight × rollingTrust
  静态权重：binance 1.05 / okx 1.00 / bybit 0.95
  rollingTrust ≤ 0.2 → 权重强制归零（闪崩阻断）
  Redis 未命中 → 回退 1.0
confidence = avgDq × coverage
```

输出 → Redis `market:price:fused:{symbol}` + ClickHouse `dws_fused_ticker_1s` + pub/sub `crypto:price`。

### 4.3 Kafka 主题

| Topic | 分区 / 保留 | 生产者 | 消费者 |
|---|---|---|---|
| `crypto-trades` | 12p / 1d | Collector | TradeIngestJob、DwdEtlJob |
| `crypto-trades-dwd` | 12p / 1d | DwdEtlJob | Kline / CrossSource / TrustScore / Arbitrage |
| `crypto-trades-dq-quarantine` | 6p / 3d | DwdEtlJob | DqDiagnosticJob、API |
| `crypto-trades-suspect` | 6p / 3d | CrossSourceValidator | 无 Kafka 消费者（下游读 ClickHouse） |
| `crypto-kline` | 6p / 3d | KlineAggregationJob | FeatureSnapshotJob |
| `crypto-alerts` | 3p / 7d | KlineAggregationJob | API |
| `crypto-market-stats` | 3p / 7d | 无（RESERVED） | API |
| `crypto-arbitrage` | 3p / 7d | ArbitrageJob（默认不提交） | API |
| `crypto-onchain-transfers` | 6p / 14d | 外部 | 外部 ETL |
| `crypto-depth` | 6p / 1d | DepthCollector（默认关） | 无 |

### 4.4 Flink 流处理

由 `docker/flink/submit-jobs.sh` 幂等提交，`FLINK_EXPECTED_CORE_JOBS=7`，checkpoint 间隔 120s。

| # | 作业 | 消费 → 产出 |
|---|---|---|
| 1 | **KlineAggregationJob**（超级作业） | `crypto-trades-dwd` → `crypto-kline` + `crypto-alerts`；ClickHouse `dws_kline_1m/5m/15m/1h`；Redis 热状态。内含 1m 聚合、级联多周期、技术分析、套利侧输出、`EnhancedAlertEngine` |
| 2 | FeatureSnapshotJob | `crypto-kline` → `ads_feature_snapshot_1m` |
| 3 | TradeIngestJob | `crypto-trades` → `ods_trade_raw` |
| 4 | **DwdEtlJob**（质量门） | `crypto-trades` → `dwd_trade_norm` + `crypto-trades-dwd`；侧输出隔离事件 |
| 5 | DqDiagnosticJob | 隔离事件 5s 窗聚合 → 异步 LLM 归因 → `ads_dq_diagnosis` |
| 6 | TrustScoreRollingJob | `crypto-trades-dwd` → Redis `cognition:trust:{source}:{symbol}` |
| 7 | CrossSourceValidator | 5s 窗多源中位价证伪 → `crypto-trades-suspect` + `ads_dq_suspect_events` |
| 可选 | CrossExchangeArbitrageJob | `FLINK_INCLUDE_ARBITRAGE_JOB`，默认 **false** |

停用 5 个：`PriceAnomalyDetectionJob` / `VolumeAnalysisJob` / `PriceCepAlertJob`（功能已被 KlineAggregationJob 内置 AlertEngine 覆盖）、`DwdToKlineAggJob` / `HistoryBackfillJob`（手动批处理）。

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

L4 跨源证伪   CrossSourceValidator
     deviationSigma = deviation / stddev ≥ 3.0（至少 2 个源）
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

**信任分**：`TrustScoreRollingJob` 用 1 分钟滑窗（10s 步长）算 dqScore 均值，写 Redis（TTL 2h），回喂 `FusionPriceEngine` 权重。

> 口径说明：信任分目前**只有 dqScore 一个维度**，而 dqScore 本身只由「有效性 + 延迟」决定，未纳入偏离度、断连率等。解读时不要当作综合可信度。

### 4.6 存储分层

**ClickHouse `crypto_data`**（`docker/clickhouse/init/20-layered-schema.sql` 为唯一建表事实源）

| 层 | 表 | 引擎 |
|---|---|---|
| ODS | `ods_trade_raw`(30d)、`ods_onchain_transfer_raw`(90d) | MergeTree |
| DWD | `dwd_trade_norm`(60d)、`dwd_onchain_transfer_norm`(180d) | ReplacingMergeTree |
| DWS | `dws_fused_ticker_1s`、`dws_kline_{1m,5m,15m,1h}`(90d→730d)、`dws_onchain_exchange_flow_1h` | ReplacingMergeTree |
| ADS | `ads_feature_snapshot_1m`、`ads_model_signal_1m` / `_active_1m`、`ads_model_drift_1h`、`ads_signal_outcome_eval_1m`、`ads_dq_{event_quarantine,metrics_1m,diagnosis,suspect_events}`、`ads_source_health_1m`、`ads_arbitrage_alerts`、`ads_onchain_exchange_flow_1h` | 混合 |
| COG | `cog_evidence_nodes/edges`、`cog_llm_call_log`、`cog_feedback_log`、`cog_kpi_event` | MergeTree |
| VIEW | `ads_decision_trace_event`、`ads_paper_trading_fixed_horizon_outcome_1m`、`ads_decision_quality_fact` | 决策质量读模型 |

> `ads_dq_metrics_1m` 与 `ads_source_health_1m` 由 **API 侧定时任务**写入，不是 Flink。

**其余存储**：MySQL 27 张表（用户 / RBAC / 策略 / 告警 / 回测 / 模拟盘 / 模型注册与审计 / 生命周期 / API 审计 / 决策日志）；Redis（JWT 撤销黑名单、限流、分布式调度锁、行情缓存、信任分、深度快照、DQ 处置指令）；PostgreSQL pgvector（`cog_case_library` 30 维 + `cog_chat_session/message`）。

### 4.7 API 服务层

**契约**：对外一律 `/api/{resource}`，**不存在 `/api/v1`、`/api/v2`**，由 `NoVersionedApiPathsTest` 扫描主源码守卫。`DeprecatedApiRegistry` 当前清单为空，仅作为 RFC 8594 Sunset 的可复用下线基建保留。

**ML 闭环**（P4 决策质量 KPI 的骨架）：

```text
FeatureSnapshotScheduler → ads_feature_snapshot_1m
  → RuleBasedSignalScheduler（baseline stat-v1 / canary dl-v1 灰度采样）
     → OnnxInferenceService（读写锁热换模 + 输入输出契约校验）
        → ads_model_signal_1m
           → SignalOutcomeEvaluationScheduler（5min）→ ads_signal_outcome_eval_1m
              → /api/analysis/model/outcomes（带 sampleCount / outcomeCoverage / syntheticExposure / provenance）
                 → 前端 ModelOutcomePanel
```

配套：`ModelVersionRegistry`（注册 → 审批 → 晋升 → 回滚，全事务 + 审计）、`ModelDriftService`（PSI）、`ModelGateMonitorService`（发布闸门）。

**安全**：JWT（access 内存 / refresh localStorage）+ Redis 撤销黑名单；三档限流（auth 20 / heavy 60 / general 600 每分钟）；`ClientIpResolver` 仅在 TCP 对端落在可信代理 CIDR 时采信 XFF；`InternalApiAuthInterceptor` 常量时间比较且 **fail-closed**；18 个全局异常处理器；WebSocket 的 CONNECT 帧强制 JWT + SUBSCRIBE 目的地 ACL。

17 处 `@Scheduled` 全部经 `ScheduledJobCoordinator` 分布式锁；Kafka 消费带 `DeadLetterPublishingRecoverer` + 3 次退避。

> **两处降级方向相反，且都是刻意的**：`InternalApiAuthInterceptor` fail-closed（内部接口只服务 sidecar，拒绝代价小）；`JwtRevocationService` fail-open（在用户主链路上，fail-closed 会让 Redis 抖动造成全站登出）。fail-open 的安全窗口由 `jwt.revocation.check.failures` / `jwt.revocation.write.failures` 指标与对应告警覆盖。

### 4.8 认知层与 Java/Python 边界

| 类型 | 路由 | 实际行为 |
|---|---|---|
| Python-primary | `/api/cognition/chat*` | `CognitionPyClient` 真转发；sidecar 不可用返回 503，无 Java 兜底 |
| Java-fallback | `why/{alertId}`、`cep/compile`、`report/monthly` | Java 实现**自己**先经 `SidecarRequestFactory` 代理到 sidecar，失败再落本地模板/正则 |
| Java-only | `ops/diagnose`、`feedback`、`kpi`、`cep/dryrun`、`sandbox/*`、`model/*`、`dashboard/*` | 不涉及 Python |

> 不存在集中式路由器：降级发生在各 Service 内部。所有 Java → Python 请求必须经 `SidecarRequestFactory` 构造以携带 `X-Internal-Token`，由 `SidecarInternalTokenContractTest` 源码扫描守卫——缺该头会被 sidecar 401，然后静默降级成模板，是极难定位的故障。

**Python Agent**：单循环原生 function-calling ReAct（非多智能体；`/agent/federate` 四智能体已于 2026-06-08 退役）。护栏 = 最多 4 步 + 30k token/会话 + 单工具 15s + 历史窗口 4 条。13 个只读工具中 11 个经 `/api/internal/**` 取 Java 数据，`recall_similar_cases` 直连 pgvector，`query_funding_rate` 调外部 Binance。

**LLM 调用统一经 `LlmGateway`**：缓存 → 预算 → primary → secondary → 模板五步降级。确定性能力（CEP / Ops / DQ / 报告）经 `app/llm_client.py` 委托同一网关，因此同样受预算约束并写入 `cog_llm_call_log` 审计。成本按 `COGNITION_LLM_PRICE_*_PER_1M_USD` 折算；**未配置单价时 `cost_usd` 保持 0 且 `status=unpriced`**，不用估算值冒充真实成本。

### 4.9 前端

13 条懒加载路由；views 已薄壳化（除 Login），实现下沉到 `features/<domain>/`。WebSocket 客户端有连接引用计数（避免单个 Workspace 卸载导致全员断线）、指数退避 3s→30s + jitter、feature 级懒订阅。Pinia 仅 2 个 store，`realtimePrices` 用 `shallowRef + Map + triggerRef` 做高频优化。

---

## 5. 工程治理

| 机制 | 实现 |
|---|---|
| OpenAPI 契约门禁 | 6 个域基线文件入库；`*OpenApiContractTest` 生成 head；`tools/api/openapi_diff.py --fail-on-risky` 拦破坏性变更。基线变更必须与代码变更同提交 |
| 仓库级治理测试 | `tests/` 下 pytest 反向锁定：API.md 与基线一致、CI 自身必须跑 e2e、生产配置红线、架构叙事一致、跨产物基础设施契约 |
| CI（4 个 job） | backend（5 模块 + 6 域契约 diff + ReleaseGate 子集）/ frontend（单测 + 文件数门禁 + build + core e2e）/ cognition-py（pytest + SDK smoke）/ script-gates（windows：治理测试 + PS1 语法 + 模型脚本编译） |
| 部署 | k8s kustomize（base + dev/stage/prod）、NetworkPolicy default-deny、ArgoCD 模板、12 个 PowerShell 运维演练脚本 |
| 可观测 | Prometheus 6 抓取目标 + 9 条告警规则；Grafana 2 个面板（管道可观测 + LLM 成本审计） |

**构建前提**：必须 JDK 21 —— `export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`。

---

## 6. 已知边界

- 信任分只有 dqScore 单一维度（见 §4.5）。
- `crypto-trades-suspect`、`crypto-depth` 目前没有 Kafka 消费者；suspect 的下游一律从 ClickHouse 读。
- `java_client.get_orderbook_snapshot` 与 `recall_similar_cases` 目前无调用点——前者意味着 Agent 尚未消费真实盘口（`/api/internal/orderbook` 已是 canonical 实现），属于待补的消费方而非死代码。
- promptfoo 评测的 provider 与运行时客户端不一致，评测结论不能直接外推到线上模型行为。
- k8s HPA base 层 min=max=1（单节点模拟基线）；全量 e2e 未进 CI，CI 只跑 core 子集。
