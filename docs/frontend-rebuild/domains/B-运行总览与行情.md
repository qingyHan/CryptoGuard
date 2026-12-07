# B 域清单：运行总览 Dashboard + 行情中心 Market

> 出处路径一律相对 `crypto-frontend/src`（e2e 为 `crypto-frontend/tests/e2e`）；后端出处写全包路径前缀 `api:` = `crypto-api-service/src/main/java/com/crypto/api/`。
> 文件分两大域：Dashboard（第一部分）、Market（第二部分）。

---

## 运行总览 Dashboard（/dashboard，route name `Dashboard`；`router/index.js:62-73`，meta：title"运行总览"、eyebrow OVERVIEW、description"实时管道健康度、核心市场指标与最新预警态势的一站式驾驶舱。"，navigationGroup"观察"，图标 DataAnalysis）

### 1. 定位
- 面向运维/值班人员的首页：一屏回答"链路是否健康、数据是否可信、最近有哪些市场事件、核心资产（BTC/ETH）当前价格与所选交易对走势"。（`features/dashboard/DashboardWorkspace.vue:1-9,39-110`）
- 访问控制：本范围代码内**无**角色判断；权限通过接口 401/403 体现——任一数据源 403/401 被识别为 `permission-denied`，页面逐源降级展示"（无权访问）"而非整页拒绝（`composables/useDashboardWorkspace.js:65-69,84,354`，`isPermissionError` 来自 `@/utils/dataState`，未在本范围内）。路由 meta 未声明 `roles`（`router/index.js:62-73`）。
- 顶部动作区放 Copilot 启动按钮，上下文：`kind:'OPERATIONS'`、`symbol`=当前选中交易对、`sourceRoute:'/dashboard'`、`label:'来自运行总览'`、`initialMessage:'请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。'`（`DashboardWorkspace.vue:11-20`）。

### 2. 数据来源
所有 Dashboard 读取均传 `{errorFeedback:'inline'}`（页面自己处理错误，不弹全局 toast）（`useDashboardWorkspace.js:50`；测试 `views/Dashboard.test.js` “uses page-owned feedback”）。

| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getMarketList` (`api/market.js`) | GET /market/list（详见 Market 域第 2 节） | symbols=undefined（全量） | 挂载；`retryLoad`；定时 | WS 实时就绪(已连接且订阅数>0)：15s；否则 3s fallback（`utils/dashboardRefreshPolicy.js:6-34`、`utils/marketRefreshPolicy.js:1-2`） | 仅取 `BTC-USDT`/`ETH-USDT` 两行：`symbol`、`price`(回退`lastPrice`)、`timestamp`(回退`updatedAt`)、`change24h`(回退`changePercent24h`、`changePercent`)、`volume24h`(回退`volume`)、`source`（`useDashboardWorkspace.js:288-320`）。响应可为数组或 `{data:[]}`，否则抛"市场数据响应格式无效"（:330-331） |
| `getMarketKline(symbol, interval,'fused',100)` | GET /market/kline（见 Market 域） | 当前选中交易对；interval ∈ {1m,5m,1h,1d}，默认 `1m`；source 固定 `fused`；limit 100 | 挂载；切换交易对/周期；定时；图表"重新加载"；`onSymbolsLoaded` | live 30s / fallback 3s（`dashboardRefreshPolicy.js:7,20-24`） | 兼容 `[]` / `{data:[]}` / `{data:{data:[]}}` / `{records:[]}`；行字段 `openTime`‖`timestamp`、`open|openPrice`、`high|highPrice`、`low|lowPrice`、`close|closePrice|price`、`volume|vol`（`:424-464`） |
| `getAlerts({current:1,size:10,orderBy:'trigger_time',orderDirection:'desc'})` | GET /alerts | 固定最近 10 条 | 挂载；定时；retry | live 60s / fallback 3s | 兼容 `[]` / `{records,total}` / `{data:[]}` / `{data:{records,total}}`；行字段 `severity`、`triggerTime`、`id|alertId|externalAlertId`、`isRead`、`updatedAt`、`dedupCount`（`:495-546`，store 去重见 `stores/index.js:77-107`） |
| `getUnreadCount` | GET /alerts/unread/count | — | 紧随 `getAlerts` 同一 `loadAlerts` 内串行 | 同 alerts | 经 `parseUnreadCount`：接受非负安全整数、数字字符串、`{data:n}`、`{count:n}`；`code!==200`抛带 status 的错；布尔/负数/小数/容器一律视为无效（`utils/unreadCountResponse.js:1-20`） |
| `getDataFlowOverview` | GET /monitor/overview（超时10s，**裸对象**无信封，`api/monitor.js:62-80`） | — | 挂载；retry | **10s** 固定（`:842-845`），不随 WS 状态变化 | `kafka.{messagesReceived,messagesPerSecond,consumerLag|lag,status}`、`flink`(数组｜`{jobs:[]}`｜单对象)`.{recordsProcessed|totalProcessed,status}`、`clickhouse.{recordsWritten|totalWrites}`（`:577-642`） |
| `getDq` | GET /monitor/dq | — | 随 `updateDataFlowStats`（10s） | 10s | `avgScore`、`missingRate`、`outlierRate`、`coverage`（缺失时 = `1 - missingRate`）（`:661-667`）。后端 `api:controller/MonitorController.java:90-110`：avgScore=Redis hash `DQ_AVG_SCORE` 全部值平均；coverage 后端也是 `1-missingRate` 并夹到[0,1] |
| `getSourceHealth([])` | GET /monitor/sources | `sources` 参数省略（数组空则不传，`api/monitor.js:36-37`） | 随 `updateDataFlowStats` | 10s | `globalCoverage`、`degradedSymbols`、`healthySymbols`、`activeSymbols`、`expectedSources`(默认3)、`status`（`:679-686`） |
| `getReleaseGate` | GET /monitor/release-gate | — | 随 `updateDataFlowStats` | 10s | 仅 `dqQuarantine.incidentStatus`、`dqQuarantine.incidentReason`（`:693-707`） |
| `getDqTrend(60)` | GET /monitor/dq/trend | limit=60（前端夹到[1,1200]，默认60，`api/monitor.js:40-44`；后端实际夹到[10,500]，`api:controller/MonitorController.java:122-127`） | 挂载；定时 | 30s | 行 `ts|timestamp|time`、`avg_score|avgScore`；后端按 `ts DESC` 返回，前端 **reverse 成升序**（`:728-732`；`api:repository/ClickHouseDqRepository.java:28-30`） |
| `getSourceTrend(60)` | GET /monitor/sources/trend | limit=60 | 挂载；定时 | 30s | 行 `ts|timestamp|time`、`global_coverage|globalCoverage`；同样 reverse（`:749-753`） |

- `api/monitor.js` 中还有 `getKafkaStats/getFlinkJobs/getClickHouseStats/getRedisStats/getThroughputHistory/getLatency/getDqSuspectEvents` 等，**本页未使用**（`getDqSuspectEvents` + `parseDqSuspectResponse` 供其他域，契约见 `contracts/monitor.js:20-44`：必须有 `summary`(对象)、`bySource`(数组)、`items`(数组)，行必须是非数组对象，否则抛"DQ 可疑事件响应无效结构"）。
- `requestData` 通用规则（`api/monitor.js:6-30`）：响应里有 `code` 且 `!==200` → 抛错（带 `status`）；有 `data` 取 `data` 否则取本体；`shape='object'` 要求非数组对象，`'array'` 要求数组且每项为非数组对象，否则抛"监控概览接口返回空数据或无效结构 / 监控趋势接口返回无效数据点"。
- 其余入口（非 REST）：
  - 实时：`subscribeToPriceUpdate(symbol, cb)`（`@/utils/websocket`，不在范围）订阅 **BTC-USDT、ETH-USDT** 两个交易对价格（`useDashboardWorkspace.js:193,385-392`），payload 走与 REST 相同的 `applyCoreQuote`（字段见上，需含 `symbol`）。
  - 预警实时：Dashboard 自身不订阅预警 WS；最新预警取自 Pinia `appStore.latestAlerts`（`:202`），由本页轮询 `addAlert` 以及全局布局的 WS 写入（布局不在本范围，待确认其写入点）。
- 与 REST 的合并（核心报价）：推送与轮询共用 `applyCoreQuote`，以**事件时间**为序（见 3.1）；成功后还写入 `appStore.updatePrice(symbol,{price,change24h,volume24h,timestamp,source})`，供全局共享（`:312-318`）。

### 3. 业务规则与派生逻辑
**3.1 核心报价（BTC/ETH）**
1. 只管理 `BTC-USDT`、`ETH-USDT`；symbol 经 `normalizeSymbol` 归一（`:288-291`，实现在 `utils/formatters`，不在范围）。
2. `price` 必须为有限数且 `>0`，否则 `clearCoreQuote(symbol,'empty')`（清空价/涨跌/成交量/时间，并 `appStore.clearPrice`），返回 false（`:300-303`）。
3. 时间序：`observedAt = parseDateTime(timestamp ?? updatedAt).getTime()`；若已有 `previousTime` 且新快照缺时间或更旧 → 状态置 `stale`、**不覆盖**（`:296-299`）。若此前无时间，则允许无时间快照写入，`observedAt=null`（卡片显示"行情时间未知"）。
4. `change` 取 `change24h ?? changePercent24h ?? changePercent`；`volume` 取 `volume24h ?? volume`，负数→null；**真实 0 必须保留**（0 不等于未知）（`:304-308`；测试 "preserves real zeros"）。
5. `coreData.*State` 状态机：`loading`(初始) → `success` / `empty`(价无效或列表中无该交易对) / `error`(请求失败且无旧价) / `stale`(请求失败但仍有旧价，或收到更旧快照) / `permission-denied`（401/403）（`:354-361`）。
6. 竞态：`quoteRevisions[symbol]` 每次成功应用 +1；HTTP 请求发起时记录各 symbol revision，返回时若 revision 已变（期间收到推送）→ **跳过**该 symbol 的成功、空集或错误处理，迟到响应不得回退本地报价（`:326,337,357`；测试 "does not let a late HTTP response overwrite a newer push"）。
7. 权限拒绝是**粘性**的：`marketAccessDenied=true` 后，所有推送被忽略（`applyRealtimeCorePrice` 直接返回），仅后续一次成功的 HTTP 读取才恢复；期间普通错误不会冲掉 `permission-denied` 状态（`:354-356,367-372`；测试 "clears quotes and shared cache after permission failure 401/403"）。
8. `marketRequestDurationMs = 请求耗时`（仅 HTTP 成功时写；失败置 null；推送**不得**重置为 0）；`api` 服务状态：耗时 <2000ms → `healthy`，否则 `warning`；请求失败 → `warning`（`:334,342-345,353,362`）。
9. 成功判定 `return` 为"BTC/ETH 至少一个为 success"（仅作为 runExclusive 返回值，不影响 UI）。

**3.2 数据流（管道条）**
- `okxReceived = kafka.messagesReceived`（int）；`kafkaBuffered = consumerLag>0 ? lag : messagesReceived`（lag 取 `consumerLag` 否则 `lag`）；`throughput = messagesPerSecond`（float）；解析失败一律 0（`:581-591`）。**注意口径**：Kafka 阶段值在无 lag 时回退为"累计接收数"，语义随数据切换（见缺陷 8.5）。
- Flink：`flink` 可为数组/`{jobs}`/单对象；`pickPreferredFlinkJob`：优先 `RUNNING`，其次状态在 {RUNNING,RESTARTING,CREATED,INITIALIZING,DEPLOYING,RECONCILING,CANCELLING,FAILING} 的第一个，否则第 0 个（`:151-171`；测试 "prefer a running flink job when overview contains canceled historical jobs"）。`flinkProcessed = recordsProcessed || totalProcessed || 0`，同时赋给 `totalProcessed`（"总处理"指标即 Flink 处理数）（`:615-619`）。
- ClickHouse：`clickhouseStored = recordsWritten || totalWrites || 0`；无 `clickhouse` 字段时置 0（`:634-642`）。**本页不更新 clickhouse 服务状态**（由全局布局负责，见 3.4）。
- 预警阶段：`alertsGenerated = 预警列表接口 total`（`:546`），即"预警总数"，并非"本窗口新产生数"。
- 服务状态映射（本页）：kafka/flink 状态为 `RUNNING|running` → `healthy`，其余（含缺失）→ `warning`；overview 请求失败 → kafka、flink 均 `warning`；overview 为空 → 同（`:593-653`）。

**3.3 预警统计**
- `activeAlerts = total`（接口 total，缺省取记录数）；`criticalAlerts`/`highAlerts` = **当前页 10 条**中 `severity==='CRITICAL'/'HIGH'` 的数量（**不是全量**，见缺陷 8.3）；无记录则三者置 0（`:530-545`）。
- `latestAlertTime = 首条 triggerTime`（解析失败回退 now）；该字段未被任何展示使用（见 8.4）。
- 前 10 条逐一 `appStore.addAlert`（按稳定 ID `id|alertId|externalAlertId` 合并去重；较小 `dedupCount` 或较旧 `updatedAt` 不覆盖；合并时按 `isRead` 变化修正未读计数；新增上限 50 条，新增置顶）（`stores/index.js:77-107`）。
- 未读数独立接口：成功 → `coreData.newAlerts` 与 `appStore.setUnreadCount`（仅非负安全整数被接受）；失败 → 保留现有计数，仅记录来源错误（`:553-564`；测试 "keeps the existing unread count on invalid refresh"）。**注意** `getAlerts` 失败不会阻止未读读取。

**3.4 系统整体状态（顶部"状态"卡）**
- `appStore.systemHealth`：由 `updateServiceStatus` 重新计算——任一服务 `error|offline|warning|degraded` → `degraded`；全部 `healthy` → `healthy`；否则 `checking`（`stores/index.js:129-143`）。**`offline` 永远不会被设置**。
- 页面映射：`healthy`→tag `success`/文案"已监测链路正常"；`checking`→`info`/"状态待确认"；`error|offline`→`danger`/"服务异常"（实际不可达）；其余→`warning`/"部分降级"（`useDashboardWorkspace.js:176-188`；测试 "shares global health across all monitored services" 要求 sources/clickhouse 任一为 warning/error → warning，unknown → info，且文案不含"正常"）。
- 五个服务点：`kafka`、`flink`、`api`、`clickhouse`、`sources`（标签 Kafka/Flink/API/ClickHouse/行情源），状态文案：healthy 正常、warning 警告、error 异常、degraded 降级、offline 离线、其余"待确认"（`components/DashboardOverviewStrip.vue:203-220`）。
- 状态所有权：`api/kafka/flink` 由本页写入；`api/kafka/flink/clickhouse/sources` 同时由全局布局 `features/layout/AppLayoutWorkspace.vue:299-345` 写入（口径不同，见缺陷 8.1）。布局口径：overview 的各服务 `status` 大写后 `RUNNING`→healthy，`UNKNOWN|STARTING`→unknown，其他→warning；sources：快照 `updatedAt` 必须 ≤180000ms 新鲜，`HEALTHY`→healthy、`DEGRADED`→warning，其余/陈旧→unknown，请求失败→error。

**3.5 页面级加载状态（降级矩阵核心）**
- 10 个"来源键"：market 市场价格、kline K 线、alerts 预警、unread 未读预警、overview 数据流、dq DQ 指标、health 来源健康、gate 发布门禁、dqTrend DQ 趋势、sourceTrend 多源覆盖趋势（`:51-62`）。每次读取成功 `delete sourceErrors[key]`，失败写 `'error'` 或 `'permission-denied'`（`:65-69`）。〔审校修正〕原写 11 个，`sourceLabels` 实际只有 10 个键
- `loadError`（整页错误）：`fatalLoadError` 非空，或 **全部 10 个来源同时失败** → "仪表盘数据源均不可用，请检查核心服务后重试"（`:70-76`）。〔审校修正〕
- `loadWarning`（局部降级）：`loadError` 为空时，列出失败来源标签（权限类附"（无权访问）"）：`部分数据暂不可用：A、B。其余可用数据仍保留展示；失败来源的已有数据未更新。`（`:77-87`）。恢复后自动清空（测试 "updates polling degradation and recovery"）。
- 页面 data-state：`initialLoading`→LOADING；`loadError`→ERROR(可重试)；`loadWarning`→DEGRADED；否则 SUCCESS（`DashboardWorkspace.vue:150-162`）。
- `initialLoading` 仅覆盖首次 `Promise.all([market,kline,alerts,dataFlow,dqTrend,sourceTrend])`；之后的轮询不再触发骨架。`retryLoad` 会重新置 loading 并清 `fatalLoadError`。

**3.6 DQ / 发布门禁事件态**
- `dqIncident.status` 默认 `STARTING`/`not-evaluated-yet`；读取发布门禁成功：缺 `dqQuarantine.incidentStatus` → `UNKNOWN` + `releaseGateDqQuarantine=missing`；有则 `status=incidentStatus`，`statusReason = incidentReason || (status==='PASS' ? 'stable' : 'not-evaluated-yet')`；读取失败 → `UNKNOWN`，reason 权限类 `releaseGate=access-denied` 否则 `releaseGate=unavailable`；`source='release-gate'`、`sourceLabel='发布门禁'`（`:693-718`；测试 3 个 "release gate" 用例）。
- 面板展示（`components/DataQualityPanel.vue`）：
  - 事件态标签：状态 → 文案 `STARTING启动中/UNKNOWN待确认/WATCH观察中/ALERT告警/PASS正常`，未知码原样显示；tag 颜色 ALERT=danger，WATCH|UNKNOWN=warning，PASS=success，其余 info（:189-241）。
  - 评分标签阈值：`avgScore>=0.9` success，`>=0.75` warning，否则 danger（:15-18）。
  - 源覆盖率 `globalCoverage>=0.67` 正常，否则 warning（硬编码 2/3，:31）。降级交易对 `>0` 为 danger，显示 `degraded/activeSymbols||0`。
  - 原因文案转换 `formatReasonText`：`stable`→稳定；`not-evaluated-yet`→等待评估；`ack-pending`→等待人工确认；`releaseGateDqQuarantine=missing`→发布门禁尚未取得隔离状态；含 `primaryEvidence=` 的 k=v,k=v 串 → "核心证据不可用；原因：<error>"（`primaryEvidence=unavailable` 时），否则"核心证据状态异常"；含 `sourceHealth=` → `源健康 <sourceHealth|props状态|UNKNOWN>，覆盖率 x.x%，退化 d/a`；其余原样；空值回退 PASS→稳定，否则 等待评估（:253-291）。**界面不得泄漏内部字段名**（测试）。
  - 事件来源：`sourceLabel` 优先，否则 `source`：`release-gate`→发布门禁，`dq-current-state`→DQ当前状态，其他原样；无则整格隐藏（:243-251）。
  - 百分比 `value*100` 保留 1/2 位；非有限数→0；趋势入参非数组→按空处理且不得抛错（测试）。
  - 处置动作标签：NONE未触发、AUTO自动处置、THROTTLE限流、QUARANTINE隔离、LOAD_SHEDDING降载、PAUSE_SOURCE暂停数据源；变更类型：ACTIVATED已启用、UPDATED已更新、RELEASED已解除、EXPIRED已过期（:199-213）。
- **面板还支持 quarantine / remediation / remediationHistory / manualOverride / acknowledgement 五组属性，但 Dashboard 一个都没传**，导致"隔离事件(24h)=0、主要原因=无、自动处置=未触发、处置来源=无、人工接管=自动托管、人工确认=待确认"为永远的默认值（见缺陷 8.2；后端有对应端点 `/monitor/dq/incident`、`/dq/remediation`、`/dq/remediation/history`、`/dq/remediation/manual`、`/dq/incident/ack`，`api:controller/MonitorController.java:174-260`，前端 `api/monitor.js` 并未封装）。

**3.7 价格走势图**
- K 线清洗：过滤无 `openTime|timestamp` 的行；数值 `parseFloat(a||b||0)`；`close<=0` 的行丢弃；按 `parseDateTime(timestamp)` 升序（`:455-470`）。空结果 → `klineData=[]`（显示空态）。权限拒绝 → 清空。
- 图：单条平滑折线（收盘价，品牌色 `color-brand-500`，随主题 token 变化），tooltip=`<完整日期时间(无秒)><br/>价格: $<toLocaleString>`；X 轴标签：`1d`→`MM/DD`(zh-CN)，`1h`→`月-日 时:分`，其余→`时:分`；`1h` 标签旋转 30°；Y 轴 `scale:true`、前缀 `$`（:213-272）。
- 交易对状态使用全局 `marketStore.selectedSymbol`（与行情中心共享，**跨页持久于内存**），周期仅本页局部（默认 `1m`，不持久化）。`onSymbolsLoaded` 把选择器加载到的交易对写入 `marketStore.symbols` 并触发一次 K 线加载（:404-408）。

**3.8 请求去重与卸载保护**
- `runExclusive(key, task)`：同 key 在途请求共享同一个 Promise（轮询叠加不会取消或重发）；key 如 `dashboard-market`、`dashboard-kline:<symbol>:<interval>`、`dashboard-alerts`、`dashboard-data-flow`、`dashboard-dq-trend`、`dashboard-source-trend`（`:28-46`；测试 "deduplicates pending trend refreshes"）。
- K 线响应校验 `isCurrent()`：交易对/周期已变或已卸载则丢弃（:415-416）。
- `disposed` 标志：卸载后所有迟到响应/推送回调不得写 store、不得创建定时器（测试 "ignores initial work that resolve/reject after unmount"、"does not let queued websocket callbacks update a departed page"）。

### 4. 界面清单
页面由 `PageShell`（标题/说明来自路由 meta）+ 顶部统计带 + 三个分区组成；主体包在 `LoadErrorPlaceholder`（loading/error/warning 统一处理，骨架样式 chart，6 行，错误标题"仪表盘加载失败"，带"重试"）内。

**区块（自上而下）**
1. 页头动作：Copilot 启动按钮（见第 1 节）。
2. 顶部统计带 `DashboardOverviewStrip`（元信息区）：
   - 左 2/3，四张小卡：
     - BTC 卡 / ETH 卡（`DashboardAssetMetricCard`）：主指标价格 `$`+动画数字（`formatPrice`）；次要涨跌幅 `±x.xx%`（`>=0` 带 `+`，绿涨红跌；0 显示 `+0.00%`）；元数据状态行（见 5 状态矩阵）。`hasPrice = 有限且>0`；`hasChange = hasPrice 且 change 有限`（`components/DashboardAssetMetricCard.vue:50-62`）。无价显示"—"（aria"价格未知"）与"涨跌幅未知"。
     - 预警卡（整卡是按钮，aria"打开预警管理"→ 跳 `/alerts`）：`activeAlerts`（接口 total）；次行 `严重:n`、`高:n`。
     - 状态卡：整体 tag + 五个服务色点（tooltip/aria `<标签>: <状态文案>`）；非 success 时下方列出所有非 healthy 服务 `标签：文案`。
   - 右 1/3"数据流统计"：吞吐量(条/秒)、总处理(条)、行情请求耗时(ms，非有限数显示"—")，标题右侧显示**本机时钟**（`MM-DD HH:mm:ss` 每秒刷新，title="本机时钟，不代表数据更新时间"）。数字使用 `formatInteger`；`AnimatedNumber`：首次直接显示，更新时 250ms ease-out-cubic 过渡，尊重 `prefers-reduced-motion`，卸载取消（`components/AnimatedNumber.vue`；测试）。
3. 分区"系统健康与数据可信度"（SYSTEM HEALTH）：
   - `DataPipelineBar`：五段串联 数据采集(okxReceived) → Kafka(kafkaBuffered) → Flink(flinkProcessed) → ClickHouse(clickhouseStored) → 预警(alertsGenerated)，值 `formatInteger`，箭头色按阶段区分（`components/DataPipelineBar.vue:47-83`）。
   - `DataQualityPanel`（整行）：头部三标签（事件态/处置态/评分）；16 个指标格（覆盖率、源覆盖率、缺失率(警示色)、异常率(危险色)、采集质量=`avgScore` 3 位小数、降级交易对、隔离事件(24h)、主要原因、当前事件态、升级原因、事件来源(条件显示)、自动处置、处置来源、最近处置变更、最近处置动作、人工接管、人工确认）；下方两张折线：DQ 评分趋势(160px，Y 0–100%)、源覆盖率趋势(140px，标题"源覆盖率趋势")，X 轴 `HH:mm`，tooltip 百分比两位。
4. 分区"需要处理的市场事件"（MARKET INCIDENTS）：`DashboardLatestAlertsCard`
   - 标题"最新预警"+ 有数据时的呼吸点 + 未读徽标(>0)；按钮"查看全部预警"→`/alerts`。
   - 表 "最新预警列表"（aria）：列 交易对(`symbol` tag,120) / 类型(`alertType`→PRICE_SPIKE 价格暴涨(danger)、PRICE_DROP 价格暴跌(warning)、VOLUME_ANOMALY 交易量异常(success)、WHALE_TRADE 巨鲸交易(info)，未知原样/info,140) / 预警信息(`message`，溢出 tooltip) / 严重程度(CRITICAL严重 danger、HIGH高 warning、MEDIUM中 info、LOW低 success，dark 效果,100) / 当前价格(`currentPrice`，`$`+`formatPrice`，右对齐,120) / 触发时间(`triggerTime`→相对时间:无效`-`、未来或<1分钟"刚刚"、`n分钟前`、`n小时前`、`n天前`,180)。无排序/筛选/行操作；未读行加 `unread-row` 样式（`isRead` 为假）。数据源 = `appStore.latestAlerts`（上限 50，页内不截断为 10）。
   - 空态："当前没有待展示的市场事件；异常规则命中后会在此出现" + 按钮"前往预警中心"。
5. 分区"关注行情与价格上下文"（WATCHLIST）：`DashboardPriceChartCard`
   - 标题"实时价格走势"；`SymbolSelector`（150px，small；见 Market 域）+ 周期按钮组 1分钟/5分钟/1小时/1天（当前周期为 primary）；400px 折线图；无数据空态："当前交易对暂无 K 线数据，可切换周期或重新加载" + "重新加载"按钮。
   - 选择交易对：`update:modelValue`→写 `marketStore.selectedSymbol`；`change`→`loadKlineData`；`symbols-loaded`→`onSymbolsLoaded`。

**操作清单**：预警卡/“查看全部预警”/“前往预警中心”→`router.push('/alerts')`；周期按钮→改周期并立即重载 K 线；“重新加载”→重载 K 线；整页错误"重试"→`retryLoad`；Copilot 按钮。均无二次确认；页面**全部只读**，无写操作。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 首次：`LoadErrorPlaceholder` 骨架（chart 变体 6 行），`aria-busy`；资产卡 `state=loading` 显示"加载中"（`coreData.*State` 初值 'loading'） |
| 空 | 资产卡 `empty`："暂无数据"，价格"—"、涨跌幅"涨跌幅未知"；预警空态与 K 线空态见上 |
| 错误 | 全部 10 源失败〔审校修正〕→整页错误+重试；资产卡 `error`："数据不可用" |
| 权限不足 | 逐源标"（无权访问）"；资产卡 `permission-denied`："无权查看"，且清空 store 中该价格；趋势/K 线 403 时清空本地数据；发布门禁 403 → 事件态 UNKNOWN + `releaseGate=access-denied` |
| 数据陈旧 | 资产卡 `stale`："报价未更新 · 上次数据"（失败保留旧价或收到更旧快照）；成功但无事件时间："行情时间未知"；成功且有时间不显示状态行 |
| 实时断开 | 无显式 UI 提示；轮询频率从 15s/30s/60s 退回 3s（fallback）；订阅被全部取消 |
| 部分失败 | DEGRADED 条幅 `loadWarning`（列出失败来源），其余区块保留旧数据；失败来源的数据不被清除（除权限拒绝的趋势/K 线/报价） |
| 恢复 | 来源成功后即时从警告中移除（测试覆盖） |

### 6. 交互与跨页联动
- 跳转：预警卡/按钮 → `/alerts`（无 query）；Copilot 启动携带 `OPERATIONS` 上下文（见 1）。
- 共享状态：`marketStore.selectedSymbol`（Dashboard 与 Market 同一份，内存，刷新即丢失）；`marketStore.symbols`；`appStore.realtimePrices`（Dashboard 写 BTC/ETH）、`appStore.latestAlerts/unreadAlertCount/serviceStatus`。
- 无 URL query、无键盘快捷键、无本地持久化（周期不持久）。
- **刷新计划** `resolveDashboardRefreshPlan`（`utils/dashboardRefreshPolicy.js`）：`realtimeReady = wsConnected && 价格订阅数>0` → market 15s / alerts 60s / kline 30s（mode `sync`）；否则全部 3s（mode `fallback`，reason `websocket_offline` 或 `websocket_without_symbol_subscription`）。计划变化或 `wsConnected` 变化时**重建三个定时器**并 `syncCoreRealtimeSubscriptions`（:816-824）。
- 固定定时：本机时钟 1s；数据流/DQ/来源健康/发布门禁 10s；DQ 趋势+源趋势 30s（:840-851）。
- WS 订阅同步：`!wsConnected && !getConnectionStatus()` → 全部取消并清零订阅数；否则对尚未订阅的 BTC/ETH 订阅（订阅返回假值则不计）。卸载时全部 `unsubscribe`。

### 7. 测试揭示的必须行为
- **B-D7-01** 全局健康：五服务全 healthy 才 success；`sources`/`clickhouse` 任一 warning/error → warning；unknown → info；文案不含"正常"（`views/Dashboard.test.js`）。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`、`tests/app/pages/dashboard/verdict.test.ts`
- **B-D7-02** 每个 Dashboard 读取都传 `{errorFeedback:'inline'}`；单源失败→降级条幅（不泄漏上游错误细节），恢复后条幅消失，状态 degraded→success（同上）。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-03** overview 失败不阻断 dq/health/release-gate 独立读取；403 标"DQ 指标（无权访问）"（同上）。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-04** 趋势：空数组响应=确认为空，清空本地趋势；失败请求保留旧趋势并告警；403 清空并标无权访问（同上）。 ✅ `tests/app/domains/monitor/monitor.test.ts`、`tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-05** 卸载后：初始请求无论成功或失败都不得写 store/创建定时器/订阅；迟到的 WS 回调不得更新；迟到 403 不得擦除新页面写入的价格（同上）。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-06** 趋势去重：在途中重复触发不重复请求（90s 内趋势各仅 1 次）；共享在途的 K 线结果仍被接受（同上）。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-07** 报价：真实 0 保留；列表缺 ETH → `empty` 且清 store；失败保留旧价并标 stale，耗时置 null；null/空串 change/volume 解析为 null；401/403 清价并忽略推送；仅成功读取恢复；迟到 HTTP 不覆盖新推送且不重置耗时；推送缺 change 时 change 为 null（同上）。 有意变更 → 09 M39：不展示请求耗时；无权读取时丢弃数据并写「无权访问」；其余规则保留。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-08** 未读数：`{data:-1}`、`{data:false}`、`{data:1.5}`、`{code:403,data:5}` 均保持原计数（同上）。 ✅ `tests/app/domains/alerts/alerts.test.ts`、`tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-09** 节奏：WS 就绪时 10s 内无 market/kline 重拉，30s 内 market 共 3 次(含初始与15s×2)/kline 2 次，60s 预警共 2 次(初始+60s，数据流刷新不再重复拉预警列表)；WS 不可用时 3s 内再拉一次（同上）。 有意变更 → 09 M39：断线不改变节奏——监测 10 秒，预警、趋势与 K 线 30 秒，报价靠推送并以 5 秒 REST 兜底。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-10** 推送价应用到核心卡片；Flink 多作业取 RUNNING（4,321 示例）；发布门禁三种缺口(证据不可用/不可读/缺 dqQuarantine)事件态均为 UNKNOWN 且来源"发布门禁"（同上）。 ✅ `tests/app/domains/monitor/monitor.test.ts`、`tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-11** 部分来源降级≠整页失败；10 源全失败才整页 error 且 retryable（同上）。〔审校修正〕 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-12** 资产卡：仅 stale/缺时间/error 才显示状态行；change=0 显示`+0.00%`；清空后无`$`与涨跌色（`components/DashboardAssetMetricCard.test.js`）。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-13** 概览条：显示行情源/ClickHouse 状态点，未知状态文案为"待确认"而非"异常"；预警卡点击发 `open-alerts`；展示"严重:2/高:3"、总处理、耗时（`DashboardOverviewStrip.test.js`）。 有意变更 → 09 M39：不发 `open-alerts`、不展示耗时；读不到的阶段写「状态未知」，不写「异常」。 ✅ `tests/app/domains/alerts/alerts.test.ts`、`tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-14** 价格图卡：周期按钮发 `interval-change`；选择器更新/变更/加载事件分别转发（`DashboardPriceChartCard.test.js`）。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-15** 预警卡：有数据时有活动指示；“查看全部”发 `open-alerts`（`DashboardLatestAlertsCard.test.js`）。 有意变更 → 09 M39：`/alerts` 上线（B3）前不提供「查看全部」；未读的预警逐条写「未读」。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-16** DQ 面板：UNKNOWN→warning 标签；原因串翻译；不泄漏 `releaseGateDqQuarantine`；默认显示"自动托管"；非数组趋势不崩溃（`DataQualityPanel.test.js`）。 ✅ `tests/app/domains/monitor/monitor.test.ts`、`tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-17** AnimatedNumber：首次不动画；更新 250ms 缓出；减少动态时直更；卸载取消（`AnimatedNumber.test.js`）。 有意变更 → 09 M39：不做数字动画，推送到达后的下一帧直接显示新值。 ✅ `tests/app/pages/dashboard/dashboard-page.test.tsx`
- **B-D7-18** E2E（`tests/e2e/dashboard.spec.js`）：T01 直达不跳登录；T05 BTC 卡 65,000.00→(change 0)`+0.00%`→空列表"暂无数据"/无`$`→恢复 `+2.50%`；T07 无 WS 时 market/kline 持续 fallback 轮询；T08 overview 约 10s 刷新；T09 WS 在线时停止 fallback 轮询并消费推送(66,666.66, +4.56%)；T10 暗色模式 WCAG A/AA；降级警告在暗色下可读且保留其余内容（标题"DQ 趋势"相关警告）。**注意**：T07 标题写"10 秒"，实际代码 fallback 为 3s，仅断言"11 秒内有新增"，标题已过时。 ✅ `tests/e2e/dashboard.spec.ts`

### 8. Vue 实现中的缺陷与坏味道
1. **服务状态双写口径冲突**：Dashboard 把 kafka/flink 非 RUNNING（含 STARTING/缺失）一律记 `warning`；全局布局把 `UNKNOWN|STARTING` 记 `unknown`。两处各自轮询（10s vs 布局间隔）互相覆盖，状态点会闪烁。`clickhouse`、`sources` 只有布局写，Dashboard 页面无法独立保证（`useDashboardWorkspace.js:593-653` vs `features/layout/AppLayoutWorkspace.vue:299-345`）。
2. **DQ 面板五组属性从未接线**（quarantine/remediation/history/manualOverride/acknowledgement）：界面恒显示"未触发/无/自动托管/待确认/隔离事件 0"，会被误读为"系统自动托管、无隔离事件"的真实结论。这是误导性默认值（`DataQualityPanel.vue:141-173` 默认值；`DashboardWorkspace.vue:45-51` 未传）。
3. **严重/高预警计数仅统计当前页 10 条**，却与全量 `activeAlerts(total)` 并排展示，口径不一致（`useDashboardWorkspace.js:534-536`）。且 `activeAlerts` 实际是"总记录数"，不是"未处理预警数"。
4. `latestAlertTime`、`newAlerts`、`btcVolume/ethVolume`、`totalProcessed` 之外的若干字段（`dataFlow.throughput` 已用）写入后无人展示，属死状态；`coreData.latestAlertTime` 初值 `new Date()` 会让"最新预警时间"看起来总是现在（`:105,538-540`）。
5. 管道条 Kafka 阶段值在 `consumerLag>0` 时是"积压量"，否则回退"累计接收量"，同一格语义随条件切换，且"数据采集"与 Kafka 在无 lag 时数值相同；`alertsGenerated` 取预警总数，并非管道产量（`:581-591,546`）。
6. fallback 模式下 **预警列表(10 条分页)和 K 线也以 3s 轮询**（`dashboardRefreshPolicy.js:27-32`），未读数同步每 3s 一次，请求量大（注释亦承认"避免轮询洪峰触发限流"，却只对数据流放宽）。
7. `loadKlineData` 双层 try/catch 冗余、`klineData.value = []` 判断自相矛盾（`:481-483`）；`resolveDashboardRefreshPlan` 的 `mode/reason` 页面从不使用。
8. 前端 `normalizeTrendLimit` 上限 1200 而后端夹到 500（`api/monitor.js:40-44` vs `MonitorController.java:122-127`），契约不一致；DQ 趋势后端 `ORDER BY ts DESC` 并由前端 reverse，若后端排序变化将悄悄翻转图表。
9. `systemHealth` 无法产生 `offline`，而页面映射仍保留 `danger/"服务异常"` 分支，该分支不可达；服务 `error` 也只会呈现为 `warning`"部分降级"（`stores/index.js:129-143`）。
10. `DashboardWorkspace` 内的 `dashboardState` 以 Vue 视图层计算，e2e/单测依赖 `wrapper.vm` 暴露内部（组件边界泄漏）；`el-col :lg="24"` 单列无意义。
11. e2e T07 标题与实现不符（10 秒 vs 3 秒）。
12. `onSymbolsLoaded` 直接改写 store 的 `symbols` 字段（绕过 action）；`marketStore.symbols` 被 Dashboard 与 Market 双方写入，来源不同（见 Market 域）。

### 9. 重设计机会（建议）
1. 把"系统健康"收敛成一个**单一状态来源**（全局健康 store），Dashboard 只读展示，避免两处各自轮询、各自映射。
2. 预警卡改为"未处理/严重/高"全量统计（后端 `/alerts/statistics`，`api/alert.js:100-106`），并把预警计数与未读数区分展示。
3. DQ 面板接入已有后端的 incident/remediation/ack 端点（只读），或在无数据时显示"未接入/待确认"而不是看似正常的默认值。
4. 管道条每段用同一口径（速率或累计）并标注单位与数据新鲜度；陈旧时置灰。
5. 实时断开时给出明确的"实时已断开，改为轮询"提示，并统一 fallback 节奏（预警/K 线不必 3s）。


---

## 行情中心 Market（/market，route name `Market`；`router/index.js:74-83`，meta：title"行情中心"、eyebrow MARKET、description"多源融合行情、K 线、价差与信任度评分，跨交易所一致视角。"，navigationGroup"观察"，图标 TrendCharts）

### 1. 定位
- 面向行情观察者/分析员：在一页内看到自选交易对的融合行情卡片、**多源报价对比（各源价格、融合权重、滚动信任快照、与融合价偏差、连通性）**、可叠加模型信号与支撑/压力位的 K 线图、永续资金费率与期现基差洞察，并可维护自选交易对。
- 访问控制：路由 meta 未声明 `roles`（`router/index.js:74-83`），任何登录用户可进入；数据接口 401/403 时列表进入 `permission-denied` 且不提供重试（`useMarketWorkspace.js:90-113`）。
- 顶部动作：Copilot 启动按钮，上下文 `kind:'MARKET'`、`symbol`=当前 K 线交易对、`sourceRoute:'/market'`、`label:'来自行情中心 · <symbol>'`、`initialMessage:'请结合当前 K 线、预警、套利、资金费率和模型特征，对该交易对进行只读研判。'`（`features/market/MarketWorkspace.vue:5-14`）。
- 页头"元信息"为 `MarketSummaryStrip`：监控币种数(= `marketData.length`，未过滤)、上涨数、下跌数（三项，**不含总成交量**，测试要求）。

### 2. 数据来源
所有读取均传 `{errorFeedback:'inline'}`（页面自己展示错误）的有：getMarketList、getMarketKline、getMarketPrice、getSourceHealth、getFundingRateHistory；`getKlineData`、偏好类、分析类调用未传（`getKlineData` 内部吞错并返回 `UNAVAILABLE`）。

| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getUserSymbolPreferences` (`api/userPreference.js:56`) | GET /user/symbols（后端 `UserSymbolController`） | — | 挂载；`addCustomSymbol` 成功后再次调用 | 无轮询 | `selectedSymbols`(必须是非空字符串数组，否则抛"用户交易对偏好响应格式无效")、`availableSymbols[{symbol,displayName,baseCurrency,quoteCurrency}]`、`maxSelectable`(默认 20)（`useMarketWorkspace.js:405-443`） |
| `getUserSupportedQuoteCurrencies` | GET /user/preferences/symbols/quote-currencies | — | 挂载（与上并行） | 无 | `[{quoteCurrency}]`（每项须有非空 `quoteCurrency`，否则整体无效） |
| `updateUserSymbolPreferences(symbols)` | PUT /user/symbols | body `{symbols:[…]}` | 偏好弹窗"保存" | — | 响应只要求含 `selectedSymbols` 数组；后端返回 `{selectedSymbols}`（空列表时后端返回默认 4 个，但**前端不使用返回值**） |
| `addCustomUserSymbolPreference(symbol, quote)` | POST /user/preferences/symbols/custom | body `{symbol, quoteCurrency}` | 弹窗"自动校验并添加" | — | `selectedSymbols`、`maxSelectable`、`addedSymbol`（后端另有 `alreadySelected`，前端未用） |
| `getMarketList` | GET /market/list | 无参 | 挂载；轮询；手动刷新；保存偏好后 | **WS 实时就绪：15s（静默）；否则 3s（非静默）**（见 6） | 兼容数组/`{data}`/`{records}`/`{list}`（`api/market.js:86-117` 已解包为数组）；每行 `symbol`、`price`‖`lastPrice`、`change24h`、`volume24h`‖`volume`、`high24h`、`low24h`、`quoteVolume24h`、`timestamp`。后端 `MarketDataDTO` 另有 `changePercent`、`updateTime` |
| `getMarketPrice(symbol,'fused',sources)` | GET /market/price | `symbol`=对比交易对；`source=fused`；`sources`=已选源逗号串（**前端永远传，默认 okx,binance,bybit**） | 挂载；对比交易对/来源变化；轮询；"刷新"；顶栏全局"更新行情" | 与行情列表同一定时器（15s/3s） | `price`、`quoteOrigin`、`timestamp`、`confidence`、`sourceCoverage`、`selectedSourceCount`、`connectedSourceCount`、`sourcePrices{src:price}`、`sourceWeights{src:w}`、`sourceRollingTrust{src:snapshot}`（`useMarketWorkspace.js:764-805`）。后端另返回 `sourceTrust`、`sourceEventTimes`、`changePercent`、`missingSources`、`qualityMode`——**本页未使用** |
| `getSourceHealth(sources)` | GET /monitor/sources?sources=… | 已选源（归一后） | 挂载（`autoSelect`）；每次 `refreshSourceComparison`（含轮询） | 同上 | `status`、`available`、`connectedSources[]`、`selectedSourceCoverage`‖`sourceCoverage`、`selectedSourceConnectivity{src:{connected,activeSymbols,stale}}`（`:697-733`）。后端语义见 3.4 |
| `getMarketKline(symbol, interval,'fused',100)` | GET /market/kline | `symbol`=K 线交易对；`interval`；`limit=100`；`source=fused`（后端**忽略** source，只回显） | 挂载；交易对/周期变化；"重试/刷新 K 线"；保存偏好后；返回最新 | **无定时轮询**（K 线只在上述事件刷新，测试可证：15s 内 kline 仅 1 次） | `data.data[]`（兼容 `data[]`、裸数组）：`openTime`、`open`、`high`、`low`、`close`、`volume`（字符串数值，后端 `KlineData` 另有 `quoteVolume`、`trades`，未用） |
| `getKlineData(symbol, interval, {startTime,endTime,limit})` | GET /market/kline/{symbol} | 历史模式：窗口为目标时刻所在 K 线前后各 50 根，`limit=101`，时间为 ISO UTC | URL 带有效 `at` 时代替上一行 | 同上（无轮询） | 返回 `{status:'OK'|'EMPTY'|'UNAVAILABLE', data[], errorCode}`；`UNAVAILABLE` 视为失败；`errorCode` ∈ `market_access_denied`/`market_data_unavailable`/`invalid_market_response` |
| `getFundingRateHistory(symbol)` | GET /market/funding-rates/{symbol} | `hours=720, limit=720`（后端上限 hours≤17520、limit≤2000） | 挂载；K 线交易对变化；卡片"刷新" | 无轮询 | 经 `parseFundingRateResponse` 严格校验（见 3.6）：`latest`、`history[]`、`count`、`provenance`(`OBSERVED`/`NO_SAMPLE`) |
| `getModelSignals(symbol,'',120,timeframe)` | GET /analysis/model/signals | `model` 留空 → 后端走 active-write-path（gate 选中的生效模型）；`limit=120`；`timeframe`=K 线周期 | 挂载；交易对/周期/历史时刻变化 | 无轮询 | `items[]` 每项：`signal`(BUY/SELL/其他)、时间 `ts`‖`signal_ts`‖`signalTs`‖`timestamp`‖`signalTime`、`model_name`‖`modelName`、`score`、`gate_status`‖`gateStatus` |
| `getSupportResistanceLevels(symbol, hours)` | GET /analysis/levels/{symbol} | `hours` 按周期：1m→2、5m→8、15m→24、1h→120、4h→480、1d→720，其余 24（`useKlineOverlays.js:20-21`） | 同上 | 无轮询 | `resistance‖resistance1`、`resistance2`、`support‖support1`、`support2`、`pivotPoint‖pivot`（兼容外层 `{data}`） |
| `SymbolSelector`（Dashboard 使用，Market 不使用） | 同 getUserSymbolPreferences | — | 挂载 | — | `selectedSymbols`；失败降级为默认 6 个并 `devWarn` |

- 本范围内 `api/market.js` 的 `getMarketData`(`/market/data`，带 5s 缓存与过期回退)、`get24hStats`、`getMarketOverview(+Fused)`、`getSymbolList`、`getRealTimePrice`、`getMarketSpread`(`/market/spread`) 均**未被这两页使用**（测试断言价差不再调用 `getMarketSpread`：`views/Market.test.js` "derives source spread from the same price snapshot"）。
- **实时（STOMP）**：对"自选 ∩ 当前行情"的每个交易对订阅主题 `/topic/price/{symbol}`（`utils/websocket.js:328-345`；订阅返回 `{unsubscribe}`，同 symbol 多回调共享一条底层订阅，最后一个取消才真正退订）。payload 用到：`symbol`‖`stdSymbol`、`lastPrice`‖`price`‖`fusedPrice`、`change24h`、`timestamp`（`utils/marketRealtime.js:60-77`）。服务端对同一 symbol 做 100ms 节流（≤10Hz，保留窗口内最早一条，`WebSocketPushService.pushPriceUpdate`）；**前端不再节流**。另监听 WS 事件 `connect`/`disconnect`。
- 与 REST 合并见 3.1。

### 3. 业务规则与派生逻辑
**3.1 行情列表与实时价格合并**
1. 刷新流程 `refreshDataInternal`：取列表 → 以规范化 symbol 去重（保留首次出现）并**丢弃 `price||lastPrice` 解析后 ≤0 的行** → 若本地同 symbol 行的 `timestamp` **严格晚于**响应行（说明期间有推送到达），则该行的 `price/lastPrice/timestamp` 取本地值（其余字段仍取响应）→ 计算 `priceDirection/priceFlash`（与 `previousPrices` 比较，不同则 up/down 并闪烁）→ 数值规范化 → 按自选顺序排序（不在自选内排 99）→ 仅当请求代次仍最新才落入状态（`:558-673`）。
2. 字段规范化：`lastPrice=parseFloat(price||lastPrice||0)`；`change24h` 为 null 保持 null 否则 `Number()`；`volume24h` 取 `volume24h ?? volume`，两者皆无为 null；`high24h/low24h` 真值才 `parseFloat` 否则 null（`:633-645`）。
3. 请求去重：`refreshData` 若已有在途请求直接返回同一 Promise（无论 silent 参数是否不同）；`marketRequestGate`(代次门闩 `createLatestRequestGate`，`begin/isCurrent/invalidate`) 保证只有最新一次请求可写状态；卸载时 `invalidate`。
4. 推送合并 `mergeRealtimePriceUpdate`（`utils/marketRealtime.js:98-148`）：规范化 payload（symbol 去空白/大写/`_`、`/`→`-`；价格接受 number、可解析字符串、数组(取第 2 项)、`{value}`、`{amount}`；`price<=0`/无 symbol → 忽略）→ **只更新已存在于列表的 symbol**（不会新增行）→ 若本地行 `timestamp` 比 payload 新则忽略；**payload 无时间戳按 0 处理，一旦本地行已有时间戳就会被丢弃** → 更新 `price/lastPrice`，payload 有 `change24h`/`timestamp` 时才覆盖 → 方向基于 `previousPrices[symbol] ?? 本地价`。`updated` 为 false 时不触发任何状态变化。
5. 闪烁重置：每次列表更新/推送后（重新）安排 1000ms 定时器，到点把所有行的 `priceFlash=false/priceDirection=null`；连续推送时该定时器被不断重置（见缺陷 8.4）。
6. 实时状态 `isLive = wsConnected && 订阅数>0`，并写到 `wsConnected`；`wsConnected` 为假时数据面板根节点加 `is-realtime-degraded` 样式类。
7. 订阅同步 `syncRealtimeSubscriptions`：WS 未连接 → 取消全部并清零；否则订阅集合 = `userSelectedSymbols` 规范化后的集合（增订缺少的，退订多余的）；`subscribeToPriceUpdate` 返回假值（未连接）则不计。触发点：偏好加载后、保存偏好后、自选数量变化（watch 长度）、WS `connect` 事件、挂载末尾。**订阅集合是"自选"而非"列表中实际行"。**
8. 统计：`upCount/downCount` 仅统计 `change24h` 为有限数且 >0 / <0 的行，**平盘与未知都不计入**（`:244-253`；测试）。
9. 搜索：关键字转大写后 `symbol.includes`；排序：`default`(自选顺序)、`price-asc/desc`(按 `lastPrice`，缺失当 0)、`change-desc/asc`(按 `change24h`，缺失当 0)。
10. 展示窗口（虚拟化）：先显示 `visibleCardCount=20` 张卡，"加载更多"每次 +20，按钮显示"(剩余 N)"。

**3.2 请求竞态/门闩汇总**
- `klineRequestGate`、`marketRequestGate`、`compareRequestGate`、`sourceHealthRequestGate`、`fundingRequestGate`（均为 `createLatestRequestGate`，代次+1 模式，卸载统一 invalidate）；`overlayRequestSequence`（K 线叠加层，另校验返回时交易对与周期仍一致）。
- 对比刷新合并 `comparisonRefreshInFlight`：以 `[compareSymbol, 规范化来源]` 为键，同查询在途时复用同一 Promise（慢请求不被每次轮询重复发起，测试 "慢速同查询刷新合并"）；不同查询则各自发起并靠代次门闩丢弃旧响应。
- 对比快照保留策略：同一查询的刷新**保留旧行并标为 stale**（`compareLoading && rows 有数据`）；查询改变（交易对或来源集合）则**立即清空旧行**，状态 loading（`:753-761`；测试）。

**3.3 多源对比卡（`loadCompareData` + `MarketSourceCompareCard`）— 字段口径**
- 请求：`GET /market/price?symbol=<compareSymbol>&source=fused&sources=<已选源>`。已选源 `normalizedSelectedSources`：小写、去重、仅保留 {okx,binance,bybit}，若为空回退为全部三源（`:297-306`）。可选源固定为 `okx`/`binance`/`bybit`（`sourceOptions`）。
- **融合价 `fusedPrice`**（卡片首指标）：后端 `fusedDetail.fusedPrice`，由 collector `FusionPriceEngine` 产生：对每个源 `effectiveWeight = staticBaseWeight × currentDq × rollingDq × deviationTrust`（`FusionPriceEngine.java:26-28,226`），静态基础权重 okx=1.00、binance=1.05、bybit=0.95（`crypto-common/.../SourceConstants.java:28-32`）；融合价 = **加权中位数**（价格升序累计权重首次 ≥ 总权重一半的那个源的报价，**是某个源的真实报价而不是平均**；总权重为 0 时退化为普通中位数，`FusionPriceEngine.java:389-430`）。**融合价不随用户所选来源改变**（后端注释"融合价仍是系统全局口径"，`MarketRealtimeController.java:67`）；所选来源只影响逐源行、价差、置信度、覆盖率。
- **`quoteOrigin`** → 首指标标签：`FUSED_SNAPSHOT`"融合快照价"、`SOURCE_SNAPSHOT`"单源快照价"、`HISTORICAL_KLINE`"历史 K 线价"、其他/缺失"报价（来源未知）"（`MarketSourceCompareCard.vue:207-214`；测试：不得把历史兜底称为融合价）。
- **价格 `price`**（逐源）：`sourcePrices[source]`；`>0` 才算 `available`，否则价格显示"-"。
- **权重 `weight`**（逐源）：后端 `sourceWeights[source]` 即上述 `effectiveWeight`，**未归一化、不是百分比份额**（量级约 0~1.05），页面以 3 位小数展示；缺失显示"-"。综合信任 ≤0.2 的源会被 collector 整体剔除（不进入价格、覆盖率、置信度），表现为该源无价格行（`FusionPriceEngine.java:43,218-222`）。
- **偏差 `diff` / 偏差% `diffPct`**（逐源）：`diff = 源价 − 融合价`，`diffPct = diff / 融合价 × 100`；融合价无效或该源不可用则为 null（显示"-"）。展示：`diff` 带符号 4 位小数，`diffPct` 带符号 2 位小数加 `%`。
- **价差 `spread` / `spreadPercent`**（头部指标）：仅在**已选源中有价格的源 ≥2** 时计算：`spread = max − min`，`spreadPercent = spread / min × 100`；与逐源价格取自同一快照，不再请求 `/market/spread`（`:773-777`）。显示 4 位小数，百分比括号内 2 位。
- **置信度 `confidence`**：前端因为总是传 `sources`，后端按"显式选择"重算：`confidence = avgDq(已有价格的所选源) × coverage`，`coverage = 有价格的所选源数 / 所选源数`；逐源 dq 缺失按 0.70 兜底；无任何有价源则 0；展示为百分比 1 位（`MarketRealtimeController.java:56-58,194-226`；collector 全局口径同为 `avgDq × coverage`，`FusionPriceEngine.java:123-130`）。
- **覆盖率/参与数**：`connectedSourceCount / selectedSourceCount 源参与融合 · sourceCoverage%`，口径是"所选源中**有有效报价**的个数 ÷ 所选源数"（后端 `enrichSourceSelection`，**以价格是否存在判定，不是心跳连通**）。仅在 `dataState` 为空或 `success` 时显示。
- **时间**：`timestamp` 是**融合快照生成时间**（UTC 字符串），页面转本地时间 `YYYY-MM-DD HH:mm:ss`；与逐源事件时间分别保留（后端 `sourceEventTimes` 未被本页使用）。
- **滚动信任 `sourceRollingTrust[source]`**（`contracts/market.js:21-62` `parseRollingTrustSnapshot` + collector `qualifyRollingTrust`）：
  - 来源：Flink `TrustScoreRollingJob` 1 分钟滑窗写入 Redis 的 `score` 与窗口结束时间 `windowEnd`；融合时由 collector 在"评估时刻 `evaluatedAt`"判定资格，默认最大年龄 `maxAgeMs=300000`（5 分钟）。
  - 后端 `status`：`CURRENT`（score∈[0,1] 且 `windowEnd ≤ evaluatedAt` 且 `evaluatedAt−windowEnd ≤ maxAgeMs`）、`MISSING`、`INVALID`、`FUTURE`、`STALE`、`ERROR`；`effectiveFactor`：CURRENT 时 = score，其余一律 **1（中性默认因子，仅表示降级计算策略，不代表有效评分）**。
  - 前端再校验 `CURRENT`：必须 `windowEnd`/`evaluatedAt`/`maxAgeMs` 均为正安全整数、`windowEnd ≤ evaluatedAt`、`evaluatedAt−windowEnd ≤ maxAgeMs`、`0≤score≤1` 且 `effectiveFactor === score`，否则一律降为 `UNKNOWN`（分数与因子均置 null）；`MISSING/INVALID/FUTURE/STALE/ERROR` 保留原因、分数置 null，仅当 `effectiveFactor===1` 才保留因子 1，否则 null；其他状态 → `UNKNOWN`（测试 `contracts/marketRollingTrust.test.js`）。
  - 界面：`<状态文案> · <score 3 位小数或 ->`；非 CURRENT 时多一行"降级默认因子：<effectiveFactor>"；末行"评估于 <本地时间或 ->"。状态文案：CURRENT"快照时有效"、MISSING"评分缺失"、INVALID"评分无效"、FUTURE"评分时间超前"、STALE"评估时已过期"、ERROR"评分读取失败"、UNKNOWN"资格未知"。
  - 卡片固定说明："滚动信任仅表示快照评估时的资格；默认因子不代表有效评分，也不是预测概率。"
- **综合信任的另一因子 `deviationTrust`**（跨源证伪，σ≥3 时每个 σ 惩罚 0.25，上限 0.80，信号有效期 120s）与综合信任 `sourceTrust` 由后端返回，但本页**没有展示**（待确认是否应在重设计中暴露）。
- **来源连通性**（独立于价格）：`sourceHealth.connectivity[source]` 来自 `getSourceHealth`；若整体 `status==='UNKNOWN'` 或 `available===false`，连通性视为未知（空对象）。逐行：`connected` 仅当为布尔才采纳，否则 null → 文案"状态未知"；`true` → "在线 · N 个"（`activeSymbols` 非负整数，否则"数量未知"）+ `stale` 时附"心跳延迟"标签；`false` → "离线"。来源按钮上的圆点仅 `connected===true` 时点亮。
- **来源健康标签**：`status` 大写：HEALTHY→"Sources Healthy"(success)、DEGRADED→"Sources Degraded"(warning)、UNKNOWN→"Sources Unknown"(danger)、其余→"Sources Starting"(info)。后端 `status` 判定（`SourceHealthEvidenceService`）：活跃交易对=0→STARTING；降级交易对=0→HEALTHY；降级占比≤5% 且全局覆盖率≥最小健康覆盖率→HEALTHY；否则 DEGRADED；快照时间缺失/未来/超过心跳阈值→`available=false`，status 强制 UNKNOWN。健康请求失败：`status='UNKNOWN'`、`error='来源连通状态获取失败，请刷新重试'`、覆盖率 0、连通清空（并显示在卡片顶部作为 `role=status` 的提示，恢复后消失）。
- **来源选择规则**：初始全选三源；首次 `loadSourceHealth({autoSelect:true})` 时，若用户尚未手动改动且有已连通源，则自动选中"已连通且属于三源之一"的源（用 `sourceAutoSelecting` 标志避免把自动选择当作用户操作）；之后用户的任何勾选变化置 `userTouchedSources=true`，**此后健康轮询发现某源断开也不会自动取消勾选**（测试 "保留观察范围，不自动隐藏失败来源"）。选择集变化会立即重新对比+健康。
- **对比交易对**：`compareSymbol` 默认 `BTC-USDT`（`fallbackSymbols[0]`），候选项 = 当前行情列表的 symbol（为空时用自选）；偏好加载/保存后若不在自选内则重置为自选第一个。
- 对比卡 `dataState`：加载中且有旧行→`STALE`（提示"正在刷新，当前展示上次查询快照。"）、加载中无旧行→`LOADING`、有错误：有旧行→`DEGRADED` 否则 `ERROR`（可重试，错误文案"多源价格比较暂不可用，请重试"）、有行→`SUCCESS`、否则 `EMPTY`（"暂无可比较的来源报价"）。失败时清空所有 `compareStats`（融合价/价差/置信度等回到 null）与行。

**3.4 K 线图**
- 图类型：上下两格——上 48% 高度蜡烛图，下 15% 成交量柱；双 X 轴共享类目、`dataZoom` 内置+滑块，**初始显示最后 40% 区间（start 60 → end 100）**；十字准星 tooltip；图例 K线/成交量；标题为 `"<symbol> K线图"`，加载中 `"…（加载中）"`，无数据 `"… (等待数据中...)"`，失败 `"… (加载失败)"`（`composables/klineChartOption.js:67-141`、`useMarketWorkspace.js:856-1013`）。
- 数据：按 `openTime` 升序；蜡烛四元组 `[open, close, low, high]`（ECharts 约定）；成交量柱颜色：`close >= open` 取主题 `color-up` 否则 `color-down`（**涨跌色语义取自主题 token，且随主题切换重新着色**，`watch(resolvedTheme)`）。
- X 轴标签：`1d`→`MM/DD`；`1h`/`4h`→`YYYY-MM-DD HH:mm`；其余→`HH:mm`；均为浏览器本地时间。zone-less 字符串按 UTC 解析（`utils/datetime.js:7-14`）。
- 价格格式（tooltip）：`≥10000`→1 位小数，`≥100`→2 位，`≥1`→4 位，其余 6 位，千分位英文 locale；成交量：≥1e9 `x.xx B`、≥1e6 `M`、≥1e3 `K`、否则 4 位小数，tooltip 后缀"个"；成交量轴简写 `B/M/K` 1 位（`klineChartOption.js:25-65`；测试）。tooltip 行："开/收/低/高"（`param.data` 为 `[idx, open, close, low, high]`）。
- 查询上下文改变时**先清空**旧蜡烛、成交量、markPoint/markLine 与快照，标题置"加载中"，再请求（测试 "clears old candles during a new request"）；晚到的旧请求被代次门闩丢弃。
- 默认周期取全局 `marketStore.klineInterval`，**默认 `1h`**（`stores/index.js:187-189`）；下拉可选 1m/5m/15m/1h/1d（无 4h，但代码对 4h 有格式化/窗口支持）。交易对下拉 = 当前行情列表里的 symbol。交易对 `currentSymbol` 与 Dashboard 共享 `marketStore.selectedSymbol`。
- 点击行情卡的"查看K线图"→ `viewDetail(symbol)` → 仅设置 `currentSymbol`（不滚动页面）。

**3.5 K 线叠加层（信号 + 价位）— 规则**
- 开关：`showSignals`、`showLevels` 默认开，**持久化到 `sessionStorage`**（键 `kline.overlay.signals` / `kline.overlay.levels`，值 `'true'|'false'`；读写均 try/catch，不可用则回退默认）。切换立即重绘（同步 watch）。
- **信号点（markPoint）**：只处理 `signal` 为 `BUY`/`SELL`（大小写不敏感，HOLD 等忽略且不计数）。时间取 `ts‖signal_ts‖signalTs‖timestamp‖signalTime`，经 `parseDateTime` 转毫秒。匹配规则 `matchKlineIndex`：二分查找 K 线 `openTime` 序列，取**最近的开盘时间**，**绝对容差 5 分钟**（与周期无关），超出视为不在窗口 → 丢弃。BUY：箭头 `arrow`，锚在该根 K 线 **low**，绿(`color-up`)，标签在下方；SELL：`pin` 旋转 180°，锚在 **high**，红(`color-down`)，标签在上方；描边 `color-bg-elevated`。点集按 K 线时间升序排列（API 返回按时间倒序，摘要"最近信号"取最后一个）。悬浮提示：`<BUY|SELL> 信号 / 模型: <model_name|—> / 评分: <score 3 位小数|—> / Gate: <gate_status|—>`。
- `signalCount`（复选框文案"信号 (N)"）= 可在当前窗口画出的 BUY/SELL 数。头部标签"最近信号：BUY/SELL"（success/danger，plain）仅当信号开启且有信号时出现，取 `markPoint.data` 最后一个。
- **价位线（markLine）**：水平虚线，价格必须有限且 >0：R2（`color-down`，宽 1）、R1（`color-warning`，1.5）、PP（`color-cognition`，1.5）、S1（`color-up`，1.5）、S2（`color-success-hover`，1），标签 `R1 <价>` 等，位置 `insideEndTop`，`silent`，无端点符号；绘制顺序 R2→R1→PP→S1→S2（测试断言 y 序列 `[110,105,100,95,90]`）。
- 价位语义（后端 `AnalysisService`）：**经典 Pivot Points**，基于最近 `hours×60` 根 1 分钟 K 线的区间最高 H、最低 L 与最新收盘 C：`PP=(H+L+C)/3`、`S1=2PP−H`、`S2=PP−(H−L)`、`R1=2PP−L`、`R2=PP+(H−L)`；后端字段 `support`=S1、`resistance`=R1。窗口小时数随 K 线周期缩放以匹配视窗（1m→2h … 1d→720h）。无 K 线时后端返回空价位。"支撑/压力"复选框在 `!hasLevels` 时禁用。
- 历史模式（URL 带 `at`）：信号复选框与价位复选框均禁用；**实时支撑/压力与信号点不叠加**，只画一条名为"目标时刻"的竖线（`xAxis=focusIndex`），无命中 K 线则不画。
- 叠加层独立拉取（`Promise.allSettled`，任一失败不影响另一，失败即清空对应数据）；成功后调用 `applyAndForward`；无 K 线快照时输出空 overlay（防止箭头悬空）；请求返回时若交易对/周期已变或 scope 已销毁则丢弃（测试 "ignores stale overlay responses"、"does not forward a late overlay"）。
- 信号与价位在 K 线每次刷新后会被重新注入（因为 `fetchKlineData` 末尾调用 `applyAndForward`），不再单独轮询。

**3.6 历史窗口聚焦（来自预警/证据下钻）**
- URL `?symbol=&at=`：`at` 必须是**正整数毫秒时间戳**（数字或纯数字字符串），ISO 字符串不被接受（返回 null → 非历史模式）。`klineFocusWindow(at, interval)`：按周期时长 `duration`（1m/5m/15m/1h/4h/1d）取目标所在 K 线开盘 `center = floor(at/duration)×duration`，窗口 `[center−50·duration, center+50·duration]`（UTC ISO），`limit=101`（`klineFocus.js`）。`focusedCandleIndex` 取**包含目标时刻的那根**（`open ≤ at < open+duration`），不是最近邻（测试）。
- 状态文案（`klineFocusStatus`，`role=status` 条）：加载中"正在加载历史窗口：<本地时间>"；命中"历史窗口 · 已定位 <时间>（本地）"；未命中"历史窗口 · 目标 <时间> 无对应 K 线"；空"历史窗口暂无数据：<时间>（本地）"；失败"历史窗口加载失败，请重试或返回最新行情"；非历史失败"K 线加载失败"。
- `returnToLatest`：`historicalAt=null`，并 `router.replace` 去掉 `at/alertId/evidenceNodeId/evidenceNodeType`（**保留 `symbol` 等其他 query**，测试期望 `{query:{symbol:'ETH-USDT'}}`）。
- `applyRouteFocus`：规范化 `?symbol`，若不在自选则**临时插入自选首位**（避免被偏好加载重置），设为当前交易对；`historicalAt = focusWindow(at, 当前周期)?.timestamp ?? null`。挂载时在偏好加载完成后调用；之后 `symbol/at` query 变化也会再次调用（初始加载完成后）。`alertId/evidenceNodeId/evidenceNodeType` 本页**不消费**，仅在返回最新时清除。

**3.7 资金费率洞察（`MarketFundingInsightCard`）**
- 数据口径（后端 `FundingRateHistoryService` / `BinanceFundingRateSource`）：**仅 Binance 永续**（`fapi/v1/premiumIndex`），UTC 小时桶幂等入库（每小时一条，`provenance=OBSERVED`；无记录 `NO_SAMPLE`）。`fundingRate`=最近一期资金费率（小数，非百分数）；`annualizedRate = fundingRate × (8760 / fundingIntervalHours)`（**简单年化**，不复利、不代表收益）；`basis = markPrice − indexPrice`，`basisRate = basis / indexPrice`；`latest` 是 `history` 的第一条（最新在前）；`nextFundingTime` 为下次结算时间。
- 前端强校验 `parseFundingRateResponse`：`symbol` 为字符串、`history` 为对象数组、`count` 为非负安全整数且等于 `history.length`、`provenance` 只能 `OBSERVED|NO_SAMPLE`；`NO_SAMPLE` 要求 `count=0` 且无 `latest`；`OBSERVED` 要求 `count>0` 且 `latest` 为对象；违反即抛"资金费率响应格式无效"。`NO_SAMPLE` 时 `latest` 补为 null。
- 指标卡四项：当前费率 `fundingRate×100`，4 位小数 + `%`，副标"每 N 小时"（N=`fundingIntervalHours`）；年化折算 `annualizedRate×100`，2 位小数，副标"简单年化，不代表收益"；期现基差 `basisRate×100`，3 位小数，副标 `<markPrice> / <indexPrice>`（zh-CN 最多 4 位小数）；下次结算 `nextFundingTime` 格式 `MM-DD HH:mm`，副标 `<exchange> · <source>`。缺失/不可解析一律显示"—"，**真实 0 显示 `0.000%` 等**，不得伪装（测试）。颜色倾向：>0 正向色、<0 负向色、0/空中性。
- 折线图：需 ≥2 个带有效 `bucketTime` 的历史点才画；**历史按最新在前返回，图里 `reverse()` 变成时间升序**；两条线"资金费率"、"基差率"（百分比，tooltip 4 位小数 + `%`），缺失值保留断点（null），0 保留；X 轴 `MM-DD HH:mm`；无时间记录被丢弃（测试）。
- 页脚："数据来自后端小时事实，共 N 个样本；资金费率、基差和年化仅用于风险研判，不构成收益承诺。"
- 请求失败：清空 latest/history/count，`provenance='NO_SAMPLE'`，`fundingError=<message>`；`fundingDataState`：加载中→LOADING；有错误：有历史→DEGRADED 否则 ERROR；有历史→SUCCESS；否则 EMPTY。刷新触发：挂载、**K 线交易对变化**（仅 symbol 变化，周期变化不触发）、手动"刷新"。

**3.8 自选交易对（偏好）与计价币**
- 持久化：服务端按 (租户, 用户) 存储，`sortOrder` = 提交数组下标；`maxSelectable` 固定 20（后端 `UserSymbolPreferenceService.MAX_SELECTABLE`）；PUT 校验：去重、≤20、必须都在后端"可用池"内，否则 400"包含无效交易对: …"；提交空列表时后端清空并返回默认（优先主流币，最多 4 个）。
- 加载（`loadUserSymbolPreferences`）：规范化后的 `selectedSymbols`；`availableSymbols` 非空则覆盖候选项；选中为空则取候选前 4 个；若当前 K 线交易对/对比交易对不在自选内则重置为自选第 1 个（无则 `BTC-USDT`）；加载失败仅 `devWarn`，**回退到内置默认 `BTC-USDT, ETH-USDT, BNB-USDT, SOL-USDT`**。
- 前端符号规范化 `normalizeSymbol`（页面本地实现）：去空白、大写、`_`/`/`→`-`；含 `-` 则直接返回；否则先用"自定义计价币"后缀匹配，再用已知计价币（后端列表 + 默认 `USDT/USDC/BTC/ETH`，按长度降序）后缀匹配拆分，最后兜底仅识别 USDT。
- 计价币：`quoteCurrencyOptions` 来自后端（`getSupportedQuoteCurrencies(true)`），当前选择不在列表时重置为列表第 1 个；加载失败降级为 `USDT/USDC/BTC/ETH`。
- **保存**（`savePreferenceSymbols`）：规范化去重；空 → 提示"至少选择一个交易对"；超过 `maxSelectable` → "最多可选择 N 个交易对"；调用 PUT；成功后用**本地提交值**更新自选、必要时重置当前/对比交易对、关闭弹窗、提示"交易对偏好已保存"、同步订阅、依次刷新行情→K 线→对比；失败（含 401/403）：显示 `response.data.message` 或"保存失败"，**弹窗保持打开、不改动当前交易对、不动 WS 订阅**（测试）。
- **添加自定义**（`addCustomSymbol`）：空输入 → "请输入交易对"；已编辑数量 ≥ 上限 → 提示上限；调用 POST（后端 `SymbolConfigService.ensureCollectableSymbol` 校验，不存在则新建 `SymbolConfig`（入交易对池）；已选则 `alreadySelected`；服务端已选数 ≥20 报错）；成功后把返回的 `addedSymbol` 补进候选项、把返回的 `selectedSymbols` 同时写入"编辑中"与"已生效自选"，清空输入、重新加载偏好、提示"已添加 <symbol>"；失败提示 `response.data.message` 或"交易对校验失败，请检查输入或联系管理员开放候选池"。**注意：添加成功即在服务端落库，不依赖随后点"保存"，且取消弹窗不会回滚**（见缺陷 8.7）。
- 弹窗打开时 `editingSelectedSymbols` = 当前自选副本；勾选集合的**勾选顺序**决定保存时的 `sortOrder`（即默认排序）。

**3.9 刷新与轮询策略汇总（Market）**
- 计划 `resolveMarketRefreshPlan`（`utils/marketRefreshPolicy.js`）：`realtimeReady = wsConnected && 订阅数>0` → `sync`，间隔 **15000ms**；否则 `fallback`，间隔 **3000ms**。
- 定时器内容：每个 tick 同时执行 `refreshData({silent: mode==='sync'})` + `refreshSourceComparison()`（对比价 + 来源健康）。**K 线、资金费率、叠加层不在定时器内。**
- 重建定时器的时机：`refreshPlan` 变化（watch）、WS `connect`/`disconnect` 事件、自选数量变化、挂载末尾（会有重复重建，见缺陷 8.9）。
- 手动入口：顶栏全局"更新行情"按钮通过 `inject('pageRefresh')` 调用本页 `refreshWorkspace` = `refreshData + refreshSourceComparison`（并与布局的头部价格刷新并行）；卸载时只在 `pageRefresh.value` 仍是本页函数时才撤销（测试）。页面本身**没有暂停/恢复控件**（e2e 断言不存在"暂停"按钮）。
- 初始加载顺序：并行(偏好, 计价币) → `applyRouteFocus` → `loadSourceHealth({autoSelect:true})` → `refreshData()` → 并发 K 线、资金费率、对比、叠加层 → 同步订阅 → 开定时器；任一阶段抛错记入 `loadError`；`initialLoading` 在 finally 置假。

**3.10 页面级状态映射（行情列表）**
`marketDataState`：HTTP 401/403 → `PERMISSION_DENIED`（`data=null`，不可重试）；`initialLoading||loading` → `LOADING`；`loadError` 且已有数据 → `DEGRADED`；`loadError` 且无数据 → `ERROR`；过滤后有数据 → `SUCCESS`；否则 `EMPTY`。`retryable` = 有错误且非权限且(无状态码 或 408/429/≥500)。成功刷新清除 `loadError` 与状态码。响应格式非法（非数组等）→ 视为错误而非"空列表"（测试 "does not treat an invalid response as a successful empty list"）。

### 4. 界面清单
**区块（自上而下）**
1. 页头动作：Copilot 启动按钮。
2. 元信息条：监控币种 / 上涨 / 下跌。
3. 数据面板（整体；WS 断开时带降级样式类）：
   a. **多源价格对比卡** `MarketSourceCompareCard`
      - 头：标题"多源价格对比" + 来源健康标签；右侧：对比交易对下拉(160px)、"刷新"按钮(带 loading)。
      - 顶部提示行（有 `sourceHealth.error` 才显示）。
      - 来源选择行：三枚复选按钮 OKX/BINANCE/BYBIT（左侧圆点=在线）+ 覆盖文案 `a/b 源参与融合 · x.x%`（仅 success 或无 dataState）。
      - 四个头部指标（主）：融合/单源/历史价（`$ 价格`，≤0 或缺失显示"-"）、价差(4 位 + 括号内 %)、置信度(%)、时间。
      - 说明文案（滚动信任）。
      - 表 **逐源对比表**（小尺寸）：来源(圆点+大写名，120px) / 价格(右对齐，`$ x.xx`) / 权重(3 位小数) / 滚动信任（快照）(三行：状态·分数、降级默认因子、评估于，min 210px) / 连通(在线·N个+心跳延迟标签｜离线｜状态未知) / 偏差(带符号 4 位) / 偏差%(带符号 2 位 `%`)。无排序/筛选/行操作；行顺序 = 已选源顺序(规范化后)。
   b. **实时行情卡**（`el-card`）：标题"实时行情" + `N 个交易对` 标签；搜索框(150px, 可清除, 占位"搜索交易对")、排序下拉(默认排序/价格升序/价格降序/涨幅排序/跌幅排序，aria"行情排序方式")、"自选交易对"按钮(设置图标，打开偏好弹窗)。
      - 行情卡网格 `MarketTickerGrid`（响应式 1/2/3/4 列）：每张卡——交易对(首字母图标+全名) + 涨跌 tag；主价格 `formatPrice(lastPrice, 2, 8)`（2~8 位小数）+ 计价币单位 + 上/下箭头(随最近一次变化方向)；涨跌行(↑/↓ + `±x.xx%`，无数据 `--`)；四项次指标：24H最高、24H最低（缺失 `--`）、`24H交易量 (BASE)`、`24H成交额 (QUOTE)`（`formatVolume`：K/M/B 缩写两位小数）；底部按钮"查看K线图"（aria `查看 <symbol> K线图`）。涨跌方向：`change24h` 非有限或为 0 → `flat`（灰/无箭头）。闪烁样式 `price-flash`。
      - 网格内状态：`LoadErrorPlaceholder`（骨架 6 行；空文案"当前没有可展示的市场数据"+按钮"重新加载"；降级警告"行情列表同步失败，现有行情尚未完成重新核验。"）。有更多时尾部按钮"加载更多 (N 剩余)"。
   c. **K 线卡** `MarketKlineChart`：标题"K线图 - <symbol>" + 最近信号标签；控制区：信号复选框(`信号 (N)`，历史模式禁用，提示文案随有无信号而异)、"支撑/压力"复选框(历史模式或无价位时禁用)、交易对下拉(140px, aria"K 线交易对")、周期下拉(110px, aria"K 线周期": 1分钟/5分钟/15分钟/1小时/1天)；`role=status` 状态条(仅有 `focusStatus` 时)含"重试 / 刷新 K 线"、历史模式下的"返回最新行情"；500px 高图表，加载时蒙层。
   d. **资金费率洞察卡**：标题"资金费率与期现基差" + 来源标签("已观测小时事实"success｜"暂无样本"info)，"刷新"按钮；内容：加载骨架(3 行，仅 `loading && !latest`)｜错误提示"资金费率数据加载失败"+描述｜空态"暂无已观测资金费率样本"｜四指标 + 折线 + 页脚说明。
4. **自选交易对弹窗**（520px，标题"自选交易对"）：说明"仅显示你选择的交易对。你可以直接输入交易对，系统会自动校验映射与数据源后加入自选。最多可选 N 个。"；自定义表单：计价币下拉(120px, 可清除, 占位"计价", aria"自定义交易对计价货币") + 输入框(占位"输入 BTCUSDT / BTCUSDC / ETHBTC"，回车提交) + 按钮"自动校验并添加"(loading)；候选项复选框组（两列，显示 `symbol`）；底部"取消"（直接关闭，不提示未保存）/"保存"(loading)。

**操作清单**
| 操作 | 效果 | 二次确认 | 反馈 |
|---|---|---|---|
| 行情卡"查看K线图" | 设置当前 K 线交易对（触发 K 线/资金费率/叠加层重载） | 无 | — |
| 搜索/排序/加载更多 | 纯前端过滤/排序/扩展可见数 | 无 | — |
| 对比卡"刷新" / 顶栏"更新行情" | 重取对比价+来源健康（顶栏另重取行情列表） | 无 | 对比卡 loading / stale 提示 |
| 来源复选 | 改变观察来源集合，立即重取对比 | 无 | — |
| K 线"重试 / 刷新 K 线" | 重取 K 线（当前模式） | 无 | 状态条文案 |
| "返回最新行情" | 清除历史模式及相关 query | 无 | — |
| 信号/价位复选 | 显隐叠加层，sessionStorage 记忆 | 无 | — |
| 资金费率"刷新" | 重取资金费率 | 无 | 骨架/错误提示 |
| 偏好"保存"/"自动校验并添加" | 见 3.8 | 无二次确认 | ElMessage 成功/警告/错误 |

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载（行情） | 首次/非静默刷新：行情卡区域整体变骨架（`dataState=LOADING` 优先于 `loading` 属性）；**注意 fallback 轮询下每 3s 都会触发**（见缺陷 8.1） |
| 空（行情） | `EMPTY`："当前没有可展示的市场数据"+"重新加载"；搜索无匹配同样是 EMPTY（测试区分"无匹配"与"失败"） |
| 错误（行情） | 无数据时整块错误+（可重试时）"重新加载"；有旧数据时 `DEGRADED`：保留卡片并显示警告条 |
| 权限不足 | 401/403：`permission-denied`，数据置空，无重试，文案"请联系管理员确认访问权限。" |
| 数据陈旧 | 对比卡同查询刷新中显示"正在刷新，当前展示上次查询快照。"；K 线无陈旧标记；行情行靠 `timestamp` 但页面不展示时间；每行价格闪烁 1s |
| 实时断开 | `wsConnected=false` → 面板降级样式类、轮询 3s、订阅清空、`isLive=false`；页面无文字提示（旧的"下次同步/下次轮询"文案已被测试要求移除） |
| 部分失败 | 各卡片独立：对比卡错误、来源健康错误提示条、K 线失败标题、资金费率错误提示、叠加层失败静默清空 |
| K 线空 | 标题"…(等待数据中...)"，图无数据 |
| 历史窗口 | 状态条 + 禁用叠加复选 + "目标时刻"竖线 |

### 6. 交互与跨页联动
- **URL query（入站）**：`symbol`（规范化，必要时临时加入自选）、`at`（毫秒时间戳字符串）、`alertId`、`evidenceNodeId`、`evidenceNodeType`（后三者本页只在"返回最新"时清除）。入站来源：预警页 `handleViewChart`（`symbol`+`at`+`alertId`）和证据下钻 `handleWhyDrilldown`（另带 `evidenceNodeId/Type`，缺交易对或有效时间则在预警页提示而不跳转）——`features/alerts/AlertsWorkspace.vue:246-285`，均 `router.push({name:'Market', query})`。
- 出站：Copilot 启动上下文（见 1）；无其他跳转。
- 共享内存状态：`marketStore.selectedSymbol`（与 Dashboard 共享）、`marketStore.klineInterval`（仅 Market 使用，默认 1h）。
- 本地持久化：仅 `sessionStorage` 的两个叠加开关；自选在服务端；搜索词/排序/来源选择/对比交易对不持久化。
- 无键盘快捷键（仅偏好弹窗自定义输入框回车 = 添加）。
- 全局：顶栏"更新行情"通过 `provide/inject('pageRefresh')` 与本页联动。

### 7. 测试揭示的必须行为
- **B-M7-01** 对比：同查询刷新保留旧快照并标 stale，换交易对/来源立即清空旧行并 loading，旧响应不得覆盖新结果（`views/Market.test.js`）；来源健康同理，旧响应不得覆盖；慢速同查询刷新合并为一次健康请求；价格请求失败显示可重试错误而非空表，恢复后显示指标；失败状态下不显示覆盖文案（`MarketSectionComponents.test.js`）。 ✅ `tests/app/pages/market/market-page.test.tsx`
- **B-M7-02** 来源健康失败：status=UNKNOWN、连通清空、错误提示可见、恢复后消失；卸载后迟到响应不改状态。健康轮询发现来源断开时**保留用户观察范围**，仅更新连通信息。 ✅ `tests/app/pages/market/market-page.test.tsx`
- **B-M7-03** 连通性独立于价格：未知/离线/在线·0 个/在线·数量未知/整体 UNKNOWN 时全部回到"状态未知"；`connected` 非布尔视为未知。 ✅ `tests/app/pages/market/market-page.test.tsx`
- **B-M7-04** 价差由同一份价格快照派生（示例 10 与 10%），不再调用 `getMarketSpread`；信任元数据与缺失值在刷新间保持（不显示成 0）。 ✅ `tests/app/domains/market/model/workbench.test.ts`、`tests/app/pages/market/market-page.test.tsx`
- **B-M7-05** 融合价标签随 `quoteOrigin` 变化，历史兜底不得称"融合"；缺失融合指标显示"-"且覆盖率不出现"0.0%"。 ✅ `tests/app/domains/market/model/workbench.test.ts`、`tests/app/pages/market/market-page.test.tsx`
- **B-M7-06** 滚动信任：`CURRENT` 边界时刻与真实 0 分保留；自相矛盾的 CURRENT（score 缺失/布尔/evaluatedAt 早于 windowEnd/maxAge 为 0/effectiveFactor≠score）一律降为 UNKNOWN；非 CURRENT 状态删除分数但保留原因与因子 1；未知状态携带默认因子也不算有效评分（`contracts/marketRollingTrust.test.js`）。 ✅ `tests/app/domains/market/model/workbench.test.ts`
- **B-M7-07** 顶栏刷新同时拉取行情、对比、健康，卸载后撤销入口。 有意变更 → 09 M43：没有顶栏刷新；各区块按自己的节奏刷新，卸载后不再请求、不再写入。 ✅ `tests/app/pages/market/market-page.test.tsx`
- **B-M7-08** K 线：新查询时清空旧蜡烛并忽略卸载后到达的完成；历史窗口调用 `getKlineData`（ETH-USDT、`1h`、UTC 窗口 `2026-09-16T08:00` ~ `2026-09-20T12:00`）、定位成功/空窗口提示、返回最新后清除 `at` 等并保留 `symbol` 且恢复调用 `getMarketKline`；蜡烛与成交量使用同一涨跌色语义；窗口为 target 所在 K 线前后各 50 根，`limit=101`，取"包含目标的 K 线"，非法目标（null/''/false/-1/Infinity/'invalid'）返回 null（`klineFocus.test.js`）。 ✅ `tests/app/domains/market/model/candle.test.ts`、`tests/app/pages/market/market-page.test.tsx`、`tests/e2e/market.spec.ts`
- **B-M7-09** 叠加层：BUY 锚 low、SELL 锚 high 且颜色取主题；窗口外信号丢弃；兼容时间字段别名且 HOLD 不计数；价位请求窗口随周期（1m→2、1h→120）；markLine 5 条且颜色/顺序固定；关闭信号不丢数据，再开恢复；开关状态跨实例持久（sessionStorage）；空快照清空 overlay；换交易对后旧响应忽略；API 失败不抛错并清空；scope 销毁后迟到响应不转发（`useKlineOverlays.test.js`）。 ✅ `tests/app/domains/analysis/analysis.test.ts`、`tests/app/pages/market/market-page.test.tsx`
- **B-M7-10** K 线图：价格/成交量格式化（`40,150.0`、`0.123457`、`1.25 M`）、tooltip 含"开: $100.00"与"成交量: 1.50 K 个"、蜡烛取主题色且 2 个 X 轴（`klineChartOption.test.js`）；信号开关在无信号时仍可交互（`MarketSectionComponents.test.js`、e2e）。 ✅ `tests/app/pages/market/market-page.test.tsx` 有意变更 → 09 M80：K 线由 Lightweight Charts 绘制：价格按量级取小数（≥1 两位、≥0.01 四位、更小六位），坐标轴与十字线读数同一格式；成交量画在图底部五分之一的独立刻度上，没有第二条 X 轴，也没有文字提示框；信号开关在无信号时仍可交互。
- **B-M7-11** 资金费率卡：缺失指标与结算时间不伪装成 0/当前时间，真实 0 保留（`0.000%`，`— / —`）；图表保留 null 断点、丢弃无时间记录、保留 0；观测态展示 `0.0100%`、`10.95%` 与"不构成收益承诺"；无样本态显示"暂无已观测资金费率样本"且无图；history 形状非法不崩溃；错误态可重试发出 `refresh`（`MarketFundingInsightCard.test.js`）。 ✅ `tests/app/domains/market/model/workbench.test.ts`、`tests/app/pages/market/market-page.test.tsx`
- **B-M7-12** 行情卡：显示计价币单位与成交额，不虚构趋势图，`change24h` 为 null 显示 `--` 且为 flat；"查看K线图"发出 `view-detail`（`MarketSectionComponents.test.js`）。 有意变更 → 09 M43：自选行是选中交易对的按钮（写入 URL），不发 `view-detail`。 ✅ `tests/app/pages/market/market-page.test.tsx`
- **B-M7-13** 统计条仅 3 项，不含总成交量；平盘/未知涨跌不计入上涨或下跌（`Market.test.js`、`MarketSectionComponents.test.js`）。 ✅ `tests/app/domains/market/model/workbench.test.ts`、`tests/app/pages/market/market-page.test.tsx`
- **B-M7-14** 列表状态：过滤无结果=empty；失败刷新=degraded 且可重试保留数据，恢复后 success；401/403=permission-denied、data=null、不可重试；非法响应体=error（不当成成功空表）。 有意变更 → 09 M43：不做搜索过滤，因而没有「过滤无结果」；`/market/list` 公开（SecurityConfig），不会被 401/403 拒绝；失败保留数据并说明、非法响应体为失败。 ✅ `tests/app/domains/market/model/workbench.test.ts`、`tests/app/pages/market/market-page.test.tsx`
- **B-M7-15** 节奏：WS 在线时 10s 内不再请求，15s 时 `getMarketList` 共 2 次、订阅保持 2 个且不退订；WS 离线 3s 一次；`getMarketKline` 初始只调用一次（不随轮询）；静默刷新不拆订阅。 有意变更 → 09 M43：在线时列表 15 秒、离线 5 秒；K 线 30 秒刷新，不再只读一次。 ✅ `tests/app/domains/market/model/workbench.test.ts`、`tests/app/pages/market/market-page.test.tsx`
- **B-M7-16** 保存偏好：调用 `PUT ['ETH-USDT']`，退订 BTC，不新增订阅；被 401/403 拒绝时弹窗仍开、当前交易对不变、`saving` 复位、无成功提示、订阅不动。 ✅ `tests/app/pages/market/market-page.test.tsx`、`tests/e2e/market.spec.ts`
- **B-M7-17** 代次门闩：旧请求在新请求开始后/卸载后均不再是 current（`useMarketWorkspace.test.js`）。 ✅ `tests/app/pages/market/market-page.test.tsx`
- **B-M7-18** e2e（`tests/e2e/market-kline.spec.js`）：页面含"实时行情"；暗色主题下卡片/汇总/指标使用语义表面色而非白底；列表显示 BTC-USDT/ETH-USDT；点击交易对触发 K 线请求（200）；信号开关可用且默认勾选可取消；涨跌样式 `+1.50%`/up、`-0.80%`/down；WS 不可用时持续轮询列表；顶栏提供"更新行情"，页面无"暂停"控件；WS 在线时不再 fallback 轮询并消费推送（40,150.00→41,000.00，+2.75%）；浏览器控制台不得出现"响应格式无效/无效结构/计价货币列表失败"。**e2e 标题写"10 秒"，实际 fallback 为 3 秒。** ✅ `tests/e2e/market.spec.ts`

### 8. Vue 实现中的缺陷与坏味道
1. **fallback 轮询会让行情卡网格每 3 秒闪成骨架屏**：定时器在 `fallback` 模式下调用 `refreshData({silent:false})` → `loading=true` → `marketDataState=LOADING` → `LoadErrorPlaceholder` 以 `dataState` 优先显示骨架（`useMarketWorkspace.js:333-336,90-97,558-562`；`components/LoadErrorPlaceholder.vue:91-93`）。静默模式(15s)无此问题。新实现必须"后台刷新不遮挡已有数据"。
2. **信号点匹配错误**：`matchKlineIndex` 取"最近的开盘时间 + 固定 5 分钟容差"，不是"包含该时刻的那根 K 线"：1h/1d 周期下信号落在 K 线中后段将被丢弃；15m 周期下可能被挂到相邻下一根（`useKlineOverlays.js:61-92`）。而历史聚焦用的是"包含"语义，两处不一致。
3. **信号时间框架与图不一致**：后端 `normalizeTimeframe` 仅支持 1m/5m/15m/1h，其余（含前端的 `1d`）静默回退 1m（`AnalysisAdvancedController.java:949-958`），日线图上展示的是 1 分钟信号且几乎全部落在容差外。
4. 实时推送**无客户端节流**；每条推送都 `map` 重建整个行情数组并重置 1s 闪烁定时器，连续推送期间闪烁标记永不清除（定时器被不断后推）；服务端 100ms 节流是唯一保护（`useMarketWorkspace.js:352-363`）。
5. **推送缺时间戳会被丢弃**：本地行已有时间戳时，无 `timestamp` 的 payload 被视为 0 而被忽略（`marketRealtime.js:99-101`），且无任何降级。
6. 对比卡覆盖文案"N 源参与融合"实际含义是"所选源中有报价的数量"，且融合价本身不随所选来源改变——用户容易误解为"我勾选哪些源就用哪些源融合"。同时"连通"(心跳)与"有价格"(融合参与)是两套口径，可能出现"在线但无价格"（被综合信任 ≤0.2 剔除）的矛盾显示，页面没有解释。
7. **自定义添加立即落库**，而弹窗另有"保存/取消"语义；取消不回滚已添加的交易对；且弹窗里 `editingSelectedSymbols` 被后端返回的完整选中集覆盖，会丢弃用户尚未保存的勾选改动（`useMarketWorkspace.js:507-512`）。上限校验用"编辑中数量"而服务端用"已落库数量"，口径不同。
8. 保存偏好成功后以**本地提交值**为准，忽略后端返回（后端空列表时返回默认 4 个）；自选顺序依赖复选框勾选顺序，用户看不到也无法拖拽排序。
9. 定时器多处重复重建：WS 连接事件、`refreshPlan` watch、自选数量 watch 各自调用 `startAutoRefresh`；`startAutoRefresh` 在闭包里捕获 `plan.mode`，计划在事件间变化时必须依赖重建才能生效。
10. 三份 symbol 规范化实现互不一致：本页 `normalizeSymbol`（`String.replace` 只替换首个 `_`//，兜底 `upper.replace('USDT','-USDT')`）、`utils/formatters.normalizeSymbol`（全局替换，已知计价币 7 个）、`marketRealtime.normalizeRealtimeSymbol`（`replaceAll`）。
11. 挂载时若 URL 带 `symbol/at` 会因 `watch([currentSymbol,klineInterval,historicalAt])` 与 `onMounted` 显式调用**重复请求 K 线/叠加层**（`:1087-1094,1157-1161`）；历史模式下仍会请求并丢弃实时叠加层数据。
12. 资金费率卡用 `dayjs(value)`（本地解析）格式化 `bucketTime/nextFundingTime`（后端 UTC 无时区 `LocalDateTime`），而全站约定是"无时区字符串按 UTC 解析"（`utils/datetime.js:7-14`），可能出现时区偏移；数组形态的 LocalDateTime 也不会被 dayjs 正确处理（**待确认**：全局 Jackson 对 `LocalDateTime` 的序列化形态未在本范围内核实）。
13. `/market/kline` 的 `source` 参数被后端忽略（只回显）；`getKlineData`(`/market/kline/{symbol}`) 与 `getMarketKline`(`/market/kline`) 是两个端点、两套响应包装，前端靠多重兜底解包（`:902-909`），实现者应只对接一个。
14. 组件职责耦合：`useMarketWorkspace` 内含 UI 提示（`ElMessage`）、ECharts option 直接就地突变（`klineChartOption.value.series[0].data = …` 后再换引用以触发刷新）、符号规范化、偏好管理、订阅管理、对比、资金费率共 1250 行；`MarketKlineChart` 的"最近信号"摘要通过读取 chartOption 内部 `markPoint.data` 派生（隐式耦合）。
15. 交易对/周期双向绑定直接写全局 store（`klineInterval` 不会被 Dashboard 使用），导致 Dashboard 与 Market 默认周期不一致（1m vs 1h）而 `selectedSymbol` 共享，用户可能困惑。
16. K 线与资金费率、叠加层没有任何自动刷新：长时间停留页面时最新蜡烛不更新（仅行情卡实时），测试甚至断言 K 线只调用一次。
17. 对比卡中的 `selectedSourceCount` 在失败分支被设为 0 而初始为 null，`sourceCoverage` 失败为 null，类型不一致（`:817-818`）。
18. 周期下拉缺 4h，但图表/聚焦/价位窗口代码均已支持 4h（死分支）。
19. `loadError` 类型混用（boolean/string），`MarketTickerGrid.error` 同时接受两者。

### 9. 重设计机会（建议）
1. 行情卡 + 对比 + K 线联动为"以所选交易对为中心"的单一工作台：点选行即同步对比交易对、K 线、资金费率，避免两个独立的交易对选择（对比交易对 vs K 线交易对）。
2. 来源面板区分三层含义并解释：**连通**(心跳)、**有报价**、**被融合采纳(权重>0)**；展示权重的归一化占比与"被剔除原因（综合信任≤0.2、DQ、偏离惩罚）"，并说明融合价是加权中位数而不随勾选变化（或让后端支持"按所选源重算融合价"）。
3. 实时层：客户端按帧合并推送（requestAnimationFrame/固定 250ms 节流）、数据"新鲜度"显式化（每行 `timestamp` 相对时间、陈旧置灰）、实时断开给出明确状态条。
4. K 线增加自动增量刷新（最新蜡烛随推送更新）；信号按"包含该时刻的 K 线"对齐，并在周期不被后端支持时明确提示"信号时间框架 = 1m"；价位线标注"经典 Pivot，基于最近 N 小时"。
5. 自选管理改为即时编辑、可拖拽排序、带"未保存"提示与撤销；自定义添加与保存统一为同一事务语义。


---

## 覆盖自检

2026-11-12 报价资格整改（09 M107，阶段验收中）：B-D7-07、B-D7-10、B-D7-12、B-M7-04、B-M7-05、B-M7-14、B-M7-15 增加显式撤回、绝对有效期及计算版本规则。到期与缺失资格只显示参考价；无价格撤回不被当作格式错误；历史 K 线不因实时报价撤回而清空。新价格的逐源信息、权重及置信度使用同一计算快照。原涨跌窗口、用户偏好、来源连通性与订阅生命周期规则保留。新增行为断言位于既有 `quote.test.ts`、`price-stream.test.tsx`、`market-api.test.ts` 与 `market-page.test.tsx`，实际门禁结果见后端推进记录，未将实施中等同于已交付。

**已完整阅读（前端，相对 `crypto-frontend/src`，e2e 相对 `crypto-frontend/tests/e2e`）**
- Dashboard：`views/Dashboard.vue`、`views/Dashboard.test.js`、`features/dashboard/DashboardWorkspace.vue`、`features/dashboard/composables/useDashboardWorkspace.js`（909 行全读）、`features/dashboard/components/{AnimatedNumber,DashboardAssetMetricCard,DashboardLatestAlertsCard,DashboardOverviewStrip,DashboardPriceChartCard,DataPipelineBar,DataQualityPanel}.vue` 与对应 `*.test.js`（DataPipelineBar 无测试）、`utils/dashboardRefreshPolicy.js`、`utils/unreadCountResponse.js`、`api/monitor.js`、`contracts/monitor.js`、`api/alert.js`（仅 `getAlerts/getUnreadCount` 及统计接口片段）、`stores/index.js`（app/market store 相关部分）、`features/layout/AppLayoutWorkspace.vue`（仅 `refreshSystemHealth`、`pageRefresh`、`fetchUnreadCount` 片段，用于核对服务状态双写）、`tests/e2e/dashboard.spec.js`（读取全部 test 标题与关键断言；mock 数据构造段落未逐行读）。
- Market：`views/Market.vue`、`views/Market.test.js`（读取全部用例名与关键用例正文，`mountMarket` 夹具与个别次要用例未逐行读）、`features/market/MarketWorkspace.vue`、`features/market/composables/{useMarketWorkspace,useKlineOverlays,klineChartOption,klineFocus}.js` 与 `*.test.js`、`features/market/components/{MarketFundingInsightCard,MarketKlineChart,MarketSourceCompareCard,MarketSummaryStrip,MarketTickerGrid}.vue`、`MarketFundingInsightCard.test.js`、`MarketSectionComponents.test.js`、`api/market.js`、`contracts/market.js`、`contracts/marketRollingTrust.test.js`、`utils/marketRealtime.js`、`utils/marketRefreshPolicy.js`、`api/userPreference.js`、`components/SymbolSelector.vue`、`tests/e2e/market-kline.spec.js`（读取全部 test 标题与断言行）。
- 辅助核对（范围外，只读片段）：`utils/websocket.js`（`subscribeToPriceUpdate/subscribePriceEntry`）、`utils/datetime.js`、`utils/formatters.js`、`components/LoadErrorPlaceholder.vue`、`api/analysis.js`（`getModelSignals/getSupportResistanceLevels`）、`router/index.js`、`features/alerts/AlertsWorkspace.vue:246-285`。

**后端核对（只读）**：`crypto-api-service`：`MonitorController`、`DataFlowMonitorController`（路由）、`MarketRealtimeController`（全文）、`MarketDataController`（kline/路由）、`FundingRateController`、`FundingRateHistoryService`、`BinanceFundingRateSource`、`SourceHealthEvidenceService`、`UserSymbolController`、`UserPreferenceController`、`UserSymbolPreferenceService`、`AnalysisService`（levels）、`AnalysisAdvancedController`（model/signals）、`WebSocketPushService`（价格节流）、`ClickHouseDqRepository`（trend 排序）、`MarketDataDTO`/`FundingRateSnapshot`；`crypto-collector`：`FusionPriceEngine`（权重、加权中位数、滚动信任资格、偏离惩罚）；`crypto-common`：`SourceConstants`（基础权重）。

**未读/待确认**
- `DataFlowMonitorService.getDataFlowOverview` 的具体字段构成（仅按前端使用的字段 `kafka.messagesReceived/messagesPerSecond/consumerLag|lag/status`、`flink`、`clickhouse.recordsWritten|totalWrites` 记录，后端实际 JSON 形态未核实）。
- `ReleaseGateService` 中 `dqQuarantine.incidentStatus/incidentReason` 的完整取值集合（面板仅按已知 STARTING/UNKNOWN/WATCH/ALERT/PASS 翻译）。
- 全局 Jackson 对 `LocalDateTime` 的序列化形态（影响资金费率时间的时区处理，见缺陷 8.12）。
- `appStore.latestAlerts` 的 WS 写入点在全局布局/websocket 层（不在本范围）；`isPermissionError`、`dataState.js` 的内部实现未读。
- Market 路由与 Dashboard 路由均无 `roles`；真实权限边界以后端为准，未逐接口核对授权注解。

## 后端关联的变更记录

| 决定 | 原行为 | 新行为 | 原因与依据 |
|---|---|---|---|
| 09 M116 | ClickHouse 节点仅给出速率和最近写入时间，看不到实际观测范围 | 从后端返回的表清单提供可展开说明；未声明或非法清单为范围未知，不补造范围 | DataFlowMonitorService 的写入观测限于指定表，物理分片占用统计覆盖另一个范围；分片合并时间不能证明新写入。范围说明与查询读取点一起维护，见后端整体收尾 12 的 REV-21 |
| 09 M118 | 缺失/未来心跳按离线或超时计数；已解析的后端总览状态未参与共享健康判断 | 心跳资格未知时在线总数未知，已观测超时仍保留；后端汇总的额外故障传递给总览与状态中心。默认连接清单由后端实际订阅计划提供，合法禁用/空订阅不补成三源 | REV-21/25；`SourceHealthEvidenceService`、`serviceReadings`、`verdictOf`。模型/总览现有测试覆盖未知连接与独立汇总故障；实际门禁见后端推进 12 |
| 09 M120 | B-D7-16 按单一动作及父级期限描述 DQ 处置，对象型 impactedSymbols 被当成字符串而丢失 | 复用 DQ v2 严格解析，每项展示自己的范围、发出和到期时间；期限已过等待执行核对，不显示 0 秒后到期或宣告恢复。诊断对象列表与执行目标分开；缺失目标证据保留明确待核对提示 | D29 与整体收尾 REV-34/35/40；不由混合计划的空汇总交易所推断全部措施全局生效。当前关联实现进行中，最终门禁见后端推进 12 |

## 2026-12-07 变更记录

| 原行为 | 新行为 | 原因与依据 |
|---|---|---|
| 管道状态与名称同排，延迟单列于面板底部；行情报价卡上下留白较多 | 站点名称在上、状态在下，融合与预警延迟各随站点展示并保留统计范围；适当收紧报价卡 | 2026-12-07 浏览器标记 5–7 |
| 预警总数与延迟之间有空行，采样范围在卡片下方断行 | 总数与延迟相邻，采样范围通过延迟旁的「样本」展开；延迟读数及故障提示继续直接展示 | 2026-12-07 运行总览截图复审 |
