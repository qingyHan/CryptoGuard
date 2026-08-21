# CryptoGuard 当前拓展与纵深规划

> 制定于 2026-07-26，2026-07-30 依据全仓源码级审查更新，2026-08-07 完成实施证据台账收口。
> 本文档回答一个问题：**当前什么值得做，什么不值得做，按什么顺序做。**
> 本文是唯一当前规划入口；架构事实见 `../architecture/system-overview.md`，逐项研究/实现/离线验收/扩展审查/运行时边界见 [`implementation-evidence-ledger.md`](implementation-evidence-ledger.md)，历史测量见 `../reviews/`。
> 综合状态核验见 `../reviews/planning-implementation-review-2026-07-30.md`。
> 2026-07-30 静态进度：A1 深度流动性、A2 资金费率/基差历史、A3 外送渠道与非严重告警邮件摘要、
> B1 语义级结果指标、B2 多维信任、B3 horizon/统计框架、B8 跨模块 Redis key 治理、A4、A5、A7、B4、B6 与 ADR-0002/0003 的静态迁移已完成；综合工程审查另已清理伪模型闭环、
> 重复 Flink 作业、跨运行时死路由并治理调度/包边界，详见 `../reviews/engineering-review-2026-07-30.md`。依赖真实栈、
> 真实凭据或长期样本的观察仍按各条验收口径保留，不把静态通过冒充运行结论。

---

## 0. 准入原则：为什么这份清单是这些条目

当前产品瓶颈主要在**运行时长与数据积累**：决策质量 KPI 的管道已经具备离线实现，
但样本分母趋近于零；五类 AI 主路径与确定性降级尚未在真实栈上重新走通。
这不等于代码结构已经无债务：DQ incident、collector 生命周期仍是千行级聚合职责，
必须与真实数据验收并行治理，不能用“等数据”冻结工程演进。

因此每个候选项必须通过以下二选一准入，否则不进清单：

1. **让积累的数据更有价值**（新的信号维度、更可信的融合、更完整的质量归因）；
2. **把已付架构成本、只兑现一半的管道接完**（半成品接线优于全新起造）。

**明确不做**（价值/成本比不过关，写明防止反复议）：

| 不做 | 原因 |
|---|---|
| 第四家交易所 | 每家所是长期维护负担；先让现有三家跑出 30 天稳定史 |
| 多租户 / SaaS 化 / 移动端 | 产品定位（单人分析运营台）未变前是空转投入 |
| 链上数据扩展 | `CRYPTO_ONCHAIN_TRANSFERS` 是 EXTERNAL_ACCEPTANCE，至今无真实数据源，先不加宽空管道 |
| 新的 Agent 能力面 | 已有 13 个只读工具；约束框架的价值在"少而可信"，不在多 |
| 实盘交易执行 | 产品红线：Agent 只建议不执行。任何阶段都不做 |

---

## 1. 横向拓展（新功能，按价值/成本比排序）

### A1. 深度流消费作业：盘口流动性分析 ⭐ 最高优先

- **当前状态（IMPLEMENTED_OFFLINE）**：`DepthLiquidityJob` 已真实消费 `crypto-depth`，按交易所和标准交易对
  做一分钟事件时间聚合，产出相对价差、盘口失衡、带宽内双侧深度、深度环比下降和采集延迟；指标写入
  `dws_depth_liquidity_1m`，越限告警复用 `crypto-alerts`。算法、反序列化、阈值、条件门禁和重放幂等已有
  离线测试。采集与作业仍默认关闭（`COLLECTOR_DEPTH_ENABLED=false`），未把代码完成伪装成真实行情验收。
- **价值**：盘口失衡（imbalance）、深度骤减是比价格异动更**领先**的信号；也补全套利分析的可成交量维度。
- **已落实设计**：复用 `OrderBookAnalytics`，不重建增量簿；ClickHouse sink 明确为 at-least-once，表以
  `ReplacingMergeTree(processed_at)` 和 `(exchange,std_symbol,window_start)` 自然键承接重放；同一分钟最多
  输出一条聚合告警，避免高频快照直接制造告警风暴。根级 depth 开关同时控制 collector、Flink 提交、
  作业监控和 ReleaseGate，不存在第二套启停配置。
- **剩余验收**：仅在后续小范围真实 Binance 深度流下验证流动性指标落库新鲜度、checkpoint 恢复和告警
  证据；该项属于真实数据/运行验收，不阻断当前开发阶段。

### A2. 资金费率 / 基差历史管道

- **当前状态（IMPLEMENTED_OFFLINE）**：api-service 已实现默认关闭的低频采集器，按 UTC 小时自然键写入
  `dws_funding_rate_1h`；上游观测时间、交易所、交易对、结算间隔和关键数值均失败关闭。费率极值/符号
  翻转与基差越限进入统一 `crypto-alerts`，ClickHouse schema、新鲜度、幂等与 ReleaseGate 使用同一
  `FUNDING_HISTORY_ENABLED` 开关。`query_funding_rate` 优先读取 Java 小时历史，历史不可用时才降级到
  Binance 公共接口。
- **价值**：费率翻转与基差异常是加密市场特有的高信息量信号；给套利分析补上资金成本维度；给 Agent 的费率回答提供历史上下文。
- **已落实设计**：poller 复用 `ScheduledJobCoordinator`，调度重放不重复访问当前小时已存在的外部事实；
  `ReplacingMergeTree(processed_at)` 以 `(exchange,std_symbol,bucket_time)` 收敛故障重放。结算周期显式进入
  事实模型，`annualizedRate` 仅表示未复利简单年化；空历史标记 `NO_SAMPLE`，不伪装为零费率。
- **剩余验收与前端边界**：30 天历史连续性、真实费率翻转送达和 Agent 趋势引用属于后续真实数据验收；
- **完成证据（2026-08-13）**：Market 页已通过公开 funding history API 展示当前费率、简单年化、期现基差、结算时间、小时趋势与 OBSERVED/NO_SAMPLE/失败状态；明确披露非收益承诺。真实数据密度与 30 天连续性仍由运行时验收。

### A3. 告警通知外送渠道（Telegram / 邮件）

- **当前状态（IMPLEMENTED_OFFLINE）**：通知路由、重试、审计及 CRITICAL 外送策略已存在；Telegram 已改为原生 Bot API
  `sendMessage` 契约，并对 token/chat id 做 fail-closed 配置判断。Webhook、邮件提供方和 Telegram 的
  Compose/Kubernetes 配置已闭环且有本地 HTTP 契约测试。非 CRITICAL 告警现按上一 UTC 自然日、租户和
  用户聚合为邮件摘要；仅消费已送达站内通知且匹配显式 EMAIL 规则的记录，按 alertId 去重，公开严重度
  分布、Top 交易对、样例和截断状态。摘要先以稳定幂等键和完整载荷入库，再外送并携带
  `Idempotency-Key`；失败或进程中断可按原载荷重试。
- **价值**：这是"30 天连续运行"能否产生真实使用的关键——没有推送，积累期里用户不会每天回来看。
- **剩余验收**：以受控 smoke test 验证 CRITICAL 即时推送与邮件提供方的幂等处理；真实凭据到达时延不
  阻断当前开发阶段，单条 AlertBrief 不再被误称为日报发送。
- **验收**：CRITICAL 告警 60 秒内到达 Telegram；投递失败进重试并可在通知总览页观测。

### A4. 模拟盘后端自动喂数

- **当前状态**：后端自动喂数调度、分布式锁、幂等、单轮限流、仅接受 `REALTIME_KLINE`、服务端 KPI 事件与归属保留已完成并有离线测试；无人值守运行观察仍待真实栈。
- **价值**：**直接决定决策质量 KPI 有没有分母**——不自动喂数，无人值守期间 outcome 样本积累就是零，30 天运行期的核心产出会落空。
- **做法**：api-service 新增调度（复用协调器锁），按启用的模拟盘账户自动推进实时 bar；幂等键 = 账户+bar 时间戳；速率限制防止补偿风暴；`REALTIME_KLINE` 信号自然进入既有 fixed-horizon read model。
- **验收**：栈无人值守运行 24h 后，`ads_paper_trading_fixed_horizon_outcome_1m` 样本数持续增长；重复调度不产生重复成交。

### A5. 案例库自动索引与回标

- **当前状态**：告警进入 RESOLVED 后的异步索引、跨 Why/resolve 路径幂等与失败隔离已完成；真实 pgvector 入库和后续回标观察仍待真实栈。
- **做法**：告警进入 RESOLVED/确认态时自动 `index_event`；复用既有 30m/2h 回标调度补 outcome 标签；给 Agent 的召回结果带"库内样本量"元数据，样本不足时如实说明。
- **验收**：运行 30 天后案例库有三位数样本；Agent 对相似行情的回答开始引用历史案例。

### A6. Agent Chat 认证进度 SSE

- **当前状态**：`IMPLEMENTED_OFFLINE + RUNTIME_PENDING`。Python Sidecar 已提供共享 Agent 编排/证据门禁/会话持久化的 SSE，Java 仅作为已认证的透明流网关，Vue 使用带内存 `Authorization` header 的 `fetch` 消费进度；JSON `/chat` 保持兼容 fallback。协议、幂等、回滚和复核触发器见 ADR-0005 与实施证据台账。
- **做法**：浏览器为新会话创建稳定 `sessionId`、为当前 turn 创建 `requestId`；Sidecar `(session_id, request_id)` ledger 原子 claim，完成请求复用 immutable result，运行中请求返回 `409`。事件为有序且版本化的 `session`、`step`、`delta`、`final`、`error`、`done`；`delta` 是最终回答的进度事件，并非逐 token 模型流。首帧前才允许复用同一参数回退 JSON；确认事件后的断流保留会话、禁止盲重放。
- **运行时验收**：真实 PostgreSQL 并发、LLM、代理缓冲、慢客户端背压、长流 timeout、取消传播和连接阈值仍待受控 smoke；当前不把 mock 或离线测试描述为真实流能力验证。上线前需为 Java 的长流 timeout/容量独立制定策略。

### A7. suspect 事件消费闭环（小件）

- **当前状态**：DQ 工作台 suspect 视图、公开 `/api/monitor/dq/suspect`、来源聚合、去重查询、参数规范化、独立失败空态与 OpenAPI/API.md 契约已完成。**刻意不做**独立 Flink 消费者——读 ClickHouse 足够，避免为小数据量增加流处理组件。

---

## 2. 纵深发展（已有能力的深挖，按依赖顺序排序）

### B1. 运行验收欠账 + 30 天连续运行 ⭐ 一切纵深的前置

- **当前状态**：Java 直连 LLM 与分散 HTTP 已删除，Why/CEP/DQ/Ops/月报统一经出站端口调用 Python，并配置
  双向独立令牌。除传输指标外，现已增加语义指标
  `cognition.sidecar.semantic.outcomes{capability,execution,reason}`，能够静态证明并在运行时区分
  Sidecar 成功、禁用、调用失败、非法响应和确定性降级。
- **剩余做法**：后续小范围起栈逐路由验证成功、超时、无效结构与 Java 降级，再检查 ReleaseGate；
  30 天连续运行按当前开发优先策略后置，不阻塞不依赖真实样本的规划实现。
- **30 天期的观测清单**：outcome 样本增长曲线、告警/简报量、Agent grounded 率、模型漂移 PSI、三所断连恢复次数、DQ 隔离率。这些数字是后续一切质量结论的分母。

### B2. 信任分多维化

- **当前状态（IMPLEMENTED_OFFLINE）**：`TrustScoreRollingJob` 继续负责 1 分钟滚动 DQ 基线；
  `CrossSourceValidator` 将正式 `DqSuspectEvent` 同时投影为带事件时间与 TTL 的 Redis 偏离热信号；
  `FusionPriceEngine` 计算 `currentDq × rollingDq × deviationTrust`，并在融合事实中公开逐源
  `sourceTrust/sourceWeights`。无偏离信号时因子严格为 1，旧行为不漂移；陈旧、未来或非法信号失败开放。
- **算法修正**：旧算法把异常源自身和不同交易频率都计入总体标准差，默认 3σ 在典型三源单点偏离下
  基本不可达。现改为每源中位价对比其余来源共识，生产至少 3 源，标准化尺度取 peer 标准差与 0.5%
  相对价格底线的较大者；既能归因异常源，也避免两个正常 peer 被一起处罚。
- **审查修正**：原规划称断连惩罚可直接喂入 Flink，但 `BinanceEndpointManager` 状态仅存在 collector 内存，
  两个运行时没有契约。更重要的是，断连源没有当前报价，本就在融合时获得零权重；覆盖率会独立降低
  `confidence`。再把断连计入 per-quote trust 会双重扣分，因此没有制造一个名义上的第三输入。
- **契约治理**：`DqSuspectEvent` 已从 Flink 内部类上移到 `crypto-common`，Kafka payload 不再用 `Map.class`
  掩盖真实类型；滚动信任与偏离信号 key 统一由 `RedisKeys` 构建。
- **剩余验收**：小范围历史回放验证偏离期权重下降和融合价变化；三所正常且无偏离信号时，静态契约已
  保证新旧信任因子完全相同，真实连续样本仍按 B1 后置。

### B3. 决策质量：从"闭合率"到"质量分布"

当前统一 `ads_decision_quality_fact` 已覆盖 MODEL_SIGNAL/AGENT_CHAT/ALERT_WHY/PAPER_TRADING 四来源，
并具备来源分层 breakdown、方向命中率、风险越界率、symbol/feedMode 过滤和 Agent 反馈。**真正的剩余**：

1. **horizon 分层聚合（IMPLEMENTED_OFFLINE）**——新增 `ads_decision_quality_horizon_fact`，按
   `decision_trace_id + outcome_horizon_minutes` 保留每个窗口，不再被兼容 fact 的最新 outcome 覆盖；
2. **质量分布指标（IMPLEMENTED_OFFLINE）**——`decisionQualityHorizonBreakdown` 按来源+horizon 输出净收益
   P10/P50/P90、MAE 均值/P95、方向命中及样本数；既有来源 breakdown 继续承担闭合率，不复制字段；
3. **过滤维度补齐（IMPLEMENTED_OFFLINE）**——新增 `decisionQualitySignalSource`、
   `decisionQualityStrategyType`、`decisionQualityInterval`、`decisionQualityAccountId`，并一致作用于总体 fact、
   来源 breakdown 与 horizon 分布；响应回显服务端实际范围，非法值安全退化为 `ALL`；
4. **统计有效性框架（IMPLEMENTED_OFFLINE）**——排除 SYNTHETIC outcome，最小有效样本默认 30；命中率使用
   Wilson 95% 区间，均值公开 95% 区间；可配置往返成本默认 10 bps，并与相同锚点的买入持有净收益比较；
   仅当当前/上一等长窗口均达到样本门槛时评估均值漂移，默认阈值 20 bps；
5. 风险越界阈值目前是展示层硬编码 2.0%，按策略/symbol 配置化需先定义字段来源。

**剩余顺序**：真实样本统计结论仍等待 B1。风险阈值字段来源未定义前不做展示层参数搬运，也不把离线测试的
`READY` 冒充真实策略有效。

### B4. 回测 ↔ 模拟盘撮合口径统一

- **2026-07-26 调研修正**：原表述"两套独立实现"**不成立**——`PaperTradingEngine` 是 `BacktestTradingEngine` 的薄封装（类注释明示 fills/fees/slippage 全部走回测引擎，"avoid a second matching implementation"），撮合口径由构造统一。
- **残余风险收窄为封装层**：`PaperTradingEngine.onBar` 的重复/陈旧 bar 保护、信号归一化不得使同序列产生与直喂内核不同的撮合结果。
- **做法**：一个封装透明性契约测试（同 bar+信号序列走两条路径断言 trades/equity/fees 一致，含滑点/手续费非零与重复 bar 场景）。该契约测试已经落地。

### B5. 模型重训自动闭环

- **现状（IMPLEMENTED_OFFLINE + RUNTIME_PENDING）**：outcome 回算、真实离线训练脚本、物理注册表、审计和发布闸门已具备；现已补齐默认关闭、ADMIN/OPS 人工触发的受控训练与只读 shadow 执行。训练固定使用 `tools/model/train_signal_model.py --source clickhouse --no-fallback-synthetic`，验证真实数据集、样本量、可复现窗口、artifact/hash 与 scorecard 后仅登记 `CANDIDATE`。shadow 在同一 `ads_feature_snapshot_1m` 窗口执行 baseline/candidate 比较，只写不可变审计，绝不写信号路由、预警、模拟盘或发布状态。2026-07-29 删除的伪闭环不得恢复。
- **安全边界**：没有自动训练调度、自动审批、自动 promotion 或 score 触发激活；唯一晋升路径仍是人工 `APPROVED → ACTIVE`。synthetic/bootstrap、样本不足、路径逃逸、hash/scorecard 不符、超时或非零退出均失败关闭，不创建可晋升版本。
- **运行时后续**：真实 5,000+ 标签、ClickHouse/ONNX/Python 资源、MySQL 迁移、真实候选 artifact、长期 shadow 指标与人工审批仍待验收；不得因离线测试通过而将其表述为真实训练闭环。

### B6. 评测有效性对齐

- **当前状态**：promptfoo provider 已改为与运行时相同的 OpenAI-compatible `LLM_PRIMARY_*` 配置，并有防回潮测试；静态配置失配已关闭。
- **剩余**：真实凭据下重跑 L3 抽样；持续分别统计模型合规输出率、模板降级率、超时率、引用拒绝率（四率分开，不把降级记成功）。

### B7. 多副本真实验证（分布式声明的兑现）

- **静态部署缺口（IMPLEMENTED_OFFLINE）**：Python sidecar 已补 Deployment/ClusterIP Service/PDB，使用非 root、
  只读根文件系统、资源限额、鉴权 `/ready` 与公开 `/health` 探针；API→sidecar、sidecar→Java/Redis/Postgres/
  ClickHouse/外部 HTTPS 的最小 NetworkPolicy 已闭环，dev/stage/prod 镜像与副本覆盖已登记。Java 的
  `COGNITION_PY_BASE_URL` 现在在 K8s 中有真实 Service 承接。
- **真实多副本剩余**：api-service 的分布式锁、collector leader 租约+fencing 仍未在 kind/minikube 验证；
  stage 的 API/前端 HPA 已覆盖 2 副本目标，不再与 replica 声明冲突。`POSTGRES_HOST_AUTH_METHOD=trust` 仅存在本地 compose，
  新增生产数据库资源时必须机器校验禁用 trust。
- **做法**：本地 kind/minikube 起 2 副本 api-service + 2 副本 collector → 验证：定时任务不重复执行（锁生效）、非 leader collector 不写 Kafka（fencing 生效）、leader kill 后 30s 内接管；同时验证 sidecar 转发与 readiness。
- **验收**：双副本运行 24h，Kafka 无重复消息，调度审计无双跑记录。

### B8. Redis 模板迁移收尾 + key 治理

- **key 治理（IMPLEMENTED_OFFLINE）**：collector/API 共享的 market source/fusion、DQ 汇总、source-health 与
  last-seen key 已收口到 `crypto-common.RedisKeys`，生产源码硬编码回潮由架构测试阻断。构建器统一校验空值并
  规范化 source 大小写，生产者和消费者同时迁移，不改变 key 文本或 TTL。
- **market/fusion/DQ 值契约（IMPLEMENTED_OFFLINE）**：跨 collector/API/Flink 的行情对象固定为无类型元数据的
  JSON 字符串，价格、DQ 和时间戳固定为普通十进制/整数字符串；生产者和消费者均使用 `StringRedisTemplate`
  或 Jedis 原始字符串。此项同时修复偏离热信号由 Flink/Jedis 写入 `timestamp|sigma`、融合引擎却按 Jackson
  对象读取而始终降级的问题。旧对象值由 2～5 分钟 TTL 自然过期，不引入长期双读。
- **运行监控值契约（IMPLEMENTED_OFFLINE）**：collector Kafka 统计和 source last-seen 已改为普通字符串，
  collector 的对象模板及专用配置已删除；Kafka/Flink/ClickHouse/throughput 的跨模块 key 由 `RedisKeys`
  统一。API 不再读取从未有生产者的 Flink 全局速率/时间键，而是通过有界 `SCAN` + `MGET` 汇总 120 秒内
  新鲜 subtask 分桶；60 秒吞吐历史也按秒汇总各 subtask，修复长期显示 0 和可用性恒 false 的错误。
- **API 内部值族（IMPLEMENTED_OFFLINE）**：价格短缓存、OKX 回退、策略冷却、模型门控当前态/审计均已改为
  显式 JSON 或普通字符串，并由 `RedisKeys` 构建；API 的 GenericJackson 对象模板 Bean 已删除。
- **收口结果**：生产 Java 源码已无 `RedisTemplate<String,Object>` 与
  `GenericJackson2JsonRedisSerializer`；架构测试阻断回潮。B8 离线开发项完成，旧值均依赖短 TTL 自然退出，
  不保留双读兼容层；真实 Redis 升级窗口只需确认 TTL 已覆盖。

### B9. WebSocket 投递语义（按需）

- **现状**：`DqBroadcastResult` 只能反映本地方法调用成功，不能证明客户端一定收到消息；如需端到端 delivery 语义，应单独设计 ack/metrics。
- **判断**：单人使用场景下**优先级低**；若 A3（外送渠道）落地，关键告警的可达性由外送渠道兜底，WS 投递语义可长期搁置。列在此处防止将来误以为"广播成功=用户看到"。

### B10. e2e 扩容

- **现状（PARTIAL）**：Playwright 已覆盖“告警 → Why → 独立智能研判工作台”，并验证 Why Drawer Teleport、
  工作台不产生页面级滚动且输入区始终位于视口内；真实 Sidecar/LLM 质量仍不在 mock e2e 范围内。
  四个受保护主题 spec 已统一隔离 SockJS/STOMP 与 `/ws/info`；CI 仍只跑 dashboard/market 两个 core，
  `execution-workbenches-theme` 只是依次访问回测和模拟盘，不是“回测 → 模拟盘”的连续旅程。
- **做法**：先统一受保护页无后端 browser mock 并恢复根治理门禁；再补真正的策略验证动线，按耗时和稳定性
  把 10 个 spec 分为 PR core 与定期 full，而不是未经测量直接把全部浏览器用例塞入每次提交。

### B11. 遗留双写收敛

- **现状（PARTIAL + RUNTIME_PENDING）**：`kline_data`/`trade_details`（遗留表）与 `dws_kline_1m`/`ods_trade_raw`（分层表）并行双写；
  `KlineAggregationJob` 同时挂两个 K 线 sink，`TradeClickHouseSink` 先写 ODS、再 best-effort 写 legacy。市场主路径已 canonical-first，
  但 `HistoryBackfillJob`、内部 cognition、回测、回放、元数据和监控仍有 legacy 读方，尚未满足停写前提。现已完成 source-derived
  reader/writer 清单、K线/逐笔成交的不同等价合同及 static gate，详见 [`b11-legacy-dual-write-migration-design.md`](b11-legacy-dual-write-migration-design.md)。
- **做法**：建立读方清单 → 每个 reader 用相同时间窗执行 legacy/canonical characterization 并报告差异 → 逐条迁移 → 观察无 legacy
  读取 → 停双写 → 最后设置 TTL。tick 回测只能在 `ods_trade_raw`/`dwd_trade_norm` 逐笔合同与回测一致性通过后迁移，绝不以 bars 替代。
  **放在 30 天期之后**：积累期内不动写路径，避免引入数据断层。

### B12. 工程卫生（小件打包）

- 2026-07-30 核验：master 领先 origin 80 提交——单点风险；是否 push 由仓库 owner 决定，文档不代替发布授权；
- 旧 chat 消息 grounded 三字段回填（报告遗留：需一次性迁移脚本+校验报告，非紧急）;
- Agent 反馈"人工备注"（报告遗留：需先定义脱敏/存储/检索边界，按需）;
- **已完成（2026-07-30）**：collector 负载档位已覆盖目标切换/提交及回滚切换/提交四类失败 characterization；
  修复 `CollectorLoadProfileMetrics` 未进入生产构造链的失联问题，并把最近结果接入
  `/collector/status` 与 ReleaseGate。成功应用或成功回滚恢复一致态，回滚失败保持硬阻断，不采用会让
  不一致自动过期的时间窗口。前端运行总览随独立前端分支实施；外部告警在真实告警降噪策略确定后再接。

---

## 3. 当前执行顺序

1. 保持 A6、B5、B10 现有离线门禁，后续变更不得回退已完成的 Agent SSE、人工受控训练/read-only shadow 与关键无后端旅程合同。
2. 完成 Java、Python、前端、数据/部署和跨运行时契约的全仓审查；只修复仍可离线复现的具体缺陷，并同步当前文档和质量证据。
3. 前端 P0–P4 的既定信息架构、动效和决策旅程已经落地；后续仅按真实用户反馈和运行数据继续优化，不再把 P4 记录为未启动。
4. 后置真实凭据 smoke、完整栈、多副本、30 天连续运行、真实训练闭环和 B11 legacy 停写；A6 的真实 PostgreSQL/LLM/代理缓冲、背压、timeout 与浏览器断连传播同属运行时验收。

排序逻辑：当前以开发完整性优先，但静态测试不能替代真实结论。依赖真实样本的质量判断、模型晋升、
多副本声明和旧链路最终删除均保持后置；已经实现的 SSE 与前端 P4 不重复立项，WebSocket end-to-end ack 仍按 B9 保持 `RUNTIME_PENDING`，后续只处理明确的运行证据或回归缺陷。
