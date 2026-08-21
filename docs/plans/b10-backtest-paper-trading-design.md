# B10 调研与 RED 契约：回测 → 模拟盘连续决策旅程

> 研究日期：2026-08-07
> 对应路线图：[B10](roadmap.md#B10-e2e-扩容)；实施台账：[B10 实施包](implementation-evidence-ledger.md#B10回测到模拟盘连续旅程)。
> 状态：**设计已完成，尚未开始功能实现**。本文件是 B10 任何代码变更前的准入材料。

## 1. 目标、范围与非目标

**目标**：让已登录用户能够从一条已成功、已持久化且有权访问的回测运行，创建一个新的、`REALTIME` 模式的模拟盘账户，并在模拟盘工作台看见来源 run、策略、交易对、周期和数据版本披露。

**非目标**：

- 不由浏览器上传或回传回测参数、完整结果、权益曲线或交易明细；
- 不在 URL、浏览器历史、日志或 KPI 事件中放入交易明细、结果快照或可能敏感的参数 JSON；
- 不将历史回测结果作为实时账户初始状态，不复制历史成交，也不自动回放；
- 不发起交易所下单、不增加任何真实交易能力；
- 不用本条目取代 A4 的实时 K 线可用性或 B1 的无人值守运行验收。

## 2. 源码事实与研究结论

### 2.1 回测运行是可授权、但当前持久化失败不透明的服务端事实

- `BacktestRunController.createRun` 先加载历史数据、执行策略，生成 `runId`，写入内存 `BacktestRunStore`，再调用 `BacktestRunPersistenceService.persistRun`。见 `crypto-api-service/src/main/java/com/crypto/api/controller/BacktestRunController.java:84-139`。
- `BacktestRunPersistenceService.persistRun` 写入 tenant/user、策略、symbol、interval、初始资金、`paramsJson`、`dataSnapshot`、`resultJson`、codeVersion 及 tags。见 `.../BacktestRunPersistenceService.java:58-103` 与 `:233-269`。
- `canAccessRun` 已按 tenant 隔离，普通用户只能读取自己的记录或 `user_id IS NULL` 的共享记录；管理员可读取同 tenant 记录。见 `.../BacktestRunPersistenceService.java:127-143`。
- **关键缺口**：`persistRun` 捕获并吞掉所有异常，`createRun` 仍会返回 `COMPLETED`。因此 B10 **不得**基于只存在内存的 run 创建账户，必须要求已成功读取的持久化记录；同时 B10 实现应把持久化成功改为可观察/可失败的合同，或在创建账户时明确以持久层记录为唯一权威。

### 2.2 当前模拟盘创建直接信任浏览器请求，不能复用为 B10 入口

- `PaperTradingController` 当前 `POST /api/paper-trading/accounts` 直接接受 `PaperTradingStartRequest`。见 `crypto-api-service/src/main/java/com/crypto/api/controller/PaperTradingController.java:31-34`。
- `PaperTradingService.start` 将请求转换为 `BacktestParams`，随机生成 account ID，创建引擎并持久化快照。见 `.../PaperTradingService.java:32-40`。
- `PaperTradingStartRequest` 提供 symbol、strategy、interval、initialCash、fee、slippage、positionSize，均由客户端提供。见 `.../dto/PaperTradingStartRequest.java:19-43`。
- `PaperTradingPersistenceService.saveSnapshot` 已正确在更新时保留账户原 tenant/user；`loadEngine`、`loadSnapshot` 和 trades 均通过 `selectAccessiblePosition` 校验访问。见 `.../PaperTradingPersistenceService.java:40-87`、`:89-152`。
- `PaperTradingPosition` 目前没有 `backtest_run_id`、来源数据版本或创建幂等键字段。见 `.../entity/PaperTradingPosition.java:20-86`。

### 2.3 当前前端仅把两个工作台并列，尚无连续旅程

- `BacktestWorkspace` 取得 `runId` 后读取详情，并把 `result/currentRunId/initialCapital` 传给 `BacktestResultPanel`。见 `crypto-frontend/src/features/backtest/BacktestWorkspace.vue:20-25` 与 `:90-154`。
- `BacktestResultPanel` 当前只展示统计、权益曲线和交易记录，无继续到模拟盘入口。见 `crypto-frontend/src/features/backtest/components/BacktestResultPanel.vue:1-173`。
- `PaperTradingWorkspace.startAccount` 从本地表单将完整配置发往当前通用创建端点；账户只保存在工作台局部 state。见 `crypto-frontend/src/features/paper-trading/PaperTradingWorkspace.vue:218-264`。
- `crypto-frontend/src/api/backtest.js` 与 `src/api/paperTrading.js` 尚无“从 run 创建账户”调用。见相应文件。

## 3. 方案比较与决策

| 方案 | 优点 | 关键问题 | 决策 |
|---|---|---|---|
| 前端将当前回测表单/结果转发到现有账户创建接口 | 实现快 | 客户端可篡改策略、成本或结果；无 run 所有权/来源审计；无法可靠重试 | **拒绝** |
| 在前端跳转 URL 中携带全部参数/结果 | 无需后端接口 | 泄露到 history、日志和分享链接；URL 长度/兼容性差 | **拒绝** |
| 新建服务端 `runId` 驱动的创建接口 | 参数由持久化来源重建；可做访问控制、幂等、审计与来源披露 | 需 schema、迁移和更多测试 | **采用** |
| 将历史回测 result/state 恢复为实时账户 | 看似“延续”更直观 | 把历史成交误作实时持仓，破坏实时仿真口径 | **拒绝**；只复制规范化策略配置，实时状态从空账户开始 |

## 4. 拟定服务端合同

### 4.1 端点

```http
POST /api/backtests/runs/{runId}/paper-trading-account
Content-Type: application/json

{
  "idempotencyKey": "<客户端生成 UUID，可选；长度与字符集受限>"
}
```

- `runId` 必须符合现有 32 位十六进制格式。
- body **不得**含 symbol、strategy、资金、成本、结果、trade 或 data snapshot 字段。
- 若不使用客户端 idempotency key，服务端以 `(tenant_id, user_id, backtest_run_id)` 确保一个 run 至少具有稳定可重试的来源账户；若业务确认允许同 run 多账户，必须改为服务端生成/持久化创建请求键，不能退回由全量参数区分。
- 响应使用 `PaperTradingSnapshot` 的安全字段，加上只读 `source`：`backtestRunId`、`strategyType`、`symbol`、`interval`、`dataVersion`、`codeVersion`；不回传 `paramsJson`、`resultJson`、权益曲线或历史 trades。

### 4.2 服务流程

1. 在 controller 校验 runId 与 request 的最小格式，调用专用 `PaperTradingFromBacktestService`；不复用开放的 `start(PaperTradingStartRequest)`。
2. 服务以当前认证上下文查询 **可访问且 status=SUCCESS 的持久化** `BacktestRun`；不存在、越权、未持久化或失败状态统一失败关闭，不从 `BacktestRunStore` 读取。
3. 从可信 `paramsJson` 反序列化 `BacktestParams`，再使用白名单字段：symbol、strategyType、interval、initialCash、feeRate、slippageBps、positionSize、strategyParams。时间范围重置为创建时刻，不复制 `startTime/endTime`；不复制 result/state/trades。
4. 从可信 `dataSnapshot` 只读取 `dataVersion`，作为来源披露；不可解析时以 `UNKNOWN` 表示，绝不接受浏览器给出的替代值。
5. 查找同一租户/用户/run 的账户或请求键：存在则返回同一 snapshot 并标记幂等命中；不存在则在一个事务中创建空状态的 `REALTIME` 账户及来源记录。
6. 创建成功后返回 accountId；前端只以 accountId 导航至模拟盘路由。自动喂数仍由 A4 scheduler 按 `REALTIME_KLINE` 守卫执行。

### 4.3 持久化

推荐新增独立的 `paper_trading_account_source` 表，而不是让 `paper_trading_position` 既承担实时快照又承担不可变来源审计：

```text
account_id PK/FK
backtest_run_id NOT NULL
source_data_version NULL
source_code_version NULL
idempotency_key NULL
created_by_user_id NOT NULL/按现有共享语义允许 NULL
created_at NOT NULL
UNIQUE(tenant_id, user_id, backtest_run_id)
UNIQUE(tenant_id, user_id, idempotency_key) WHERE idempotency_key IS NOT NULL
```

若当前 MySQL 版本无法支持部分唯一索引，必须使用非空规范化 idempotency key 或单独 request 表，不能以应用层先查后插替代数据库唯一约束。迁移须包括 tenant_id，且 account source 的所有权应和 `PaperTradingPosition` 一致。

`PaperTradingSnapshot` 可添加只读 `sourceBacktestRunId/sourceDataVersion/sourceCodeVersion`，读取时由 source 表关联；不得把来源塞进 `paramsJson` 或 API 模糊 `extra` 字段。

### 4.4 前端跳转与披露

- `BacktestResultPanel` 仅在有合法 `currentRunId` 与已完成结果时展示“在模拟盘中继续观察”；点击调用新 API，不能自行构造 `PaperTradingStartRequest`。
- 成功后跳转仅携带 `accountId`（建议 query `accountId` 或受保护路由参数）；不带 run 结果、策略参数、交易明细、资金曲线。
- `PaperTradingWorkspace` 根据 accountId 读取服务器 snapshot，渲染来源 run、策略、symbol、interval、数据版本和强制文案：**“仅模拟；历史回测不代表未来表现；不会发送真实交易指令。”**
- 账户创建中、幂等复用、权限不足、运行记录不可用、来源参数损坏和实时 K 线尚未到达必须分别显示可解释状态；不要将无实时 bar 显示成创建失败。

## 5. RED 契约与扩展审查计划

### 5.1 API / 服务单元与安全集成 RED

1. 无认证、跨 tenant、跨 user、普通用户访问非共享 run 均拒绝，且不写账户/source。
2. 不存在 run、`status != SUCCESS`、仅内存 run、`paramsJson` 缺失/反序列化失败均拒绝，且不读客户端替代字段。
3. 服务只复制持久化快照白名单字段；恶意 body 的 symbol/成本/策略/数据版本不会影响结果。
4. 相同 `(tenant,user,run)` 与相同 idempotency key 的并发/重试只创建一个账户；不同用户不能通过猜测 key 获取账户。
5. position 写入、source 写入任一步异常时整体回滚，没有孤儿账户或孤儿来源。
6. 新账户初始引擎状态为空、`feedMode=REALTIME`，没有历史 trades、没有历史 result/equity 注入；并且所有路径保持 `advisoryOnly=true`。
7. 返回/日志/OpenAPI 不包含 `paramsJson`、`resultJson`、交易数组或敏感 run payload。

### 5.2 前端 RED

1. 无 runId、非法 runId 或仍在加载结果时不渲染/禁用入口。
2. 点击只调用 `createPaperTradingAccountFromBacktest(runId, idempotencyKey)`，请求 body 不含回测结果和策略字段。
3. 成功只导航 accountId，并以服务器响应展示来源与模拟披露。
4. API 返回 403/404/409/422/5xx 时维持当前回测页面、恢复按钮、显示非误导错误。
5. “实时 K 线尚未到达”显示为账户已创建但等待自动喂数，不鼓励改用手工 bar 伪造实时 outcome。

### 5.3 浏览器和契约扩展审查

- 在 protected backend-free browser mock 中覆盖：创建回测 → 读取 run → 创建来源账户 → 跳转 → 查看来源披露 → 模拟盘等待实时数据；拦截并断言没有交易所下单/写型 Agent 请求。
- 验证 URL、history 和 KPI mock payload 不含 trades、equityCurve、paramsJson、resultJson。
- 运行 API 模块测试和安全/OpenAPI 契约，前端 ESLint/Prettier/Vitest/build，核心加 B10 Playwright；随后执行 root governance、`git diff --check` 与 staged diff check。

## 6. 实现准入与运行时边界

实施开始前必须先将本设计链接入实施台账（已完成），并为新增表/接口写清迁移、所有权、幂等键和 OpenAPI 版本化方案。

实现完成后，只有 5.1–5.3 全部通过，B10 才能从 `PARTIAL` 升为 `IMPLEMENTED_OFFLINE`。真实实时 K 线、自动喂数、长期 outcome 样本、多副本调度和用户行为并非本接口的离线验收；它们继续由 A4/B1 以 `RUNTIME_PENDING` 方式独立验证。
