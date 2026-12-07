# 业务契约清单 E：套利监控 / 质量隔离台 / 交易对管理 / 存储治理 / 数据血缘

> 范围：Vue 基线 `crypto-frontend/`；出处路径除特别说明外相对 `src/`。后端出处以 `[BE]` 前缀标注（`crypto-api-service/src/main/java/com/crypto/api/…`，`[FL]` 为 crypto-flink-jobs）。
> 本文件分 5 个域 + 跨域 E2E 一节 + 覆盖自检，按域增量写入。

## 套利监控（/arbitrage，ArbitrageWorkbench）

### 1. 定位
面向交易员/分析师，观察跨交易所价差机会：汇总指标、活跃路线/交易对、机会明细表（毛价差 − 往返成本 = 净价差的成本瀑布），并接收实时套利推送。访问控制：路由无 `roles`（`router/index.js:111-122`），任何已登录用户可进入；后端若返回 401/403，页面进入“权限不足”态（`features/arbitrage/ArbitrageWorkbenchWorkspace.vue:497-501`）。页面入口 `views/ArbitrageWorkbench.vue` 仅包一层 Workspace。导航分组“观察”。

### 2. 数据来源
| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getArbitrageOpportunities`（`api/arbitrage.js:10`） | GET `/arbitrage/opportunities`（baseURL 含 `/api`，后端 `[BE] controller/ArbitrageController.java:46-55`〔审校修正：映射在 :46〕） | `recentHours`(6/24/72/168，恒传)、`minSpreadPct`(>0 才传)、`symbol`、`exchange`(有值才传)、`limit`=120(固定)（`ArbitrageWorkbenchWorkspace.vue:442-458`） | 挂载；点“查询/重置/刷新”；点击路线 chip、交易对 chip、筛选标签关闭；60s 定时器 | `setInterval 60_000`，权限不足时跳过（`:663-665`）；卸载清定时器 | 见下 |

响应契约 `contracts/arbitrage.js:6-27`（`parseArbitrageResponse`）：
- 若响应是对象且含 `code` 且 `code !== 200` → 抛 `Error('套利请求未成功')`（带 `status=code`）；有 `data` 则取 `data`。
- 必须是对象且 `items`、`topSymbols`、`topRoutes` 三者均为数组，否则抛 `套利响应格式无效`（注意：因此 REST 层严格要求三数组都存在；组件内又兼容缺字段，见测试替身）。
- 使用字段：`summary.{alerts_last_24h, total_alerts, avg_spread_pct, max_spread_pct, active_symbols, latest_detected_at}`；`topSymbols[].{symbol, alert_count, max_spread_pct}`；`topRoutes[].{route, low_exchange, high_exchange, avg_spread_pct, max_spread_pct}`；`sourceBreakdown.{independentJobEnabled, independentJobCount, mainlineAlertEnabled, mainlineAlertCount}`（`rawEventCount/uniqueOpportunityCount` 仅存入未展示；后端另返回 `independentJobHasRecentData/mainlineAlertHasRecentData`，页面忽略）；`items[]` 行字段见 §4 表格。
- 后端核实 `[BE] ArbitrageController.java`：`recentHours` 夹到 [1,168]，`limit` 夹到 [10,500]，summary/top 聚合基于 `max(limit*5,1000)` 条候选而非仅展示的 120 条；两个来源（独立 Flink 作业 `independent_job`、主链预警 `mainline_alert`）归一后按 `symbol+route+detected_at` 合并（同来源须时间相等；跨来源容差 `merge-time-tolerance-seconds` 默认 60s），合并行 `source_type='merged'`、`source_label='A + B'`，按 detected_at 倒序（`:110-185`）。`spread_basis`：独立作业 `GROSS`，主链 `NET`。`sourceBreakdown.*Enabled` 来自后端配置开关（独立作业默认 `false`、主链默认 `true`）。

**实时（STOMP）**：组件只通过 `onWebSocketEvent('arbitrage' | 'connect' | 'disconnect', …)` 注册回调（`:658-662`）。
- 事件 payload 同时容错 camelCase 与 snake_case：`symbol`(必需)、`lowExchange/low_exchange`、`highExchange/high_exchange`、`lowPrice/low_price`、`highPrice/high_price`、`spreadPct/spread_pct`、`detectedAt/detected_at`、`durationMs/duration_ms`、`exchangeCount/exchange_count`、`sourceType/source_type`(缺省 `independent_job`)、`sourceLabel/source_label`(缺省“独立套利作业”)、`netSpreadPct/net_spread_pct`、`grossSpreadPct/gross_spread_pct`、`roundTripCost`(小数比例)/`round_trip_cost_pct`、`buyLegFee`/`buy_leg_fee_pct`、`sellLegFee`/`sell_leg_fee_pct`、`slippageBuffer`/`slippage_buffer_pct`、`confidence`（`:580-610`）。
- 合并：前置到 `items` 头部；去重键 `${symbol}:${detected_at}:${route}`（同键旧行被替换）；上限 120 条（`:604-608`）；同时更新 `liveEventAt = detected_at`。
- 过滤：事件必须有 `symbol`；与**已应用**（appliedQuery，不是草稿 queryForm）的 symbol、exchange（高/低任一端等于）、minSpreadPct 匹配；`spreadPct` 必须是有限数且 ≥ minSpreadPct，否则丢弃（`:612-629`）。权限不足态或组件已卸载（`disposed`）时忽略所有事件。
- 加载期间到达的事件进入 `pendingLiveEvents`（最多 120），REST 返回后按到达顺序重放 `mergeLiveItem`，沿用业务键去重（所以 REST 行被实时行覆盖，见测试 §7）；新查询发起时清空缓冲（`:467-468`）。
- 连接状态：`connect`/`disconnect` 事件更新 `wsConnected`；收到任意 arbitrage 事件也置 `wsConnected=true`。**注意：`wsConnected` 没有任何 UI 消费**（模板里没有实时断开提示，仅有“最近实时事件：时间/暂无”）。
- 后端推送目的地 `[BE] websocket/WebSocketPushService.java:170-208`：`ArbitrageAlertEvent` 带 `tenantId` 时发 `/topic/tenant/{tenantId}/arbitrage[/{symbol}]`，否则 `/topic/arbitrage[/{symbol}]`；前端 feature 订阅描述符（`utils/websocket.js:262-267`）按 `getTenantId()` 选择租户或公共主题。**但 Vue 套利页从未调用 `subscribeFeatureTopic('arbitrage')`，见 §8 缺陷 D1。**

### 3. 业务规则与派生逻辑
成本模型（`features/arbitrage/arbitrageCost.js`，所有单位均为“百分比数值”，如 0.25 表示 0.25%）：
1. `numOrNull = parseFiniteNumber`（`utils/formatters.js:11-20`）：仅接受 number 或匹配十进制/科学计数法的字符串；`''、' '、true/false、[]、{}、Infinity、'Infinity'、'abc'` 一律 → `null`；`0` 保留为 0。
2. `grossPctOf(row)`：`gross_spread_pct` 优先；否则若 `spread_basis==='GROSS'` 或 `source_type==='independent_job'`，毛价差 = `spread_pct`；否则 `null`（`:25-31`）。
3. `costPctOf(row)`：`round_trip_cost_pct` 有限则用之，否则兜底 `FALLBACK_COST_PCT = 0.25`（=双边 taker 0.1%×2 + 滑点 0.05%，与 Flink 默认值一致 `[FL] ArbitrageCostModel.java` 默认 0.001/腿 + 0.0005）。
4. `netPctOf(row)`：`net_spread_pct` 优先（可为 0）；否则有毛价差则 `毛 − costPctOf`；否则回落 `spread_pct`；都无则 `null`（`:42-48`）。**关键回归**：主链行 `spread_pct` 本身已是净价差，绝不能再减一次费用（测试 `arbitrageCost.test.js`）。`merged` 行若带 `spread_basis:'GROSS'` 仍按毛价差扣成本（0.6 → 0.35）。
5. `hasCostBreakdown(row)`：`gross_spread_pct` 与 `round_trip_cost_pct` 同时有限才为真；决定瀑布是“毛 − 成本 = 净”还是“净 + 估算标签”。
6. `costTooltip(row)`：`往返成本 = 买腿费 x.xxx% + 卖腿费 x.xxx% + 滑点 x.xxx%`（3 位小数，缺哪项省略哪项；全缺则只显示“往返成本”）。往返成本公式（后端权威）：`roundTripCost = takerFee(买入所) + takerFee(卖出所) + slippageBuffer`，费率默认 0.1%/腿、滑点缓冲 0.05%，每所可配，范围 [0,10%]（`[FL] function/ArbitrageCostModel.java`）。**资金费不在套利成本模型内**：前端、后端 Flink 成本模型均无资金费(funding)项，仅 Copilot 启动提示词提到“资金费率”（`:17-20`）；模型隐含“双边余额对冲”假设，不含提币费/转账延迟（`ArbitrageCostModel` 注释）。
7. `scaleToPct(snakeVal, decimalVal)`：snake 字段（已是 %）优先；否则小数比例 ×100（用于 WS 事件的 `roundTripCost/buyLegFee/sellLegFee/slippageBuffer` 与 `spreadPct`）。**实时事件 `spreadPct=0.005` → 0.5%；若同时给了 `spread_pct` 以 snake 为准**（测试）。注意歧义：REST 行 `spread_pct` 已是百分比，而 WS camelCase `spreadPct` 视为小数比例，由 `scaleToPct` 隐式区分（`:578`）。
- 机会判定阈值（后端 Flink，前端只消费结果）：触发条件 `netSpread > minNetSpread`（默认 0）；严重度 `netSpread > highSeverityNetSpread`(默认 0.5%) → HIGH 否则 MEDIUM；`confidence = min(0.95, 0.6 + netSpread*40)`（`[FL] ArbitrageAnalysisFunction.java:115,149-152`）。前端据此只展示，不自行判定“是否机会”。
- 净价差着色（`getNetProfitClass`，`:422-428`）：`net>0.3` → `profit-high`（强调/涨色粗体）；`0<net≤0.3` → `profit-low`（警示色半粗）；`net≤0`（含 0）→ `profit-negative`（弱化）；`null` → 无样式。顶部“平均净价差”卡同阈值：`>0.3` highlight、`>0` subtle、否则 warning、`null` 无（`:405-411`）。
- 平均净价差 `netProfitPct`：对当前 `items` 的 `netPctOf` 过滤 `null` 后求算术平均，全部缺失 → `null`（显示“—”）（`:399-403`）；展示副文案“有效机会均值；无成本分解时含估算”。注意是**前端对已加载 ≤120 行求均值**，而“平均价差/最大价差”卡取后端 summary（基于更大样本且毛/净混合）。
- 样本套利频率 `formatFrequency`：`summary.total_alerts` 必须是**非负整数**（`numOrNull` 后 `Number.isInteger && >=0`）否则“—”；`freq = total_alerts / appliedQuery.recentHours`（缺省 24）；`freq>=1` → `x.x 次/h`，否则 `(freq*24).toFixed(1) 次/天`（`:413-420`）。使用的是**所选窗口**样本量，而不是 `alerts_last_24h`（测试）；使用 `appliedQuery.recentHours` 而非草稿值。
- 格式化：百分比 `toFixed(2)%`，非有限 → “—”（0 → `0.00%`）；价格 `toLocaleString('en-US', min2 max6)`，前缀 `$`，`false/null` → “—”，0 → `0.00`；计数 `Number(v||0).toLocaleString('zh-CN')`；持续时间：`null/undefined/''` → “未知”，<1000 → `{ms}ms`，否则秒，≥10000ms 取整数、否则 1 位小数；参与交易所 `null` → “未知”，否则 `N 所`；时间 `formatDateTime(value,{fallback:'-'})`（`:535-570`）。置信度 `(confidence*100).toFixed(0)%`，缺失“—”。
- 排序：净价差列自定义排序，`null` 视为最小（升序排最前），两个 `null` 相等（`:430-436`）。其他列不可排序；默认顺序为后端 detected_at 倒序 + 实时头插。
- 筛选语义（草稿/已应用分离）：`queryForm`（草稿）→ 点“查询”才 `Object.assign(appliedQuery, queryForm)`；`refreshData`/定时器/实时过滤只用 `appliedQuery`。快捷操作（点 symbol chip、点路线 chip、关闭筛选标签）先 `Object.assign(queryForm, appliedQuery)`（丢弃无关草稿），再只改目标字段后查询（`:523-533`，测试保证其它草稿字段不被提交）。点路线 chip 只设置 `exchange = route.low_exchange`（不是整条路线、也不是 high_exchange，行为较弱，见 §8）。“重置”：symbol/exchange 清空、minSpreadPct=0、recentHours=24 后立即查询。
- 请求竞态：单调递增 `loadSequence`，过期响应（成功或失败）直接丢弃且不结束最新的 loading；`loadedQueryKey=JSON.stringify(params)` 变化时先 `clearSnapshot()`（清空 items/summary/topSymbols/topRoutes/sourceBreakdown/liveEventAt/snapshotUpdatedAt/缓冲），避免旧查询结果被误当新查询；相同查询刷新失败则保留旧快照并标 stale。卸载后 `disposed=true`、`loadSequence++`，所有回调与待决响应不再写状态。
- 状态机（`arbitrageDataState`，`:349-373`）：优先级 `permission-denied` > `loading` > (`loadError`? (有 snapshotUpdatedAt ? `stale` : `error`)) > (items 非空 ? `success` : `empty`)。`retryable = !denied && Boolean(loadError)`；`stale` 时 `isStale=true`，`errorCode='arbitrage_unavailable'`；denied 时 `data=null`、`errorCode='arbitrage_forbidden'`。空快照也可 stale（测试）。
- 权限错误判定 `isPermissionError`：`error.status` 或 `error.response.status` 为 401/403（`utils/dataState.js:17-24`）。权限不足：清空快照，停止自动轮询（tick 里检查）、忽略实时事件；只有一次**成功**读取才恢复，期间再失败（非权限）仍保持 denied 状态（测试）。
- 加载失败文案：`error.message || '套利工作台加载失败，请检查服务状态后重试'`，同时 `ElMessage.error('加载套利工作台失败')`（非权限错误才弹）。

### 4. 界面清单
- 页头（PageShell）：标题“套利监控”；actions：权限不足时显示“重新检查权限”按钮；`CopilotLaunchButton`，context `{kind:'ARBITRAGE', symbol: appliedQuery.symbol || 'BTC-USDT', sourceRoute:'/arbitrage', label:`来自套利监控 · ${symbol||'全市场'}`, initialMessage:'请结合跨所套利事件、K 线、资金费率和相关预警，评估当前机会与风险，仅提供只读建议。'}`（`:12-21`）。页面 `data-state` 与 `aria-busy` 反映状态机。
- 指标条（meta，权限不足时隐藏）共 7 张卡，顺序：24h 唯一机会（`alerts_last_24h ?? total_alerts`）；平均价差（summary.avg_spread_pct，highlight）；最大价差（summary.max_spread_pct，warning）；活跃交易对（active_symbols）；平均净价差（前端算，按阈值着色，附说明）；样本套利频率（附“{recentHours}h 窗口内”）；最近机会（`latest_detected_at` 时间）。
- 错误条：`loadError && !permissionDenied` 显示 alert（有旧快照 → warning “刷新失败，保留上次快照（时间）；实时事件不代表汇总已更新。{错误}”；否则 error）+“重新加载”按钮。
- 权限不足：`LoadErrorPlaceholder`（传入 dataState），隐藏其余全部区块。
- 上部两卡：“活跃套利路线”（提示：按出现频次与最大价差排序；chip 文案 `route / 均值 x% / 峰值 x%`，点击=应用路线；空态“最近窗口内暂无独立套利机会”）；“活跃交易对”（提示：点击可切换筛选；chip `symbol / N 次 / 峰值%`；空态“当前没有活跃交易对”）。后端各取 top 8。
- 机会工作台卡头：来源健康标签（“独立作业 N”“主链预警 N”，对应 `*Enabled` 为 success 色，否则 info）、“最近实时事件：时间/暂无”、“刷新”主按钮（loading）。
- 筛选表单：交易对（SymbolSelector，可清空，占位“全部”）；交易所（固定三项 Binance/OKX/Bybit，可清空）；最小价差(%)（0–10，步长 0.05，精度 2，默认 0）；时间窗口（6/24/72/168 小时，默认 24）；按钮“查询”“重置”。无前端必填校验。
- 当前筛选标签：symbol、exchange、`>= x.xx%`（minSpreadPct>0），均可关闭（关闭即以其余已应用条件重查）。
- **表：套利机会表**（loading 遮罩；空文案：有筛选 “当前筛选条件没有匹配的套利机会” / 否则 “最近窗口内暂无可展示的套利机会”）。列：
  1. 交易对 `symbol`（tag）
  2. 来源 `source_label`（缺省“未知来源”；`mainline_alert` 绿色标签，其余警示色标签；`merged` 也走警示色）
  3. 套利路线 `route`（形如 `低价所 -> 高价所`）
  4. 成本分解：有分解 → `毛 x% − 成本 x%(悬浮 costTooltip) = 净 x%`；无分解 → `净 x%` + “估算”徽标（悬浮：该来源无真实成本分解，成本为估算值）
  5. 净价差（右对齐，可排序，着色同上）
  6. 置信度（右对齐，百分比整数，缺失“—”）
  7. 持续时间 `duration_ms`
  8. 高价腿 `high_exchange` + `$high_price`
  9. 低价腿 `low_exchange` + `$low_price`
  10. 参与交易所 `exchange_count`
  11. 检测时间 `detected_at`
  无行操作、无分页（最多 120 条）。
- 无二次确认类操作；该页为只读。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 表格 loading 遮罩，刷新按钮 loading，`aria-busy`；首次无快照时指标条显示 0/“—” |
| 空 | 表格空文案（区分有无筛选）；路线/交易对卡各自空文案；状态 `empty` |
| 错误（无快照） | 红色 alert + “重新加载”（可重试）；ElMessage 错误提示 |
| 错误（有同查询旧快照） | 黄色 alert 说明“保留上次快照（时刻）”，数据仍展示，状态 `stale`，实时事件继续合并但**不**更新 `snapshotUpdatedAt` |
| 权限不足 | 隐藏指标条与所有卡片，显示 `LoadErrorPlaceholder`；头部“重新检查权限”；快照清空；定时器与实时事件被忽略 |
| 数据陈旧 | 仅上述 stale 形式；无基于时间的自动陈旧判定 |
| 实时断开 | 仅更新内部 `wsConnected`，**无任何 UI 提示**；“最近实时事件”显示“暂无”或上次事件时间；60s REST 轮询是唯一兜底 |
| 部分失败 | 无（单接口）；`sourceBreakdown` 缺失时回退全 0/全 disabled（注意 `clearSnapshot` 设为 `{}`，标签显示 0/info） |

### 6. 交互与跨页联动
- URL query：**无**（筛选状态不进 URL，刷新页面即丢失）。无键盘快捷键；无本地持久化。
- 跳转：仅 Copilot 启动（上文 context，`kind:'ARBITRAGE'`，symbol 缺省 `BTC-USDT`）。
- 组件内联动：点击“活跃交易对”chip → 设置 symbol 并立即查询；点击“路线”chip → 设置 exchange=低价所并查询；关闭筛选标签 → 清除对应条件并查询。

### 7. 测试揭示的必须行为

> 2026-10-23 为 B4 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **E-A7-01** 频率分子取所选窗口的 `total_alerts`（非 `alerts_last_24h`）（`views/ArbitrageWorkbench.test.js`）。
- **E-A7-02** 频率：`total_alerts` 为非整数、负数、null、false 时一律“—”（同上）。
- **E-A7-03** 频率：`total_alerts` 为 0 时显示 `0.0 次/天`（同上）。
- **E-A7-04** 频率使用已应用的窗口而非草稿窗口（同上）。 有意变更 → 09 M64：条件即改即生效并写入地址，没有草稿；频率用地址中的窗口。
- **E-A7-05** 实时事件：无有限 spread（undefined/null/''/' '/false/[]/Infinity/1e308）一律丢弃（同上）。
- **E-A7-06** 实时事件：真实 0 保留（价格 0、null 价保持 null）（同上）。
- **E-A7-07** 实时事件：`spreadPct` 小数→%（0.005→0.5）；同时给 snake 时 snake 优先（同上）。 有意变更 → 09 M64：推送只按后端真实发送的驼峰字段解析，`spreadPct` 一律是比例（×100）；后端从不发送 snake_case 字段，不再读取。
- **E-A7-08** 实时事件：默认 `source_type='independent_job'`，可被事件覆盖（含 `rest_shape` 等未知值）（同上）。 有意变更 → 09 M68：主链推送的 `spreadPct` 由后端写 0（它读取的字段流水线从不写入），读作价差未知并重读，不当作净价差 0。
- **E-A7-09** 平均净价差排除缺失值（`[0.4, 0, {}]` → 0.2）；全缺失 → null 且无着色（同上）。
- **E-A7-10** 排序中 null 最小（同上）。
- **E-A7-11** `formatPercent(null)='—'`、`formatPercent(0)='0.00%'`、`formatPrice(false)='—'`、`formatPrice(0)='0.00'`（同上）。
- **E-A7-12** 草稿修改不影响刷新请求参数/标签/实时过滤，直到“查询”（同上）。 有意变更 → 09 M64：没有草稿与「查询」按钮：条件即改即生效，读取、刷新与推送过滤都只看地址。
- **E-A7-13** 快捷操作只改目标字段（同上）。 有意变更 → 09 M64：点活跃路线同时设定买入所与卖出所（并清除单个交易所条件），点交易对只改交易对。
- **E-A7-14** `minSpreadPct<=0` 不传该参数（同上）。
- **E-A7-15** `limit` 固定 120（同上）。
- **E-A7-16** 任一筛选字段（symbol/exchange/recentHours/minSpreadPct）变化后，新请求发出即清空旧快照（items/summary/topRoutes/topSymbols），失败后状态为 `error` 且 `updatedAt=null`（同上）。
- **E-A7-17** 同查询失败为 `stale` 且保留 `data`/`updatedAt`，`retryable=true`（同上）。
- **E-A7-18** stale 期间实时事件不改 `updatedAt`（同上）。
- **E-A7-19** 再次成功且为空 → `empty`、`isStale=false`、`errorCode=null`（同上）。
- **E-A7-20** 权限不足（401/403，含 `response.status`）：清空全部数据/汇总/sourceBreakdown，隐藏指标条与表格卡，`retryable=false`（同上）。
- **E-A7-21** 权限不足期间忽略实时事件且 `liveEventAt` 保持 0（同上）。
- **E-A7-22** 权限不足期间非权限错误仍保持 denied；一次成功读取后恢复，实时事件重新生效（同上）。
- **E-A7-23** 权限不足时定时器 tick 不请求（同上）。
- **E-A7-24** 较新请求拒绝访问后，旧请求晚到的成功数据不得“复活”（同上）。
- **E-A7-25** 卸载后：保留的回调与 `loadData()` 不再发请求或写状态；待决快照到达不写入；监听器全部移除（同上）。
- **E-A7-26** 过期刷新（成功或失败）不得结束最新请求的 loading、不得写 loadError（同上）。
- **E-A7-27** 加载期间的实时事件被缓冲，REST 返回后重放并按 `symbol:detected_at:route` 去重，实时值（spread 2）覆盖 REST 值（0.5）（同上）。 有意变更 → 09 M68：不带价差的推送（主链）不覆盖读取行的价差，读取行保留并标为实时。
- **E-A7-28** 实时事件的交易所过滤同时支持 snake_case（同上）。 有意变更 → 09 M64：推送没有 snake_case 字段；交易所条件匹配任一腿，路线条件匹配两腿。
- **E-A7-29** 新查询发起时丢弃缓冲事件（同上）。
- **E-A7-30** 页面应渲染文案“24h 唯一机会/平均净价差/套利频率/平均价差/OKX -> Binance/最近实时事件”（同上）。 有意变更 → 09 M64：结论带一律净价差口径：窗口内机会、平均净价差、最大净价差、套利频率；后端毛净混合的「平均价差」只作说明；路线写作「OKX → Binance」。
- **E-A7-31** `disconnect` 事件使 `wsConnected=false`（同上）。
- **E-A7-32** 不应存在 `RealtimeStatusCard`（同上）。
- **E-A7-33** 成本函数：主链净价差不得二次扣减；独立作业 0.6 毛 → 0.35 净（`features/arbitrage/arbitrageCost.test.js`，全部断言见 §3）。
- **E-A7-34** 成本函数：`netPctOf({})=null`、`netPctOf({net_spread_pct:0})=0`（同上）。
- **E-A7-35** 成本函数：tooltip 文案（同上）。
- **E-A7-36** 成本函数：`scaleToPct(0.3,0.0025)=0.3`、`(null,0.0025)=0.25`（同上）。 有意变更 → 09 M64：推送只有比例字段：`0.0025` 读作 0.25%；snake 优先的规则随 snake 字段一起取消。

### 8. Vue 实现中的缺陷与坏味道
- **D1（高，已确认）推流从未到达**：`ArbitrageWorkbenchWorkspace.vue` 只调用 `onWebSocketEvent('arbitrage', …)`，**从未调用 `subscribeFeatureTopic('arbitrage')`**（全仓库 `grep subscribeFeatureTopic` 仅出现在 `utils/websocket.js:419` 定义与 `utils/websocket.test.js`）。`utils/websocket.js:257-279` 已把 arbitrage 改为“按 feature 懒订阅”，`subscribeToTopics()` 只订阅 alerts/alert-brief/notifications/system（`:351-413`；`subscribeFeatureTopic` 定义于 `:419-427`）〔审校修正：原行号 238-272 / 293-345 不对应上述代码〕，所以 `/topic/arbitrage`（及租户变体）从未建立 STOMP 订阅，`onArbitrage` 回调永不触发；页面的“实时合并”“最近实时事件”“缓冲重放”逻辑在真实环境中是死代码，只靠 60s REST 轮询更新。单元测试通过 mock `onWebSocketEvent` 直接触发回调，掩盖了此缺陷。新实现必须：进入页面时 acquire 对应 feature 主题（引用计数）、离开 release，并按租户选择 `/topic/tenant/{tenantId}/arbitrage`。
- D2：`wsConnected` 状态存在却无 UI（实时断开无提示）；`fallbackAvailable` 写入后无人读取（死状态）。
- D3：事件单位歧义靠字段命名隐式判断（camelCase=小数比例、snake=百分比），若后端推送 payload 单位变化会静默出错；WS payload 的实际字段形状未在前端契约中声明（无 contract/类型）。
- D4：后端 summary 的 `avg_spread_pct/max_spread_pct` 混合毛（独立作业）与净（主链）价差（`[BE] ArbitrageController.buildSummary` 直接对 `spread_pct` 聚合，而 `spread_basis` 不同），页面“平均价差/最大价差”口径不一致；`topSymbols/topRoutes` 的 `max_spread_pct` 同样。前端把它与自己算的“平均净价差”并列展示易混淆。
- D5：点击路线 chip 只设置 `exchange=low_exchange`，丢失路线语义（高/低价所与方向）；交易所下拉仅硬编码 Binance/OKX/Bybit。
- D6：筛选/窗口状态不进 URL；`limit` 硬编码 120；`ElMessage` 在 60s 轮询失败时每分钟重复弹出。
- D7：样式残留 `.arbitrage-view`、`.spread-value` 等未使用选择器；`sourceBreakdown` 缺失时有三处不同的默认值（初始、加载回退、`clearSnapshot` 置 `{}`）。
- D8：`loadData` 兼容 `response?.data ?? response`（为旧测试替身保留），而 API 层已解包，属历史包袱。

### 9. 重设计机会（建议）
- 把“毛价差 − 成本 = 净价差”做成可视化瀑布/迷你条，并在无真实分解时明确降级为“估算”，让交易员一眼分辨可信度。
- 提供实时连接状态与“数据新鲜度”徽标（距上次 REST/实时更新的时长），并在断线时显式说明正在 60s 轮询。
- 筛选与窗口写入 URL，可分享/回放；路线 chip 同时设置低价所+高价所作为“路线”筛选。
- 在顶部按“同口径”（净价差）重新给出平均/最大值，或让后端分别返回毛/净聚合。
- 机会行可展开显示来源明细（merged 行包含哪些来源及各自 spread_basis）与一键“带上下文问 Copilot”。


## 质量隔离台（/dq-quarantine，DqQuarantineWorkbench）

### 1. 定位
面向值班/运维：查看被数据质量（DQ）规则隔离的成交数据点、DQ 事件（incident）的自动升级与生命周期、自动处置（remediation）基线、采集器执行闭环（autonomy），并允许人工接管/释放处置计划与确认事件，附带跨源可疑事件（CrossSourceValidator）。路由 `meta` 无 `roles`（`router/index.js:147-158`），前端对所有登录用户展示操作区；但后端 `POST /api/monitor/**` 仅 `ADMIN/OPS`（`[BE] config/SecurityConfig.java:83,91`），GET 仅需登录。**前端没有按角色隐藏/禁用写操作按钮**（见 §8）。入口 `views/DqQuarantineWorkbench.vue` 仅包 Workspace（`features/dq/DqQuarantineWorkbenchWorkspace.vue`，1529 行 + 同目录 CSS）。

### 2. 数据来源
| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getDqQuarantine`（`api/analysis.js:315`，经 `parseDqResponse`） | GET `/analysis/dq/quarantine` | `limit`=120(固定)、`symbol`、`exchange`、`reasonCode`（有值才传，`DqQuarantineWorkbenchWorkspace.vue:1016-1028`） | 挂载；刷新/查询/重置/原因 chip/筛选标签；任一写操作成功后；60s 定时 | `setInterval 60_000`，权限不足暂停（`:1509-1511`） | `summary.*`、`topReasons[]`、`items[]`、`incident`、`remediation`、`manualOverride`、`acknowledgement`、`lifecycleHistory[]`、`remediationHistory[]`、`manualOverrideHistory[]`、`acknowledgementHistory[]`（`gapReport` 被契约校验但**页面未展示**） |
| `getDqAutonomyStatus`（`api/analysis.js:362`） | GET `/monitor/dq/autonomy` | 无 | 与上同时并行（`Promise.allSettled`） | 同上 | 浅合并进 `autonomy`：`ready/status/remediationActive/collectorReachable/collectorCommandObserved/collectorCompliant/collectorRole/expectedAction/expectedExchange/expectedSuppressedSymbols/observedActiveSymbols/reasons[]` |
| `getDqSuspectEvents`（`api/monitor.js:172`，经 `parseDqSuspectResponse`） | GET `/monitor/dq/suspect` | `recentHours`=24、`limit`=120、`minSigma`=3(`suspectFilter.minSigma`，无 UI 可改)、`symbol`(取自已应用筛选)、`source`(可疑源 chip) | 每次 `loadData` 内并行触发（`void loadSuspect()`，权限不足时不触发）；点击源 chip；“重新检查可疑数据权限”按钮 | 随主刷新（60s） | `summary.{total_events,max_deviation_sigma}`、`bySource[].{suspect_source,event_count,max_deviation_sigma}`、`items[].{symbol,source,source_median,consensus_median,deviation_sigma,event_time}` |
| `applyManualDqOverride`（`api/analysis.js:339`） | POST `/monitor/dq/remediation/manual` | `{operator, note, ticketId, exchange, suppressedSymbols[], forceLoadShedding, pauseExchange, holdMs}` | 点“人工接管” | 成功后立即 `loadData()` | 返回的 snapshot 浅合并进 `manualOverride` |
| `releaseManualDqOverride`（`:351`） | POST `/monitor/dq/remediation/manual/release` | `{operator, note(缺省 'manual-override-release'), ticketId}` | 点“释放接管” | 同上 | 同上 |
| `acknowledgeDqIncident`（`:327`） | POST `/monitor/dq/incident/ack` | `{operator, note, ticketId, holdMs}` | 点“确认事件” | 同上 | 返回浅合并进 `acknowledgement` |

契约与校验：
- `parseDqResponse`（`contracts/analysis.js:65-105`）：`code` 存在且 ≠200 → 抛 `DQ 请求未成功`（`status=code`，因此 401/403/204 全部抛错并带 status）；取 `data`；必须是**对象**（null/数组/字符串 → `DQ 响应格式无效`）；布尔字段（`active/forceLoadShedding/pauseExchange/ready/remediationActive/collectorReachable/collectorCommandObserved/collectorCompliant`）若存在必须是真布尔（字符串 'false'、数字 0 一律拒绝）；字符串数组字段（`suppressedSymbols/expectedSuppressedSymbols/observedActiveSymbols/reasons`）若存在必须是全字符串数组；列表字段（`items/topReasons/lifecycleHistory/remediationHistory/manualOverrideHistory/acknowledgementHistory`）若存在必须是“对象数组”；嵌套对象（`summary/incident/remediation/manualOverride/acknowledgement/observedDqRemediation/gapReport`）若存在必须是对象并递归校验布尔/字符串数组；**未知字段/空集合/false/0 原样保留**（`api/dqResponse.test.js`）。写接口返回同样经此校验，故 `{active:'false'}` 不会被当成功。
- `parseDqSuspectResponse`（`contracts/monitor.js:21-44`）：`summary` 为对象、`bySource` 与 `items` 为数组且元素为对象，否则 `DQ 可疑事件响应无效结构`（注意此契约不检查 `code`，直接取 `data` 若有）。
- `getDqSuspectEvents` 入参在 API 层再夹取：`minSigma`∈[0,100]（非数字→0）、`recentHours`∈[1,168]（非整数→24）、`limit`∈[10,500]（非整数→120）（`api/monitor.js:42-55`）。
- 组件另有 `readObjectPayload`（`:1090-1095`）：若响应是带 `data` 的信封则取其对象，否则取自身；用于兼容 `{data:{…}}` 与已解包对象。

后端核实：
- `[BE] controller/AnalysisAdvancedController.java:650-673`：`/analysis/dq/quarantine` 的 `limit` 夹到 [10,500]；**`summary` 和 `topReasons` 固定为“最近 24h、Top 5 原因”，不受 symbol/exchange/reasonCode 筛选影响**（只有 `items` 受筛选）；同时返回 `incident / remediation / gapReport / manualOverride / acknowledgement` 及各自 `*History`（remediation/manual/ack/lifecycle 各取最近 10）。
- 事件阈值（可配，默认值）：窗口 15 分钟，`dqIncidentWarningCount=5`、`dqIncidentAlertCount=20`、源覆盖率告警 0.80（`[BE] service/DqIncidentMonitorService.java:47-59`）。状态机：`recentQuarantinedEvents ≥ alertCount` 或 (`sourceDegraded` 且 ≥ warningCount) → `ALERT`(severity HIGH)；`≥ warningCount` 或 `sourceDegraded` → `WATCH`(MEDIUM)；否则 `PASS`(INFO)（`:339-347`）。`statusReason` 为首条原因字符串，形如 `quarantineBurst=12/20`、`quarantineWarning=7/5`、`sourceHealth=<s>,coverage=<c>,degradedSymbols=<n>`、`topReason=<code>:<n>`、`topExchange=<ex>:<n>`、`stable`。生命周期：`PASS/STARTING → CLOSED`，`WATCH/ALERT → OPEN`，另有 `MITIGATING/RECOVERING`（`:1065-1071`）。
- 人工接管：`action = pauseExchange ? PAUSE_EXCHANGE_AND_REDUCE_LOAD : (forceLoadShedding ? REDUCE_LOAD_AND_SUPPRESS_SYMBOLS : SUPPRESS_SYMBOLS)`；`pauseExchange` 隐含 `forceLoadShedding`；`scope = pauseExchange||无抑制交易对 ? EXCHANGE : SYMBOL`；operator 缺省 `manual-operator`，note 缺省 `manual-remediation-override`；`holdMs` ≤0 取默认 5 分钟，下限 60s，上限 `dqManualOverrideMaxHoldMs`=6h；确认 TTL 默认上限 4h（`dqIncidentAckTtlMs`）（`:176-206,866-875`）。**前端 `holdMinutes` 上限 360 分钟 = 6h，对“事件确认”而言超过后端 4h 上限，会被静默截断**（见 §8）。
- 自治闭环：`DqAutonomyMonitorService` 比对“API 期望的处置计划”与 collector 实际观测，`status` 为 `PASS`/`FAIL`（`ready ? PASS : FAIL`），原因字符串如 `activeMismatch expected=…,observed=…`、`actionMismatch`、`exchangeMismatch`、`loadSheddingNotActive`、`exchangeStillActive activeSymbols=…`、`suppressedSymbolStillActive=<symbol>`（`[BE] service/DqAutonomyMonitorService.java:60-117`）。
- DQ 原因码体系（跨模块稳定契约 `[common] com/crypto/common/dq/DqReasonCode.java`，Kafka 统一写大写枚举名，读取兼容小写/连字符）：时钟与时延 `CLOCK_SKEW`、`LATENCY_SPIKE`；序列 `SEQ_GAP`；评分 `LOW_DQ_SCORE`；载荷无效 `INVALID_SYMBOL / INVALID_SOURCE_IDENTITY / INVALID_PRICE / INVALID_QUANTITY / INVALID_EVENT_TIME / INVALID_TRADE_TIME / INVALID_LATENCY / INVALID_DQ_SCORE(dqScore 须在 [0,1]) / INVALID_DECIMAL_RANGE / INVALID_DECIMAL_SCALE`（大类 Category：CLOCK_SKEW / LATENCY_SPIKE / SEQ_GAP / LOW_DQ_SCORE / INVALID_PAYLOAD）。**前端不翻译原因码**，表格和 Top 原因 chip 直接显示 `reason_code` 原文；原因筛选下拉的选项来自 `topReasons`（仅 Top 5），故无法按其余原因码筛选（见 §8）。

**实时（STOMP）**：
- 注册 `onWebSocketEvent('dqQuarantine' | 'dqIncident' | 'connect' | 'disconnect', …)`（`:1503-1512`）。后端推送（`[BE] websocket/WebSocketPushService.java:210-260`）：隔离事件发往**公共** `/topic/dq-quarantine`（全租户一份，无租户变体）以及 `/topic/dq-quarantine/{symbol}`；事件态（incident）发往 `/topic/dq-quarantine/incident`。前端 feature 描述符（`utils/websocket.js:268-278`）名为 `dq-quarantine` → `/topic/dq-quarantine` 与 `dq-quarantine-incident` → `/topic/dq-quarantine/incident`。**Vue 页面从未调用 `subscribeFeatureTopic('dq-quarantine')` / `('dq-quarantine-incident')`，因此这两个主题从未被订阅，页面实时能力实际为零**（见 §8 D1）。
- 隔离事件 payload（`DqRejectedTradeEvent`，camelCase；同时容错 snake_case）：`stdSymbol/std_symbol`（必需，缺失则丢弃）、`sourceExchange|exchange`、`sourceSymbol/source_symbol`、`eventTime`、`quarantinedAt`、`tradeId`、`side`、`price`、`quantity|qty`、`quoteQty`、`latencyMs`、`dqScore`、`reasonCode`、`reasonDetail`、`stage`。归一化为表格行字段（`:1339-1356`）：数值用 `??`（保留 0），字符串用 `||`。**不展示的字段**：`source_symbol/event_time/trade_id/side/price/qty/quote_qty` 只被存入行对象，页面无“原始报文详情”视图。
- 合并规则：过滤与**已应用**的 symbol/exchange/reasonCode 逐项相等；通过则头插，去重键 `std_symbol:quarantined_at:reason_code:exchange`，上限 120，`liveEventAt=quarantined_at`；REST 加载期间事件同时进缓冲（≤120）并在返回后重放（`:1367-1383,1202`）。事件**不**更新 `summary`/`topReasons` 计数（统计只来自 REST，卡片会滞后）。
- 事件态 payload（`[BE] DqIncidentRealtimePayloads.java`）= `DqIncidentSnapshot.toMap()` + `type:'DQ_INCIDENT'` + `triggerType` + `remediation` + `manualOverride` + `acknowledgement`。前端处理：必须有 `status`；先用 `parseDqResponse(event)` 校验（类型错误的布尔/数组整体丢弃，不污染当前快照）；然后将顶层字段浅合并进 `incident`，三个子对象分别浅合并进 `remediation/manualOverride/acknowledgement`（`:1385-1430`）。加载期间到达的事件态累积为 `pendingIncident`（后者覆盖前者，三个子对象各自再合并），REST 返回后重放，保证“实时较新”优先于旧快照。
- 权限不足态/卸载后：所有 WS 回调被忽略（含不更新 `wsConnected`、`liveEventAt`）。

### 3. 业务规则与派生逻辑
- 页面状态机（`quarantineDataState`，`:746-770`）：`permission-denied` > `loading` > (`loadError` ? (有 `snapshotUpdatedAt` ? `stale` : `error`) : (items 非空 ? `success` : `empty`))；`errorCode` 为 `forbidden` / `dq_quarantine_unavailable`；`retryable = !denied && Boolean(loadError)`。注意 `empty` 仅按 `items` 是否为空判断，即便汇总/事件态有数据。
- 可疑事件独立状态机（`suspectDataState`，`:790-814`）：`permission-denied` > `loading` > (`suspectLoadFailed` ? (有 `suspectUpdatedAt` ? `stale` : `degraded`) : (items 非空 ? success : empty))；错误码 `forbidden` / `dq_suspect_unavailable`。可疑数据**失败不拖垮**主数据（降级为卡片内文案），权限不足仅影响该卡片（主页面 `quarantineDataState` 仍可为 success）。
- 双请求聚合：`Promise.allSettled([隔离, 自治])`；任一失败 → 抛出失败原因，**优先抛权限错误**（`failures.find(isPermissionError) || failures[0]`），因此即使隔离接口超时、自治接口 403，也判为权限不足（测试）。成功则 `permissionDenied=false`，各块用“浅合并默认值 + 响应”（初始默认值见下），列表字段缺失→`[]`。
- 默认/占位值：`incident` 初始 `{status:'STARTING', severity:'INFO', statusReason:'not-evaluated-yet', lifecycleStatus:'OPEN', lifecycleReason:'not-evaluated-yet', operatorActionRequired:false, recentQuarantinedEvents:0, sourceHealthStatus:'STARTING', topReasonCode:'', topExchange:''}`；`remediation` 初始 inactive/NONE；`autonomy` 初始全 false/`UNKNOWN`/`NONE`；`manualOverride` 初始 inactive/NONE；`acknowledgement` 初始 inactive、`incidentStatus:'PASS'`（`:869-923`）。**浅合并是累加的**：服务端对某字段不再返回时旧值残留（例如释放后 `action/operator/note` 仍留在状态里，直到服务端明确覆盖），见 §8。
- 显示字典 `DQ_STATUS_ZH`（`:820-850`，UI 层翻译，后端枚举保持英文）：STARTING 启动中、HEALTHY 健康、DEGRADED 退化、CRITICAL 严重、WATCH 观察、PASS 通过、FAIL 失败、OPEN 待处理、MITIGATING 处置中、RECOVERING 恢复中、CLOSED 已关闭、ACKNOWLEDGED 已确认、RESOLVED 已解除、ESCALATED 已升级、NONE 无、AUTO 自动、UNKNOWN 未知、PENDING 等待中、COMPLIANT 已合规、NON_COMPLIANT 未合规、THROTTLE 限流、QUARANTINE 隔离、WARN 告警、SUPPRESS 抑制、SUPPRESS_SYMBOLS 抑制交易对、REDUCE_LOAD_AND_SUPPRESS_SYMBOLS 降载并抑制、PAUSE_EXCHANGE_AND_REDUCE_LOAD 暂停并降载、ACTIVE 生效中；未命中原样回退，空 → “—”。**注意 `ALERT` 不在字典内**，故“自动升级态”在 ALERT 时显示英文 `ALERT`（测试期望文案 `ALERT`）。审计来源 `AUDIT_TRIGGER_ZH`：SCHEDULED_REFRESH 定时刷新、MANUAL_OVERRIDE_APPLIED 人工接管、MANUAL_OVERRIDE_RELEASED 释放接管、INCIDENT_ACKNOWLEDGED 事件确认（`:852-858`）。
- 原因文本格式化 `formatReasonText`（`:1466-1499`）：空 → fallback（默认“-”）；`stable`→“稳定”；`not-evaluated-yet`→“等待评估”；`ack-pending`→“等待人工确认”；含 `sourceHealth=` 的 `k=v,k=v` 串 → `源健康 {sourceHealth}，覆盖率 {coverage*100 .1f}%（缺失“覆盖率未知”），退化 {degradedSymbols}/{activeSymbols}`（缺失字段回落 incident 里的 `sourceGlobalCoverage/degradedSymbols/activeSymbols/sourceHealthStatus`）；以 `phase=` 开头 → `{phase} / {status}`（含 ack-pending 追加“，等待人工确认”）；其它原样。例如 `quarantineWarning=7/5`、`topReason=…` 原样显示（不翻译）。
- 卡片色调（`:959-1014`）：自动升级态 `ALERT`=danger、`WATCH`=warning、`PASS/STARTING`=subtle；生命周期 `OPEN && operatorActionRequired`=danger、`OPEN/MITIGATING/RECOVERING`=warning、`CLOSED`=subtle；自动处置基线 `active && forceLoadShedding`=danger、`active && !forceLoadShedding`=warning、否则 subtle；采集执行闭环 `status==='FAIL'`=danger、`remediationActive && status!=='PASS'`=warning、`PASS`=subtle；人工接管 `active && pauseExchange`=danger、`active`=warning、否则 subtle；事件确认 `active`=warning（“已确认”）否则 subtle（“待确认”）。采集闭环副文案：`collectorCompliant` ? “采集器已执行” : 首条自治原因（经 formatReasonText）||（collectorReachable ? “等待命令观测” : “collector 不可达”）。生命周期副文案：`operatorActionRequired` ? “待确认/处置” : 生命周期原因文本（默认“稳定”）。
- 格式化：计数 `toFiniteNumber→toLocaleString('zh-CN')`（非数字→0）；DQ 分 `toFixed(3)`，空值/null/'' → “-”；延迟 `<1000 → {ms}ms`，否则 `{s.toFixed(1)}s`（非数字→0ms）；σ `toFixed(2)σ`（非数字→0.00σ）；σ 着色 `≥5` sigma-high（危险色）、`≥3` sigma-mid（警示色）；时间 `formatDateTime(v,{fallback:'-'})`。
- 人工接管/确认表单语义：抑制交易对输入以 `[\s,，]+` 分割、trim、去空；`holdMs = (holdMinutes||60)*60*1000`；释放时 `note` 缺省 `'manual-override-release'`；操作人默认 `ops-oncall`；强制降载默认 true；整所暂停默认 false；**表单无任何必填校验**（交易所、操作人、抑制列表均可空，pauseExchange 可在未选交易所时提交）。
- 写操作并发/生命周期保护：`actionLoading` 单锁（任一写操作进行中其它写操作直接返回）；`accessEpoch` 在每次进入权限不足态时自增，写操作发起时记录 epoch，返回时 epoch 变化（期间发生过权限拒绝）→ 丢弃结果、不弹提示、不刷新；卸载后（`disposed`）同样丢弃且不再弹窗；成功后先把返回快照浅合并进对应状态、`ElMessage.success`（“已应用人工接管” / “已释放人工接管” / “已确认当前 incident”），再 `await loadData()` 全量刷新；失败 `ElMessage.error`（“应用人工接管失败” / “释放人工接管失败” / “确认 incident 失败”），不区分权限不足（写操作 403 不会进入权限不足页面）。**没有任何二次确认弹窗**（见 §8）。
- 释放按钮 `disabled = !manualOverride.active`；“人工接管”“确认事件”不受状态约束（即使已接管/已确认也可再次提交，后端会覆盖）。
- 请求竞态：`quarantineRequestSequence`/`suspectRequestSequence` 序号；旧响应（成功/失败）丢弃，不结束最新 loading，不清最新缓冲；`loadedQueryKey`/`loadedSuspectKey`（参数 JSON）变化 → 先清空旧快照（主：`snapshotUpdatedAt/summary/topReasons/items/liveEventAt`；可疑：`updatedAt/summary/bySource/items`），**即使新请求随后失败也不再展示旧查询数据**。主查询失败/权限不足不会清掉 `incident` 等控制面状态（权限不足例外：`clearRestrictedData`）。
- 权限不足处理 `clearRestrictedData`（`:1097-1139`）：清缓冲、`snapshotUpdatedAt=suspectUpdatedAt=null`、`permissionDenied=true`、`accessEpoch++`、使待决可疑请求作废（`suspectRequestSequence++`），清空全部列表与摘要对象（对象类置为 `{}`，因此 `incident` 之后为 `{}`，卡片退回默认文案），**重置两个表单（含用户已输入的备注）为默认值**，`liveEventAt=0`。主/自治任一接口 401/403 触发；恢复仅靠一次成功的 `loadData`（定时器在 denied 时暂停；头部“重新检查权限”按钮可手动触发）；恢复后若可疑数据未被单独拒绝则补拉一次可疑数据。
- 可疑数据：`applySuspectSource` 再次点击同源取消过滤；可疑卡仅随 `appliedQuery.symbol` 过滤，不随 exchange/reasonCode。

### 4. 界面清单
- 页头 actions：权限不足时“重新检查权限”按钮；否则 `CopilotLaunchButton`（`kind:'DATA_QUALITY'`，symbol 缺省 `BTC-USDT`，`sourceRoute:'/dq-quarantine'`，label `来自质量隔离台 · {symbol||exchange||'全局'}`，initialMessage “请结合项目运行态、DQ 可疑事件、相关预警与数据新鲜度，复核当前质量风险并给出只读处置建议。”）。无页面标题插槽（标题由路由 meta 提供）。
- 指标条（权限不足隐藏），两组：
  - “链路与处置闭环”：实时链路卡 `RealtimeStatusCard`（active=`wsConnected`、connected=`fallbackAvailable`；文案 推送在线/定时刷新/链路离线/正在重连）；自动升级态（`dqZh(incident.status||'STARTING')` + 原因文本）；事件生命周期；自动处置基线（active ? 中文 action : “无”；副文案 `交易所/ N 对` 或原因）；采集执行闭环；人工接管态（active ? action : “自动”；副文案 `交易所(缺省全局) / 操作人(缺省人工)` 或 “未接管”）；事件确认态（“已确认”/“待确认”，副文案 `operator/ticketId(缺省 ops/no-ticket)` 或 “待人工确认”）。
  - “24 小时质量态势”：24h 跨源可疑（权限不足显示“—”；stale 显示“旧快照 · 时间”；否则 有数据 `峰值 xσ`/无 “暂无交叉证伪告警”；`total_events>0` warning）；24h 隔离事件(`quarantined_last_24h`)；累计隔离(`total_quarantined`)；影响交易对(`affected_symbols`)；影响来源(`affected_sources`)；平均被拒 DQ(`avg_rejected_dq_score`，3 位小数)；最近隔离(`latest_quarantined_at`)。
- 错误条：`loadError` 时 alert（有快照→warning “刷新失败，保留上次快照（时间）；实时事件不代表汇总已更新。…”，否则 error）+“重新加载”。权限不足：`LoadErrorPlaceholder`。
- 卡片：**Top 隔离原因**（chip：`reason_code / N 次(rejected_count) / N 对(affected_symbols)`，点击=按该原因筛选）；**跨源可疑事件**（副标题 `CrossSourceValidator 交叉证伪（≥{minSigma}σ 偏离）；点击源芯片可过滤`；权限不足态：占位 + “重新检查可疑数据权限”；失败且无快照：“跨源可疑数据暂不可用（不影响隔离主数据）”；stale：警示条“可疑数据刷新失败，保留上次快照（时间）”；源 chip `suspect_source / N 次 / max xσ`，选中态高亮；空：“最近 24 小时无 ≥3σ 的跨源偏离事件（数据稀疏是常态）”）。
- **表：跨源可疑事件**（size small）：交易对 `symbol`、可疑源 `source`、源中位价 `source_median`（原样输出）、共识中位价 `consensus_median`（原样）、σ 倍数（`deviation_sigma`，着色）、时间 `event_time`（`formatDateTime` 默认口径，非 fallback '-'）。无排序/分页/行操作。
- **人工接管与回切**卡：摘要（当前接管 = 激活时的 `manualOverride.action` 原文否则“未接管”；接管说明 = note||'-'，未激活“未启用人工接管”）；表单：操作人（占位“操作人，例如 ops-li”，默认 ops-oncall）、工单号（可选）、交易所（Binance/OKX/Bybit，值为大写 `BINANCE/OKX/BYBIT`，可清空）、保持分钟数（1–360，默认 60）、抑制交易对（逗号分隔）、接管原因/回切说明（textarea 3 行）、开关“强制降载”（默认开）与“整所暂停”（默认关）；按钮“人工接管”（warning 色，直接提交）、“释放接管”（danger plain，未接管时禁用，直接提交）。
- **事件确认与追责**卡：摘要（当前确认=operator||'ops' 或“未确认”；确认说明=note||'-' 或“等待人工确认”）；表单：确认人（默认 ops-oncall）、工单号、保持分钟数（1–360，默认 60）、确认说明（textarea 4 行）；按钮“确认事件”（primary，直接提交）。
- **自治闭环校验**卡：预期动作(`expectedAction||'NONE'`)、目标交易所(`expectedExchange||'GLOBAL'`)、采集角色(`collectorRole||'UNKNOWN'`)、命令观测(`OBSERVED/MISSING`)；预期抑制交易对 tag 列表（空显示“无”）；自治原因 tag（danger，经 formatReasonText）。
- **最近生命周期变更**卡（前 4 条；键 `updatedAt-lifecycleStatus`）：标题 lifecycleStatus、时间、`status`、`previousLifecycleStatus → lifecycleStatus`、原因文本。空：“最近暂无生命周期变更”。
- **最近处置审计**卡（前 4 条）：`changeType`(缺省 UPDATED)、时间、`action`、`exchange(缺省GLOBAL) / scope(缺省NONE)`、来源（`triggerType` 经字典）、前态（有 `previousAction/previousExchange/previousScope` 时 `prevAction / prevExchange → action / exchange`）、`manualOverrideExpired` 时“恢复原因：人工接管已过期”+ `manualOverrideOperator(缺省manual) / manualOverrideTicketId(缺省no-ticket)`、末行 `pauseExchange ? '整所暂停' : '抑制 N 对'`。空：“最近暂无处置变更”。
- **人工接管审计**卡（前 4 条）：`changeType`(缺省 MANUAL)、时间、`action`、`exchange/operator(缺省 GLOBAL/manual)`、`ticketId(缺省 no-ticket)`、`MANUAL_EXPIRED` → “自然过期”。空：“最近暂无人工接管变更”。后端 `changeType` 取值含 `MANUAL_APPLIED / MANUAL_RELEASED / MANUAL_EXPIRED`。
- **事件确认审计**卡（前 4 条）：`changeType`(缺省 ACKNOWLEDGED)、时间、operator(缺省 ops)、ticketId、note||incidentReason（经 formatReasonText）。空：“最近暂无事件确认记录”。
- **表：DQ 隔离明细**（卡头“DQ 隔离工作台”，右侧“最近实时事件：时间/暂无”+“刷新”）：筛选表单：交易对（SymbolSelector）、交易所（Binance/OKX/Bybit，注意此处值为首字母大写 `Binance` 而人工接管表单为大写 `BINANCE`）、原因码（下拉选项仅 `topReasons` 的 reason_code）、“查询”“重置”；当前筛选标签（三种，可关闭）。列：交易对 `std_symbol`(tag)、交易所 `exchange`、原因码 `reason_code`、DQ 分(右对齐 3 位小数)、延迟(右对齐)、阶段 `stage`、原因详情 `reason_detail`(超长 tooltip)、隔离时间 `quarantined_at`。空文案：有筛选“当前筛选条件没有匹配的隔离事件”/ 否则“最近窗口内暂无隔离事件”。无排序/分页/行点击/详情抽屉。
- 所有写操作无确认弹窗；成功/失败只有 ElMessage 轻提示。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 页面 `data-state=loading`、`aria-busy=true`；表格 loading；刷新按钮 loading；写操作期间三个按钮 loading（共用 `actionLoading`） |
| 空 | 表格空文案；各历史卡空文案；`data-state=empty`；Top 原因空：“最近窗口内暂无隔离原因统计” |
| 错误（无快照） | 红色 alert + “重新加载”；ElMessage.error “加载 DQ 隔离工作台失败”；控制面卡片显示默认值（STARTING 等） |
| 错误（有快照） | 黄色 alert 保留旧数据，状态 stale，实时事件仍合并但不更新时间戳 |
| 权限不足 | 隐藏指标条与全部卡片；占位组件；“重新检查权限”；快照与表单被清空；写操作入口不可达；定时刷新暂停；实时事件忽略 |
| 可疑数据权限不足 | 仅可疑卡片显示权限占位+“重新检查可疑数据权限”，24h 跨源可疑卡显示“—”/“无权读取跨源可疑数据”；主页面不受影响；自动刷新跳过可疑请求，主页面一旦从主权限恢复且可疑未被拒则补拉 |
| 可疑数据失败 | 无快照→“暂不可用（不影响隔离主数据）”（state=degraded）；有快照→警示条 + 旧数据（stale） |
| 数据陈旧 | 见上两种 stale |
| 实时断开 | `RealtimeStatusCard`：`wsConnected` 为真显示“推送在线”，否则 `fallbackAvailable`(REST 上次成功) 显示“定时刷新”，否则“链路离线”；“正在重连”文案已配置但从未传入 `reconnecting` |
| 部分失败 | 隔离/自治任一失败即整体失败（不展示另一个的结果，`allSettled` 后抛出）；可疑事件独立降级 |

### 6. 交互与跨页联动
- URL query：无；无键盘快捷键；无本地持久化（表单默认 `ops-oncall` 硬编码，不读取当前登录用户）。
- 联动：点击 Top 原因 chip → 设置 reasonCode 并查询（保留其它已应用条件、丢弃草稿）；筛选标签关闭；点击可疑源 chip 切换源过滤；Copilot 启动（`kind:'DATA_QUALITY'`）。
- 草稿/已应用分离同套利页：`queryForm`→点“查询”→`appliedQuery`；刷新/定时器/实时过滤/可疑 symbol 过滤均用已应用值（测试）。

### 7. 测试揭示的必须行为
> 2026-10-27 为 B5 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。文末「跨域 E2E 行为」中属于本页的条目并入本节，并注明出处。

- **E-Q7-01** 页面边界暴露主状态 `data-state` 与 `aria-busy`（空载荷 → `empty`、非 busy）（`views/DqQuarantineWorkbench.test.js`）。 有意变更 → 09 M73：没有 data-state 属性：读取中以可见文字与 aria-busy 呈现，空、失败、拒绝各有可见文字。
- **E-Q7-02** 可疑请求序号保护：旧响应晚到不能覆盖最新（同上）。
- **E-Q7-03** 可疑请求序号保护：旧响应晚到不能结束最新的 loading（同上）。
- **E-Q7-04** 渲染要点：卡片/区块文案“24h 隔离事件、自动升级态、自动处置基线、人工接管态、事件确认态、人工接管与回切、事件确认与追责、最近处置审计、人工接管审计、事件确认审计、自治闭环校验、采集执行闭环、采集器已执行、Top 隔离原因、DQ 隔离工作台”（同上）。 有意变更 → 09 M73：页面重组为「处置结论 + 六格状态带 + 隔离明细 / 跨源可疑 / 处置时间线三个标签页 + 侧栏（人工操作、24 小时态势、Top 隔离原因、自治闭环校验）」；基线的各卡片名称改为这些区块，四类审计卡合成一条时间线（每条审计的文案保留，见 E-Q7-05）。
- **E-Q7-05** 审计卡显示“来源：定时刷新”“前态：A / EX → B / EX”“恢复原因：人工接管已过期”“ops-amy / INC-42”“自然过期”（同上）。
- **E-Q7-06** 实时链路卡带 `realtime-link-card` 且在未订阅验证状态下不带 `live`（同上）。 有意变更 → 09 M73：实时链路不再用卡片与 live 类名表达：数据时效一行分三层写明「已连接 / 已订阅 DQ 推送 / 最近 DQ 推送时间」，未订阅时写「DQ 主题未订阅」。
- **E-Q7-07** 实时：`dqQuarantine` 事件使“最近实时事件”出现（同上）。
- **E-Q7-08** 实时：`dqIncident` 事件使 `ALERT` 与新的 action 文案出现（同上）。
- **E-Q7-09** 并发：较新的主刷新不被旧响应覆盖，loading 结束（同上）。
- **E-Q7-10** 跨源可疑卡：展示 `4.20σ`、源 chip（同上）。
- **E-Q7-11** 跨源可疑卡：点击源 chip 以 `source` 过滤重新拉取（同上）。
- **E-Q7-12** 可疑失败不影响主数据，卡内显示“跨源可疑数据暂不可用（不影响隔离主数据）”（同上）。
- **E-Q7-13** 主源失败保留可重试错误（`loadError='quarantine unavailable'`）（同上）。
- **E-Q7-14** stale 语义：主/可疑快照保留（含空快照）→ `stale/isStale/updatedAt/retryable`（同上）。
- **E-Q7-15** stale 期间实时事件不改 updatedAt（同上）。
- **E-Q7-16** stale 在一次成功后清除（同上）。
- **E-Q7-17** 403 → `permission-denied`、`updatedAt=null`（同上）。
- **E-Q7-18** 可疑改变过滤条件后更新时间清空并为 `degraded`（同上）。
- **E-Q7-19** 可疑权限拒绝与主页面隔离：清空可疑数据但主页面保持 success（同上）。
- **E-Q7-20** 可疑权限拒绝期间主刷新不再请求可疑，直到可疑被手动成功一次后恢复（同上）。
- **E-Q7-21** 可疑：较新拒绝之后旧成功不得复活（同上）。
- **E-Q7-22** 主拒绝后待决可疑响应不得写入（同上）。
- **E-Q7-23** 主/自治任一 401/403（含 `response.status`）→ 清空 items/incident(`{}`)/suspect/表单备注（同上）。
- **E-Q7-24** 主/自治权限拒绝 → 隐藏指标条并显示占位（同上）。
- **E-Q7-25** 权限拒绝期间忽略实时（同上）。
- **E-Q7-26** 权限拒绝期间写操作不发请求（同上）。
- **E-Q7-27** 权限拒绝之后的非权限错误仍保持 denied（同上）。
- **E-Q7-28** 权限拒绝后一次成功恢复为 empty（同上）。
- **E-Q7-29** 权限错误优先于其它错误（隔离离线 + 自治 403 → denied）（同上）。
- **E-Q7-30** denied 时 2 分钟内不自动请求，手动成功后恢复轮询（同上）。
- **E-Q7-31** 三个写操作成功 → 合并返回值到 `manualOverride/acknowledgement`（同上）。
- **E-Q7-32** 写操作成功 → `ElMessage.success` 一次（同上）。
- **E-Q7-33** 写操作成功 → 再刷新一次（`getDqQuarantine` 共 2 次），`actionLoading` 复位（同上）。
- **E-Q7-34** 写操作发起后若发生过权限拒绝（即使后来恢复）→ 该成功被忽略（状态保持 `{}`、不提示、不刷新）（同上）。
- **E-Q7-35** 卸载后晚到的写操作 resolve/reject 不改状态、不提示（同上）。
- **E-Q7-36** 写操作进行中重复触发被拒绝（只调用一次）（同上）。
- **E-Q7-37** 卸载后触发的写操作被拒绝（同上）。
- **E-Q7-38** 草稿不进入刷新请求与实时过滤（同上）。 有意变更 → 09 M73：没有草稿与「查询」按钮：条件即改即生效并写入地址，读取、刷新与推送过滤都只看地址（同 M64）。
- **E-Q7-39** 新查询提交后旧数据立即清空（同上）。
- **E-Q7-40** 快捷操作只改目标字段（请求参数精确为 `{limit:120, symbol, reasonCode}` 等）（同上）。
- **E-Q7-41** 实时字段 camelCase 的 0 值优先于 snake_case 回退（`eventTime:0` 胜过 `event_time:9`，`dqScore:0` 等）（同上）。
- **E-Q7-42** 事件态非法子状态（`remediation.active:'false'`、`manualOverride:[]`、`acknowledgement.active:1`）整体丢弃，不污染快照（同上）。
- **E-Q7-43** 加载期间到达的行与部分事件态更新按到达顺序重放覆盖 REST 旧值（RECOVERING 覆盖 STARTING；remediation 子字段合并为 `{active:true, reason:'latest'}`）（同上）。
- **E-Q7-44** 实时缓冲上限 120 且与 REST 行去重（结果 120 行，首条 129，末条 10）（同上）。
- **E-Q7-45** 新查询丢弃旧查询缓冲，旧请求完成不得清空新缓冲（同上）。
- **E-Q7-46** 403 清空缓冲而 503 保留已合并行（同上）。
- **E-Q7-47** 卸载后待决快照与事件不再应用，回调不再写状态也不再发请求（同上）。
- **E-Q7-48** API 边界：五个 DQ API 对 401/403/204 的 `code` 抛 `status`（`api/dqResponse.test.js`；契约见 §2）。
- **E-Q7-49** API 边界：对 `data:null/[]/'invalid'` 抛“DQ 响应格式无效”，成功返回原对象（同上）。
- **E-Q7-50** API 边界：写接口把 `{active:'false'}` 视为无效（同上）。
- **E-Q7-51** `subscribeFeatureTopic('dq-quarantine')` 后才订阅并分发（utils/websocket.test.js:113-204）。（自 A 清单 A-R7-08 移入）
- **E-Q7-52** E2E：会话角色为 ROLE_USER 时 DQ “人工接管”按钮仍可见，说明写操作未做角色门控（缺陷，见 §8 D3）（`tests/e2e/execution-workbenches-theme.spec.js`）。（自本清单「跨域 E2E 行为」并入） 有意变更 → 09 M73：人工接管、释放与事件确认只对 ADMIN / OPS 显示；其他角色看到「人工接管与事件确认需要运维或管理员权限。」（与后端 POST /api/monitor/** 的权限一致，修复基线缺陷 D3）。
- **E-Q7-53** E2E：DQ 的 `/api/analysis/dq/quarantine` 或 `/api/monitor/dq/autonomy` 业务或 HTTP 403：`.stats-bar`、`.el-table`、`.filter-form` 消失，恢复后重现（同上）。（自本清单「跨域 E2E 行为」并入）
- **E-Q7-54** E2E：空快照后刷新失败 → stale，提示“实时事件不代表汇总已更新”“可疑数据刷新失败，保留上次快照”（同上）。（自本清单「跨域 E2E 行为」并入）
- **E-Q7-55** E2E：可疑数据 403 仅局部隔离（“无权读取跨源可疑数据”），主页面保持 empty 且“人工接管”可见（同上）。（自本清单「跨域 E2E 行为」并入）

### 8. Vue 实现中的缺陷与坏味道
- **D1（高，已确认）推流从未到达**：`DqQuarantineWorkbenchWorkspace.vue` 仅调用 `onWebSocketEvent('dqQuarantine' / 'dqIncident')`，**从未调用 `subscribeFeatureTopic('dq-quarantine')` 与 `subscribeFeatureTopic('dq-quarantine-incident')`**；`utils/websocket.js` 已把 DQ 主题改为按需订阅（`FEATURE_TOPIC_DESCRIPTORS`），默认连接只订阅 alerts/alert-brief/notifications/system，故 DQ 页的实时合并、事件态热更新、“最近实时事件”全为死代码，只靠 60s REST 轮询。更糟的是实时链路卡因 `wsConnected`（来自全局 socket 连接）显示“推送在线”，**给用户虚假的实时保证**。同时后端 DQ 只推**公共主题** `/topic/dq-quarantine`、`/topic/dq-quarantine/incident`（`WebSocketPushService.java:220,257`，另有按交易对 `/topic/dq-quarantine/{symbol}` 但前端无描述符），**没有租户/用户级变体**，意味着所有登录用户订阅同一份全局 DQ 事件；新实现订阅时应使用这两个公共主题（不要套用租户主题规则），并把“已订阅/收到过事件”纳入链路状态，而不是只看 socket 是否连通。
- **D2（高）危险操作无二次确认**：“人工接管”（可 `整所暂停`/`强制降载`，会令 collector 停止采集某交易所）、“释放接管”、“确认事件”点击即提交，无确认弹窗、无影响范围预览；`pauseExchange=true` 且交易所留空、操作人/工单号/原因均可空也能提交（后端会回落 `manual-operator` 与 `manual-remediation-override`，审计质量差）。新实现必须：提交前展示影响摘要（交易所/抑制列表/时长/将中断的链路）并要求确认；pauseExchange 须强制选择交易所；操作人应取自登录用户而非可编辑默认 `ops-oncall`；建议要求原因与工单。
- **D3（高）写权限未对齐**：后端 `POST /api/monitor/**` 仅 ADMIN/OPS，前端对 VIEWER 也展示全部写表单；提交后只得到泛化的 ElMessage 失败，不是权限提示。应按角色隐藏/禁用并说明。
- D4：与后端上限不一致：事件确认“保持分钟数”可输到 360（6h），后端确认 TTL 上限 4h，被静默截断；人工接管最大 6h 一致。
- D5：浅合并累加导致残留（释放后 `action/operator/note` 等旧字段不被清除，依赖服务端回传完整对象）；事件态与 REST 使用相同合并，且 `incident.value = {…incident, …event}` 会把 `type/triggerType` 等无关字段并入状态。
- D6：`summary/topReasons` 为固定 24h/Top5 且不随筛选变化，但页面把它们与带筛选的明细表并列，易误导；原因码筛选下拉仅来自 Top 5，其余原因码（如 `SEQ_GAP`、`INVALID_*`）无法筛选；原因码与阶段不翻译、无说明；交易所筛选值（Binance）与人工接管值（BINANCE）大小写不一致。
- D7：一个 1529 行 SFC 同时承担：双数据源聚合、可疑事件子域、三个写操作、WS 合并、权限清理、中英文字典与文本格式化；`quarantineDataState.empty` 只看 items；`gapReport` 获取后未展示；原始报文（price/qty/trade_id/side/source_symbol/event_time）被归一化存入行却无查看入口（无“原始报文详情”）。
- D8：`formatSigma/formatCount` 把缺失值当 0 显示（`0.00σ`），无法区分“0”与“未知”；`formatLatency` 同；可疑事件表的价格不格式化；时间格式口径在可疑表与其它表不一致（`formatDateTime` 无 fallback）。
- D9：`RealtimeStatusCard` 的 `reconnecting` 从未传入；`liveEventAt` 在 DQ 页只更新显示，不触发统计更新。
- D10：定时刷新每分钟都会同时拉可疑数据与自治状态；主查询失败每分钟弹一次 ElMessage.error。
- D11：权限不足清空时连同用户尚未提交的表单备注一并重置（`clearRestrictedData`），虽是安全设计但无提示。

### 9. 重设计机会（建议）
- 以“当前是否需要我动手”为主线重组页面：顶部一条处置状态带（事件等级 + 生命周期 + 是否待确认 + 采集器是否已执行），下沉各类审计历史为统一时间线，并支持跨 remediation/manual/ack/lifecycle 合并浏览。
- 人工接管做成带“影响预览”的向导/抽屉：选择交易所 → 选择动作（抑制交易对/降载/整所暂停）→ 展示将影响的交易对与预计恢复时间 → 强制填写原因与工单 → 二次确认；释放同样确认。
- 隔离明细增加行详情抽屉，展示完整原始报文（price/qty/side/trade_id/event_time 等）与原因码解释，并提供原因码/阶段多选筛选和按 reason 分组视图。
- 实时链路状态区分“socket 连通 / 已订阅 DQ 主题 / 最近一次收到事件”，断线与降级轮询明示。
- 可疑事件做成独立标签页（σ 阈值可调，价格格式化，偏离方向），并把 24h 汇总与筛选口径对齐。


## 交易对管理（/symbol-management，SymbolManagement）

### 1. 定位
面向平台管理员：维护“系统支持/采集的交易对”配置（启用状态、是否采集、价格区间与精度），从交易所映射中心（`instrument_dim`）候选池挑选并批量导入、启停候选、同步交易所目录。访问控制：路由 `roles: ['ROLE_ADMIN']`（`router/index.js:183-195`）；后端 `/api/symbol-config/**` 与 `/api/admin/symbols/**` 均 `hasRole("ADMIN")`（`[BE] config/SecurityConfig.java:85,88`）。导航分组“数据与运行”。入口 `views/SymbolManagement.vue` 仅包 `features/symbol-management/SymbolManagementWorkspace.vue`。

### 2. 数据来源
| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `querySymbolConfigs`（`api/symbolConfig.js:60`，经 `parseSymbolConfigPage`） | GET `/symbol-config/page` | `current`、`size`(10/20/50/100，默认 20)、`symbol`(空→undefined，后端模糊匹配)、`isActive`(true/false/null) | 挂载；查询/重置/翻页/改页大小/刷新；任何写操作成功后；批量导入、候选启停、目录同步后 | 无轮询 | `records[]`、`total`；行字段 `id/symbol/displayName/baseCurrency/quoteCurrency/isActive/collectEnabled/minPrice/maxPrice/pricePrecision/createdAt` |
| `getSymbolCandidates`（`:149`，默认参数 `onlyMissing=true,minExchangeCount=1,enabledOnly=true`） | GET `/symbol-config/candidates` | 新增弹窗用：`onlyMissing:true, enabledOnly:true, minExchangeCount:1`；候选池弹窗用：`onlyMissing`(开关)、`enabledOnly:false`、`keyword`、`quoteCurrency`、`minExchangeCount`(1–5) | 挂载（新增弹窗候选下拉）；打开新增弹窗；打开/刷新候选池；导入/启停/同步后 | 无 | 行：`symbol/displayName/baseCurrency/quoteCurrency/enabled/activeExchanges/allExchanges/exchanges/exchangeCount`（后端 `[BE] service/SymbolConfigService.java:262-300`） |
| `getSupportedQuoteCurrencies(false)`（`:170`） | GET `/symbol-config/quote-currencies` | `enabledOnly=false` | 挂载；打开候选池；目录同步后 | 无 | `[{quoteCurrency, symbolCount, exchangeCount}]`，下拉标签 `USDT (123)` |
| `addSymbolConfig`（`:92`） | POST `/symbol-config` | 整个 `formData`（含 `id:null`） | 新增弹窗“确定” | 成功后关弹窗并重载列表 | 后端要求 symbol/baseCurrency/quoteCurrency 非空，重复 → 409 “添加失败，交易对可能已存在” |
| `updateSymbolConfig`（`:103`） | PUT `/symbol-config/{id}` | 整个 `formData` | 编辑弹窗“确定” | 同上 | 404 → 未找到 |
| `deleteSymbolConfig`（`:114`） | DELETE `/symbol-config/{id}` | id | 行“删除”确认后 | 重载列表 | — |
| `batchDeleteSymbols`（`:136`） | DELETE `/symbol-config/batch`（body 为 id 数组） | `ids` | 批量删除确认后 | 重载列表并从选择集中移除 | — |
| `toggleSymbolStatus`（`:125`） | PATCH `/symbol-config/{id}/toggle?isActive=` | `isActive` | 行内开关 change | 不重载（乐观，失败回滚） | 成功文案“已启用/已禁用”（来自前端） |
| `batchImportSymbolCandidates`（`:195`） | POST `/symbol-config/batch-import` | `symbols[]` + `isActive:true`、`collectEnabled:true`（页面不传 `quoteCurrency`） | 候选池“导入选中” | 成功后并行重载列表/候选池/新增候选 | `importedCount/skippedCount/invalidCount`（后端另返回 `importedSymbols/skippedSymbols/invalidSymbols{symbol→原因}`，页面未展示） |
| `updateCandidateSymbolStatus`（`:216`） | PATCH `/symbol-config/candidates/{symbol}/status?enabled=` | symbol(URL 编码)、enabled | 候选池行内开关 | 成功后并行重载候选池/新增候选/列表 | 后端返回 `{symbol, enabled, affectedRows}`，页面未使用 |
| `syncAdminSymbols`（`:254`） | POST `/admin/symbols/sync` | 固定 `{exchanges:['okx','binance','bybit'], quoteCurrencies:['USDT','USDC'], limit:2000}` | 头部“同步目录” | 成功后并行重载候选池/新增候选/列表/计价货币 | `inserted/updated/skipped`（后端另有 `invalid/exchanges/detail/timestamp`） |
- **已定义但页面未调用**：`getActiveSymbols`、`getSymbolConfigById`、`getCollectableSymbols`、`validateSymbolCandidate`（POST `/symbol-config/validate`）、`getAdminSymbolCatalog`、`validateAdminSymbol`（POST `/admin/symbols/validate`）。所谓“同步校验”实际发生在后端 `batch-import` 内部（逐个调用 `validateCandidateSymbol`）；前端没有导入前预校验。

响应契约（`contracts/symbolConfig.js`）：`unwrap`——数组原样；对象若有 `code` 且 ≠200 → 抛错（带 status）；有 `data` 取 `data`。`parseSymbolConfigPage`：`records` 必须是“对象数组”；`total` 必须是 number 或字符串，非空、安全整数且 ≥0（会被转成 number）；保留其它字段（`current/size/pages`）。`parseSymbolArray/Object` 供其它接口。`api/symbolConfig.js` 的内部 `request` 在 `code !== 200` 时抛 `交易对管理请求未成功`（带 `status`），写接口保留成功信封。**契约类型注释与后端不一致**：`SymbolBatchImportResult` 注释为 `inserted/updated/skipped`，实际后端与页面用 `importedCount/skippedCount/invalidCount`。

后端核实：
- 后端校验 `validateCandidateSymbol`：规范化后必须在 `instrument_dim` 存在（否则“映射中心不存在该交易对，无法保证真实数据来源”）；输入计价货币与映射不一致 → 无效；格式示例 `BTC-USDT、BTCUSDC、ETHBTC`；无任何激活交易所时拒绝（`[BE] SymbolConfigService.java:348-410`）。批量导入新建配置默认 `isActive=true, collectEnabled=true, pricePrecision=4, displayName=symbol`；已存在者进 `skipped`；无效者进 `invalid{symbol:message}`。
- 候选语义：`enabledOnly=true` 仅统计 `instrument_dim.status=1` 的交易所，`exchangeCount=activeExchanges.size()`；`enabledOnly=false` 时 `exchangeCount=allExchanges.size()`（候选池弹窗用 false，所以“活跃来源”列实际显示全部来源数，列名有误导，见 §8）。排序：优先级固定的主流币在前，其余按字典序（`PRIORITY_SYMBOLS`）。候选 `enabled = activeExchanges 非空`；`updateCandidateStatus` 修改的是映射中心该 symbol 在所有交易所的启用状态（`affectedRows`）。
- 列表分页：`current`/`size` 默认 1/20（后端未设最大页大小夹取，前端限制 10/20/50/100）。

### 3. 业务规则与派生逻辑
- 页面状态（`symbolConfigDataState`，`:419-438`）：`permission-denied` > `loading` > `loadError` ? `error` : (列表非空 ? `success` : `empty`)；**没有 stale 状态**——失败时不清空既有 `symbolList`，错误条与旧数据并存，状态为 `error`（`retryable=true`，错误码 `symbol_config_unavailable`）；权限不足错误码 `symbol_config_forbidden`。
- 权限不足 `revokeReadAccess`（`:555-576`）：由主列表、新增候选、计价货币、候选池任一接口的 401/403 触发；使全部请求序号作废，清空 `symbolList/selectedIds/total/候选/候选池/选择/计价货币`，关闭两个弹窗，重置表单；之后写操作入口（`openAddDialog/openEditDialog/handle*`）全部短路；仅一次成功的主列表读取恢复（`permissionDenied=false`）；权限复查遇到网络错误仍保持 denied（测试）。
- 请求竞态：四个独立序号（`symbolQuerySequence/candidateSequence/quoteCurrencySequence/candidatePoolSequence`），过期响应（成功/失败）直接丢弃；卸载后全部作废（`disposed` 与序号），已卸载时 `loading` 保持 true 无副作用（测试）。
- 所有写操作在每个 await 之后检查 `disposed || permissionDenied`，若已卸载或被撤销权限则不继续发起请求/提示（例如确认框悬停期间权限被撤销，确认后不得发出删除请求）。
- 删除：行删除与批量删除均先 `ElMessageBox.confirm`（“确定要删除这个交易对吗？” / “确定要删除选中的 N 个交易对吗？”，标题“警告”，类型 warning）；取消/关闭（`'cancel'|'close'`）静默；批量删除提交的是**确认框弹出那一刻**的选择快照 `ids`（期间选择变化不影响，且成功后仅从选择集中移除这些 id）。成功提示“删除成功/批量删除成功”，失败“删除失败/批量删除失败”。无选择时批量按钮禁用（函数内亦有“请选择要删除的交易对”提示）。选择只针对当前页（Table selection）。
- 状态切换：行内开关 `v-model` 直接改行数据 `isActive`，change 时调用 PATCH；成功提示“已启用/已禁用”不重载；失败回滚 `row.isActive = !row.isActive` 并提示“操作失败”；`toggleLoading[row.id]` 防止重复（仅用于 UI loading，函数本身没有 in-flight 拒绝）。**禁用交易对不要求二次确认**。
- 新增：弹窗先加载候选（`onlyMissing:true, enabledOnly:true, minExchangeCount:1`）；选择候选后自动填充 `symbol/baseCurrency/quoteCurrency`（候选缺省则保留已填值），`displayName` 仅在为空时填 `selected.displayName||symbol`；候选加载失败显示警示条“候选交易对暂不可用，可关闭后重试。”（降级为手工录入，`candidateDataState`=degraded）。表单默认：`isActive=true, collectEnabled=true, minPrice=null, maxPrice=null, pricePrecision=2`。
- 编辑：符号不可改；打开时从行数据复制字段；提交时 `PUT /{id}` 整体覆盖。
- 表单校验：`symbol/baseCurrency/quoteCurrency` 必填（blur 触发；文案“请输入交易对符号/基础货币/计价货币”）；`minPrice/maxPrice` 自定义校验：二者均非空且 `min > max` → “最小价格不能大于最大价格”（change 触发）；数字框 `minPrice/maxPrice` 精度 2、步长 0.01、min 0；`pricePrecision` 0–8 整数。**前端不做符号格式与大小写规范化**（依赖后端）。提交：`formRef.validate` 回调内再次检查 `disposed/permissionDenied/valid/submitLoading`，成功提示“添加成功/更新成功”并关闭弹窗、重载；失败“添加失败/更新失败”（不显示后端 409 具体原因）。
- 候选池：打开弹窗时清空选择并并行拉计价货币与候选池；每次刷新候选池会**先清空 rows 与选择**；选择变化仅保留“当前可见行”的 symbol 且去重，并在候选池 loading / 导入进行中时忽略选择变化；导入时提交选择快照（`[...selected]`），重复触发被拒（`batchImportLoading`）；无选择提示“请先选择需要导入的候选交易对”；导入成功提示 `导入完成：新增 {importedCount}，跳过 {skippedCount}，失败 {invalidCount}`，随后清空选择并全量重载；失败提示取 `error.response.data.message` 或“批量导入失败”。导入固定 `isActive:true, collectEnabled:true`，且不传 `quoteCurrency`。
- 候选启停：按 symbol 串行化（`candidateStatusLoading[symbol]` 为真时忽略再次触发）；成功后把 `row.enabled` 更新并提示“已启用/已禁用 {symbol}”，再并行重载三处；失败不改 `row.enabled`（保持原值）并提示后端 message 或“更新候选状态失败”。开关的显示值取 `!!row.enabled`。
- 目录同步：单飞（`syncLoading`），固定请求体见上；成功提示 `目录同步完成：新增 x，更新 y，跳过 z`，失败提示 `error.message` 或“同步交易所目录失败”；成功后并行重载四处数据。
- 格式化：时间 `formatDateTime(v,{showDate:true, showSeconds:true})`；价格 `minPrice/maxPrice ?? '-'`（原样，不做小数位处理）；交易所列表 `formatExchangeList`：非数组→`[]`；`formatExchanges` 以 `/` 连接；交易所 tag 大写显示，数据取 `activeExchanges ?? exchanges`。
- 数据库字段口径：`isActive`/`collectEnabled` 可为 null（后端 `SymbolConfigView` 可空）；表格“数据采集”用真值判断（null→“否”）。

### 4. 界面清单
- 页头 actions：权限不足 → “重新检查权限”；否则“候选池管理”（上传图标）、“同步目录”（刷新图标，loading）、“新增交易对”（primary）。
- 错误条：`state==='error'` 时 alert（`loadError`）+“重新加载”。权限不足：`LoadErrorPlaceholder`。
- **卡片：交易对列表**（卡头：标题 + “批量删除 (N)”danger 按钮(未选禁用) + “刷新”）。筛选表单：交易对（输入框，可清空，占位“搜索交易对”）、状态（启用/禁用/全部，可清空）、“查询”（回到第 1 页）、“重置”。
- **表：交易对配置**（空文案“当前没有交易对配置，可新增或同步交易所目录”；支持多选；无列排序）：选择框；ID；交易对（等宽徽标）；显示名称；基础货币；计价货币；状态（行内开关，aria-label `{symbol} 启用状态`）；数据采集（是/否 tag）；最小价格；最大价格；价格精度；创建时间（含日期与秒）；操作列（编辑、删除，固定右侧）。
- 分页：页大小下拉（10/20/50/100，变更即回第 1 页重查）+ 分页组件（total/prev/pager/next/jumper，页码变更重查）。
- **弹窗：新增/编辑交易对**（宽 600）：新增时顶部“候选交易对”可搜索下拉（`{symbol} ({交易所/…})`，占位“从交易所映射中心选择”）；字段：交易对符号（编辑时禁用，占位“例如: BTC-USDT”）、基础货币（占位 BTC）、计价货币（USDT）、显示名称（Bitcoin）、启用状态开关、数据采集开关、最小/最大价格、价格精度；页脚“取消”“确定”（loading）。
- **弹窗：候选交易对池管理**（宽 920）：筛选：关键词（symbol/base/quote）、计价货币（下拉，`USDT (数量)`，可清空）、最小来源（1–5）、开关“仅未入池/全部候选”、“刷新候选池”；表（max-height 420，条纹，多选）：交易对、计价货币、活跃来源(`exchangeCount`)、交易所（大写 tag 列表）、候选状态（开关）；失败时表下方红色警示“候选池加载失败，请刷新重试”，空文案区分“候选池暂不可用，请刷新重试/没有符合条件的候选交易对”；页脚“关闭”“导入选中 (N)”（候选加载中或无选择禁用）。
- 确认框：仅有“删除”两处二次确认；导入、同步、启停、禁用均无确认。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 表格 loading；`data-state=loading`、`aria-busy`；刷新按钮 loading |
| 空 | 表格空文案；`data-state=empty` |
| 错误 | 红色 alert + “重新加载”；`ElMessage.error('加载失败')`；旧数据保留；分页响应格式不合法同样走此态（`loadError` 含“分页响应格式无效”） |
| 权限不足 | 页头仅“重新检查权限”；占位组件；全部弹窗关闭、数据清空；写操作静默短路 |
| 数据陈旧 | 无专门状态 |
| 实时断开 | 不适用（无实时） |
| 部分失败 | 新增弹窗候选失败→警示条+可手工录入；计价货币失败→下拉空（`data-state=degraded`，无文案）；候选池失败→红色警示+空表+toast“候选池加载失败” |

### 6. 交互与跨页联动
无 URL query、无快捷键、无本地持久化、无跨页跳转（也无 Copilot 入口）。仅在组件内联动：导入/启停/同步后刷新三处数据源；候选选择→回填表单。

### 7. 测试揭示的必须行为
> 2026-10-27 为 B5 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。文末「跨域 E2E 行为」中属于本页的条目并入本节，并注明出处。

- **E-Y7-01** 候选启停按 symbol 串行：in-flight 时再次触发被忽略（`SymbolManagementWorkspace.test.js`）。
- **E-Y7-02** 候选启停失败保持原 `enabled`；成功后更新（同上）。
- **E-Y7-03** 目录同步单飞，结束后 `syncLoading=false`（同上）。
- **E-Y7-04** 目录同步失败经 `devError` 并提示 `error.message`，loading 复位（同上）。 有意变更 → 09 M75：失败时在同步对话框中写出原因（后端的业务说明，或失败类别），可再次同步；不输出控制台日志。
- **E-Y7-05** 候选池失败保持可见错误（`data-state=error` + 文案）直至一次成功重试（同上）。
- **E-Y7-06** 刷新候选池时先清空行与选择，并拒绝使用旧选择导入（同上）。
- **E-Y7-07** 刷新候选池之后，选择仅保留可见行（同上）。
- **E-Y7-08** 导入只提交一次且提交快照（同上）。
- **E-Y7-09** 确认框悬停期间被撤销读权限 → 确认后不得发送删除（同上）。
- **E-Y7-10** 页面卸载后确认删除也不发送（同上）。
- **E-Y7-11** 批量删除仅删除确认时描述的集合，之后选择集保留其余项（同上）。
- **E-Y7-12** 权限：主列表/候选/计价货币/候选池任一 401/403 → `permission-denied`、清空列表/选择/表单 id、关闭弹窗（同上）。
- **E-Y7-13** 权限拒绝后同步等写操作不再发起（同上）。
- **E-Y7-14** 权限拒绝后，仅一次成功的主列表恢复为 `empty`（同上）。
- **E-Y7-15** 请求发出后才被撤销的候选响应不得写回（同上）。
- **E-Y7-16** 权限复查遇网络错误仍为 denied（同上）。
- **E-Y7-17** 分页响应格式非法（null、records 非数组、元素非对象、total 为负/小数/null/空串/非数字串）→ `data-state=error`、`retryable`、文案含“分页响应格式无效”、loading 复位（同上）。 有意变更 → 09 M75：分页响应格式非法时显示可重试的「已入池交易对读取失败」与「返回的数据无法识别」（全站统一的失败说明），不再出现「分页响应格式无效」字样；判定规则不变。
- **E-Y7-18** 分页响应中合法行与数字字符串 total（'1'→1）保留，状态 success（同上）。
- **E-Y7-19** 分页 total 超过安全整数、为布尔或空白串均拒绝（`contracts/symbolConfig.test.js`）。
- **E-Y7-20** 信封 `{code:200,data}` 被解包且不改写原对象，空结果合法（同上）。
- **E-Y7-21** 旧查询（成功或失败）在新查询成功后到达时被忽略，不产生错误提示（`SymbolManagementWorkspace.test.js`）。
- **E-Y7-22** loading 在最新查询完成前保持 true（同上）。
- **E-Y7-23** `formatExchangeList` 对 null/undefined/对象/字符串返回 `[]`（同上）。
- **E-Y7-24** `formatExchanges(['OKX','Binance'])='OKX/Binance'`（同上）。
- **E-Y7-25** 列表失败调用 `devError('Failed to load symbol configs:')` 且 toast “加载失败”（同上）。 有意变更 → 09 M75：列表失败就地显示可重试的失败说明，不弹全局提示，不输出控制台日志。
- **E-Y7-26** 候选/计价货币失败仅 `devWarn`（同上）。 有意变更 → 09 M75：候选与计价货币的读取失败在各自视图中就地说明；不输出控制台日志。
- **E-Y7-27** 候选池失败 `devError` + toast “候选池加载失败”（同上）。 有意变更 → 09 M75：候选池失败在候选视图就地显示可重试的「候选池读取失败」，不弹全局提示，不输出控制台日志。
- **E-Y7-28** 同步失败 toast 为错误消息本体（同上）。 有意变更 → 09 M75：同步失败写为「同步目录失败：后端原因」，显示在同步对话框中。
- **E-Y7-29** 价格区间校验：min>max 报“最小价格不能大于最大价格”（同上）。
- **E-Y7-30** 异步表单校验返回时若页面已卸载，不得提交新增/更新（同上）。
- **E-Y7-31** 页面边界暴露 `data-state/aria-busy`（空载荷 → `empty`、非 busy）（同上）。 有意变更 → 09 M75：没有 data-state 属性：读取中以可见文字与 aria-busy 呈现，空、失败、拒绝各有可见文字（同 M73）。
- **E-Y7-32** 路由元数据：主工作台共 13 个（router/index.test.js:29-44）。（自 A 清单 A-S7-27 移入） 有意变更 → 09 M75：侧栏按任务分组列出已交付的页面（M69），不再以固定数量的工作台路由表达；交易对管理位于「数据与运行」组，仅管理员可见。
- **E-Y7-33** 角色规则：`symbol-management` 仅 ROLE_ADMIN（router/index.test.js:46-73）。（自 A 清单 A-S7-28 移入；同条中存储治理与数据血缘的规则见 E-G7、E-L7）
- **E-Y7-34** e2e：ROLE_USER 访问 `/symbol-management` 落到 `/dashboard`（tests/e2e/auth-and-preference.spec.js:349-355）。（自 A 清单 A-S7-33 移入）
- **E-Y7-35** E2E：权限拒绝由“查询”触发，恢复用“重新检查权限”（`tests/e2e/governance-workbenches-theme.spec.js`）。（自本清单「跨域 E2E 行为」并入） 有意变更 → 09 M75：没有「查询」按钮：任一读取被拒即进入无权状态，「重新检查权限」恢复。
- **E-Y7-36** E2E：权限拒绝时新增类操作按钮隐藏，期间写请求为空（同上）。（自本清单「跨域 E2E 行为」并入）
- **E-Y7-37** E2E：候选池刷新清空选择并带 aria-busy / data-state（同上）。（自本清单「跨域 E2E 行为」并入） 有意变更 → 09 M75：刷新候选时清空列表与选择，读取区域带 aria-busy；没有 data-state 属性。
- **E-Y7-38** E2E：交易对表格在 640/768/1024/1280px 下可键盘滚动（同上）。（自本清单「跨域 E2E 行为」并入） 有意变更 → 09 M75：表格按所在区域宽度收起次要列，在 640/768/1024/1280px 下完整显示、无需横向滚动；更窄时才成为可键盘横向滚动的区域（表格组件的既有行为）。

### 8. Vue 实现中的缺陷与坏味道
- S1：候选池表头“活跃来源”显示的是 `exchangeCount`，但候选池用 `enabledOnly:false`，后端此时返回全部来源数而非活跃来源数，列名/数据口径不一致；交易所 tag 取 `activeExchanges`，与数量列不对应。
- S2：契约注释 `SymbolBatchImportResult(inserted/updated/skipped)` 与真实返回（`importedCount/skippedCount/invalidCount` + 明细列表）不一致；导入的失败原因明细（`invalidSymbols{symbol→message}`、`skippedSymbols`）被丢弃，用户只看到“失败 N”，无法定位。
- S3：`validateSymbolCandidate`/`validateAdminSymbol` 已实现但页面未使用，没有导入前预检；新增时仅靠后端 409 “添加失败”泛化提示，不显示具体原因（重复/格式）。
- S4：行内启停无确认，且乐观修改行对象，禁用一个正在采集的交易对会影响下游数据，无影响提示；`toggleLoading` 不阻止并发重复触发。
- S5：编辑提交整对象 PUT（含 id、符号），无脏字段检测；`minPrice/maxPrice` 非空时精度固定 2 位，对低价币种（如 SHIB）不足；价格列表原样输出。
- S6：目录同步参数硬编码（交易所/计价货币/limit=2000），不可配置，且无同步进度/明细（后端返回的 `detail/invalid` 未展示）。
- S7：错误状态保留旧数据却标 `error`（无 stale 语义）；只有一个 `loadError`，候选/计价货币错误几乎不可见；`ElMessage` 文案泛化（“加载失败”）。
- S8：`handleSelectCandidate` 在候选缺 base/quote 时保留旧值，可能把上次候选的币种带入新候选；候选下拉在挂载时即请求一次（即便用户永不打开弹窗）。
- S9：批量删除、选择仅限当前页，翻页后选择丢失但按钮计数不提示；分页组件与页大小下拉各自绑定同一个 `pagination.size`（重复绑定）。

### 9. 重设计机会（建议）
- 把“映射中心候选 → 入池 → 启用/采集”设计成清晰的三段漏斗视图（候选/已入池/已启用采集），显示每个交易对的活跃来源明细，而不是两个对话框。
- 导入前先预校验（调用 validate），列出将新增/跳过/无效及原因，由用户确认后执行；导入结果保留明细可复制。
- 启停与删除都显示影响面（是否在采集、被哪些策略/监控使用）并统一二次确认；支持批量启停。
- 价格区间/精度改为随基础币种推荐值，提供“按精度预设”，并做 min<max 的即时提示。
- 目录同步做成可配置并展示任务进度与每所结果（新增/更新/跳过/无效）。


## 存储治理（/storage-governance，StorageGovernance）

### 1. 定位
面向管理员/运维：查看 MySQL / ClickHouse / 数据卷磁盘 / Lakehouse 的占用与数据卷磁盘风险等级，查看并编辑“清理保留策略”（各 layer 的保留天数与启停），手动触发保留清理任务（演练 / 真实执行），查看最新作业与分层用量趋势。访问控制：路由 `roles: ['ROLE_ADMIN','ROLE_OPS']`（`router/index.js:196-208`）；后端 `/api/admin/storage/**` 与 `/api/admin/lifecycle/**` 为 `hasAnyRole(ADMIN, OPS)`，GET 与写同一闸门（`[BE] config/SecurityConfig.java:86-87`）。入口 `views/StorageGovernance.vue` 仅包 `features/storage-governance/StorageGovernanceWorkspace.vue`。

### 2. 数据来源
| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getStorageOverview`（`api/storageAdmin.js:12`，经 `parseStorageOverview`） | GET `/admin/storage/overview` | 无 | 挂载；“刷新”；清理/策略保存成功后 | **无定时轮询**，仅手动 | `mysqlBytes/clickhouseBytes/dockerWslBytes/lakehouseBytes`（四张指标卡）、`storageRisk.*`（见 §3）、`latestJob.{jobId,status,triggerMode,reclaimedBytes,startAt,endAt,jobType,errorSummary}`；后端另有 `kafkaBytes/totalBytes/totalComplete/measurementScope/growthRate/policyStats/timestamp` 页面未用 |
| `getLifecyclePolicies`（`:30`） | GET `/admin/lifecycle/policies` | 无 | 同上，三者并行（`Promise.allSettled`） | 同上 | 行：`id/layer/ttlDays/enabled(0/1)` |
| `getStorageUsageTrend(7)`（`:21`） | GET `/admin/storage/usage/trend?days=7` | `days`=7 固定 | 同上 | 同上 | 行：`ts/mysqlBytes/clickhouseBytes/kafkaBytes/lakehouseBytes`（`totalBytes/dockerWslBytes/growthRate` 未用） |
| `updateLifecyclePolicy`（`:38`） | PUT `/admin/lifecycle/policies/{id}` | `{ttlDays, enabled(boolean)}` | 策略编辑弹窗“保存” | 成功后关弹窗并 `refreshAll()` | 后端校验 `ttlDays∈[1,3650]`，且若带 `compressCodec/archiveEnabled/activeWindow` 直接 400（“压缩、归档和执行时段由部署配置管理，此接口仅修改保留天数与任务启停”） |
| `runLifecycleJob`（`:46`） | POST `/admin/lifecycle/jobs/run` | 固定 `{jobType:'RETENTION_CYCLE', force:true, dryRun:boolean}` | “演练模式”/“执行清理” | 完成后 `refreshAll()` | 返回的 `LifecycleJobRun`：`status(SUCCESS/FAILED/RUNNING)/errorSummary/jobId/…` 直接作为 `latestJob` |
| `getLifecycleJob`（`:56`） | GET `/admin/lifecycle/jobs/{jobId}` | jobId | **已实现但页面未调用**（无作业轮询/详情） | — | — |

契约（`contracts/storageAdmin.js`）：`unwrap`——数组原样；非对象抛“…响应格式无效”；`code` 存在且 ≠200 → 抛错并带 `status`（因此 401/403/500 均透出状态码，测试 `api/storageAdminResponse.test.js`、`api/storageAdmin.test.js`）；取 `data`。趋势/策略必须是“对象数组”；概览/单策略/作业必须是对象；其余字段透传不校验。`api/storageAdmin.js` 内的 `requestData` 直接返回 `request(config)`（无信封再解包，信封由契约函数处理）。

实时：无 STOMP / 无轮询。

### 3. 业务规则与派生逻辑
- **存储风险分级**（后端权威，`[BE] service/StorageGovernanceService.java:547-580`）：探测数据卷（`crypto.storage.dataVolumePath`）：路径缺失→`data-volume-path-missing`，容量不可读→`data-volume-unreadable`，否则 `used=total−usable`、`rate=used/total`（夹到 [0,1]）；阈值 `warnRate/criticalRate`（`criticalRate = max(warnRate, 配置)`）与可选绝对字节预算 `warnBytes/criticalBytes`（0 表示未启用）。`unknown = riskAlertEnabled && !卷可用`；`critical = riskAlertEnabled && !unknown && (rate≥criticalRate(>0) || used≥criticalBytes(>0))`；`warning = … && !critical && (rate≥warnRate || used≥warnBytes)`；`level = UNKNOWN/CRITICAL/WARN/HEALTHY`；`reason` ∈ {卷 source, `data-volume-over-critical-threshold`, `data-volume-over-warn-threshold`, `within-threshold`}；`auditReportStatus = 卷可用 ? 'READY' : 'UNAVAILABLE'`。返回字段沿用历史命名 `dockerWslUsedBytes/dockerWslTotalBytes/dockerWslUsageRate`（语义已是“数据卷”，另有 `volume*` 同义字段，前端未迁移）；比率保留 4 位小数。**当 `riskAlertEnabled=false` 时后端仍返回 `HEALTHY`（`enabled:false` 字段被前端忽略）**，页面会展示“处于健康区间”，实际是告警被关闭，见 §8。
- **前端归一化 `normalizeStorageRisk(rawRisk, overview)`**（`utils/storageRisk.js`）：`level` 大写，不在 `{CRITICAL,WARN,HEALTHY,UNKNOWN}` 则 `UNKNOWN`；元数据：CRITICAL=高危/error/danger/“存储风险已达临界阈值”；WARN=预警/warning/warning/“存储风险接近阈值”；HEALTHY=正常/success/success/“存储风险处于健康区间”；UNKNOWN=未知/info/info/“存储风险状态未知”。数值：`usedBytes = dockerWslUsedBytes ?? overview.dockerWslBytes`、`totalBytes = dockerWslTotalBytes`、`usageRate/warnRate/criticalRate` 夹到 [0,1]（非数字→0）、`warnBytes/criticalBytes` 非数字→0；**UNKNOWN 时 `usedBytes/totalBytes/usageRate` 置 null**（界面显示“未采集”）；`auditStatus` 大写缺省 `UNKNOWN`；`reason` 缺省 `unknown`。描述文案：CRITICAL→“文件系统占用已触发配置的使用率或字节预算阈值。请先确认实际剩余空间及占用来源，再决定清理或扩容；整盘占用不等于本项目用量。”；WARN→“数据卷磁盘已接近告警阈值，建议尽快完成策略清理、数据回收或归档，避免继续恶化。”；HEALTHY→“当前数据卷磁盘占用仍在阈值内，可以继续运行，但仍建议结合趋势和最新作业结果持续观察。”；UNKNOWN 按 reason：`data-volume-path-missing`→“配置的数据卷路径不存在，无法探测磁盘占用，请检查 crypto.storage.dataVolumePath 配置。”；`data-volume-unreadable`→“数据卷存在但无法读取容量信息，当前磁盘风险暂不可判定。”；其它→`当前无法探测数据卷磁盘占用，状态为 {auditStatus}。`（`utils/storageRisk.test.js` 校验未知/高危两例）。
- 格式化：`formatBytes`：`null/非有限数→'未采集'`，`≤0→'0 B'`，否则以 1024 进位到 B/KB/MB/GB/TB，`≥100` 显示 0 位小数否则 2 位（`:357-369`）；`formatPercent`：`null→'未采集'`，否则 `×100 .2f%`；`formatStorageUsage(used,total)`：total 为 0/缺失只显示 used，否则 `used / total`；时间 `formatDateTime(v,{showDate:true,showSeconds:true})`；作业状态标签色：SUCCESS=success、RUNNING=warning、FAILED=danger、其它=info（状态缺失显示 `N/A`）。
- 指标卡四张：MySQL、ClickHouse、数据卷磁盘（`dockerWslBytes`，取代了常驻 0 的 Kafka 卡）、Lakehouse；说明文案：“MySQL 为库表空间估算，ClickHouse 为当前库 active parts；整盘占用包含其他数据，不能与库表用量相加。未挂载或采样失败显示‘未采集’。”
- 绝对预算提示：`warnBytes||criticalBytes` 任一非 0 时显示“另启用绝对占用预算：预警 {x|未启用} / 高危 {x|未启用}。任一阈值达到即触发。”
- 趋势图：仅当 `trendRows.length ≥ 2` 渲染折线（否则空态“数据采集中……趋势按 5 分钟采样持久化，运行一段时间后回看本图。”）。四条线 MySQL / ClickHouse / Kafka / Lakehouse，**不含数据卷磁盘**；缺失值 → null（断线），其余 `Number`；x 轴为格式化时间，y 轴 `formatBytes`；tooltip 为 axis 触发，逐系列 `marker + 名称: formatBytes`；有 inside + slider 缩放；颜色取自主题 token（`color-brand-500/up/warning/cognition`，随亮暗主题 `readChartTokens(resolvedTheme)` 变化）。数据处理：**前端显式按 `ts` 升序排序后只保留最后 60 个点**（后端返回是降序、LIMIT 3000，顺序不是契约）。⇒ 请求 7 天却至多画 60 点（5 分钟采样即约 5 小时），见 §8。
- 状态机（`storageDataState`）：`permission-denied` > `loading` > (`loadWarning` ? (`loadFailureCount===3` ? `error` : `degraded`) : (overview 非空对象 ? `success` : `empty`))；`errorCode = storage_forbidden / storage_unavailable`；`retryable = !denied && loadFailureCount>0`。三接口并行 `allSettled`：任一权限错误→进入权限不足（清空 overview/policies/trend/latestJob、关闭编辑弹窗并重置表单）；已处于 denied 时任何失败（非权限）不恢复；否则逐个应用成功结果，失败的记入“部分数据加载失败：容量概览、生命周期策略、用量趋势。已保留其余可用数据。”（`role=status` 横幅），三者全失败另弹 `ElMessage.error('加载存储治理数据失败')`。刷新用 `refreshSequence` 序号：过期刷新直接丢弃；卸载后丢弃。
- 清理任务 `runCleanup(dryRun)`：单飞（`runningJob`）；**仅真实执行（dryRun=false）需要 `ElMessageBox.confirm`**：文案“确定要执行数据清理吗？此操作不可撤销，将按照当前策略删除过期数据。”，标题“执行确认”，按钮“确定执行/取消”，warning 类型；取消静默；确认悬停期间若页面卸载/权限被撤销/已有任务在跑则不发请求（测试）。演练无确认。请求体固定 `{jobType:'RETENTION_CYCLE', force:true, dryRun}`（`force:true` 跳过后端“当日同类型任务已存在则复用”的去重）。结果处理：返回值直接写入 `latestJob`；`status==='FAILED'` → `ElMessage.error(errorSummary||'作业未全部完成，请查看错误明细')`；`SUCCESS` → 成功提示（演练：“演练完成，未删除任何数据”；执行：“清理请求已执行，数据库空间由后台回收”）；其它（如 RUNNING/空对象）→ 错误提示“尚未获得作业完成确认，请查看作业状态”；之后无论如何 `await refreshAll()`；异常时 `ElMessage.error(error.message||'作业执行失败')`。
- 后端清理语义（页面文案须与之一致）：`dryRun` 时 jobType 被强制为 `RETENTION_PREVIEW`；仅对 `enabled=1` 的策略逐 layer 执行；layer 前缀路由——`MYSQL_*` 按映射表 `DELETE … WHERE time_col < now−ttlDays`；`CLICKHOUSE_*` 用 `ALTER TABLE … DELETE`（异步 mutation）；`LAKEHOUSE_*` 遍历目录删除 mtime 早于阈值的文件；其它 layer 跳过。**`reclaimedBytes` 仅统计 Lakehouse 实际删除的文件字节**（MySQL/ClickHouse 返回 0，演练恒为 0），因此界面标签是“确认删除文件量”而非“回收空间”。单个 layer 异常记入 `errorSummary`（`layer: 异常类名`，≤1000 字符），任一异常则整个作业 `FAILED`；演练对 MySQL/ClickHouse 只做 COUNT 并丢弃结果（**不向用户返回将删除的行数**）。定时：`crypto.storage.autoCron` 默认每日 02:00；快照每 5 分钟（`snapshotIntervalMs=300000`）。
- 保留策略编辑：`openEditor(row)` 复制 `id/layer/ttlDays/enabled(===1)`；弹窗字段 Layer（只读）、TTL(天) 1–3650、启用开关；保存 `updateLifecyclePolicy(id,{ttlDays,enabled})`，缺 id 不提交；成功提示“策略更新成功”并关闭弹窗、刷新；失败提示 `error.message||'策略更新失败'`；**保存策略无二次确认**（即使把 TTL 调小会让下次清理删除更多数据）。注意：说明文案“这里只控制治理任务的保留天数与启停；表级 TTL、压缩、归档和自动调度由部署配置维护。禁用此任务不关闭数据库自身 TTL。”

### 4. 界面清单
- 页头 actions（始终显示，权限不足时后两者禁用）：“刷新”；“演练模式”（warning，VideoPlay 图标，loading=`runningJob`）；“执行清理”（danger，Delete 图标，需确认）。
- 横幅：`loadWarning`（部分失败）。权限不足：`LoadErrorPlaceholder`。
- 指标行：四张 hover 卡（标签 + `formatBytes`）；其下说明段。
- **风险卡**：标题（按等级）+ 描述 + 等级 tag（dark，large）；四个小指标：审计状态（`auditStatus`）、数据卷磁盘占用（`used / total`）、当前使用率、使用率阈值（预警 / 高危）；可选绝对预算说明。
- **表：清理保留策略**（size small，bordered）：Layer（`layer`，超长 tooltip）、TTL(天) `ttlDays`、启用（是/否 tag：`enabled===1` 为 success 否则 danger）、操作“编辑”。无排序/分页；无空文案（空表）。上方说明文案见上。
- **卡：分层存储用量趋势**（折线图/空态）。
- **卡：最新作业**（descriptions 2 列）：Job ID、状态（tag）、触发模式 `triggerMode`、确认删除文件量 `reclaimedBytes`、开始时间、结束时间、作业类型、错误（`errorSummary`）。缺失显示“-”。
- **弹窗：编辑生命周期策略**（宽 460）：Layer（只读）、TTL(天)、启用；页脚“取消”“保存”（loading）。
- 页面无筛选表单、无分页。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | `data-state=loading`、`aria-busy=true`；“刷新”按钮 loading；指标卡无骨架（旧值保留） |
| 空 | overview 为空对象且无错误 → `empty`；趋势 <2 点 → “数据采集中……”空态；策略空表 |
| 错误 | 三接口全失败：`error`（可重试）+ 横幅 + toast；单/双失败：`degraded` + 横幅，保留其余数据 |
| 权限不足 | 隐藏全部内容，占位组件；“演练/执行清理”禁用；编辑弹窗关闭并重置；之后任何非权限失败不恢复；一次全成功才恢复（测试：恢复后 `success`） |
| 数据陈旧 | 无 stale 状态；失败的区块沿用旧数据且无时间戳提示 |
| 实时断开 | 不适用 |
| 部分失败 | 见错误行；失败分段名称列在横幅中 |
| 作业失败 | 最新作业卡显示 `FAILED` 与 `errorSummary`；toast 错误 |

### 6. 交互与跨页联动
无 URL query、无快捷键、无本地持久化、无跨页跳转、无 Copilot 入口。图表随主题切换重算配色。

### 7. 测试揭示的必须行为
> 2026-10-27 为 B5 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。文末「跨域 E2E 行为」中属于本页的条目并入本节，并注明出处。

- **E-G7-01** 权限复查失败（网络错误）时保持 denied、`loading` 复位（`views/StorageGovernance.test.js`）。
- **E-G7-02** 真实清理的确认悬停期间读权限丢失 → 确认后不得调用 `runLifecycleJob`（同上）。
- **E-G7-03** 页面卸载后确认亦不得执行清理（同上）。
- **E-G7-04** 清理任务进行中重复触发被拒绝（同上）。
- **E-G7-05** 三个读接口中任一 401/403（含 `response.status`）→ `permission-denied`、`data=null`、`retryable=false`、清空 overview/policies/latestJob（同上）。
- **E-G7-06** 权限拒绝 → 关闭编辑弹窗并重置 `editorForm.id=null`（同上）。
- **E-G7-07** 权限拒绝期间演练也不再发请求（同上）。
- **E-G7-08** 权限拒绝后下一次全成功刷新 → `success`（同上）。
- **E-G7-09** 全部读取失败 → `error`、`retryable`、`errorCode='storage_unavailable'`（同上）。 有意变更 → 09 M76：没有 errorCode / retryable 状态字段：三项读取全部失败时显示可重试的「存储治理数据读取失败」与失败说明。
- **E-G7-10** 随后重试且概览成功、无 `loadWarning` → `success`、`retryable=false`、`errorCode=null`（同上）。 有意变更 → 09 M76：重试后三项读取成功即恢复为正常页面（无横幅、无失败说明）；没有 errorCode / retryable 字段。
- **E-G7-11** 仍有部分接口失败则为 `degraded`，不会进入 `success`（同上）。 有意变更 → 09 M76：没有 degraded 状态值：部分失败时显示「部分数据读取失败」横幅并列出失败项，成功的区块保留，可重试。
- **E-G7-12** 页面边界：成功态 `data-state=success`、`aria-busy=false`（概览全 0 也属成功）（同上）。 有意变更 → 09 M76：没有 data-state 属性：读取中以骨架与 aria-busy 呈现，成功后 aria-busy=false；概览全为 0 也正常显示（同 M73）。
- **E-G7-13** 渲染：UNKNOWN 风险显示“存储风险状态未知/未知/UNAVAILABLE/配置的数据卷路径不存在”（同上）。
- **E-G7-14** 渲染：HEALTHY 显示“数据卷磁盘/存储风险处于健康区间/正常”（同上）。
- **E-G7-15** 渲染：CRITICAL 显示“存储风险已达临界阈值/高危/READY/95.00%/70.00% / 85.00%”（同上）。
- **E-G7-16** 并发刷新：旧刷新晚到不得覆盖最新快照（`totalBytes=9`、`latestJob.status=SUCCESS`），且 `loading=false`（同上）。
- **E-G7-17** 趋势：≥2 点渲染图表且不显示“数据采集中”（同上）。
- **E-G7-18** 趋势：<2 点显示空态（同上）。
- **E-G7-19** 趋势：乱序输入按时间升序处理（同上）。 有意变更 → 09 M76：按时间升序后保留全部样本（不再截断为最后 60 个），并可选 24 小时 / 7 天 / 30 天范围。
- **E-G7-20** 部分失败：成功区块保留，横幅包含“用量趋势”，`devError('加载存储用量趋势失败:', err)`（同上）。 有意变更 → 09 M76：横幅写「用量趋势读取失败，已保留其余可用数据。」；不输出控制台日志。
- **E-G7-21** 失败作业不得提示成功：`ElMessage.error('database unavailable')`、无 success（同上）。 有意变更 → 09 M76：失败作业在清理对话框与「最新作业」中写出后端的错误明细，不弹全局提示；演练失败则不能进入执行步骤。
- **E-G7-22** `formatBytes(null)='未采集'`、`formatBytes(0)='0 B'`（同上）。
- **E-G7-23** API 边界：401/403/500 信封均抛带 `status` 的错误；成功返回原数据（`api/storageAdmin*.test.js`）。
- **E-G7-24** API：`getStorageUsageTrend(14)` 传 `params:{days:14}`（同上）。
- **E-G7-25** API：`updateLifecyclePolicy` 请求 PUT `/admin/lifecycle/policies/{id}`（同上）。
- **E-G7-26** `normalizeStorageRisk`：路径缺失 → UNKNOWN/未知/info/AUDIT=UNAVAILABLE/描述含“数据卷路径不存在”（`utils/storageRisk.test.js`）。
- **E-G7-27** `normalizeStorageRisk`：CRITICAL → 高危/danger，保留使用率与阈值，描述含“整盘占用不等于本项目用量”（同上）。
- **E-G7-28** 存储风险归一（utils/storageRisk.test.js）。（自 A 清单 A-R7-34 移入；与 E-G7-26、E-G7-27 同一出处）
- **E-G7-29** 角色规则：`storage-governance` 为 ROLE_ADMIN 或 ROLE_OPS（router/index.test.js:46-73）。（自 A 清单 A-S7-28 移入，经交易对管理 §7 拆出）
- **E-G7-30** E2E：权限拒绝由“刷新”触发，恢复也用“刷新”（`tests/e2e/governance-workbenches-theme.spec.js`）。（自本清单「跨域 E2E 行为」并入）
- **E-G7-31** E2E：权限拒绝时“执行清理”禁用，期间写请求为空（同上）。（自本清单「跨域 E2E 行为」并入）
- **E-G7-32** E2E：暗色主题下风险指标（`.risk-metric`）与汇总卡（`.summary-card`）背景为 `--color-bg-elevated`（同上）。（自本清单「跨域 E2E 行为」并入） 有意变更 → 09 M76：没有 .risk-metric / .summary-card：暗色主题下「容量与风险」「库表用量」等面板位于抬升表面（ink-1），与页面底色不同。
- **E-G7-33** E2E：路由切换后 scrollTop 重置（同上）。（自本清单「跨域 E2E 行为」并入）

2026-11-21 写权限边界（09 M114）：路由和只读接口继续允许 ADMIN/OPS，全局保留策略修改、演练与清理仅允许 OPS。ADMIN 页面只读；身份尚未确认时不能写入。已有清理和编辑行为测试改以 OPS 主体执行，新增 ADMIN 只读且零写请求的页面断言。

中断恢复（09 D28）：后端以租约自动重跑原任务，可能重复清理。页面保留 RUNNING 跟踪，读取可选执行轮次；删除量只表示最近一次执行，旧响应没有轮次时保持未知，不推断为首次。

### 8. Vue 实现中的缺陷与坏味道
- G1：趋势请求 `days=7` 但前端 `slice(-60)`，仅显示最近 60 个样本（约 5 小时）；与“7 天趋势”意图不符，且无法切换时间范围；Kafka 系列常驻 0/未采集（后端注释亦承认 api 侧 Kafka 字节不便携）。
- G2：`riskAlertEnabled=false` 时后端返回 `HEALTHY` 但附 `enabled:false`，前端忽略该字段，会显示“健康”而非“风险监测已关闭”。
- G3：演练（dry-run）对用户几乎无信息：后端 MySQL/ClickHouse 只 COUNT 后丢弃，`reclaimedBytes=0`，界面仅提示“演练完成，未删除任何数据”；无按 layer 的预计影响行数/文件数。
- G4：保存保留策略（尤其调小 TTL / 启用）无确认或影响预览；“执行清理”确认文案不列出将被清理的 layer 与 TTL。
- G5：沿用 `dockerWsl*` 历史字段名，语义已是“数据卷”；`volume*` 同义字段未迁移；`storageRisk.reason` 原样不展示（仅用于未知态文案）。
- G6：`getLifecycleJob` 已实现却未用；`runLifecycleJob` 返回非终态（RUNNING）时无轮询，只能手动刷新；“尚未获得作业完成确认”按错误提示。
- G7：`latestJob` 在清理后被返回值覆盖，随后 `refreshAll` 又被概览里的 `latestJob` 覆盖，两者字段集合不同（概览只含部分字段，缺少 `bytesBefore/After`）；`bytesBefore/bytesAfter` 从未展示。
- G8：对 `error` 与 `degraded` 的判定写死 `loadFailureCount===3`（魔数，需与并行请求数同步）；`overview` 非空判定仅看有无键。
- G9：页面样式含未使用的 `.header-actions` 媒体查询；`ElMessage` 文案泛化。

### 9. 重设计机会（建议）
- 风险卡升级为“容量 + 趋势 + 预计耗尽时间”的主视图，阈值线叠加到趋势图，并明确区分“风险告警已关闭”与“健康”。
- 清理流程改为三步：选择范围（layer）→ 演练结果预览（各 layer 预计影响行数/文件数/字节）→ 带影响摘要的二次确认；执行后轮询作业直至终态并展示逐 layer 结果。
- 趋势支持 24h/7d/30d 切换与后端降采样，并可叠加作业执行时间点。
- 策略编辑展示“当前 vs 修改后”的影响估算，并记录变更人（后端已有 `updatedBy`）。
- 作业历史列表（而非仅最新一条）。


## 数据血缘（/data-lineage，DataLineage）

### 1. 定位
面向数据/平台工程师与值班人员：以 ODS→DWD→DWS→ADS→服务 的分层泳道拓扑图（SVG）或结构桑基图展示数据链路，并把 Kafka / Flink / ClickHouse 运行态注入每个节点，快速定位“哪个节点滞后/缺失/失败”。访问控制：路由无 `roles`（`router/index.js:209-220`），后端 `/api/lineage/**` 仅需登录。入口 `views/DataLineage.vue` 仅包 `features/data-lineage/DataLineageWorkspace.vue`。

### 2. 数据来源
| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getLineageNodes`（`api/dataLineage.js:6`，经 `parseLineageNodes`） | GET `/lineage/nodes` | 无 | 挂载；“刷新/重新检查权限/重试/重试链路” | **无轮询**，仅挂载与手动 | `id`(可选)、`name`、`category`、`layer`、`status`、`reason`、`lastSeenTime`（其余如 `kind/required/healthy/description/runtimeSource/lastSeenAgeMs/throughputPerSecond/lagSeconds` 未用） |
| `getLineageLinks`（`:13`，经 `parseLineageLinks`） | GET `/lineage/links` | 无 | 与上并行（`Promise.allSettled`） | 同上 | `source`、`target`、`status`、`description`（用于 hover title；`protocol/active` 未用） |
- 后端另有 `GET /lineage/summary`（`nodeCount/runningCount/riskCount/statusCounts`），前端**未使用**，改为自行从节点状态汇总。
- 契约（`contracts/dataLineage.js`）：`code` 存在且 ≠200 → 抛错带 `status`；取 `data`；必须是“对象数组”（空数组合法，代表空图）；节点必须有有效标识——`id` 或 `name` 至少一个是非空字符串/有限数字（数字 `0` 合法）；链路 `source` 与 `target` 必须都是有效标识。`getLineageNodeId(node) = String(id 有效 ? id : name)`（即 id 缺省回落到 name；后端节点实际**不带 id**，id=name）。
- 后端核实 `[BE] service/RuntimeLineageService.java`：节点/边来自后端注册表 + 运行态注入（不是自动采集的元数据）。节点字段 `name/category/layer/kind/required/status/healthy/description/runtimeSource/reason/lastSeenTime/lastSeenAgeMs`（+ 可选 `throughputPerSecond/lagSeconds`）；边 `source/target`（均为**节点名**）`/protocol/description/status/active`。派生层：`category` ods=1、dwd=2、dws=3、ads=4、其余默认 2（`deriveLayer`）；状态判定：持续写入表龄 ≤120s=`RUNNING`、≤300s=`DEGRADED`、否则 `STALE`；稀疏表龄 ≤24h=`RUNNING` 否则 `IDLE`；必需节点缺快照=`MISSING`、可选=`UNOBSERVED/STOPPED/IDLE`；Flink 作业 RUNNING→`RUNNING`、RESTARTING/INITIALIZING/…→`DEGRADED`、FAILED/FAILING→`FAILED`、CANCELED/FINISHED→`STOPPED`；原始 topic 的状态以“代理”推断为 `INFERRED`。**边状态 = 两端节点中严重度最高者**（severity：FAILED/MISSING/ERROR=5，STALE/STOPPED/DISCONNECTED=4，DEGRADED/STARTING=3，IDLE/UNOBSERVED=2，INFERRED=1，其余 0；映射回 FAILED/STALE/DEGRADED/IDLE/RUNNING）。

实时：无（无 STOMP、无轮询）。

### 3. 业务规则与派生逻辑
**加载与状态**
- `fetchLineage` 并行取节点与链路；`fetchSequence` 序号防竞态（旧结果成功/失败均丢弃，不记 devError）；卸载后丢弃。
- 权限：任一接口 401/403（含 `response.status`、业务 `code:403`）→ `permissionDenied`；已在 denied 时，只要本次**任一**请求失败就继续 denied 并清空 `nodes/links/selectedNode/nodeListOpen`（局部成功不能证明恢复，测试）；仅两个接口都成功才恢复。
- 节点失败（非权限）→ `nodes=[] links=[]`，`loadError=error.message||'加载血缘节点失败'` → 状态 `error`（可重试，`errorCode='lineage_nodes_unavailable'`）。节点成功但链路失败 → 保留节点，`links=[]`，`loadWarning='血缘链路暂不可用，当前仅展示节点运行状态。'` → 状态 `degraded`（`errorCode='lineage_links_unavailable'`，可重试）。
- 状态机优先级：`permission-denied` > `loading` > `error` > `degraded` > (节点非空 ? `success` : `empty`)；`data` 在 denied 时为 null，否则 `{nodes, links}`；`source:'lineage-api'`。**没有 stale 状态**（失败即清空节点）。
- 刷新后若当前选中的节点不再存在 → 取消聚焦（`selectedNode=null`）。

**汇总（前端自算，不用后端 summary）**（`:516-533`）：对每个节点状态（大写，缺省 `UNKNOWN`）：`RUNNING|INFERRED|IDLE` → healthy；`DEGRADED|STARTING` → degraded；`STALE|FAILED|MISSING|STOPPED|ERROR|DISCONNECTED` → risky；其余（`UNKNOWN/UNOBSERVED` 等）只计入 total，不属于三类，故 healthy+degraded+risky 可能 < total。运行态风险节点列表 `riskyNodes` = 状态 ∈ degraded ∪ risky 的节点，按 `riskRank` 降序：FAILED/MISSING/ERROR=5、STALE/STOPPED/DISCONNECTED=4、DEGRADED/STARTING=3、IDLE/UNOBSERVED=2、INFERRED=1、其它 0。
- 状态中文：RUNNING 运行中、INFERRED 推断正常、IDLE 低频空闲、DEGRADED 退化、STALE 数据滞后、FAILED 失败、MISSING 缺失、STOPPED 未运行；其余原样大写（STARTING/UNOBSERVED/ERROR/DISCONNECTED/UNKNOWN）。状态色：RUNNING/INFERRED=涨色、IDLE/UNOBSERVED=三级文字色、DEGRADED=警示色、STARTING=信息色、STALE/FAILED/MISSING/ERROR/DISCONNECTED=跌色（红）、STOPPED/UNKNOWN=二级文字色。分类（category）色：source=info、ods=brand、dwd=warning、dws=down、ads=cognition、api=up；其它分类（如 collector/mq/processor/storage）回退 warning 色。**注意 `dws` 分类色与风险状态色同为 `color-down`**。
- 节点描述 `nodeDescription`：`[name, 状态中文, reason, lastSeenTime ? '最近活动：'+时间 : '最近活动未知']` 以 ` · ` 连接，过滤空值；`formatTime` 使用毫秒时间戳，≤0/空 → `N/A`，有日期与秒。
- 安全：桑基图 tooltip 内服务端文本经 `escapeHtml`（`& < > ' "`）转义（测试）；SVG 节点文本走普通模板插值。

**拓扑布局算法 `layoutLineage(nodes, links)`**（`lineageLayout.js`，固定分层泳道，无力导向/无交叉最小化）：
1. 常量：节点 220×76，列间距 72，顶部留白 86，行间距 24，列 x = `28 + layer*(220+72)`，节点 y = `86 + indexInLayer*(76+24)`；`layer = max(0, Number(node.layer)||0)`（缺省/非法→0）；列内顺序＝输入顺序。
2. 列背景：`maxLayer+1` 列（空层也生成），标签 `['数据源','消息与原始层','流处理作业','明细与汇总层','应用数据层','服务接口'][layer]`，超出则 `处理层 N`；列高 `max(104, 86 + n*(76+24) − 24 + 18)`。
3. 节点标识：`id = getLineageNodeId(node)`；引用表同时登记 `id` 与 `String(name)`（链路的 source/target 既可以是 id 也可以是 name，后端用 name；**若某节点的 name 恰好等于另一节点的 id，后登记者覆盖**）；找不到端点的边（悬空引用）被丢弃。
4. 连线类型（SVG path，终点带箭头）：(a) 相邻列（|Δx|=292）→ 三次贝塞尔：`M sx sy C sx±32.4 sy, tx∓32.4 ty, tx ty`；正向从源右边界(x+220)到目标左边界，反向从源左边界到目标右边界；(b) 同列（含自环）→ 从右侧出入，`bend = sx + 32.4`，自环终点 y 下移 18 避免零长度：`M sx sy C bend sy−20, bend endY+20, tx endY`；(c) 跨层（|Δx|>292）→ 直角折线沿画布底部“导轨”绕行：`railY = contentBottom + 32 + k*12`（k 为已出现的绕行边序号），`exitX = sx ± 24`、`entryX = tx ∓ 24`，`M sx sy H exitX V railY H entryX V ty H tx`。`contentBottom = max(180, 最大节点底边)`。
5. 输出：`nodes`（附坐标/尺寸）、`edges`（保留原链路字段，`source/target` 归一为节点 id，`path`，`label='源名 → 目标名'`）、`columns`、`width = max(980, 最大(x+220+72))`、`height = max(480, contentBottom + 64 + bypass*12)`。测试给定精确 path 字符串：相邻 `M 248 124 C 280.4 124, 287.6 124, 320 124`；跨层 `M 248 124 H 272 V 212 H 588 V 124 H 612`；反向 `M 320 124 C 287.6 124, 280.4 124, 248 124`；同列 `M 540 124 C 572.4 104, 572.4 244, 540 224`；自环 `M 540 224 C 572.4 204, 572.4 262, 540 242`（`lineageLayout.test.js`）。
- 拓扑交互：点击节点（按钮）切换聚焦（再次点击取消）；聚焦时与该节点无关的边透明度 0.12，相关边 0.75；节点边框色表示 category、状态点色表示 status；边的 `<title>`：`{label} · {状态中文} · {description}`；缩放 25%–150%（步长 25%，按钮“−/+”，“适应宽度”= `clamp(0.25, 1, 视口宽/画布宽)`，“原始大小”=1，“清除聚焦”），缩放只用于拓扑图（桑基图 `zoom:1`）；视口可键盘聚焦滚动（`tabindex=0`）。
- 节点清单侧栏（可展开/收起）：列出全部节点芯片（`name` + 状态中文），点击切换聚焦，`aria-pressed`；窄屏(≤768px)侧栏转为单列。

**桑基布局 `layoutSankey(nodes, links)`**（物理存储层≠依赖深度，必须按有向边算深度）：
1. 把边端点统一解析为**节点名**（id/name 皆可），丢弃悬空边；只保留“出现在任一有效边中”的节点，其余计入 `isolated`（孤立节点只在节点清单可见）。
2. 拓扑排序（Kahn）：入度 0 的节点 depth=0，`depth = max(depth, 上游depth+1)`（最长路径）；若处理的节点数 ≠ 参与节点数 → `cyclic=true`，此时页面不渲染桑基图，改显警示“链路包含循环依赖，桑基图无法准确表达，请使用拓扑图。”；无有效边显示空态“暂无可展示的依赖链路”。
3. 高度 `max(480, 同一深度最大节点数*56 + 64)`；所有链路权重等权 `value:1`（**不代表真实吞吐**，页面提示“结构桑基图 · 每条链路等权，不代表实测吞吐量…”）。
4. ECharts 配置：`animation:false`；节点颜色=category 色、边框色=状态色（选中节点边框宽 4，否则 2）；聚焦时非相邻节点透明度 0.25、非相关边透明度 0.08；IDLE 边 0.25，其余边 0.45，边色=边状态色；节点标签宽度：末列固定 80，其余 `clamp(16, 160, (max(720, 容器宽) − 130)/最大深度 − 24)`，标签超长截断到 28 字符加 `…`（`formatNodeLabel`），完整名称在 tooltip（`节点名` / `源 → 目标<br/>数据流`）；`nodeAlign:'left'`，`focus:'adjacency'`；点击节点切换聚焦（仅 `dataType==='node'`），按名称反查节点；容器宽度由 `ResizeObserver` 监听。

### 4. 界面清单
- 页头 actions：布局切换单选组（拓扑图 / 桑基图，默认拓扑；denied 时禁用）、“展开/收起节点清单”（`aria-expanded`，denied 时禁用）、“刷新”（denied 时文案为“重新检查权限”，始终可点）。
- 卡片内容自上而下：错误条（`error` 状态：alert + “重试”）；初次加载骨架（loading 且无节点）；降级条（`loadWarning` + “重试链路”按钮，loading 时禁用）；**运行汇总**四卡：节点（total）/ 健康 / 退化 / 风险；**血缘工作区**（有节点且无 loadError）：缩放工具栏（仅拓扑）、聚焦节点说明条（`role=status`，即 `nodeDescription`）、说明提示（拓扑：“箭头连接节点边界 · 点击节点聚焦上下游 · 横向滚动查看完整链路”）、图区（SVG 拓扑 / 桑基）、可选节点清单侧栏；空态（无节点且无错误）“当前没有可展示的数据血缘节点”；**运行态风险节点条**（标题“运行态风险节点”+ 每个风险节点 chip：`名称 · 状态中文`，有状态色）；**图例**：分类（数据源/ODS/DWD/DWS/ADS/API 服务）与状态（运行/推断正常；退化/检查点或 freshness 异常；缺失/stale/失败；低频或空闲支路）。
- 无表格、无表单、无写操作、无确认弹窗。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 首次无节点：骨架占位；刷新时保留旧图，刷新按钮 loading；`aria-busy` |
| 空 | 节点为空：空态文案；`data-state=empty`；汇总与工作区不显示 |
| 错误 | 节点失败：错误条+“重试”，图与汇总隐藏；`data-state=error` |
| 权限不足 | 占位组件“无权访问此数据”；工作区/汇总/风险条隐藏；布局切换与节点清单按钮禁用；聚焦与侧栏被重置；局部恢复不算恢复 |
| 数据陈旧 | 无 stale 概念；节点滞后用节点状态（STALE）表达 |
| 实时断开 | 不适用 |
| 部分失败 | 链路失败：保留节点汇总与风险条，拓扑图无边，显示降级条与“重试链路”；桑基图显示“暂无可展示的依赖链路” |

### 6. 交互与跨页联动
无 URL query、无键盘快捷键（仅图区可聚焦滚动）、无本地持久化（布局模式/缩放/清单展开不记忆）、无跨页跳转。路由切换后滚动重置到顶部（E2E，属 App 壳层行为）。

### 7. 测试揭示的必须行为
> 2026-10-27 为 B5 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。文末「跨域 E2E 行为」中属于本页的条目并入本节，并注明出处。

- **E-L7-01** 节点失败：`error`+`retryable`+告警（`views/DataLineage.test.js`）。
- **E-L7-02** 节点失败后重试成功且为空 → `empty`、`errorCode=null`（同上）。 有意变更 → 09 M77：没有 errorCode 字段：重试读到空节点时显示「当前没有可展示的数据血缘节点」，失败说明消失。
- **E-L7-03** 数字 `0` 为合法 id：拓扑与桑基边一致（同上；`lineageLayout.test.js`）。
- **E-L7-04** 点击 id 为 `0` 的节点后 `selectedNode==='0'`（同上）。
- **E-L7-05** 桑基点击同名节点切换取消聚焦（同上）。 有意变更 → 09 M77：移除桑基图；再次点按已选中的节点（图中或清单中）取消选中。
- **E-L7-06** 桑基图不继承拓扑缩放（`zoom:1`、宽 100%）（同上）。 有意变更 → 09 M77：移除桑基图；拓扑图按自身尺寸缩放（SVG 宽高与 viewBox），不使用 CSS zoom。
- **E-L7-07** 桑基标签宽度随容器收缩（<70），末列标签宽固定 80（同上）。 有意变更 → 09 M77：移除桑基图；节点名称在节点内截断，完整名称在悬停提示与详情中。
- **E-L7-08** 任一接口 401/403（含 `response.status`）→ denied：`data=null`、`retryable=false`、清空节点/链路/聚焦/清单、隐藏工作区与汇总、显示占位（同上）。
- **E-L7-09** 权限拒绝之后一次全成功 → `success`（同上）。
- **E-L7-10** E2E：nodes/links × 业务 403/HTTP 403 全覆盖；denied 时“展开节点清单”禁用、无 a11y 违规（`tests/e2e/data-lineage.spec.js`）。 有意变更 → 09 M77：被拒时节点清单不显示（而非禁用按钮）；nodes / links × 业务 403 / HTTP 403 全覆盖，无障碍审计通过。
- **E-L7-11** E2E：用 503 重试仍保持 denied，且按钮不再 loading（同上）。
- **E-L7-12** E2E：恢复后选中态与侧栏被清除、清单按钮可用、无页面报错（同上）。
- **E-L7-13** 部分刷新不得恢复被拒内容（节点 403 后，节点成功但链路失败仍 denied）（`views/DataLineage.test.js`）。
- **E-L7-14** 较新的 denied 之后，旧请求晚到的成功不得复活（同上）。
- **E-L7-15** 旧请求（成功/失败）不覆盖新结果且不记日志（同上）。
- **E-L7-16** 选中节点在刷新后消失 → 清除聚焦（同上）。
- **E-L7-17** 链路失败：`degraded`、`retryable`、`errorCode='lineage_links_unavailable'`、节点保留、`links=[]`（同上）。 有意变更 → 09 M77：没有 degraded / errorCode：链路失败时显示「血缘链路暂不可用」与「当前仅展示节点运行状态，图中没有链路。」，节点保留，可「重试链路」；曾读到的链路在失败后保留并注明时间。
- **E-L7-18** 链路失败：`loadWarning` 含“仅展示节点运行状态”，记录 `devError('加载数据血缘链路失败:', error)`（同上）。 有意变更 → 09 M77：说明文字保留「仅展示节点运行状态」；不输出控制台日志。
- **E-L7-19** 链路恢复后 `success`（同上）。
- **E-L7-20** 卸载后不提交挂起结果、不记日志（同上）。
- **E-L7-21** 汇总：三节点（RUNNING/DEGRADED/STALE）→ `{total:3, healthy:1, degraded:1, risky:1}`（同上）。 有意变更 → 09 M77：汇总改用后端 `/lineage/summary` 口径（节点、运行、风险、其他与各状态计数），不再由前端重算健康 / 退化 / 风险。
- **E-L7-22** 风险条含“dws_kline_1m · 退化”“WebSocket Push · 数据滞后”（同上）。
- **E-L7-23** 拓扑 SVG 存在且 `role=group`（同上）。 有意变更 → 09 M77：拓扑图是名为「数据血缘拓扑图」的 figure（SVG 内节点为按钮），不再是 role=group。
- **E-L7-24** 节点清单默认收起，展开后 3 个芯片；点击芯片出现选中说明（同上）。
- **E-L7-25** 切换桑基后选中节点边框宽 4；再次点击桑基节点取消说明（同上）。 有意变更 → 09 M77：移除桑基图；选中节点以选中环与上下游高亮表达。
- **E-L7-26** 服务端文本转义：节点名含 `<img …>` 不生成 `img` 元素，tooltip 输出 `&lt;img`（同上）。
- **E-L7-27** 链路端点可混用 id 与 name：`{source:'source-id', target:'ODS Trades'}` → 拓扑边 `source-id → ods-id`，桑基边 `Binance → ODS Trades`（同上）。 有意变更 → 09 M77：混用 id 与 name 仍支持；但名称或 id 同时匹配多个节点时显示「血缘数据有重名节点，无法确定链路端点」并列出名称，不再静默以后者覆盖。
- **E-L7-28** 布局：悬空引用被忽略（`lineageLayout.test.js`）。
- **E-L7-29** 布局：path 字符串如 §3（同上）。 有意变更 → 09 M77：新布局：列按层，列内按邻居重心排序，链路为源右缘到目标左缘的三次贝塞尔，同列或回指从右缘出入；不再复刻基线的路径字符串与底部导轨。
- **E-L7-30** 布局：桑基深度按依赖而非 layer（`job→topic` 得 depth `[0,1]`），孤立节点计数（同上）。 有意变更 → 09 M77：移除桑基图（深度按依赖计算的结构图）；拓扑图列按后端 layer，列内顺序按依赖重心。
- **E-L7-31** 布局：出现回边 → `cyclic=true`（同上）。 有意变更 → 09 M77：移除桑基图；含环的链路照常绘制（回指链路从右缘出入），不再因环停止绘制。
- **E-L7-32** E2E T01：加载即调用 nodes 与 links（`tests/e2e/data-lineage.spec.js`）。
- **E-L7-33** E2E T02/T03：拓扑 SVG 可见，节点“Binance/OKX”可见（同上）。
- **E-L7-34** E2E T04/T05：拓扑与桑基互相切换（桑基为 canvas）（同上）。 有意变更 → 09 M77：没有拓扑 / 桑基切换；选中节点即显示其整条上下游与详情。
- **E-L7-35** E2E T06：双 500 → `data-state=error`、无 SVG，点“重试”后 `success`（同上）。 有意变更 → 09 M77：没有 data-state：节点与链路都失败时显示可重试的「血缘节点读取失败」，重试成功后显示拓扑。
- **E-L7-36** 暗色主题：`.summary-card` 背景等于 `--color-bg-elevated`；图中 `path[marker-end]`、`.topology-node` 数量>0，画布宽高>0（`governance-workbenches-theme.spec.js`）。 有意变更 → 09 M77：没有 .summary-card / .topology-node：暗色主题下「链路拓扑」面板位于抬升表面；图中节点（foreignObject）与带箭头的链路数量与数据一致，画布宽高大于 0。
- **E-L7-37** 可访问性：数据血缘页亮/暗主题通过 WCAG A/AA 自动审计（tests/e2e/accessibility.spec.js:72-86）。（自 A 清单 A-W7-49 移入）
- **E-L7-38** 角色规则：`data-lineage` 无角色要求（router/index.test.js:46-73）。（自 A 清单 A-S7-28 移入，经交易对管理 §7 拆出）

### 8. Vue 实现中的缺陷与坏味道
- L1：状态汇总在前后端各算一遍且口径不同——后端 `runningCount` 不含 IDLE，前端 `healthy` 含 IDLE；后端 `riskCount` 含 DEGRADED，前端把 DEGRADED/STARTING 单列；`UNKNOWN/UNOBSERVED` 不属于任一类使得三类之和 ≠ 总数；`/lineage/summary` 未被使用。
- L2：`dws` 分类色与风险状态色同为 `color-down`，在色盲/暗色下易混；非 {source,ods,dwd,dws,ads,api} 的分类（后端另有 collector/mq/processor/storage 等）统一回退为警示色，图例未覆盖这些分类。
- L3：引用表以 name 覆盖 id（name 与他节点 id 冲突时静默错连）；重名节点在桑基图中合并；跨层边的导轨用同一条 Y 轴底部线，边多时与节点清单/说明条垂直占用增长（`height` 随绕行边线性增加）且不同边导轨可能重叠；布局无交叉最小化，列内顺序依赖后端输出顺序。
- L4：桑基图“等权”不反映流量，容易被误读为吞吐图；节点 `throughputPerSecond/lagSeconds` 后端已提供却未展示；节点仅 hover 才能看到 `reason/lastSeen`，没有详情面板。
- L5：无轮询/无自动刷新——血缘页代表“运行态”，却不会自行更新；失败时清空节点（无 stale 保留）；`loadWarning` 与 `loadError` 同时只有一个，`fetchLineage` 对双失败重复 `devError` 日志。
- L6：`aria` 与键盘：拓扑节点为 `foreignObject` 内的按钮，视口 `tabindex=0`，但 SVG 内部边无可访问描述（仅 `<title>`）。
- L7：`zoom` CSS 属性用于缩放（非标准属性，Firefox 历史上不支持），应使用 transform 或 SVG viewBox。

### 9. 重设计机会（建议）
- 以“风险优先”重排信息架构：先给出受影响链路（从故障节点沿上下游高亮的影响面）和最老的滞后节点，再展示全图；点击节点打开详情抽屉（状态原因、最近活动、吞吐、滞后、关联表/Topic/作业）。
- 采用可折叠的分层泳道 + 迷你导航，支持按层/状态/分类筛选与搜索；边上标注协议（后端已提供 `protocol`）。
- 增加自动刷新与“数据新鲜度”提示，并把桑基图改为按真实吞吐加权或移除，避免误导。
- 统一前后端状态口径（直接使用后端 summary 并展示 statusCounts）；为状态色使用独立于涨跌色的色板并配图例/图标。
- 对比两个时间点的血缘状态变化（谁变红、谁恢复），作为值班交接视图。


## 跨域 E2E 行为（governance / execution 主题规格）

> 2026-10-27：以下条目中属于质量隔离台、交易对管理、存储治理、数据血缘的部分已编号并入各页第 7 节（E-Q7、E-Y7、E-G7、E-L7）；套利部分见 E-A7。本节保留原文作出处。

- `tests/e2e/governance-workbenches-theme.spec.js`：
  - symbol-management 权限拒绝：触发“查询”、恢复用“重新检查权限”；拒绝时新增类操作按钮隐藏；期间写请求必须为空。
  - storage-governance 权限拒绝：触发与恢复用“刷新”；拒绝时“执行清理”禁用；写请求为空。
  - 候选池刷新清空选择并带 aria-busy / data-state；交易对表格在 640/768/1024/1280px 下可键盘滚动。
  - 暗色主题：`.risk-metric`、`.summary-card` 背景为 `--color-bg-elevated`；路由切换后 scrollTop 重置；血缘图 `path[marker-end]`、`.topology-node` 数量>0。
- `tests/e2e/execution-workbenches-theme.spec.js`：
  - 会话角色为 ROLE_USER 时 DQ “人工接管”按钮仍可见，说明写操作未做角色门控（缺陷，见 DQ §8）。
  - DQ 的 `/api/analysis/dq/quarantine` 或 `/api/monitor/dq/autonomy` 业务或 HTTP 403：`.stats-bar`、`.el-table`、`.filter-form` 消失，恢复后重现。
  - 空快照后刷新失败 → stale，提示“实时事件不代表汇总已更新”“可疑数据刷新失败，保留上次快照”；可疑数据 403 仅局部隔离（“无权读取跨源可疑数据”），主页面保持 empty 且“人工接管”可见。
  - 套利：草稿窗口 72 不影响刷新（仍发 recentHours=24，点“查询”后才生效）；离线后 stale“刷新失败，保留上次快照”；拒绝时隐藏 `.stats-bar`、`.table-card`、`.top-panels`；恢复后请求 recentHours=72；`.route-chip` 背景为 `--color-bg-card`。
- `tests/e2e/data-lineage.spec.js`：见数据血缘 §7。

## 覆盖自检

已读（相对 crypto-frontend/src，除注明外）：
- 套利：`features/arbitrage/ArbitrageWorkbenchWorkspace.vue`、`arbitrageCost.js`(+test)、`views/ArbitrageWorkbench.test.js`、`api/arbitrage.js`、`contracts/arbitrage.js`。
- DQ：`features/dq/DqQuarantineWorkbenchWorkspace.vue`（CSS 仅 grep 局部）、`views/DqQuarantineWorkbench.test.js`、`api/dqResponse.test.js`、`api/analysis.js` 与 `api/monitor.js` 的 DQ 函数、`contracts/analysis.js`(`parseDqResponse`)、`contracts/monitor.js`(`parseDqSuspectResponse`)。
- 交易对：`features/symbol-management/SymbolManagementWorkspace.vue`(+test)、`api/symbolConfig.js`、`contracts/symbolConfig.js`、`contracts/symbolConfig.test.js`（仅读开头部分，其余未读，理由：契约断言与 contracts 源码重复）。
- 存储：`features/storage-governance/StorageGovernanceWorkspace.vue`、`views/StorageGovernance.test.js`、`api/storageAdmin.js`(+test、+Response.test)、`contracts/storageAdmin.js`、`utils/storageRisk.js`(+test)。
- 血缘：`features/data-lineage/DataLineageWorkspace.vue`（样式块仅 grep）、`lineageLayout.js`(+test)、`contracts/dataLineage.js`、`api/dataLineage.js`、`views/DataLineage.test.js`。
- 共享：`utils/websocket.js`、`utils/dataState.js`、`utils/formatters.js`、`router/index.js`、`components/RealtimeStatusCard.vue`、`components/LoadErrorPlaceholder.vue`（部分）、`assets/styles/chartTheme.js`（部分）。
- E2E（crypto-frontend/tests/e2e）：`governance-workbenches-theme.spec.js`、`execution-workbenches-theme.spec.js`、`data-lineage.spec.js`。
- 后端（crypto-api-service 等）：ArbitrageController、AlertServiceImpl.toArbitrageWorkbenchItem、ArbitrageCostModel、ArbitrageAnalysisFunction、WebSocketPushService、KafkaConsumerService、MonitorController、AnalysisAdvancedController、DqIncidentMonitorService、DqAutonomyMonitorService、DqIncidentRealtimePayloads、DqReasonCode、SecurityConfig、SymbolConfigController、AdminSymbolController、SymbolConfigService、AdminStorageController、StorageGovernanceService、DataLineageController、RuntimeLineageService。

未完整读取：各 Workspace 的 CSS/style 块（只做关键令牌 grep，属视觉不属业务契约）；`contracts/symbolConfig.test.js` 后半。

## 2026-11-30 DQ 关联契约补充（M119）

事件证据 UNKNOWN/STARTING 且已有自动措施时，显示“证据待核对，已有处置保留至到期”及后端给出的绝对到期时间；事件已确认也不能将未知当恢复。无生效措施时显示状态未知。人工接管、采集执行失败优先级保留。措施的执行和到期由后端负责，前端不自行续期或清除措施；领域和页面行为由既有测试补充验证。

## 2026-12-01 DQ 分项期限合同（D29、D30、M120）

补充 E-Q7-04/05/08/42/43：执行事实来自 protocolVersion=2 的完整 measures 快照，各项含 kind、exchange、suppressedSymbols、issuedAt、expireAt。数组整体替换，空数组清除；只有元数据的推送不改变措施，不再把零散 active/action 与旧字段拼成新计划。缺字段、非法类型或损坏叶子拒绝整次更新，不能过滤后表示解除。与后端协调升级；旧实验数据不承诺兼容迁移。

隔离台逐项展示作用域和原始绝对期限，不能将父级最大到期时间套用于所有措施。压力已确认但目标查询缺失或为空也显示证据待核对；既有目标措施不延长，新确认的全局降载独立计时。页面时钟超过期限后提示等待执行核对，不自行宣布恢复。人工接管仍优先；已过期的接管不继续描述为生效。人工纯降载可不列交易对，降载与暂停组合中的降载均作用于全局；空交易所抑制各源的既有能力保留。

审计同时保留 previousMeasures 与 measures 的各自发出/到期时间；混合范围按各项说明。启用外部 DQ 的采集器先读取控制，读取失败/损坏时暂缓采集并自动重试，页面不据单独的进程在线状态判定执行成功。验收状态以后端整体收尾 12 的当前证据为准。

M121 补充：HTTP 与 STOMP 的送达时间不能证明服务器状态新旧。完整措施快照按 evaluatedAt 拒绝明确较旧的观察；updatedAt 是当前措施发出时间，合法到期变化时可下降。纯元数据补丁不冒充完整执行快照。自治核对保留被观察的逐项措施及评估时间；计划变更、期限已过或核对读取失败时，旧 PASS 不再作为本次执行确认。上述时间戳不是持久修订号，不据此声称全部读写并发已获解决。

M122 补充：人工写入后的旧控制缓存与旧自治 PASS 不能认证本次意图。工作台和自治均须开始于本次写完成之后，成功或失败后都重新核对；先前在途读取不因后来返回就获得资格。本地观察序号只用于浏览器内请求/写入排序，不是服务端修订号。活跃人工意图与计划来源、逐项作用域/目标/期限一致后才显示已执行；明确释放与仍在执行的人工计划不一致时保持待核对。接口返回 503 时请求可能已部分生效，不自动重复提交，不用旧 PASS 宣称本次成功。

## 2026-12-07 变更记录

| 原行为 | 新行为 | 原因与依据 |
|---|---|---|
| 未选节点也显示详情栏，拓扑只能在原位缩放；最新作业在库表用量右侧 | 初始拓扑独占一行，选中后才显示详情，可全屏查看并保留选择；最新作业在库表用量下方横向展示 | 2026-12-07 浏览器标记 9–12 |
