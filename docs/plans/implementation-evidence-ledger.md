# CryptoGuard 路线图实施证据台账

> 更新日期：2026-08-11
> 适用范围：[`roadmap.md`](roadmap.md) 中的 A1–A7、B1–B12。
> 目的：把“为什么做、如何约束、怎样离线验收、实现后怎样扩展审查、哪些结论仍需运行时证据”固定为同一实施包；本文件不替代架构事实或发布审批。

## 使用规则

1. 任何功能代码变更前，先为对应条目补全 **范围和非目标 → 当前事实 → 备选方案与取舍 → 失败模式/权限模型 → 数据与 API 合同 → RED 测试**；未完成这些内容不得把条目标为 `IMPLEMENTED_OFFLINE`。
2. 只有实现、GREEN 和扩展审查均有可复现证据时，才可使用 `IMPLEMENTED_OFFLINE`。离线测试不能证明真实交易所、真实 LLM、通知提供方、多副本接管或长期样本效果。
3. 每个实施包必须明确 `RUNTIME_PENDING`；它不是代码实现的卡点，也不得被写成真实运行已通过。
4. 任何停止双写、删除数据、启用实盘交易、自动模型晋升或外部发布，均须单独获得审批；本项目的 Agent 和模拟盘保持只读建议/仿真边界。
5. 根级 `tests/test_architecture_contract.py` 校验本台账中所有含 `IMPLEMENTED_OFFLINE` 状态的实施包都具备研究、实现/验收、扩展审查和运行时后续字段。

## 实施包模板

每一个新增或状态变化的条目都使用如下字段，避免用零散“已完成”描述替代证据：

- **状态**：`PLANNED`、`PARTIAL`、`IMPLEMENTED_OFFLINE`、`RUNTIME_PENDING` 或 `OPTIONAL`；组合状态须分别说明。
- **范围和非目标**：交付的能力及明确不做的能力。
- **当前事实与研究设计**：源码事实、备选方案、取舍和关键约束。
- **失败模式、权限与数据/API 合同**：失败关闭方式、所有权/认证、幂等与数据来源。
- **RED → 实现 → GREEN**：测试先决、主要实现和可复现的离线门禁。
- **扩展审查**：实现后额外覆盖的失败路径、跨运行时契约或受影响范围。
- **运行时后续**：不由离线证据推断的观察、准入条件或 `RUNTIME_PENDING` 清单。

---

## A1：深度流动性分析

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：消费完整 top-N 深度快照并产生一分钟流动性指标及限频告警；不重建增量订单簿，不默认启用深度采集。
- **当前事实与研究设计**：[`roadmap.md#A1`](roadmap.md#A1-深度流消费作业盘口流动性分析-最高优先) 选择快照聚合而非增量簿，以降低乱序/重放复杂度；自然键 `(exchange,std_symbol,window_start)` 与 `ReplacingMergeTree(processed_at)` 承接至少一次重放。
- **失败模式、权限与数据/API 合同**：无效深度事件在消费前过滤；阈值对及最小样本数失败关闭；每窗口最多一个告警，避免快照洪泛。总开关同时控制 collector、Flink、监控和 ReleaseGate。
- **RED → 实现 → GREEN**：`DepthLiquidityAggregateFunctionTest`、`DepthLiquidityAlertFunctionTest` 覆盖窗口指标、阈值和告警语义；对应定向测试与完整 Maven reactor 已通过。主要实现为 `DepthLiquidityJob`、`DepthLiquidityClickHouseSink` 与 `dws_depth_liquidity_1m`。
- **扩展审查**：[`planning implementation review §2`](../reviews/planning-implementation-review-2026-07-30.md#2-拓展与纵深追踪矩阵) 核验事件时间聚合、重放幂等、条件 ReleaseGate 和默认关闭边界。
- **运行时后续**：`RUNTIME_PENDING`：小流量真实盘口的新鲜度、checkpoint 恢复、告警送达和资源占用；未完成不阻断离线交付，也不构成真实效果结论。

## A2：资金费率与基差历史

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：收集并查询小时级观测费率/基差，支持告警、Agent 工具与 Market 只读趋势卡片；不把简单年化显示为收益承诺。
- **当前事实与研究设计**：[`roadmap.md#A2`](roadmap.md#A2-资金费率--基差历史管道) 采用 API 侧默认关闭的低频公共 REST 采集，而不是把低频事实伪装成行情流；UTC 小时自然键避免同一小时重复请求。
- **失败模式、权限与数据/API 合同**：来源身份、观测时间、结算间隔和数值均校验；无样本统一为 `NO_SAMPLE`，不得合成为零费率；`annualizedRate` 仅为非复利简单年化。
- **RED → 实现 → GREEN**：`FundingRateScheduler`、`FundingRateHistoryService`、`dws_funding_rate_1h`、`query_funding_rate` 与 Market 费率/基差卡片已实现；前端覆盖 OBSERVED、NO_SAMPLE、失败重试、费率/基差趋势、“非收益承诺”披露及切换 symbol 时旧请求不得覆盖新状态，全量 Maven 与 API/模型治理定向契约测试均通过。Agent 的 `query_orderbook_snapshot` 只暴露真实能力范围内的 latest canonical snapshot，拒绝历史 `ts`，避免把当前盘口误标为历史时点证据；OBSERVED/SYNTHETIC、档位和 liquidity 合同继续失败关闭。
- **扩展审查**：审查确认调度复用 `ScheduledJobCoordinator`、重放写入以 `(exchange,std_symbol,bucket_time)` 收敛、工具本地历史优先且仅在不可用时公开接口降级。
- **运行时后续**：`RUNTIME_PENDING`：30 天连续性、真实费率翻转告警、真实 Agent 趋势引用和真实数据密度下的前端趋势观察。

## A3：通知外送与摘要

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：按规则路由 CRITICAL 外送并生成非严重告警邮件摘要；不把单条 AlertBrief 称作日报，也不将外部提供方可达性当作离线结论。
- **当前事实与研究设计**：[`roadmap.md#A3`](roadmap.md#A3-告警通知外送渠道telegram--邮件) 选择稳定幂等键先入库、后外送，可对完整载荷重试；摘要按上一 UTC 日、租户和用户聚合。
- **失败模式、权限与数据/API 合同**：Telegram token/chat id 缺失时失败关闭；仅消费已送达站内通知和显式 EMAIL 规则；按 alertId 去重并携带 `Idempotency-Key`。
- **RED → 实现 → GREEN**：`AlertNotificationRoutingService`、`AlertNotificationDigestScheduler`、Telegram/邮件/Webhook 配置及 HTTP 契约/重试测试已存在；完整 Maven reactor 和 API 定向契约集通过。
- **扩展审查**：审查确认摘要包含严重度分布、Top 交易对、样例与截断语义，并验证调度经 `ScheduledJobCoordinator` 取得分布式所有权。
- **运行时后续**：`RUNTIME_PENDING`：受控 smoke 验证真实 Telegram、邮件/Webhook 提供方幂等、重试与到达时延；外部投递结果不得由 mock 推断。

## A4：模拟盘自动喂数

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：由服务端向启用账户推进实时 K 线，并产出仿真 KPI；不接受 ticker 回退，不执行真实交易，也不回放或重写历史回测。
- **当前事实与研究设计**：[`roadmap.md#A4`](roadmap.md#A4-模拟盘后端自动喂数) 选择 `ScheduledJobCoordinator`、单轮账户上限和账户+bar 时间戳幂等，避免无人值守时无 outcome 分母及补偿风暴。
- **失败模式、权限与数据/API 合同**：仅 `REALTIME_KLINE` 可喂入；陈旧/重复 bar 跳过；单账户异常隔离；持久化更新保留既有 tenant/user 所有权；trace ID 的 Java/前端格式兼容。
- **RED → 实现 → GREEN**：`PaperTradingAutoFeedScheduler`、`PaperTradingPersistenceService`、`PaperTradingDecisionTrace` 已实现；自动喂数、trace、持久化定向测试与完整 Maven reactor 已通过。
- **扩展审查**：审查覆盖调度锁、候选账户限流、数据源守卫、KPI outcome、失败隔离和无认证调度线程不得覆写账户归属。
- **运行时后续**：`RUNTIME_PENDING`：24 小时无人值守样本增长、多副本不双跑及真实实时 K 线可用性；B10 连续用户旅程已有 `IMPLEMENTED_OFFLINE` 离线证据，真实迁移、实时喂数和无人值守结果仍为 `RUNTIME_PENDING`。

## A5：案例索引与回标

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：在告警进入 RESOLVED/确认态后异步索引并回标 outcome；不以样本不足时的模板内容冒充历史召回。
- **当前事实与研究设计**：[`roadmap.md#A5`](roadmap.md#A5-案例库自动索引与回标) 复用现有 `index_event` 与 30m/2h 回标调度，而非建立重复案例存储权威。
- **失败模式、权限与数据/API 合同**：Why/resolve 路径按稳定事件标识幂等；异步索引失败隔离；召回输出包含库内样本量，防止空库产生虚假置信度。
- **RED → 实现 → GREEN**：`AlertCaseIndexService`、resolve/Why 接线与幂等测试已实现；全量 Maven reactor 与 API 定向契约集通过。
- **扩展审查**：审查确认 Sidecar 只拥有会话持久化，Java 仍拥有业务事实与案例库，避免跨运行时双重权威。
- **运行时后续**：`RUNTIME_PENDING`：真实 pgvector 写入、回标持续性、三位数样本后的检索质量及 grounded 引用率。

## A6：Agent 真 SSE

- **状态**：`IMPLEMENTED_OFFLINE + RUNTIME_PENDING`。
- **范围和非目标**：交付有序、可取消、已认证的 Agent **进度** SSE 与 JSON 兼容 fallback；不把 JWT 放进 URL/query，不新增写型工具，不重复实现 Agent/证据门禁，不承诺逐 token 模型输出、任意 event-token resume 或自动模型/交易动作。
- **当前事实与研究设计**：Python Sidecar 已独占 `AgentOrchestrator`、证据门禁、模板降级与会话持久化，Java 为已认证公开网关，Vue 的 access token 仅在内存。ADR-0005 比较并拒绝 `EventSource` URL-token、Java 第二套 Agent 和首帧后盲目 JSON 重放；采用 `fetch` header SSE、Python-primary 语义与稳定的 client `sessionId`/`requestId`。
- **失败模式、权限与数据/API 合同**：公开 `POST /api/cognition/chat/stream` 转发 Python `/api/cognition/agent/chat/stream`；JWT 仅在 `Authorization` header，网关才附加内部 token。协议固定 `session`、`step`、`delta`、`final`、`error`、`done`，envelope 为 `{version:1,sequence,event,payload}`，严格递增、64 KiB 上限、`done` 至多一次；当前 `delta` 是编排完成后的完整答案进度事件。Sidecar `cog_chat_turn` 以必填的 `(session_id, request_id)` 原子 claim：完成请求返回显式 `{schemaVersion:1,response:{...}}` 持久化 envelope，未知版本或损坏 payload 失败关闭；运行中返回 `409 chat_turn_in_progress`，失败/取消在同一事务中释放 `RUNNING` claim 并清理部分消息。PostgreSQL schema/index 初始化已移入 FastAPI lifespan，在开放流量前完成并失败启动；legacy `cog_chat_step` 在同一 advisory-lock 事务中保留顺序并入 message `steps` 后才删除旧表，orphan step 阻断启动。消息写入同时对 session 与对应 `RUNNING` turn 持有共享行锁，避免失败清理提交后再插入 orphan message。会话归属继续由 `userId` 隔离，跨用户返回不泄露存在性的 404。前端仅在连接建立前的明确 transport/header failure 且尚未消费任何协议帧时，使用同一 `sessionId`/`requestId` 回退 JSON；坏帧、sequence gap、未知事件或已经确认 session 后断流均失败关闭且不重放。
- **RED → 实现 → GREEN**：Python 路由/存储测试覆盖有序唯一终态、跨用户拒绝、versioned 完成结果复用及损坏/未知版本拒绝、turn 原子 claim/完成/失败清理、未开始 stream 的 cancellation-shielded 回收、lifespan eager migration 与启动失败关闭；本机非 PostgreSQL Sidecar suite 覆盖率 81%，真实 LLM golden set 保持跳过。CI 则显式启动 PostgreSQL 16、注入 `TEST_POSTGRES_DSN` 并执行完整 Sidecar suite，因此 11 项 PostgreSQL 并发/迁移集成测试属于可执行 CI 门禁，而不是未接线规划。Java 定向测试覆盖路由所有权、必填 requestId 转发/拒绝、SSE 字节代理、header 前 503、并发活动流准入上限、Sidecar `Accept`/内部 token/metrics 与 OpenAPI；`POST_STREAM` handshake 只记 `accepted`，body 完成、idle timeout、读失败、中断、关闭失败和下游断连另记唯一 terminal lifecycle timer。OpenAPI baseline 与 `API.md` 已同步 stream media type 与 `requestId`；前端 A6 定向测试覆盖认证 header、CRLF/multiline frame、序号间隙、重复/回退序号幂等忽略、缺失 `done`、error 终态及 fallback/no-replay；根治理测试通过。
- **扩展审查**：协议 ADR [`0005-agent-authenticated-sse.md`](../adr/0005-agent-authenticated-sse.md) 已记录取消、回滚、复核触发器与安全边界；三运行时共用 `_run_persisted_chat` / `AgentOrchestrator.run`，避免 JSON/SSE 证据或 fallback 漂移。前端现在严格拒绝未知 event、错误 envelope、sequence gap 或 done 后事件，并按协议幂等忽略重复/回退 sequence，不再把坏帧误当完成结果。Java 透明转发 Sidecar bytes，不解析/改写 Agent 内容，关闭 `InputStream` 向上游传播取消。
- **运行时后续**：`RUNTIME_PENDING`：真实 managed PostgreSQL qualification、真实 LLM 输出、反向代理缓冲、慢客户端背压、浏览器断连到 Sidecar 取消传播，以及受控真实 smoke。专用 `cognition.py.stream-idle-timeout-ms=180000`、Servlet async 240000ms 与 per-user `CognitionStreamAdmissionGuard` 已形成离线 timeout/容量合同；真实代理、长流和并发阈值仍需在目标环境验证，不能由 mock 外推。

## A7：suspect 事件消费闭环

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：提供 DQ suspect 只读查询与工作台闭环；不为小数据量新增独立 Flink 消费者。
- **当前事实与研究设计**：[`roadmap.md#A7`](roadmap.md#A7-suspect-事件消费闭环小件) 选择 ClickHouse 查询、来源聚合和去重，而非扩宽流处理组件。
- **失败模式、权限与数据/API 合同**：查询参数规范化，独立失败/空态可解释；公开 `/api/monitor/dq/suspect` 与 API.md/OpenAPI 同步，避免前端自行拼装 DQ 结论。
- **RED → 实现 → GREEN**：common `DqSuspectEvent`、ClickHouse 查询、公开 API、DQ 工作台和契约测试已实现；完整 Maven、API diff、前端 Vitest/build 均通过。
- **扩展审查**：审查覆盖来源聚合、去重、主数据源失败降级与前端不把异常空态显示为健康。
- **运行时后续**：`RUNTIME_PENDING`：真实数据量下查询延迟、重复率和保留周期观察。

## B1：真实验收与 30 天连续运行

- **状态**：`RUNTIME_PENDING`。
- **范围和非目标**：以真实凭据/数据验证已实现路径；不以模拟、fixture 或离线构建替代真实效果结论。
- **当前事实与研究设计**：[`roadmap.md#B1`](roadmap.md#B1-运行验收欠账--30-天连续运行-一切纵深的前置) 已有 Sidecar 语义 outcome 指标与 ReleaseGate，用于区分成功、禁用、失败、非法响应和确定性降级。
- **失败模式、权限与数据/API 合同**：受控 smoke 必须覆盖成功、超时、无效结构和 Java 降级；各能力保留语义 outcome，禁止将 fallback 计为调用成功。
- **RED → 实现 → GREEN**：不将此运行时条目写成离线 GREEN；现有离线门禁仅证明指标/闸门合同存在。
- **扩展审查**：运行前审查真实凭据范围、数据脱敏、回滚、告警和观测看板；每条路由独立记录结果。
- **运行时后续**：`RUNTIME_PENDING`：小范围真实栈 smoke 与 30 天的样本增长、Agent grounded 率、DQ 隔离率、三所恢复和模型漂移观察。

## B2：多维信任

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：将 DQ、滚动质量与跨源偏离共同反映到融合权重；不把 collector 内存断连状态伪装成跨运行时输入。
- **当前事实与研究设计**：[`roadmap.md#B2`](roadmap.md#B2-信任分多维化) 从三源中位价与 peer 共识归因偏离，尺度取 peer 标准差和 0.5% 相对价格底线的较大者，取代不可达的默认 3σ 方案。
- **失败模式、权限与数据/API 合同**：`DqSuspectEvent` 上移到 common；Redis 热信号有事件时间/TTL；陈旧、未来和非法信号失败开放；无偏离时 trust 因子严格为 1，旧行为不漂移。
- **RED → 实现 → GREEN**：`CrossSourceValidator`、`TrustScoreRollingJob`、`FusionPriceEngine`、`RedisKeys` 与算法测试已实现；全量 Maven reactor 通过。
- **扩展审查**：审查确认断连源已无当前报价且覆盖率独立影响 confidence，避免将断连重复处罚为 per-quote trust。
- **运行时后续**：`RUNTIME_PENDING`：历史回放验证偏离期权重和融合价变化，以及连续三源真实观测。

## B3：决策质量分布

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：按来源与 horizon 提供质量分布和统计有效性；不将 synthetic outcome 计入有效样本，也不在字段来源未定义时伪造风险阈值配置。
- **当前事实与研究设计**：[`roadmap.md#B3`](roadmap.md#B3-决策质量从闭合率到质量分布) 使用独立 horizon fact 防止兼容 fact 覆盖历史窗口，并选择 Wilson 区间、95% 区间、成本后收益和买入持有基线。
- **失败模式、权限与数据/API 合同**：服务端过滤器统一作用于总体、来源和 horizon；非法值退化为 `ALL`；最小有效样本为 30，窗口均未达门槛时不判定均值漂移。
- **RED → 实现 → GREEN**：`DecisionQualityHorizonKpiQuery`、horizon fact、成对窗口、Wilson 与成本收益测试已实现；全量 Maven reactor、根架构契约通过。
- **扩展审查**：审查覆盖 trace normalization、四类来源、outcome provenance、数据库视图顺序和不把统计 `READY` 冒充策略有效。
- **运行时后续**：`RUNTIME_PENDING`：真实有效样本的置信区间结论；按 strategy/symbol 的风险阈值字段需先完成数据建模。

## B4：回测与模拟盘撮合口径

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：证明相同 bar/信号序列在回测与模拟盘产生一致撮合；不对历史数据完整性作离线外推。
- **当前事实与研究设计**：[`roadmap.md#B4`](roadmap.md#B4-回测--模拟盘撮合口径统一) 调研纠正了“两套独立实现”的误判：`PaperTradingEngine` 是 `BacktestTradingEngine` 的薄封装，应以封装透明性而非重写内核解决风险。
- **失败模式、权限与数据/API 合同**：模拟盘封装拦截重复/陈旧 bar，但不得改变相同序列的 fills、fees、slippage、trades 或 equity。
- **RED → 实现 → GREEN**：透明性契约测试覆盖非零滑点/手续费与重复 bar；完整 Maven reactor 和 A4 定向测试通过。
- **扩展审查**：审查将风险限定在封装层，并核验自动喂数只接受 `REALTIME_KLINE` 与 trace 统一性。
- **运行时后续**：`RUNTIME_PENDING`：真实历史行情质量、实际缺口和延迟不在该离线一致性结论内。

## B5：受控模型训练与影子验证

- **状态**：`IMPLEMENTED_OFFLINE + RUNTIME_PENDING`。
- **范围和非目标**：已实现人工显式触发的固定 ClickHouse 训练、候选注册和同一特征快照的只读 baseline/candidate ONNX 比较；不恢复已删除的伪闭环，不自动调度、审批、晋升或激活，不允许 synthetic/bootstrap 数据产出可晋升版本，也不写模型信号、active routing、预警、模拟盘或发布状态。
- **当前事实与研究设计**：复用物理注册表、审计、可信操作者与 `TRAINED/CANDIDATE → APPROVED → ACTIVE` 受限转换。`ModelTrainingGovernanceService` 只接受 allowlist 训练参数，固定调用 `tools/model/train_signal_model.py --source clickhouse --no-fallback-synthetic`；`ReadOnlyShadowComparisonExecutor` 只读 `ads_feature_snapshot_1m` 和经 hash 复核的候选 ONNX 产物，使用运行时同一 `SignalFeaturePreprocessor` 与 baseline weights 得到聚合比较审计。
- **失败模式、权限与数据/API 合同**：训练默认禁用；`ADMIN/OPS` 才可读写 `/api/analysis/model/training/**`，操作者来自认证上下文而非请求体。训练 run 记录受限请求、DB-time lease/lifecycle deadline、数据集快照、样本数、artifact/hash、scorecard、状态与失败分类；未知/合成数据、样本不足、时间窗不可复现、路径逃逸、hash/scorecard 异常、进程超时或非零退出均失败关闭且不得注册候选。候选注册与 run 完成在同一短事务；registry/audit 回滚后 run 显式收口为 `TRAINING_REGISTRATION_FAILED`，失败路径递归删除该 run 的受控 artifact 目录且把 cleanup failure 分类写入终态，而非把部分产物遗留为可复用候选。shadow 限定 31 天窗口、受控 symbols/timeframe/样本上限、受治理 baseline 版本与候选 hash；仅写 `model_shadow_comparisons` 审计。
- **RED → 实现 → GREEN**：定向 Maven 覆盖普通用户拒绝训练/影子入口、认证操作者派生、synthetic manifest 拒绝、hash mismatch、进程 timeout、candidate-only 注册、registry mutation 与 required audit 失败关闭、无有效候选拒绝、成功 shadow 仅写不可变审计，以及 heartbeat renewal exception→local expiry、zero-row authoritative loss、terminal close 停止续租；注册失败显式终态与 artifact 清理也有回归测试。MySQL integration 源码增加 DB-time budget、stale-token renewal、terminal renewal rejection 语义测试并已编译；实际执行仍依赖 Docker/Testcontainers。完整 Maven reactor 本轮 `856` 项通过。根部署合同固定训练默认关闭、300s lifecycle、SSE 180s idle/240s async servlet budget 和 JVM `-Xmx1280m`（为同 cgroup Python/native 留出 2Gi limit 内余量）；模型验证器返回 PASS。Docker daemon 不可用，API image build、真实 MySQL mapper semantics 与 packaged trainer smoke 未在本地执行。
- **扩展审查**：执行器使用 `ProcessBuilder(List<String>)`、固定入口、受控相对 artifact root、timeout 和截断日志；影子执行器没有注入/调用 paper-trading、alert、active routing、发布或 registry transition 依赖。Analysis OpenAPI baseline 与 `API.md` 已同步四个管理路径。
- **运行时后续**：`RUNTIME_PENDING`：真实 5,000+ 标签、真实 ClickHouse 连接与查询资源 profile、完整 Python/ONNX trainer runtime、真实 MySQL mapper/DB-time 并发 fencing、真实候选 artifact、长时间 shadow 指标、三副本准入/RWX 可见性、同步训练 POST 的 ingress/client-disconnect 行为、迁移期间训练保持关闭及人工 `APPROVED → ACTIVE` 验收。Docker daemon 不可用，上述未执行项不得由静态合同或 verifier PASS 推断；不得开启自动晋升。

## B6：评测与运行时对齐

- **状态**：`IMPLEMENTED_OFFLINE + RUNTIME_PENDING`。
- **范围和非目标**：使离线评测使用与运行时相同的 LLM 主配置；不把 promptfoo 通过视为真实模型质量。
- **当前事实与研究设计**：[`roadmap.md#B6`](roadmap.md#B6-评测有效性对齐) 统一 `LLM_PRIMARY_*` OpenAI-compatible 配置，防止评测走与生产不同的 provider。
- **失败模式、权限与数据/API 合同**：防回潮测试阻断旧配置；合规输出、模板降级、超时和引用拒绝必须分别计量，不可合并成单一成功率。
- **RED → 实现 → GREEN**：promptfoo 配置与防回退测试已实现；完整 Maven、Python pytest/Ruff 与根治理门禁通过。
- **扩展审查**：审查确认 Java 直连 LLM 和分散 HTTP 已移除，能力经受控 Sidecar 出站边界调用。
- **运行时后续**：`RUNTIME_PENDING`：真实凭据的 L3 抽样与四率持续观测。

## B7：多副本部署与验证

- **状态**：`IMPLEMENTED_OFFLINE + RUNTIME_PENDING`。静态生产/Stage 实现、严格 schema 门禁与跨文件契约已完成；真实 PowerShell/kubectl 行为和目标集群证据保持运行时待验。
- **范围和非目标**：提供 Sidecar/API/collector/前端多副本静态配置、不可变生产发布物化、受限网络和迁移前置 Job；不将 HPA YAML、副本数声明、client dry-run、fake kubectl 或 CI 配置等同于目标集群接管已验证。
- **当前事实与研究设计**：[`roadmap.md#B7`](roadmap.md#B7-多副本真实验证分布式声明的兑现) 以 Sidecar Deployment、ClusterIP、PDB、NetworkPolicy、环境覆盖和 HPA 形成静态就绪面。Argo 只读取 `deploy/releases/prod` 的已提交 bundle，prod overlay 只是输入模板；readiness 将五个 workload/container 精确绑定到五个 OCI digest，并要求 `crypto-api`、`crypto-collector`、`crypto-frontend` 的完整 HPA 集及 Deployment replicas 位于 min/max 范围。Stage 使用 prod Spring profile、删除内置 Secret、使用独立 digest 和生产相似网络/存储占位符。Stage/prod 不内置有状态平台依赖；ClickHouse、Redis、Kafka、PostgreSQL 必须显式注入 managed DNS endpoint 和 `/16`–`/32` egress CIDR，NetworkPolicy 只开放各自固定 TLS 端口（8443/6380/9093/5432）。Java 与 Sidecar 同步启用 ClickHouse HTTPS、Redis TLS、Kafka SSL 与 PostgreSQL `verify-full`；凭据和私有 CA 信任材料仍由 Secret 流程管理。Stage 另有 `Test-K8sStageReadiness.ps1`，只把显式非敏感输入渲染到 `deploy/reports` 并执行 strict client validation，禁止直接 apply 未解析 overlay。DNS egress 精确限定到 `kube-system` 中带 `k8s-app=kube-dns` 的 resolver pod，不再允许任意目的地址的 53 端口。
- **失败模式、权限与数据/API 合同**：Sidecar 非 root、只读根文件系统、资源限额，`/ready` 鉴权、`/health` 公开。API 与 Flyway JDBC URL 必须无内嵌凭据、各自且仅有一个 `sslMode=VERIFY_IDENTITY`，包含合法 DNS hostname/TCP port，并指向同一 host/port/database；外部 MySQL egress 只接受 network-aligned `/16`–`/32` IPv4 CIDR。Ingress 必须提供非占位小写 DNS，模型 artifact PVC 必须提供明确批准的 RWX StorageClass。collector 只获得 API pod:8080、Redis/Kafka 和必要交易所 443/8443/9443 出站；Java Sidecar 回调使用 Service 端口 `http://crypto-api`。Secret 不进入 bundle，生产 token 轮换继续由单写者、三阶段 overlap、CAS、awaited rollout 与七天退役窗口约束。
- **RED → 实现 → GREEN**：根契约覆盖 exact image/HPA、JDBC parity 与 hostname/port、MySQL 及 ClickHouse/Redis/Kafka/PostgreSQL `/16`–`/32` network-aligned CIDR、managed endpoint placeholder replacement、Ingress/RWX、Stage Secret 删除与 digest、NetworkPolicy 和迁移 Job securityContext；fake-kubectl 行为覆盖缺 HPA、replica 越界、digest 交换、非法 hostname/port/octet/prefix、host bits 非零、临时文件 dry-run 失败不得覆盖既有 bundle及成功物化字节一致性。离线 discovery 现在提供摘要冻结的 Kubernetes v1.33.3 OpenAPI v2 schema；prod/stage 均以 `--validate=strict` 验证，并先证明未知字段负例会被拒绝。本机 PowerShell 行为仍因无 `pwsh` 跳过，故 Windows CI 的实际 PowerShell/kubectl 行为保持 `RUNTIME_PENDING`，不能由静态合同外推。
- **扩展审查**：物化流程对同目录临时文件重新读取、UTF-8 严格解码、SHA-256 对比并执行 client dry-run，之后原子替换，再次读取持久文件并核对哈希；完整门禁还绑定专用远端 release tag、最终 commit 和 committed bundle。独立复核确认 ARM64 base、hosted runner discovery/OpenAPI strict validation、未知字段负例、IPv4 CIDR/DB port、DNS egress、migration bytes freeze、专用 migration principal 和大小写敏感 exact definer 等源码缺口均已修复，最终聚焦审查无剩余 finding。迁移 Job、HPA、PDB、Ingress、Service 端口、collector egress、外部数据库 egress、Secret 排除和 Argo source 已纳入同一跨文件契约。
- **运行时后续**：`RUNTIME_PENDING`：目标集群 admission/RBAC、NetworkPolicy 实际流量、RWX StorageClass/PVC 绑定、DNS/TLS、镜像拉取与目标架构、多副本 24 小时、调度不双跑、collector fencing、leader kill 接管、Sidecar readiness、Kafka 无重复消息、Secret controller/Argo 交接、API server-side dry-run 时间戳及 old/new token 真实请求探针。上述真实环境证据不得由静态合同、fake kubectl 或 client dry-run外推。

## B8：Redis key 与值契约治理

- **状态**：`IMPLEMENTED_OFFLINE`。
- **范围和非目标**：统一跨模块 key 与字符串/显式 JSON 值格式；不保留长期双读兼容，不改变既有 key 文本或 TTL。
- **当前事实与研究设计**：[`roadmap.md#B8`](roadmap.md#B8-redis-模板迁移收尾--key-治理) 以 `crypto-common.RedisKeys` 收口生产者/消费者，选择短 TTL 自然退出旧对象值而非长期保留双语义。
- **失败模式、权限与数据/API 合同**：市场、融合、DQ、source-health、last-seen、Kafka/Flink/ClickHouse/throughput 均为普通字符串或无类型 JSON；构建器校验空值并规范 source 大小写。
- **RED → 实现 → GREEN**：`RedisKeys`、值契约和架构反回潮测试已实现，生产 Java 源码无 `RedisTemplate<String,Object>` 或 `GenericJackson2JsonRedisSerializer`；完整 Maven/根治理通过。
- **扩展审查**：审查核验 DQ 偏离热信号 `timestamp|sigma` 的生产/消费一致性，并修复 API 读取不存在的 Flink 全局键导致长期 0/false 的问题。
- **运行时后续**：`RUNTIME_PENDING`：真实 Redis 升级窗口确认短 TTL 已完全覆盖旧值。

## B9：WebSocket 投递确认

- **状态**：`OPTIONAL`。
- **范围和非目标**：只有明确需要端到端可达性时才设计 ack/metrics；不把本地广播调用成功写成客户端已收到。
- **当前事实与研究设计**：[`roadmap.md#B9`](roadmap.md#B9-websocket-投递语义按需) 当前 `DqBroadcastResult` 仅代表本地方法调用结果，A3 外送可承担关键告警可达性兜底。
- **失败模式、权限与数据/API 合同**：若启动，必须定义认证会话、ACK 超时、重复投递、客户端断连、服务端指标和隐私最小化。
- **RED → 实现 → GREEN**：未触发，不建立空壳 endpoint 或伪指标。
- **扩展审查**：需先证明单人场景的业务收益超过协议复杂度。
- **运行时后续**：触发后才定义真实端到端投递验收。

## B10：回测到模拟盘连续旅程

- **状态**：`IMPLEMENTED_OFFLINE + RUNTIME_PENDING`。
- **范围和非目标**：补全“已持久化回测 → 服务端创建实时模拟盘 → 展示来源和仅模拟披露”的连续旅程；不让浏览器上传完整结果/交易明细，不发起真实交易。
- **当前事实与研究设计**：原回测/模拟盘 spec 曾仅依次访问页面；现已按 [`b10-backtest-paper-trading-design.md`](b10-backtest-paper-trading-design.md) 补成 backend-free 连续旅程，以受权 backtest run ID 为唯一输入，由服务端复制规范化参数与数据版本，浏览器不上传结果、交易明细或策略参数。
- **失败模式、权限与数据/API 合同**：`POST /api/backtests/runs/{runId}/paper-trading-account` 没有请求体，只接受当前调用者可访问、`SUCCESS` 且真实持久化的 run；服务端拒绝内存缓存/浏览器参数作为来源。账户从干净 `REALTIME` 状态开始，不复制 trades、equity、positions 或结果；浏览器仅使用 `accountId` 跳转。来源版本仅以安全披露字段返回；`source_owner_key` 将用户/系统归属归一化并与 run ID 组成唯一约束，重复或并发请求复用同一账户。所有披露固定为“仅模拟；历史回测不代表未来表现；不会发送真实交易指令。”
- **RED → 实现 → GREEN**：`BacktestRunPersistenceServiceTest` 覆盖成功持久化、非成功/不存在来源拒绝；`PaperTradingServiceTest` 覆盖可信参数复制、空历史状态、已有账户复用与唯一键竞争后复用；`PaperTradingPersistenceServiceTest` 覆盖来源审计字段与事务声明；`BacktestRunControllerIntegrationTest` 覆盖合法 ID 与格式拒绝；`BacktestsOpenApiContractTest` 与 API baseline 覆盖新端点/响应字段。完整 Maven reactor 退出码为 0；前端 lint/format、382 项 Vitest、Vite build、Playwright core 19 项和 critical journeys 6 项均通过，其中回测→模拟盘旅程断言 POST 无 browser-controlled payload、URL 仅含 `accountId`。
- **扩展审查**：复核更新快照不会抹除来源审计链，数据库 `source_owner_key` 使 `user_id IS NULL` 的系统账户仍可被并发唯一约束覆盖，唯一键竞争只会返回已创建账户。OpenAPI baseline/API.md、MySQL 幂等迁移和 root governance/API-doc contracts 已同步；根治理测试与 `git diff --check` 通过。
- **运行时后续**：`RUNTIME_PENDING`：真实 MySQL 升级需执行来源字段/索引迁移并确认无历史重复来源；真实实时 K 线喂数、无数据解释和无人值守 outcome 样本由 A4/B1 单独验收。

## B11：legacy 双写收敛

- **状态**：`PARTIAL + RUNTIME_PENDING`。
- **范围和非目标**：已交付 source-derived legacy reader/writer 清单、K线/逐笔成交 characterization 合同和防回潮 static gate；不切换 reader、不停双写、不改 TTL、不删表/归档，也不将 bar 伪装为 tick。
- **当前事实与研究设计**：完整清单和语义取舍见 [`b11-legacy-dual-write-migration-design.md`](b11-legacy-dual-write-migration-design.md)。`KlineAggregationJob` 仍同时挂接 legacy `ClickHouseSink` 与 canonical `DwsKlineClickHouseSink`；`TradeClickHouseSink` 先写 `ods_trade_raw`，再 best-effort 写 `trade_details`。K线 repository 已有 canonical-first/fallback 接缝，但 metadata、internal cognition、replay/backfill、监控及 TRADE/tick 回测仍有 legacy 依赖。ODS raw 的重复是审计事实，去重语义只可由 `dwd_trade_norm` 经过明确 `FINAL`/group-by 口径提供。
- **失败模式、权限与数据/API 合同**：K线对比按 normalized symbol、allowlisted interval、UTC `[start,end]`、逻辑键、OHLCV/trades、排序、空窗、duplicate/late data、耗时和 fallback reason 进行；不得比较物理裸行数。tick 对比固定 legacy `(symbol,event_time,trade_id)` 与 canonical `(std_symbol,event_time,exchange,trade_id)` 映射，明确 side/amount 映射、同秒 tie-breaker 和 ODS/DWD 重复语义；任何未知 interval、路径逃逸、duplicate key、无稳定 tick 次序或 query failure 都禁止 reader 切换。
- **RED → 实现 → GREEN**：新增 `tests/test_legacy_dual_write_contract.py`，对清单完整性、legacy/canonical sink pairing、canonical schema、逐笔不得以 DWS bar 替代、destructive 禁止项和运行时边界进行 source-level 验证。执行 `python3 -m pytest tests/test_legacy_dual_write_contract.py -q`；这只证明设计与源码仍同步，不能证明 ClickHouse 数据值已经相等。
- **扩展审查**：审查确认现有 K线 canonical query 仍在 canonical 不可用时才 fallback legacy，`HistoryBackfillJob` 不得反向污染旧表，且监控/ReleaseGate/lineage 在 writer 收敛前继续并列观察两层。每一个实际 reader 迁移仍需追加 Kline repository、backtest/replay、Flink、schema 和监控定向测试。
- **运行时后续**：`RUNTIME_PENDING`：至少 30 天真实窗口的 logical-key 覆盖、OHLCV/trades 差异、query latency/fallback、replay/late-event、backfill 恢复和 tick fills/fees/slippage/equity parity。仅在无意外 legacy reads、阈值达标、恢复演练完成且获得单独批准后，才可另立 writer 停用/归档/TTL 实施包。

## B12：工程卫生

- **状态**：`IMPLEMENTED_OFFLINE + RUNTIME_PENDING`。A6 crash-safe turn lease、B5 distributed training lease、MySQL exact migration-definer ownership 与部署 strict validation/DNS egress 的非运行时债务已收敛并通过离线矩阵；余项均天然依赖真实工具、服务、数据或目标平台。
- **范围和非目标**：持续收敛跨模块结构债务、可复现门禁、迁移治理和文档边界；不以 Git ahead 数、源码文本断言、文档计数或尚未执行的 CI 配置替代发布授权与测试证据。
- **当前事实与研究设计**：[`roadmap.md#B12`](roadmap.md#B12-工程卫生小件打包) collector 负载档位失败 characterization、状态链路和 ReleaseGate 已完成；grounded 历史回填及人工备注仍需独立数据/脱敏方案。MySQL 由 Flyway 单一拥有 schema；`B20260810_99` 为冻结 cutover，新增 `V` 版本必须严格大于 `20260810.99`，cutover baseline 与全部已发布 pre-cutover `V` 的 SHA-256 字节同时冻结。新增 `V20260811` 以独立 schema-scoped migration principal 的 `CURRENT_USER` 重建持久 view/cleanup procedures，清除 legacy root definer；cleanup 参数对 null/零/负数 fail-closed。Compose principal one-shot 用 admin credential 轮换 dedicated migrator 与 application principal，Flyway 不再使用 root。Readiness 接受不低于 `20260811` 的 forward-compatible 迁移头，但同时直接核验 generated-column expression、完整唯一索引形状、view/routine 数量、`SQL SECURITY DEFINER`，并把非敏感的 expected migration definer（`<user>@<managed-account-host>`）精确绑定到三个对象 owner；migration password 不进入 API runtime。迁移 image 改用已核验同时包含 linux/amd64 与 linux/arm64 的 `flyway/flyway:13.2.0-alpine` OCI index digest，Testcontainers 固定 MySQL 8.0.46 index digest；CI 通过独立 schema-scoped DDL principal 以 UID/GID 10001、只读根、受限 `/tmp`、drop ALL、no-new-privileges 执行真实 `migrate`/`validate`，并生成精确双平台 OCI layout。
- **失败模式、权限与数据/API 合同**：成功应用/成功回滚恢复一致态，回滚失败硬阻断；禁止让不一致因时间窗口自动过期。禁止自动 Flyway repair、baselineOnMigrate 或低于 cutover 的新 migration。clean/adopted parity 包含 view/routine/trigger/event 的 `DEFINER`、routine 定义与参数；cleanup procedure 保持 `SQL SECURITY DEFINER`，使用仅 EXECUTE principal 验证效果并确认直接 DELETE 被拒绝。Kubernetes 迁移 Job 使用独立 DDL Secret、非 root/只读根和最小 capability；这不替代平台侧 principal、TLS 与 admission 验证。
- **RED → 实现 → GREEN**：root pytest、Maven、Python、前端、API diff、model verifier、source-convention 与 hygiene 门禁均已执行。最新完整 Maven reactor 为 `1363 tests, 0 failures, 0 errors, 0 skipped`；根治理为 `119 passed, 33 skipped`，其中 33 项全部因本机无 `pwsh`；Sidecar 非 PostgreSQL套件 coverage 81%、SDK 8 项、前端 81 files/399 tests、生产 build、Playwright core 19 项与 critical journeys 6 项、六组 OpenAPI scoped diff、严格 model verifier 均通过。`MysqlMigrationIntegrationTest` 已编译且包含 exact binary definer/DB-time/fencing 断言；实际 Testcontainers、Windows PowerShell/kubectl 和 Docker/Buildx 仍保留为运行时证据，不由离线结果推断。
- **扩展审查**：CI 对 OCI layout 递归解析 descriptors，并要求平台集合精确为 `{linux/amd64, linux/arm64}`；clean/adopted schema parity 覆盖 tables/columns/indexes/views/table+key+referential+check constraints/triggers/events/routines/parameters，且 migration principal 无全局 `CREATE USER` 权限。发布前 secret/generated-artifact hygiene 已复核，无真实 `.env`、私钥、`settings.local.json`、生成 bundle、`target/dist/node_modules` 或 `uv.lock` 混入；推送仍需仓库 owner 显式授权。最终部署聚焦 reviewer 返回 `No findings`。
- **运行时后续**：`RUNTIME_PENDING`：发布并检查最终 registry OCI index、在两个目标架构运行同一 digest、TLS-enabled managed MySQL qualification、真实 MySQL/PostgreSQL integration、Windows PowerShell/pinned kubectl strict dry-run、Kubernetes admission/RBAC/NetworkPolicy/RWX/DNS、真实 ClickHouse/LLM/多副本与长期评测。生产 `manifests.yaml` 仍按设计只在真实 release digest/ref 准备并经人工 review 后物化和提交；当前不生成占位 bundle。除此之外无已知非运行时工程待办。
