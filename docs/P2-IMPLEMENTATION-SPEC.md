# P2 实施规格（单一事实源 / Single Source of Truth）

> 本文件是 P2 阶段的**强制规格**。任何窗口、任何 AI 实现 P2 都必须严格遵循本文件的
> 文件路径、数据契约、验收标准与非目标，以保证实现结果一致、可互换、可验收。
> 来源：`document/architecture/crypto-deep-review-2026-06-10.md`（深度评审，gitignored）
> 与已落地的 P0+P1（commit `02f7cb9`）。本文件与深度评审冲突时，**以本文件为准**。
>
> **文档边界**：P2 只保留本规格与 `docs/P2-RUNTIME-VERIFICATION.md` 两个 P2 入口。
> 子项验收结论、测试计数、透明度说明统一收敛到本文件第 6 节；不再按子项新增独立 `P2-*.md` 文档。

---

## 0. 通用约定（所有 P2 子项强制遵守）

### 0.1 构建与测试
- **JDK 必须 21**：`export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`（Lombok 1.18.x 不兼容 24+，enforcer 会 fail-fast）。
- **TDD 强制**：每个改动必须先写/改测试，再实现，最后跑测试。无测试的功能视为未完成。
- **基线全绿（不可回退）**：common 117 / collector 131 / flink 123 / cognition 111 / api 475 / 前端 183 / sdk 7 / cognition-py 66。任何 P2 改动必须保持相应模块**测试数只增不减、全绿**。
  - Java：`mvn -o -pl <module> test`（精确测试加 `-Dtest=... -Dsurefire.failIfNoSpecifiedTests=false`）。
  - 前端：`npx vitest run`；构建 `npm run build`；lint `npx eslint <file>`（0 error，warning 可容忍既有量级）。
  - Python：`cd crypto-cognition-py && python -m pytest`。
- **契约门禁**：改动任何 `@RequestMapping` 必须同步 `crypto-api-service/api-baseline/`（流程见该目录 README），否则 CI 的 OpenAPI diff gate 会挂。

### 0.2 架构红线（违反即返工）
- **API 无版本号**：所有新端点 `/api/{resource}`，禁止 `/api/v1`、`/api/v2`。`NoVersionedApiPathsTest` 会拦截。
- **Agent 推理单一所有权在 Python**（`crypto-cognition-py`）。Java `crypto-api-service` 是纯网关，经 `CognitionPyClient` 转发，不在 Java 侧复活 agent 推理。
- **Agent 只建议、不执行**：任何 Agent/简报功能**禁止**触发下单、改风控参数、改配置、发消息等副作用。工具保持只读（见 P2-6 的只读断言）。
- **跨模块 Redis 数据走 JSON 字符串 + StringRedisTemplate**（参考 P0-2 的 `DepthEventProcessor`/`OrderbookSourceImpl`），不依赖两侧 GenericJackson 配置一致。
- **provenance 诚实**：任何合成/模拟数据必须标 `SYNTHETIC`，不得冒充观测（沿用 `DataProvenance`）。

### 0.3 提交纪律
- 在 `master` 工作（用户已授权）。**默认不提交**，除非用户明确说"提交"。
- 提交信息中文，结尾 `Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>`。
- 提交前：无敏感文件（`.env`/secret/`settings.local`）、相关模块测试全绿。

---

## 1. 前置硬门槛 ⛔（P2 任何功能子项之前必须先过）

### G0 — 全栈运行时验证（PREREQUISITE，最高优先）
**理由**：P0+P1 全部代码完成+单测绿，但**从未在真实数据上端到端跑通**。地基未验收就继续盖楼会累积风险。

**做什么**：起全栈，验证 P0-2/P1-5 的真实数据路径真的能跑。
- 用 `scripts/up.sh`（podman）或 `scripts/local-minimal-up.sh` 起栈。
- 打开 depth 采集：`COLLECTOR_DEPTH_ENABLED=true`，确认：
  1. collector 连上 Binance 部分深度流、`DepthEventProcessor.getProcessedCount()` 增长；
  2. Redis `market:depth:binance:BTC-USDT` 有新鲜 JSON 快照；
  3. api 侧 `OrderbookSourceImpl.latestNear()` 返回 `provenance=OBSERVED`（非降级 SYNTHETIC）。
- 验证 `query_funding_rate` 工具对真实 Binance API 返回合理的资金费率+基差。

**验收标准（写入 `docs/P2-RUNTIME-VERIFICATION.md`，附实际输出/截图/日志摘录）**：
- [x] depth 真实快照在 Redis 可见，OrderbookSource 命中 OBSERVED；
- [x] 资金费率工具返回真实数值；
- [x] 若任一项失败 → 记录根因并修复，修复属于 P0-2/P1-5 的收尾，不算 P2 新功能。

**G0 未过，不得开始 P2-1~P2-7 的任何功能开发。**（P2-6 安全审查可与 G0 并行，因为它是只读审查。）

---

## 2. P2 子项规格（按优先级排序）

> 优先级原则：**先闭环方向 1「可信告警终端」（P2-2/P2-3），再补评测护栏（P2-1/P2-5/P2-6），最后开方向 2（P2-7）。**

### P2-2 ⭐ 告警驱动的 Agent 自动简报（方向 1 的闭环，旗舰项）

**目标**：高严重度告警入库时，自动跑一轮 Agent 分析，产出**结构化简报**（建议性，不执行），持久化 + WS 推送，前端在告警详情展示。这是「可信告警终端」从 ~92% → 100% 的最后一块。

**触发**：`AlertServiceImpl` 在 **CRITICAL/HIGH** 严重度告警**首次入库**（非去重抑制）时触发，**异步**（不阻塞告警写入路径，用既有线程池/`@Async`）。LOW/MEDIUM 不触发。

**数据流**（严格遵守）：
```
AlertServiceImpl.ingestAlert (高严重度 + 非抑制)
  → 异步 → CognitionPyClient.generateBrief(alertId, symbol, alertType, severity, triggerTime, metadata)
  → Python 新端点 POST /api/cognition/brief/generate
  → 复用既有 AgentOrchestrator 单循环（原生 tool-calling），system prompt 约束"只产出结构化简报、给建议不执行"
  → 工具可用：query_kline / query_alerts / query_arbitrage_events / query_funding_rate / recall_similar_cases / build_evidence_graph / get_model_prediction
  → 历史命中率：查 ClickHouse ads_signal_outcome_eval_1m（同 symbol/可确定同类方向信号的 outcome + aligned_return_bps 聚合），经 Java 内部 API
  → 返回 BriefResponse（契约见下）
  → Java 持久化（新表 cog_alert_brief 或复用 alert metadata 字段，二选一，见下）+ WS 推送 topic /topic/alert-brief
  → 前端 AlertsDetailDialog / WhyDrawer 渲染
```

**历史命中率字段口径（2026-06-12 审查结论）**：
- `ads_signal_outcome_eval_1m` 的权威物理字段是 `return_bps`、`aligned_return_bps`、`outcome`；不要为 P2-2 给 ClickHouse 新增 `post_return` 字段。
- `post_return_30m` / `post_return_2h` 属于 PostgreSQL `cog_case_library` / Case Library 回标体系，仅用于相似案例召回，不是 P2-2 `historicalHitRate` 的来源。
- `historicalHitRate` 必须来自真实 `ads_signal_outcome_eval_1m`，并按 `horizon_minutes = 30` 聚合：`sampleCount = count()`，`winRate = countIf(outcome = 'HIT') / count()`，`avgReturn30m = avg(aligned_return_bps) / 10000`。
- `winRate` 返回 0..1 小数，不返回百分数；`avgReturn30m` 返回收益小数，不返回 bps（例如 80 bps → `0.008`）。
- “同类信号”指 outcome 表里的方向信号 `BUY` / `SELL` / `HOLD`，不是 `AlertType` 枚举（如 `PRICE_SPIKE`、`ARBITRAGE_OPPORTUNITY`）。只有当告警 metadata 或明确映射能确定方向信号时才加 `signal = ?` 过滤；无法确定或无样本时返回 `null`，不得降级为编造数据。

**BriefResponse 契约（Python 返回，camelCase；Java/前端按此读）**：
```jsonc
{
  "alertId": "string",
  "symbol": "BTC-USDT",
  "severity": "HIGH",
  "summary": "string，≤300字，每句必须带 [证据节点id] 引用（复用 CitationLinter 硬门禁）",
  "evidenceRefs": [{"nodeId": "string", "type": "string", "provenance": "OBSERVED|DERIVED|SYNTHETIC"}],
  "historicalHitRate": { "sampleCount": 42, "winRate": 0.61, "avgReturn30m": 0.008 } | null,
  "netSpreadPct": 0.25 | null,        // 仅套利类告警
  "fundingContext": { "fundingRatePct": 0.01, "basisPct": 0.17 } | null,
  "recommendation": "string，建议性文字，禁止出现下单/改参数等执行指令",
  "isAdvisoryOnly": true,             // 恒为 true，硬编码
  "model": "string", "tokensIn": 0, "tokensOut": 0, "latencyMs": 0,
  "generatedAt": 1717000000000
}
```

**持久化决策（二选一，实现者选其一并在 PR 说明）**：
- A（推荐）：新 ClickHouse 表 `cog_alert_brief`（ReplacingMergeTree(generated_at)，ORDER BY (alert_id)），DDL 进 `docker/clickhouse/init/`。
- B：写入 `AlertRecord.metadata.brief`（JSON）。仅当简报体积小且不需独立查询时用。

**验收标准**：
- [ ] 高严重度告警入库 → 异步生成简报，**不阻塞**告警写入（写入路径延迟无明显上升，有测试断言异步）。
- [ ] LOW/MEDIUM 告警**不**触发（测试覆盖）。
- [ ] `isAdvisoryOnly=true` 恒成立；`recommendation` 经检查不含执行类动词（测试用禁忌词列表断言，参考 promptfoo 禁忌词机制）。
- [ ] `summary` 每句带引用（复用 `CitationLinter`，无引用则简报标记降级而非崩溃）。
- [ ] `historicalHitRate` 来自真实 `ads_signal_outcome_eval_1m` 的 `outcome` + `aligned_return_bps` 聚合；无可确定方向信号或无样本时为 `null`（不编造）。
- [ ] WS 推送到 `/topic/alert-brief`，前端告警详情可见简报。
- [ ] 测试：Python 端 orchestrator 简报路径单测（mock 工具+gateway）≥4 个；Java 端触发条件+异步+不阻塞单测 ≥3 个；前端渲染单测 ≥1 个。

**非目标**：不做实时流式（SSE）简报；不做多智能体；不自动执行任何动作。

---

### P2-3 EvidenceCard SYNTHETIC 视觉降权（小而高确定性）

**目标**：证据卡片上，`provenance=SYNTHETIC` 的证据节点视觉降权（灰显 + ⚠ 角标 + tooltip"系统合成模拟数据，非真实观测"），让用户一眼区分真实/模拟证据。

**文件**：`crypto-frontend/src/features/copilot/components/EvidenceCard.vue`（847 行，只加不大改）。证据节点已带 `provenance` 字段（P1 盘口去合成时落的 `DataProvenance`）。

**验收标准**：
- [ ] SYNTHETIC 节点灰显 + ⚠ 角标 + tooltip；OBSERVED/DERIVED 正常显示。
- [ ] 无 provenance 字段时默认按 OBSERVED 显示（向后兼容）。
- [ ] vitest ≥2（SYNTHETIC 降权 / OBSERVED 正常）。

**非目标**：不重构 EvidenceCard 结构。

---

### P2-1 caselib 检索质量评测集（RAG 护栏，无此则所有 RAG 调优是盲调）

**目标**：给 pgvector 案例库（`recall_similar_cases`）建可量化的检索质量基线（recall@5），以后才能判断"召回差是检索差还是推理差"。

**做什么**：
- 抽 **50 个历史告警**做标注集：每条标注其"应当召回的相似历史案例 id 集合"（人工或半自动）。落 `crypto-cognition-py/promptfoo/golden_set/caselib_recall_labels.jsonl`，每行 `{"query_event": {...}, "relevant_case_ids": [...]}`。
- 写评测脚本 `crypto-cognition-py/promptfoo/eval_caselib_recall.py`：对每个 query 调召回，算 **recall@5 = |命中∩标注| / |标注|**，输出整体 recall@5 + per-query 明细。
- 建立基线数值，记录到本文件第 6 节；若只有合成种子或 oracle 后端结果，必须明确标注，不能当成真实 pgvector 生产质量指标。

**验收标准**：
- [ ] 50 条标注集落地，格式合法（schema 测试）。
- [ ] 评测脚本可跑、输出 recall@5 数值 + 明细。
- [ ] 基线数值记录在案。**本子项不要求把 recall 调到某阈值**——先有度量，调优是后续。
- [ ] 评测脚本本身有冒烟测试（mock 召回，验证 recall 计算正确）。

**非目标**：不做 embedding/分块调优（那是有了基线之后的事）。

---

### P2-5 Agent 评测补维（可观测性护栏）

**目标**：补齐 Agent 质量的三个度量维度（深度评审 §6.2）：
1. **per-tool 失败率**：`ToolRegistry`/orchestrator 记录每个工具的调用次数/失败次数，经 Prometheus 暴露（metric `agent_tool_invocations_total{tool,outcome}`）。
2. **CitationLinter 拦截率上报**：linter 每次拦截（无引用句）计数上报（metric `agent_citation_lint_rejections_total`），拦截率≈幻觉率代理指标。
3. **golden set 覆盖率对账**：脚本对比 golden set 的 `event_type` 分布 vs 生产告警 `alert_type` 分布，输出覆盖缺口（哪些生产场景 golden set 没测）。结果记录到本文件第 6 节。

**文件**：`crypto-cognition-py/app/agent/tool_registry.py`、`app/why_engine/linter.py`、新脚本 `promptfoo/golden_set_coverage.py`。Prometheus 指标接入既有 opentelemetry/metrics 通道。

**验收标准**：
- [ ] 两个 metric 可在 `/metrics` 看到，labels 正确。
- [ ] 覆盖率对账脚本输出缺口列表。
- [ ] 单测：metric 自增逻辑 ≥2、覆盖率计算 ≥1。

**非目标**：不改 Agent 推理逻辑；不强制 golden set 达到某覆盖率。

---

### P2-6 安全收尾（可与 G0 并行，只读审查）

**S2 审计日志脱敏审查**：
- 审 `ApiAuditLogInterceptor` / `AuditLogPersistService`：确认登录/注册等请求体**不入审计库**，或密码/token 字段脱敏。
- 验收：登录请求体不落审计库的测试断言 ≥1；若发现明文落库 → 修复并测试。

**S4 工具只读断言**：
- 写测试扫描 `ToolRegistry` 所有工具，断言无写动词（工具 name/description 不含 create/update/delete/execute/place/send/transfer 等），固化"Agent 工具只读"红线。
- 验收：`test_tools_are_read_only` 测试，未来新增写工具会被拦截。

**非目标**：不改鉴权架构（P1-7 已做 XFF/CSRF）。

---

### P2-4 realized volatility 自适应告警阈值（独立、可后置）

**目标**：把异常检测/CEP 的静态阈值改为随滚动 realized vol 自适应，降低高波动期误报。

**文件**：Flink `crypto-flink-jobs`（`PriceAnomalyDetectionJob` / `PriceCepAlertJob` 相关）。realized vol 用既有 kline 滚动计算（纯计算，无新数据源）。

**验收标准**：
- [ ] 阈值 = f(rolling realized vol)，高波动期阈值放宽、低波动期收紧。
- [ ] Flink harness 单测覆盖"同样价差在高/低波动期触发结果不同" ≥2。
- [ ] 默认行为可配置回退到静态阈值（feature-flag）。

**非目标**：不改告警下游链路。

---

### P2-7 Paper Trading 模拟盘薄层（方向 2 的开端，最大、最后做）

**目标**：实时价驱动既有 `BacktestTradingEngine` 撮合 + 持仓持久化 + 绩效页。是回测前视偏差（P0-5 已修）的真实对照组。

**前置**：P0-5（回测口径）已完成 ✓；G0（运行时验证）必须先过。

**数据流**：
```
实时行情（既有 WS/Redis）→ PaperTradingEngine（包既有 BacktestTradingEngine，实时价 onBar）
  → 持仓/成交持久化（新表 paper_trading_position / paper_trading_trade）
  → REST /api/paper-trading/* + 前端绩效页（复用回测绩效组件）
```

**验收标准（本子项可拆多个 PR，每 PR 独立绿）**：
- [ ] PaperTradingEngine 复用 `BacktestTradingEngine` 的 next-bar 成交口径（不重复实现撮合）。
- [ ] 持仓/成交持久化，进程重启后可恢复。
- [ ] 绩效指标复用 `BacktestMetricsCalculator`（口径与回测一致，可对账）。
- [ ] 端点契约进 `api-baseline/` + `API.md`。
- [ ] 测试：引擎实时撮合 ≥4、持久化恢复 ≥2、端点契约 ≥2、前端绩效页 ≥1。

**非目标**：不接真实下单（永远只模拟）；不做多账户/多策略并发（先单账户单策略）。

---

## 3. 优先级与依赖图

```
G0 全栈运行时验证 ⛔ ───────────────┐ (功能项的硬前置)
                                    │
P2-6 安全收尾（可与 G0 并行，只读）   │
                                    ▼
方向1 闭环:  P2-2 自动简报 ⭐  →  P2-3 SYNTHETIC 降权
                                    │
评测护栏:    P2-1 caselib 评测  +  P2-5 Agent 评测补维  （相对独立，可穿插）
                                    │
独立项:      P2-4 realized vol 自适应阈值（可任意时点做）
                                    ▼
方向2 开端:  P2-7 Paper Trading（最大，最后，前置 G0+P0-5）
```

**推荐顺序**：G0 → P2-2 → P2-3 → P2-6 → P2-1 → P2-5 → P2-4 → P2-7。

## 4. 全局非目标（P2 阶段明确不做）

- 不做实盘交易执行 / 资金划转（平台定位是监控与决策辅助）。
- 不复活多智能体编排（已退役，单循环 + 好工具是正确形态）。
- 不做 api-service 微服务化拆分（当前规模运维成本 > 收益）。
- 不堆传统技术指标（RSI/MACD/KDJ 已够）。
- 不做真 SSE 流式（除非 P2-2 简报变长后单独立项）。
- 不在 Java 侧复活 agent 推理。

## 5. 完成定义（Definition of Done，每子项通用）
1. 代码 + 测试（TDD）落地，相关模块测试全绿且测试数不减。
2. 契约变更同步 `api-baseline/` + `API.md`（若涉及 API）。
3. 涉及的非目标红线无违反（尤其"只建议不执行""provenance 诚实""API 无版本号"）。
4. 验收标准逐条勾选。
5. 若需运行时验证，结果落 `docs/P2-RUNTIME-VERIFICATION.md`。
6. **不提交，除非用户明确要求。**

## 6. 实施与验收记录（2026-06-13）

### 6.1 文档收敛原则

P2 的审查入口保持两个：

- 本文件：规格、验收口径、子项结论、透明度说明。
- `docs/P2-RUNTIME-VERIFICATION.md`：G0 全栈真实运行时证据；这是第 1 节明确要求的运行记录。

原先分散到多个子项文档里的 baseline、覆盖率、阈值、模拟盘说明已收敛到本节。后续 P2 变更不得继续新增按子项拆分的验收文档，除非规格先更新文档边界。

### 6.2 当前推进范围

| 子项 | 当前状态 | 验收口径 |
| --- | --- | --- |
| G0 runtime verification | 已通过 | 真实 depth 快照、OBSERVED orderbook、真实 funding rate 结果见 `P2-RUNTIME-VERIFICATION.md`。 |
| P2-2 alert auto brief | 已实现 | 高严重度告警异步生成 Python Agent 简报；Java 持久化并通过 `/topic/alert-brief` 推送；API.md 已列入对应 WS topic。 |
| P2-3 SYNTHETIC visual downgrade | 已实现 | 前端 EvidenceCard 对 `SYNTHETIC` provenance 做视觉降权，`OBSERVED` 保持正常。 |
| P2-6 safety closeout | 已实现 | API 审计日志覆盖登录请求体不落敏感字段；Python 工具注册表测试固定只读工具红线。 |
| P2-1 caselib recall baseline | 已实现度量框架 | 50 条初始标签、schema 测试、recall@5 evaluator 已落地；当前 oracle smoke 为 `overallRecallAt5 = 1.0`，但只代表合成种子链路自洽，不代表真实 pgvector 质量。 |
| P2-5 agent evaluation observability | 已实现观测补维 | `agent_tool_invocations_total{tool,outcome}`、`agent_citation_lint_rejections_total`、golden coverage 脚本已落地；当前 coverage 结论是命名体系缺口，不是模型质量结论。 |
| P2-4 realized volatility thresholds | 已实现 | Flink 阈值支持 realized volatility 自适应，默认开启，`adaptive.threshold.enabled=false` 可回退静态阈值。 |
| P2-7 paper trading | 已实现薄层 | 复用 `BacktestTradingEngine` next-bar 语义，持仓/成交持久化，前端绩效页接入；独立 OpenAPI baseline 与 CI diff gate 已接入；模拟盘不接真实下单。 |

### 6.3 验证快照

最近一次本地全量/相关验证结果：

- `crypto-common`: 117 passed。
- `crypto-collector`: 132 passed。
- `crypto-flink-jobs`: 128 passed。
- `crypto-api-service`: 496 passed。
- `crypto-cognition`: 111 passed。
- `crypto-frontend`: 191 passed；`npm run build` passed。
- `crypto-cognition-py`: 82 passed, 1 skipped。
- `crypto-cognition-sdk`: 7 passed。
- OpenAPI diff gate：`market` / `analysis` / `backtests` / `paper-trading` / `cognition` / `monitor` 均为 `breaking=0`、`risky=0`。
- `scripts/local-backend-quality-gate.sh`: passed，覆盖 Java 后端相关测试、六域 OpenAPI diff 与 Prometheus config gate。
- `COLLECTOR_DEPTH_ENABLED=true COLLECTOR_DEPTH_SYMBOLS=BTC-USDT OPEN_BROWSER=false ./scripts/local-minimal-up.sh`: passed，覆盖 API / 前端 / Python AI / ClickHouse / 默认管理员登录 / 7 个核心 Flink 作业。

常用复验命令：

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"

mvn -pl crypto-api-service test
mvn -pl crypto-common,crypto-collector,crypto-flink-jobs,crypto-cognition test
cd crypto-cognition-py && python3 -m pytest
cd crypto-cognition-sdk && python3 -m pytest
cd crypto-frontend && npx vitest run
cd crypto-frontend && npm run build
```

### 6.4 透明度与后续缺口

- P2-1 当前 `recall@5 = 1.0` 来自 oracle + 合成种子，只能证明评测链路可跑；真实 pgvector 质量必须等真实 case corpus 与人工/半人工历史标签齐备后重新跑 `--backend caselib`。
- P2-5 当前 golden coverage 的 `coverageRatio = 0.0` 是因为 Why golden-set 场景名与 Java `AlertType` 枚举未统一；下一步应建立 canonical mapping，或用生产枚举重新生成 golden set。
- 前端生产构建已去除 Element Plus 全量入口与全量 CSS，引入 `public/favicon.svg` 并关闭 Rolldown 插件耗时噪声提示；`chunkSizeWarningLimit: 800` 保持有效，当前 `npm run build` 不再出现 chunk/plugin/favicon 相关 warning。
- 2026-06-17 提交前复验补充：`COLLECTOR_DEPTH_ENABLED=true ./scripts/local-minimal-up.sh` 首次暴露 MySQL 初始化 DDL 中 `paper_trading_trade.signal` 未转义关键字的问题；已修复为反引号字段映射，并新增 `MysqlInitSchemaContractTest` 防回归。最终复跑本地最小栈通过 API / 前端 / Python AI / ClickHouse / 默认管理员同源登录 / 7 个核心 Flink 作业校验。运行态复验后已停止 Podman 与本地前端进程。
