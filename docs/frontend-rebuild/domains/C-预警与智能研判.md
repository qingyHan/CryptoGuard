# 范围 C：预警管理 Alerts 与 智能研判 Copilot / Why-Engine 业务契约清单

> 出处均相对 `crypto-frontend/src`（tests/ 下文件以 `tests/` 前缀标注；后端以仓库名前缀标注）。

## 预警管理 Alerts（/alerts，route name `Alerts`）

### 1. 定位
面向值班/研判人员的预警记录工作台：按交易对/类型/严重度/阅读状态/生命周期筛选分页浏览预警，执行已读、解除、删除、批量操作，并查看通知路由投递状况；可从任意一行进入 Why-Engine 智能追因抽屉、K 线定位或 Copilot 深度研判（`router/index.js:85-96`，`features/alerts/AlertsWorkspace.vue:1-80`）。
访问控制：路由 meta 无 `roles`，任何已登录用户可访问（`router/index.js:89-95`）。后端约束：列表/标记/删除按 tenant 过滤，非 admin 只能看到 `user_id IS NULL` 或本人的记录（`crypto-api-service/.../AlertServiceImpl.java:870-879`）；“清理过期预警”仅 ADMIN/OPS 可执行，否则 403（`AlertServiceImpl.java:859-862`）——前端对所有人都显示该按钮（见 §8）。通知路由接口要求登录用户（`AlertNotificationController.java:34-99`）。

### 2. 数据来源

所有调用经 `api/alert.js` 的统一响应边界：非对象/数组响应抛 `预警接口响应格式无效`；`code` 存在且不是 200/204 则抛错并附 `status=code`（`api/alert.js:16-25`）。注意 204 被**放行**交给页面处理（`api/alertResponse.test.js` “preserves controlled code 204”）。

| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getAlerts` | GET `/alerts` | `current`(页码,1 起) `size` + 已提交筛选 `symbol/alertType/severity/isRead/lifecycleStatus` + 固定 `orderBy=trigger_time`、`orderDirection=desc`；空串/null/undefined 键删除 | 挂载、查询、清除单个筛选、重置、翻页、改页大小、刷新按钮、任何写操作成功后 | 无轮询；仅事件驱动重载 | `data.records[]`、`data.total`（兼容无信封 `res` 直接为分页）（`AlertsWorkspace.vue:297-336`） |
| `markAlertAsRead` | PUT `/alerts/{id}/read` | 行 `id`（数据库主键，非 alertId） | 行“更多→标为已读”（仅未读行出现） | 成功后 `loadAlerts()` | 不读取 data（`AlertsWorkspace.vue:459-468`） |
| `resolveAlert` | PUT `/alerts/{id}/resolve` | 行 `id` | 行“更多→解除告警”（`lifecycleStatus!=='RESOLVED'` 时出现） | 成功后重载 | 无 |
| `batchMarkAsRead` | PUT `/alerts/batch-read` | body 直接是 id 数组（Long[]） | “批量标记已读 (n)”（选中>0） | 成功后重载 | `data.total`、`data.success`（`AlertsWorkspace.vue:518-543`） |
| `deleteAlert` | DELETE `/alerts/{id}` | 行 `id` | 行“更多→删除”，确认后 | 成功后重载 | 无 |
| `batchDeleteAlerts` | DELETE `/alerts/batch` | body id 数组 | “批量删除 (n)”，确认后 | 成功后重载 | `data.total/success` |
| `deleteExpiredAlerts` | DELETE `/alerts/expired` | `days=30`（前端写死） | “清理过期预警”，确认后 | 成功后重载 | `data.deleted`（`data.keepDays` 未用）（`AlertsWorkspace.vue:618-639`） |
| `getAlertNotificationOverview` | GET `/alerts/notifications/overview` | `limit=20`（后端夹到 5..100） | 挂载、面板“重新读取”、通知已读/重试成功后 | 无轮询 | 见下“通知概览形状”（`AlertsWorkspace.vue:390-419`） |
| `markAlertNotificationRead` | PUT `/alerts/notifications/{id}/read` | 投递记录 id | 投递表“已读”（仅 `deliveryStatus==='DELIVERED' && channel==='IN_APP_WEBSOCKET'`） | 成功后重载概览 | 要求解包后 `data === null`，否则视为失败（`AlertsWorkspace.vue:470-481`） |
| `retryFailedAlertNotifications` | POST `/alerts/notifications/retry-failed` | `limit=20` | 面板“重试失败”（健康态且 `summary.retryBacklog>0`） | 成功后重载概览 | `scanned`、`delivered`（`AlertsWorkspace.vue:483-505`） |
| `getAlertDetail`/`getUnreadCount`/`getAlertStats` | GET `/alerts/{id}` / `/alerts/unread/count` / `/alerts/statistics` | — | **本页未调用**；`getUnreadCount` 由布局与 Dashboard 使用（`features/layout/AppLayoutWorkspace.vue:573`） | — | — |
| `listAlertNotificationRules`/`saveAlertNotificationRule`/`deleteAlertNotificationRule` | GET/POST `/alerts/notifications/rules`，DELETE `/alerts/notifications/rules/{id}` | rule 对象（`contracts/alert.js:25`：`name/symbolPattern/severityMin/channel/enabled/quietHoursMuted/maxPerHour/routingReason`） | **前端无任何 UI 调用**（仅 `api/alert.test.js` 覆盖）；面板只展示 overview 中 `rules` 的条数与启用数 | — | — |

通知概览形状（后端 `AlertNotificationRoutingService.java:151-191`）：`subscriptions: string[]`、`channels: [{channel, enabled, status}]`（固定 IN_APP_WEBSOCKET/WEBHOOK/EMAIL/TELEGRAM）、`summary: {recentDelivered, recentFailed, recentSkipped, recentPending, unreadNotifications, recentTotal, retryBacklog, externalAuditSkipped}`、`rules[]`、`quietHours: {enabled, startHourUtc, endHourUtc, active, evaluatedAt}`、`fatigue: {threshold, fatiguedSymbols[], topSymbols[{symbol,recentCount,fatigued}]}`、`deliveries[]`（行字段使用 `id/symbol/severity/deliveryStatus/channel/routingReason/createdAt`）、`updatedAt`。概览成功的前端判定：解包后为非数组对象且 `summary` 为非数组对象，否则抛 `通知路由概览响应格式无效`（`AlertsWorkspace.vue:398-407`）。`unwrapNotificationResponse` 仅接受 `code===200`（**204 也视为失败**，与 alert.js 不同）（`utils/notificationResponse.js:6-14`）。

实时：
- 页面只订阅 `alertBrief` 事件（`AlertsWorkspace.vue:644,650`），对应 STOMP 主题 `/topic/alert-brief`、`/topic/tenant/{tenantId}/alert-brief`、`/topic/tenant/{tenantId}/user/{userId}/alert-brief`（`utils/websocket.js:360-376`）。
- 合并规则 `mergeAlertBrief`：payload 无 `alertId` 忽略；匹配条件 `alert.alertId === brief.alertId || String(alert.id) === String(brief.alertId)`；命中则以不可变方式写入 `alert.metadata.brief = brief`（整体替换旧 brief，保留其他 metadata）；同时作用于列表、当前详情弹窗记录、当前 Why 抽屉记录；不新增行、不排序、不去重（`AlertsWorkspace.vue:550-572`）。
- **新预警 `alert` 事件（`/topic/alerts` 等）本页不订阅**，列表不会因新预警自动刷新（全局 `composables/useWebSocket.js:59` 订阅用于通知）。实时连接状态仅用于统计条的 `RealtimeStatusCard`（`wsConnected`/`wsReconnecting` 来自 appStore）。

### 3. 业务规则与派生逻辑
1. **草稿/已提交筛选分离**：`queryForm` 为草稿，`submittedQuery` 为生效条件；刷新/翻页/改页大小/写操作后重载**只用 submittedQuery**（`AlertsWorkspace.vue:123-134`）。`hasPendingFilters` = 任一字段草稿≠已提交 → 提示“条件已修改，点击查询生效”（`AlertsManagementCard.vue:94`）。
2. 查询：`Object.assign(submittedQuery, queryForm)`，页码归 1（`AlertsWorkspace.vue:421-425`）。清除单个已提交筛选：只把该字段在草稿和已提交中同时清空，其他草稿修改保留不生效，页码归 1（`:427-433`）。重置：草稿全清后执行查询（`:435-442`）。改页大小：页码归 1（`:444-448`）。
3. `hasActiveFilters` 依据 submittedQuery：`symbol||alertType||severity||isRead!==''||lifecycleStatus`（`isRead=false` 也算激活）（`:287-295`）。
4. **请求竞态**：`alertRequestId` 单调序号，过期响应（成功或失败）一律丢弃；卸载时自增序号使在途响应失效（`:298,322,338,353,648`）。请求开始即清空列表、选择、total 与统计，失败也不残留旧条件数据（`:301-305`）。
5. 分页响应校验：`records` 必须为数组、`total` 为非负安全整数，否则抛 `预警分页响应格式无效` 并进入错误态（`:323-333`）。
6. 401/403：额外清空当前详情、当前 Why 记录并关闭弹窗/抽屉（防越权快照残留）（`:340-349`）；所有失败都 toast `加载预警数据失败`，loadError 取 `error.message`。
7. **统计口径＝仅当前页**（UI 文案标明“本页”）（`AlertsStatsBar.vue:12`，`AlertsWorkspace.vue:357-378`）：未读=`!isRead`；今日=触发时间按本地日零点与今日相等（`parseDateTime` 解析，无时区字符串按 UTC）；严重度四档计数；生命周期：缺省视为 `OPEN`；降噪数=`Σ max((dedupCount||1)-1, 0)`。“筛选总数”来自分页 `total`。
8. **生命周期状态机**（后端事实）：`OPEN →(标记已读) ACKED`，已 `RESOLVED` 的标记已读保持 RESOLVED；`resolve → RESOLVED`（`AlertServiceImpl.java:226-266`）。前端无独立“确认 ACK”按钮，“已读”即确认。
9. 批量结果校验 `reportBatchOutcome`：要求 `success` 为整数且 `0≤success≤requested` 且 `total===requested`，否则抛 `批量预警操作结果无效`；全部成功 success toast `${action} s/n 条预警`，部分成功 warning 附“部分记录未处理，请刷新确认”（`:518-530`）。批量 id 取行 `id`。
10. 清理过期：要求 `deleted` 非负整数，toast `成功清理 N 条过期预警`（`:626-631`）。
11. 二次确认取消：`ElMessageBox` reject 值 `'cancel'` 时静默（`:586,611,634`）。
12. 通知概览状态派生（`:186-201`）：permission-denied（401/403）＞ loading ＞ 有错误时（有过成功快照→`degraded`，否则 `error`）＞ success；`errorCode='alert_notification_overview_unavailable'`；`retryable = !denied && 有错误`。permission-denied 时 data 置 null 且快照清空、在途请求失效（`revokeNotificationAccess` `:380-388`），已读/重试操作遇 401/403 同样撤销。概览请求同样有序号防竞态（`:391-418`）。
13. 重试结果校验：`scanned`、`delivered` 为非负整数且 `delivered≤scanned`，toast `已重试 X 条，成功 Y 条`（`:487-498`）。
14. 严重度体系（`composables/useAlertPresentation.js:41-59`）：`CRITICAL 严重/danger`、`HIGH 高/warning`、`MEDIUM 中/info`、`LOW 低/success`，未知原样显示。通知投递表另一套：`CRITICAL danger / HIGH warning / MEDIUM primary / 其他 info`，且直接显示英文枚举（`AlertNotificationRoutingPanel.vue:157-160,257-262`）。
15. 预警类型 16 种中文名（`useAlertPresentation.js:1-18`）：PRICE_SPIKE 价格暴涨、PRICE_DROP 价格暴跌、VOLUME_ANOMALY 交易量异常、WHALE_TRADE 巨鲸交易、ARBITRAGE_OPPORTUNITY 价差套利、VOLATILITY_ANOMALY 波动率异常、MARKET_DEPTH_IMBALANCE 市场深度失衡、FUNDING_RATE_ANOMALY 资金费率异常、BASIS_ANOMALY 期现基差异常、VOLATILITY_SURGE 波动率激增、TREND_REVERSAL 趋势反转、SUPPORT_BREAK 跌破支撑、RESISTANCE_BREAK 突破压力、RSI_OVERBOUGHT RSI超买、RSI_OVERSOLD RSI超卖、MOMENTUM_SHIFT 动量变化；未知类型原样显示。
16. 生命周期名：OPEN 待处理 / ACKED 已确认 / RESOLVED 已解除，缺省“待处理”（`useAlertPresentation.js:61-77`）。
17. 格式化：价格 `en-US` 固定 2 位小数，空/非有限→`未提供`（`:79-85`）；大数 B/M（2 位）、K（1 位）（`:96-103`）；时间 `zh-CN` 年月日时分秒（`new Date()` 解析）（`:105-115`）；来源 `okx→OKX/binance→Binance/bybit→Bybit/composite→跨交易所复合市场/空或unknown→来源未知`（`:87-94`）；涨跌幅原值加 `%`，≥0 加 `+`。
18. AI 归因文本 XSS：先整体 HTML escape 再把 `【…】` 包成强调、`\n`→`<br/>`（`useAlertPresentation.js:117-135`）。
19. 自动简报字段兼容 camel/snake：`historicalHitRate|historical_hit_rate`、`dataMissingReason|data_missing_reason`、`evidenceRefs|evidence_refs`（引用内 `nodeId|node_id`、`toolName|tool_name|type`、`observedAt|observed_at`、`originalProvenance|original_provenance`、`provenanceWarning|provenance_warning`）；provenance 缺省 `DERIVED` 并大写；无 nodeId 的引用丢弃（`AlertsDetailDialog.vue:262-300`）。命中率 `winRate×100` 1 位小数、30m 平均收益 `avgReturn30m×100` 2 位小数（`:302-312`）。`grounded===false` → “项目证据不可用 · 原因”（原因映射：`project_evidence_timeout 工具取证超时 / project_evidence_unavailable 工具取证失败 / project_evidence_empty 未返回有效证据 / missing_project_evidence 及其他 缺少项目证据`），证据区标题由“证据来源”改为“审计锚点”（`:269-284`）。`isAdvisoryOnly!==false` 显示“只读建议”标签（`:172`）。
20. 通知面板：`quietWindowText` 缺省 22:00-7:00 UTC（`AlertNotificationRoutingPanel.vue:230-234`）；健康文案优先级：无权访问/读取中/暂不可用/历史快照/有失败/等待发送/投递正常/待路由（`:236-245`）；投递时间仅显示时分秒不含日期（`:286-287`）；启用规则数 = `enabled!==false`（`:229`）。

### 4. 界面清单
- 区块（自上而下）：
  1. 页头动作：`CopilotLaunchButton`，上下文 `{kind:'GENERAL', symbol: submittedQuery.symbol||'BTC-USDT', sourceRoute:'/alerts', label:'来自预警管理'}`（`AlertsWorkspace.vue:7-14`）。
  2. 页头 meta 统计条（仅非加载且无错误时显示）：实时状态卡“预警监控”；筛选总数（主）、本页、本页未读、本页今日、本页待处理、本页降噪；严重度四档胶囊 `严重 n/高 n/中 n/低 n`（`AlertsStatsBar.vue`）。
  3. 通知路由面板：标题“通知路由 · 站内通知 + 外部渠道投递记录”，健康标签；六指标（最近投递成功、待读通知、失败、跳过、重试积压、等待发送）；订阅交易对标签（空→“未配置订阅”）；渠道状态（channel + status，enabled 着色）；治理行：静默时段（生效中/未生效 + 窗口）、疲劳交易对（空→无）、路由规则（总数 + n 启用）；投递记录表（`AlertNotificationRoutingPanel.vue:67-192`）。
  4. 预警管理卡：头部批量操作 + 筛选表单 + 已提交筛选标签 + 表格 + 分页。
- 表格「预警记录列表」（`AlertsManagementCard.vue:153-272`）：多选列；交易对(tag)；预警类型(中文 tag)；预警信息 `message`(溢出 tooltip)；严重程度(dark tag)；状态 `lifecycleStatus`(缺省待处理)；聚合 `dedupCount>1` 显示 `xN` 否则 `-`；当前价格 `$`+2 位；涨跌幅(±着色，null→`-`)；触发时间；操作：`详情`、`智能追因`、`更多▾`{标为已读(仅未读)、在K线看这一刻、让 Copilot 解释、解除告警(非 RESOLVED)、删除}。未读行高亮加粗（`:419-421`）。无列排序/列筛选，服务器排序固定按触发时间倒序。
- 投递记录表（高 220）：交易对、等级(英文枚举)、送达(DELIVERED 已投递/PENDING 等待发送/FAILED 失败/SKIPPED 跳过/READ 已读)、渠道、原因 `routingReason`、时间、操作(条件“已读”)。
- 筛选表单（`AlertsManagementCard.vue:27-96`）：交易对 `SymbolSelector`(可清空，默认全部)；预警类型(16 项)；严重程度(严重/高/中/低)；阅读状态(未读=false/已读=true)；生命周期(待处理/已确认/已解除)；按钮 查询/重置。无校验。已提交筛选标签区：每个生效条件一个可关闭标签（关闭=清除该条件并立即查询）+“清空所有筛选”（= 重置）（`:98-136`）。
- 分页：页大小下拉 20/50/100/200（默认 20），分页器 `total, prev, pager, next, jumper`（`:274-297`）。
- 弹窗「预警详情」（600px，`AlertsDetailDialog.vue`）：交易对、类型、严重程度、当前价格（null→未提供）、数据来源、数据质量分 `dqScore`（null→未提供，不得显示 0）、`sourceExchange==='composite'` 时额外“来源口径：跨交易所市场分析，不代表单一交易所可执行报价；套利各腿来源见明细。”、涨跌幅、触发时间、生命周期、聚合次数(缺省1)、首次/最近出现 `firstSeenAt/lastSeenAt`、降噪截止 `suppressedUntil`、路由通道 `routingChannel`(缺省 realtime)、预警信息；元数据按类型：
  - PRICE_SPIKE/PRICE_DROP：变动幅度（`changePercent ?? metadata.changePercent`）、触发阈值 `threshold%`、检测窗口 `windowMinutes` 分钟、变动前价格 `previousPrice`；
  - ARBITRAGE_OPPORTUNITY：低价所 `minExchange/minPrice` → 价差 `spreadPct||changePercent`（≥0.5 高亮）→ 高价所 `maxExchange/maxPrice`，持续时间 `durationMs/1000` 1 位小数秒；
  - VOLUME_ANOMALY：当前成交量 `currentVolume`、均值 `avgVolume`、放大倍数 `volumeMultiplier` 1 位 x、统计窗口 `statisticsWindowMinutes`；
  - WHALE_TRADE：交易金额 `tradeAmount`、方向 `tradeDirection` BUY 买入/否则卖出、笔数 `tradeCount`；
  - 其他：JSON 原样。
  然后“自动简报”卡（`metadata.brief` 存在时）：summary、只读建议标签、证据不可用警示、历史命中率/样本数/30m平均收益、recommendation、证据引用列表（nodeId + ProvenanceBadge、`toolName · source`、观测时间、SYNTHETIC→“合成证据，仅作降级参考”、规范化警示“来源标记已规范化：原值 → 现值”）；最后“智能归因 / AI 归因分析”（`metadata.explanation`）。无提交动作。
- WhyDrawer：由“智能追因”打开，见 Copilot 域 Why-Engine 部分。
- 操作反馈：
  | 操作 | 二次确认 | 成功 | 失败 |
  |---|---|---|---|
  | 标为已读 | 否 | `标记成功` | `标记失败` |
  | 解除告警 | 否 | `预警已解除` | `解除预警失败` |
  | 删除 | `确定要删除这条预警吗？`/删除确认 | `删除成功` | `删除失败` |
  | 批量标记已读(仅选中项) | 否；未选中时按钮禁用且函数早退 | `标记已读 s/n 条预警` 或部分警告 | `批量标记失败` |
  | 批量删除 | `确定要删除选中的 N 条预警吗？`/批量删除确认 | `删除 s/n 条预警` | `批量删除失败` |
  | 清理过期预警 | `确定要清理30天前的已读预警吗？`/清理确认 | `成功清理 N 条过期预警` | `清理过期预警失败` |
  | 刷新 | 否，按钮 loading | — | 同加载失败 |
  | 通知已读 | 否 | `通知已读` | `通知已读失败` |
  | 重试失败通知 | 否 | `已重试 X 条，成功 Y 条` | `通知重试失败` |
  | 在K线看这一刻 | 否 | 跳转 Market | 无 symbol → warning `该预警缺少交易对，无法定位 K 线` |

### 5. 状态矩阵
| 状态 | 预警列表 | 通知路由面板 |
|---|---|---|
| 加载 | PageShell `data-state=loading`、`aria-busy`；统计条隐藏；列表清空（`AlertsWorkspace.vue:2-5,19`） | 首次加载无快照：只显示“正在读取通知路由概览…”，**不渲染指标网格（不得伪造 0）**；有快照时继续显示旧数据（`AlertNotificationRoutingPanel.vue:33-41,67-71`） |
| 空 | 有筛选：“当前筛选条件没有匹配的预警，可清空筛选后重试”+“清空筛选”；无筛选：“尚未收到预警，异常规则命中后会在此展示记录”+“重新加载”（`AlertsManagementCard.vue:142-150`） | 订阅空→“未配置订阅”；疲劳空→“无” |
| 错误（可重试） | `LoadErrorPlaceholder` 显示错误并可重试；统计条隐藏；格式无效也进入错误态（不显示为空） | `error`：“通知路由概览暂不可用。点击“重新读取”仅刷新概览，不会重投通知。”，按钮“重新读取”→ 只 reload |
| 权限不足 | 401/403：清空列表/选择/详情/Why 并关闭，显示错误 | “无权读取通知路由，请确认登录状态和访问权限。”，隐藏所有数据与按钮 |
| 陈旧/降级 | 无 stale 概念 | `degraded`：“刷新失败，以下为上次成功读取的数据。”+ 健康标签“历史快照”，按钮只 reload 不 retry |
| 实时断开 | 统计条实时卡显示断开/重连；列表无影响（本就不实时） | 无 |
| 部分失败 | 批量操作 `success<total` → warning 提示刷新确认 | 重试结果 delivered<scanned 仍报成功 toast |

### 6. 交互与跨页联动
- URL query：本页**不读取也不写入**任何 query（筛选、分页不进 URL，刷新丢失）。
- 无键盘快捷键；无本地持久化偏好。
- → Market（K 线定位，`AlertsWorkspace.vue:267-285`）：`{symbol, at?: 毫秒字符串(triggerTime 为 number 直接用，否则 new Date().getTime()，NaN 不传), alertId?}`。
- → Market（Why 证据钻取，`:247-264`）：要求 `symbol`，且 `timestamp` 必须可被 `parseDateTime` 解析（无时区按 UTC），否则 warning `该证据缺少交易对，无法定位行情` / `该证据缺少有效的业务时间，无法定位行情`；query `{symbol, at, alertId?, evidenceNodeId?, evidenceNodeType?}`。
- → Copilot（行“让 Copilot 解释”，`:222-232`）：`copilotLaunchStore.prepare(context)` 后 `router.push({name:'Copilot', query: copilotContextToQuery(ctx)})`。context：`{kind:'ALERT', symbol: alert.symbol||'BTC-USDT', alertId: alert.alertId||alert.id||'', timestamp: alert.triggerTime, sourceRoute:'/alerts', label:'来自预警列表 · {symbol|未知交易对}', initialMessage:'我想对预警 [{ruleName|alertType|未命名预警}] ({symbol}) 进行深入诊断。触发价格是 {currentPrice|未知}，异常涨跌幅是 {changePercent|未知}%。请先查询项目内证据，再给出只读判断和后续验证建议。'}`。
- → Copilot（Why 抽屉“继续追问”，`:234-245`）：先关闭抽屉；context `{kind:'ALERT', symbol, alertId, evidenceNodeIds: 数组或[], sourceRoute:'/alerts', label: contextLabel||'来自智能追因', initialMessage: message||''}`；URL query 只含 `context/symbol/alertId/from`（label、initialMessage、evidenceNodeIds 经 store 传递，见 Copilot 域）。
- → Copilot（页头按钮）：GENERAL 上下文，见上。

### 7. 测试揭示的必须行为

> 2026-10-21 为 B3 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **C-A7-01** 草稿筛选修改不影响刷新、翻页与改页大小（`AlertsWorkspace.test.js` “keeps draft edits out of refresh and paging”）。 有意变更 → 09 M56：没有草稿，条件选中即生效并写入地址；刷新、翻页与改页大小只读地址中的条件。
- **C-A7-02** 查询后翻页使用已提交条件（同上）。
- **C-A7-03** 改页大小回到第 1 页（同上）。
- **C-A7-04** 清除某个已提交条件不会把其他未提交草稿带入请求，且保留草稿值（同上）。 有意变更 → 09 M56：没有草稿可带入；清除一个条件只去掉它，其余条件保留并立即生效。
- **C-A7-05** 发起新请求立即清空旧行、选择与 total（`AlertsWorkspace.test.js` “clears obsolete rows…”）。
- **C-A7-06** 过期请求的结果（包括晚到的成功）不得回填（同上）。
- **C-A7-07** 卸载后到达的结果不得回填（同上）。
- **C-A7-08** 批量结果按真实 `success/total` 报告：1/2 → warning 含“1/2”（`AlertsWorkspace.test.js` “reports real batch counts…”）。
- **C-A7-09** 清理过期的提示使用后端返回的 `deleted`（同上）。
- **C-A7-10** 403 后列表、选择与 total 清空（同上）。
- **C-A7-11** 首次加载的请求参数精确为 `{current:1,size:20,orderBy:'trigger_time',orderDirection:'desc'}`（`AlertsWorkspace.test.js` “loads alert stats…”）。 有意变更 → 09 M56：首次读取默认只看「待处理」，参数为 `{current:1,size:20,lifecycleStatus:OPEN,orderBy:trigger_time,orderDirection:desc}`。
- **C-A7-12** 通知概览首次请求 `limit=20`（同上）。
- **C-A7-13** 统计来自当前页（同上）。 有意变更 → 09 M56：不再统计「本页」；生命周期分栏的计数是当前条件下各状态的全库 total。
- **C-A7-14** `alertBrief` 推送合并进对应行的 `metadata.brief`（同上）。
- **C-A7-15** 分页响应格式无效 → error 态与 `预警分页响应格式无效`，不得显示为空（“rejects malformed alert pages…”）。
- **C-A7-16** Why “继续追问”关闭抽屉，并按指定 context 调用 prepare 与路由（“routes Why evidence…”）。 有意变更 → 09 M58：报告留在证据坞（「追因」主题），坞切到「研判」并以 ALERT 主题预填问题；不关闭报告。
- **C-A7-17** Why 钻取到 Market 的 query 精确含 at（UTC 解析的毫秒）、alertId、evidenceNodeId、evidenceNodeType（同上）。
- **C-A7-18** Why 钻取的时间无效时不跳转（同上）。
- **C-A7-19** 列表加载失败把错误传给列表组件（“passes a persistent retryable error…”）。
- **C-A7-20** 通知概览首次失败：error、retryable 与 errorCode（“keeps first-load failure separate…”）。
- **C-A7-21** 通知概览 reload 只读概览，不触发重投（同上）。
- **C-A7-22** 通知概览有快照后失败 → degraded 并保留旧数据（同上）。
- **C-A7-23** 通知概览并发 reload 时旧响应不覆盖新响应（同上）。
- **C-A7-24** 通知概览响应为 null、`{code:200,data:null}`、`{code:204}`、无 summary 均视为失败（同上）。
- **C-A7-25** 通知已读返回 403 不报成功（同上）。
- **C-A7-26** 重试结果为 401、`data:null`、`delivered>scanned` 时均不报成功且不重载概览；`{scanned:0,delivered:0}` 合法（同上）。
- **C-A7-27** 通知概览 403/401 → permission-denied、data=null、快照清空，之后成功可恢复（同上）。
- **C-A7-28** 通知面板 permission-denied 隐藏所有旧数据与按钮（`AlertNotificationRoutingPanel.test.js`）。
- **C-A7-29** 通知面板 error 只显示“暂不可用”，按钮只触发 reload（同上）。
- **C-A7-30** 通知面板 degraded 显示“历史快照”与旧指标，按钮只触发 reload（同上）。
- **C-A7-31** 通知面板 success 且有积压时按钮触发 retry（同上）。
- **C-A7-32** 通知面板初次加载 `aria-busy=true` 且不渲染指标（同上）。
- **C-A7-33** 详情：composite 来源披露“跨交易所复合市场 / 不代表单一交易所可执行报价”（`AlertsSectionComponents.test.js`）。
- **C-A7-34** 详情：`dqScore=null` 显示“未提供”，且不得出现 `$0.00`（同上）。
- **C-A7-35** 详情：简报渲染命中率 61.0%、收益 0.80%（同上）。
- **C-A7-36** 详情：证据引用显示 `toolName · source`、OBSERVED/SYNTHETIC 及合成警示、含原值的规范化警示（同上）。
- **C-A7-37** 详情：`grounded:false` 显示“项目证据不可用 / 工具取证失败 / 审计锚点”（同上）。
- **C-A7-38** 统计条文案“筛选总数 / 本页未读 / 严重 n”（同上）。 有意变更 → 09 M56：统计条改为生命周期分栏（待处理 / 已确认 / 已解除 / 全部，各带计数），不再有「筛选总数 / 本页未读」。
- **C-A7-39** 管理卡按钮顺序依次触发 mark-all-read / batch-delete / clean-expired / load-alerts（同上）。 有意变更 → 09 M56：批量操作出现在选中后的操作条（确认、解除、删除）；清理过期只对 ADMIN/OPS 显示在页头；刷新由新预警提示条与写操作后的重读承担。
- **C-A7-40** 已提交筛选标签显示已提交值而非草稿；`isRead=false` 显示“未读”标签（同上）。
- **C-A7-41** 行命令 view-chart / start-chat 传整行（同上）。
- **C-A7-42** API：路径、方法、参数精确（`api/alert.test.js`）。
- **C-A7-43** API：保留完整信封；204 放行（`api/alertResponse.test.js`）。
- **C-A7-44** API：500 拒绝并带后端 message（同上）。
- **C-A7-45** API：401/403 对读写均 reject 且带 `status`（同上）。

> E2E：见 Copilot 域 §7（`tests/e2e/alerts-copilot-theme.spec.js`）。

### 8. Vue 实现中的缺陷与坏味道
1. **清理过期文案与后端语义不符**：确认框写“清理30天前的**已读**预警”，后端 SQL 删除 `created_at < now-30d` 的**全部**记录（不看 is_read）（`AlertsWorkspace.vue:620` vs `crypto-api-service/src/main/resources/mapper/AlertRecordMapper.xml:81-85`）。
2. 清理过期对非 ADMIN/OPS 必然 403，但按钮对所有用户可见；且 403 不会被当作权限态处理：后端 `BusinessException.forbidden` 返回 HTTP 403，`api/alert.js` 全部端点都**未**传 `errorFeedback:'inline'`，因此先由全局拦截器弹 `请求失败(403): …`，页面再弹“清理过期预警失败”（双重 toast；同理适用于本页所有 HTTP 失败的读写操作，见 `utils/request.js:165-172`）（`AlertServiceImpl.java:860`；`api/alert.js:135-140`）。〔审校修正〕
3. **时区口径不一致**：表格/详情 `formatTime` 与 K 线跳转用 `new Date(x)`（无时区字符串按本地时间），而“本页今日”统计与 Why 钻取用 `parseDateTime`（无时区按 UTC）（`useAlertPresentation.js:105-115`、`AlertsWorkspace.vue:276` vs `:254,362`）。同一 triggerTime 可能显示与跳转相差时区偏移。
4. 页面不订阅新预警 `alert` 事件，列表非实时；统计条展示“预警监控”实时卡容易让用户误以为列表实时。
5. 通知路由规则 CRUD API 已存在但无 UI（面板只显示规则计数）；`getAlertDetail`/`getAlertStats` 未使用，详情只用列表行快照（可能缺字段/过时）。
6. “批量标记已读”头部按钮 emit 名为 `mark-all-read`，函数名 `markAllRead`，但实际只处理选中项——命名误导。
7. 子组件直接 `v-model` 修改父传入的 `pagination` reactive prop（`AlertsManagementCard.vue:276,289-290`），并由 `size-change` 再次设置——双向写入、职责不清。
8. `formatRatioPercent/formatReturnPercent` 用 `Number(value)`，`null` 会显示为 `0.0%`/`0.00%`（伪造 0）（`AlertsDetailDialog.vue:302-312`）。
9. `formatLargeNumber` 对负数不做 K/M/B 缩写；`formatPrice` 固定 2 位，对低价币（如 <0.01）失真（`useAlertPresentation.js:79-103`）。
10. 通知投递表“等级”列直接显示英文枚举，严重度色彩映射与主表不一致（MEDIUM primary vs info）。
11. `api/alert.js` 放行 204、`unwrapNotificationResponse` 拒绝 204——两套信封判定。
12. degraded 状态下按钮只能“重新读取”，即使存在 `retryBacklog` 也无法发起重投（可能是有意，但需确认）。
13. 统计条在加载与错误期间整个隐藏，造成布局跳动。
14. 标识语义混用：后端 brief 的 `alertId` = 记录的业务 `alertId`，缺失时为 `String(id)`（`crypto-api-service/.../AlertBriefService.java:103-105,175`），所以 `mergeAlertBrief` 双匹配是必要的；但 Copilot 启动用 `alertId||id`、Why 请求用 `id??alertId`、KPI 埋点有时用 `id` 有时用 `alertId`（见 Why 域 §8）——新实现应统一“记录主键 id”与“业务 alertId”两个字段并显式命名。

### 9. 重设计机会（建议）
1. 建议把筛选与分页写入 URL query，支持分享/刷新保持与从 Dashboard 深链。
2. 建议把“已读/确认/解除”呈现为显式生命周期操作（OPEN→ACKED→RESOLVED），并支持批量解除。
3. 建议统计区区分“全库（/alerts/statistics）”与“本页”口径，或只保留全库统计，避免误读。
4. 建议新预警推送时显示“有 N 条新预警，点击刷新”提示，而不是静默或强插。
5. 建议为通知路由规则提供管理界面（API 已具备），并将通知面板折叠为次级区域。

<!-- 域 1 完成 -->

## 智能研判 Copilot（/copilot，route name `Copilot`）

### 1. 定位
跨行情、预警、套利、数据质量与运行态的**只读**证据研判工作台：用户在多轮会话中提问，后端（Java 门面 → Python 认知 Sidecar）执行受限调查工作流（工具调用 + 证据校验），返回带执行步骤、证据资格、可选动态图表的答案；另提供 `/rule`（自然语言 → CEP 规则编译 + 受限近似评估）与 `/replay`（反事实回放）两个本地斜杠命令（`router/index.js:97-108`，`features/copilot/components/ChatWelcomePanel.vue:6-7`）。
访问控制：路由无 `roles`，任何已登录用户（`router/index.test.js` “exposes Copilot as a first-class authenticated workspace”）。meta `module: 'cognition'` 在 src 中无消费方（待确认用途）。后端所有对话/会话接口要求已认证 userId，会话归属按 userId 校验，越权访问返回 404 `chat_session_not_found` 以隐藏存在性（`crypto-cognition-py/.../routes/agent.py:216-233`）。

**挂载模型（关键）**：`views/Copilot.vue` 只是空占位；真正的 `CopilotWorkspace` 由已鉴权应用壳持有（`features/layout/AppLayoutWorkspace.vue:216-223,269-279`）。首次进入 `/copilot` 后 `copilotOpened=true`，此后在任何业务页都保持挂载：在 `/copilot` 时全屏（`docked=false`），离开后变为右侧停靠栏（`docked=true`），对话实例与在途请求**不因路由切换重建或中断**。停靠栏仅在主区域宽度 >1200px 时可展开（`dockAvailable`，`AppLayoutWorkspace.vue:636-642`），否则只显示“全屏展开”入口。

### 2. 数据来源

所有 HTTP 经 `utils/request`（拦截器返回业务信封 `{code,message,data}`），流式接口直接 `fetch`。

| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `listChatSessions` | GET `/cognition/chat/sessions` | — | ChatPanel 挂载；每次对话成功/中断/停止后；删除后；错误重试 | 无轮询 | 数组项 `sessionId`(必须 string)、`title`、`symbol`、`messageCount`、`updatedAt`/`createdAt`；`data==null` 视为空数组（`contracts/cognition.js:170-180`） |
| `getChatSessionMessages` | GET `/cognition/chat/sessions/{encodeURIComponent(id)}/messages` | sessionId | 选择会话；历史加载失败后“重新加载” | — | 数组，逐条 `normalizeStoredMessage`；非数组抛 `会话消息响应格式无效`（`api/cognition.js:479-488`） |
| `deleteChatSession` | DELETE `/cognition/chat/sessions/{id}` | sessionId | 会话列表删除确认后 | 成功/未确认后重载列表 | 必须 `{deleted:boolean, sessionId:string}`（`contracts/cognition.js:183-189`）；后端在 turn 进行中返回 409（`agent.py:739-753`） |
| `streamChatMessage` | POST `/cognition/chat/stream`（`VITE_API_BASE_URL` 或 `/api` 前缀，fetch） | body `{sessionId, symbol, message, requestId}`；头 `Authorization: Bearer <内存 token>`、`Accept: text/event-stream` | 普通消息发送（非斜杠命令） | 单次，120s 总超时 | 见下“SSE 流协议” |
| `sendChatMessage` | POST `/cognition/chat` | 与流式**完全相同的 payload（同一 requestId）** | 仅当流式在收到任何帧前失败且 `streamFallbackAllowed===true`（HTTP ≥500） | — | `data` 经 `normalizeAgentResponse` |
| `compileCepRule` | POST `/cognition/cep/compile` | `{symbol: currentSymbol, rule}`；前置校验 rule 非空 ≤4000、symbol ≤64 | `/rule <文本>` | — | `data` 必须为非空字符串（编译后 JSON 文本） |
| `dryRunCepRule` | POST `/cognition/cep/dryrun` | `{compiledRuleJson}` ≤64000 | `/rule` 编译成功后自动串联 | — | `status`(必需)、`matchedTimes: string[]`(必需)、`engine`、`sampleBars`、`observedDays`、`totalTriggers`、`triggerFrequencyPerDay`、`diagnostics`、`limitations[]` |
| `replaySandbox` | POST `/cognition/sandbox/replay` | `{symbol, targetTime: 当前本地时间 'YYYY-MM-DD HH:mm:ss', excludeWhaleTxHash}`（各 ≤64/64/256） | `/replay <hash>` | — | 必需 `symbol,targetTime,timestamps[],realPrices[],counterfactualPrices[],realRsi[],counterfactualRsi[]`（等长、有限数）、`narrative`、`causalClaim:boolean`（`contracts/cognition.js:246-274`） |
| `trackKpiEvent` | POST `/cognition/kpi/event` | `{eventType, alertId, symbol, latencyMs, clientTs: Date.now(), extra: JSON 对象字符串}`；eventType 为空则不发 | 对话成功 `agent_chat_response`；消息反馈 `agent_chat_feedback`；Why 抽屉事件 | — | 不读响应；失败静默（仅 devWarn）（`api/cognition.js:228-258`） |
| `getKpiReport` | GET `/cognition/kpi` | 13 个可选过滤（`decisionQuality*`、`paperTrading*`），数值 0 保留 | **本范围未调用**（其他页面使用） | — | — |

后端 ChatRequest 校验（`crypto-api-service/.../CognitionController.java:300-320`）：`sessionId` 与 `requestId` **必填**、长度 8–64、正则 `^[A-Za-z0-9][A-Za-z0-9._:-]*$`；`message` 必填；`mode` 仅 `agent|facts_only`（默认 agent，前端从不发送）；`symbol` 缺省 `BTC-USDT`。因此**会话 ID 由客户端生成**：新会话用 `session-<uuid>`（`ChatPanel.vue:614`），`requestId` 为 `crypto.randomUUID()` 或 `chat-<ts>-<rand>`（`:345-348`）。流接口错误状态映射：400/404/409/422/429 透传，其余 → 503；带 `X-Cognition-Error`（如 `chat_turn_in_progress`、`chat_session_turn_in_progress`、`chat_request_id_conflict`）与 `Retry-After`（`CognitionController.java:380-438`）。同一用户活动流并发超限 → 429（`:387-390`）。

**SSE 流协议（v1，前后端对照确认）**

**有意变更 D36（REV-89）。** React 调查有一个 120 秒本地截止，流式请求和必要的 JSON 回退带发送时的剩余等待 `maxWaitMs`，保留原问题及 requestId。收到服务端明确的 `cognition_deadline_exceeded` 后结束本轮。服务仍可在其他预响应 5xx 时按原规则回退一次。服务端已接受后的超时由流式终态表达，页面显示本轮达到等待时限。
- 帧格式：`event: <type>\ndata: <JSON 信封>\n\n`；信封 `{version:1, sequence:<从 1 递增整数>, event:<与 event 行一致>, payload:{...}}`；单帧上限 64 KiB；空闲每 15s 发送注释心跳 `: heartbeat`（`crypto-cognition-py/.../routes/agent.py:412-424,625-639`）。前端：去 `\r`，按 `\n\n` 切帧，多行 `data:` 以 `\n` 拼接后 JSON.parse；仅注释/空白帧忽略（`utils/cognitionStreamProtocol.js:24-55`）。
- 事件类型（封闭集合，前端 `STREAM_EVENT_TYPES`）：`accepted, session, stage, step, tool_status, evidence, delta, final, completed, failed, cancelled, error, done`（`cognitionStreamProtocol.js:1-15`）。
- 后端真实发送顺序与 payload：
  1. `accepted {sessionId, requestId, mode}`（返回 StreamingResponse 前，`agent.py:658-661`）
  2. `stage {name:'initialize'}` → `session {sessionId, correlationId, symbol}`（`agent/state_graph.py:130-139`）
  3. `stage {name:'collect_evidence'}`；`tool_status {stepIndex, tool, status:'started'|'completed'|'failed'}`；`evidence {stepIndex, tool, provenance, source, retrievedAt}`；`step {stepIndex, status:'reasoning'}`（`state_graph.py:184-221,392-428`）
  4. 成功：若干 `delta {text}`（答案按 ~48KB 分块）→ `final {...AgentResponse 去掉 answer；steps 去掉 observation/actionInput、thought 截断 512；超限则删 viewSpec 并 truncated:true，再超限 steps=[]}` → `completed {sessionId, correlationId}` → `done {sessionId, correlationId}`（`agent.py:431-463,585-602`）
  5. 失败：`failed {code, reason}` → `error {code, reason}` → `done {reason:'invalidated'|'rejected'|'failed'}`；reason 如 `chat_session_invalidated`(409)、`agent_checkpoint_unavailable`(503)、`agent_stream_unavailable`(503)（`agent.py:603-620`）
  6. 服务端被取消且消费者仍在：`cancelled {reason:'client_cancelled'}`（之后无 done）（`agent.py:603-606`）
- 前端客户端规则（`api/cognition.js:288-457`）：
  - `sequence <= lastSequence` 的帧**静默丢弃**（重复/回退）；`!== last+1` → `sequence_gap`；`done` 之后任何帧 → `event_after_done`；`final` 之后只允许 `completed/done` → `event_after_final`。
  - 会话绑定：`session/final/completed/done` 若带 `sessionId`，必须为无首尾空白的非空字符串（否则 `invalid_session`），且与已绑定（请求 sessionId 或首次绑定）一致（否则 `session_mismatch`）；`session` 帧必须带合法 sessionId（解析器层校验）。校验失败发生在 `onEvent` 通知之前。
  - `delta.payload.text` 必须为字符串（`invalid_delta`），累加为 `streamedAnswer`；`final.payload` 必须为对象（`invalid_final`），`answer ?? streamedAnswer` 作为内容并 `normalizeAgentResponse`。
  - `error` 记录 `streamError`（缺省 `{reason:'agent_stream_unavailable'}`）。
  - 结束判定：流结束未收到 `done` → `missing_done`；有 `streamError` → 抛 `chat_stream_error:<reason>`（附 `streamError`）；无 final → `missing_final`。
  - **回退规则**：仅 `fetch` 成功但 `!response.ok` 且 `status>=500` 时 `streamFallbackAllowed=true`（附 `retryAfter`）；网络错误、409/422/429、HTTP 200 之后的任何错误（包括首帧前断开、协议错误、中止）一律 `false`，理由：服务端可能已 claim/执行该 turn，自动重放会并行执行或 409 覆盖（`:440-444`）。
  - 取消：外部 `signal` 与 120s 超时控制器合并（`AbortSignal.any` 或手动转发）；非正常结束时 `reader.cancel(aborted ? 'chat_stream_aborted' : <错误消息>)`，总是 `releaseLock` 并清理定时器（`:445-456`）。
  - 未使用的事件：`stage`、`evidence`、`completed`、`failed`、`cancelled` 仅透传给 `onEvent`，ChatPanel 不处理。

实时：本域不订阅 STOMP。

### 3. 业务规则与派生逻辑
1. **启动上下文规范化** `normalizeCopilotContext`（`features/copilot/copilotContext.js:26-42`，冻结对象）：`kind` 大写后须属于 `GENERAL/ALERT/MARKET/ARBITRAGE/DATA_QUALITY/OPERATIONS/ANALYSIS`，否则 GENERAL；`symbol` 经 `normalizeSymbol`（如 `ethusdt`→`ETH-USDT`），空则 `BTC-USDT`；`alertId` 转字符串 trim；`timestamp` 数字优先、否则 `Date.parse`，须为正有限数否则 null；`evidenceNodeIds` 接受数组或逗号串，trim、去重、最多 20 个；`sourceRoute/label/initialMessage` trim。
2. **URL 投影** `copilotContextToQuery`：仅 `context, symbol, alertId?, at?, evidence?(逗号拼接), from?`；**`label` 与 `initialMessage` 永不进入 URL**（`copilotContext.js:44-55`）。`copilotContextFromQuery` 反向重建（`:57-65`）。
3. **一次性富上下文** `useCopilotLaunchStore`：`prepare(ctx)` 存规范化上下文；`take(fallback)` 返回已准备的上下文（否则 fallback）并清空——**只消费一次**（`stores/copilotLaunch.js:9-25`）。
4. 工作台上下文解析：`take(fromQuery(route.query))`，无 label 时按 kind 补默认：ALERT 来自预警研判 / MARKET 来自行情中心 / ARBITRAGE 来自套利监控 / DATA_QUALITY 来自质量隔离台 / OPERATIONS 来自运行总览 / ANALYSIS 来自深度分析 / 其他 全局智能研判（`CopilotWorkspace.vue:110-128`）。
5. **已挂载时的新上下文**：监听 `route.fullPath` 与 `launchStore.pendingContext`；仅当位于 Copilot 路由且有待消费上下文时，把它放入 `pendingContext`（显示待确认条）并展开停靠栏；**不替换当前会话**。点击“新建并使用”（busy 时禁用且函数早退）→ 设为 activeContext 并 `contextRevision+1` 重建 ChatPanel；“忽略”丢弃（`CopilotWorkspace.vue:131-144`）。普通业务页导航不重建对话。
6. ChatPanel 挂载：`currentSymbol = context.symbol`；输入框预填 `context.initialMessage`，否则恢复草稿；**绝不自动发送**（包括 `/rule`）；有 initialMessage 时 emit `context-consumed`；然后加载会话列表（`ChatPanel.vue:266-274`）。
7. 草稿持久化：键 `copilot:chat:draft:user:<userId>`，userId 来自 localStorage `user_profile`，须为正安全整数，否则不读不写；挂载时计算键，之后每次读写都校验当前用户仍是同一人（切换账号不串写）；旧版无用户命名空间的 `copilot:chat:draft` 永不读取；每次输入写入，发送时清空（`ChatPanel.vue:189-198,276-293,757-758`）。
8. 交易对选择：预置 `BTC-USDT/ETH-USDT/SOL-USDT/BNB-USDT` + 当前交易对；**会话已有消息时禁用**切换（`ChatPanel.vue:33-42,259-264`）；选择历史会话时取 `session.symbol || context.symbol`（`:366`）。
9. **会话选择竞态**：`sessionSelectionRevision` 单调递增；过期历史响应丢弃，且不解除新请求的 loading（`:351-381`）。新建会话/删除当前会话/卸载都会自增序号使在途历史响应失效（`:384-395,428-434,219-223`）。
10. **运行中互斥**：存在 `chatAbort`（任何发送分支在途）时，切换会话 → info“请先停止当前研判，再切换会话。”；新建 → “请先停止当前研判，再开启新对话。”；删除当前会话 → “请先停止当前研判，再删除会话。”（删除确认返回后**再次检查**）（`:356-359,385-388,400-414`）。
11. 删除：`deletingSessionIds` 防重复；删除中的会话禁止选择（info“该会话正在删除，请等待操作完成。”）与发送（info“当前会话正在删除…”，且保留草稿）；`deleted!==true` → warning“服务端未确认删除，会话内容已保留，请刷新历史列表后核对。”并重载列表；成功 → success“会话已成功删除”，若为当前会话则清空视图（`:398-442`）。
12. **历史加载失败 ≠ 空会话**：`sessionDetailsError` 时消息区替换为 alert“历史消息加载失败，当前内容不能视为空会话。”+“重新加载”；此时发送被拦截（info“请先重新加载历史消息，或开启新对话。”）且草稿保留（`:68-71,455-458`）。
13. 发送流程 `handleSendMessage`（`:449-701`）：trim 为空或 loading 中直接返回 → 置 loading、清输入与草稿、创建 `AbortController` → 立即追加临时用户消息（`temp-user-<ts>`）→ 分支：
    - `/rule `：编译 → 追加 agent 消息“自然语言 CEP 规则编译结果”+ `viewSpec {type:'GENERIC', title:'Flink CEP JSON 规格书', data: 编译 JSON 文本}` → 追加 system 占位“正在读取 ClickHouse 可观测 K 线…” → dry-run → 移除占位 → 追加“CEP 受限近似评估报告”（状态/引擎/样本 K 线/观测跨度/匹配总数/日均频次/诊断/限制列表，明确“该结果不等价于 Flink 生产执行，也不表示规则已部署”）+ `viewSpec {type:'GENERIC', title:'触发时刻明细', data:{status, engine, totalTriggers, triggerFrequencyPerDay, sampleBars, observedDays, matchedTimes(非数组→[]), limitations}}`；失败追加“CEP 编译或近似评估失败”+ 错误消息（`:482-567`）。
    - `/replay `：`targetTime` 取**当前本地时间**；成功追加 agent 消息（内容=narrative 或“反事实回放模拟已完成！”）+ `viewSpec {type:'COUNTERFACTUAL_DOUBLE_TRACK', title:'反事实双轨模型: <symbol>', data: 结果}`；失败追加“反事实 What-If 沙箱模拟失败”（`:569-608`）。
    - 其他：流式调用；`onEvent` 仅接受递增 sequence；`session` 事件**立即**把 `activeSessionId` 设为服务端确认的会话（取消后也能找回）；阶段文案：accepted/session→“请求已接收，等待服务端处理…”、step→“服务端正在执行证据研判…”、tool_status→“工具 <tool>：执行中/已返回/执行失败”、delta→“结论已生成，正在接收结果…”、final→“正在确认结果保存…”（`:625-642`）。成功：追加带决策追踪字段的回复、更新 activeSessionId、记录 KPI、重载会话列表（`:644-651`）。
    - 失败分支：AbortError/CanceledError → system“已停止接收本次研判。服务端是否已停止或保存结果尚未确认，请重新打开会话核对后再决定是否重试。”+ 重载列表（`:653-666`）；`streamFallbackAllowed===true` → 同 payload JSON 回退一次，再失败追加“推理大脑执行故障…本次请求未获得可确认的结论。”（`:667-685`）；其他 → 保留 `streamSessionId` 为当前会话，system“推理流已中断。请重新打开会话检查服务端是否保存了结果，再决定是否重试。”+ 重载列表（`:686-696`）。
    - finally：loading=false、chatAbort=null。
14. **答案不做增量渲染**：`delta` 只更新阶段文案，最终消息在 `final` 后一次性追加。
15. 加载计时：loading 变为 true 时 `loadingElapsed` 归零并每秒 +1，阶段文案重置为“正在连接研判服务…”；计时器只显示等待时长，不推测进度（`:200-217`）。历史加载时阶段显示“正在读取历史消息…”（`:77`）。
16. 决策追踪 `withAgentDecisionTrace`（仅 agent 消息）：`decisionTraceId = agent:<sessionId>:<messageId>`（非 `[A-Za-z0-9_.-]` 替换为 `_`，缺失回退 `session-unknown` / `message-<ts>`）；`decisionTriggerTimestamp = Date.parse(createdAt)`，无效则 `Date.now()`（`:310-343`）。
17. KPI `agent_chat_response`（`:704-723`）：`alertId = context.alertId || null`、`symbol=currentSymbol`、`latencyMs=发送至回复耗时`、extra `{source:'agent-chat', sessionId, messageId, grounded??null, evidenceCount??null, dataMissingReason||null, isTemplateFallback===true, fallbackReason||null, stepCount, decisionTraceId, decisionTriggerTimestamp}`；中止/中断不发。
18. 消息反馈 `agent_chat_feedback`：仅 agent 消息，feedback ∈ `HELPFUL/MISLEADING/ADOPTED/IGNORED`；`latencyMs:null`；`grounded/evidenceCount` 未知时保持 null（**不得推断**）（`:726-749`）。
19. 消息归一化（`utils/cognitionMessageAdapter.js`）：已知字段类型校验（字符串字段 `sessionId, mode, answer, content, fallbackReason, dataMissingReason, correlationId, messageId, createdAt`；布尔 `isTemplateFallback, grounded, truncated`；数值 `evidenceCount(非负安全整数), tokensIn, tokensOut, totalTokens, totalLatencyMs`；`viewSpec` 为字符串或对象；`steps` 为对象数组，`thought/actionName` 字符串、`stepIndex/latencyMs` 有限数），null 视为缺省，未知字段保留（`:59-117`）。step 映射 `stepIndex→stepNumber(缺省 index+1)`、`latencyMs→durationMs(缺省 0)`、`actionName→action`、`actionInput/observation` 非字符串 JSON 序列化（`:126-133`）。角色：`assistant→agent`、`user→user`、其他→`system`。实时回复 `messageId` 前端生成 `agent-<ts>-<seq>-<uuid>`、`createdAt=now`；历史消息用服务端值（`:139-192`）。
20. 消息气泡（`ChatMessageBubble.vue`）：内容走 `renderMarkdown`；`truncated` 显示“本次流式结果未完整展示，部分步骤或图表已省略。请从历史会话重新读取完整记录；这不表示没有证据。”；`viewSpec` 解析（字符串 JSON 或对象，`'{}'`/无 `type` 视为无），`data = obj.data || obj`（`:122-149`）；证据资格只认布尔 `grounded` 与有限数 `evidenceCount`，否则 null（`:100-120`）；时间 `HH:mm:ss`。
21. 步骤时间线（`ChatStepTimeline.vue`）：仅 steps>0 显示；“N 条记录”“M 次工具调用”（action 非空且非 `final_answer`）；证据资格：`grounded===true`→“项目证据 N 项/数量未知”，`false`→“项目证据不足”，其他→“证据资格未知”；`isTemplateFallback`→“降级：<fallbackReason|原因未提供>”；折叠区每步“步骤 n · 耗时 xms”、步骤说明（有 thought 才显示）、“工具调用/输出动作：action(actionInput)”、返回记录（JSON 美化）（`:1-96`）。
22. Markdown/XSS（`utils/markdown.js`）：markdown-it `html:false, linkify:true, breaks:true`；所有链接 `target=_blank rel="noopener noreferrer"`；DOMPurify 消毒，额外禁 `style/iframe/form/script` 标签与 `style/onerror/onload/onclick` 属性。所有 `v-html` 只能使用此函数或其输出（ChatMessageBubble、反事实叙事）。
23. Trace 按钮：显示 `activeSessionId`，>16 字符缩写为 `前8…后4`；点击复制完整值，无剪贴板 API → error“当前浏览器不支持自动复制，请手动选择 Trace ID”（`ChatPanel.vue:164-181`）。注意此处“Trace ID”实为**会话 ID**。
24. 停靠：初始 `minimized=true`；宽度滑块 400–480px 步长 10，默认 440；`aria-expanded`/`aria-controls` 指向共享对话区；焦点恢复：仅当焦点原本在助手内时，停靠不可用→聚焦“全屏展开”，切换全屏→聚焦对话区（`CopilotWorkspace.vue:82-103`）。
25. 页面 data-state 取自 ChatPanel 的**会话列表状态**（loading/error/success/empty，errorCode `copilot_sessions_unavailable`）（`ChatPanel.vue:144-158`）。

### 4. 界面清单
- 区块（自上而下）：
  1. 页头：标题“智能研判”、描述“只读证据研判工作台”；动作：停靠时“全屏展开”（跳转 `/copilot`，不带 query）、停靠且可用时“打开/收起”；治理徽标“只读建议 | 证据约束”（停靠时隐藏）（`CopilotWorkspace.vue:13-31`）。
  2. 停靠且展开时：侧栏宽度滑块（`:33-37`）。
  3. 待确认上下文条（role=status）：“新的研判上下文：<label>。当前会话保持不变。”+“新建并使用”/“忽略”（`:38-42`）。
  4. ChatPanel：左侧历史会话栏（仅全屏且展开“历史”时可见；`v-show` 保持实例）；右侧对话视窗：头部【历史切换按钮（全屏才有）+ 交易对选择 + Trace 按钮】→ 上下文横幅【CONTEXT + label + “告警 <alertId>”】→ 消息区 → 输入区（`ChatPanel.vue:1-98`）。
- 会话列表（`ChatSessionList.vue`）：“开启新对话”；每项：标题（`title||symbol||'BTC-USDT'`）、symbol 徽标、“N 条”（>0）、时间 `MM-DD HH:mm`（`updatedAt||createdAt`，无效“—”）、删除按钮（aria“删除会话 <标题>”）；活动项 `aria-current`；错误：“历史会话加载失败，重新加载”；空：“暂无历史会话”。
- 消息区（`ChatMessageList.vue`）：无消息→欢迎面板（“智能研判”+说明+三张快捷指令卡：深度行情诊断 / 自然语言规则编译 / 反事实回放，点击**只填入输入框**）；消息气泡列表；loading 时加载气泡（阶段文案 + 动画 + `Ns`）。
- 消息气泡：头像、步骤时间线、Markdown 内容、截断提示、内嵌动态视图、时间；agent 消息四个反馈按钮“有用/误导/采纳参考/忽略”（无选中态，可重复点击）。
- 输入区（`ChatComposer.vue`）：斜杠建议面板（输入恰为 `/` 时显示，“快捷风控协作指令集”，两项 `/rule `、`/replay `；输入不含 `/` 时隐藏）；3 行文本域，占位“输入消息，键入 '/' 触发快捷风控编译与反事实实验指令...”；Enter 发送、Shift+Enter 换行；按钮：在途可取消→“停止接收”，否则“发送指令”（历史加载中显示“加载历史中”并禁用，不提供假停止）。
- 弹窗：删除会话确认“确定要删除这个会话以及所有聊天与推理记录吗？”/“确认删除”。
- 动态视图（`DynamicViewRenderer.vue` + `dynamicView*.js`），头部（有 title 时）显示标题与类型标签（注册表名称）。类型与数据形状：
  | type | 注册名 | 数据形状 | 展示与规则 |
  |---|---|---|---|
  | `KLINE_TREND` | K线趋势图 | 数组或 `{klines:[], interval?}`；行为对象 `{open_time|openTime|time, open, high, low, close, volume?}` 或元组 `[time, o, h, l, c, v?]` | `qualifyKlines`：任一行时间无效/≤0、OHLC 非正或非数值（空串、布尔、Infinity）、`low>min(o,c)`、`high<max(o,c)`、volume<0、重复时间 → **整窗无效**不绘图（“K 线证据格式、价格关系或时间顺序异常，暂不绘图。”）；空数组→“暂无 K 线样本，不能据此判断行情。”；按时间升序排序副本（Java 返回倒序）；volume 缺失计数提示“N 条 K 线成交量未知，未按零成交量绘制。”且以 null 绘制；摘要：区间幅度 `(末收-首收)/首收`、最高、最低、interval 缺省 1m（`dynamicViewKline.js:16-79`） |
  | `ORDERBOOK_SNAPSHOT` / `ORDERBOOK_AREA` | 盘口深度图 | `{bids:[[price,qty]...], asks:[[price,qty]...], provenance?, synthetic?}` | 来源徽标：`synthetic===true`→SYNTHETIC“当前盘口为系统合成数据，仅供示意，不代表真实挂单”；provenance 非四值之一→UNKNOWN“盘口来源未声明，暂不作为真实观测使用”；摘要：中间价 `(bids[0]+asks[0])/2`、买/卖总量、倾斜度 `(bid-ask)/(bid+ask)`；累计深度阶梯图（`dynamicViewOrderbook.js`） |
  | `TRADE_BURST` | 成交大单脉冲 | 数组或 `{trades:[{price, qty, maker|m, eventTime|time|T, tradeId|id}]}` | 买卖成交额（price×qty，maker 为卖）与占比（无成交时 50/50）、环形图；明细表按时间倒序：价格、数量(4 位)、成交额(<quote>)、BUY/SELL（文字+颜色）、时间 |
  | `ONCHAIN_FLOW` | 巨鲸链上流水 | 数组或 `{transfers:[{fromAddress,toAddress,amount,asset,valueUsd|amountUsd,blockTime,txHash}]}` | 力导向图（前 10 笔，地址缩写 `前6...后4`，线宽 `min(6, 1+usd/2e6)`）；明细：金额、`valueUsd>1e6`“超大额鲸鱼”、USD、From→To、区块时间、Tx |
  | `COUNTERFACTUAL_DOUBLE_TRACK` / `SANDBOX_REPLAY` | 反事实模拟沙箱 | `{narrative, timestamps[], targetTime, realPrices[], counterfactualPrices[], realRsi[], counterfactualRsi[], causalClaim}` | 叙事 Markdown（消毒）；上图真实/反事实价格，`targetTime` 处“事件剔除点”标线；下图 RSI（0–100，70/30 虚线）；空 timestamps→“反事实模拟轨迹为空”（`dynamicViewCounterfactual.js`） |
  | 其他（含 `GENERIC`） | 量化数据看板 | 任意 | JSON 美化展示 |
  报价币种从 symbol 推断（`-` 分隔取末段，或以 USDT/USDC/USD/BTC/ETH 结尾），价格 `toLocaleString` 2 位 + 币种，非有限→`- <quote>`（`DynamicViewRenderer.vue:424-442`）。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载（会话列表） | 页面 `data-state=loading`；列表区无专门 loading，显示“暂无历史会话”直到返回（见 §8） |
| 加载（历史消息） | 输入按钮“加载历史中”禁用；加载气泡“正在读取历史消息…” |
| 加载（研判中） | 加载气泡显示服务端事件驱动的阶段 + 秒数；“停止接收”可用 |
| 空 | 无消息→欢迎面板；无会话→“暂无历史会话” |
| 错误（可重试） | 会话列表失败：列表内“历史会话加载失败，重新加载”，页面 data-state=error；历史消息失败：alert + 重新加载，并阻止发送；Why/流失败：以 system/agent 消息形式落在对话中 |
| 权限不足 | 无专门处理；401/403 被当作普通失败（待确认：由全局 request 拦截器处理登录跳转） |
| 陈旧 | 无 |
| 实时断开 | 流中断 → “推理流已中断…”；不自动重试，不自动回放 |
| 部分失败 | `truncated` 提示；`/rule` 编译成功但 dry-run 失败时编译结果保留并追加失败消息 |

### 6. 交互与跨页联动
- URL query（进入时）：`context`(kind)、`symbol`、`alertId`、`at`(毫秒)、`evidence`(逗号分隔 nodeId)、`from`(来源路由)。仅在 Copilot 首次挂载或经“新建并使用”时生效；`at`、`evidence`、`from` 在 ChatPanel 中**未被使用**（只用于上下文对象）。
- 富上下文（store，不入 URL）：`label`、`initialMessage`、`evidenceNodeIds`。
- 来源页面与上下文（全部经 `CopilotLaunchButton`：`prepare` → `router.push({name:'Copilot', query})` → emit `launch`，`components/CopilotLaunchButton.vue:38-42`）：
  | 来源 | kind | symbol | label | initialMessage |
  |---|---|---|---|---|
  | /alerts 页头 | GENERAL | 已提交筛选 symbol 或 BTC-USDT | 来自预警管理 | — |
  | /alerts 行“让 Copilot 解释” | ALERT | 行 symbol | 来自预警列表 · <symbol> | 诊断模板（见 Alerts §6），带 alertId、timestamp |
  | /alerts Why“携带证据继续对话” | ALERT | 告警 symbol | 来自智能追因 · <symbol> · Trace <correlationId> | 含 alertId、Trace、证据节点列表的模板；带 evidenceNodeIds |
  | /market | MARKET | currentSymbol | 来自行情中心 · <symbol> | 请结合当前 K 线、预警、套利、资金费率和模型特征，对该交易对进行只读研判。（`features/market/MarketWorkspace.vue:5-13`） |
  | /arbitrage | ARBITRAGE | appliedQuery.symbol 或 BTC-USDT | 来自套利监控 · <symbol|全市场> | 请结合跨所套利事件、K 线、资金费率和相关预警，评估当前机会与风险，仅提供只读建议。（`features/arbitrage/ArbitrageWorkbenchWorkspace.vue:12-20`） |
  | /dq-quarantine | DATA_QUALITY | appliedQuery.symbol 或 BTC-USDT | 来自质量隔离台 · <symbol|exchange|全局> | 请结合项目运行态、DQ 可疑事件、相关预警与数据新鲜度，复核当前质量风险并给出只读处置建议。（`features/dq/DqQuarantineWorkbenchWorkspace.vue:10-18`） |
  | /analysis | ANALYSIS | selectedSymbol | 来自深度分析 · <symbol> | 请复核当前技术指标、模型信号、数据质量和市场上下文，给出证据约束的只读研判。（`features/analysis/AnalysisWorkspace.vue:29-37`） |
  | /dashboard | OPERATIONS | selectedSymbol | 来自运行总览 | 请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。（`features/dashboard/DashboardWorkspace.vue:13-20`） |
- 上下文对后端的影响：仅 `symbol` 进入请求；`kind/alertId/evidenceNodeIds` **不发送给后端**，只体现在横幅、KPI `alertId` 与预填文本中。
- 键盘：Enter 发送 / Shift+Enter 换行。
- 本地持久化：草稿（按用户命名空间）；无其他偏好持久化（历史栏展开、停靠宽度、最小化均不持久）。
- 历史栏切换、停靠/全屏切换不重新请求、不清空草稿、不替换组件实例（`ChatPanel.test.js` “toggles history…”）。

### 7. 测试揭示的必须行为

> 2026-10-21 为 B3 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **C-C7-01** 上下文：kind 闭集与大小写归一（`copilotContext.test.js`）。
- **C-C7-02** 上下文：symbol 归一、alertId 字符串化、timestamp 解析、evidenceNodeIds 去重，结果冻结（同上）。
- **C-C7-03** 上下文：URL 投影不含 initialMessage（同上）。
- **C-C7-04** 上下文：富上下文只消费一次，第二次返回 fallback（同上）。 有意变更 → 09 M59：没有一次性富上下文仓库：页面经 `CopilotLaunchContext` 直接把主题交给会话；`/copilot` 地址里的主题交出一次后即从地址移除，刷新或返回不会再交一次。
- **C-C7-05** 启动按钮：store 中保留 label 与 initialMessage，路由 query 只含稳定标识且不含提示词（`CopilotLaunchButton.test.js`）。 有意变更 → 09 M59：启动不改地址：主题与问题直接交给工作区的会话并打开证据坞，地址里既无提示词也无主题。
- **C-C7-06** 工作台：停靠时初始最小化且对话区隐藏（`CopilotWorkspace.test.js`）。 有意变更 → 09 M59：没有停靠/最小化工作台：证据坞初始关闭，由「研判」或顶栏按钮打开。
- **C-C7-07** 工作台：宽度 400–480 并写入样式变量（同上）。 有意变更 → 09 M59：证据坞宽度 360–560 px（默认 440），方向键/Home/End 调整，作为偏好保存在本浏览器。
- **C-C7-08** 工作台：停靠、全屏、最小化切换保持同一 ChatPanel 实例（同上）。 有意变更 → 09 M59：整个工作区只有一个会话控制器：证据坞与 `/copilot` 页显示同一个会话，在坞中开始的研判在研判页继续可见。
- **C-C7-09** 工作台：焦点在助手内时窄化 → 焦点到“全屏展开”，全屏 → 焦点到对话区；焦点在业务页时不抢焦点（同上）。 有意变更 → 09 M59：宽屏证据坞在页面旁打开且不移动焦点；窄屏证据坞是模态对话框，焦点进入、关闭后回到触发按钮。
- **C-C7-10** 工作台：同路由新上下文在研判进行中只排队（按钮禁用），空闲确认后才替换对话并清空 store（同上）。
- **C-C7-11** 工作台：挂载时消费已准备的 ALERT 上下文（同上）。
- **C-C7-12** 工作台：显示“只读建议 / 证据约束”（同上）。 有意变更 → 09 M59：欢迎面板写明「只读判断；每个结论都附可核对的证据」，不再用治理徽标。
- **C-C7-13** 工作台：data-state 跟随 ChatPanel（同上）。 有意变更 → 09 M59：没有 data-state 属性：会话列表的读取中（骨架）、失败与空态各自以可见文本呈现。
- **C-C7-14** ChatPanel：在途请求跨工作台模式与路由切换存活，仅卸载时中止（`ChatPanel.test.js`）。
- **C-C7-15** ChatPanel：上下文预填在历史返回前完成、不执行任何 API、用户修改不被覆盖（同上）。
- **C-C7-16** ChatPanel：草稿恢复不触发调查（同上）。
- **C-C7-17** ChatPanel：草稿按账号隔离、旧版键不恢复、无合法 userId 不持久化（同上）。
- **C-C7-18** ChatPanel：乱序的历史结果被忽略，且不解锁新请求（同上）。
- **C-C7-19** ChatPanel：新建会话后迟到的历史不回填（同上）。
- **C-C7-20** ChatPanel：在途时选择、新建、删除会话均被拒绝，停止后恢复（同上）。 有意变更 → 09 M59：研判进行中，选择、新建、删除会话的控件禁用并写明原因，而不是点击后再提示。
- **C-C7-21** ChatPanel：删除确认返回时复查运行态（同上）。
- **C-C7-22** ChatPanel：删除中的会话禁止发送且保留草稿（同上）。
- **C-C7-23** ChatPanel：删除失败或未确认时保留会话并可继续发送（同上）。
- **C-C7-24** ChatPanel：历史失败不等于空、阻止发送，重试后恢复（同上）。
- **C-C7-25** ChatPanel：会话列表失败通过 data-state-change 上报 `copilot_sessions_unavailable`（同上）。 有意变更 → 09 M59：不再上报 data-state-change：会话列表失败时写「认知服务暂不可用」（信封 503）或失败原因，并提供「重新读取」。
- **C-C7-26** ChatPanel：选择会话渲染消息，Trace 缩写为 `session-…long` 并可复制（同上）。 有意变更 → 09 M59：Trace 改称「会话 ID」，缩写为前 8…后 4 并可复制；每条回答另列「关联 ID」（correlationId）。
- **C-C7-27** ChatPanel：新会话请求的 `sessionId` 以 `session-` 开头并含 requestId（同上）。
- **C-C7-28** ChatPanel：回复后重载会话列表，并上报字段精确的 KPI（同上）。
- **C-C7-29** ChatPanel：反馈 KPI 复用回复的 decisionTraceId / decisionTriggerTimestamp（同上）。
- **C-C7-30** ChatPanel：继续已有会话后列表元数据刷新（同上）。
- **C-C7-31** ChatPanel：未知证据资格在反馈中保持 null（同上）。
- **C-C7-32** ChatPanel：ALERT 上下文横幅显示 label 与“告警 <id>”，KPI 带 alertId（同上）。 有意变更 → 09 M59：横幅写「预警 <业务 ID>」（全站用「预警」）；KPI 的 alertId 为业务 ID。
- **C-C7-33** ChatPanel：斜杠建议与快捷指令只填入输入框（同上）。
- **C-C7-34** ChatPanel：CEP dry-run 报告含状态、样本数与“不表示规则已部署”；matchedTimes 非数组时置空（同上）。 有意变更 → 09 M59：试算报告标「本地结果 · 未保存到会话」、无反馈；接口层对 matchedTimes 非字符串数组整体拒绝（见 C-C7-74），报告不会拿到非数组。
- **C-C7-35** ChatPanel：5xx 且未收到任何帧时以**相同 payload / requestId** 回退一次（同上）。
- **C-C7-36** ChatPanel：协议错误不回退，并显示“推理流已中断”（同上）。
- **C-C7-37** ChatPanel：收到 session 后失败不回退，且保留 Trace（同上）。
- **C-C7-38** ChatPanel：停止后保留已确认会话、重载列表、不发 KPI、不重发（同上）。
- **C-C7-39** ChatPanel：加载气泡初始阶段为“正在连接研判服务…”与 0 秒（同上）。
- **C-C7-40** Composer：仅在可取消请求时显示“停止接收”；历史加载中显示禁用的“加载历史中”（`ChatComposer.test.js`）。 有意变更 → 09 M59：历史读取中发送按钮为禁用的「读取历史中」；「停止接收」只在研判或本地命令进行中出现。
- **C-C7-41** 会话列表：元数据、缺省 symbol 与“—”时间、事件载荷（`ChatSessionList.test.js`）。
- **C-C7-42** 消息列表：欢迎面板、气泡、加载气泡与 scrollToBottom（`ChatMessageList.test.js`）。
- **C-C7-43** 气泡：Markdown 渲染 `<strong>`、时间格式、四个反馈（`ChatMessageBubble.test.js`）。
- **C-C7-44** 气泡：截断提示且不渲染视图；畸形 steps 不崩溃（同上）。 有意变更 → 09 M59：截断提示保留且不渲染视图；畸形 steps 使整条消息被拒绝，历史读取显示失败而不是半条气泡（与 C-C7-69 一致）。
- **C-C7-45** 气泡：未知证据资格保持 null；用户消息无时间线、视图与反馈（同上）。
- **C-C7-46** 时间线：不从工具执行推断证据资格；`grounded:false` 显示“项目证据不足”（`ChatStepTimeline.test.js`）。
- **C-C7-47** 时间线：展示降级原因与步骤细节；无 thought 不编造“步骤说明”（同上）。
- **C-C7-48** 欢迎面板三张卡（`ChatWelcomePanel.test.js`）；加载气泡（`ChatLoadingBubble.test.js`）。
- **C-C7-49** 动态视图：空或非法 K 线不绘图并说明；成交量未知时披露但仍绘图（`DynamicViewRenderer.test.js`）。
- **C-C7-50** 动态视图：注册表元数据；未知类型以 JSON 兜底；合成盘口标注（`DynamicViewRenderer.test.js`、`dynamicViewRegistry.test.js`）。
- **C-C7-51** K 线视图：整窗拒绝 10 类非法行与重复时间（`dynamicViewKline.test.js`）。
- **C-C7-52** K 线视图：倒序 snake_case 输入按时间排序且不改原数组；元组契约；空与非法区分（同上）。
- **C-C7-53** 盘口视图：累计深度（`dynamicViewOrderbook.test.js`）。
- **C-C7-54** 成交视图：按时间倒序且不改原数组，maker 计为卖（`dynamicViewTradeBurst.test.js`）。
- **C-C7-55** 链上视图：地址缩写，线宽上限 6（`dynamicViewOnChainFlow.test.js`）。
- **C-C7-56** 反事实视图：叙事按 Markdown 渲染并消毒 `<img>`、`<script>`（`dynamicViewCounterfactual.test.js`）。
- **C-C7-57** 流协议：请求带 Bearer 与 `Accept: text/event-stream` 头（`api/cognition.test.js`、`utils/cognitionStreamProtocol.test.js`）。
- **C-C7-58** 流协议：支持 `\r\n` 与多行 data（同上）。
- **C-C7-59** 流协议：final 非对象或 steps 非数组时拒绝，并 cancel + releaseLock（同上）。
- **C-C7-60** 流协议：delta 重组为答案；final 之后的 delta 拒绝（同上）。
- **C-C7-61** 流协议：序号跳跃拒绝并以原因 cancel；重复序号忽略（同上）。
- **C-C7-62** 流协议：任一绑定事件的会话变更拒绝且不通知；首次绑定后 final 属于不同会话时拒绝（同上）。
- **C-C7-63** 流协议：非法 sessionId（含首尾空格、非字符串）拒绝（同上）。
- **C-C7-64** 流协议：无 data 的帧为 `invalid_frame`，未知事件为 `unsupported_event`，sequence 0 为 `invalid_envelope`（同上）。
- **C-C7-65** 流协议：409/422/429 不回退且携带 Retry-After；503 允许回退（同上）。
- **C-C7-66** 流协议：网络错误、首帧前 reset、中止、空流、缺 done 均不回退（同上）。
- **C-C7-67** 流协议：error + done 抛出 `chat_stream_error:<reason>`（同上）。
- **C-C7-68** 流协议：JSON 回复经归一化（同上）。
- **C-C7-69** 消息适配：13 类畸形字段拒绝（`utils/cognitionMessageAdapter.test.js`）。
- **C-C7-70** 消息适配：null 字段接受且不改输入；历史 fallback 标志 true / false / null / undefined 原样保留（同上）。
- **C-C7-71** API 契约：Why 与 feedback 端点不改载荷；snake_case 的 Why 元数据归一（`api/cognitionBase.test.js`）。
- **C-C7-72** API 契约：KPI 过滤保留 0；会话解包（同上）。 有意变更 → 09 M59：KPI 报表读取（仅 ADMIN/OPS）不属于本页；会话列表 `data` 为 null 视为空列表。
- **C-C7-73** API 契约：CEP 与 sandbox 的端点与 signal；入参越界在发送前拒绝（同上）。
- **C-C7-74** API 契约：响应 403、空串、matchedTimes 非字符串、缺字段时拒绝；会话列表与消息畸形时拒绝（同上）。
- **C-C7-75** KPI：extra 对象转为 JSON 文本；合法 JSON 文本原样；非对象或非法 JSON 为 `'{}'` 并只记录原因（`api/cognition.test.js`）。 有意变更 → 09 M59：extra 在类型上总是对象，序列化为 JSON 文本；超过 16384 字符时发送 `{}`。
- **C-C7-76** KPI：空 eventType 不发送；0 延迟保留；失败静默（同上）。 有意变更 → 09 M59：eventType 是封闭类型，不存在空值；0 延迟保留；失败静默。
- **C-C7-77** Markdown：粗体、行内代码、列表、代码块、表格（`utils/markdown.test.js`）。
- **C-C7-78** Markdown：原始 `<script>`、`<img onerror>` 不产出可执行标签（同上）。
- **C-C7-79** Markdown：外链带 `_blank` 与 `noopener noreferrer`（同上）。
- **C-C7-80** 类型契约：SSE 事件为封闭集合，sequence 必须为数字；Why `confidence` 必须为数字（`tests/types/cognition-stream.contract.js`、`tests/types/cognition-why.contract.js`）。
- **C-C7-81** E2E：暗色主题语义表面；全程无 pageerror、无 a11y 违规（`tests/e2e/alerts-copilot-theme.spec.js`）。
- **C-C7-82** E2E：/alerts 页头“智能研判”跳转 `/copilot?context=GENERAL` 并显示欢迎面板；对话区不超出视口、无整页滚动（同上）。 有意变更 → 09 M59：预警页头的「研判」打开证据坞（B3-02）；`/copilot` 可直达，显示欢迎面板与历史会话，对话区在视口内、整页不滚动。
- **C-C7-83** E2E：“智能追因”抽屉挂在 body 且全高（同上）。 有意变更 → 09 M58：Why 报告是证据坞的「追因」主题，宽屏在页面旁、窄屏为模态面板，均占满可用高度。
- **C-C7-84** E2E：“携带证据继续对话”跳转 `/copilot?context=ALERT`，横幅含 `来自智能追因 · BTC-USDT · Trace trace-e2e-1` 与“告警 alert-e2e-1”（同上）。 有意变更 → 09 M58：「携带证据继续研判」不跳转：坞切到「研判」，以 ALERT 主题与「预警 <业务 ID>」横幅预填问题。
- **C-C7-85** E2E：模型证据卡在 640px 宽不横向溢出（同上）。（该 spec 与现实现存在不一致，见 §8。） 有意变更 → 09 M58：Why 报告在 390 px 宽的手机上不横向溢出。

### 8. Vue 实现中的缺陷与坏味道
1. **E2E 与实现脱节（待确认是否仍在 CI 运行）**：spec 期望从 Why 继续后页面出现回答文本（`alerts-copilot-theme.spec.js:228`），但实现**从不自动发送** initialMessage；spec 点击 tab“时序归因流”（`:286`），实际 tab 文案为“证据时间线”（`WhyDrawer.vue:155`）。
2. 不做增量渲染：后端分块发送 `delta`，前端只在 final 后一次性显示，长回答体验差；`stage/evidence/completed/failed/cancelled` 事件被忽略。
3. 409/429（turn 进行中、并发超限）与 `Retry-After` 被统一呈现为“推理流已中断”，用户无法得知应等待多久或原因（`ChatPanel.vue:686-696`）。
4. 流式 final 的 steps 已被后端剥离 observation/actionInput，实时消息的时间线显示“工具调用：name()”且无返回记录，只有重新打开会话才完整——同一消息前后展示不一致且无提示（`agent.py:431-449`）。
5. 用户临时消息（`temp-user-*`）与 `/rule`、`/replay` 产生的本地 agent/system 消息**不持久化**，重新打开会话后消失；它们还带反馈按钮，会对非服务端回答上报 `agent_chat_feedback`。
6. `/replay` 的 `targetTime` 用浏览器本地时间“现在”，与回放语义（指定事件时刻）不符，且时区未声明。
7. `/replay` 结果的 narrative 同时作为消息正文和视图内叙事渲染两次；`causalClaim` 字段被校验但不展示。
8. 上下文中的 `alertId`、`evidenceNodeIds`、`kind`、`at` 不传给后端，只拼进提示文本，“携带证据”实为携带文本。
9. 页面 data-state 只反映会话列表加载；会话列表加载中显示“暂无历史会话”（伪空态）。
10. `ChatStepTimeline` 接收 `dataMissingReason` 却从不展示；消息无 steps 时证据资格条整体不显示（`ChatStepTimeline.vue:2-14`）。
11. Trace 按钮复制的是 sessionId，而 Why 抽屉的 “Trace ID” 是 correlationId——同名不同义。
12. Composer `@keydown.enter.exact` 未判断输入法组合态（`isComposing`），中文输入法回车确认可能误发送（待确认 Element Plus 是否拦截）。
13. 动态视图坏味道：渲染器按大小写精确匹配 type，而注册表做大小写归一（小写 type 会显示正确标签却落入 JSON 兜底）；TRADE_BURST 摘要识别 `maker||m`、`eventTime||time||T`，明细表只认 `maker`、`time`——同一数据两处结论可能不一致；无成交时占比显示 50/50（伪造）；盘口档位缺值按 0；ONCHAIN_FLOW 明细 `tx.amount.toLocaleString()` 在 amount 缺失时抛错；反事实横轴只显示 `HH:mm`，跨日数据会重名，且“事件剔除点”标线按格式化后的字符串匹配；ECharts tooltip formatter 拼接未转义的地址字符串为 HTML（链上流图 `dynamicViewOnChainFlow.js:76-82`），存在注入面。
14. Markdown 允许 `![](url)` 生成 `<img>`（DOMPurify 默认放行），LLM 输出可触发外部图片请求（隐私/追踪风险，待确认是否需要禁图）。
15. `normalizeAgentResponse` 每次生成新 messageId，`sendChatMessage` 回退时与服务端 messageId 无关联，KPI 的 decisionTraceId 与后端 `recordServerAgentResponse` 记录的 requestId 无法对齐（`CognitionController.java:550-567`）。
16. `CopilotWorkspace` 监听不到 `context-consumed`（ChatPanel emit 无人消费）；`mode`（facts_only）后端支持但前端无入口。
17. 删除会话、切换会话等多处用 toast 提示“请先停止…”，而不是禁用对应控件。

### 9. 重设计机会（建议）
1. 建议增量渲染答案（delta），并把 `tool_status/evidence` 事件渲染为实时证据清单，替代单行阶段文案。
2. 建议把 409/429 显式呈现为“该会话已有研判进行中/并发已满，约 N 秒后可重试”，并提供“打开会话核对结果”主操作。
3. 建议将启动上下文作为结构化参数（alertId、evidenceNodeIds）发送给后端，并在横幅中可视化携带的证据节点。
4. 建议本地斜杠命令（/rule、/replay）结果标识为“本地未保存”，或改为服务端持久化。
5. 建议统一“Trace / 会话 / 关联 ID”命名，并在消息级别展示 correlationId。

## Why-Engine 智能追因抽屉（无独立路由；嵌入 /alerts，组件 `WhyDrawer`）

### 1. 定位
针对单条预警，调用 Why-Engine 构建证据图并生成带引用的诊断叙事，供研判人员核对证据、钻取到行情、继续到 Copilot 多轮对话，并提交“接纳/否决/存疑”人工判断用于主动学习（`features/copilot/components/WhyDrawer.vue:1-336`）。访问控制同 /alerts；后端按 id 或 externalId 查记录，无记录 404，缺触发时间 400“预警缺少有效触发时间”（`CognitionController.java:141-161`）。

### 2. 数据来源
| 调用 | METHOD 路径 | 关键参数 | 触发时机 | 刷新策略 | 使用字段 |
|---|---|---|---|---|---|
| `getWhyAnalysis` | GET `/cognition/why/{alertId}` | `alertRecord.id ?? alertRecord.alertId`（空则前端拒绝）；后端数字按主键、否则按外部 ID | 抽屉打开且有记录；打开期间切换记录；“重新尝试” | 无 | 校验：`summary:string`、`drivers[]`(每项 claim:string)、`counterEvidence|counter_evidence[]`(claim:string)、`analogies[]`(similarity:number)；使用 `summary`、`nodes[]{nodeId,nodeType,payload,relevanceScore,provenance,createdAt}`、`model`、`executionPath|execution_path`、`degradedReason`、`latencyMs`、`tokensIn/Out`、`correlationId`、`collectionStatus|collection_status`（`contracts/cognition.js:192-224`） |
| `submitFeedback` | POST `/cognition/feedback` | `{alertId: String(alertId||id), symbol, alertTime, readTime, decisionTime(本地时间 'YYYY-MM-DDTHH:mm:ss'), decisionAction: ACCEPT|REJECT|UNSURE, userFeedback(≤200)}` | “提交反馈” | — | 不读（后端 `FeedbackRequest`：alertId≤128、symbol≤64、decisionAction≤32、userFeedback≤4000，`crypto-cognition/.../FeedbackRequest.java`） |
| `trackKpiEvent` | POST `/cognition/kpi/event` | 见下 | 打开 `alert_view`；关闭 `alert_view_duration`；钻取 `evidence_drilldown`；提交 `alert_action` | — | — |
副作用：后端成功生成 summary 后会写回预警的 `metadata.explanation`（详情弹窗“AI 归因分析”来源）（`CognitionController.java:181-187`）。
实时：抽屉内 `alertRecord.metadata.brief` 随 Alerts 页的 `alertBrief` 推送合并而更新（见 Alerts §2）。

### 3. 业务规则与派生逻辑
1. 请求竞态：`contextVersion`/`analysisRequest` 在打开状态或记录 id 变化时**同步**（flush:sync）自增并重置全部状态（数据、错误、高亮、tab、裁决、理由、提交态）；过期成功/失败响应一律丢弃；关闭时使在途请求失效；卸载后不写入（`WhyDrawer.vue:459-486,546-570`）。
2. 响应：`res.data` 存在用之，否则用 res 本身，空 → “因果分析服务未返回有效载荷。”；异常 → `err.message` 或“获取认知追因报告失败，请检查服务状态。”（`:553-566`）。
3. 打开抽屉时把 `#app` 设为 `inert`（关闭/卸载恢复原值），抽屉 append 到 body（`:380-392`）。
4. 证据收集状态：固定 8 路 `KLINE_SNAPSHOT, ORDERBOOK_SNAPSHOT, TRADE_BURST, ON_CHAIN_EVENT, FEATURE, CASE_HISTORY, MODEL_PREDICTION, PRICE_ANOMALY`；状态映射 `RETURNED 已返回数据（待核验）/ EMPTY 查询完成，无匹配数据 / UNAVAILABLE 来源不可用 / TIMEOUT 查询超时 / BUSY 查询资源繁忙 / 缺失 收集状态未知`；摘要：非 RETURNED/EMPTY 的路数 >0 → “证据收集：N 路不可用或状态未知”，否则“证据收集：查询已完成”；附注“仅表示本次查询状态，不代表证据质量或结论已获验证。”（`:399-427,64-72`）。
5. 叙事引用：`summary` 按 `/(\[[a-zA-Z0-9_-]+\])/` 切分，`[id]` 匹配到节点 → 可点击/悬停/聚焦的引用徽标（点击滚动到证据卡并高亮，悬停/聚焦同步高亮）；匹配不到 → 禁用徽标，aria“证据 <id> 当前不可用”（`:691-717,88-109`）。
6. 证据排序：叙事 tab 按 `relevanceScore` 降序（`:590-593`）；时间线 tab 按业务时间升序、未知时间置后，标题“证据业务时间”（明确不是因果时间轴）（`:596-601`）。
7. **业务时间契约** `parseEvidenceTime`（`contracts/cognition.js:103-129`）：按 nodeType 取字段——MARKET_EVENT `triggerTime`（事件时间）、CASE_HISTORY `trigger_time`（历史案例触发时间）、MODEL_PREDICTION `ts`（模型记录时间）、FEATURE `ts`（特征时间）、ORDERBOOK_SNAPSHOT `observedAt`（盘口观测时间）、KLINE_SNAPSHOT `openTime`（K 线开盘时间范围，多条）、TRADE_BURST `T`（成交时间范围，多条）、ON_CHAIN_EVENT `blockTime`（区块时间范围，多条）、PRICE_ANOMALY `timestamp`（异常事件时间范围，多条）；集合中任一缺时间 → 整体“业务时间未知”；**不得使用 createdAt/接收/查询时间冒充**。显示为“<标签>（本地）：<时间> [至 <时间>]”（`WhyDrawer.vue:603-608`）。
8. **钻取坐标** `parseEvidenceMarketLocation`（`contracts/cognition.js:81-95`）：时间取业务时间起点；symbol 取 payload 各记录 `symbol|s|stdSymbol`（须为字符串并归一），缺失时用告警 symbol，**但 CASE_HISTORY 不得借用告警 symbol**；多记录 symbol 必须一致；任何缺失 → warning“该证据缺少明确的交易对或业务时间，无法定位行情”。成功 emit `focus-market-event {timestamp, symbol, nodeId, nodeType, payload, alertId: alertId||id}` 并上报 `evidence_drilldown`（`WhyDrawer.vue:763-793`）。
9. 相似案例 `parseCaseSimilarity`：只取 payload `similarity`，须在 [0,1]，否则“相似度未知”；语义为 `1/(1+L2 距离)`，**不是胜率、不能用节点重要程度替代**（`contracts/cognition.js:35-38`）。
10. 案例收益 `parseCaseOutcome`：状态 `outcomeStatus|outcome_status|status` 大写；WAITING_DATA/PENDING→“待结算”、UNAVAILABLE/FAILED→“不可用”；有 `post_return_30m` 键时只用它（比例，显示 ×100 两位），否则仅 `MATURED` 时读 `postOutcomePct|post_outcome_pct`；值须有限且 ≥ -1，否则“结果缺失”（`:45-64`）。
11. 模型预测 `parseModelPredictionEvidence`：模型名 `model_name|modelName`（缺省“模型身份未提供”）；方向仅认 `signal` BUY 看涨/SELL 看跌/HOLD 观望，否则“方向未知”（**不读旧 direction/confidence**）；分数 `score` ∈[0,1] 显示 6 位小数否则“—”；`score_semantics==='uncalibrated_direction_score'`→“未校准方向分数，不是胜率”，否则“分数语义未声明，不解释为概率”；信号时间 `ts`；版本 `model_version` 缺省“未提供”（`:135-158`）。
12. 来源标记：provenance 大写后须为 OBSERVED/DERIVED/SYNTHETIC/UNKNOWN，否则 UNKNOWN；SYNTHETIC 卡片降权样式；盘口卡 SYNTHETIC/UNKNOWN 显示警示（`EvidenceCard.vue:252-257,39-45`）。
13. 时间线摘要文案按类型（`WhyDrawer.vue:830-889`）：MARKET_EVENT“市场事件：<message|检测到异动>”；KLINE“K线价格区间浮动：±x% (样本数: n)”；ORDERBOOK“盘口深度：挂单买卖失衡率 x%”；TRADE_BURST“秒级爆量成交：突发成交 n 笔，累计交易量 x”；ON_CHAIN“链上转移：巨鲸钱包地址划转 amount asset”；CASE_HISTORY“相似案例：<L2 距离映射分数 0.xxxx（不是胜率）|相似度未知>，事后 30min 浮动 <值|状态>”；MODEL_PREDICTION“模型信号：<名>；<方向>；记录分数 <分>；<语义>”；解析失败“载荷数据解析错误”。
14. 继续对话 `continueInChat`：`{alertId: alertId||id, symbol: symbol||'BTCUSDT', traceId: correlationId||'', evidenceNodeIds: 按相关度排序的全部 nodeId, contextLabel: '来自智能追因 · <symbol|未知交易对>[ · Trace <traceId>]', message: '请基于预警 <id> 的智能追因结果继续深度诊断。当前 Trace ID：<traceId|未提供>；证据节点：<a、b|无可用证据节点>。请先复核这些证据的时效性与一致性，再给出只读的风险判断和下一步验证建议。'}`；不传大体积 payload（`:798-812`）。
15. 反馈：一次打开只能提交一次；须选裁决；无 alertId → warning“告警 ID 缺失，无法提交反馈”；提交过程中若记录切换（contextVersion 变化）则不标记已提交、不提示成功；成功 → “反馈已提交，将进入下周再训练评估池”并显示“感谢反馈 — 已记录为 <裁决>”；失败 → `err.message` 或“反馈提交失败”（`:909-969`）。
16. KPI 审计 extra（`buildEvidenceAuditExtra`，`:663-688`）：`traceId(correlationId|null)`、`decisionTraceId='alert:<alertId||id 规范化>'`、`decisionTriggerTimestamp=Date.parse(triggerTime)`（无效回退打开时刻/now）、`model`、`evidenceCount`、四类来源计数、`nodeIds`、`briefEvidenceNodeIds`；事件：`alert_view`（extra.interaction DRAWER_OPEN, hasVerdict false；alertId 用 `id??alertId`）、`alert_view_duration`（关闭，latencyMs=停留时长，DRAWER_CLOSE；**被动关闭不是决策反馈**）、`evidence_drilldown`（nodeId/nodeType/provenance）、`alert_action`（verdict、hasRationale，alertId 用 `alertId||id`，latencyMs=打开至提交）。
17. 简报区：显示 `brief.summary`、命中率/30m 收益（同 Alerts 详情格式）、“只读建议”；仅列出带 `provenanceWarning` 的引用“来源标记已规范化：<原值|UNKNOWN> → <现值>”（`:41-61,646-661`）。
18. 审计页脚：推理模型、执行路径（`SIDECAR`→认知引擎/success，`DETERMINISTIC_FALLBACK`→确定性降级，其他→路径未知）、降级原因、时延、输入/输出 Token、Trace ID + 复制（`:269-332`）。

### 4. 界面清单
- 抽屉“智能因果诊断面板 (Why-Engine)”，640px，关闭即销毁。
- 区块：错误态（el-empty + “重新尝试”）；成功态：预警摘要卡（symbol、类型标签、触发时间、引号包裹的 message、自动简报）→ 证据收集状态折叠块 → Tabs【智能诊断书：AI 诊断报告（带引用徽标的叙事）+ 判定链条与支撑证据（EvidenceCard 列表，每张下方“向主屏K线及盘口下钻此帧数据”）｜证据时间线：按业务时间的时间线卡片（类型、nodeId、摘要、节点重要程度%），点击回到叙事 tab 并定位】→ 继续验证面板（“继续验证这条推理链”，说明携带 N 个证据节点，按钮“携带证据继续对话”）→ 反馈面板（接纳/否决/? 存疑 三选一高亮、理由文本域 ≤200 字带计数、提示“你的反馈每周会进入模型再训练评估”、提交按钮未选裁决时禁用）→ 审计页脚。
- 证据卡 `EvidenceCard`（`EvidenceCard.vue`）：头部类型标签（MARKET_EVENT 突发预警 / KLINE_SNAPSHOT K线快照 / ORDERBOOK_SNAPSHOT 盘口深度 / TRADE_BURST 成交脉冲 / ON_CHAIN_EVENT 巨鲸链上 / MACRO_CLOCK 宏观时钟 / FEATURE 量化特征 / CASE_HISTORY 相似案例 / MODEL_PREDICTION 模型预测）、nodeId、来源徽标、“节点重要程度 x%”（≥0.8 高、≥0.5 中、否则低）；主体按类型：
  - KLINE_SNAPSHOT：payload 为 K 线数组，周期、区间变幅、小型 K 线图；
  - ORDERBOOK_SNAPSHOT：`{bids,asks}`，来源警示、买/卖单量、不平衡度、深度图；
  - TRADE_BURST：payload 为 Binance 原始字段数组 `{p, q, m, T}`，买/卖笔数与量、明细表（价格 $2 位、数量 4 位、SELL/BUY、时间）；
  - ON_CHAIN_EVENT：数组 `{amount, asset, valueUsd, fromAddress, toAddress, confirmations, txHash}`，`valueUsd>100000`“大额”；
  - CASE_HISTORY：案例 ID（`caseId|nodeId`）、匹配维度（`featuresCount`）、案例触发价、30min 后资产变幅、相似度环形图（或“相似度未知”），说明“L2 距离映射分数”（悬停“1/(1+L2 距离)，不是胜率”）；
  - MODEL_PREDICTION：“模型信号记录”、模型名、方向指示、记录分数、模型版本、分数语义警示（role=status）、信号时间；
  - 其他：JSON。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 容器 v-loading 遮罩；内容不渲染 |
| 空（无数据且无错误） | 不渲染任何内容（空白抽屉） |
| 错误（可重试） | el-empty 显示错误消息 + “重新尝试” |
| 权限不足 | 无专门处理，作为错误显示 |
| 部分失败/降级 | 证据收集“N 路不可用或状态未知”；执行路径“确定性降级”+原因；引用节点缺失时徽标禁用 |
| 陈旧 | 无（brief 可被实时推送更新） |

### 6. 交互与跨页联动
- `focus-market-event` → Alerts 页转为 `router.push({name:'Market', query:{symbol, at, alertId?, evidenceNodeId?, evidenceNodeType?}})`（见 Alerts §6）。
- `continue-chat` → Alerts 页关闭抽屉并以 ALERT 上下文启动 Copilot。
- 动效：滚动定位遵从 `prefers-reduced-motion`（reduce 时不平滑、不加脉冲动画）（`WhyDrawer.vue:744-760`）。
- 复制 Trace ID（correlationId）到剪贴板。

### 7. 测试揭示的必须行为（`WhyDrawer.test.js`、`EvidenceCard.test.js`）

> 2026-10-21 为 B3 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **C-W7-01** 区分收集失败、空匹配与返回数据；缺失状态计入“不可用或状态未知”（示例给出 3 路 → “6 路…”）（`WhyDrawer.test.js`）。
- **C-W7-02** 历史案例钻取使用案例自身的 symbol 与 `trigger_time`（无时区按 UTC），而非当前告警（同上）。
- **C-W7-03** 案例缺 symbol 或时间时不钻取并给出 warning（同上）。 有意变更 → 09 M58：缺交易对或业务时间的证据不提供「在 K 线看」按钮，无从钻取，也就无需警告。
- **C-W7-04** 时间线按业务时间排序，未知置后并显示“业务时间未知”，文案不出现“因果时间轴”（同上）。
- **C-W7-05** 时间线案例摘要使用 payload similarity（0.2300 / 0.0000 / 相似度未知），不出现“余弦相似度”“相似度 70%”（同上）。
- **C-W7-06** 时间线模型摘要与证据卡同一契约，不出现“置信度 50%”（同上）。
- **C-W7-07** 切换记录时旧请求无论成功失败，都不影响新请求的加载、数据与错误（同上）。
- **C-W7-08** 关闭使在途请求失效；重开并切换只加载一次新记录（同上）。
- **C-W7-09** 卸载后不写入（同上）。
- **C-W7-10** 反馈提交期间切换记录：不标记已提交、不提示成功，但 `alert_action` 仍按原记录（alertId / symbol / decisionTraceId）上报（同上）。
- **C-W7-11** 简报：命中率 61.0%、30m 0.80%、只读建议（同上）。
- **C-W7-12** 证据卡按相关度排序并传递 provenance；规范化警示含原值（同上）。
- **C-W7-13** 提交反馈的载荷含 alertId / symbol / decisionAction / userFeedback（同上）。
- **C-W7-14** `alert_action` 的 extra 含 verdict、hasRationale、traceId、decisionTraceId、decisionTriggerTimestamp、各来源计数、nodeIds（相关度序）、briefEvidenceNodeIds（同上）。 有意变更 → 09 M58：所有事件以业务 ID 命名预警；来源计数为 observedCount / derivedCount / syntheticCount / unknownCount。
- **C-W7-15** 钻取事件与 `evidence_drilldown`（alertId 为数据库 id 7）的 extra 含节点与审计字段（同上）。 有意变更 → 09 M58：`evidence_drilldown` 的 alertId 为业务 ID（不再混用数据库主键）。
- **C-W7-16** 卡片包装不带 role（同上）。
- **C-W7-17** 继续对话的载荷字段，以及消息文本中的证据节点列表（同上）。
- **C-W7-18** 被动关闭只发 `alert_view_duration`（含停留时长、DRAWER_CLOSE、traceId），不发 `alert_action`（同上）。
- **C-W7-19** 打开时 `alert_view` 的 traceId 为 null（同上）。 有意变更 → 09 M58：`alert_view` 在报告读到后发送，带关联 ID（traceId）与证据计数，而不是加载前发送空审计字段。
- **C-W7-20** 证据卡：案例收益按比例渲染（0.02 → +2.00%、1.5 → +150.00%）（`EvidenceCard.test.js`）。
- **C-W7-21** 证据卡：案例收益为 null / '' / false / -1.1 / Infinity 时不编造，也不回退到旧字段（同上）。
- **C-W7-22** 证据卡：相似度只用 payload 值，越界或非数值显示“相似度未知”（同上）。
- **C-W7-23** 证据卡：模型预测按 Java 合同显示，不出现 RandomForest / 置信度 / 预期空间 / 看跌（同上）。
- **C-W7-24** 证据卡：旧的 direction / confidence 不升级为事实（同上）。
- **C-W7-25** 证据卡：SYNTHETIC 降权并传递徽标；合成盘口有警示（同上）。
- **C-W7-26** 证据卡：OBSERVED 显式展示；缺失来源为 UNKNOWN（同上）。

### 8. Vue 实现中的缺陷与坏味道
1. **`drivers`、`counterEvidence`、`analogies` 被强制校验但完全不展示**——Why 响应中最结构化的因果信息丢失（`contracts/cognition.js:192-212` vs `WhyDrawer.vue` 模板）。
2. 引用正则 `[a-zA-Z0-9_-]+` 不匹配含 `:`/`.` 的节点 ID（如简报节点 `brief:alert-1:0:query_alerts`），这类引用以纯文本出现、无法定位（`WhyDrawer.vue:697`）。
3. 伪造缺省值：模型缺省显示 `DeepSeek-R1`、时延/Token 缺省 0（`:273-321`）；证据卡匹配维度缺省“30维向量”、区块确认缺省“已确认”、`relevanceScore` 缺失时显示 `NaN%`（`EvidenceCard.vue:17-20,139,116`）。
4. 反馈时间以浏览器本地时间无时区字符串发送给后端 `LocalDateTime`（后端口径为 UTC，`DateTimeUtil.nowUtc`），跨时区会错位（`WhyDrawer.vue:933-947`；后端字段为无时区 `LocalDateTime`，`crypto-cognition/.../FeedbackRequest.java:29-35`，口径待确认）；`decisionTriggerTimestamp` 用 `Date.parse`（无时区按本地），与 `parseDateTime`（按 UTC）不一致。
5. KPI alertId 混用：`alert_view/alert_view_duration/evidence_drilldown` 用 `id??alertId`，`alert_action/decisionTraceId/feedback` 用 `alertId||id`。
6. `alert_view` 在数据加载前发送，其 evidenceCount 等审计字段恒为 0/空。
7. 证据卡与动态视图对同类数据各写一套解析：证据卡 K 线摘要不做 `qualifyKlines` 校验且缺值按 0、变幅缺省 0；TRADE_BURST 用 `p/q/m/T` 而动态视图用 `price/qty/maker/time`；节点类型中文名映射在 EvidenceCard 与 WhyDrawer 重复（`EvidenceCard.vue:278-306`、`WhyDrawer.vue:815-828`）。
8. 证据卡 Hash 是无 href 的 `el-link`（看似可点无效果）；“向主屏K线及盘口下钻”对所有节点都显示，即便必然失败。
9. 无数据且无错误时渲染空白；加载期间无骨架。
10. 文案过度承诺：“将进入下周再训练评估”“驱动 Active Learning”无前端可验证依据。
11. `continueInChat` symbol 缺省 `'BTCUSDT'`（非规范格式），与其他处 `BTC-USDT` 不一致（`:806`）。

### 9. 重设计机会（建议）
1. 建议展示 drivers（带置信度与证据引用）、反证与相似案例，形成“结论—支持—反对—类比”结构。
2. 建议引用徽标支持任意节点 ID 字符集，并在悬停时预览证据摘要。
3. 建议把“收集状态”与证据卡合并为按来源分组的证据面板，未返回来源显式占位。
4. 建议仅对可定位节点提供钻取按钮，并在按钮上预示目标（交易对 + 时间）。
5. 建议反馈支持修改与撤回，并显示已提交时间。

<!-- 域 2/3 完成 -->

## 覆盖自检

### 2026-12-01 · REV-56 后端联动修正

简报历史统计新增独立资格：AVAILABLE、EMPTY、UNAVAILABLE、NOT_APPLICABLE；未提供有效资格的载荷为 UNKNOWN。只有 AVAILABLE 且样本数、命中率、收益全部有效时显示数字，真实零保留；不再展示未获资格或相互矛盾的部分数字。详情与追因报告均披露简报生成时的统计状态，查询失败不当作无样本。原“30 分钟平均收益”明确为“30 分钟方向对齐收益”，并说明是跨模型/特征版本的同方向 1m 历史回标样本、未扣执行成本。C-A7-35、C-W7-11 的有效值与只读建议保留，增加资格边界与失败呈现测试。该变更按后端影响前端的持续授权实施，不更新视觉基线；验收状态见 12 收尾记录。

已完整阅读（相对 `crypto-frontend/`）：
- Alerts：`src/views/Alerts.vue`、`src/features/alerts/AlertsWorkspace.vue`、`src/features/alerts/AlertsWorkspace.test.js`、`src/features/alerts/components/AlertsManagementCard.vue`、`AlertsStatsBar.vue`、`AlertsDetailDialog.vue`、`AlertNotificationRoutingPanel.vue`、`AlertsSectionComponents.test.js`、`AlertNotificationRoutingPanel.test.js`、`src/composables/useAlertPresentation.js`、`src/api/alert.js`、`src/api/alert.test.js`、`src/api/alertResponse.test.js`、`src/contracts/alert.js`。
- Copilot / Why：`src/views/Copilot.vue`、`src/features/copilot/index.js`、`copilotContext.js`、`copilotContext.test.js`、`stores/copilotLaunch.js`、`CopilotWorkspace.vue`、`CopilotWorkspace.test.js`、`components/` 下 `ChatPanel.vue`、`ChatPanel.test.js`、`ChatComposer.vue/.test.js`、`ChatSessionList.vue/.test.js`、`ChatMessageList.vue/.test.js`、`ChatMessageBubble.vue/.test.js`、`ChatLoadingBubble.vue/.test.js`、`ChatStepTimeline.vue/.test.js`、`ChatWelcomePanel.vue/.test.js`、`CopilotLaunchButton.vue/.test.js`、`DynamicViewRenderer.vue/.test.js`、`dynamicViewRegistry.js/.test.js`、`dynamicViewKline.js/.test.js`、`dynamicViewOrderbook.js/.test.js`、`dynamicViewTradeBurst.js/.test.js`、`dynamicViewOnChainFlow.js/.test.js`、`dynamicViewCounterfactual.js/.test.js`、`EvidenceCard.vue/.test.js`、`WhyDrawer.vue/.test.js`；`src/api/cognition.js`、`cognition.test.js`、`cognitionBase.test.js`；`src/contracts/cognition.js`；`src/utils/cognitionMessageAdapter.js/.test.js`、`cognitionStreamProtocol.js/.test.js`、`markdown.js/.test.js`；`tests/e2e/alerts-copilot-theme.spec.js`、`tests/types/cognition-stream.contract.js`、`tests/types/cognition-why.contract.js`。
- 样式文件 `ChatPanel.scss`、`WhyDrawer.scss` 及各 .vue 的 `<style>`：仅浏览了响应式断点（≤1024px 会话栏移到上方且高 ≤180px；≤640px 隐藏 Trace“复制”提示与上下文横幅中的告警号），其余为纯视觉样式，按规范不复述。
- 为核实语义额外阅读的支撑代码：`src/router/index.js`、`src/router/index.test.js`（片段）、`src/utils/websocket.js`（订阅片段）、`src/utils/notificationResponse.js`、`src/utils/dataState.js`、`src/utils/datetime.js`（parseDateTime/formatDateTime 片段）、`src/features/layout/AppLayoutWorkspace.vue`（Copilot 挂载与停靠片段）、各业务页 `CopilotLaunchButton` 上下文片段（market/arbitrage/dq/analysis/dashboard）。
- 后端：`crypto-api-service/.../controller/AlertController.java`、`AlertNotificationController.java`、`service/impl/AlertServiceImpl.java`（markAsRead/batch/清理/租户过滤片段）、`resources/mapper/AlertRecordMapper.xml`（deleteExpiredAlerts）、`service/AlertNotificationRoutingService.java`（overview 片段）、`service/AlertBriefService.java`（alertId 片段）、`controller/CognitionController.java`（why/feedback/chat/stream/sessions）、`crypto-cognition/.../logging/FeedbackRequest.java`；`crypto-cognition-py/src/crypto_cognition_sidecar/api/routes/agent.py`（全部流与会话路由）、`agent/state_graph.py`（emit 片段）、`api/routes/brief.py`（模型片段）。
- 未读：`crypto-cognition-py/.../api/routes/cognition.py`、`health.py`、`models.py`（与本范围前端调用无关：前端只经 Java 门面访问 `/cognition/*`）；`src/components/LoadErrorPlaceholder.vue`、`RealtimeStatusCard.vue`、`ProvenanceBadge.vue`、`SymbolSelector.vue`、`PageShell`（共享组件，属其他范围）。

