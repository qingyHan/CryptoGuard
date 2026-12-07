# 领域清单 D：分析与执行（Analysis / Strategies / Backtest / PaperTrading）

> 范围：`/analysis`、`/strategies`、`/backtest`、`/paper-trading` 四个路由。路径相对 `crypto-frontend/src`（除非标明 `tests/` 或后端路径）。
> 通用前提（来自 `utils/request.js:82-97`、`utils/datetime.js`，非本域文件但本域全部依赖）：
> - HTTP 拦截器返回**整个信封** `{code,message,data}`（`request.js:84-97`）；`code !== 200` 默认 reject 并 toast，`BUSINESS_EMPTY_CODES/SILENT_BUSINESS_CODES` 内的 code 原样返回不抛错（`request.js:85-89`）；`errorFeedback:'inline'` 时不弹全局 toast（`request.js:90,165`）。各 API 调用方自行 `.data` 解包。
> - 时间解析（`utils/datetime.js:18-69`）：无时区的 `YYYY-MM-DD HH:mm[:ss]` 字符串按 **UTC** 解释；数组 `[y,M,d,h,m,s,nanos]` 按 UTC；数字 >1e12 视为毫秒、1e9~1e12 视为秒；展示一律用**浏览器本地时区**，格式 `YYYY-MM-DD HH:mm[:ss]`（`datetime.js:71-87`）。
> - `formatNumber(val,digits=2)` 默认 2 位小数千分位，非有限数返回 `--`（`utils/formatters.js:70-77`）；`formatPrice` 默认 2 位（`formatters.js:29-36`）。
> - 四个路由 `meta` 均无 `roles`（`router/index.js:123-177`），即所有已登录用户可进；真实权限以后端为准（`router/index.js:60`）。
> - 导航分组：策略配置/策略回测/模拟盘属“验证”，深度分析属“调查”（`router/index.js:123-177`）。

---

## 深度分析（/analysis，route name `Analysis`）

### 1. 定位
面向研究/风控分析员的“单币种综合研判台”：把数据管道体征、数据质量(DQ)、实时风控决策、综合报告（趋势/情绪/波动率）、多周期共振、链上交易所流向、技术指标、支撑压力/相关性/异常检测/多币种走势对比、模型信号与漂移、信号后验评估与模型治理、回测归因全部聚合在一页（`features/analysis/AnalysisWorkspace.vue:52-211`）。页面是**只读研判台**，除“加载回测归因”外没有任何写操作。
访问控制：路由无 roles（`router/index.js:135-145`）；后端 `/api/analysis/**` 的权限以后端为准。`Analysis.vue` 仅包一层 `AnalysisWorkspace`（`views/Analysis.vue:1-7`）。页头标题“深度分析”来自路由 meta（`router/index.js:139`；e2e 断言标题 heading，`tests/e2e/analysis-theme.spec.js:76`）。

### 2. 数据来源
状态与请求编排集中在 `composables/useAnalysisWorkbench.js`。四个独立“批次”（均 `Promise.allSettled`，部分失败互不拖累）：

| 批次 / 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| 主批-综合报告 `getComprehensiveReport` | GET `/analysis/report/{symbol}` | symbol | 挂载、换币、换时框、点刷新、60s 静默轮询 | 60s（silent）`useAnalysisWorkbench.js:828-835` | 信封`.data`→ `trend{direction,strength,currentPrice,ma20,priceChange,changePercent}`、`indicators{rsi,macd{dif,dea,macd,histogram,signal},bollinger{upper,middle,lower},kdj{k,d,j}}`、`levels{support,resistance,supportLevels,resistanceLevels,currentPrice}`、`sentiment{sentiment,score,signal,drivers[]}`、`volatility{currentVolatility,averageVolatility}`、`anomalies{method,windowMinutes,totalAnomalies,priceAnomalies[],volumeAnomalies[]}`、`generatedAt`（`:312-363`）。**主批失败会抛出**（其余三项仅 devWarn）`:568-572` |
| 主批-模型信号 `getModelSignals` | GET `/analysis/model/signals` | symbol, model='', limit=120, timeframe=当前时框 | 同上 | 同上(60s) | `.items`（也兼容`.signals`）→ 信号表（`:574-578`；`api/analysis.js:162-168` 经 `parseModelAnalysisEnvelope` 校验） |
| 主批-多周期共振 `getTimeframeConfluence` | GET `/analysis/timeframe/confluence` | symbol | 同上 | 同上(60s) | `symbol,status,signal,dominantDirection,confidence,availableCount,expectedCount,riskFlags,timeframes[]`（`:521-532`） |
| 主批-实时风控决策 `getRiskDecision` | GET `/analysis/risk/decision` | symbol（`accountEquity/riskPct` 参数 API 支持，页面**未传**，用服务端配置） | 同上 | 同上(60s) | `symbol,decisionStatus,riskLevel,action,side,confidence,reasons,riskProfile,position,orderIntent`（`:534-546`）；**面板还读取 `portfolioRisk/preTradeGate/riskConfig/accountSnapshot`，但 workbench 不转存，见缺陷 B3** |
| 治理批 `getCorrelationAnalysis(symbols,24)` | GET `/analysis/correlation` | symbols=逗号拼接全部 store symbols，hours=24；仅 `symbols.length>=2` 才请求（`:594-596`） | 挂载、换币、换时框、点刷新 | 180s `:837-839` | `.data.matrix`（二维数组，行列顺序=请求顺序；`:365-372`）。后端另返回 `symbols`（base 资产名）前端未用 |
| 治理批 `getQualityReport({limit:120})` | GET `/analysis/quality-report` | limit=120 | 同上 | 180s | `avgDqScore,avgMissingRate,avgOutlierRate,avgCoverage,avgSourceCoverage,latestSourceHealth{global_coverage,degraded_symbols,healthy_symbols,active_symbols,status}(蛇形/驼峰皆可),quarantineSummary{quarantined_last_24h,total_quarantined,affected_symbols,latest_quarantined_at},quarantineReasons[0].reason_code,incident{status,severity,statusReason,recentQuarantinedEvents},remediation{active,action,exchange,forceLoadShedding,suppressedSymbolCount,reason},remediationHistory[],manualOverride{active,action,exchange,operator,ticketId,note},acknowledgement{active,operator,ticketId,note,incidentStatus},dqTrend[],sourceTrend[]`（`:374-447`），趋势数组**反转**后存入（`:445-446`） |
| 治理批 `getPipelineStatus` | GET `/monitor/pipeline` | — | 同上 | 180s | `status,kafka{status,messagesReceived,consumerLag|lag},flink{status,recordsProcessed},clickhouse{status,recordsWritten,writesPerSecond,lastWriteTime}`（`:449-465`） |
| 治理批 `getOnChainExchangeFlow(symbol,{recentHours:72,limit:24})` | GET `/analysis/onchain/exchange-flow` | symbol, recentHours=72, limit=24 | 同上 | 180s | 仅转存 `summary,items,recentHours,evidenceSource,symbol`（`:548-558`）；**丢弃了后端返回的 `labelCoverage`、`evidenceScore`，见缺陷 B1** |
| 慢批 `getModelDrift(symbol)` | GET `/analysis/model/drift` | symbol, model='', limit=48 | 同上 | 300s `:841-843` | `.items`（兼容`.drifts`）（`:643-647`） |
| 慢批 `getModelOutcomes(symbol)` | GET `/analysis/model/outcomes` | symbol, model='', horizonMinutes=undefined(不传), limit=120 | 同上 | 300s | `items[]` 与汇总 `hitCount,missCount,neutralCount,hitRate,avgReturnBps,avgAlignedReturnBps,avgMaxAdverseExcursionBps,horizonMinutes,pathType,sampleCount,observedOutcomeCount,outcomeCoverage,syntheticExposure,metricScope,provenance`（`:467-485`） |
| 慢批 `getModelOutcomeScorecard(symbol)` | GET `/analysis/model/scorecard` | symbol, model='', recentHours=72, limit=12 | 同上 | 300s | `items[]`(对比评分卡)、`activeItems[]`(线上生效评分卡)、`recommendation{status,recommendedModel,reason}`、`gate{gateStatus,gateAction,selectedModel,recommendedModel,switchAllowed}`、`gateHistory[]`（`:490-505`） |
| 慢批 `getModelGovernance(symbol,72)` | GET `/analysis/model/governance` | symbol, recentHours=72（后端夹到[24, 720]） | 同上 | 300s | `governance`（含 `decision{status,action,...}`）、`physicalRegistry{physicalRegistryEnabled,ready,status,entries[],audits[],reasons[],evaluatedAt}`（`:507-519`） |
| 慢批 `getKpiReport({...})`（`api/cognition`，不在本域） | 见 cognition 域 | symbol, decisionQualityOutcomeHorizonMinutes=时框→分钟, decisionQualityLookbackHours=72, decisionQualityWindowAnchor='DECISION_TRIGGER_TS_MS', paperTradingInterval=时框 | 同上 | 300s | 经 `applyDecisionFeedbackKpiPayload` 归一化（见 §3.12）（`:634-640,667-671`） |
| 价格对比 `getKlineData(symbol,'1m',{limit:480})`（`api/market`，不在本域）×N | 见 market 域 | 每个已选对比币种一次 | 挂载、勾选变化(watch)、换币/刷新(含 includeCompare)、120s 轮询 | 120s `:845-847` | `res.dataState` 或 `res.data[]`；每点 `close|closePrice`、`openTime|time` |
| 回测归因 `getBacktestAttribution(runId)` | GET `/analysis/attribution/{runId}` | runId（用户输入） | 点“加载归因” | 无 | `.data`：`runId,totalReturn,maxDrawdown,sharpeRatio,tradeCount,winningTrades,losingTrades,grossProfit,grossLoss,avgProfit,avgLoss,winRate,profitFactor,totalFees,totalSlippage,pnlStats{min,max,p50,p90},profitBySignal[{signal,count,profit,winRate}]`（后端 `AnalysisAdvancedController.java:109-166`） |

`api/analysis.js` 里**页面未使用**的接口（新实现无需承接，除非新增功能）：`getTrendAnalysis`(/analysis/trend/{symbol}?period=60)、`getTechnicalIndicators`、`detectAnomalies`(/analysis/anomaly/{symbol}?window=30)、`getSupportResistanceLevels`、`getMarketSentiment`、`batchGetMarketOverview`、`getVolatilityAnalysis`、`getFactorAnalysis`、`approveModelArtifact/promoteModelArtifact/rollbackModelArtifact`（POST `/analysis/model/registry/{approve|promote|rollback}`，payload `{role,modelName,modelVersion,reason}`，操作人由服务端认证上下文决定，`api/analysis.js:236-266`）、`getDqQuarantine/acknowledgeDqIncident/applyManualDqOverride/releaseManualDqOverride/getDqAutonomyStatus`（仅 DQ 隔离台使用，`features/dq/DqQuarantineWorkbenchWorkspace.vue`）。`getRecentBacktestRuns` 被回测历史面板使用（见回测域）。

实时：本页**无 STOMP/WebSocket 订阅**，纯 REST 轮询。

轮询节奏汇总（`useAnalysisWorkbench.js:828-847`）：主批 60s（`silent:true`，不置 loading、不改 loadError 为错误，仅在成功时清错误）；治理批 180s；慢模型批 300s；价格对比 120s。各定时器独立，卸载时全部清除并置 `disposed=true`、递增 `compareGeneration`（`:850-857`）。

### 3. 业务规则与派生逻辑

**3.1 页面级状态机**（`useAnalysisWorkbench.js:49-65`，`AnalysisWorkspace.vue:1-5,41-51`）
- `initialLoading` 在首次 `loadAnalysisData` 完成（含失败）后置 false（`:819-826`）。`analysisDataState`：initialLoading→loading；`loadError` 为真→error（errorCode `analysis_data_unavailable`，retryable）；`marketStore.symbols.length>0`→success；否则 empty。页面根节点暴露 `data-state` 与 `aria-busy`。
- 展示分支：初次加载→图表骨架(rows=8)；`loadError`→错误占位（重试=重新 `loadAnalysisData`）；`!initialLoading && !loadError && symbols 为空`→空态“尚未配置可分析的交易对”，动作按钮“重新加载交易对”（实际也是调用 `loadAnalysisData`）。
- **只有“综合报告”失败才算页面错误**：`loadPrimaryAnalysisData` 里 report 失败 throw，其余（信号/共振/风控）失败仅 devWarn 并保持旧值（`:568-590`）。非 silent 时 `loadError = error.message || '分析数据加载失败'`；silent 轮询失败不置错、成功则清错（`:708-712`）。

**3.2 系统状态标签**（页头）`systemStatus`（`:256-262`）：`pipelineSnapshot.overallStatus ∈ {HEALTHY,RUNNING}`(大小写不敏感) **且** `dqStats.avgScore >= 0.75` **且** `sourceHealth.globalCoverage >= 0.67` → `healthy`，标签“数据正常”(success)；否则“数据延迟”(warning)（`AnalysisWorkspace.vue:7-13`）。注意：初始值（管道 STARTING，分数 0）会显示“数据延迟”。

**3.3 状态标签口径**（`:264-299`）：`HEALTHY|RUNNING`→success；`DEGRADED|WARNING`→warning；`ERROR|FAILED`→danger；其他→info。文案：HEALTHY 健康、RUNNING 运行中、DEGRADED 降级、WARNING 告警、ERROR 异常、FAILED 失败、STARTING 启动中，其余原样或“未知”。
**管道“最近写入”**：`formatAgeSeconds(ts)`=`max(now-ts,0)/1000` 四舍五入 + `s`，ts 为空/0 显示 `-`（`:301-305`）；`ClickHouse writesPerSecond` 展示 `toFixed(2)/s`（`AnalysisWorkspace.vue:96-100`）。Kafka/Flink/ClickHouse 的数量使用 `formatNumber`（默认 2 位小数，计数会显示成 `12,345.00`，属格式缺陷 B9）。

**3.4 综合报告归一化** `applyComprehensiveReport`（`:312-363`）
- 当前价 `current = trend.currentPrice || levels.currentPrice || 旧值 || 0`。
- 趋势：`direction = trend.direction ?? trend.trend ?? ''`（后端返回中文 `上涨/下跌/震荡`，`AnalysisService.java:36-38`）；`strength = trend.strength ?? 50`（后端：均线多头/空头排列=75，否则=40，`AnalysisService.java:84-97`）；`priceChange = (currentPrice - ma20)/ma20`（小数，展示×100），缺 ma20 时取 `trend.priceChange || trend.changePercent || 0`。
- 指标：`rsi = rsi ?? RSI ?? 50`；`macd = {...macd, histogram: macd.histogram ?? macd.macd ?? 0}`（后端 macd 键为 `dif/dea/macd/signal`，**柱 = macd.macd**）；`bollinger`/`kdj` 兼容大小写别名。
- 价位：`support = levels.supportLevels ?? (levels.support!=null ? [levels.support] : [])`，resistance 同理。**后端实际返回标量 `support/support2/resistance/resistance2` 与 `pivotPoint`（经典枢轴：PP=(H+L+C)/3，S1=2PP-H，S2=PP-(H-L)，R1=2PP-L，R2=PP+(H-L)，窗口 24h，`AnalysisService.java:293-341`），前端只取 S1/R1，S2/R2 丢失**（B4）。
- 情绪：`sentiment = sentiment.sentiment ?? 'NEUTRAL'`；`score = score ?? sentimentScore ?? round(sentiment.rsi ?? indicators.rsi ?? 50)`；`signal`、`drivers[]` 透传。后端标签为中文：score≥75“极度贪婪”、≥60“乐观”、≤25“极度恐慌”、≤40“悲观”，其余“中性”；驱动因子 5 项权重 RSI25%/MACD25%/趋势20%/波动率15%/动量15%，`contribution=权重×子分`，子分：RSI原值，MACD BUY80/SELL20/否则50，趋势 上涨80/下跌20/否则50，波动率 `clamp(50-vol%*10,0,100)`，动量 `clamp(50+momentum*5,0,100)`（`AnalysisService.java:515-575`）。
- 波动率：`current = currentVolatility ?? volatility ?? 0`，`average = averageVolatility ?? average ?? 0`（小数，展示×100%）。
- 异常：`method` 默认 `EWMA/CUSUM`，`windowMinutes/totalAnomalies/priceAnomalies/volumeAnomalies`（后端 EWMA 价格异常阈值 4σ，`AnalysisService.java:212-285`）。
- `lastUpdateTime = parseDateTime(generatedAt) || new Date()`。
- 默认（无数据）值：trend `{direction:'',strength:'',priceChange:0}`；sentiment `{sentiment:'',score:0,signal:'',drivers:[]}`；indicators `{rsi:0,macd:{},bollinger:{},kdj:{}}`。

**3.5 技术指标面板口径**（`TechnicalIndicatorsPanel.vue:130-165`）
- RSI(14)：`>70` 超买(danger/红)，`<30` 超卖(success/绿)，其余中性(warning)；非有限值“暂无数据”(info)。进度条百分比 `min(rsi||0,100)`，色同上（超买用 `--color-down`、超卖用 `--color-up`，涨跌色约定：up=绿/涨）。刻度提示“超卖 <30 / 超买 >70”。
- MACD：柱 `histogram ?? macd ?? 0`，`>0` 标“多头”(success) 否则“空头”(danger)；展示 DIF、DEA、柱三个数。
- 布林带(20)：`upper` 为假值→“加载中”(info)；`price >= upper`→“触及上轨”(danger)；`price <= lower`→“触及下轨”(success)；否则“区间内”(warning)。展示上/中/下轨价（`formatPrice`）。后端样本<20 时返回 0 的占位（`AnalysisService.java:167-174`），此时显示“加载中”。
- KDJ(9,3,3)：`j==null`→暂无数据；`j>80`→超买区(danger)；`j<20`→超卖区(success)；否则 `k>d`→金叉(success) 否则死叉(danger)。J 值着色同阈值。
- 后端各指标的样本下限：MACD≥34 根、布林≥20、KDJ≥9，不足返回占位（MACD 0、KDJ 50/50/50）（`AnalysisService.java:139-191`）。

**3.6 综合报告卡**（`AnalysisReportCard.vue`）
- 趋势：`UP|上涨`→“上涨趋势”(success)；`DOWN|下跌`→“下跌趋势”(danger)；`SIDEWAYS|震荡`→“横盘震荡”；其他显示原值或“分析中...”，色 warning。图标仅在 `direction==='UP'/'DOWN'` 时为上/下箭头，**中文方向值永远显示“减号”图标**（B5）。副文本“强度: {strength||'-'} | 变化: {priceChange×100 保留2位}%”。
- 情绪：`BULLISH|乐观|看涨`→“看涨 ↑”(success)；`BEARISH|悲观|看跌`→“看跌 ↓”(danger)；`NEUTRAL|中性`→“中性 →”；其他（含后端会产出的“极度贪婪/极度恐慌”）显示原文且为 warning 色（B6）。副文本“情绪指数: {score ?? '-'} / 100”。
- 波动率：`(v×100).toFixed(2)%`，0/空显示 `0.00%`；“历史平均”同口径；`current > average`→“偏高”(warning) 否则“正常”(success)。
- 更新时间用本地时间 `YYYY-MM-DD HH:mm:ss`。

**3.7 情绪驱动因子面板**（`SentimentDriversPanel.vue`）
- 分数默认 50；标签默认“中性”；信号文案默认“等待突破”。环形仪表盘角度=`clamp(score,0,100)/100×360°`，颜色：`>=60` 涨色、`<=40` 跌色、其余警示色；分数徽标 `>=60` success、`<=40` danger、否则 warning；情绪徽标：`乐观|极度贪婪`→success，`悲观|极度恐慌`→danger，否则 warning。
- 驱动因子条：条宽 = `contribution / max(所有contribution, 1) × 100%`；方向色 BULLISH 涨色 / BEARISH 跌色 / 其他中性色；数值 `toFixed(1)`；方向图标 ▲▼●。无驱动因子→空态文案“当前窗口尚未识别出有效情绪驱动因子，请调整交易对或稍后刷新”。
- 驱动因子行 key 为 `name`（后端名称：RSI/MACD/趋势/波动率/动量）。

**3.8 多周期共振面板**（`MultiTimeframeConfluencePanel.vue`；后端 `AnalysisService.java:357-440,604-630`）
- 期望周期固定 `1m,5m,15m,1h`（前端 `expectedCount` 缺省 4）；每周期方向 BULLISH/BEARISH/NEUTRAL，权重加权：`alignmentScore=(bullishWeight-bearishWeight)/availableWeight`，`confidence=min(100,|alignmentScore|×100)`；`dominantDirection`：`>=0.15` BULLISH，`<=-0.15` BEARISH，否则 NEUTRAL；`status`：可用周期<2→INSUFFICIENT_DATA；1m 与 15m/1h 方向相反→DIVERGENCE；多空权重同时>0→CONFLICT；confidence≥70→STRONG_CONFLUENCE；≥45→CONFLUENCE；否则 MIXED。riskFlags：`{tf}:OVERBOUGHT`(RSI≥70)、`{tf}:OVERSOLD`(RSI≤30)、`MISSING_TIMEFRAMES=...`、`SHORT_TERM_DIVERGENCE`、`LOW_CONFIDENCE`(可用≥2 且 confidence<45)。
- 前端文案：STRONG_CONFLUENCE 强共振、CONFLUENCE 共振、DIVERGENCE 背离、CONFLICT 冲突、MIXED 混合、INSUFFICIENT_DATA 数据不足，其他原样；徽标色：强共振/共振 success，背离/冲突 warning，其余 info。信号徽标：BUY success、SELL danger、其余 info（默认 HOLD）。方向：偏多/偏空/中性。置信度进度条 `clamp(confidence,0,100)`，色阈值 ≥70 success、≥45 品牌色、否则 warning。“覆盖 available/expected”。每周期卡展示 RSI(2位)、MACD(4位)、强度(1位)，缺失显示 `-`。riskFlags 以 warning 徽标原样列出（含 `MISSING_TIMEFRAMES=...` 技术字符串，未本地化）。

**3.9 实时风控决策面板**（`RiskDecisionPanel.vue`）
- 状态：READY 可执行(success)、WATCH_ONLY 观察(warning)、BLOCKED 阻断(danger)；风险级别：LOW 低风险(success)、MEDIUM 中风险(warning)、HIGH 高风险/CRITICAL 高危(danger)、UNKNOWN 未知(info)；执行意图：OPEN_LONG 开多、OPEN_SHORT 开空、NO_TRADE 不交易；方向：LONG/SHORT/FLAT 原样。
- 置信度 `clamp(confidence,0,100)`，色阈值同共振面板。
- 订单意图：`positionNotional`(建议名义本金,$2位)、`positionSize`(数量，≤0显示`-`，最多8位小数)、`maxLossAmount`、`profile.riskPct`(风险预算，直接 `toFixed(2)%`，**后端值已是百分数**，测试数据 riskPct=1)；价格梯：止损 `stopLossPrice`、入场 `entryPrice`、止盈 `takeProfitPrice`（≤0 显示`-`，最多8位小数）。
- 档案：`accountEquity`、`stopDistanceBps`(`toFixed(0) bps`)、`rewardRiskRatio`(>0 显示 `1:x.x`，否则`-`)、`maxNotional`。
- 配置：`riskConfig.configVersion`(缺省`risk-default`)、`riskConfig.source`(缺省`DEFAULTS`)、`accountSnapshot.provider || riskConfig.accountProvider`(缺省`CONFIG_FALLBACK`)、`accountSnapshot.available`→“已接入/未接入”。
- 预交易门禁 `preTradeGate.status`：PASS 通过(success)、WARN 警告(warning)、BLOCK 阻断(danger)，缺省 PASS；组合 `portfolioRisk.projectedExposurePct`(%)、`valueAtRisk95`(VaR 95，$)、`expectedShortfall95`(ES 95，$)。
- `reasons[]` 以 warning 徽标逐条原样展示。

**3.10 链上交易所流向面板**（`OnChainExchangeFlowPanel.vue`）
- 字段同时兼容蛇形与驼峰（`netflow_usd|netflowUsd` 等）。顶部徽标：状态 `summary.status || flow.status || 'NO_DATA'`（READY success、QUERY_FAILED danger，其余 info；后端禁用时 `DISABLED`）、证据等级 `evidenceScore.grade || 'NO_EVIDENCE'`（STRONG success、MODERATE warning、WEAK danger、其余 info）、`{recentHours||72}h`。
- 指标：净流向 USD、流入/流出、巨鲸转账数（`whale_count`，zh-CN 千分位）、最新信号(`latest_signal`，缺省`NO_DATA`)、标签覆盖(`labelCoverage.label_coverage` ×100 保留1位%)、证据评分(`evidenceScore.score`，≤0/非有限显示`-`，否则2位)。
- 金额格式 `formatUsd`：带符号，`>=1e6`→`$x.xxM`，`>=1e3`→`$x.xxK`，否则`$x.xx`。
- **净流向着色是反向的**：净流入交易所（>0，卖压）用 `negative` 样式（跌色），净流出（<0）用 `positive`（涨色）（`:144-149`）；信号徽标：含 `OUTFLOW`→success，含 `INFLOW`→warning，其余 info。
- 明细表只取前 12 行（见 §4）。空态文案：“当前观察窗口未形成链上流向证据，可扩大时间范围后刷新”。

**3.11 支撑压力 / 相关性 / 异常 / 价格对比**（`AnalysisMarketContextSection.vue`）
- 价位项：元素可为数字或对象 `{price,strength}`；强度进度条=`Number(strength||70)`（数字价位固定 70），文案=对象 `strength||'强'`、数字价位固定“强”。展示“当前价格 $…”。（后端并无 strength，见 B4。）
- 相关性矩阵：列头与行头 = `symbols` 去掉 `-USDT` 后缀；单元格 `toFixed(2)`，空/NaN 显示`-`；着色分级 `>=0.8` 高、`>=0.5` 中、其余低（按 `val>=` 比较，**负相关全部归为“低相关”**）。图例：高相关(>0.8)、中相关(0.5-0.8)、低相关(<0.5)。提示“基于价格变动计算的皮尔逊相关系数”。
- 异常检测：头部三枚标签（方法、窗口N分钟、`totalAnomalies>0` 才显示“异常: N”）；价格异常表与成交量异常表各展示**最近 5 条并倒序**（`slice(-5).reverse()`）。
- 多币种价格对比：以每个币种**首个收盘价为基准 100%**，序列值 = `(close/base - 1)×100` 保留 2 位小数；X 轴标签取**第一个有数据的币种**的 `openTime|time`（`HH:mm`，失败`--:--`）；空序列币种不画线；tooltip 逐系列显示 `marker 名称: 值%`；legend 仅含有数据的系列。价格对比数据请求：1m 周期、`limit=480`，渲染前经 LTTB 降采样到 **240 点**（`useAnalysisWorkbench.js:79-80,763-776`）。
- 对比币种选择：默认 = 全部 `marketStore.symbols`；用户通过复选按钮组修改，`v-model` 回写 workbench（`selectedCompareSymbols`），变化即 `watch` 触发重新拉取（`:809-811`）；全部取消→清空数据并提示“请选择需要对比的币种。”。`onSymbolsLoaded` 会把 store.symbols 与对比选择重置为加载到的用户自选列表（`:95-98`）。
- 请求竞态：`loadPriceCompareData` 用 `compareGeneration` 序号；开始时递增，完成后若 `disposed` 或序号已过期则**丢弃结果**；清空选择也会使进行中的请求作废（`:746-806`）。
- 每币种状态：`res.dataState` 优先，否则 `dataStateFromResponse(res.data, {errorCode: status==='UNAVAILABLE' ? errorCode||'market_data_unavailable' : undefined})`；`error`/`permission-denied` 视为不可用，数据置空并记入 `priceCompareErrors`；单币种异常捕获为 `market_data_unavailable`(retryable)。状态文案映射：loading 正在更新、empty 暂无行情、stale 历史数据、degraded 数据不完整、error 请求失败、permission-denied 无访问权限；多币种用“；”连接，形如 `BTC-USDT：暂无行情；ETH-USDT：无访问权限`（`:270-286`）；任一币种有错误时顶部出现 warning alert“部分币种行情暂不可用，图表仅展示成功返回的数据。”；任一币种 loading 时图表容器 `aria-busy=true` 且**图表 DOM 节点保持不变**（不卸载重建）。

**3.12 模型信号与漂移**（`ModelSignalDriftPanel.vue`；后端 `RuleBasedSignalScheduler.java:365-385`）
- 信号：只取前 50 条；信号→色 BUY success/SELL danger/其他 info；评分 `formatNumber`；周期缺省`1m`；模型名兼容 `model_name|modelName`；时间兼容 `ts|timestamp`。信号后端 `score >= buyThreshold`→BUY，`<= sellThreshold`→SELL，否则 HOLD（阈值来自后端配置）。
- 信号时间线散点图：X 类目轴=行时间文本、Y 轴 0~1（`Score`），三个系列 BUY(▲ 大小10)/SELL(▼ 10)/HOLD(● 6)，tooltip 显示时间、模型、信号、评分(4位)。**按接口返回顺序绘制（后端为最新在前），因此 X 轴时间是倒序**（B7）。
- 漂移：只取前 24 条；状态后端为 `STABLE/WARNING/ALERT`（`driftScore >= alertThreshold`→ALERT，`>= warnThreshold`→WARNING，阈值来自后端 `properties.drift`），前端统计 `NORMAL/WARNING/ALERT`，未知状态（含 STABLE）一律计入“正常”；徽标 ALERT danger、WARNING warning、其余 success。
- 漂移趋势折线：对前 24 条**反转**为时间正序；点色按状态（ALERT 跌色、WARNING 警示色、其余涨色）；带一条固定 **y=0.5 的“WARNING”虚线**（硬编码，与后端可配置阈值可能不一致，B8）。
- 图表生命周期：数据变化后 100ms/120ms 防抖重绘；主题（`chartThemeName`）变化时销毁并重建实例；`window resize` 时 resize；卸载时销毁并清定时器。
- 空态：信号“当前交易对与时框尚未产生模型信号，请调整筛选或稍后刷新”；漂移“尚未积累足够的漂移样本，请等待评估窗口形成后刷新”。
- 时框切换（1m/5m/15m/1h）**只影响信号请求的 `timeframe` 与 KPI 参数**，漂移/后验/评分卡不带时框（后端 `normalizeTimeframe` 仅接受 1m/5m/15m/1h，其余回落 1m，`AnalysisAdvancedController.java:~930`）。

**3.13 信号后验评估与模型治理**（`ModelOutcomePanel.vue` + `ModelOutcomePanel.css`；后端 `AnalysisAdvancedController.java:383-515`、`ModelOutcomeRecommendationService.java`、`ModelGateMonitorService.java`）
- **百分比单位陷阱**：后验汇总 `hitRate`、`outcomeCoverage`、`syntheticExposure` 以及评分卡 `hit_rate` 是 **0~100 的百分数**（`formatPercent` 只补 `%`，`hitRate>=55` 判绿）；而决策质量 KPI 里的各种 `*Rate`（如 `acceptedRecommendationRate`、`agentGroundedRate`、`decisionQuality*Rate`、`paperTradingDirectionHitRate`…）是 **0~1 小数**（`formatRatioPercent` 乘 100）；模拟盘 KPI 中 `paperTradingAvgReturnPct/AvgMaxDrawdownPct/AvgWinRatePct/RiskBreachThresholdPct` 是百分数。新实现必须按字段保持各自口径。
- 命中率徽标：`summary.hitRate >= 55`→success 否则 warning（后端晋升门槛同为 55）。
- 头部 4 个徽标：推荐状态(`recommendation.status`，缺省 NO_DATA)、门控状态(`gate.gateStatus`，缺省 NO_GATE)、`Registry {registryStatusText}`、命中率。
  - 推荐徽标色：`PROMOTE_CANARY` success；`OBSERVE_CANARY|OBSERVE_BEST` warning；其余 info。
  - 门控徽标色：`CANARY_PROMOTED` success；`CANARY_OBSERVE|MANUAL_REVIEW` warning；其余 info（后端另有 `CANARY_BLOCKED`、`FOLLOW_RECOMMENDATION`、`BASELINE_LOCKED`、`NO_DATA`；**`CANARY_BLOCKED` 在前端落入 info，缺少危险/警告表达**，B10）。
  - Registry 文案：`physicalRegistryEnabled` 为假→`CONFIG_ONLY`（副文案“当前使用配置兜底”，徽标 info）；否则 `status || (ready?'PASS':'FAIL')`，副文案“{entries} 个模型条目 / {audits} 条审计”（**数字是截断后展示行数**：entries≤6、audits≤6）。徽标色：启用且(`ready`或`status==='PASS'`)→success；`CONFIG_FALLBACK`→warning；其余→danger。
- 汇总网格（顺序）：事实口径（`pathType==='COMPARE'`→“模型对比路径”，否则“线上生效路径”）；评估窗口 `{horizonMinutes||0}m`；命中/失误/中性计数；样本数 + “N 已观测”；证据覆盖(`outcomeCoverage`%) + `Synthetic {syntheticExposure}%`；指标口径（`metricScope==='OBSERVED_OUTCOME'`→“观测结果”+`ProvenanceBadge=OBSERVED`，否则“推断解释”+`DERIVED`；附 `provenance` 原文，缺省`-`）；告警反馈采纳率（`acceptedRecommendationRate`×100，`A/R/U 采纳/拒绝/不确定(unsure||hold)`，`MTTD {mttdMs/1000 保留1位}s`）；平均收益(bps，带 +/- 号，正绿负红)；方向对齐收益；最大不利波动（`max(0,x)` 不带符号，MAE）；当前推荐模型 + reason(缺省`no-scorecard-data`)；门控选中模型 + `gateAction`(缺省`HOLD_BASELINE`)；治理决策 `governance.decision.status`(缺省`NO_DECISION`) + `action`(缺省`WAIT_FOR_SCORECARD`)；模型 Registry 状态。
- Registry `reasons` 最多 4 条以 warning 徽标列出。
- **后端后验汇总口径**（`AnalysisAdvancedController.java:383-455`）：命中/失误/中性按 `outcome` 字段 HIT/MISS/NEUTRAL 计数；`hitRate=hit/总样本×100`（分母含中性与未回填）；`avgReturnBps/avgAlignedReturnBps/avgMaxAdverseExcursionBps` 为各行均值（过滤哨兵 `<= -999999`）；`observedOutcomeCount`=`outcome` 非空行数；`outcomeCoverage=observed/sample×100`；`syntheticExposure` 恒 0；`metricScope='OBSERVED_OUTCOME'`；`provenance='CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M'`；`model` 为空走“线上生效路径”(`pathType=ACTIVE`)，指定模型走 `COMPARE`。
- **后端晋升推荐规则**（`ModelOutcomeRecommendationService.java:15-82`）：最佳评分卡为 canary 且 `sample_count>=20 && hit_rate>=55 && avg_aligned_return_bps>=5 && >= baseline+3` → `PROMOTE_CANARY`（reason `canary-outperforms-baseline`）；canary 最佳但未达标→`OBSERVE_CANARY`；baseline 最佳→`KEEP_BASELINE`；其他模型最佳→`OBSERVE_BEST`；有数据但无条件→`KEEP_CURRENT`；无数据→`NO_DATA`。
- **后端治理决策**（`ModelGateMonitorService.java:372-430`）状态/动作对：`HOLD_CHAMPION/KEEP_CHAMPION_ACTIVE`、`PROMOTE_CHALLENGER/SWITCH_CHAMPION_TO_CHALLENGER`、`ROLLBACK_TO_CHAMPION/KEEP_OR_RESTORE_CHAMPION`、`FOLLOW_SCORECARD/FOLLOW_SELECTED_MODEL`、`OBSERVE_CHALLENGER/HOLD_CHAMPION_UNTIL_THRESHOLDS_PASS`、`MANUAL_REVIEW/REQUIRE_MODEL_OWNER_REVIEW`、`NO_OUTCOME_DATA/WAIT_FOR_SCORECARD`；`decision` 另含 `selectedModel, registeredChampionModel, challengerModel, effectiveChampionModel, challengerEligible, switchAllowed, rollbackRecommended, manualReviewRequired, automatedDecisionReady, reasons[]`（前端仅显示 status/action）。`governance` 还含 `champion/challenger{role,modelName,modelVersion,trainingWindow,trafficRatio,active}`、`canaryRatio`、`registry{ready,status,featureVersion,featureTimeframes,models,reasons}`（**前端未展示 champion/challenger/canaryRatio**，仅展示物理 registry 表）。
- **决策质量来源覆盖区**（5 个来源行 + 脚注，全部由 `feedbackKpi` 派生，文案是测试断言的一部分，见 §7）：
  1. 模型信号：`{sampleCount} 条样本 / {observedOutcomeCount} 条观测`，detail `{指标口径} / {provenance||'-'}`。
  2. 告警反馈：`{totalDecisions} 条反馈 / {采纳率} 采纳`，detail `A/R/U … · MTTD …s`。
  3. Agent 对话：`{agentChatCount} 条回复 / {agentGroundedRate} 有证据`，detail `{grounded} 有证据 / {missingEvidence} 证据不足`；脚注：可追踪率与 `traceable/chat`；`{feedbackCount} 条反馈 / {helpfulRate} 有用 / {misleading} 误导`；`采纳 {adoptionRate} · {adopted} 采纳参考 / {ignored} 忽略`。
  4. 建议级闭环：`{suggestionCount} 条建议 / {factCount} 条 fact`；脚注依次：反馈闭合率 `x/suggestion`；Outcome 率；评估完成（`evaluated/outcomeLinked`、时序异常 `invalid/evaluated`、平均滞后秒、最新完成分钟级时间，无则“无”）；证据交互率；`MODEL_SIGNAL Outcome` 率；最后一条合并“只读状态（READY 可审查/INSUFFICIENT_SAMPLE 样本不足/NO_OUTCOME 结果缺失/HIGH_SYNTHETIC 合成偏高/其他原样/空=未评估）· 样本阈值 N · Synthetic 上限 · 当前”、“建议级范围 {symbol|全部交易对} / {horizon}m|全部窗口 / {lookback}h|全部历史 / {OUTCOME_EVALUATED_AT_MS→完成时间 | DECISION_TRIGGER_TS_MS→触发时间}”、以及“来源分层 …”（每个 `decisionSource` 一段，段间 ` ｜ `，`outcomeLinkedCount<=0` 的来源仅显示覆盖并追加“质量未闭合”，否则追加命中率/对齐收益/MAE/分布样本/P10·P50 对齐/P95 MAE/OBS·DER·SYN/Synthetic 比例；`*Delta` 用 pct/bps 带符号显示）。
  5. 模拟盘信号：`{signalCount} 条信号 / {outcomeCount} 条结果`；detail 含范围（`symbol / feedMode / signalSource / strategyType / interval / accountId`，值为`ALL`时分别显示“全部交易对/全部喂数/全部信号/全部策略/全部周期/全部账户”）、实时率及“实时/调试(manual)”计数、可回放率；脚注：结果口径（`CUMULATIVE_SNAPSHOT`→“累计快照”，其他原样，空=未标注）+ 均收(带符号%)/回撤%/胜率%；**固定窗口摘要**（见下）；方向命中率 `hit/evaluated`；风险口径（`SNAPSHOT_MAX_DRAWDOWN`→“累计最大回撤”）+ 风险越界率 `breach/evaluated` + 阈值%。
  - 固定窗口摘要三态：`readinessStatus==='UNAVAILABLE'`→“固定窗口读模型不可用 · {reason|fixed_horizon_read_model_unavailable} · 命中口径 outcome_label=HIT / 全部固定窗口样本”；`outcomeCount<=0`→“固定窗口暂无回放样本 · 待 REALTIME_KLINE 1m entry/exit bar 闭合 · 命中口径 …”（**不得显示伪造的 0 值**）；否则“固定窗口 N 条 / 命中 x% · 1m 均收 ±x bps / 对齐 ±x bps / MAE x bps · 命中口径 …”（MAE 使用 `max(0,x)`）。
- 表格行数上限：后验明细 12、对比评分卡 8、线上生效评分卡 8、门控变更 5、Registry 条目 6、Registry 审计 6（均 `slice(0,n)`）。

**3.14 决策反馈 KPI 归一化**（`features/analysis/composables/decisionFeedbackKpi.js`，有测试）〔审校修正：原路径缺 `features/analysis/` 前缀；`src/composables/` 下无此文件〕
- 状态默认值：全部计数/比率为 0；`decisionQualityMinSuggestionCount=30`；`decisionQualityMaxSyntheticOutcomeRate=0.2`；字符串默认：`decisionQualityReadinessStatus='INSUFFICIENT_SAMPLE'`、`ReadinessReason='suggestion_sample_below_minimum'`、`decisionQualityScope{Symbol,OutcomeHorizonMinutes,LookbackHours}='ALL'`、`ScopeWindowAnchor='DECISION_TRIGGER_TS_MS'`、`paperTradingOutcomeMode='CUMULATIVE_SNAPSHOT'`、`paperTradingRiskMetricType='SNAPSHOT_MAX_DRAWDOWN'`、`paperTradingFixedHorizonOutcomeMode='FIXED_HORIZON'`、`…RiskMetricType='MAX_ADVERSE_EXCURSION'`、`…ReadinessStatus='NO_SAMPLE'`、`…ReadinessReason='no_completed_fixed_horizon_outcome'`、`paperTradingScope{Symbol,FeedMode,SignalSource,StrategyType,Interval,AccountId}='ALL'`（`decisionFeedbackKpi.js:1-85`）。
- 归一化：载荷 `payload.data || payload || {}`；每个数值字段 `numberOr`：空串/null/undefined/布尔/对象/NaN/Infinity/非数字串→回退默认（0 为合法值，例如 `MaxSyntheticOutcomeRate=0` 保留 0）；字符串字段空值回退默认；**稀疏的新载荷会把所有缺失字段重置为默认**（不保留旧值）；`unsureCount ↔ holdCount` 互为别名（`:134-145`）。
- `decisionQualitySourceBreakdown[]` 每行归一化：`decisionSource` 缺省`UNKNOWN`、`readinessStatus` 缺省`INSUFFICIENT_SAMPLE`、`readinessReason` 缺省`suggestion_sample_below_minimum`、`minSuggestionCount` 缺省30、`maxSyntheticOutcomeRate` 缺省0.2，另有 34 个数值字段（`SOURCE_NUMBER_FIELDS`，含 `previous*`、`*Delta`、`p10/p50/p95`、`observed/derived/syntheticOutcomeCount`、`syntheticOutcomeRate`）缺省 0。
- 注意：KPI 请求把页面时框映射为分钟（`timeframeToMinutes`：`^\d{1,4}[mhd]$`，m=×1，h=×60，d=×1440，非法→null；`:81-93`）。

**3.15 回测归因面板**（`BacktestAttributionPanel.vue`）
- 输入 Run ID（本地 `ref`，不与回测页联动、不记忆）；点击“加载归因”→ emit `load(runId)`；workbench 处理：`trim()` 为空→`ElMessage.warning('请输入回测 Run ID')` 并中止；响应 `.data` 为空对象→warning“未找到回测归因数据”并清空展示；异常→`ElMessage.error('加载回测归因失败')` 并清空；`attributionLoading` 驱动按钮 loading（`useAnalysisWorkbench.js:720-743`）。
- 展示：总收益率(≥0 涨色/<0 跌色)、最大回撤(跌色)、胜率、Profit Factor(`formatNumber`)、交易次数、总手续费、总滑点成本、Sharpe；盈亏分布 P50/P90/最小/最大；信号贡献表（信号、次数、利润(涨跌色)、胜率）。**百分比字段用 `Number(v).toFixed(2)+'%'`，不乘 100**（后端 `winRate` 已是百分数；`totalReturn/maxDrawdown` 单位见回测域 §3 的“结果指标定义”）。
- 后端口径（`AnalysisAdvancedController.java:109-166`）：仅统计 `type=SELL` 的成交；`grossProfit/grossLoss` 为盈利/亏损成交之和；`profitBySignal` 按 `trade.signal`（缺省“SELL”）分组，`winRate=盈利笔数/次数×100`；`pnlStats` 分位数使用 `floor(p×(n-1))` 的最近秩，无成交全 0；run 不存在或无访问权限抛 `BACKTEST_RUN_NOT_FOUND`。

**3.16 竞态与降级总览**
- 仅价格对比有序号防乱序；主批/治理批/慢批**没有**取消或序号保护——快速切换币种或时框时，较慢的旧请求可能覆盖新请求结果（B2）。
- 主批降级策略：报告失败=整页错误；信号/共振/风控失败=保留旧值并只写开发日志（无用户可见提示）。治理批/慢批任一失败同样静默保留旧值。
- 首次加载 `initialLoading` 期间整页骨架；之后手动刷新不会回到骨架，仅刷新按钮 loading。

### 4. 界面清单

**页头 actions（PageShell #actions）**：数据状态标签（数据正常/数据延迟）→ 交易对选择器（宽 140px，选项=用户自选币种，来自 `getUserSymbolPreferences`，失败回落默认 6 个 `BTC/ETH/SOL/BNB/XRP/ADA-USDT`；显示 `BASE/QUOTE`，`components/SymbolSelector.vue:29-96`）→ 时框分段控件（`1m/5m/15m/1h`，默认 `1m`）→ “刷新”主按钮（loading=`loading`）→ Copilot 启动按钮。
- 选择器 `change` 与分段控件 `change` 都直接调用 `loadAnalysisData`（全量：主批+治理+慢批+对比）；`symbols-loaded` → `onSymbolsLoaded`（覆盖 store.symbols 与对比选择）。
- Copilot 上下文：`{kind:'ANALYSIS', symbol, sourceRoute:'/analysis', label:'来自深度分析 · {symbol}', initialMessage:'请复核当前技术指标、模型信号、数据质量和市场上下文，给出证据约束的只读研判。'}`（`AnalysisWorkspace.vue:29-38`）。

**区块（自上而下）**
1. **数据管道体征**：卡片头=标题+整体状态徽标；4 个方块 Kafka(累计消息数+状态+Lag)、Flink(处理记录数+状态)、ClickHouse(写入记录数+状态+每秒写入)、最近写入(距今秒数/“ClickHouse 最近成功写入距今”)。主指标=数值，次要=状态徽标。移动端单列。
2. **数据质量面板 `DataQualityPanel`**（复用 `features/dashboard`，不在本域）+ **实时风控决策 `RiskDecisionPanel`**，左 13/24、右 11/24 等高。DataQualityPanel 入参：`stats(dqStats)、source-health、quarantine、incident、remediation、remediation-history、manual-override、acknowledgement、dq-trend、source-trend`。
3. **综合分析报告卡**（趋势方向/市场情绪/波动率三栏）+ 其下**多周期共振**（左 15/24）；右侧 9/24 **情绪驱动因子**。
4. **链上交易所流向**（通栏）：6 个指标块 + 表“窗口/信号/净流向/主链/置信度”。
   - 表“链上流向明细”（最多 12 行，高 220）：窗口(`window_start|windowStart`，`YYYY-MM-DD HH:mm`)、信号(徽标)、净流向(右对齐，涨跌色反向)、主链(`top_chain|topChain`，缺省`-`)、置信度(右对齐，×100 保留1位%)。无排序/筛选/行操作。
5. **技术指标**（RSI / MACD / 布林带 / KDJ 四卡，lg 下四列）。
6. **市场上下文区**：左“支撑位与压力位”（压力位在上、当前价居中、支撑位在下；每行 价格+强度条+强度文案；无数据显示“暂无数据”）；右“币种相关性矩阵”；“异常检测”通栏（两表）；“多币种价格走势对比”通栏（复选按钮组 + 折线图）。
   - 表“价格异常”（最近5条，高220）：时间(`timestamp`)、类型、变化(`return`，后端已是带 `%` 字符串)、Z分数(`zScore`)。
   - 表“交易量异常”（最近5条）：时间、类型、成交量(`formatNumber`)、均值(`avgVolume`)。
7. **模型信号与漂移监控**（通栏卡，标题右侧“信号/漂移”标签）：信号时间线图 → 左半“模型信号”表、右半“漂移监控”（统计徽标 正常/预警/告警 + 趋势图 + 表）。
   - 表“模型信号”（前50行，高260，窗口小屏堆叠）：时间(`ts|timestamp`)、模型、周期、信号(徽标)、评分(`formatNumber`)。
   - 表“漂移监控”（前24行，高200）：时间、模型、漂移分(`drift_score|driftScore`，`formatNumber`；`||` 取值，0 会落入下一个字段)、状态(徽标，原样文本)。
8. **信号后验评估**（通栏，见 §3.13）：汇总网格 → Registry 原因徽标 → 决策质量来源覆盖 → 表若干（条件渲染：有数据才显示）→ “后验明细”表（始终显示）→ 空态。
   - 表“物理模型 Registry”（≤6行，高180）：角色(`role`)、模型、版本、特征版本、训练窗口、状态、Artifact Hash（`shortHash`：≤14 字符原样，否则前10+`...`+后4）。
   - 表“Registry 审计记录”（≤6行，高170）：时间、变更(`changeType`)、模型、状态、操作人(`operator`)、原因(`reason`)。
   - 表“最近门控变更”（≤5行，高180）：变更时间(`updatedAt`)、变更类型、门控状态、选中模型、推荐模型。
   - 表“线上生效评分卡”（≤8行，高220）与“模型对比评分卡”（≤8行）：模型、窗口(`{horizon}m`)、样本数、命中率(百分数%)、方向收益(bps，涨跌色)、最近门控 / 最近信号(`latest_signal_ts|latestSignalTs|latest_evaluated_at|latestEvaluatedAt`)。字段蛇形驼峰双兼容。
   - 表“后验明细”（≤12行，高260）：评估时间(`evaluated_at|evaluatedAt|signal_ts|signalTs`)、模型、信号(徽标)、结果(HIT success/MISS danger/其他 info)、方向收益(bps)、窗口、门控(`gate_status|gateStatus`)。
   - 空态（`items` 为空）：“评估结果尚未回填；等待目标窗口结束或调整模型筛选”。
9. **回测归因分析**（通栏）：头部 Run ID 输入(small，占位“输入回测 Run ID”)+“加载归因”按钮；无数据时空态“输入回测 Run ID 获取归因分析”；有数据时两行指标卡 + 盈亏分布/信号贡献两个内卡。
   - 表“信号贡献”（高220）：信号、次数、利润(涨跌色)、胜率(%)。

**操作清单**
- 刷新 / 换币 / 换时框 → `loadAnalysisData`，无二次确认；失败见 §3.1。
- 价格对比复选 → 立即重拉对比数据。
- 加载归因 → §3.15；成功无 toast，失败/空 toast。
- 本页**没有**任何模型治理写操作入口（approve/promote/rollback/register/训练/影子对比的 API 存在，后端 `AnalysisAdvancedController.java:519-607` 有对应 POST，但 Vue 前端无 UI 使用，见 §8-B11）。

### 5. 状态矩阵

| 状态 | 表现 |
|---|---|
| 加载（首次） | 整页图表骨架，`aria-busy=true`；页头控件可见 |
| 空（无交易对） | “尚未配置可分析的交易对”+“重新加载交易对”按钮 |
| 错误（综合报告失败） | 整页错误占位，可重试（重新加载）；非首次手动刷新失败也会切整页错误，丢失已有数据展示 |
| 权限不足 | 无专门分支；401/403 由全局请求拦截器处理（`isPermissionError` 仅在对比 K 线的 dataState 中体现为“无访问权限”） |
| 数据陈旧 | 无陈旧时间判定；仅“更新时间”(报告 `generatedAt`) 与“最近写入 Ns”供人工判断；页头“数据延迟”由 DQ/管道阈值驱动（§3.2） |
| 实时断开 | 不适用（无实时连接） |
| 部分失败 | 信号/共振/风控/治理/慢批失败：静默保留旧值/默认值（无提示）；价格对比单币失败：warning alert + 状态行 + 其余币种继续绘制 |
| 无数据默认值 | 各面板用占位文案：共振“数据不足”、风控“观察/未知/不交易”、链上 NO_DATA/NO_EVIDENCE、Registry CONFIG_ONLY 等（§3） |

### 6. 交互与跨页联动
- **全局选中币种**：`selectedSymbol` 读写 Pinia `marketStore.selectedSymbol`（`setSelectedSymbol`），与其他页共享（`useAnalysisWorkbench.js:67-71`）。`marketStore.symbols` 由 SymbolSelector 加载后回写，也是相关性矩阵与对比币种的来源（`:73-74,95-98`）。
- 无 URL query 参数、无键盘快捷键、无 localStorage 偏好（时框与对比选择刷新即丢）。
- 跳转：Copilot 启动上下文（见 §4）。回测归因的 Run ID 需用户从回测页历史复制，**没有页面间联动**。
- 主题：图表跟随 `useTheme().chartThemeName`；e2e 断言暗色主题下 `.pipeline-item`、`.report-item`、`.macd-item` 背景均等于语义令牌 `--color-bg-hover`，且无 a11y 违规、无页面错误（`tests/e2e/analysis-theme.spec.js:79-103`）。

### 7. 测试揭示的必须行为

> 2026-10-21 为 B3 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **D-A7-01** 趋势请求为 `/analysis/trend/{symbol}` 并带 `period`（`api/analysis.test.js`）。 有意变更 → 09 M60：页面读综合报告 `/analysis/report/{symbol}`，不再承接单独的趋势接口。
- **D-A7-02** 相关性请求的 `symbols` 逗号拼接且只序列化一次，并带 `hours`（同上）。
- **D-A7-03** 指标请求不带任何 query（同上）。 有意变更 → 09 M60：不再承接单独的指标接口；指标随综合报告读取。
- **D-A7-04** 默认窗口保持 trend period=60、anomaly window=30、correlation hours=24（`api/analysisRequest.test.js`）。 有意变更 → 09 M60：只保留相关性窗口 24 小时；趋势与异常窗口随综合报告由后端决定。
- **D-A7-05** `batchGetMarketOverview` 的 `symbols` 逗号拼接（同上）。 有意变更 → 09 M60：不再承接批量概览接口（页面从未使用）。
- **D-A7-06** 模型信号默认 `limit:120, timeframe:'1m'`（同上）。
- **D-A7-07** 治理的读接口（GET）与写接口（POST approve / promote / rollback，body 为 payload 原样）严格分离（同上）。
- **D-A7-08** 决策反馈 KPI：每次创建独立的默认状态（`sourceBreakdown` 不共享引用，默认 `minSuggestionCount=30`）（`decisionFeedbackKpi.test.js`）。
- **D-A7-09** 决策反馈 KPI：字符串数字转为数值；`holdCount` 回填 `unsureCount`（同上）。
- **D-A7-10** 决策反馈 KPI：`MaxSyntheticOutcomeRate=0` 保持 0（同上）。
- **D-A7-11** 决策反馈 KPI：稀疏的新载荷重置缺失字段（同上）。
- **D-A7-12** 决策反馈 KPI：布尔、数组、对象、Infinity、NaN、非数字文本 → 0（顶层与 breakdown 行均如此）（同上）。 有意变更 → 09 M60：非数字、布尔、对象、Infinity、NaN 读作“未知”并显示“未提供”，不再改写为 0；合法的 0 保留。
- **D-A7-13** 链上流向面板渲染“链上交易所流向”、`+$1.25M`、信号 `EXCHANGE_INFLOW`、“巨鲸转账”、等级 `STRONG`、标签覆盖 `83.0%`、评分 `87.65`（前提是载荷带有 `labelCoverage/evidenceScore`，见 B1）（`OnChainExchangeFlowPanel.test.js`）。 有意变更 → 09 M60：链上流向保留 `labelCoverage` 与 `evidenceScore`；证据等级显示中文（STRONG→强、INSUFFICIENT_EVIDENCE→证据不足），净流向写明“净流入交易所，潜在卖压”。
- **D-A7-14** 风控决策面板渲染“预交易门禁”及“通过”、“组合敞口 50.00%”、`VaR 95` 与 `$66.00`、配置版本 `risk-v2`、账户适配器 `TEST_EXCHANGE`（`RiskDecisionPanel.test.js`）。
- **D-A7-15** 市场上下文：对比状态文案“`BTC-USDT：暂无行情`/`ETH-USDT：无访问权限`”（`AnalysisMarketContextSection.test.js`）。
- **D-A7-16** 市场上下文：加载中图表节点 `aria-busy=true` 且 DOM 节点引用不变（同上）。 有意变更 → 09 M60：图表节点在各交易对读取期间保持不变；读取中写在状态行（“ETH-USDT：正在读取”），不再用 `aria-busy`。
- **D-A7-17** 市场上下文：清空选择后状态文案恰为“请选择需要对比的币种。”（`role="status"`）（同上）。
- **D-A7-18** 后验面板：Registry 显示 `Registry PASS`、“1 个模型条目 / 1 条审计”、版本 `stat-v1.physical-v2`、审计 `BOOTSTRAPPED`（`ModelOutcomePanel.test.js` 用例①）。
- **D-A7-19** 后验面板：治理决策 `ROLLBACK_TO_CHAMPION`、样本数 24、证据覆盖 `83.33%`、“观测结果”、provenance 原文、最大不利波动 `13.00`（同上）。 有意变更 → 09 M60：后验摘要以“键 值”列出；治理决策以中文显示（ROLLBACK_TO_CHAMPION→回滚到冠军模型），评估窗口取明细行的 `horizon_minutes`。
- **D-A7-20** 后验面板：告警反馈采纳率 `60.00%`、`6 / 3 / 1`、`15.0s`（同上）。 有意变更 → 09 M60：告警反馈在决策质量表的一行：采纳率 60.00%、“采纳 / 拒绝 / 存疑 6 / 3 / 1”、MTTD “15.0 秒”。
- **D-A7-21** 后验面板：全部来源覆盖行、脚注与“来源分层 …”整段文案（含 `+16.67pct`、`+8.25 bps`、`质量未闭合`、`Synthetic 100.00%`）（同上）。 有意变更 → 09 M60：来源覆盖与脚注改为“来源 × 指标”表；按来源分层的行显示结果关联、命中率与对齐收益及其变化（`+16.67pct`、`+1.50 bps`），未闭合写“质量未闭合”。
- **D-A7-22** 后验面板：“建议级范围 BTC-USDT / 30m / 72h / 完成时间”；“评估完成 100.00% · 2 / 2 · 时序异常 50.00% · 1 / 2 · 平均滞后 60.0s · 最新完成 2024-05-30 00:27”（同上）。 有意变更 → 09 M60：范围写作“范围 BTC-USDT / 30m / 72h / 完成时间”；评估完成与时序异常在“建议级闭环”一行。
- **D-A7-23** 后验面板：模拟盘范围串；“固定窗口 2 条 / 命中 50.00%”；“1m 均收 +12.50 bps / 对齐 +8.25 bps / MAE 4.75 bps”；“风险口径 累计最大回撤 · 风险越界 50.00% · 1 / 2 · 阈值 2.00%”（同上）。 有意变更 → 09 M60：固定窗口一行保持原文案；风险越界写作“50.00%（阈值 2.00%）”，模拟盘范围不再拼成长串。
- **D-A7-24** 后验面板：固定窗口无样本时显示“固定窗口暂无回放样本”与“待 REALTIME_KLINE 1m entry/exit bar 闭合”，不得出现“固定窗口 0 条 / 命中 0.00%”或“1m 均收 +0.00 bps”（用例②）。
- **D-A7-25** 后验面板：读模型不可用时显示“固定窗口读模型不可用”与原因码，不得出现“待 … 闭合”与伪零值（用例③）。
- **D-A7-26** 价格对比：清空选择后，较早的请求完成不得恢复数据（`priceCompareData` 与 `priceCompareErrors` 均为空）（`composables/useAnalysisWorkbench.test.js`）。
- **D-A7-27** 价格对比：单币种 `dataState=permission-denied` 时该币数据置 `[]`、错误记 errorCode（`forbidden`），不得渲染受限行（同上）。
- **D-A7-28** 模型信号接口返回裸数组时仍被保留（遗留兼容）（同上）。 有意变更 → 09 M60：裸数组不再保留：模型分析响应必须带 `items` 记录列表（与 D-A7-33 一致）。
- **D-A7-29** 价格对比：改选对比币种后，旧批次晚到不得覆盖新结果（同上）。
- **D-A7-30** 初始请求进行中卸载后，不得启动任何轮询定时器（`getTimerCount()===0`）（同上）。注意这些序号保护**仅覆盖价格对比**，与 B2 结论一致。
- **D-A7-31** E2E：暗色主题下管道、报告、MACD 区块背景等于语义令牌 `--color-bg-hover`，且无 a11y 违规、无页面错误（`tests/e2e/analysis-theme.spec.js`，见 §6）。 有意变更 → 09 M60：暗 / 亮两种主题打开全部区块后无 a11y 违规、无页面错误；不再断言已移除的管道方块背景。
- **D-A7-32** E2E：所有未知 `/api/**` 返回 `{}` 与 `{items: []}` 时，页面在全空载荷下不抛错且管道方块可见（同上）。 有意变更 → 09 M60：全空载荷下各面板照常显示（门禁未报告、多周期“未读取”、信号为空），不抛错；管道方块已移除。
- **D-A7-33** 模型分析响应（信号、漂移、后验）：标准信封解包后保留治理字段（`gate`、`recommendation`）；空 `items` 合法；`null`、数组、`{}`、`{data:null}`、`items` 非数组、条目非对象均拒绝（“模型分析响应格式无效”）；信封 `code` 为 204/401/403 时拒绝（“模型分析请求未成功”）（`contracts/analysis.test.js`）。〔覆盖自检补充；与 D-A7-28 的“裸数组保留”冲突：后者只在 workbench 测试中绕过了 API 层校验〕
- **D-A7-34** 首次进入请求全部数据：综合报告、模型信号各一次；相关性 `(['BTC-USDT','ETH-USDT'], 24)`；链上流向 `('BTC-USDT', {recentHours:72, limit:24})`；治理 `('BTC-USDT', 72)`；KPI `{symbol, decisionQualityOutcomeHorizonMinutes:1, decisionQualityLookbackHours:72, decisionQualityWindowAnchor:'DECISION_TRIGGER_TS_MS', paperTradingInterval:'1m'}`；对比 K 线每个币种一次（`views/Analysis.test.js`）。〔覆盖自检补充〕 有意变更 → 09 M60：首屏只读综合报告、共振、风控、模型信号、治理与外壳同源的数据质量；漂移与后验在接近视口时读取，相关性、链上流向与对比在展开“市场上下文”时读取，KPI 只对 ADMIN/OPS 且展开时读取；各读取的参数不变。
- **D-A7-35** 刷新节奏：60 秒只重读综合报告与模型信号；180 秒重读质量报告、管道、链上流向、相关性与对比 K 线；300 秒重读漂移、后验、评分卡、治理与 KPI（同上）。〔覆盖自检补充〕 有意变更 → 09 M60：刷新节奏按读取：综合报告、共振、风控、信号 60 秒；相关性、链上流向 180 秒；漂移、后验、治理、评分卡与 KPI 300 秒；对比 K 线 120 秒；回测归因不刷新。未展开或未接近视口的读取不发生。

### 8. Vue 实现中的缺陷与坏味道（不应带入新实现）
- **B1 链上证据被丢弃**：`applyOnChainExchangeFlow` 只转存 `summary/items/...`，丢弃后端返回的 `labelCoverage` 与 `evidenceScore`（`useAnalysisWorkbench.js:548-558` vs 后端 `AnalysisAdvancedController.java:623-646`），导致页面上“标签覆盖”恒为 0.0%、“证据评分”恒为 `-`、等级恒为 `NO_EVIDENCE`；面板单测直接喂入 props 因此未暴露此问题。
- **B2 无请求序号/取消**：主批、治理批、慢批对快速换币/换时框没有序号保护，旧响应可覆盖新结果；`timeframeConfluence.symbol`/`riskDecision.symbol` 在响应处理时取当前 `selectedSymbol`（`:523,536`），可能把旧币数据标成新币。换币还会重置不了 `selectedCompareSymbols`。
- **B3 风控载荷被裁剪**：`riskDecision` reactive 没有 `portfolioRisk/preTradeGate/riskConfig/accountSnapshot` 字段，`applyRiskDecision` 也不赋值（`:238-249,534-546`），而 `RiskDecisionPanel` 读取这些字段（`RiskDecisionPanel.vue:147-150`）→ 真实页面中“预交易门禁/组合敞口/VaR/ES/配置版本/账户适配器”永远显示默认值（门禁“通过”、`risk-default`、`CONFIG_FALLBACK`、未接入），与单测（直接传 props）矛盾。这是**会误导风控判断的缺陷**：门禁被后端 BLOCK 时 UI 仍可能显示“通过”。
- **B4 支撑压力契约错位**：后端返回标量 `support/support2/resistance/resistance2`，前端只接 S1/R1，S2/R2 丢失；强度进度条与“强”文案是前端虚构（默认 70/“强”），不代表真实强度。
- **B5 趋势图标判断只认英文 `UP/DOWN`**，而后端值为中文 `上涨/下跌/震荡`，图标恒为“减号”。
- **B6 情绪色/文案不覆盖“极度贪婪/极度恐慌”**（报告卡），与情绪驱动面板（覆盖了）不一致；`sentimentData.sentiment` 缺省为英文 `NEUTRAL` 而后端为中文标签，两套词表混用。
- **B7 信号时间线与列表顺序**：后端为最新在前，时间线按原顺序画，X 轴倒序；漂移图却主动反转，两图不一致。
- **B8 漂移预警线硬编码 0.5**，后端阈值为配置项（`properties.drift.warnThreshold/alertThreshold`）；漂移状态词表前端写 `NORMAL`，后端为 `STABLE`（靠兜底计入“正常”）。
- **B9 计数使用 `formatNumber`（2 位小数）**：Kafka/Flink/ClickHouse 计数与 Lag 显示为 `1,234.00`；应使用整数格式。
- **B10 门控 `CANARY_BLOCKED` 无专属样式**；推荐/门控状态仅显示英文枚举，无本地化。
- **B11 治理能力断层**：`approve/promote/rollback` API 与后端的 `register`、`training/runs`、`training/shadow-comparisons`（GET/POST）接口前端没有任何界面，模型治理在 UI 上是纯只读展示；`governance.champion/challenger/canaryRatio` 未展示。
- **B12 后验请求未传 `horizonMinutes`**，汇总的“评估窗口”因此显示 `0m`；而 KPI 请求按时框传了窗口分钟，两处口径不一致。时框切换也不影响漂移/后验/评分卡（见 §3.12）。
- **B13 `||` 取值导致 0 被忽略**：漂移分 `drift_score || driftScore`、窗口 `horizon_minutes || horizonMinutes` 等对合法 0 值会回落到另一字段（通常无影响，但语义不严谨）。
- **B14 相关性矩阵**：行/列标签来自 store.symbols，数据来自请求时的 symbols 快照，二者在币种列表变更间隙可能错位；负相关被归入“低相关”；请求超过后端上限 20 个币种会被后端 400 拒绝（前端无限制提示）。
- **B15 价格对比 X 轴取首个有数据币种的时间轴**，若各币种 K 线根数/时间不同则对齐错误；图表重绘使用 `deep:true` watch 整个数据对象，开销偏大。
- **B16 页面把 20+ 个面板的状态都塞在一个 918 行 composable 与一份扁平 reactive 集合里**，面板与数据耦合重、无法按需加载；`ModelOutcomePanel` 单文件 800+ 行且存在 5 级脚注（`footnote…fifthFootnote`）拼接超长文本串。
- **B17 `loadAnalysisData` 被直接作为事件回调**，会收到事件参数/值（字符串、MouseEvent）作为选项对象，依赖“解构字符串/事件不报错”的巧合。
- **B18 系统状态标签命名**：“数据延迟”实际由 DQ 分数/覆盖率与管道状态驱动，并非数据时效，且初始（未加载）即显示“延迟”。
- **B19 `useAnalysisWorkbench.js:52-66` 在 `marketStore` 声明前被 computed 引用**（惰性求值所以不报错），顺序脆弱。

### 9. 重设计机会（建议）
1. 以“结论卡”置顶：把多周期共振、风控决策、模型治理决策、DQ 状态的**一句话结论**合成顶部横幅，细节折叠下沉，避免 9 个区块同权重。
2. 面板按需/分层加载（首屏仅主批，治理/慢批在进入视口或展开时才拉），并为各面板提供独立的加载/错误/重试与“上次更新”时间，取代当前静默失败。
3. 把模型治理拆为独立“模型治理”工作区（champion/challenger、门控历史、Registry、审批/晋升/回滚、影子对比），写操作需二次确认并展示服务端操作人。
4. 决策质量覆盖区改为结构化表格/可排序的来源矩阵（来源×指标），代替超长拼接文本；统一率值口径（建议前端内部全部归一为 0~1 并在边界转换）。
5. 回测归因与回测历史联动：从历史行直接“查看归因”（携带 runId），并在深度分析中记忆时框与对比币种。

### 覆盖自检
已读（路径相对 `.migration-backup/vue-baseline/`，2026-10-21 B3-05 动工前补写）：
- 全读：`src/api/analysis.js`、`src/api/analysis.test.js`、`src/api/analysisRequest.test.js`、`src/contracts/analysis.js`、`src/contracts/analysis.test.js`、`src/views/Analysis.vue`、`src/views/Analysis.test.js`（两个用例与断言全文；前 529 行为挂载桩与假数据）、`src/composables/useAnalysisWorkbench.test.js`、`src/features/analysis/components/*.test.js`（4 个）、`src/features/analysis/composables/decisionFeedbackKpi.test.js`、`tests/e2e/analysis-theme.spec.js`。
- 按段读：`src/composables/useAnalysisWorkbench.js` 第 300–719 行（各响应的归一化与三个批次的编排、主批失败即整页错误、其余静默）；其余段落（状态声明、价格对比、轮询定时器）按 §2–§3 的出处行核对。
- 按要点核对（未逐行全读）：`src/features/analysis/AnalysisWorkspace.vue` 与 `components/` 下 10 个 `.vue`/`.css`。这些是呈现层，B3-05 按 09 D14 重新设计、不沿用其布局；业务口径以 §3 为准，实现各面板时再对照对应文件的出处行。
- 用例对照：§7 的 D-A7-01…32 与上列测试文件的用例一一对应；`contracts/analysis.test.js` 与 `views/Analysis.test.js` 原未收录，补为 D-A7-33…35。`components/SymbolSelector.vue` 及其测试属 A 清单（规则 31）。

后端核实（`crypto-api-service`，2026-10-21 在运行中的后端上采样，见 `designs/B3-调查.md`「后端事实」）：`/analysis/report/{symbol}`、`/analysis/timeframe/confluence`、`/analysis/risk/decision`、`/analysis/correlation`、`/analysis/quality-report`、`/analysis/onchain/exchange-flow`、`/analysis/model/{drift,outcomes,scorecard,governance}`、`/cognition/kpi`（普通用户 403）、`/analysis/attribution/{runId}`（不存在为 404、信封 40002）。

---


## 策略配置（/strategies，route name `Strategies`）

> 出处路径相对 `crypto-frontend/src`；后端出处以 `crypto-api-service` 标注。本页是**预警类策略配置**（价格暴涨/暴跌、成交量异常、巨鲸交易）的 CRUD，并非回测用的交易策略（MACD/RSI 等，见回测域）。

### 1. 定位
- 面向运营/分析人员：维护“监控规则”配置（类型 + 交易对 + 阈值参数 + 启停），配置由后端同步到 Flink 引擎生效（`StrategyController.java` 类注释）。
- 访问控制：前端无本页专属角色（见文首“无角色”结论）；403/权限类错误统一落到 `permission-denied` 态并关闭对话框（`features/strategies/StrategiesWorkspace.vue:353-357`）。后端按 tenant 过滤，非管理员只能看到 `user_id` 为空或属于自己的策略（`StrategyServiceImpl.applyTenantFilter`）。

### 2. 数据来源
| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getStrategies` | GET `/strategies` | 页面不传参（`StrategiesWorkspace.vue:340`） | 挂载、点“刷新”、创建/更新/删除/启停成功后 | 无轮询；无分页 | 数组或 `{records}` 均可（`contracts/strategy.js:43-47`）；字段 `id,strategyName,strategyType,symbols,parameters,enabled,triggerCount,lastTriggerTime,description` |
| `createStrategy` | POST `/strategies` | body：`strategyName,strategyType,symbols,parameters,description,enabled`（`StrategiesWorkspace.vue:430-437`） | 对话框“创建” | — | 仅用于成功提示，随后整表重载 |
| `updateStrategy` | PUT `/strategies/{id}` | 同上 body | 对话框“保存” | — | 同上 |
| `deleteStrategy` | DELETE `/strategies/{id}` | — | 二次确认后 | — | 仅成功/失败 |
| `toggleStrategy` | PUT `/strategies/{id}/toggle` | **query** `enabled=true/false`（`api/strategy.js:74-79`，注释强调后端期望 URL 查询参数） | 表格内开关 change | — | 成功后整表重载 |
| `getStrategyDetail` / `validateStrategy` / `getStrategyStatistics` | GET `/strategies/{id}`、POST `/strategies/validate`、GET `/strategies/statistics` | — | **页面未调用**（`api/strategy.js:26,86,98`；仅封装） | — | 后端 statistics 返回 `byType/enabledCount/totalCount`（`StrategyController.java:264-282`） |

- 无 STOMP/实时。后端“无分页参数 → 最多返回 1000 条全量”（`StrategyController.java:62-65`），页面依赖这一行为，所以**没有分页控件**。
- 响应规范化在 contracts 层：`code` 存在且 ≠200 抛错并带 `status`（`contracts/strategy.js:16-18`）；`parameters` 若是 JSON 字符串则解析，解析失败/非对象抛“策略参数响应格式无效”，`null` 归一为 `{}`（`:26-34`）；`enabled` 仅 `true/1/'1'` 视为启用（`:35-36`）。

### 3. 业务规则与派生逻辑
1. **策略类型（前端仅暴露 4 种）**：`PRICE_SPIKE` 价格暴涨、`PRICE_DROP` 价格暴跌、`VOLUME_ANOMALY` 交易量异常、`WHALE_TRADE` 巨鲸交易（`StrategiesWorkspace.vue:145-148, 528-536`）。标签色：SPIKE=danger、DROP=warning、VOLUME=success、WHALE=info，未知=info（`:538-546`）。后端校验另外接受 `PRICE_ALERT/VOLUME_ALERT/WHALE_ALERT/VOLATILITY_ALERT`（`StrategyServiceImpl.validateStrategy`），这些类型的历史记录在列表里会以原始英文名展示且参数以 JSON 文本展示（`:69, 535`）。
2. **各类型参数与取值范围**（输入控件限制，即前端校验口径）：
   - 暴涨/暴跌：`threshold`（%，0.1~50，步长 0.1，精度 1，默认 5）、`timeWindow`（分钟，1~1440，默认 60）（`:169-190, 394-398`）。
   - 成交量异常：`multiplier`（倍，1~10，步长 0.1，默认 3）、`baseWindow`（小时，1~168，默认 24）（`:194-215, 399-403`）。
   - 巨鲸：`minAmount`（USDT，10000~10000000，步长 10000，默认 100000）（`:219-228, 404-408`）。
   - 切换类型会**整体替换** `parameters` 为该类型默认值（`onStrategyTypeChange`，`:392-409`），不保留旧类型参数。编辑时若 `parameters` 为空对象，按类型补默认值（`:380-383`）。
3. **表单规则**：`strategyName` 必填、2~100 字符（blur）；`strategyType` 必填；`symbols` 必填；`description` ≤500 字符（`:317-325`）。参数字段虽声明 `prop="parameters.xxx"`，但 `formRules` 中无对应规则，其范围仅由 `el-input-number` 的 min/max 约束。
4. **交易对**：`symbols` 是单个字符串；`'*'` 表示全部交易对（`SymbolSelector` 的 `prepend-options` 注入“全部交易对”，`:158`），列表以“全部”灰色标签展示，否则蓝色标签显示原值（`:44-47`）。后端校验 symbols 必须在“可采集池”内，否则 validate 失败（`StrategyServiceImpl.validateStrategy`）。
5. **参数摘要列口径**：SPIKE/DROP：`阈值: {threshold||0}%` + `窗口: {timeWindow||0}分钟`；VOLUME：`倍数: {multiplier||0}x` + `基准: {baseWindow||0}小时`；WHALE：`金额: {minAmount||0 的 toLocaleString}`（无币种单位）；其他类型：`JSON.stringify(parameters)`（`:53-70`）。注意 `||0` 会把合法的 0 与缺失同样显示为 0。
6. **启用状态**：开关 `v-model` 直接绑定行对象，change 时调用 toggle，成功后重载整表；失败时把行 `enabled` 回滚为 `!enabled` 并提示（`:496-510`）。提交表单时 `enabled` 归一为布尔（`:428`）。
7. **最后触发**：`lastTriggerTime` 经 `formatDateTime(..., {showDate:true, showSeconds:false})` 格式化，空显示 `-`（`:87-92, 548-550`）；时间口径见文首（无时区后缀按 UTC 解析、浏览器本地显示）。`triggerCount` 原样显示（无格式化，缺失时空白）。
8. **请求竞态**：`strategiesRequestSequence` 序号 + `disposed` 标志；过期响应既不写数据也不动 `loading`（`:328-364`）。卸载后所有后续写操作（提交、删除确认之后、toggle 之后）一律放弃（`:413-418, 443, 448, 453, 470, 478, 482, 497, 501`）。
9. **数据态映射**：permissionDenied → `permission-denied`；loading → `loading`；loadError → `error`（`retryable=true`）；有数据 → `success`；否则 `empty`（`:278-297`）。注意 loading 优先于 error/success，刷新期间已有数据也会呈现 loading 态。
10. **错误信息优先级**：保存/删除/启停失败提示取 `error.response?.data?.message || error.message || 默认文案`（`:459, 489, 506`）；注意 `request` 拦截器已把响应转成 Error，`error.response` 可能不存在（见缺陷）。
11. **加载失败降级**：清空列表（“不显示默认策略”，`:351-352`），显示 `loadError`（来自 `error.message`，兜底“策略列表加载失败，请检查服务状态后重试”）并同时弹出 warning toast（`:359-360`）。

### 4. 界面清单
- **页头操作**：“创建策略”（主按钮，权限被拒时禁用）、“刷新”（带 loading）。
- **加载错误条**：`state==='error'` 时显示红色 alert + “重新加载”按钮（`:15-18`）；权限被拒显示 `LoadErrorPlaceholder` 且隐藏整表（`:20-21`）。
- **策略列表（el-table）**，空文案“尚未配置策略，请使用右上角“创建策略”开始”（`:27`）：
  | 列名 | 字段 | 格式化 | 排序/筛选 | 行操作 |
  |---|---|---|---|---|
  | 策略名称(180) | `strategyName` | 原文 | 无 | — |
  | 策略类型(120) | `strategyType` | 中文名 + 色标签 | 无 | — |
  | 交易对(110) | `symbols` | `*`→“全部” | 无 | — |
  | 策略参数(180) | `parameters` | 见 3.5 | 无 | — |
  | 状态(80) | `enabled` | 开关 | 无 | 切换启停（无二次确认） |
  | 触发(70) | `triggerCount` | 原样 | 无 | — |
  | 最后触发(100) | `lastTriggerTime` | 本地时间，无秒 | 无 | — |
  | 描述(min180) | `description` | 空→`-`，超长 tooltip | 无 | — |
  | 操作(180, 固定右) | — | — | — | 编辑、删除 |
  全表无排序、无筛选、无搜索、无分页。
- **编辑对话框**（600px，标题“创建新策略/编辑策略”）：字段与默认值——名称、类型（选择后动态出参数区）、监控交易对（`SymbolSelector`）、参数（3.2）、描述（3 行 textarea）、“启用策略”开关（新建默认开）。底部“取消 / 创建|保存”（提交中 loading）。对话框关闭（含点遮罩）触发 `resetForm`（`:131`）。
- **删除确认**：`ElMessageBox.confirm`，文案“确定要删除策略"{name}"吗？”，标题“删除确认”，warning 类型（`:472-476`）；取消/关闭静默，其他错误 toast（`:487-491`）。
- **反馈文案**：创建“策略创建成功”、更新“策略更新成功”、删除“策略删除成功”、启停“策略已启用/策略已禁用”。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | `PageShell` `data-state=loading`、`aria-busy=true`，表格 v-loading；刷新时也如此 |
| 空 | `data-state=empty`，表格空文案引导创建；`devLog('暂无策略配置，请创建新策略')`（仅开发日志） |
| 错误 | 红色 alert + “重新加载”（可重试）+ warning toast；列表清空 |
| 权限不足 | `LoadErrorPlaceholder`，隐藏表格；创建按钮禁用；打开对话框/提交/删除/启停全部被前置拦截；若对话框已开则关闭并重置 |
| 陈旧 / 实时断开 | 不适用（无轮询、无实时） |
| 部分失败 | 变更成功但随后的重载失败 → 对话框已关，列表显示为 error 态（变更已落库） |

### 6. 交互与跨页联动
- 无 URL query、无快捷键、无本地持久化、无跨页跳转。`SymbolSelector` 的可选交易对由组件自管（`:378` 注释）。

### 7. 测试揭示的必须行为

> 2026-10-23 为 B4 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **D-S7-01** 权限被拒：不渲染表格、不弹 warning、对话框保持关闭、表单为空（`StrategiesWorkspace.test.js`:96-115）。
- **D-S7-02** 权限被拒：数据态为 `permission-denied` 且 `data=null`（同上）。
- **D-S7-03** 读权限被拒后，**挂起的删除确认不得再提交**（`StrategiesWorkspace.test.js`:139-155）。
- **D-S7-04** 过期的成功读响应不得恢复受限数据（`StrategiesWorkspace.test.js`:159-176）。
- **D-S7-05** 卸载后：确认框晚于页面卸载不得删除（`StrategiesWorkspace.test.js`:180-195）。
- **D-S7-06** 卸载后：晚到的删除失败不得提示（`StrategiesWorkspace.test.js`:198-215）。
- **D-S7-07** 卸载后：晚到的列表响应不得写入（`StrategiesWorkspace.test.js`:367-381）。 有意变更 → 09 M65：读取结果进入查询缓存而不是页面状态：离开页面后到达的读取不写入已卸载的页面，下次进入时直接显示。
- **D-S7-08** 畸形响应（参数 JSON 非法）作为**可重试加载错误**呈现，列表清空、`loadError` 为“策略参数响应格式无效”（`StrategiesWorkspace.test.js`:231-236）。
- **D-S7-09** API 边界已规范化：`parameters` 缺失→`{}`（`StrategiesWorkspace.test.js`:239-258）。
- **D-S7-10** API 边界已规范化：`enabled`→布尔（同上）。
- **D-S7-11** `PageShell` 暴露 `data-state` 与 `aria-busy`（`StrategiesWorkspace.test.js`:261-268）。
- **D-S7-12** 空列表只走 devLog，不展示默认策略（`StrategiesWorkspace.test.js`:271-281）。
- **D-S7-13** 加载失败：清空列表、`devError('加载策略列表失败:', error)`、用户 warning“加载策略列表失败，请检查网络连接”（`StrategiesWorkspace.test.js`:284-297）。 有意变更 → 09 M65：刷新失败时保留已读到的策略并写明「最近一次刷新失败」，不清空列表、不弹全局提示；没有任何读取成功时显示可重试的失败。
- **D-S7-14** 过期响应不得覆盖最新结果（`StrategiesWorkspace.test.js`:300-346）。
- **D-S7-15** `loading` 归最新请求所有（同上）。
- **D-S7-16** 启停失败：以 `(id, 目标布尔)` 调用 API（`StrategiesWorkspace.test.js`:350-364）。
- **D-S7-17** 启停失败后行状态回滚并提示错误信息（同上）。

### 8. Vue 实现中的缺陷与坏味道
- **S1 前后端类型集不一致**：后端接受 8 种类型，前端只能创建/正确展示 4 种；其余类型的既有记录无法在编辑框中正确编辑（类型下拉无对应项、参数区不显示）。
- **S2 参数范围无服务端兜底校验**：后端 validate 仅要求 `parameters` 非空，不校验各键范围；前端范围完全依赖输入控件（可被粘贴/编程绕过）。`formRules` 对 `parameters.*` 无规则（`:317-325`）。
- **S3 `error.response?.data?.message` 兜底可能无效**：拦截器已转为 Error，真实服务端 message 是否保留在 `error.message` 取决于 `utils/request.js`，页面写法与 contracts 层 `status` 抛错方式不一致（待确认，见下）。
- **S4 toggle 成功后整表重载**，期间表格进入 loading 并闪烁；失败回滚手写 `!enabled`，快速连点可能与重载竞态（toggle 无序号保护）。
- **S5 `toggleStrategy` 被 Vue 模板的 `@change` 与 v-model 双向耦合**，必须依赖“v-model 已先改”的隐含顺序（注释 `:508`）。
- **S6 参数摘要 `||0`** 将 0/缺失混同；`minAmount` 无单位；不同类型分支硬编码在模板里，新增类型需改多处。
- **S7 死代码**：`getStrategyDetail/validateStrategy/getStrategyStatistics` 无调用方；`validateStrategy` 未在提交前使用，导致“可采集池”校验只能在保存时以通用错误暴露。
- **S8 “触发”“最后触发”两列在多数据源下的含义**：`triggerCount/lastTriggerTime` 来自策略配置表，是否由 Flink 回写未在前端验证（待确认）。

**待确认**：(a) `request.js` 对非 200 业务码的 Error 是否携带 `response.data.message`（决定 S3）；(b) 后端 `toStrategyConfigViewPage` 的分页结构若被调用，页面 `records` 分支是否覆盖（页面不传分页参数，故当前不触发）；(c) 后端创建后的“默认状态为启用”（Controller 注释）与前端显式传 `enabled` 的优先关系。

### 9. 重设计机会（建议）
1. 建议把列表升级为可搜索/按类型与启停筛选的表，并在行内展示“上次触发 / 触发次数 / 关联告警跳转”，直接连到预警域的历史记录。
2. 建议用“类型注册表”驱动表单与摘要（类型 → 参数 schema、单位、默认值、范围、说明），消除模板分支，并让后端另外 4 种类型可被编辑。
3. 建议保存前调用已存在的 `validate` 接口并把失败原因（交易对不在采集池、参数缺失）定位到具体字段。
4. 建议启停做乐观更新 + 行级 loading，不整表重载；批量启停/禁用。
5. 建议在创建对话框中提供“预览/回测命中次数”的辅助（基于历史 K 线估算阈值触发频次），帮助用户选阈值。

---


## 策略回测（/backtest，route name `Backtest`）

> 出处约定：`Backtest.vue`、`BacktestWorkspace.vue`（简称 WS）、`BacktestConfigPanel.vue`（CFG）、`BacktestResultPanel.vue`（RES）、`BacktestRunHistoryPanel.vue`（HIS）、`api/backtest.js`（API）、`contracts/backtest.js`（CON）的行号均为**各自文件内**行号；后端以 `crypto-api-service/src/main/java/com/crypto/api/` 标注。
> 本页的 `BacktestResultPanel` 同时被模拟盘页复用（见模拟盘域），因此结果面板的指标口径是两页共同契约。

### 1. 定位
面向策略研究员/交易员的“历史回放验证台”：选择内置技术指标策略（MACD/RSI/布林带/KDJ）、币种与时间窗，配置资金/手续费/滑点/仓位后同步跑一次回测，查看收益、回撤、风险调整指标、权益曲线与成交记录；并能从最近回测历史中选 2 条做指标对比，或把一次已持久化的回测“延续”为实时模拟盘账户。
访问控制：路由 `meta` 无 `roles`，所有已登录用户可进（`router/index.js:158-169`，标题“策略回测”、导航组“验证”）；数据可见性由后端按租户+用户隔离（非管理员只能看到 `user_id` 为空或自己的 run，`BacktestRunPersistenceService.canAccessRun/listRecentRuns`）。`views/Backtest.vue` 仅包一层 `BacktestWorkspace`（`Backtest.vue:1-7`）。

### 2. 数据来源

| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `getAvailableStrategies` | GET `/backtests/strategies` | 无 | 页面挂载（WS:275）；告警条“重新读取策略目录”按钮（WS:3-6） | 无轮询；带请求序号，旧响应丢弃（WS:237-260） | 项为字符串或对象；取 `id\|code\|name`（转大写）为 value、`name` 为 label、`description` 含“开发中”则 disabled（WS:244-262）。后端实际返回 `{id:'macd'\|'rsi'\|'bollinger'\|'kdj', name:'MACD Cross Strategy'…, description}`（`BacktestController.getAvailableStrategies`） |
| `createBacktestRun` | POST `/backtests/runs` | body：`strategyType, symbol, startTime(ms), endTime(ms), interval, dataSource, engineMode, initialCash, feeRate, slippageBps, positionSize, strategyParams`（WS:140-153） | 点击“开始回测”且校验通过 | 单次同步请求（后端同步跑完才返回，31 天上限）；无轮询 | 仅取 `runId`（须为 32 位小写十六进制，CON:53-66）；响应中的指标摘要（totalReturn 等）**不被使用** |
| `getBacktestRun` | GET `/backtests/runs/{runId}` | runId 先本地校验 `/^[a-f0-9]{32}$/`，非法直接 reject“回测运行 ID 格式无效”（API:15,67-72） | 创建成功后立刻拉取完整结果 | 无 | 完整 `BacktestResult`：`totalReturn, finalCapital, totalTrades, winRate, maxDrawdown, sharpeRatio, sortinoRatio, calmarRatio, profitFactor, winningTrades, losingTrades, totalFees, totalSlippage, equityCurve[], trades[]`（RES 模板） |
| `getRecentBacktestRuns(20)`（定义在 `api/analysis.js:397-403`，经 CON:41-51 的 `parseRecentBacktestRuns`） | GET `/analysis/backtest/runs/recent` | `limit=20`（后端 clamp 到 1..50） | HIS 挂载；“刷新”按钮 | 无自动刷新，**新回测完成后不会联动刷新**（见 B5） | `runId, strategyType, symbol, totalReturn, maxDrawdown, sharpeRatio, status, createdAt, initialCash, finalCash` |
| `createPaperTradingAccountFromBacktest` | POST `/backtests/runs/{runId}/paper-trading-account` | **无 body**（e2e 断言 `postData()` 为 null：服务端按 runId 读取可信快照，浏览器不得回传参数） | 结果面板“在模拟盘中继续观察” | 无 | 响应经 `parsePaperTradingAccountResponse`，仅取 `accountId` 用于跳转 |
| `getBacktestRunTrades` / `getBacktestRunEquity` / `runBacktest` / `runMACDBacktest` / `runRSIBacktest` | GET `/backtests/runs/{id}/trades`、`/equity`；组合封装 | — | **Vue 页面无调用**（仅测试引用）；页面使用 `getBacktestRun` 内嵌的 `trades/equityCurve` | — | — |

实时：本页无 STOMP/WebSocket 订阅（e2e 虽 mock 了 SockJS/Stomp，仅为全局壳层）。

响应信封与契约（API/CON）：
- 所有 backtest 请求走全局 `utils/request`，**信封里 `code !== 200`（含 401/403/204）一律 reject 且带 `status`**，创建失败时不再拉详情（`backtestResponse.test.js`；CON:11-15）。
- 创建响应缺 `runId` 或 runId 不是 `^[a-f0-9]{32}$` → 抛“回测创建响应格式无效”（CON:53-66）；详情非对象 → “回测详情响应格式无效”（CON:68-74）；trades/equity 非“对象数组” → 抛各自文案（CON:76-86）；历史非“对象数组” → “回测历史响应格式无效”（CON:41-51）；策略目录须为数组且每项为非空字符串或含非空 `id/code/name` 的对象（CON:22-39）。

### 3. 业务规则与派生逻辑

**3.1 表单默认值与参数范围（前端）**（WS:68-86；CFG）
- 默认：策略 `MACD`、交易对 `BTC-USDT`、开始 = 当前时间 − 24h、结束 = 当前时间（页面初始化时求值，之后不再滚动）、数据源 `KLINE`、引擎 `BAR`、周期 `1m`、初始资金 10000、手续费率 0.001、滑点 5 bps、仓位比例 0.95；MACD 12/26/9；RSI 周期 14、超卖 30、超买 70。
- 控件范围：初始资金 1000~10,000,000（步长 1000）；手续费率 0~0.01（4 位小数）；滑点 0~50 bps（整数）；仓位 0.1~1（2 位小数）；MACD 快线 5~20、慢线 20~50、信号线 5~15；RSI 周期 5~30、超卖 10~40、超买 60~90（CFG:86,98,110,121,134,143,152,165,174,183）。K 线周期选项 1m/5m/15m/1h；`engineMode=TICK` 时周期下拉**禁用**（CFG:73）。
- 校验规则（WS:88-97）：strategy/symbol/startTime/endTime/dataSource/engineMode/interval/initialCapital 均 required（trigger change/blur）；其余字段无 rule，仅靠输入控件约束。
- 跨字段：`startTime >= endTime` → warning“开始时间必须早于结束时间”并中止（WS:131-134）。**前端不校验“最长 31 天”**，由后端拒绝（见下 3.6）。
- 只有 MACD、RSI 会组装 `strategyParams`；BOLLINGER/KDJ 发送 `strategyParams:{}`，使用后端默认值（WS:140-171）。
- 时间以 Unix 毫秒发送；`initialCapital` 在 transport 层改名 `initialCash`（类型契约 `tests/types/backtest-api.contract.js` 用 `@ts-expect-error` 钉死：不允许 ISO 字符串时间、不允许 `initialCapital`、策略参数必须放 `strategyParams`、`startTime/endTime` 必填）。

**3.2 运行流程与竞态**（WS:124-199）
1. 校验（`configPanelRef.validate()`，失败返回 false 即中止；卸载后不提交）。
2. `sequence = ++backtestRunSequence`；`loading=true`，**清空**旧结果与 `currentRunId`，`backtestError=false`。
3. `createBacktestRun` → 取 `runResp.runId || runResp.data.runId`；缺失 → `backtestError=true`，toast“回测创建失败”。
4. `getBacktestRun(runId)` → `normalizeBacktestResponse`（WS:222-235）：接受 `{success, result|data}`、含 `totalReturn/equityCurve/trades` 的裸对象、或 `data` 内含 `totalReturn/equityCurve` 的包装；否则视为失败“回测失败”。
5. 成功：写 `backtestResult`、`currentRunId`，并把**提交时**的 `initialCash` 存入 `resultInitialCapital`（之后改表单不会改变结果面板里的初始资金参照），toast“回测完成”。
6. 任一步 `await` 之后，若 `disposed` 或 `sequence` 不是最新 → 直接丢弃（旧运行不得覆盖新结果，也不得把 `loading` 置 false）；卸载后晚到的创建响应不得再请求详情。
7. 异常：`backtestError=true`，`devError('回测错误:', error)`，toast `回测请求失败: ${error.message || '未知错误'}`。
- 数据状态（WS:109-122）：loading → `loading`；`backtestError` → `error`（errorCode `backtest_run_unavailable`，retryable）；有结果 → `success`；否则 `empty`。作为 `PageShell` 的 `data-state` 与 `aria-busy`。

**3.3 结果指标口径（后端为准，前端仅展示）**（`BacktestMetricsCalculator.apply`；`BacktestTradingEngine`）
- **成交模型**：策略在第 t 根 bar 产生信号（对信号做“边沿检测”：同向连续信号只登记一次，HOLD 重置边沿），**在第 t+1 根 bar 的开盘价成交**（无开盘价回落收盘价）；权益按每根 bar 收盘价记录（`BacktestTradingEngine.onBar` 文档）。
- **买入**：现金预算 = `cash × positionSize`，扣除手续费后 `buyAmount = budget/(1+feeRate)`；成交价 = 市价 ×(1+滑点)；手续费 = `buyAmount × feeRate`；全仓位单笔持仓（买入时不叠加判定上限，仅在现金>0 时买）。
- **卖出**：成交价 = 市价 ×(1−滑点)；手续费 = 卖出价值 × feeRate；**盈亏 `profit` = 卖出价值 − 卖出手续费 − 持仓成本（含买入手续费）**；仅 SELL 记录 `profit`，BUY 的 `profit` 为 null。回测结束仍持仓会按末价强平，生成 `signal='FINAL CLOSE'` 的 SELL，计入胜率/盈亏统计。
- `totalReturn`(%) = (最终资金 − 初始资金)/初始资金 ×100（初始资金取权益曲线第一点）；`finalCapital` = 最终现金。
- `totalTrades` = **SELL 笔数**（已平仓回合数），不是 BUY+SELL 行数；`winningTrades/losingTrades` = SELL 且 profit >0 / <0；`winRate`(%) = winningTrades/totalTrades ×100（无 SELL 时为 0）。
- `maxDrawdown`(%)：峰值从**初始资金**起算，逐点 (峰值−当前权益)/峰值 的最大值 ×100（正数，越大越差）。
- `sharpeRatio`/`sortinoRatio`：基于权益曲线**逐 bar 简单收益** `r_i = e_i/e_{i-1} − 1`；Sharpe = mean/总体标准差 × √(年化期数)，Sortino = mean/下行偏差（r<0 的平方均值开方）× √(年化期数)；**无风险利率为 0**；年化期数 = 期数 ×(365/回测天数)（加密市场按 365 天；跨度未知退化为期数）；标准差为 0 → 0。
- `annualizedReturn`(%) = (1+总收益)^(365/天数) − 1（天数 ≤0 或 ≥3650 时取总收益）——前端不展示；`calmarRatio` = 年化收益/最大回撤(小数)，回撤为 0 → 0。
- `profitFactor` = SELL 盈利总和 /|SELL 亏损总和|；**无亏损样本为 null**（表示 N/A，避免 Infinity）。
- `totalFees`、`totalSlippage` 为累计金额（美元）；滑点已体现在成交价中，前端“交易成本”卡为二者相加，仅作信息展示。
- `avgProfit/avgLoss`（相对初始资金的百分比）后端有，前端不展示。

**3.4 结果面板格式化口径**（RES）
- 百分比 `formatPercent`：`null/undefined → '-'`，否则 `Number(val).toFixed(2)+'%'`（RES:251-254）。用于总收益率、胜率、最大回撤（后端已是百分数，不再 ×100）。
- 金额：`$` + `formatNumber`（千分位 2 位）；最终资金 `$…`；交易成本 `$` + (totalFees||0)+(totalSlippage||0)。
- Sharpe/Sortino/Calmar/Profit Factor：`value?.toFixed(2) || '-'`（null/undefined → `-`；0 会显示 `0.00`）。
- 头部标签：`result.totalReturn >= 0` → “盈利”(success)，否则“亏损”(danger)；`Run ` + `currentRunId` 前 8 位。涨跌配色用 `up/down` 令牌（非硬编码红绿）。
- “在模拟盘中继续观察”按钮：仅当 `currentRunId && canContinueInPaperTrading`（默认 true）显示；`creatingPaperAccount` 时 loading。
- 权益曲线（ECharts 折线+面积）：X 轴 = `formatDateTime(point.timestamp, {showDate, showSeconds})`，无时间戳则 `T+i`；Y 轴取 `point.equity`（兼容裸数值）；Y 轴标签 ≥1000 显示 `x.xK`；`markLine` 在 `initialCapital` 处画“初始资金”虚线；tooltip 显示总资产、盈亏金额与盈亏率，**`initialCapital=0` 时盈亏率显示“不可计算”**，不得出现 NaN/Infinity（`BacktestSectionComponents.test.js`）。主题变化与 result 变化触发重绘，用 150ms 节流 + `nextTick`（RES:359-372）。
- 交易记录表：仅当 `trades.length>0` 渲染，高度 400，标题旁“共 N 笔交易”（N = trades 行数，**包含 BUY 与 SELL 行**，与“交易次数”卡口径不同，见 B3）。

**3.5 历史列表与对比**（HIS）
- 数据态优先级：permission-denied > loading > error > success(有行) > empty（HIS:123-142）。无权限（`status/response.status` 为 401/403）时：清空 `runs` 与已选、**不渲染表格**、不可再选；之后非权限错误**保持** permission-denied，直到一次成功刷新才恢复。
- 请求竞态：`fetchSequence` 序号；旧响应（无论成功/失败/权限拒绝）都不得覆盖最新决定；卸载后晚到的响应不写状态、不 devError、也**不会**把 `loading` 复位（`HIS` 测试断言卸载后 loading 仍为 true，属于“不再更新”）。
- 非数组响应 → 抛“回测历史响应格式无效”→ 视为可重试错误（非“空成功”）。
- 选择：最多 2 条；行点击切换选中；复选框在已满 2 条且自身未选时 disabled；只能选当前列表内存在的 runId；刷新后自动剔除已不存在的已选项；失败时清空已选。
- 对比面板（恰好选中 2 条才显示）：标题“运行对比：{idA} vs {idB}”，网格列 = 指标 | Run A | Run B | 差异。指标与方向：总收益(+,越高越好)、最大回撤(越低越好)、Sharpe(越高越好)、初始资金(中性，无配色)、最终资金(越高越好)。差异 = A − B（两位小数，非负带 `+`），**任一为未知则 `--`**。`diffClass`：higherBetter 时差>0 为 better、<0 为 worse；lowerBetter 反之；相等无色。
- 未知值口径 `metricNumber`：仅 number/非空字符串且有限才算数；`null/undefined/''/' '/'invalid'/Infinity/false` → `--`，且不得显示为 0 或“有利差异”。`formatReturn(0)='+0.00%'`，`formatReturn(-1)='-1.00%'`，`formatNumber('1.25')='1.25'`，`formatCash(1000)='1,000.00'`。
- 状态标签：`status==='COMPLETED'` 为 success，其他 info；**后端持久化状态实际为 `SUCCESS`**（见 B1）。
- “标签”：前端**没有**运行标签（tag）功能。后端虽在 `backtest_run_tags` 中写入 `data_version/engine_mode/data_source/data_count/code_version/params_hash/strategy_params/fee_rate/slippage_bps/position_size` 等键（`BacktestRunPersistenceService.persistRunTags`），但无任何 API 将其暴露给前端。页面里的“标签”仅指 `el-tag` 展示（策略类型、状态、Run 短码）。

**3.6 后端校验（前端未镜像，重建时需决定是否前置）**（`BacktestRunController.createRun`、`BacktestParams`）
- `symbol` 非空；`startTime/endTime` > 0；`startTime < endTime`；`endTime−startTime ≤ 31 天`，否则 `BACKTEST_PARAM_INVALID`；`initialCash > 0`（缺省 10000）；`feeRate ∈ [0, 0.1]`（后端上限 10%，前端控件仅 1%）；`slippageBps ≥ 0`（前端 ≤50）；`positionSize ∈ (0,1]`；策略类型不区分大小写，未知类型报错并列出支持集；该区间无历史数据 → “No historical data found for the specified period”。
- 数据规范化：`interval` 缺省 1m；`engineMode` 非 TICK 一律 BAR；`dataSource` 非 TRADE 一律 KLINE。`dataSource=TRADE` 时按成交明细聚合（`TICK` 引擎则逐 tick，`interval` 变为 `tick`）；`KLINE` 读规范化 K 线；最大行数 1,000,000。
- 结果缓存：内存 LRU 200 条、TTL 1 小时，过期后从持久化库回读（`BacktestRunStore`）。

**3.7 “在模拟盘继续观察”流程**（WS:201-220）
- 本地先校验 runId 格式，不合法 → warning“当前回测运行不可用于创建模拟盘”，不发请求。
- 进行中重复点击被忽略（`creatingPaperAccount` 守卫，仅发一次请求）。
- 成功后 `parsePaperTradingAccountResponse` → `router.push({name:'PaperTrading', query:{accountId}})`，**只携带 accountId**。
- 失败：`devError('从回测创建模拟盘失败:')` + toast（`response.data.message || message || '模拟盘账户创建失败'`）；卸载后晚到的成功/失败均不跳转、不提示、不 devError。
- 后端 `startFromBacktestRun` 幂等：同一 runId 已存在可访问的模拟盘账户则直接返回；仅 `status='SUCCESS'` 且有 `paramsJson` 的持久化 run 可作为来源；账户以 `feedMode=REALTIME` 创建并回填 `sourceBacktestRunId/sourceDataVersion/sourceCodeVersion`。

### 4. 界面清单

**页面区块（自上而下）**
1. 页头（由 `PageShell` 提供：标题“策略回测”，描述“基于历史数据复现策略表现，评估收益、回撤与稳健性。”）。
2. 策略目录告警条（`strategyLoadWarning` 非空时，`role="status"`）：warning alert“策略目录暂不可用，当前使用内置策略清单；回测参数与结果不受影响。”+ 按钮“重新读取策略目录”。
3. 左栏（lg=8）“回测参数配置”卡；右栏（lg=16）结果区；窄屏（≤1024）左栏下方留间距。
4. 右栏结果区（`.backtest-result-panel`，带 `data-state`）：
   - 无结果：空态卡，图标 + “配置参数后点击开始回测”。
   - 有结果：①“回测结果统计”指标卡（3 行×4 格）；②“收益曲线”图卡；③“交易记录”表卡（有成交才显示）。
5. 下方通栏“回测历史”卡（`.run-history-card`，带 `data-state`、`aria-busy`）。

**指标卡信息层级（RES）**：主指标（第一行）总收益率(涨跌色)、最终资金、交易次数、胜率；风险行：最大回撤(恒“跌”色)、夏普比率、盈利交易(涨色)、亏损交易(跌色)；次要行：Sortino、Calmar、Profit Factor、交易成本。头部元数据：Run 短码、盈利/亏损标签、“在模拟盘中继续观察”按钮。

**表：交易记录（RES，高度 400，不分页，无排序/筛选）**
| 列 | 字段 | 格式 |
|---|---|---|
| 交易时间(180) | `timestamp` | `formatDateTime` 含日期含秒，本地时区 |
| 方向(100，居中) | `type` | BUY→绿“买入”，其他→红“卖出” |
| 成交价(140，右) | `price` | `$` + `formatPrice`（默认 2 位），等宽加粗 |
| 数量(120，右) | `quantity` | `toFixed(4)`，null → `-` |
| 盈亏(140，右) | `profit` | 仅 SELL 行显示：`>0` 加 `+`，`formatNumber`（2 位）；颜色 up/down/flat；BUY 行显示 `-` |
| 交易信号 | `signal` | 缺省“策略触发”；后端信号如 `MACD BUY`、`FINAL CLOSE` |
行操作：无。

**表：回测历史（HIS，高度 320，行可点击切换选中）**
| 列 | 字段 | 格式/能力 |
|---|---|---|
| 策略(100) | `strategyType` | 标签，缺省 `-` |
| 交易对(110) | `symbol` | 原样 |
| 总收益(100) | `totalReturn` | `+x.xx%`/`-x.xx%`，正/负着色；**唯一可排序列** |
| 最大回撤(100) | `maxDrawdown` | `x.xx%`（警告色），未知 `--` |
| Sharpe(80) | `sharpeRatio` | 2 位小数 |
| 状态(80) | `status` | 标签，仅 `COMPLETED` 为绿 |
| 创建时间(≥150) | `createdAt` | `formatDateTime(showDate, 无秒)`，本地时区 |
| 对比(60，固定右) | — | 复选框，`aria-label="对比运行 {runId}"`，阻止行点击冒泡 |
头部“刷新”按钮；错误态红色 alert“回测历史加载失败，请重试”；空态文案“尚无可对比运行；完成一次策略回测后将在此沉淀历史”；无权限态走共享 `LoadErrorPlaceholder`。

**表单（CFG）**：字段顺序 = 回测策略(下拉，disabled 项带“开发中”标签) → 交易对(`SymbolSelector`) → 开始/结束时间(datetime picker) → 数据源(K线数据/成交明细(Tick)) → 引擎模式(BAR/TICK) → K线周期 → 初始资金 → 手续费率 → 滑点(bps) → 仓位比例 → [MACD 或 RSI 参数分组，随策略切换显示] → “开始回测”主按钮（整行宽，运行中 loading）。可访问性：所有控件有 `aria-label`（回测策略、回测数据源、回测引擎模式、K 线周期、初始资金、手续费率、滑点基点、仓位比例、MACD/RSI 各参数）。

**操作**
- 开始回测：触发校验，不需二次确认；成功 toast“回测完成”，失败 toast 见 3.2。
- 在模拟盘中继续观察：不需二次确认，跳转 `/paper-trading?accountId=…`。
- 重新读取策略目录、刷新历史：直接重试。
- 无破坏性操作（本页不删除/不修改 run）。

### 5. 状态矩阵

| 状态 | 表现 |
|---|---|
| 首次加载（策略目录） | 先用内置 4 策略（MACD/RSI/布林带/KDJ，label 如“MACD 策略”）即时可用；目录到达后**整体替换**列表（若返回空数组则保持内置） |
| 运行中 | `PageShell data-state=loading, aria-busy=true`；运行按钮 loading；旧结果被清空（右栏回到空态/骨架） |
| 空 | 右栏“配置参数后点击开始回测”；历史“尚无可对比运行…”；`PageShell data-state=empty` |
| 错误 | 运行失败：toast + `data-state=error`（retryable），右栏回空态，需用户再次点击运行；历史失败：红色 alert，列表清空，需点“刷新”；策略目录失败：黄色告警条 + 重读按钮 |
| 权限不足 | 仅历史面板有专门分支（permission-denied，不渲染表格、不可选）；运行/创建模拟盘的 401/403 由全局拦截器处理 + toast |
| 数据陈旧 | 无时间戳判定；结果是一次性快照，历史不自动刷新 |
| 实时断开 | 不适用 |
| 部分失败 | 创建成功但详情失败 → 视为整体失败（run 已落库但页面不展示，可从历史看到）；策略目录失败不影响运行；历史失败不影响运行 |
| 卸载后晚到响应 | 全部丢弃，不写状态、不 toast、不跳转 |

### 6. 交互与跨页联动
- URL query：本页**不读取**任何 query。
- 跳出：`/paper-trading?accountId={新建或已存在的账户}`（唯一携带 accountId）。
- 全局选中币种（Pinia）：`SymbolSelector` 组件的行为见该组件；回测表单的 `symbol` 是**页面局部**状态，默认 `BTC-USDT`，不与全局选中币种联动（待确认：`SymbolSelector` 内部是否回写 `marketStore`，因其属共享组件，未纳入本域阅读范围）。
- 与深度分析的联动：深度分析页的“回测归因”需要用户手动粘贴 Run ID（来源于本页历史），**无程序化跳转**（见深度分析 §6/B-建议 5）。
- 无键盘快捷键、无 localStorage 偏好（表单刷新即回默认）。
- 主题：图表颜色取 `readChartTokens(resolvedTheme)`；e2e 暗色主题下页面须无 a11y 违规与截图稳定（`execution-workbenches-theme.spec.js:361-365`）。

### 7. 测试揭示的必须行为

> 2026-10-23 为 B4 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **D-B7-01** 创建 = `POST /backtests/runs` 且 body 原样即传入参数（`api/backtest.test.js`）。
- **D-B7-02** 详情/交易/权益均为 GET `/backtests/runs/{id}[/trades|/equity]`（同上）。 有意变更 → 09 M66：运行详情已含成交与权益曲线，页面只读 `GET /backtests/runs/{id}`，不再单独请求 `/trades`、`/equity`。
- **D-B7-03** 从回测建模拟盘 = `POST …/paper-trading-account` 且**无 data**（同上）。
- **D-B7-04** `runMACDBacktest/runRSIBacktest` 注入 `strategyType` 但**不得改动调用方入参对象**（同上）。
- **D-B7-05** `runBacktest` = 创建后用返回 runId 拉详情（同上）。 有意变更 → 09 M87：提交回测任务，按任务 ID 每 2 秒读任务，任务成功后用它给出的 runId 拉详情。
- **D-B7-06** 创建响应缺 runId 时不再发第二次请求（同上）。 有意变更 → 09 M87：提交响应缺任务 ID 时不读任务、不拉详情。
- **D-B7-07** 创建网络失败原样抛出且不拉详情（同上）。 有意变更 → 09 M87：提交网络失败时写明原因，不读任务、不拉详情。
- **D-B7-08** 策略目录请求为 `GET /backtests/strategies`（同上）。
- **D-B7-09** 畸形目录（`null/{}/false/[null]/['']/[{description}]`）一律抛“策略目录响应格式无效”（同上）。
- **D-B7-10** 信封 `code:403` 抛带 `status:403`（同上）。
- **D-B7-11** create/detail/equity/trades 在业务码 401/403/204 下均 reject 且 `status` 等于该码，即使 data 合法（`api/backtestResponse.test.js`，经真实 transport）。
- **D-B7-12** 创建失败后不发详情请求（只发 1 次）（同上）。 有意变更 → 09 M87：任务失败（如数据不足）时写明后端原因，不拉详情。
- **D-B7-13** 200 时数据原样保留（同上）。
- **D-B7-14** 结果面板的“初始资金”绑定**提交时**的值（提交后改表单不影响，创建参数 `initialCash:10000`）（`BacktestWorkspace.test.js`）。
- **D-B7-15** 校验在卸载后完成则不提交（同上）。 有意变更 → 09 M66：参数校验是同步的，点「开始回测」时立即完成，不存在校验期间离开页面的窗口；有问题时不发送任何请求。
- **D-B7-16** 创建模拟盘的 resolve/reject 在卸载后均不跳转/不提示/不 devError（同上）。
- **D-B7-17** 创建模拟盘进行中重复调用只发一次、只跳转一次（同上）。
- **D-B7-18** 策略目录卸载后 resolve/reject 不改状态（同上）。 有意变更 → 09 M66：目录读取进入查询缓存而不是页面状态：离开页面后到达的目录在下次进入时直接使用。
- **D-B7-19** 策略目录并发时**后发请求结果为准**（旧的晚到被丢弃）（同上）。
- **D-B7-20** 目录失败保留内置列表（含“MACD 策略”）+ 告警条（`role=status`、文案含“当前使用内置策略清单”/“策略目录暂不可用”）+ `devWarn('加载策略列表失败，使用默认列表:', error)`（同上）。
- **D-B7-21** `PageShell` 初始 `data-state=empty`、`aria-busy=false`（同上）。
- **D-B7-22** 合法 runId 才调创建模拟盘，跳转 `{name:'PaperTrading', query:{accountId}}`（同上）。
- **D-B7-23** 非法 runId 触发 warning 且不请求（同上）。 有意变更 → 09 M67：运行 ID 只在合法时才进入地址并显示结果，「在模拟盘中继续观察」只对已打开的合法运行出现；不存在提示「运行 ID 无效」的情形。
- **D-B7-24** 运行失败 `devError('回测错误:', error)` + toast“回测请求失败: <message>”（同上）。 有意变更 → 09 M66：失败原因写在表单下方（后端原因原样保留，数据不足时写明需要多少根 K 线），不弹全局提示。
- **D-B7-25** 并发运行以**最后一次**为准（currentRunId、结果、loading 均属最新）（同上）。 有意变更 → 09 M66：运行期间「开始回测」不可再点，不存在并发运行；运行中显示已用时间。
- **D-B7-26** 创建响应为 `{data:{}}`（无 runId）→ `backtestError=true`、状态 `error`、`retryable=true`（同上）。 有意变更 → 09 M87：提交响应无任务 ID、任务响应无已知状态、或「成功」却无 runId，均按响应格式无效处理，可重新提交。
- **D-B7-27** 卸载后不再请求详情（同上）。 有意变更 → 09 M87：离开页面即停止读任务、不拉详情；任务在后端照常完成，出现在运行历史中。
- **D-B7-28** 权益 tooltip 在初始资金 0 时含“不可计算”，10000 且权益 11000 时含“10.00%”，均不含 NaN/Infinity（`BacktestSectionComponents.test.js`）。
- **D-B7-29** 配置面板渲染“回测参数配置”“MACD 参数”，点击运行按钮发出一次 `run`（同上）。
- **D-B7-30** 结果面板渲染“回测结果统计”“12.34%”“Run run-1234”，无结果时渲染“配置参数后点击开始回测”（同上；该文件另断言 `BacktestAttributionPanel` 只向表格传数组——属深度分析域）。
- **D-B7-31** 历史以 `limit=20` 请求；成功 → `data-state=success`（`BacktestRunHistoryPanel.test.js`）。
- **D-B7-32** 历史：旧请求的成功/拒绝不得覆盖最新的权限判定（同上）。
- **D-B7-33** 历史：401/403（`status` 或 `response.status`）→ permission-denied、数据为 null、不可重试、清空已选、不渲染表格、禁止再选（同上）。
- **D-B7-34** 历史：权限不足后非权限错误仍保持 permission-denied，成功刷新才恢复且已选仍为空（同上）。
- **D-B7-35** 历史：已选与最新行对账（缺失项被剔除，失败时清空并隐藏对比面板）（同上）。
- **D-B7-36** 历史：同一行再次点击取消选中（同上）。 有意变更 → 09 M66：点历史行的「打开」在结果区显示该运行并写入地址；对比由每行的复选框选择（2–4 条）。
- **D-B7-37** 历史：失败 → 清空 `runs`、`data-state=error`、`devError('获取回测历史失败:', error)`（同上）。 有意变更 → 09 M66：刷新失败时保留已读到的历史并写明，暂停对比；没有任何读取成功时显示可重试的失败。
- **D-B7-38** 历史：畸形响应（`{data:{records:[]}}`）→ `loadError=true`、error 状态、错误文案“回测历史响应格式无效”（同上）。
- **D-B7-39** 历史：并发刷新以最新为准（同上）。
- **D-B7-40** 历史：卸载后晚到完成不写状态（同上）。
- **D-B7-41** 历史：未知度量不得显示为 0 或有利差异（见 3.5）；`formatDiff({}, '3', 1)='+2.00'`（同上）。
- **D-B7-42** 页面标题 heading“策略回测”与“回测参数配置”可见（`tests/e2e/backtest-run.spec.js`）。
- **D-B7-43** 策略下拉（combobox 名“回测策略”）可用 Enter 展开并看到选项 MACD（同上）。
- **D-B7-44** 点击运行按钮 → 发出 `POST /api/backtests/runs` → 出现“回测结果统计”，且“总收益率=3.00%”“夏普比率=1.80”“交易次数=3”（同上）。 有意变更 → 09 M66：指标卡「交易次数」改称「平仓回合」，并写明成交条数，两个口径并列。
- **D-B7-45** 出现“在模拟盘中继续观察”，点击后 `POST …/paper-trading-account` **无 body**，URL 变为 `/paper-trading?accountId=…`，模拟盘页显示“来源回测 {runId 前 12 位}”“数据版本 canonical-v1”和免责声明“仅模拟；历史回测不代表未来表现；不会发送真实交易指令。”（同上）。
- **D-B7-46** “收益曲线”卡内有 canvas（同上）。
- **D-B7-47** 每个用例结束后（仍在 /backtest 时）历史卡 `data-state=empty`，且全程无 pageerror / console error（同上）。
- **D-B7-48** 编译期契约见 3.1：时间为毫秒数字；`initialCash` 非 `initialCapital`；策略参数嵌套；runId 为字符串且创建结果必须含 runId（`tests/types/backtest-api.contract.js`）。
- **D-B7-49** 暗色主题下回测页标题与“回测参数配置”可见、无 a11y 违规、截图稳定（`execution-workbenches-theme.spec.js:361-365`）。

### 8. Vue 实现中的缺陷与坏味道（不应带入新实现）
- **B1 历史状态词表错配**：历史行仅 `status==='COMPLETED'` 才显示绿色，而 `listRecentRuns` 返回的是库中持久化状态 `SUCCESS`（`BacktestRunPersistenceService` 持久化 `status("SUCCESS")`；`createRun` 的即时响应才是 `COMPLETED`），因此真实环境里历史行状态永远是灰色 info（e2e 的 mock 历史为空，未暴露）。新实现应统一状态枚举。
- **B2 e2e mock 与真实契约不符**：`backtest-run.spec.js` 的 `mockTrades` 用 `openTime/closeTime/side/pnl/returnRate`，而 UI 与后端 `Trade` DTO 是 `timestamp/type/price/quantity/profit/signal`；mock 下交易表实际渲染成“卖出/无时间”，测试没有断言交易表，掩盖了契约漂移。重建时 mock 应以后端 DTO 为准。
- **B3 “交易次数”与“共 N 笔交易”口径不一致**：指标卡 `totalTrades` = SELL 笔数（回合数），交易表头“共 {trades.length} 笔”= BUY+SELL 行数；盈利/亏损交易数之和等于前者而非后者。
- **B4 历史对比与结果面板字段名不同**：对比用 `finalCash/initialCash`，结果面板用 `finalCapital`；对比缺 `winRate/sortino/calmar/profitFactor/交易次数` 等，指标覆盖远小于结果面板。
- **B5 历史不随新回测刷新**：`BacktestWorkspace` 与 `BacktestRunHistoryPanel` 之间无通信，刚跑完的 run 不会出现在历史里，需手动点“刷新”（甚至第一次进入时若历史为空，跑完后仍显示空态文案“完成一次策略回测后将在此沉淀历史”）。
- **B6 历史行不可打开**：点击行只是切换对比选中，无法查看该历史 run 的详情/权益/交易；`getBacktestRunTrades/getBacktestRunEquity/runBacktest/runMACDBacktest/runRSIBacktest` 均为死代码（仅测试用）。
- **B7 前端校验与后端不一致**：前端无 31 天上限校验（用户可选任意区间，提交后被后端 400 拒绝并只显示“回测请求失败: …”）；前端手续费率上限 1% 而后端 10%；`startTime` 默认值在页面生命周期内固定（不是“最近 24h”的滚动窗口）；`TICK` 引擎模式可与 `KLINE` 数据源组合（后端按 BAR 路径处理，无意义组合未被禁止）；`BOLLINGER/KDJ` 无任何参数 UI。
- **B8 类型联合重复/可疑的容错**：`runBacktest` 同时兼容 `runResp.runId`、`runResp.data.runId`、`{success,result}`、`{data:{totalReturn}}` 多种响应形态，而 API 层已保证 `runId` 与对象形态（`normalizeBacktestResponse` 是死分支堆叠）；且 `detailResp.message` 在 API 层已不可能出现。
- **B9 结果面板 `?.toFixed(2) || '-'`**：写法依赖真值判断，对 `NaN/字符串` 数值会抛错或误判；`profitFactor=null` 与“数据缺失”无法区分，后端明确用 null 表示 N/A，但界面只显示 `-`，无解释。
- **B10 结果面板对 `totalReturn` 未定义时显示“亏损”标签**（`undefined >= 0` 为 false）。
- **B11 成功/错误反馈使用全局 toast**，且卸载后的竞态靠 `disposed` 标志位与手工序号管理（WS、HIS 各写一套），未抽象为通用的“最新请求胜出”机制。
- **B12 `echarts` 注册、格式化函数（formatPercent/formatQuantity 等）内联在 SFC**，结果面板同时服务回测与模拟盘，却用 `currentRunId` 这个名字承载模拟盘 `accountId`（RES 的 prop 语义被滥用，`Run xxxxxxxx` 标签在模拟盘页显示的是账户短码）。
- **B13 标签（tags）后端有落库、前端零暴露**：`backtest_run_tags` 的数据版本/参数哈希/代码版本等可复现性信息无处查看，“运行历史与标签”实际只能看到 8 列摘要。

### 9. 重设计机会（建议）
1. 建议把“运行历史”变为一等公民：回测完成后自动入库并高亮新行，行点击可打开该 run 的完整结果（复用详情/权益/交易接口），对比支持任意 N 条并叠加权益曲线，而不是只能选 2 条看 5 个数。
2. 建议在结果区增加“可复现性”折叠区（数据版本、代码版本、参数哈希、费率/滑点/仓位、数据区间与行数），把后端已写入的 tags 通过新只读接口展示，并允许“用同样参数再跑一次/调整参数再跑”。
3. 建议表单做成“策略注册表”驱动：按策略显示参数 schema（含布林带/KDJ），在前端镜像后端范围校验（31 天上限、费率 ≤10%、TICK 时禁用周期并限定 TRADE 数据源），并提供 1d/7d/30d 快捷时间窗。
4. 建议统一指标口径展示：在指标卡标注定义（Sharpe 无风险利率=0、基于逐 bar 收益、回撤基于初始资金起算、胜率=平仓回合胜率），profitFactor 为 null 时显示“无亏损样本”，并把“交易次数”改为“平仓回合数”，与交易表口径对齐。
5. 建议把运行改为任务化体验（后端同步执行大区间会长时间阻塞）：提交后显示进度/可取消，并在导航离开后仍可从历史找回结果；回测→模拟盘、回测→深度分析归因均提供一键跳转并携带 runId。

### 覆盖自检
已读（路径相对 `crypto-frontend/`）：`src/views/Backtest.vue`、`src/features/backtest/BacktestWorkspace.vue`、`src/features/backtest/BacktestWorkspace.test.js`、`src/features/backtest/components/BacktestConfigPanel.vue`、`…/BacktestResultPanel.vue`、`…/BacktestRunHistoryPanel.vue`、`…/BacktestRunHistoryPanel.test.js`、`…/BacktestSectionComponents.test.js`、`src/api/backtest.js`、`src/api/backtest.test.js`、`src/api/backtestResponse.test.js`、`src/contracts/backtest.js`、`tests/e2e/backtest-run.spec.js`、`tests/types/backtest-api.contract.js`、`src/api/analysis.js`（仅 `getRecentBacktestRuns`/`getBacktestAttribution` 片段）、`src/router/index.js`（backtest 路由段）、`src/utils/dataState.js`（状态枚举与 `isPermissionError`）、`tests/e2e/execution-workbenches-theme.spec.js`（backtest 相关行 94-97、361-365）。
后端核实（`crypto-api-service/src/main/java/com/crypto/api/`）：`controller/BacktestRunController.java`、`controller/BacktestController.java`、`controller/AnalysisAdvancedController.java`（`/backtest/runs/recent`、归因片段）、`dto/BacktestParams.java`、`dto/BacktestResult.java`、`dto/Trade.java`、`dto/EquityPoint.java`、`service/support/BacktestMetricsCalculator.java`、`service/support/BacktestTradingEngine.java`（onBar/executeBuy/executeSell/closePosition）、`service/support/BacktestDataService.java`（规范化与数据装载）、`service/support/BacktestRunPersistenceService.java`（canAccessRun/listRecentRuns/tags/status）、`service/BacktestRunStore.java`（容量/TTL）、`service/strategy/*`（仅参数键名 grep）、`entity/BacktestRunTag.java`。
未读/未完整读：`SymbolSelector.vue`、`LoadErrorPlaceholder.vue`、`PageShell`（共享组件，不属本域，仅依赖其 `data-state` 透传；`SymbolSelector` 是否回写全局币种已标“待确认”）；`BacktestService.java`（遗留回测路径，当前控制器走 `TradingStrategyRegistry`，未纳入）；各策略 `*.java` 的信号细节（只核对了参数键名与默认由后端承担）。


## 模拟盘（/paper-trading，route name `PaperTrading`）

> 出处约定：`PaperTradingWorkspace.vue`（简称 PW）、`api/paperTrading.js`（API）、`contracts/paperTrading.js`（CON）行号均为**各自文件内**行号；`views/PaperTrading.vue` 仅包一层 `PaperTradingWorkspace`（`PaperTrading.vue:1-7`）。后端路径相对 `crypto-api-service/src/main/java/com/crypto/api/`。
> 本页**复用回测域的 `BacktestResultPanel`**（指标卡、权益曲线、交易记录表的口径见回测域 §3.3/§3.4/§4），传入 `title="模拟盘绩效"`、`empty-description="启动模拟盘后等待实时 Bar"`、`can-continue-in-paper-trading=false`、`current-run-id=accountId`（PW:236-243）。

### 1. 定位
面向策略验证用户的“只读模拟盘”：用与回测**同一套撮合/指标引擎**，以实时行情 Bar（或手动构造的调试 Bar）逐根推进一个虚拟账户，观察资金、成交与绩效；既可手动新建账户，也可接收从回测页“在模拟盘中继续观察”创建的来源账户（带回测溯源披露）。账户 `advisoryOnly=true`，**永不发送真实交易指令**。
访问控制：路由 `meta` 无 `roles`（`router/index.js:170-181`，标题“模拟盘”、导航组“验证”）；后端账户按 租户 + 用户 隔离（非管理员只能访问 `user_id` 为空或自己的账户，`PaperTradingPersistenceService.selectAccessiblePosition`）；不存在或无权访问统一返回 `BACKTEST_RUN_NOT_FOUND`“paper trading account not found”。

### 2. 数据来源

| 调用（api 函数名） | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `startPaperTradingAccount` | POST `/paper-trading/accounts` | body = `{symbol, strategyType, interval, initialCash, feeRate, slippageBps, positionSize}`（整份 `accountForm` 展开，PW:299-307,374） | 按钮“启动模拟盘 / 按当前配置重新启动” | 无 | 整个快照（见下“快照字段”）；`accountId` 必须为非空字符串，否则“模拟盘账户响应格式无效”（CON:8-28） |
| `getPaperTradingAccount` | GET `/paper-trading/accounts/{accountId}` | `accountId` 取自 `route.query.accountId`（仅字符串才接受，PW:326-329） | **仅**页面挂载时，及错误 alert 内“重新读取”按钮 | **无轮询、无手动“刷新”按钮**（见 B2） | 快照；并取 `symbol/strategyType/interval/initialCash` 回填表单与 `activeAccountConfig`（PW:342-350） |
| `feedPaperTradingRealtimeBar` | POST `/paper-trading/accounts/{id}/feed/realtime` | body = `{interval: 会话周期, signalSource: 'SYSTEM'}`（PW:402-405） | 实时模式下按钮“拉取最新实时 Bar” | 手动触发，一次一根 | 返回新快照整体替换 `snapshot` |
| `feedPaperTradingBar` | POST `/paper-trading/accounts/{id}/bars` | body = `{timestamp: Date.now(), open, close, signal, signalLabel:'MANUAL <signal>', feedMode:'MANUAL_DEBUG', interval, signalSource:'MANUAL', dataSource:'MANUAL', dataFreshnessMs:0}`（PW:437-448） | 调试模式下按钮“写入 Bar” | 手动触发 | 同上 |
| `trackKpiEvent`（`api/cognition.js:228-258`） | POST `/cognition/kpi/event` | `eventType:'paper_trading_signal'`，见 §3.6 | 每次**成功**喂 Bar 后，旁路 fire-and-forget | 失败仅 `devWarn('记录模拟盘 KPI 失败:')`，不影响主流程 | — |
| `getPaperTradingPerformance` / `getPaperTradingTrades` | GET `…/performance`、`…/trades` | — | **Vue 页面无调用**（仅 API 测试引用）；页面直接用快照里的 `result`（含 `trades/equityCurve`） | — | — |

快照（`PaperTradingSnapshot`）字段（后端 `service/support/PaperTradingSnapshot.java`）及页面使用：
`accountId`(必需)、`symbol`、`strategyType`、`status`(恒 `RUNNING`，页面**不使用**)、`advisoryOnly`(→“只读模拟”标签)、`initialCash`、`result`(= `BacktestResult`，同回测结果字段，交给结果面板)、`updatedAt`(不使用)、`feedMode`(KPI 用)、`interval`、`lastBarTimestamp`(→“最新 Bar”)、`signal`、`signalSource`(→“信号来源”)、`dataSource`(→“行情来源”)、`dataFreshnessMs`(→“数据新鲜度”)、`sourceBacktestRunId/sourceDataVersion/sourceCodeVersion`(→来源披露卡)。`engineState/params` 被 `@JsonIgnore`，前端拿不到**手续费率/滑点/仓位比例**（见 B6）。

实时：页面**无** STOMP/WebSocket 订阅。后端另有“自动喂数调度器”在无人值守时推进账户（§3.4），但前端不会感知——只有再次 GET/喂 Bar 才能看到最新数据。

### 3. 业务规则与派生逻辑

**3.1 账户启动参数**（PW:299-307；后端 `PaperTradingService.start/toParams`、`PaperTradingStartRequest`）
- 表单默认：交易对 `BTC-USDT`、策略 `MANUAL`、实时周期 `1m`、初始资金 10000、手续费率 0.001、滑点 5 bps、仓位比例 0.95。
- 控件范围：策略选项 `MANUAL`(手动信号)/`MACD`/`RSI`；周期 1m/5m/15m；初始资金 ≥1（步长 1000，无上限）；仓位 0.01~1（步长 0.05）；手续费率 0~0.1（步长 0.0005，4 位小数）；滑点 ≥0（步长 1，无上限）。无表单 rules、无提交前校验。
- 后端校验：`symbol` 非空；`initialCash > 0`（缺省 10000）；`feeRate ∈ [0,0.1]`；`slippageBps ≥ 0`；`positionSize ∈ (0,1]`；策略类型 trim+大写，缺省 `MANUAL`；周期 trim+小写，缺省 `1m`。成交引擎对越界仓位回落 0.95，手续费缺省 0.001、滑点缺省 5。
- 每次点击“启动/重新启动”都**创建新账户**（新 `accountId`，旧账户仍保留在后端），页面切换到新账户；`activeAccountConfig` = 提交时的表单副本（PW:374-380）。
- `startAccount` 使用 `accountRequestSequence`：与来源账户加载（`loadAccountFromRoute`）、其他启动共用同一序号——**最后发起者胜出**，旧响应（包括晚到的路由账户）不得覆盖新账户，也不得复位 `starting`（测试断言：路由账户晚到不能覆盖手动启动，表单保持手动值，`starting=false`）。
- 成功 toast“模拟盘已启动”；失败 toast `error.message || '模拟盘启动失败'`。

**3.2 来源账户加载**（PW:326-359）
- 仅在 `route.query.accountId` 为字符串时执行（挂载时读取一次，**非响应式**）。成功后：`accountId/snapshot` 赋值，`activeAccountConfig={symbol,strategyType,interval,initialCash}` 并 `Object.assign` 回填表单（所以用户看到的是该账户的交易对/策略/周期/初始资金）。
- 失败：`accountLoadError=true`，`devWarn('读取来源模拟盘账户失败:')`，toast `response.data.message || message || '模拟盘账户不可用'`；页面保持可用，可直接用当前表单启动新账户；告警条“来源模拟盘账户读取失败 / 请重试，或直接使用当前配置启动新的模拟盘会话。”+“重新读取”。
- 数据状态（PW:277-290）：`starting`→loading；`accountLoadError`→error（errorCode `paper_trading_account_unavailable`，retryable）；有 `accountId`→success；否则 empty。`PageShell` 的 `data-state` 在启动中强制为 loading，`aria-busy=starting`。
- 来源披露卡（`snapshot.sourceBacktestRunId` 存在时）：“来源回测 {runId 前 12 位}”、“策略 {strategyType} · {symbol} · {interval}”、“数据版本 {sourceDataVersion || 'UNKNOWN'}”、“仅模拟；历史回测不代表未来表现；不会发送真实交易指令。”（`role="note"`）。`sourceCodeVersion` 后端提供但页面不展示。

**3.3 喂 Bar：两种模式**（PW:391-469）
- 模式开关 `feedMode`（页面本地状态，默认 `REALTIME`，切换不发请求）：
  - **实时模式**：按钮“拉取最新实时 Bar”。请求带会话周期（`activeAccountConfig.interval`，**不受之后表单编辑影响**——测试：启动后改表单周期为 15m，仍发 `1m`）与 `signalSource:'SYSTEM'`。后端取该交易对该周期**最新一根 K 线**（`REALTIME_KLINE`，`open/close` 取自 K 线，缺 open 用 close）；若无 K 线，回退到“融合快照 tick”（`FUSED_TICKER`，仅接受 `FUSED_SNAPSHOT` 来源、价格>0、更新时间不晚于当前，open=close=price）；两者都没有 → 业务错误“realtime paper trading feed has no market data for {symbol}”。`dataFreshnessMs` = 当前时间 − Bar 时间戳。
  - **调试（手动）模式**：输入开盘价、收盘价（≥0，步长 10，默认均为 100）与信号分段控件（BUY/HOLD/SELL，默认 HOLD），点“写入 Bar”。Bar 时间戳 = 点击时 `Date.now()`；`dataSource='MANUAL'`、`dataFreshnessMs=0`、`signalSource='MANUAL'`、`signalLabel='MANUAL <信号>'`。**请求发出时就固化所选信号**（之后改分段控件不影响 KPI 记录的信号，测试断言）。
- 并发守卫：`starting/submitting/realtimeSubmitting` 任一为真时，另一种喂 Bar 直接返回（手动与实时写操作**不得重叠**；测试断言实时进行中调用手动不会发 `feedPaperTradingBar`，完成后才可）。无 `accountId` 时 warning“请先启动模拟盘”。
- 旧账户保护：响应回来时若 `accountId` 已变化（用户期间重启了新账户），结果与错误 toast 均被丢弃；卸载后同理（不写 snapshot、不发 KPI、不 toast）。
- 响应校验：快照缺 `accountId` 或非对象 → 抛“模拟盘响应格式无效”，**保留上一份有效快照**，不发 KPI，toast 为 `error.message`。
- 成功 toast：实时“实时 Bar 已写入”，手动“Bar 已写入”；失败 `error.message || '实时 Bar 写入失败' / 'Bar 写入失败'`。
- 后端撮合语义（`PaperTradingEngine.onBar` → `BacktestTradingEngine.onBar`，与回测同引擎）：
  - 时间戳 ≤ 账户已处理的最后一根 Bar 时间戳 → **静默忽略并返回原快照**（重复/过期 Bar 幂等，不产生成交、不报错）。
  - 信号规范化：仅 `BUY/SELL/HOLD`，其他/空 → `HOLD`。信号做边沿检测，**登记后在下一根 Bar 的开盘价成交**；权益按本 Bar 收盘价记录。
  - 买卖、手续费、滑点、盈亏、绩效指标全部与回测相同（见回测域 §3.3）；手动 Bar 的 `feedMode` 被记录进账户（`MANUAL_DEBUG`），因此**一次手动喂 Bar 会把账户的 feed_mode 改为 `MANUAL_DEBUG`**，使其脱离自动喂数候选（见 §3.4）。
  - 页面不展示“当前持仓”：持仓只能间接从权益曲线末点的 `position` 或成交表推断（前端未使用该字段）。

**3.4 自动喂数（后端）**（`PaperTradingAutoFeedScheduler`、`PaperTradingAutoFeedProperties`、`PaperTradingPersistenceService.listRealtimeFeedCandidates`）
- 配置：`crypto.paper-trading.auto-feed.enabled`（默认 true）、`intervalMs`（默认 60000，`fixedDelay`）、`maxAccountsPerCycle`（默认 20）。
- 候选账户 = 库中 `feed_mode='REALTIME'` 的账户，按 `updated_at` 升序取前 N（公平轮转）。账户进入 REALTIME 的途径：①从回测创建（`startFromBacktestRun` 显式设 `REALTIME`）；②用户至少手动成功拉取过一次实时 Bar。**手动启动后从未拉过实时 Bar 的账户不会被自动喂数**；手动喂过调试 Bar 的账户会被改回 `MANUAL_DEBUG` 而退出。
- 每个账户：行锁加载 → 取最新 Bar；**仅接受 `REALTIME_KLINE`**（`FUSED_TICKER` 回退一律跳过，计 `skipped_no_kline`）；Bar 时间戳 ≤ 账户 `lastBarTimestamp` → 跳过（`skipped_no_new_bar`）；否则推进引擎、保存快照、服务端写入与前端同构的 `paper_trading_signal` KPI 事件（额外键 `trigger:'AUTO_FEED_SCHEDULER'`）。指标计数器 `paper_trading.auto_feed.account{outcome=fed|skipped_*|failed}`。
- **信号恒为 HOLD**：实时喂数（手动实时与调度器）调用 `latestBar(…, request, …)` 时只设置 `signal=request.signal`，而前端不传 `signal`、调度器传 `null` → 规范化为 `HOLD`；`PaperTradingEngine` 内部没有策略计算（不依赖 `TradingStrategyRegistry`）。因此 **`strategyType=MACD/RSI` 在模拟盘中只是标签，实时/自动喂数不会产生任何 BUY/SELL 成交**，唯一能成交的路径是调试模式手动选 BUY/SELL（见 B1）。

**3.5 派生展示（实时喂数状态卡）**（PW:315-324,557-564）
- 状态标签：`accountId` 存在 → `RUNNING`(绿)，否则 `IDLE`(灰)；**不读后端 `status`**。
- 模式：`feedMode==='REALTIME'` →“实时模式”，否则“调试模式”（页面本地选择，不反映账户实际 feedMode）。
- 周期：`activeAccountConfig.interval`，缺省回退表单当前值。
- 数据新鲜度 `formatFreshness(ms)`：`null/undefined/非有限` → `-`；<1000 → `N ms`；<60s → `x.x 秒`；否则 `N 分钟`（取整）。**这是喂 Bar 当时的快照值，不会随时间增长**。
- 信号来源：`snapshot.signalSource || 'SYSTEM'`（`defaultSignalSource()` 恒返回 `SYSTEM`）。行情来源：`snapshot.dataSource`，缺省时实时模式 `-`、调试模式 `MANUAL`。最新 Bar：`lastBarTimestamp` → `formatDateTime(含日期含秒)`（本地时区），无则 `-`。

**3.6 KPI 埋点**（PW:471-518；契约与后端调度器同构）
- 每次成功喂 Bar 后调用 `trackKpiEvent({eventType:'paper_trading_signal', alertId:null, symbol, latencyMs(请求起止耗时), extra})`，`extra` 键：`source:'paper-trading'`、`accountId`、`feedMode`、`signal`、`signalSource`、`dataSource`、`dataFreshnessMs`、`interval`、`advisoryOnly`、`lastBarTimestamp`、`decisionTraceId`、`decisionTriggerTimestamp`、`strategyType`、`resultTotalReturnPct`、`resultMaxDrawdownPct`、`resultWinRatePct`、`resultTotalTrades`、`resultFinalCapital`。数值经 `toFiniteNumberOrNull`（非有限→null）。
- 取值优先级：快照字段 > 本次请求回退值（`fallback`）> 会话配置。
- `decisionTraceId` = `paper:{accountId}:{symbol}:{interval}:{triggerTimestamp}:{signalSource}:{signal||UNSPECIFIED}`，各段 `trim` 并将非 `[A-Za-z0-9_.-]` 字符替换为 `_`，空值 → `UNSPECIFIED`。示例（测试）：`paper:paper-1234567890:BTC-USDT:1m:1781858580000:MODEL:HOLD`；手动 Bar 的触发时间戳取快照 `lastBarTimestamp ?? 本次 Date.now()`。
- KPI 失败不影响主流程。KPI 在“快照校验失败”时**不发送**。

### 4. 界面清单

**页面区块（左右两栏，左 280~360px，右自适应）**
- 左栏
  1. 卡“模拟盘会话”（头部：标题 + 当 `advisoryOnly` 时“只读模拟”标签）：交易对（`SymbolSelector`）、策略、实时周期、初始资金/仓位比例（同一行）、手续费率/滑点 bps（同一行）、整行主按钮（有 `accountId` 时文案“按当前配置重新启动”，否则“启动模拟盘”，启动中 loading）；来源账户读取失败时的 warning alert + “重新读取”；有账户时的“会话条”：`Account {accountId 前 12 位}` + “当前会话固定使用 {activeAccountConfig.symbol}”。
  2. 卡“实时喂数状态”（头部：`RUNNING/IDLE` 标签）：实时模式/调试模式切换按钮；6 个状态格（模式、周期、数据新鲜度、信号来源、行情来源、最新 Bar）；其下根据模式显示“拉取最新实时 Bar”（无账户时 disabled）或手动 Bar 表单（开盘价、收盘价、信号分段 BUY/HOLD/SELL、“写入 Bar” 按钮，无账户时 disabled）。
- 右栏
  1. 来源披露卡（仅来源账户）。
  2. `BacktestResultPanel`（“模拟盘绩效”）：见回测域——12 个指标卡（总收益率、最终资金、交易次数、胜率、最大回撤、夏普比率、盈利/亏损交易、Sortino、Calmar、Profit Factor、交易成本）、“收益曲线”（初始资金参照线 = `activeAccountConfig.initialCash || accountForm.initialCash`）、“交易记录”表（时间/方向/成交价/数量/盈亏/信号）；无结果时空态“启动模拟盘后等待实时 Bar”。头部 Run 标签显示的是 **accountId 前 8 位**（复用 `currentRunId` 入参），且不显示“在模拟盘中继续观察”按钮。
- 表格：无自有表格；成交表为结果面板的交易记录表（列定义见回测域）。**页面没有独立的“持仓”表**，也没有“成交/绩效”分页或历史账户列表。

**操作**
- 启动/重新启动：无二次确认（会新建账户并丢弃当前页面会话的展示，旧账户仍在后端）。
- 切换实时/调试：纯本地。
- 拉取实时 Bar / 写入 Bar：无二次确认；成功/失败 toast；按钮在 `starting` 或对向写操作进行中时短路。
- 无停止/暂停/删除账户、无重置、无导出。

### 5. 状态矩阵

| 状态 | 表现 |
|---|---|
| 首次进入（无 query） | `data-state=empty`；状态标签 `IDLE`；喂 Bar 按钮 disabled；右栏空态“启动模拟盘后等待实时 Bar” |
| 来源账户加载中 / 启动中 | `data-state=loading`、`aria-busy=true`，启动按钮 loading |
| 来源账户读取失败 | `data-state=error`（retryable）+ warning alert 与“重新读取”；toast；页面其余功能可用（可直接新开账户） |
| 喂 Bar 中 | 对应按钮 loading；另一模式的写操作被短路 |
| 喂 Bar 失败 / 响应格式无效 | toast，**保留上一份有效快照**；账户已切换或页面已卸载则静默 |
| 空快照（新账户尚无 Bar） | 结果面板显示后端给出的初始 `result`（指标 0 值、无交易）；“最新 Bar -”、新鲜度 `-` |
| 权限不足 | 无专门分支；401/403 由全局拦截器处理，页面仅以 toast 呈现 |
| 数据陈旧 | 无陈旧判定；新鲜度只是喂 Bar 时刻的静态值；后台自动喂数的新 Bar 不会自动出现在页面（见 B2） |
| 实时断开 | 不适用（无连接）；无行情时后端返回业务错误，页面以 toast 展示 |
| 卸载后晚到响应 | 丢弃（不写快照、不 toast、不发 KPI） |

### 6. 交互与跨页联动
- URL query：`accountId`（字符串）——来自回测页“在模拟盘中继续观察”；挂载时读取一次。**启动新账户后不会把新 `accountId` 写回 URL**，刷新页面即丢失会话（见 B3）。
- 本地持久化：无（localStorage/表单均不保存）。
- 与回测页：回测结果 → `POST …/paper-trading-account` → `/paper-trading?accountId=…` → 页面读取账户并显示来源披露；该创建幂等（同一用户同一 run 重复点击返回同一账户）。
- 与决策质量/认知域：每次喂 Bar 写 `paper_trading_signal` KPI，供决策质量事实表消费（后端注释：`/api/cognition/kpi` 与 `ads_decision_trace_event`）。
- 主题：e2e 断言暗色主题下 `.feed-status-item` 背景等于语义令牌 `--color-bg-elevated`；a11y 无违规；截图稳定（`execution-workbenches-theme.spec.js:367-383`）。
- 无键盘快捷键。

### 7. 测试揭示的必须行为

> 2026-10-23 为 B4 拆为原子条目并编号（内容不增不减，出处保留在每条末尾）。

- **D-P7-01** 创建 `POST /paper-trading/accounts`（body 原样）（`api/paperTrading.test.js`）。
- **D-P7-02** 读取/绩效/成交为 GET `…/accounts/{id}`、`/performance`、`/trades`（同上）。 有意变更 → 09 M67：页面只读 `GET /paper-trading/accounts/{id}`：快照已含绩效与成交，不再请求 `/performance`、`/trades`。
- **D-P7-03** 手动 Bar → `POST …/bars`、实时 Bar → `POST …/feed/realtime`（body `{interval, signalSource}` 原样），两者是**不同端点**（同上）。
- **D-P7-04** 所有操作都解包后端 `{code:200,data}`（同上）。
- **D-P7-05** 创建/读取/两种喂 Bar 在 `data:null` 时一律抛“模拟盘账户响应格式无效”（绩效与成交仅解包，不做账户校验）（同上）。
- **D-P7-06** 旧账户的实时/手动喂 Bar 失败，在用户已重启新账户后不得 toast，也不得覆盖新账户快照（`PaperTradingWorkspace.test.js`）。
- **D-P7-07** 手动与实时写操作不重叠（实时未完成时手动被忽略，完成后手动可发 1 次）（同上）。
- **D-P7-08** 手动 Bar 的 KPI 记录的是**提交瞬间**的信号（提交后改表单不改变）（同上）。
- **D-P7-09** 初始 `data-state=empty`、`aria-busy=false`（同上）。
- **D-P7-10** 路由携带 `accountId` 时：调用 `getPaperTradingAccount('paper-source-123')`，`accountId` 与表单（symbol/strategyType/interval/initialCash）被回填（同上）。
- **D-P7-11** 路由携带 `accountId` 时显示“来源回测 aaaaaaaaaaaa”“数据版本 canonical-v1”和完整免责声明（同上）。
- **D-P7-12** 启动：请求体包含 `symbol:'BTC-USDT'`、`strategyType:'MANUAL'`；页面显示账户短码（同上）。
- **D-P7-13** 手动写 Bar 的请求含 `signal` 与 `feedMode:'MANUAL_DEBUG'`（同上）。
- **D-P7-14** 手动 Bar 的 KPI 键集完整且 `decisionTraceId` 匹配 `^paper:<id>:BTC-USDT:1m:\d+:MANUAL:BUY$`，`resultTotalReturnPct=2.5` 等从结果取数；页面展示结果值（同上）。
- **D-P7-15** 晚到的路由账户加载不得覆盖手动启动的账户，且 `starting` 最终为 false，表单保持手动值（同上）。
- **D-P7-16** 实时模式：页面含“实时喂数状态/实时模式/调试模式/数据新鲜度/信号来源”（同上）。
- **D-P7-17** 实时请求使用**会话启动时的周期**（改表单不影响）（同上）。
- **D-P7-18** 实时 KPI 的 `decisionTraceId` 为 `paper:paper-1234567890:BTC-USDT:1m:1781858580000:MODEL:HOLD`，`dataFreshnessMs=1200`；页面显示 `MODEL`、`REALTIME_KLINE`（同上）。 说明：真实后端的实时喂数写 `signalSource=SYSTEM`（本地栈采样），重建按真实值测试，轨迹为 `…:SYSTEM:HOLD`、页面显示 `SYSTEM`；行为不变。
- **D-P7-19** 手动/实时响应无效（`{data:{result:{}}}` / `{data:null}`）：快照对象保持不变（同一引用），不发 KPI（同上）。
- **D-P7-20** 卸载后晚到的实时响应不写快照、不发 KPI（同上）。
- **D-P7-21** 回测→模拟盘：URL 为 `/paper-trading?accountId=<id>`，页面显示“来源回测 {前12位}”“数据版本 canonical-v1”及免责声明；创建来源账户请求无 body（`tests/e2e/backtest-run.spec.js` 跨页部分）。
- **D-P7-22** `/paper-trading` 标题 heading“模拟盘”、首个 `.feed-status-item` 可见且背景 = `--color-bg-elevated`、无 a11y 违规、截图稳定（`tests/e2e/execution-workbenches-theme.spec.js:367-383`）。 有意变更 → 09 M67：状态格不再有 `.feed-status-item` 类名与固定底色；暗 / 亮主题的 axe 扫描覆盖状态区。
- **D-P7-23** 全程无“响应…无效/格式/契约错误”类 console 输出（同上）。

### 8. Vue 实现中的缺陷与坏味道（不应带入新实现）
- **B1 策略选项名不副实**：`MACD/RSI` 只是账户标签，后端 `PaperTradingEngine` 不计算策略信号；实时/自动喂数的信号恒为 `HOLD`，账户永远不会自动交易（页面副标题“以实时 Bar 驱动回测撮合口径，跟踪持仓、成交与绩效”也易造成误解）。若产品意图是“策略驱动模拟盘”，这是**功能缺口**而非可原样复刻的行为。
- **B2 无轮询且无只读刷新**：后端调度器每 60s 自动推进 REALTIME 账户，但页面从不重新读取；“拉取最新实时 Bar”实际是**写操作**（推进引擎），用户没有“只刷新不推进”的入口，来源账户页面也不会随后台喂数更新。
- **B3 会话不可恢复**：`startAccount` 成功后不更新 URL，刷新/回退会丢失会话；`route.query.accountId` 只在挂载时读一次，同页路由参数变化不会重新加载；没有账户列表，旧账户只能靠记住 ID。每次“重新启动”都会遗留一个新账户，REALTIME 账户还会继续被后台自动喂数。
- **B4 忽略的 Bar 仍提示成功**：后端对重复/过期 Bar（时间戳 ≤ 最后一根）静默返回原快照；若实时 K 线尚未出新根或手动连点，页面照样 toast“实时 Bar 已写入 / Bar 已写入”，并发出一次 KPI（带旧 `lastBarTimestamp`），造成虚假成功与重复埋点。
- **B5 新账户首屏指标失真（后端缺陷，前端直接展示）**：权益曲线为空时 `BacktestMetricsCalculator` 把初始资金回落为 10000，若账户 `initialCash≠10000`（如 50000），在第一根 Bar 之前 `totalReturn = (50000−10000)/10000 = +400%`。重建时需在前端对“尚无 Bar”的快照显式处理，或推动后端修复。
- **B6 来源账户配置回填不完整**：`loadAccountFromRoute` 仅回填 `symbol/strategyType/interval/initialCash`；手续费率/滑点/仓位 后端不返回（`params` 被 `@JsonIgnore`），表单仍显示默认 0.001/5/0.95，与来源回测实际参数可能不符，且重新启动时会用这些默认值而非来源参数。
- **B7 `unwrapSnapshot` 重复解包**：API 层已 `parsePaperTradingAccountResponse` 返回裸数据，页面又用 `response?.data ?? response` 再解一次（测试 mock 返回 `{data:…}` 才凑巧匹配）；`if (!data)` 分支在 `unwrapSnapshot` 一定抛错的前提下是死代码。
- **B8 状态展示取自前端本地状态**：`RUNNING/IDLE` 仅看是否有 `accountId`（不读后端 `status`）；“模式”显示的是页面开关而非账户真实 `feedMode`；数据新鲜度是喂 Bar 时刻的静态值，容易让用户误以为“数据当前仍新鲜”。
- **B9 `currentRunId` prop 被挪用**：结果面板的 Run 标签在模拟盘页显示账户短码；“信号来源”恒默认 `SYSTEM`（`defaultSignalSource` 常量函数，注释/名称暗示有多来源但没有分支）。
- **B10 KPI 同构逻辑重复三处**：前端 `recordPaperTradingKpi`、后端调度器 `recordKpiEvent`、`PaperTradingDecisionTrace` 各自实现 traceId 与键集，只靠注释约束“必须同构”；前端 `normalizeTracePart` 规则一旦与后端漂移，决策质量样本就会错配。
- **B11 表单约束缺口**：初始资金无上限、滑点无上限（后端也无上限）、无周期与交易对合法性校验；未启动时“重新启动”按钮文案/状态与 `starting` 之外没有防抖（依赖序号，不阻止并发创建多个账户）。
- **B12 手动调试 Bar 污染账户**：手动 Bar 使用 `Date.now()` 作为时间戳，之后实时 K 线的 `openTime` 通常早于该时间戳 → 被后端视为过期而**永久跳过**，且账户 feedMode 被改为 `MANUAL_DEBUG`；页面没有“调试数据会让实时喂数失效”的提示，也没有隔离调试账户的机制。
- **B13 持仓/成交/绩效三类 API 中两类未用**：`getPaperTradingPerformance/getPaperTradingTrades` 无调用；持仓（`PaperTradingPosition` 实体实为“账户行”，非持仓）无展示，说明与路由描述“跟踪持仓”不符。

### 9. 重设计机会（建议）
1. 建议明确“研究（调试）模拟盘”与“策略自动模拟盘”两类账户：自动账户由服务端按策略计算信号并推进，页面只读订阅/轮询；调试账户只允许手动 Bar 且与实时喂数互斥，避免 B12。
2. 建议提供“我的模拟盘”账户列表（来源、策略、周期、起止、收益、最后更新时间、状态），URL 总是携带 `accountId`，支持切换、暂停/停止、删除与重新开始；刷新不丢会话。
3. 建议加入只读自动刷新（轮询或推送）与“最新 Bar 时间 / 距今新鲜度 / 下次自动喂数”实时倒计时，并区分“已推进 / 无新 Bar / 行情缺失”的结果反馈（修复 B4）。
4. 建议把“当前持仓”（方向、数量、成本、浮动盈亏）、“成交流水”与“权益曲线”作为同屏三块一等公民，使用 `result.equityCurve` 末点的 `cash/position` 与服务端成交接口，补齐路由描述承诺的“持仓、成交与绩效”。
5. 建议来源账户展示完整溯源与参数（回测 runId 可跳回回测详情、费率/滑点/仓位、数据版本、代码版本），并在创建时让后端回传这些参数，修复 B6。

### 覆盖自检
已读（路径相对 `crypto-frontend/`）：`src/views/PaperTrading.vue`、`src/features/paper-trading/PaperTradingWorkspace.vue`（全文，含样式前段）、`src/features/paper-trading/PaperTradingWorkspace.test.js`、`src/api/paperTrading.js`、`src/api/paperTrading.test.js`、`src/contracts/paperTrading.js`、`src/features/backtest/components/BacktestResultPanel.vue`（被复用，全文）、`src/api/cognition.js`（仅 `trackKpiEvent` 片段）、`src/router/index.js`（paper-trading 路由段）、`src/utils/dataState.js`（状态枚举）、`tests/e2e/execution-workbenches-theme.spec.js`（`/paper-trading` 段 367-383 及 setup 中与本域相关的 mock）、`tests/e2e/backtest-run.spec.js`（跨页到模拟盘的 mock 与断言）。
后端核实（`crypto-api-service/src/main/java/com/crypto/api/`）：`controller/PaperTradingController.java`、`controller/BacktestRunController.java`（paper-trading-account 端点）、`dto/PaperTradingStartRequest.java`、`dto/PaperTradingBarRequest.java`、`dto/PaperTradingRealtimeFeedRequest.java`、`service/PaperTradingService.java`、`service/PaperTradingAutoFeedScheduler.java`、`config/PaperTradingAutoFeedProperties.java`、`service/support/PaperTradingEngine.java`、`service/support/PaperTradingRealtimeFeedSource.java`、`service/support/PaperTradingSnapshot.java`、`service/support/PaperTradingPersistenceService.java`（候选账户、可访问性、快照/成交落库）、`service/support/BacktestTradingEngine.java`、`service/support/BacktestMetricsCalculator.java`。
未读/未完整读：`PaperTradingDecisionTrace.java`（仅依据前端测试与调度器调用推断其 traceId 格式，二者一致性标为 B10 风险而非已核实缺陷）、`PaperTradingPosition/PaperTradingTrade` 实体字段细节（仅按 persistence 使用处核实）、`SymbolSelector.vue`/`PageShell`（共享组件，不属本域）、`PaperTradingKpiQuery`（KPI 消费侧，不属前端契约）。

---

## 审校补充（独立审查后追加）

### 后端关联变更

| 决定 | 原行为 | 新行为 | 原因与依据 |
|---|---|---|---|
| 09 M117 | 不足样本的 MACD/KDJ 使用数值占位；前端将全零 MACD、全 50 KDJ 当作缺测 | 后端缺测不输出指标数值；前端按字段是否齐备读取，保留真实的零值和中性值 | AnalysisService 的实际计算资格与 reportFrom 一起维护；均线趋势须有最长均线所需样本，情绪因子不足不补中性分。波动率失败、无观测、真实零各自表达，见后端整体收尾 REV-23 |
| 09 M125 | 前端按展示精度拒绝后端允许的合法小数，已有策略只改名称也可能无法保存 | API 与前端共用参数范围及整数约束；非窗口参数允许范围内小数，编辑和提交保留合法数值 | 实际双端对照复现 REV-73；类型可编辑性继续遵守 M91，实际后端校验与保存流程保留 |
| 09 D35、M126 | 账户持仓不可用时组合计算可按配置权益和零敞口继续；风控刷新失败时仍显示上次门禁与订单意图 | 门禁明确未知并禁止下单，未测组合和账户指标保留缺测，仍显示行情研判与配置阈值；配置读取故障进入读取失败并撤下旧决策 | 用户确认持仓未知不放行；后端按有效账户持仓和实际配置阈值计算，前端展示服务端结论 |

- 策略回测 §8 补充：后端 `listRecentRuns` 内部吞掉异常并返回空列表，因此数据库故障时历史面板呈现为“空态”而非错误态。新实现无法从响应区分二者，应在界面上把“暂无运行记录”表述为“未查到运行记录”，并登记【后端需求】：失败时返回错误而非空列表。〔审校修正〕
- 深度分析、策略配置两个域缺少“覆盖自检”小节；实现这两个页面前，执行者须先补齐读过的文件清单。〔审校修正〕深度分析已于 2026-10-21 补齐（B3-05）。

## 2026-12-07 变更记录

| 原行为 | 新行为 | 原因与依据 |
|---|---|---|
| 策略桌面表列宽由内容决定 | 由列规格固定布局，描述列伸缩，过滤和刷新时保留列宽 | 2026-12-07 浏览器标记 8 |
| 桌面表格的观测时间和原因常驻状态列，首屏行高取决于原因条数和换行 | 状态列显示启停和最近一次判定摘要；点击摘要可查看时间、目标数量和原因，窄屏卡片继续直接显示详情 | 2026-12-07 策略首屏截图复审 |
