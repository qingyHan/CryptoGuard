# Crypto 项目工程化深度评估与发展路线图

## 1. 项目现状总览（基于代码与配置）

### 1.1 架构成熟度
- 当前系统已具备较完整的「采集-传输-计算-存储-服务-可视化」链路：
  - 采集层：`crypto-collector` 使用 WebSocket 从 OKX 拉取交易流并写入 Kafka。
  - 计算层：`crypto-flink-jobs` 对交易流做 1 分钟 K 线聚合、异常检测、交易量分析。
  - 存储层：MySQL（策略/配置/预警记录）+ ClickHouse（时序交易与 K 线）+ Redis（缓存与监控指标）。
  - 服务层：`crypto-api-service` 提供市场、策略、回测、分析、监控接口。
  - 展示层：`crypto-frontend` 已有仪表盘、市场、预警、策略、分析、回测页面。

### 1.2 真实数据与大数据基础
- 已使用 OKX 实时 WebSocket 数据，且 ClickHouse 初始化脚本明确强调由 Flink 实时写入，不依赖样例数据。
- Flink 作业启用 Checkpoint，具备基础容错能力。
- 已有 TTL、分区、物化视图（分钟交易量）等数据工程设计。

### 1.3 关键短板（阻碍“工程级深度”）
1. **多交易所融合未落地**：README 规划了扩展交易所，但主链路实质仍为 OKX 单源。
2. **回测能力偏“演示级”**：指标与交易执行模型简化，参数与真实成交机制（滑点、手续费、撮合）脱节。
3. **前端可视化虽完整但不够“分析型”**：尚缺跨市场对比、因子归因、可解释性图层等。
4. **认证与多租户缺失**：后端 security 允许所有请求，个性化策略隔离无法成立。
5. **大数据能力未充分发挥**：尚无湖仓分层、离线特征库、统一指标层、数据质量体系。
6. **深度分析场景不足**：更多是指标计算与阈值预警，尚未形成预测、归因、推荐闭环。

## 2. 项目是否有“真正价值”的判断

### 2.1 结论
**有真实价值，且具备继续投入的基础。**

### 2.2 价值成立的原因
- **真实场景价值**：加密市场 7x24 高频波动，实时预警、策略回测、风险监控是真需求。
- **技术栈方向正确**：Kafka + Flink + ClickHouse + Redis + Spring + Vue 是典型实时分析架构。
- **已有可运行闭环**：从实时数据采集到前端展示已经打通，不是“概念 demo”。

### 2.3 价值边界与风险
- 当前更接近“技术验证+可用原型”，距离“可商用工程平台”还有安全、可靠性、治理、算法深度等明显差距。
- 如果不补齐认证、数据质量、策略评估严谨性，系统价值将停留在“看板型项目”。

## 3. 对你提出的 7 个方向的深度落地方案

---

## 3.1 接入多交易所，保证多数据源融合

### 目标
构建“交易所无关”的统一市场数据总线，实现多源一致性、容错与质量可观测。

### 工程方案
1. **采集层插件化**
   - 定义统一 `ExchangeConnector` 接口（订阅、重连、心跳、限流、签名）。
   - 适配器：OKX / Binance / Bybit / Coinbase（先 Spot，再 Futures）。
2. **统一事件模型（Canonical Schema）**
   - 标准化字段：`exchange`, `symbol`, `event_time`, `price`, `qty`, `trade_id`, `side`, `latency_ms`, `ingest_ts`。
   - 保留原始 payload（raw_json）用于追溯。
3. **符号标准化与映射中心**
   - 建立 `instrument_dim`（base/quote/交易所符号/最小精度/交易状态）。
4. **多源融合策略**
   - 同币种多源并行写入 ODS。
   - 计算“融合价格”（中位数/加权中值），并记录偏差与置信度。
5. **数据质量控制**
   - 实时校验：时间戳漂移、价格跳变阈值、重复交易 ID。
   - 质量分（DQ Score）驱动降权/熔断。

### 关键里程碑
- M1：Binance 接入 + Schema 统一 + 双源落库。
- M2：多源融合价格服务 + 偏差监控面板。
- M3：4 交易所接入 + 自动降级策略。

---

## 3.2 完善策略回测页面与分析指标

### 目标
从“简化指标回放”升级到“准实盘评估引擎”。

### 工程方案
1. **回测内核重构**
   - 事件驱动回测（Bar + Tick 两级）。
   - 引入手续费、滑点、资金费率、最小成交单位。
2. **指标体系扩展**
   - 收益风险：年化、最大回撤、Calmar、Sortino、信息比率。
   - 交易质量：盈亏比、期望收益、持仓时长分布、连续亏损。
   - 稳健性：Walk-Forward、滚动窗口、参数敏感性热力图。
3. **页面增强**
   - 权益曲线 + 回撤曲线双轴。
   - 交易点位回放（买卖点叠加 K 线）。
   - 策略归因分解（择时/仓位/交易成本）。
4. **可复现实验管理**
   - 每次回测生成 `run_id`，参数、数据版本、代码版本可追溯。

---

## 3.3 强化前端可视化呈现

### 目标
建设“分析决策台”，而非仅展示指标数值。

### 工程方案
1. **多层次看板**
   - L1 运营层：系统健康、吞吐、延迟、告警。
   - L2 研究层：因子表现、策略对比、回测批次。
   - L3 风控层：暴露、极端波动、异常行为。
2. **高级图表能力**
   - Crosshair 联动、时间缩放、区间标注、异常点注释。
   - 多源价格偏差图（交易所价差热力）。
3. **性能优化**
   - WebSocket 增量更新 + 分层缓存 + 虚拟滚动。
   - 大数据图表降采样（LTTB）与 worker 线程计算。

---

## 3.4 用户登录认证与个性化策略

### 目标
实现多用户隔离、权限可控、策略资产安全。

### 工程方案
1. **认证授权**
   - OAuth2.1 / JWT + Refresh Token + RBAC。
   - 支持 MFA（TOTP）与设备管理。
2. **多租户模型**
   - `tenant_id`, `user_id` 贯穿策略、回测、告警、订阅配置。
   - 数据行级隔离（RLS）或服务层强隔离。
3. **用户策略空间**
   - 每用户策略模板、参数版本、回测记录、通知渠道。
4. **审计与安全**
   - 审计日志（登录、策略变更、权限操作）。
   - 密钥托管（KMS）、敏感字段加密。

---

## 3.5 发挥大数据技术价值

### 目标
从“实时处理”扩展到“实时 + 离线 + 治理一体化”。

### 工程方案
1. **分层架构**
   - ODS（原始流）→ DWD（标准明细）→ DWS（聚合主题）→ ADS（应用服务）。
2. **流批一体**
   - Flink 实时计算 + 离线批处理（Spark/Flink Batch）补算与校正。
3. **元数据与血缘**
   - 数据字典、指标口径中心、任务血缘可追踪。
4. **数据质量体系**
   - 完整性、唯一性、时效性、分布漂移四类规则。
   - 质量告警回写监控中心。

---

## 3.6 深挖数据价值，形成深度分析应用

### 目标
让系统具备“可解释、可预测、可行动”的分析能力。

### 应用方向
1. **异常检测升级**
   - 从固定阈值升级到统计学习（EWMA、Isolation Forest、CUSUM）。
2. **市场微结构分析**
   - 订单流失衡、成交冲击成本、短期波动预测。
3. **策略推荐与自动调参**
   - 贝叶斯优化 + 多臂老虎机在线试验。
4. **事件驱动研究**
   - 宏观事件/链上事件与价格反应的因果关联分析。

---

## 3.7 其他必须补齐的工程能力

1. **可靠性（SRE）**：SLO/SLI、链路追踪、故障演练。
2. **CI/CD 与测试金字塔**：单测、集成测试、回放测试、回归基准。
3. **成本治理**：ClickHouse 存储分层、冷热分离、查询预算控制。
4. **合规与风控**：地区合规策略、接口限频、风控熔断。

## 4. 分阶段发展计划（12 个月）

### Phase 0（0-1 个月）：工程基线
- 建立统一数据模型、编码规范、环境分层（dev/stage/prod）。
- 接入监控（Prometheus + Grafana + Loki + OpenTelemetry）。
- 交付：系统健康大盘、核心链路延迟指标。

### Phase 1（1-3 个月）：多源数据与认证
- 上线 Binance 接入；完成 OKX/Binance 双源融合。
- 上线用户认证、RBAC、策略与回测数据隔离。
- 交付：可用的多租户策略中心。

### Phase 2（3-6 个月）：回测与分析升级
- 回测引擎引入手续费/滑点/资金曲线归因。
- 前端完成策略实验台与可视化增强。
- 交付：可复现实验管理 + 回测报告中心。

### Phase 3（6-9 个月）：数据治理与智能分析
- 建立 ODS/DWD/DWS/ADS 分层与质量规则。
- 上线异常检测模型与市场微结构分析。
- 交付：数据质量中心 + 智能告警 2.0。

### Phase 4（9-12 个月）：平台化与商业化准备
- 扩展 4+ 交易所，完善容灾与成本优化。
- API 产品化（配额、计费、审计）。
- 交付：工程级“实时加密分析平台” v1.0。

## 5. 核心 KPI（围绕真实数据与高效分析）

### 数据层
- 实时数据可用率 ≥ 99.95%
- 多源价差异常识别准确率 ≥ 95%
- 端到端延迟 P95 ≤ 2s

### 策略层
- 回测结果可复现率 = 100%
- 策略上线前回测覆盖率 ≥ 90%
- 风险指标完整率（Sharpe/Drawdown/Calmar 等）= 100%

### 平台层
- 认证后未授权访问拦截率 = 100%
- 关键接口错误率 ≤ 0.1%
- 发布失败回滚时间 ≤ 10min

## 6. 当前优先级建议（立即执行 Top 10）

1. 安全：先补登录认证与权限隔离。
2. 数据：先落地 Binance 并做双源融合。
3. 回测：先补交易成本模型与回测 run_id 可追溯。
4. 可视化：先补回撤曲线、交易点位、策略对比。
5. 治理：先建立数据质量规则与监控告警。
6. 测试：补关键链路集成测试与回放测试。
7. 性能：ClickHouse 查询优化与 Redis 缓存策略分层。
8. 运维：统一日志、指标、追踪三件套。
9. 产品：定义用户画像与典型策略模板。
10. 组织：按“数据平台 / 策略研究 / 应用前端”三线并行。

## 7. 一句话定位

该项目已经具备“真实数据驱动的大数据实时分析系统”的核心雏形，**值得深度投入**；下一步的关键不是“再加几个页面”，而是以工程化、治理化、智能化三条主线把它升级为可持续演进的平台。

---

## 8. 执行进度与代码证据（截至 2026-02-14）

### Phase 0（稳定化快修）完成项
1. 认证放行修复：SecurityConfig 已启用 JWT+RBAC，并保留必要白名单。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/SecurityConfig.java`
2. 回测前后端契约修复：字段对齐与百分比重复换算已修复。
   - 证据：`crypto-frontend/src/views/Backtest.vue`
3. 预警统计真实可用：AlertServiceImpl 已接入 mapper SQL。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/impl/AlertServiceImpl.java`
   - 证据：`crypto-api-service/src/main/resources/mapper/AlertRecordMapper.xml`
4. 市场页不再直连交易所，统一走后端接口。
   - 证据：`crypto-frontend/src/views/Market.vue`
   - 证据：`crypto-frontend/src/views/Dashboard_Optimized.vue`
5. 监控指标不再估算，Redis/ClickHouse 实值写入。
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/sink/RedisSink.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/sink/ClickHouseSink.java`
6. 监控接口补齐 ClickHouse 表大小/写入速率 + Flink checkpoint/parallelism 真实值。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/DataFlowMonitorController.java`
7. 工程化基线：CI/单测模板/前后端合约模板已补齐。
   - 证据：`.github/workflows/ci.yml`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/template/BacktestMetricsTemplateTest.java`
   - 证据：`crypto-frontend/src/api/contract.template.js`

## 9. 执行进度增量（截至 2026-02-23）

### 9.1 存储治理与生命周期（新增）
1. 新增存储治理数据模型与默认策略种子（可执行保留规则）。
   - 证据：`docker/mysql/init/init.sql`
2. 新增存储治理服务：存储占用总览、趋势快照、策略更新、手动/自动生命周期任务。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/StorageGovernanceService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/StorageGovernanceScheduler.java`
3. 新增管理端 API：
   - `GET /api/v2/admin/storage/overview`
   - `GET /api/v2/admin/storage/usage/trend`
   - `GET /api/v2/admin/lifecycle/policies`
   - `PUT /api/v2/admin/lifecycle/policies/{policyId}`
   - `POST /api/v2/admin/lifecycle/jobs/run`
   - `GET /api/v2/admin/lifecycle/jobs/{jobId}`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/AdminStorageController.java`

### 9.2 角色与权限矩阵（新增）
1. 新增 `ROLE_OPS` 并接入权限控制。
   - 证据：`docker/mysql/init/init.sql`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/AuthBootstrapInitializer.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/SecurityConfig.java`
2. `ROLE_OPS` 可访问存储治理 API，`ROLE_ADMIN` 继续拥有全量权限。

### 9.3 交易对目录能力（新增）
1. 新增管理员目录 API：
   - `GET /api/v2/admin/symbols/catalog`
   - `POST /api/v2/admin/symbols/validate`
   - `POST /api/v2/admin/symbols/sync`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/AdminSymbolController.java`
2. 新增交易所目录同步服务（OKX/Binance/Bybit -> `instrument_dim` upsert）。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/ExchangeSymbolSyncService.java`

### 9.4 用户自定义交易对 API 对齐（新增）
1. 新增 `GET/PUT /api/v2/user/symbols`，前端改为优先使用该标准路径。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/UserSymbolController.java`
   - 证据：`crypto-frontend/src/api/userPreference.js`

### 9.5 前端治理控制台（新增）
1. 新增“存储治理”页面（策略编辑、趋势查看、手动任务执行）。
   - 证据：`crypto-frontend/src/views/StorageGovernance.vue`
2. 新增路由与角色门禁（`ROLE_ADMIN`/`ROLE_OPS` 可见）。
   - 证据：`crypto-frontend/src/router/index.js`
   - 证据：`crypto-frontend/src/views/Layout.vue`

### 9.6 DockerDesktopWSL 治理工具（新增）
1. 新增审计脚本：采集 docker 占用与 WSL VHD 占用，生成 JSON 报告。
   - 证据：`deploy/scripts/Collect-DockerDesktopWslUsage.ps1`
2. 新增安全清理脚本：清理容器/悬空镜像/构建缓存（卷清理可选）。
   - 证据：`deploy/scripts/Run-DockerSafeCleanup.ps1`

### Phase 1（多源数据融合）已落地子集
1. 交易所多源采集接入：OKX + Binance + Bybit。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/client/BinanceWebSocketClient.java`
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/client/BybitWebSocketClient.java`
2. 统一事件模型扩展（包含来源、延迟、DQ）。
   - 证据：`crypto-common/src/main/java/com/crypto/common/entity/TradeEvent.java`
3. 融合报价（加权中位 + 质量降权）写入 Redis。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
4. API v2 多源查询（fused/okx/binance/bybit）。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/MarketV2Controller.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/impl/MarketDataServiceImpl.java`
5. DQ 指标与延迟监控实时写入 Redis。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
6. DQ 指标 v2 接口 + 前端看板展示。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/MonitorV2Controller.java`
   - 证据：`crypto-frontend/src/views/Dashboard_Optimized.vue`
7. DQ 指标 ClickHouse 落库与趋势查询接口。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/DqMetricsScheduler.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/MonitorV2Controller.java`
   - 证据：`docker/clickhouse/init/init.sql`
8. 市场页/仪表盘切换 v2 融合行情 + 多源对比面板。
   - 证据：`crypto-frontend/src/views/Market.vue`
   - 证据：`crypto-frontend/src/views/Dashboard_Optimized.vue`
9. 交易所符号映射中心（instrument_dim）与采集端映射接入。
   - 证据：`docker/mysql/init/init.sql`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/SymbolMappingController.java`
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/SymbolMappingClient.java`

### Phase 2（认证与多租户）已落地子集
1. 平台账号 + JWT + RBAC。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/AuthController.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/security/*`
2. 默认租户/管理员启动初始化。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/AuthBootstrapInitializer.java`
3. 租户/用户隔离（策略/预警/回测运行访问控制）。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/impl/StrategyServiceImpl.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/impl/AlertServiceImpl.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
4. API 审计日志（接口访问日志落库）。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/ApiAuditLogInterceptor.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/entity/ApiAuditLog.java`

### Phase 3（回测与分析升级）已落地子集
1. 回测引擎：手续费/滑点/仓位比例支持，新增 Sortino/Calmar/ProfitFactor 等指标。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/BacktestService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/dto/BacktestResult.java`
2. 回测运行持久化与 run_id。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/entity/BacktestRun.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
3. 前端回测页新增交易成本与高级指标展示。
   - 证据：`crypto-frontend/src/views/Backtest.vue`
4. 回测运行参数标签化，便于复现与检索。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/entity/BacktestRunTag.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
5. 前端回测已切换 v2 run_id 流程，支持创建运行后拉取详情。
   - 证据：`crypto-frontend/src/views/Backtest.vue`
   - 证据：`crypto-frontend/src/api/backtest.js`
6. 回测数据源支持（KLINE/TRADE），TRADE 聚合生成 K 线用于回测。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
7. 回测数据版本 `data_version` 标签记录，便于复现与审计。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
8. 事件驱动回测（Tick 级执行）可用，TRADE 数据源可直接 Tick 回测。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/BacktestService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
   - 证据：`crypto-frontend/src/views/Backtest.vue`
9. 回测可复现审计：保存参数快照、数据快照、代码版本。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/entity/BacktestRun.java`
10. 回测归因分析接口 + 前端展示。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/AnalysisV2Controller.java`
   - 证据：`crypto-frontend/src/views/Analysis.vue`

### Phase 4（可视化与智能分析）已落地子集
1. 研究控制台（多面板分析）增强：新增回测归因与异常监测面板。
   - 证据：`crypto-frontend/src/views/Analysis.vue`
2. 异常检测 2.0（EWMA/CUSUM）实现并接入分析接口。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/AnalysisService.java`
3. 模型推理与漂移监控（Baseline + Canary）上线，信号与漂移可查询与展示。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/ModelInferenceScheduler.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/AnalysisV2Controller.java`
   - 证据：`crypto-frontend/src/views/Analysis.vue`
   - 证据：`docker/clickhouse/init/init.sql`

### 数据分层与 ODS 落地（已准备）
1. ClickHouse 分层表 ODS/DWD/DWS/ADS 已建表。
   - 证据：`docker/clickhouse/init/init.sql`
2. TradeEvent 原始入湖（ODS）Flink 作业。
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/TradeIngestJob.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/sink/TradeClickHouseSink.java`
3. Lakehouse 本地归档（ODS/DWD 文件落地）+ 回放工具。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/LakehouseArchiveService.java`
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/tools/LakehouseReplayTool.java`
4. Lakehouse Parquet 归档落地（可用于 Iceberg 接入）。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/LakehouseParquetArchiveService.java`
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/config/LakehouseProperties.java`

### 回放校验与工程交付
1. 回放校验套件（告警准确率 + 融合稳定性）。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/tools/ReplayValidationTool.java`
2. GitOps/K8s 多环境基线与 ArgoCD 应用描述。
   - 证据：`deploy/k8s/base/kustomization.yaml`
   - 证据：`deploy/k8s/overlays/dev/kustomization.yaml`
   - 证据：`deploy/gitops/argocd-app.yaml`
3. 融合/认证/回测单元测试补充。
   - 证据：`crypto-collector/src/test/java/com/crypto/collector/service/FusionCalculatorTest.java`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/security/JwtTokenProviderTest.java`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/BacktestServiceTest.java`

### 工程验证
1. 后端全量编译通过（Java 21）。
2. 前端构建通过（vite build）。
3. Docker 运行态回归通过：`/api/v2/monitor/latency|dq|pipeline` 均返回 200；`pipeline.status=HEALTHY`（2026-02-16）。
4. 认证链路回归通过：`/api/v2/auth/login` 与 `/api/v2/auth/me` 可用（默认管理员）。
5. 数据库迁移机制补齐：`mysql-migrator` 已可对现有数据卷执行幂等 DDL，`instrument_dim` 等核心表可用。
6. 前端代码规范基线补齐：`npm run lint` 可执行且无 error，`npm run build` 通过。
7. Flink 自动提交流程回归通过：修复 `KlineAggregationJob` 在 Flink 2.0 的类型推断异常后，三作业可成功提交并运行。
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java`
   - 证据：`docker-compose.yml`
8. 源级覆盖率与降级监控上线：新增 `/api/v2/monitor/sources`，可返回 `tracked/active/degraded/globalCoverage`，前端仪表盘已展示源覆盖率与降级交易对。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/MonitorV2Controller.java`
   - 证据：`crypto-frontend/src/views/Dashboard_Optimized.vue`
9. 采集层自动降级恢复增强：新增基于 `monitor:source:last_seen:*` 的 stale-source 自动重连策略（OKX/Binance/Bybit）。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
10. ClickHouse 旧数据卷兼容：API 启动时自动补齐 ODS/DWD/DWS/ADS 表，避免初始化脚本仅首次挂载生效造成的新表缺失。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/ClickHouseSchemaInitializer.java`
11. ClickHouse 分区表达式修复：`dws_kline_1m` 分区表达式改为 `toYYYYMM(open_time)`，运行时建表通过。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/ClickHouseSchemaInitializer.java`
   - 证据：`docker/clickhouse/init/init.sql`
12. 模型特征查询稳定性修复：修复 `argMax/max` 别名冲突与区间查询兼容性，API 运行日志已消除对应 SQL 语法告警。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseRepository.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/ModelInferenceScheduler.java`
13. 源健康判定边界修复：`2/3` 来源可用率不再被阈值四舍五入误判为降级，`/api/v2/monitor/sources` 已恢复 `HEALTHY`。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
   - 证据：`crypto-collector/src/main/resources/application.yml`
14. 源覆盖率口径升级：按交易对动态期望来源计算覆盖率与降级状态（`coverageMode=dynamicExpectedSources`），并将 DQ 缺失率口径与该动态期望来源对齐。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/MonitorV2Controller.java`
15. 特征数据链路补齐：新增 `FeatureSnapshotScheduler`，将 `kline_data` 转换为 `RSI/MACD/趋势` 并持续写入 `ads_feature_snapshot_1m`，模型信号链路已由真实特征驱动。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/FeatureSnapshotScheduler.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/support/TechnicalFeatureCalculator.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseRepository.java`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/support/TechnicalFeatureCalculatorTest.java`
16. 模型信号去重：新增 `symbol+model+ts` 存在性检查，推理调度不再重复写入同时间片信号（实测计数稳定）。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseRepository.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/ModelInferenceScheduler.java`
17. Flink 脏消息容错增强：反序列化层对非 JSON/损坏 JSON 直接丢弃，避免异常放大导致任务不稳定。
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/schema/TradeEventDeserializationSchema.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/schema/KlineDataDeserializationSchema.java`
18. Flink 空对象防护：所有消费链路在 `isValid` 前显式过滤 `null`，避免 NPE 触发重启。
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/PriceAnomalyDetectionJob.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/VolumeAnalysisJob.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/TradeIngestJob.java`
19. Flink 启动策略与日志治理：Kline/Anomaly/Volume/TradeIngest 支持 `kafka.starting.offsets` 配置并默认 `latest`，同时默认关闭高频 `print` Sink 以降低日志放大与 CPU 抖动。
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/PriceAnomalyDetectionJob.java`
   - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/VolumeAnalysisJob.java`
20. Flink 自动提交幂等化：`flink-job-submitter` 改为“检测活跃作业后再提交”，防止重复提交导致 `RESTARTING` 与资源争抢。
   - 证据：`docker/flink/submit-jobs.sh`
   - 证据：`docker-compose.yml`
21. 压测脚本默认隔离 Topic：`Run-KafkaStress.ps1` 默认改为 `crypto-trades-stress`，避免向生产消费 Topic 注入非 JSON 负载。
   - 证据：`deploy/scripts/Run-KafkaStress.ps1`
22. 用户交易对偏好能力上线：新增 `user_symbol_preferences` 模型与 `/api/v2/user/preferences/symbols` 接口，支持“用户自定义交易对选择并持久化”。
   - 证据：`docker/mysql/init/init.sql`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/entity/UserSymbolPreference.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/UserSymbolPreferenceService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/UserPreferenceController.java`
23. 管理员候选交易对池能力上线：新增 `/api/symbol-config/candidates`，从 `instrument_dim` 聚合可添加标准交易对，支持 onlyMissing 筛选。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/SymbolConfigService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/SymbolConfigController.java`
24. 前端“角色与自定义交易对”联动完成：`SymbolManagement` 仅管理员可见；`Market/Analysis/Backtest/Dashboard/Alerts/Strategies` 从用户偏好加载交易对，不再硬编码固定币种。
   - 证据：`crypto-frontend/src/router/index.js`
   - 证据：`crypto-frontend/src/views/Layout.vue`
   - 证据：`crypto-frontend/src/views/Market.vue`
   - 证据：`crypto-frontend/src/views/Analysis.vue`
   - 证据：`crypto-frontend/src/views/Backtest.vue`
   - 证据：`crypto-frontend/src/views/Dashboard_Optimized.vue`
   - 证据：`crypto-frontend/src/views/Alerts.vue`
   - 证据：`crypto-frontend/src/views/Strategies.vue`
   - 证据：`crypto-frontend/src/api/userPreference.js`
25. 策略交易对后端严谨性增强：`StrategyServiceImpl` 新增“仅允许管理员维护的可采集交易对（或 `*`）”校验，并统一符号标准化（`BTCUSDT/ETH_USDT -> BTC-USDT/ETH-USDT`）及去重，防止绕过前端提交非法交易对。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/impl/StrategyServiceImpl.java`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/StrategyServiceImplTest.java`
26. 用户偏好服务稳定性与测试补齐：新增 `UserSymbolPreferenceServiceTest` 覆盖非法交易对拦截、标准化去重、默认优先级回退；并修复 `loadAvailableConfigs` 对不可变列表排序导致的潜在 `UnsupportedOperationException`（改为防御式拷贝后排序）。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/UserSymbolPreferenceService.java`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/UserSymbolPreferenceServiceTest.java`
27. 接口级集成测试补齐：新增 `MockMvc + Security` 集成测试，覆盖 `/api/v2/user/preferences/symbols`（鉴权与更新）及 `/api/symbol-config/candidates`（`ROLE_ADMIN` 权限门禁）。
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/controller/UserPreferenceAndSymbolConfigIntegrationTest.java`
28. 前端 E2E 基线落地：新增 Playwright 配置与用例，验证“非管理员访问交易对管理路由被重定向”与“交易对偏好保存后刷新仍生效”。
   - 证据：`crypto-frontend/playwright.config.js`
   - 证据：`crypto-frontend/tests/e2e/auth-and-preference.spec.js`
   - 证据：`crypto-frontend/package.json`
29. 前端打包策略优化：移除主入口对重型依赖的全局注册（`ElementPlus` 全量安装、全量图标注册、全局 ECharts 组件），改为页面级引入并补充 Vite `manualChunks`，降低首屏重型依赖耦合。
   - 证据：`crypto-frontend/src/main.js`
   - 证据：`crypto-frontend/src/views/Layout.vue`
   - 证据：`crypto-frontend/src/views/Market.vue`
   - 证据：`crypto-frontend/vite.config.js`
30. JDK21 测试兼容增强：Surefire 增加 ByteBuddy `-javaagent` 参数，消除 Mockito 自附加 agent 告警路径，测试链路更稳定。
   - 证据：`pom.xml`
31. 管理员候选池管理能力增强：`/api/symbol-config/candidates` 新增 `quoteCurrency/keyword/minExchangeCount/enabledOnly` 过滤；新增批量导入、候选状态开关、计价货币查询接口。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/SymbolConfigController.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/SymbolConfigService.java`
   - 证据：`crypto-frontend/src/views/SymbolManagement.vue`
   - 证据：`crypto-frontend/src/api/symbolConfig.js`
32. 用户自定义交易对“自动验证 + 自动入池”闭环上线：新增 `/api/v2/user/preferences/symbols/custom` 与 `/api/v2/user/preferences/symbols/quote-currencies`，支持用户输入 `BTCUSDT/BTC-USDT` 自动标准化并校验映射真实性。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/UserPreferenceController.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/UserSymbolPreferenceService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/dto/UserCustomSymbolRequest.java`
   - 证据：`crypto-frontend/src/views/Market.vue`
   - 证据：`crypto-frontend/src/api/userPreference.js`
33. 运行态回归复验完成：`docker compose` 全链路可运行，`/api/v2/auth/*`、`/api/v2/market/*`、`/api/v2/monitor/*` 与新自定义接口均返回有效结果；Flink 三作业运行中。
   - 证据：`docker-compose.yml`
   - 证据：`Project_Completion_Checklist.md`
34. 生产环境端口冲突修复：前端 Docker 发布端口从 `3000` 调整为 `38000`（中间 `13000` 同样受限），避免主机策略或占用导致启动失败。
   - 证据：`docker-compose.yml`
35. 版本基线复核：根 `pom` 明确 `Java 21`、`Flink 2.0.0`、`Scala 2.12`；运行容器 `crypto-api` 与 `flink-jobmanager` 均为 JDK 21。
   - 证据：`pom.xml`
36. 多计价货币扩展（USDC）落地：初始化脚本新增 `BTC/ETH-USDC` 的 `OKX+Binance+Bybit` 映射；`/api/v2/user/preferences/symbols/quote-currencies` 已返回 `USDC,USDT`，用户自定义添加 `BTCUSDC` 可自动校验并入池。
   - 证据：`docker/mysql/init/init.sql`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/SymbolConfigService.java`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/SymbolConfigServiceTest.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/UserPreferenceController.java`
37. 前端用户体验补强：自选交易对弹窗对齐后端 `maxSelectable`，在本地即拦截超限选择，避免提交后失败。
   - 证据：`crypto-frontend/src/views/Market.vue`
38. 采集层稳定性修复：OKX 客户端新增心跳保活，客户端侧重连统一收敛为监控线程调度，消除重复重连风暴。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/client/OkxWebSocketClient.java`
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/client/BinanceWebSocketClient.java`
39. 运行日志治理：消除 collector 的 SLF4J 双绑定告警（`logback + reload4j` 冲突）。
   - 证据：`crypto-collector/pom.xml`
40. 主机磁盘故障闭环：定位 `E:\\WSL\\DockerDesktopWSL\\disk\\docker_data.vhdx` 异常膨胀导致“磁盘空间不足”，执行全量 Docker 数据清理与 VHD 回收；并在 Compose 中增加 Kafka 保留上限避免复发。
   - 证据：`docker-compose.yml`
   - 证据：`Project_Completion_Checklist.md`
41. Flink 启动竞态根因修复：新增 `kafka-topic-init` 一次性服务，显式创建 `crypto-trades/crypto-kline/crypto-alerts/crypto-market-stats` 后再启动作业提交器与消费链路，消除 `UnknownTopicOrPartitionException` 重启抖动。
   - 证据：`docker/kafka/init-topics.sh`
   - 证据：`docker-compose.yml`
42. Docker 长期运行占盘治理增强：所有核心容器启用 `json-file` 日志轮转（`max-size=10m,max-file=3`），防止日志文件无限增长拖垮 DockerDesktopWSL。
   - 证据：`docker-compose.yml`
43. 安全配置日志洁净：移除 `SecurityConfig` 冗余自定义 `AuthenticationProvider` 装配，保留标准 `UserDetailsService + PasswordEncoder` 链路，清除 Spring Security 启动 warning。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/SecurityConfig.java`
44. 测试类路径一致性修复：API 模块 `jedis` 排除传递依赖 `org.json:json`，清除 `JSONObject` 重复类 warning，提升测试行为可预测性。
   - 证据：`crypto-api-service/pom.xml`
45. Flink 运行镜像配置修复：新增自定义运行时镜像，在构建阶段清理 `/opt/flink/conf/config.yaml` 中无效 `jdk.compiler` 导出参数，消除启动告警并稳定提交流程。
   - 证据：`docker/flink/Dockerfile`
   - 证据：`docker-compose.yml`
46. 源健康状态判定升级：`/api/v2/monitor/sources` 新增 `degradedRatio` 与 `statusReason`，小比例尾部降级不再误判系统整体降级。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/MonitorV2Controller.java`
47. 采集器运行时依赖一致性修复：修复 `TradeEventV2` 类缺失导致的 collector 重启问题（模块联动重建后稳定运行）。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
   - 证据：`crypto-common/src/main/java/com/crypto/common/entity/v2/TradeEventV2.java`
48. 测试告警治理：集成测试从 `@MockBean` 迁移到 `@MockitoBean`，消除 Spring Boot 3.5 已弃用告警。
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/controller/UserPreferenceAndSymbolConfigIntegrationTest.java`
49. 运行态烟雾回归（2026-02-23）通过：`actuator/health`、`/api/v2/monitor/pipeline`、`/api/v2/monitor/sources`、`Flink /jobs/overview`、`/api/v2/auth/me`、`/api/v2/admin/storage/overview` 均返回 200，未鉴权访问管理接口返回 401。
   - 证据：`Project_Completion_Checklist.md`
50. 版本与运行时复核：根 `pom` 版本锁定 `Java 21 + Flink 2.0.0 + Scala 2.12`，容器内 `crypto-api` 与 `flink-jobmanager` Java 版本均为 21。
   - 证据：`pom.xml`
   - 证据：`crypto-flink-jobs/pom.xml`
   - 证据：`docker-compose.yml`
51. Docker/WSL 存储专项复核：再次生成空间审计报告（镜像/容器/卷/构建缓存/WSL VHD 占用），支持持续治理闭环。
   - 证据：`deploy/scripts/Collect-DockerDesktopWslUsage.ps1`
   - 证据：`deploy/reports/docker-storage-latest.json`
52. 存储治理口径修复：新增 `mysqlJdbcTemplate` 并为 ClickHouse 查询显式注入 `clickHouseJdbcTemplate`，修复存储总览中 MySQL 占用长期为 0 的问题。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/MysqlDataSourceConfig.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/StorageGovernanceService.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestController.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
53. 预警消费链路幂等化：重复 `alert_id` 写入改为服务层吞吐式忽略，消除 Kafka 消费端重复键异常噪声与堆栈放大。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/impl/AlertServiceImpl.java`
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/KafkaConsumerService.java`
54. 预警幂等回归测试补齐：新增单元测试覆盖“重复键忽略/正常插入”两条路径。
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/AlertServiceImplTest.java`
55. API 启动弹性增强：ClickHouse 连接池启用非 fail-fast 初始化，依赖服务短暂抖动不再触发 API 启动失败连锁。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/ClickHouseConfig.java`
56. 运行态恢复复验：重启 API 后补齐 Flink 三组件拉起，`/api/v2/monitor/pipeline` 已恢复 `HEALTHY`。
   - 证据：`docker-compose.yml`
   - 证据：`Project_Completion_Checklist.md`
57. Docker/WSL 占盘治理实操闭环：执行安全清理脚本（不删业务卷）并复采报告，`build cache` 与 `dockerWslBytes` 均明显下降。
   - 证据：`deploy/scripts/Run-DockerSafeCleanup.ps1`
   - 证据：`deploy/reports/docker-storage-latest.json`
58. Binance 区域化目录同步增强：`ExchangeSymbolSyncService` 改为多端点合并策略（`api.binance.com/api.binance.us/data-api.binance.vision`），单端点受限（451）时仍可完成目录同步并保留可交易状态合并逻辑。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/ExchangeSymbolSyncService.java`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/ExchangeSymbolSyncServiceTest.java`
59. 采集端 Binance 符号级回退增强：新增端点惩罚、符号重连退避、符号可用性抑制窗口与首选端点记忆，降低长尾币对在受限区域下的重连抖动与噪声。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/config/BinanceProperties.java`
   - 证据：`crypto-collector/src/main/resources/application.yml`
60. 源健康口径进一步校正：stale 判定由“源级全局心跳兜底”升级为“符号级优先判定”，并修正 expected-source 兜底策略，避免单一热门币对掩盖长尾不可用与覆盖率误报。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
61. 回归验证通过（2026-02-23）：`collector/api` 编译通过，`crypto-api-service` 全量单测通过（28/28），`frontend` lint/build 通过，Docker 运行态 `pipeline=HEALTHY`，`/api/v2/admin/symbols/sync` 管理员鉴权链路可用。
   - 证据：`Project_Completion_Checklist.md`
   - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/ExchangeSymbolSyncServiceTest.java`
62. DockerDesktopWSL 存储审计脚本修正：支持 `DockerDesktopWSL/docker-desktop` 发行版探测与 `E:\\WSL\\DockerDesktopWSL\\disk\\docker_data.vhdx` 路径；容量未知时不再回填伪造 `usageRate=100%`。
   - 证据：`deploy/scripts/Collect-DockerDesktopWslUsage.ps1`
   - 证据：`deploy/reports/docker-storage-latest.json`
63. 存储风险策略补强：`crypto.storage` 默认新增 DockerDesktopWSL 字节阈值（WARN=80GB，CRITICAL=100GB），解决“总容量未知时无法分级告警”的盲区。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/StorageGovernanceProperties.java`
   - 证据：`crypto-api-service/src/main/resources/application.yml`
64. 运行态闭环复验（2026-02-23）通过：`/api/v2/monitor/pipeline=HEALTHY`、`/api/v2/monitor/sources=HEALTHY`（`degradedRatio≈2.17%`）、`/api/v2/admin/symbols/sync` 与 `/api/v2/admin/storage/overview` 均可用。
   - 证据：`Project_Completion_Checklist.md`
65. Kafka 吞吐监控真实性修复：`messagesPerSecond` 改为“真实增量消息数/时间窗口”，去除固定 100 条估算逻辑，运行态值已回归真实区间。
   - 证据：`crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java`
   - 证据：`crypto-collector/src/test/java/com/crypto/collector/service/DataCollectorServiceRateTest.java`
66. pipeline 状态语义修复：Kafka 新增消息新鲜度字段 `lastMessageAgeMs` 与 stale 降级，系统总状态新增 `DEGRADED` 分支，避免异常被误标为 `STARTING`。
   - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/DataFlowMonitorController.java`
67. Docker/WSL 治理再执行：再次执行安全清理并更新审计报告，构建缓存进一步下降，报告口径持续有效。
   - 证据：`deploy/scripts/Run-DockerSafeCleanup.ps1`
   - 证据：`deploy/reports/docker-storage-latest.json`
68. 前端时间格式统一：新增 `datetime` 工具，兼容 `LocalDateTime` 数组/毫秒时间戳/ISO 字符串并统一输出格式；已在主要页面完成替换，避免原始数组时间直出。
   - 证据：`crypto-frontend/src/utils/datetime.js`
   - 证据：`crypto-frontend/src/views/Market.vue`
   - 证据：`crypto-frontend/src/views/StorageGovernance.vue`
   - 证据：`crypto-frontend/src/views/Layout.vue`
69. 前端布局细节优化：`Layout/Market/Analysis/Storage` 头部和操作区补齐响应式换行与间距控制，窄屏下避免控件拥挤与时间信息遮挡。
   - 证据：`crypto-frontend/src/views/Layout.vue`
   - 证据：`crypto-frontend/src/views/Market.vue`
   - 证据：`crypto-frontend/src/views/Analysis.vue`
   - 证据：`crypto-frontend/src/views/StorageGovernance.vue`
70. 前端容器化运行复验：前端镜像重建并热更新完成，`http://localhost:38000` 可用，API 监控链路保持 `HEALTHY`。
   - 证据：`docker-compose.yml`
   - 证据：`Project_Completion_Checklist.md`

### 持续优化（优先级 P1+）
1. 继续优化交易所源级覆盖率阈值与自动降级策略（监控与 stale 自动重连已上线：`/api/v2/monitor/sources` + `monitor:source:last_seen:*`）。
2. Flink 打包已完成依赖收敛与提交路径稳定化（改为 `-shaded.jar`），当前仅剩低风险资源级重叠告警（`MANIFEST/ LICENSE`）。
3. 端到端压测与故障演练 Phase 验收证据已补齐：
   - 压测报告：`document/other/stress-test-report-20260216-143205.md`
   - 故障演练报告：`document/other/fault-drill-report-20260216-150347.md`
   - 回滚手册：`document/other/fault-injection-runbook.md`
4. 当前待继续拉升项：在低峰窗口增加 DockerDesktopWSL VHD 自动压缩流程（需管理员权限），把 `dockerWslBytes` 从 WARN 区间继续压降到阈值以下。

---

## 执行进度增量（截至 2026-02-28）

> 本轮在 `code_review_report.md` 全面审查后，对「立即修复（红色）」与「近期优化（黄色）」优先级问题完成了代码落地，共计修改/新增 12 个文件，消除 11 项已知缺陷。详细记录见 `code_review_report.md` 第五部分。

### 数据正确性修复

71. D1 回测收益率除数错误修正：`executeSell()` 中在 `positionCost` 清零前先取 `costBasis`，将 `profit.divide(initialCash, …)` 改为 `profit.divide(costBasis > 0 ? costBasis : initialCash, …)`，消除 positionSize < 1 时约 50% 的系统性低估。
    - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/support/BacktestTradingEngine.java`
72. D2 DWS K 线时间戳时区统一：`DwsKlineClickHouseSink.toTimestamp()` 从 `ZoneId.of("Asia/Shanghai")` 改为 `ZoneId.of("UTC")`，同步修正 `submit-jobs.sh` 与 `docker-compose.yml` 中 `CLICKHOUSE_URL` 的 `serverTimezone` 参数，消除数据仓库四层之间 ±8 小时时间戳错位风险。
    - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/sink/DwsKlineClickHouseSink.java`
    - 证据：`docker/flink/submit-jobs.sh`
    - 证据：`docker-compose.yml`（行 279）

### 安全性修复

73. 回测接口异常信息脱敏：`BacktestV2Controller.createRun()` 捕获异常后由直接拼接 `e.getMessage()` 改为返回通用中文提示 `"回测执行失败，请检查参数后重试"`，防止内部堆栈细节外泄。
    - 证据：`crypto-api-service/src/main/java/com/crypto/api/controller/BacktestV2Controller.java`
74. N1 WebSocket 匿名连接拦截：`WebSocketConfig` 的 STOMP CONNECT 拦截器 `else` 分支由静默放行改为抛出 `MessageDeliveryException("WebSocket connection requires JWT authentication")`，所有 STOMP 连接强制 JWT 鉴权。
    - 证据：`crypto-api-service/src/main/java/com/crypto/api/config/WebSocketConfig.java`

### 性能与可靠性修复

75. P2 HistoryBackfillJob 废弃 API 升级：`env.fromCollection(rows, TypeInformation.of(Row.class))` 替换为 Flink 2.0 推荐的 `env.fromData(rows, TypeInformation.of(Row.class))`，消除编译警告并兼容未来 API 移除。
    - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/HistoryBackfillJob.java`
76. P3 BacktestRunStore 改为真正 LRU 语义：`ConcurrentHashMap` + 随机 `findFirst()` 淘汰方案重写为 `Collections.synchronizedMap(new LinkedHashMap<>(MAX+1, 0.75f, true) { removeEldestEntry → size() > MAX_ENTRIES })`，`accessOrder=true` 保证按访问顺序淘汰最久未用条目；TTL 定时清理逻辑保留。
    - 证据：`crypto-api-service/src/main/java/com/crypto/api/service/BacktestRunStore.java`
77. N2 FlinkCheckpointUtils 显式 CheckpointStorage 配置：新增 `CheckpointingOptions`/`Configuration`/`StateBackendOptions` 依赖，读取 `state.backend`、`state.checkpoints.dir`、`state.savepoints.dir` 参数（本地回退 `/tmp/flink-checkpoints`/`/tmp/flink-savepoints`），并通过 `env.configure(flinkConf)` 注入，同时开启增量检查点 `INCREMENTAL_CHECKPOINTS=true`，消除生产环境检查点路径不确定风险。
    - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/config/FlinkCheckpointUtils.java`

### 工程规范修复

78. N3 FastJSON2 → Jackson（collector 层）：`OkxWebSocketClient` 与 `BybitWebSocketClient` 完整迁移至 Jackson；替换全部 `import com.alibaba.fastjson2.*`，`JSON.parseObject()` → `MAPPER.readTree()`，`JSONObject.getString()` → `node.get().asText()`，`new JSONObject()` → `MAPPER.createObjectNode()`；两文件中 fastjson2 依赖清零。
    - 证据：`crypto-collector/src/main/java/com/crypto/collector/client/OkxWebSocketClient.java`
    - 证据：`crypto-collector/src/main/java/com/crypto/collector/client/BybitWebSocketClient.java`
79. A2 DWD→DWS 补偿路径新增：新建 `DwdToKlineAggJob`（Flink BATCH 模式），从 `dwd_trade_norm` 读取清洗后数据，按 `(symbol, toStartOfMinute(event_time))` 聚合 OHLCV 写入 `dws_kline_1m`；支持 `--lookback.minutes`（默认 5）与 `--backfill.mode true` 全量回填。已加入 `submit-jobs.sh` 提交流程（`--lookback.minutes 10`）。Flink 作业总数由 7 升为 **8**。
    - 证据：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/DwdToKlineAggJob.java`
    - 证据：`docker/flink/submit-jobs.sh`

### 测试覆盖补齐

80. E2 BacktestTradingEngine 单元测试补齐：新建 `BacktestTradingEngineTest`，12 个测试用例，覆盖：无信号权益曲线记录、盈利/亏损路径、D1 回归验证（positionSize=0.5 时 returnRate ≈ 50% 而非修复前约 25%）、手续费累计、滑点影响、平仓幂等、连续买入去重、多轮完整交易周期、权益曲线追加、结果元数据。
    - 证据：`crypto-api-service/src/test/java/com/crypto/api/service/support/BacktestTradingEngineTest.java`

### 统计数据修正

| 指标 | 原值 | 修正值 |
|------|------|--------|
| ClickHouse 表数量 | 13 | **12**（4 层 DW）|
| Flink 作业数量 | 7 | **8**（含新增 DwdToKlineAggJob）|
| 总代码量 | ~39,000+ LOC | **~40,000+ LOC** |

### 本轮未覆盖项（下一迭代）

| 优先级 | 项目 | 估时 |
|--------|------|------|
| 🟡 中 | N3 FastJSON2 → Jackson 服务层（7 文件：`ExchangeSymbolSyncService`、`MarketDataServiceImpl`、`KafkaConsumerService`、`OkxApiFallbackService`、`SourceHealthMetricsScheduler`、`StorageGovernanceService`、`MonitorV2Controller` + 对应 test） | 3–4 h |
| 🟡 中 | A1 BacktestV2Controller 业务逻辑下沉（5 private SQL 方法移至 BacktestService） | 1–2 d |
| 🟢 低 | E1 Analysis/Dashboard/Market.vue 组件拆分（单文件 > 400 行） | 1 w |
| 🟢 低 | E3 DataLineage.vue 静态数据改后端动态 API | 2–3 d |
| 🟢 低 | D3 ModelInferenceScheduler 命名语义修正（sigmoid/tanh ≠ ML 推断） | 0.5 h |

