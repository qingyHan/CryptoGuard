# Vue 前端治理落地基线

> 当前交付入口：[2026-09-11 整体验收记录](frontend-governance-delivery.md)，包含本轮跨页面修复、最终验证及 P0–P6 完成边界。以下是原路线与历史增量，不是最终版本的重复验收。

> 2026-09-10 质量复审：以下增量日志含多个历史版本，不得合并当作当前验收结果。近期生命周期治理存在已复现缺陷和过度声明，修复与 P0–P6 重新评估见 [质量复审报告](frontend-quality-review-2026-09-10.md)。整体方案 A 未完成。

本文件记录方案 A 的第一批可验收约束：保留 Vue 3，不进行 React 迁移；先统一跨工作台的数据状态和契约边界。

> 2026-09-09 最新授权：用户允许为前端真实调试按需启动必要容器，替代本文历史记录中的“不启动后端”限制。不得批量启动整套计算/采集/监控服务。历史验证只代表当时版本；当前剩余任务和验收结果见 `frontend-current-acceptance.md`。

## 已落地

- `src/utils/dataState.js` 提供统一的 loading、success、empty、stale、degraded、error、permission-denied 状态协议。
- 状态对象统一保留 `data`、`source`、`updatedAt`、`isStale`、`errorCode` 和 `retryable` 元数据，便于区分旧缓存、降级数据和真实错误。
- `src/utils/dataState.test.js` 覆盖空数据、缓存数据、权限失败和可重试错误。

### 2026-09-09：契约可执行样例与检查边界

- `tests/types/expanded.contract.js` 覆盖回测、策略、Copilot、模拟盘、行情融合、数据源健康和 DQ 快照的正向契约样例。
- `tests/types/expanded.invalid.contract.js` 使用 `@ts-expect-error` 验证非法回测数据源、缺少策略必填字段、缺少 Bar 字段和非法 DQ 覆盖率会被拒绝。
- 当前 `checkJs` 严格检查契约与样例文件；将完整 API 实现直接纳入会递归进入 `request.js`/认证依赖并暴露未治理的基础设施类型错误，因此暂不扩大范围，避免制造虚假绿灯。
- 当前全量验收：ESLint、Prettier、契约类型检查、90+ 测试文件（478+ 测试）和生产构建通过；未启动后端。

### 2026-09-09：分析工作台状态契约补齐

- `useAnalysisWorkbench` 新增 `analysisDataState`，以共享 `DATA_STATES` 统一表达分析页的 loading/error/success/empty 状态，并保留可重试错误码。
- `AnalysisWorkspace` 根页面暴露 `data-state` 与 `aria-busy`，使页面级编排、可访问性检查和后续统一样式无需读取内部 `LoadErrorPlaceholder` 实现。
- 验证：ESLint、`tsconfig.contracts.json` 类型检查、分析工作台相关 Vitest（4 tests）和 Vite production build 均通过；本轮未启动后端。

## 完整范围与完成门槛

本专项不是 React 迁移，也不是只新增一个状态工具。以下阶段全部完成并有证据后，才能称方案 A 完成。JSDoc 是迁移辅助，不等同于 TypeScript 编译检查通过。新增 API 字段只有被真实调用链消费后才算接入。

| 阶段          | 实施项                                                               | 验收证据                                       | 当前状态                               |
| ------------- | -------------------------------------------------------------------- | ---------------------------------------------- | -------------------------------------- |
| P0 基线       | 记录工作树、用户既有改动、页面矩阵与测试入口；不启动后端服务         | 当前文件清单、检查结果、差异复核               | 已建立，持续维护                       |
| P1 契约       | 行情、预警、分析、Copilot、实时消息类型；渐进类型检查命令            | 类型检查通过，非法字段的负向类型测试生效       | 未完成                                 |
| P2 数据状态   | 请求、过期缓存、权限、空值、降级统一；防止旧请求覆盖新选择           | API→composable→页面测试；切换币种/周期竞态测试 | 核心路径部分完成                       |
| P3 工作台     | 复用 PageShell、已有主题与状态组件；统一标题、操作区、筛选和结果布局 | 组件测试、键盘操作、响应式截图                 | 未完成                                 |
| P4 核心路径   | Dashboard、Market、Alerts、Analysis、Copilot 接入统一规范            | 每条核心用户路径的回归结果                     | Dashboard、Alerts、Analysis 已部分接入 |
| P5 其余工作台 | 回测、模拟盘、套利、策略、血缘、质量隔离、存储、交易对管理           | 页面矩阵逐项核对；不能用核心页代替全部页面     | 未完成                                 |
| P6 总验收     | lint、format、类型检查、单测、构建、前端浏览器回归                   | 命令、退出码、时间、失败/跳过原因与截图        | 静态/单测/构建通过；浏览器验收未完成   |

### 实施边界

- 保留 Vue、Vue Router、Pinia、Element Plus 和 ECharts；不并行引入第二套框架或 UI 库。
- 不改后端接口、数据库、采集或计算链路；不提交或覆盖用户既有改动。
- 数据结构以实际 Java DTO/接口和 Python AI 契约为准，不通过臆造字段凑类型覆盖。
- 后端服务不重新启动。浏览器验收若需临时前端测试服务器，应说明用途和隔离方式；模拟接口验证不得冒充真实全链路验证。
- 现有视觉快照只作基线，变更后必须实际审阅差异，不能批量更新快照使测试变绿。

### 依赖方向与职责

`views → feature workspace → feature composable → api/request`；公共状态、格式化与展示组件不反向导入业务 workspace。Pinia 保存跨页面用户状态，局部 UI 状态留在组件；实时状态与业务数据、请求状态分开维护。不得为了目录整齐批量搬迁已有文件。

### 设计系统验收规则

- 使用现有 tokens.css 和 chartTheme.js；保留深浅主题、金融涨跌语义、统一间距和断点。
- 页面标题、主要操作和筛选顺序一致；一个信息区只保留必要边界，不把每项指标包装成卡片。
- 图表明确币种、周期、时间、单位、来源与数据新鲜度；未知不显示为 0。
- 所有输入有名称，键盘可操作，焦点可见；支持 reduced-motion。
- 重点检查 640/768/1024/1280 断点附近溢出、表格滚动、弹窗和抽屉焦点。

### 验证记录规则

每条记录写明命令、结果、覆盖范围与限制。进程已启动不等于测试通过；历史日志不代表当前代码；未取得退出码标记为未验证。变更引入的问题先修复，既有问题记录归因而不擅自扩展修改范围。

责任：本专项实现者维护此账本，项目维护者审阅视觉与交互结果；每个阶段提交前复核，新增路由/API/公共组件时同步更新。例外必须记录原因、涉及文件、解除条件，不默认永久豁免。

## 后续接入顺序

1. 为 `src/api` 的行情、预警、分析和 Copilot 响应补充 JSDoc/TypeScript 类型边界。
2. 在 Dashboard、Market、Alerts、Analysis 中统一使用数据状态协议。
3. 将通用状态展示抽为工作台级组件，减少页面直接拼接 `el-card` 和重复状态文案。
4. 在不改变后端接口的前提下，统一 REST 与 WebSocket 的 `source`、`updatedAt` 和过期语义。

## 验收原则

- 旧缓存不得显示为实时成功数据。
- 空数据、不可用、权限不足和请求失败必须可区分。
- 新增工作台不得自行定义同义状态字符串。
- 每次状态协议接入都必须补充单元测试，并通过 `lint:check`、`test:unit` 和 `build`。

## 当前验证记录（2026-09-07，Asia/Shanghai）

### 类型检查增量

- 已固定开发依赖 TypeScript 5.9.3，增加 `npm run typecheck`，使用 `allowJs + checkJs + strict + noEmit` 渐进检查现有 JavaScript，不改变 Vue 运行时。市场 API 的类型声明已准备，但暂不纳入检查，因当前请求/路径别名尚无类型声明边界。
- 当前明确覆盖：dataState、marketRefreshPolicy、dashboardRefreshPolicy、refreshBackoff 共 4 个生产文件，以及 `tests/types` 负向契约用例；不宣称覆盖 SFC、API 或整个源码树。
- 6 处 `@ts-expect-error` 分别保护未知字段、字符串时间、非法状态、字符串重试参数、缺失订阅数量、字符串连接标记。若类型退化使错误被接受，检查器将因无效指令失败。
- `npm run typecheck`：退出码 0。检查器实际发现并修复了原 JSDoc 泛型绑定错误。
- 4 个状态/刷新策略测试文件共 13 项通过，退出码 0。
- 类型检查覆盖范围后续必须沿真实 API/composable 调用链扩大；当前 P1 仍未完成。

- `npm run lint:check`：退出码 0，前端全量 ESLint 通过。
- `npm run test:unit -- src/utils/dataState.test.js src/api/market.test.js`：退出码 0，2 文件、9 测试通过。
- `npm run test:unit`：退出码 0，84 文件、445 测试通过，46.19 秒；包含模拟失败分支的预期错误日志。
- `npm run build`：退出码 0，Vite 生产构建通过，32.82 秒。构建不验证实际后端可用性。
- 尚未完成：完整业务契约及 SFC 类型检查、全量格式检查、变更后的浏览器及真实接口验收。
- 调用链纠正：`getKlineData` 的业务调用者是 `useAnalysisWorkbench` 的价格对比；Market 页面调用 `getMarketKline`。新增的 `dataState` 尚未被业务页面消费，因此不能将本批 API 适配计为核心页面接入完成。
- 本轮仅完善状态工具的 JSDoc、权限优先级和测试；权限拒绝独立于错误码，并清除展示数据、禁止原地重试。尚未证明整个项目的权限或缓存展示均已符合该协议。

## 2026-09-08 分析页接入进展

- `useAnalysisWorkbench` 的价格对比开始消费 API `dataState`，错误/权限状态不再进入价格曲线；保留旧响应适配，避免破坏既有调用方。
- 请求代次保护清空选择及新选择不被迟到结果覆盖；卸载保护阻止初始化请求结束后新建轮询定时器。
- 当前仅将统一状态投影到既有图表数据与警告接口，P2/P4 仍只完成核心路径的一部分。
- TypeScript 安装后，Vite 插件自动生成根目录 `auto-imports.d.ts`、`components.d.ts`；仅对这两个生成文件设置 Git 与 ESLint 排除，不排除手写声明文件。
- `npm run typecheck` 再次通过；上一轮分析 composable 3 项生命周期测试和页面 2 项回归通过。新增“旧批次最后返回”测试结果待下一次运行确认。

### 状态展示组件增量验证

- 分析 composable 4 项、Analysis 页面 2 项回归已取得退出码 0：6 项全部通过，包括旧批次晚返回和初始化期间卸载。
- 复用 `LoadErrorPlaceholder`，增加可选 `dataState`；不传时保持原布尔属性行为。传入时统一状态优先，权限拒绝隐藏内容及重试；stale/degraded 保留可用内容并提示不完整或历史数据。
- `LoadErrorPlaceholder.test.js` 5 项通过；本批 `npm run lint:check` 退出码 0。
- 该组件接口尚未在所有工作台接入；未完成浏览器截图审阅，不能称视觉专项已验收。

### 价格对比端到端状态传递（前端范围）

- `getKlineData → useAnalysisWorkbench.priceCompareStates → AnalysisWorkspace → AnalysisMarketContextSection` 已接通；按币种展示加载、空数据、权限、错误、过期与降级文本，图表 DOM 在刷新期间保持稳定并提供 aria-busy。
- HTTP 401/403 映射为无权限且不可原地重试；网络错误、408、429、5xx 可重试。格式不正确的响应返回 invalid_market_response，不再冒充合法空数组。
- 新增状态组件测试验证空/权限文案、无选择提示及图表节点稳定性。此处为模拟接口的前端测试，不是实际服务联调。

### 工程门禁

### Dashboard 状态组件接入

- DashboardWorkspace 将已有逐源分类投影为统一 loading/error/degraded/success 状态，交由 LoadErrorPlaceholder 展示；不改变各数据源的业务判定。
- AlertsWorkspace 的主列表已接入同一状态对象，覆盖 loading、empty、error 与 permission-denied 展示；其余工作台尚未批量迁移。
- MarketWorkspace 的主行情列表已接入同一状态对象，覆盖筛选空态、刷新中的 loading、保留旧数据的 degraded、非法响应 error 及 401/403 permission-denied。
- Copilot 的历史会话 REST 列表已接入同一状态对象，覆盖 loading、empty、error 与可重试失败；流式聊天阶段仍保留服务端事件驱动语义，不与普通请求状态混用。
- 回测历史列表已接入同一状态对象，区分加载失败与真实空历史；回测执行及结果状态仍由原有流程独立管理。
- 套利工作台主机会列表已接入同一状态对象，区分加载失败与无套利机会；报价筛选和机会计算逻辑未改动。
- 共享 `formatters.js` 的数值格式化函数已统一显式数值转换并纳入 `checkJs`，保留原有字符串/数字输入兼容性。
- `datetime.js` 与 `marketRealtime.js` 已补充输入/输出契约并纳入 `checkJs`；日期解析、实时行情归一化和合并工具共 38 项回归测试通过。
- 公共组件新增 warningText 保留 workspace 的具体失败源说明，删除 Dashboard 重复的警告模板，并统一警告间距。
- 回归覆盖部分失败为 degraded、全失败为 retryable error，以及公共组件保留具体提示和正常内容。仍不代表所有工作台已完成。

- 增加 `npm run verify` 串行执行 lint、format、typecheck、test:unit、build，任一步失败即停止；不启动后端，不包含浏览器验收。
- 首次全量格式检查发现 5 个文件不合规范：DataLineageWorkspace.vue、lineageLayout.js、useKlineOverlays.js、Layout.test.js、market-kline.spec.js。仅使用既有 Prettier 格式化，随后 `npm run format:check` 退出码 0。
- `npm run verify`：退出码 0；串行完成 lint、format、增量 typecheck、全量单元测试和 Vite 生产构建。测试中的 warn/error 输出来自显式失败分支用例，并非失败状态。
- 2026-09-08 再次执行 `npm run verify`：退出码 0；lint、format、typecheck 通过，全量单测 86 文件/459 项通过（34.63 秒），生产构建通过（15.28 秒）。
- 2026-09-08 Market 接入后再次执行 `npm run verify`：退出码 0；lint、format、typecheck 通过，全量单测 86 文件/463 项通过（31.77 秒），生产构建通过（10.42 秒）。
- 当前 `npm run typecheck` 退出码 0；范围为 tsconfig.contracts.json 明确列出的工具与契约文件，不能外推至完整 Vue/API 层。
- 当前全量验证基线为 86 个测试文件、463 项通过；仍未完成浏览器验收。
- 2026-09-08 DQ 隔离工作台主隔离列表接入统一数据状态元数据；可疑事件数据保持独立加载与降级，避免两类数据相互覆盖状态。
- 认证契约已补充 UserProfile、AuthenticationData、RegisterAccountInput；监控契约已补充 DataFlowOverview 与 MonitorServiceSnapshot，均纳入渐进式 checkJs 范围。
- 告警契约已补充 AlertRecord 与 AlertPage，保留页面和 Store 当前兼容的多种告警标识字段；用户偏好契约已补充 UserSymbolPreferences 与 SupportedQuoteCurrency。
- 告警通知路由概览接入独立降级状态、可见失败提示和重新读取入口；告警列表与通知概览保持独立生命周期，并由回归测试覆盖列表成功/通知失败组合。
- DQ 跨源可疑事件接入独立 loading/success/empty/degraded 状态元数据；其失败不会影响隔离主列表，主列表与可疑事件分别由定向测试覆盖。

### 2026-09-09 通知概览交互边界复核

- 修复此前新增“重新读取”仍触发通知重投的问题：组件改发 reload 事件，仅调用概览 GET；原 retry 事件保留给显式重投操作。
- 首次读取失败为 error，隐藏未取得数据的统计与配置；成功快照刷新失败为 degraded，保留并标明历史数据。加载时展示 busy 状态，较旧请求及卸载后的返回不写回。
- 新增组件按钮回归测试，覆盖查询/重投事件隔离、初始加载、首次失败与历史快照；扩展父层测试覆盖恢复、刷新失败、乱序响应与空响应拒绝。
- 本批 npm run verify 退出码 0：静态、格式、增量类型检查通过；86 个测试文件 / 467 项通过，生产构建通过。此验证不等于所有 SFC/API 已类型化。
- 浏览器动态导入失败曾出现、重跑通过，根因仍待确认；不能据此宣称不存在运行稳定性问题。此前核心 E2E 的未拦截请求仍访问本地后端端口，不能称为完全隔离的 mock 环境。
- 2026-09-09 浏览器验收：Dashboard + Market 20/20；治理工作台 1/1；执行工作台 1/1；Analysis 1/1；Alerts/Copilot 1/1；剩余可访问性、认证偏好、数据血缘和应用外壳 18/18 均通过。
- 2026-09-09 Dashboard E2E 补齐 `/api/market/price` mock 后核心 20/20 通过；仅 WebSocket fallback 仍预期访问未启动后端并记录连接失败，HTTP 业务请求已隔离。

### 2026-09-09 后续增量：契约与页面边界

- 回测契约按后端 `BacktestParams` 复核：时间为 Unix 毫秒，资金字段为 `initialCash`，策略参数放入 `strategyParams`；删除错误的 `initialCapital` 兼容声明与便捷入口强制类型断言。
- 新增回测 API 请求回归与负向类型样例；覆盖资源端点、预设策略、无运行 ID 和失败分支。
- 新增认知 SSE 协议契约（事件名、版本、序号、回调和流错误元数据）；SSE 实现尚未整体纳入 `checkJs`，因动态事件载荷仍需分层建模。
- 新增交易对配置、策略、纸面交易和认知基础 HTTP API 请求回归测试；验证实际 URL、HTTP 方法、查询参数、载荷和响应归一化。
- Backtest、Paper Trading、Strategies、DQ、Copilot、Storage Governance、Symbol Management 页面已补页面级数据状态边界；辅助数据源保持独立状态。
- 最近一次已记录的 `npm run verify`：退出码 0；测试数量以命令当次输出为准，警告/错误日志来自显式失败分支测试，不代表门禁失败。后续门禁应在提交前重新记录精确数量。

# 2026-09-09 增量：认知流协议边界

## 已落地

- 将 `src/api/cognition.js` 中的 SSE（Server-Sent Events，服务端推送事件）帧解析抽取到 `src/utils/cognitionStreamProtocol.js`。
- 解析器集中负责注释帧忽略、多行 `data` 拼接、允许事件类型校验，以及版本、事件名、序列号信封校验。
- 流式消费器仍保留在 cognition API 内，继续负责序列连续性、终态顺序、delta 合法性和 JSON 回退策略；因此本次调整只收窄了解析职责，没有改变业务状态机边界。
- 新增协议级单元测试，并通过前端完整门禁：100 个测试文件、516 个测试通过，类型检查、Lint、格式检查和生产构建均通过。

## 未覆盖范围

- `src/api/cognition.js` 尚未整体纳入 `tsconfig.contracts.json` 的严格 JavaScript 类型门禁；其动态 SSE 载荷和多种后端响应仍需逐步补齐契约，不能将本次解析器类型化等同于整个 cognition API 已完成类型治理。

## 2026-09-09 查询一致性与契约校准

- 纠正此前分页防护的状态语义：`SymbolManagementWorkspace.loadSymbolConfigs` 遇到非法 `records/total` 时进入可重试错误态，不再将协议错误展示成合法空页。合法空数组与数值字符串总数仍被接受；负数、非整数、空值及非数值总数被拒绝。
- 为主配置查询增加请求序号：旧请求的成功、失败和 finally 均不能覆盖最新查询的数据、错误或 loading。范围仅限主配置分页查询，尚未据此宣称所有候选池/辅助查询具备并发保护。
- 依据后端 `SymbolConfigView` 修正 `SymbolConfig` 契约的 `isActive` 字段，补齐采集开关、价格范围、精度与可空时间字段。分页记录复用该契约；请求参数使用 `SymbolConfigQuery`，以 `current` 取代测试中错误的 `page`。
- 类型负例校验拒绝 `active`、Date 时间对象及分页 `page` 参数。Vue 单文件组件仍未整体纳入严格类型检查，不能将契约门禁通过等同于全前端类型安全。
- 本轮新增 20 项运行时回归：分页异常与合法响应、乱序成功/失败、loading 归属、交易所列表格式、权益 tooltip 零资金、归因表数组边界、CEP 匹配时间序列化。后三类补齐此前修复缺少的直接行为测试；没有新增依赖或抽象框架。
- 本轮 `npm run verify` 已取得退出码 0：Lint、Prettier、增量类型检查通过，106 个测试文件 / 598 项通过（50.92 秒），生产构建通过（25.33 秒）。未启动后端，未执行本轮浏览器视觉或真实服务联调验收。

## 2026-09-09 Strategy API 契约交叉校准

- 依据 `StrategyController` 的真实返回值，将删除/启停从可含 `StrategyRecord` 的 mutation 响应拆为 `StrategyActionResponse { data?: null }`；新增/更新仍保留实体响应。
- `StrategyType` 补充后端服务层已确认接受的 `PRICE_ALERT/VOLUME_ALERT/WHALE_ALERT/VOLATILITY_ALERT`，同时保留开放字符串以支持扩展；前端现有四类类型保持不变。
- 新增策略动作响应负向类型样例。该校准仅更新前端契约，没有改变后端行为或前端请求路径。
- 尚待覆盖：辅助请求并发/权限状态、所有页面状态实际消费的一致性、cognition 整体类型化及浏览器验收。已有防御性空数组回退不代表生产环境曾出现相应非法响应，也不自动证明错误状态已被正确呈现。

## 2026-09-09 cognition 类型纳管评估

- 对 `src/api/cognition.js` 进行隔离式 `checkJs` 诊断，发现原有 KPI 报告 JSDoc 的泛型闭合符缺失，已修正；该问题曾导致单独纳管时直接出现 TypeScript 语法错误。
- 修正后仍有动态流相关类型错误：Axios 响应与 `ApiResponse` 的返回不一致、fetch headers 动态注入 Authorization、SSE reader/frame/final response 隐式 any，以及自定义 stream error 字段未建模。故本轮没有把 cognition.js 加入正式 `tsconfig.contracts.json`，避免以放宽类型或断言掩盖问题。
- 下一阶段应先为 `sendChatMessage`、`streamChatMessage` 建立明确的 transport 与错误扩展类型，再处理事件 payload 联合类型；当前 SSE 解析器已单独纳入协议测试，但不等于消费器整体类型安全。

## 2026-09-09 cognition 正式增量类型门禁

- `cognition.js` 已加入 `tsconfig.contracts.json`；为 `RawAgentResponse/RawStep`、SSE headers、final response、frame 参数、事件类型及 stream error 完成显式建模。
- 隔离诊断中的 7 个错误全部消除，cognition API 不再依赖整体排除来维持类型检查；动态 payload 仍由 adapter 做运行时归一化。
- KPI 埋点成功返回统一归一化为 `undefined`，与其“辅助路径、失败不打扰主流程”的调用语义一致；定向 cognition 测试 27 项通过。
- 本轮正式 `npm run verify` 退出码 0：Lint、格式、类型检查、全量单元测试与生产构建均通过；全量测试基线为 106 文件 / 598 项。未启动后端，未执行浏览器验收。

## 2026-09-09 认知响应运行时边界复核

- 纠正上一阶段表述：加入 checkJs 不代表已验证外部响应。原 `asRawAgentResponse` 仅执行类型断言，而 adapter 的 `steps.map` 仍会在对象型 steps 上失败；已删除该断言函数与重复模型定义。
- 共用消息 adapter 现在接受 unknown，校验顶层对象、steps 及 step 元素、已知字符串/布尔/有限数值字段和 viewSpec 容器。非法结构明确抛出 `invalid_cognition_message`，由既有失败链处理；可空可选字段保持兼容，不伪造成功空消息。
- SSE final 在展开 payload 前校验对象形状，避免数组或字符串经对象展开绕过顶层检查。流异常仍禁止自动重放，并清理 reader。
- 新增 26 项运行时回归（adapter 22 项，SSE final 4 项）；最终完整 `npm run verify` 退出码 0：106 文件 / 624 项测试通过（40.07 秒），构建成功（15.85 秒），Lint/格式/增量类型检查均通过。
- 验证限于前端静态检查与模拟载荷，未启动后端、未执行本轮浏览器验收。字段的业务含义、全部外部协议和所有页面状态仍不因本次校验而自动获得证明；整体目标保持未完成。

## 2026-09-09 市场与策略并发一致性

- `useMarketWorkspace.loadSourceHealth` 增加独立最新请求门，并在卸载时失效；旧健康快照或旧失败不会覆盖当前数据源选择对应的状态，也不会反向触发自动选源。
- `StrategiesWorkspace.loadStrategies` 增加请求序号，旧响应不能覆盖最新策略列表、错误或 loading；补充乱序响应与 loading 归属测试。
- 本轮完整 `npm run verify` 退出码 0：106 个测试文件 / 626 项通过，Lint、格式、增量类型检查和生产构建均通过；市场定向测试 2/2、策略定向测试 7/7 通过。未启动后端。

## 2026-09-09 Paper Trading 账户并发一致性

- `PaperTradingWorkspace` 的路由账户加载与手动启动原先共用账户状态但没有请求序号；已增加统一账户请求序号，旧成功/失败及 finally 均不能覆盖新账户、表单或 loading。
- 新增来源账户加载与手动启动乱序回归测试；定向 Paper Trading 测试 5/5 通过。
- 本轮完整 `npm run verify` 退出码 0；单元测试与构建均通过，精确测试数量以该次命令输出为准。未启动后端。

## 2026-09-09 DQ 可疑事件并发一致性

- `DqQuarantineWorkbenchWorkspace` 的可疑事件链路增加独立请求序号与卸载失效标记；旧成功/失败不能覆盖最新可疑事件、摘要或 loading，且不影响主隔离链路。
- 定向 DQ 测试 6/6 通过；本轮完整 `npm run verify` 退出码 0：106 个测试文件 / 628 项通过，Lint、格式、增量类型检查及生产构建均通过。未启动后端。

## 2026-09-09 回测执行一致性

- `BacktestWorkspace.runBacktest` 增加执行请求序号；并发运行时旧创建/详情响应、异常及 finally 不会覆盖最新结果、错误或 loading。
- 创建运行或读取详情返回非法结构时，统一进入可重试 `error` 状态，不再仅弹消息后伪装为空状态。
- 新增并发结果与非法响应回归测试；定向回测测试 7/7 通过。本轮完整 `npm run verify` 退出码 0，生产构建成功，未启动后端。

## 2026-09-09 Alerts 主列表一致性

- `AlertsWorkspace.loadAlerts` 增加独立请求序号，旧告警列表响应、异常和 finally 不会覆盖最新筛选结果、统计、错误或 loading。
- 按 `AlertPage` 契约统一解包并校验 `records` 数组及非负安全整数 `total`；空响应或错误结构进入可重试 error，而不是伪装成空成功。
- 新增非法分页响应回归测试；本轮完整 `npm run verify` 退出码 0，106 个测试文件全部通过，生产构建通过，未启动后端。

## 2026-09-09 套利快照与实时事件协作复核

- 复核结论：请求序号只隔离 REST 请求乱序，不能防止 REST 快照覆盖请求等待期间已经合入列表的 WebSocket 事件。此前把这两种并发问题等同的说明不准确。
- `ArbitrageWorkbenchWorkspace.loadData` 为当前请求保留等待期间通过筛选的事件，在应用快照后按到达顺序重放，沿用 symbol/时间/route 业务键去重。暂存最多 120 条，与列表上限一致；新查询重置暂存，卸载和当前请求结束时释放。
- `handleArbitrageEvent` 的交易所筛选同时识别 camelCase 与 snake_case，与已有事件归一化支持范围一致。
- `ArbitrageWorkbench.test.js` 从 1 项扩展至 6 项，新增旧请求成功/失败、实时事件保留与去重、snake_case 交易所过滤及切换查询隔离、卸载后禁止回写场景；定向测试 6/6 通过。
- 边界：此修改不提供历史事件完整性保证，不改变服务器快照与汇总统计的生成时点，也未增加后端或浏览器端到端验证。全量门禁结果见下续记。
- 本轮完整 `npm run verify` 退出码 0：Lint、格式、增量类型检查、106 文件 / 639 项单元测试及生产构建全部通过；构建耗时 21.60 秒。此次门禁不包含浏览器验收，整体前端治理目标仍未完成。

## 2026-09-09 认证入口重复提交保护

- `Register.vue` 的异步表单校验与请求启动之间存在竞态：连续点击可能让多个调用同时通过校验并发起注册请求。已在校验前及校验完成后增加 `loading` 双重门闩。
- `Login.vue` 原有提交保护已复核，无需重复修改；本轮没有改变认证接口、跳转逻辑或错误提示语义。
- 当前仓库没有 Register 组件测试文件，因此未声称存在组件级回归覆盖；完整门禁仍通过：106 文件 / 642 项测试，生产构建耗时 20.89 秒。未启动后端，未执行浏览器验收。

## 2026-09-09 交易对辅助目录响应契约

- `SymbolManagementWorkspace` 的候选交易对、计价货币、批量候选池接口均按 API 契约要求数组响应；非法成功载荷不再静默变为空列表，而是进入对应错误状态，同时保留各自请求序列与卸载失效保护。
- 合法空数组仍表示 empty，不与协议错误混淆；展示组件中的空数组防御性读取未改动，因为它们不负责判定接口成功与否。
- 定向 Symbol Management 测试 18/18 通过；本轮完整 `npm run verify` 退出码 0：Lint、格式、增量类型检查、106 文件 / 644 项测试和生产构建全部通过，构建耗时 21.41 秒。未启动后端，未执行浏览器验收。

## 2026-09-09 未读数全调用链契约复核

- 纠正此前局部结论：Layout 的 `Number()` 有限数检查仍接受布尔值、空字符串等载荷，且可将字符串本身写入 Pinia；Dashboard 的同类转换还接受负数、小数。仅覆盖标准信封的测试不足以证明计数契约完整。
- 新增共用 `parseUnreadCount(unknown): number` 并纳入增量类型检查，供 Layout 与 Dashboard 使用：支持标准信封、裸数字及旧 count 字段，兼容十进制数字字符串，但最终只输出非负安全整数；拒绝非法容器、缺失值与非 200 业务码。标准信封 data 为 null 时，不回退到旁路 count 字段。
- Layout 的未读数刷新失败保留最后有效计数并降级 API 健康状态，不再用 0 覆盖真实数据；Dashboard 也使用同一规则保留计数。API 函数继续保持原有信封契约，不改变其他告警接口。
- 新增 44 项测试：解析器 30 项、真实 Axios 解析及拦截器 5 项、Layout 5 项、Dashboard 4 项；4 个定向文件共 77 项通过。前端状态测试使用模拟请求，没有启动后端或声称完成浏览器验收。
- 仍未证明：Layout 与 Dashboard 并行请求及 WebSocket 增量计数之间的全局时序一致性。此次解析器统一不等于消除了所有实时状态竞争；整体目标继续保持未完成。
- 本轮完整 `npm run verify` 退出码 0：Lint、格式、增量类型检查、107 文件 / 689 项单元测试及生产构建通过（22.09 秒）；未启动后端。
## 2026-09-09 未读数共享状态不变量

- `useAppStore.setUnreadCount` 现在在 Pinia 共享状态边界拒绝负数、非整数、非数字和超出安全整数范围的值；拒绝时返回 `false` 且保留既有状态，避免未来新增调用方绕过页面层解析后污染全局未读数。
- 新增 6 个 store 回归用例；定向 store 测试 32/32 通过。
- 本轮前端全量门禁 `npm run verify` 通过；构建成功（Vite built in 18.60s）。
- 本轮仍未启动后端或浏览器端到端环境，以上结论限定于静态检查、类型检查、单元测试和生产构建。

## 2026-09-09 血缘接口契约与页面失败状态闭环

- 依据 `DataLineageController.nodes/links` 的真实成功响应（`ApiResponse<List<Map<String,Object>>>`），把响应解析固定在血缘 API 边界。兼容原有裸数组测试/调用形态，但缺失载荷、非数组、非法记录以及非 200 业务码不再静默变成空数组。
- 在已纳入 `checkJs` 的 `contracts/dataLineage.js` 增加接受 `unknown` 的节点/链路解析器：验证列表容器、记录容器、节点标识和链路端点，不改变附加字段。合法 `[]` 仍是空数据。这不是对所有运行态字段的完整 Schema 验证。
- 工作台直接消费业务数组。节点失败进入可重试 error；链路失败保留节点，进入带错误码和重试按钮的 degraded；成功重试清除错误。既有请求序列和卸载失效保护保留。
- 新增 20 项运行时测试：畸形列表、受控业务码、空数组、缺失标识、错误恢复、过期请求成功/失败、卸载晚到，以及真实 Axios 序列化/拦截器 → API → 页面两条集成链路；另新增静态返回类型测试，防止调用者重新依赖响应信封。
- 全量单元测试 107 文件 / 715 项通过。后端未启动；浏览器视觉与端到端验收未执行。节点和边仍由独立端点读取，跨端点同一版本快照未得到保证；不将本次契约治理描述为解决了该问题。
- 纠正历史说明：把 `a || b` 改成 `a ?? b` 只改变对 `0/false/空字符串` 的处理，`null/undefined` 仍回退。本轮只对血缘接口实施明确的载荷存在性检查，不能据此声称认证或模拟盘所有空载荷问题已经解决。
- 完整 `npm run verify` 退出码 0：ESLint、Prettier、增量 TypeScript 检查、全部单元测试及生产构建通过（15.58 秒）。本次沿用既有状态协议和契约目录，无新增依赖或通用请求框架。

## 2026-09-09 回测策略目录契约收敛

- `BacktestWorkspace.loadStrategies` 原先用 `res?.data || []`，会把成功但畸形的目录响应静默降级为空目录。新增 `parseStrategyCatalog(unknown)`，在 API 边界验证统一响应码、数组容器及字符串/对象条目；合法空数组仍保留为空目录。
- 页面现在只消费 API 返回的已校验数组；解析失败明确沿用内置策略并展示可重试提示，不影响回测参数和结果路径。
- 新增 7 项 API/页面回归测试，覆盖 null、对象、布尔值、空字符串条目、受控业务码及用户可见降级。定向测试 21/21、类型检查通过。
- 完整 `npm run verify` 退出码 0：107 文件 / 722 项测试通过，生产构建成功（15.57 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 回测历史列表契约下沉

- `getRecentBacktestRuns` 依据统一回测历史响应边界，在 API 层新增数组解析与业务码校验；页面不再自行拆解 `data` 信封，仅保留最终数组防御。
- 畸形响应和非成功业务码继续进入可重试错误状态，合法空数组保持 empty；已有请求序列保护未改变。
- 定向回测 API/历史面板测试 21/21 通过；全量 `npm run verify` 通过：107 文件 / 722 项测试，构建成功（15.66 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 回测历史与策略目录统一边界复核

- 本轮策略目录与回测历史均由 API 层返回已验证数组，页面层不再负责解析 transport envelope；非法载荷进入既有可重试/降级状态，合法空数组保持 empty。
- 分析模型信号、漂移和后验接口暂未强行合并：当前多个调用者消费不同字段形态，缺少足够统一的真实后端 Schema；继续改造前需先建立各自契约，避免将不同业务载荷错误归并。
- 经核对 `AnalysisAdvancedController`，三者共享的是“对象信封 + `items` 数组 + 治理元数据”协议，因此新增 `parseModelAnalysisEnvelope`，保留 `gate`、`recommendation` 等字段，仅校验对象、数组及条目容器；不同业务条目的字段语义仍未混合。
- API 层已迁移 `getModelSignals`、`getModelDrift`、`getModelOutcomes`；页面/组合式函数继续消费同一对象，不再各自承担 transport envelope 解析。
- 全量 `npm run verify` 退出码 0：107 文件 / 722 项测试通过，生产构建成功（16.46 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 模型分析契约证据补齐

- 为已接入 `getModelSignals`、`getModelDrift`、`getModelOutcomes` 的 `parseModelAnalysisEnvelope` 增加独立契约测试，覆盖标准信封解包、元数据保留、合法空列表、缺失/畸形 `items`、畸形条目和 204/401/403 业务码。
- 全量 `npm run verify` 退出码 0：108 文件 / 739 项测试通过，生产构建成功（18.07 秒）。未启动后端或执行浏览器端到端验收。
- 全量 `npm run verify` 退出码 0：107 文件 / 722 项测试通过，生产构建成功（15.70 秒）；`git diff --check` 针对本轮文件通过。未启动后端或执行浏览器端到端验收。

## 2026-09-09 策略目录条目标识契约加固

- 复核发现策略目录解析器此前只验证“对象”，`{description: ...}` 等无身份对象会被页面过滤后静默形成空目录。现要求对象至少具有非空 `id`、`code` 或 `name` 之一；字符串仍要求非空。
- 新增无标识对象回归用例；定向回测 API 测试 14/14、类型检查通过。
- 全量 `npm run verify` 退出码 0：107 文件 / 723 项测试通过，生产构建成功（27.30 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 套利机会响应契约下沉

- 依据套利 API 的真实业务载荷，新增 `parseArbitrageResponse`：校验统一业务码、对象载荷以及 `items`、`topSymbols`、`topRoutes` 三个数组字段；非法成功载荷不再被工作台静默转换为空列表。
- `getArbitrageOpportunities` 现在对外返回已校验业务对象，页面兼容既有测试 mock 的 envelope，并继续保留 REST 快照与实时事件合并逻辑。
- 新增 4 项异常载荷测试并修正 API 类型声明；相关定向测试 12/12 通过。全量 `npm run verify` 退出码 0：108 文件 / 742 项测试通过，构建成功（17.22 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 分析工作台对象载荷解包统一

- `useAnalysisWorkbench` 的 10 个对象型业务应用函数统一使用 `unwrapObjectPayload`；明确区分业务对象、数组和空载荷，`data: null` 不再回退读取外层传输信封。
- 保留模型分析、风控、质量、管道、链上流向等各自字段语义；价格对比等数组型链路未套用对象解析器，避免错误泛化。
- 定向生命周期测试 4/4 通过；全量 `npm run verify` 退出码 0：108 文件 / 742 项测试通过，生产构建成功（26.00 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 DQ 隔离工作台对象载荷解包统一

- 将 DQ 隔离工作台主查询、自治状态及人工操作回写中的对象载荷读取统一为 `readObjectPayload`；`data: null`、数组或空值不会再回退为外层传输对象。
- 未改变主数据、可疑事件、人工接管和 incident 状态的业务语义；既有请求序列、卸载保护和失败提示保持不变。
- 定向 DQ 测试 7/7、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 742 项测试通过，生产构建成功（22.51 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 决策反馈 KPI 数值边界加固

- `decisionFeedbackKpi.numberOr` 不再把布尔值、对象、数组、`NaN` 或无穷值转换成指标数字；仍兼容后端可能返回的有限数字字符串。
- 该约束覆盖总量字段及 `decisionQualitySourceBreakdown` 行级数值字段，避免异常 KPI 进入共享分析状态。
- 新增 7 项异常值回归测试；定向测试 10/10、类型检查通过。全量 `npm run verify` 退出码 0：108 文件 / 749 项测试通过，生产构建成功（19.03 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 分析回测归因空载荷处理

- `loadAttributionById` 改用分析工作台统一对象载荷读取器；`data: null`、数组和空对象不再被当作有效归因结果，进入“未找到归因数据”分支。
- 保留已有 Run ID 校验、加载状态清理和异常提示；未改变归因字段映射。
- 定向分析生命周期测试 5/5、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 750 项测试通过，生产构建成功（14.48 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 分析数组兼容回归修复

- 复核对象解包改造后发现 `unwrapArrayPayload` 若直接委托对象读取器，会把合法裸数组转换为空对象并丢失模型信号；现先保留裸数组，再解析对象信封。
- 新增分析组合式函数裸数组回归测试；定向测试 5/5 通过。
- 全量 `npm run verify` 退出码 0：108 文件 / 750 项测试通过，生产构建成功（10.68 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 模拟盘账户响应契约统一

- `startPaperTradingAccount`、`getPaperTradingAccount`、`feedPaperTradingBar` 和 `feedPaperTradingRealtimeBar` 统一接入 `parsePaperTradingAccountResponse`，在 API 边界校验账户对象、`accountId` 和业务码。
- 性能与交易明细接口未套用账户快照契约，继续使用各自通用响应形态；回测跳转模拟盘也复用同一账户校验。
- 新增账户异常响应回归测试；定向测试 11/11、类型检查通过。全量 `npm run verify` 退出码 0：108 文件 / 751 项测试通过，生产构建成功（10.38 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 策略配置响应契约统一

- `src/contracts/strategy.js` 新增策略列表、对象、操作响应解析器：统一处理业务码、裸数组/`data`/分页 `records` 形态，规范化 JSON 字符串参数、空参数和 `enabled` 的布尔表示，并拒绝非法记录或非法参数载荷。
- `src/api/strategy.js` 将列表、详情、创建、更新、删除、启停和统计接口的响应校验收敛到 API 边界；`StrategiesWorkspace` 删除重复解包、参数解析和状态转换，只消费已规范化列表。
- 测试同步改为模拟 API 边界输出，并覆盖非法响应进入可重试错误态；定向测试 10/10、类型检查和 lint 通过。全量 `npm run verify` 退出码 0：108 文件 / 752 项测试通过，生产构建成功（9.67 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 交易对配置读取契约统一

- `src/contracts/symbolConfig.js` 新增分页配置与数组载荷解析器，统一校验业务码、分页 `records/total` 结构及数组元素形态。
- `src/api/symbolConfig.js` 将启用交易对、分页配置、可采集交易对和候选交易对的读取校验收敛到 API 边界；写操作和管理员目录保持原有响应形态，避免未经确认的泛化。
- 修正了请求层已解包与契约层再次解包的边界兼容，并补充相应类型断言；定向测试 21/21、类型检查通过。全量 `npm run verify` 退出码 0：108 文件 / 752 项测试通过，生产构建成功（9.48 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 认证响应契约加固

- `src/contracts/auth.js` 新增认证与用户资料运行时解析：认证响应必须包含非空 `accessToken`，用户资料必须包含合法 `userId` 与 `username`，并统一拒绝非 200 业务码。
- `src/api/auth.js` 的登录、刷新令牌和当前用户读取改为在认证 API 边界校验；未改变真实令牌仅存内存、刷新令牌由 HttpOnly Cookie 管理及开发演示会话策略。
- 新增认证异常响应回归测试；定向测试 4/4、类型检查通过。全量 `npm run verify` 退出码 0：108 文件 / 753 项测试通过，生产构建成功（9.87 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 Copilot 会话管理响应契约加固

- `src/contracts/cognition.js` 新增会话列表与删除响应解析器；列表记录必须包含非空 `sessionId`，删除结果必须明确包含布尔 `deleted` 与会话 ID，业务错误码不会被当作成功数据。
- `src/api/cognition.js` 将会话列表和删除接口接入契约边界；历史消息仍保留现有消息模型归一化，SSE（Server-Sent Events）流继续使用独立的 `parseCognitionSseFrame` 协议解析。
- 定向 Copilot API 测试 37/37、类型检查通过。全量 `npm run verify` 退出码 0：108 文件 / 753 项测试通过，生产构建成功（10.06 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 存储治理读取契约加固

- `src/contracts/storageAdmin.js` 新增存储概览、使用趋势、生命周期策略及生命周期任务的对象/数组响应解析器，统一校验业务码、数组元素结构和对象载荷形态。
- `src/api/storageAdmin.js` 将上述读取和生命周期更新/任务查询接口接入契约边界；未对未确认返回形态的动作接口做泛化改写。
- 定向存储治理 API 测试 3/3、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 753 项测试通过，生产构建成功（10.26 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 用户交易对偏好响应边界统一

- 复用 `unwrapPreferences` 校验自定义交易对接口返回的完整用户偏好，而非仅判断对象类型；`selectedSymbols` 必须为非空字符串数组元素，避免不完整响应进入行情订阅状态。
- 保持读取、更新和自定义添加接口的请求结构及默认降级行为不变；补充不完整自定义响应回归测试。
- 定向偏好测试 5/5、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（13.38 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 交易对管理操作响应边界统一

- 候选交易对校验、批量导入、管理员目录校验和管理员同步接口统一接入对象载荷解析，校验业务码及对象结构；管理员同步保留 `SymbolCatalogSyncResult` 的具体类型。
- 未对删除、启停等尚未确认具体返回字段的接口强行泛化，避免把未知响应误标为成功；现有请求参数和页面业务流程保持不变。
- 定向交易对 API 测试 3/3、类型检查通过。全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（10.84 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 用户偏好计价货币契约修正

- 根据页面和测试的真实消费形态，将 `SupportedQuoteCurrency` 明确为 `{ quoteCurrency: string, symbolCount?: number }`，不再声明为错误的 `string[]`。
- 计价货币响应现在拒绝非对象项、缺少 `quoteCurrency` 或空字符串，避免无效选项进入行情偏好选择器。
- 定向偏好/选择器测试 7/7、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（11.28 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 监控趋势数据点边界加固

- `src/api/monitor.js` 的数组响应校验新增元素级检查；DQ 趋势和源健康趋势拒绝字符串、数字、数组嵌套等非对象数据点，避免非法点进入图表计算。
- 保持监控对象快照和各端点字段开放性不变，仅收紧数组容器中可被消费的数据形态。
- 定向监控测试 26/26、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（10.65 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 预警 API 共享响应边界统一

- `src/api/alert.js` 的 16 个端点统一经过传输边界：拒绝非对象响应，拒绝除成功及受控 204/401/403 外的业务码，并保留完整 `ApiResponse` 供页面按端点解析。
- 明确保留 401/403 给认证刷新和路由守卫处理，保留 204 作为无内容业务响应；未改变预警分页、通知概览和实时推送的数据字段。
- 全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（12.74 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 市场对象型响应边界统一

- `src/contracts/market.js` 新增对象型市场响应解析器；基于后端 `MarketDataController` 的 `PriceData`、`MarketDataDTO` 等对象返回，收紧资金费率、24 小时行情、市场概览、实时价格、多源价格和价差接口。
- 保留 K 线接口既有 `EMPTY/UNAVAILABLE` 数据状态协议，未将其误套对象解析；对象接口拒绝数组、空载荷和非成功业务码。
- 定向市场/布局/行情测试 40/40、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（10.27 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 多源 K 线响应契约统一

- 基于后端 `MarketDataController` 的 `KlineResponse`，新增独立多源 K 线解析器：响应必须为对象并包含数组型 `data`，`count` 存在时必须为安全整数。
- 未改变单源 K 线的 `EMPTY/UNAVAILABLE` 与 `dataState` 降级协议，避免把两类 K 线接口错误合并。
- 定向市场、Dashboard、行情测试 36/36、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（12.30 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 资金费率历史字段契约统一

- 基于后端 `FundingRateHistoryResponse`，新增资金费率响应解析：校验 `symbol`、`history` 数组、非负安全整数 `count`、`OBSERVED/NO_SAMPLE` provenance，以及可空对象 `latest`。
- `getFundingRateHistory` 接入字段级契约；未改变行情工作台对无样本和历史趋势的展示降级语义。
- 定向市场 K 线测试 13/13、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（14.40 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 市场 K 线与资金费率契约复核

- 复核多源 K 线与资金费率契约后，确认 `getMarketData` 是有意保留的 raw 缓存接口，现有测试要求其可透传原始对象；撤回不适配的列表强校验，避免破坏陈旧缓存回退语义。
- 多源 K 线和资金费率字段级解析保持有效，未改变单源 K 线降级协议。
- 全量 `npm run verify` 退出码 0：108 文件 / 754 项测试通过，生产构建成功（14.93 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 用户偏好写入边界加固

- `updateUserSymbolPreferences` 现在在请求前拒绝非数组、空字符串和非字符串元素；`addCustomUserSymbolPreference` 拒绝空 symbol 或 quoteCurrency，避免无效值进入后端及行情订阅状态。
- 保持合法请求参数、服务端响应解析和行情页保存流程不变；新增写入前置校验回归测试。
- 定向偏好测试 6/6、类型检查通过；全量 `npm run verify` 退出码 0：108 文件 / 755 项测试通过，生产构建成功（22.18 秒）。未启动后端或执行浏览器端到端验收。

## 2026-09-09 CEP 与反事实回放接口契约统一

- 基于 `crypto-api-service/CognitionController` 与 `crypto-cognition` 中的真实 DTO，为 `compileCepRule`、`dryRunCepRule`、`replaySandbox` 增加运行时响应解析；分别校验非空编译字符串、dry-run 状态/触发时刻数组，以及回放双轨数组、叙事字段和因果声明标志。
- 保留 ChatPanel 对旧测试替身响应信封的兼容，不改变 `/rule` 与 `/replay` 的业务链路；接口边界现在会拒绝缺失关键字段的成功响应，避免页面默认值伪装为有效结果。
- 验证记录更正：原记载的 12.92 秒构建来自此批修改之前，不能证明此批契约已通过。随后完成请求边界与测试样本修正的全量验证为 108 文件 / 755 项通过、构建 16.38 秒；以下复核记录给出最新代码验证。

## 2026-09-09 认知域契约与测试一致性复核

- 按后端 `CognitionController.CepCompileRequest` 恢复 symbol 可省略/null 的服务端默认行为，补齐 64 字符长度边界；回放 symbol/targetTime 同样遵循后端 64 字符上限。
- 修正 `CepDryRunRequest.compiledRuleJson`、`ReplaySandboxRequest.targetTime` 为字符串，修正三类 API 已解包返回值的文档类型。恢复被误放入 CEP 样本的 KPI 测试。
- 回放四条数值序列现在必须与 timestamps 等长且元素为有限数值，拒绝字符串、null、NaN/Infinity 和错位数据，不自动补零或截断。
- 新增 18 项测试，覆盖请求前拒绝、服务端默认值保留、错误业务码、非法响应及回放序列对齐。没有引入新依赖。
- 本次修改后 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 773 项测试通过，生产构建 15.31 秒。未启动后端，未执行浏览器端到端验收；这些结果不代表全前端治理目标已全部完成。

## 2026-09-09 回测运行资源契约统一

- 基于 `BacktestRunController` 真实接口约定，为创建、详情、交易明细和权益曲线 API 增加运行时响应解析；创建结果要求 32 位十六进制 `runId`，详情要求对象，明细/权益要求对象数组。
- 回测详情、交易明细、权益曲线及便捷 `runBacktest` 统一使用已解包业务值，并校验 runId 后再发起请求；页面层保留结果字段归一化以兼容 `BacktestResult` 的扩展字段。
- 回测 API 与三个工作台专项测试 27/27 通过；全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 773 项测试通过，生产构建 16.02 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 Why 分析响应契约统一

- 基于 API 服务 `CognitionController.getWhyAnalysis` 与 Python `WhyResponse` 契约，为 Why API 增加核心叙事结构校验，并兼容 `counterEvidence` / `counter_evidence` 两种序列化命名。
- 校验 `summary`、drivers、反证、类比及其关键字段；alertId 在请求前拒绝空值，避免页面把异常响应当作空证据图展示。
- Why/Copilot 定向测试 24/24 通过；全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 773 项测试通过，生产构建 13.56 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 Why 响应规范化复核

- 根据 Java `WhyResponse` 的 `@JsonProperty` 规则，契约边界将 `counter_evidence`、`execution_path`、`degraded_reason`、token/latency/correlation 字段统一映射为前端驼峰模型；保留原字段，兼容现有调用方。
- 新增 Why 蛇形响应规范化回归测试，避免“校验通过但页面读取不到字段”的静默展示错误。
- 全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 774 项测试通过，生产构建 17.26 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 回测资源 ID 边界统一

- 回测详情、交易明细、权益曲线和从回测创建模拟盘四个资源端点统一复用 32 位十六进制 `runId` 校验；非法 ID 在请求前拒绝，避免向后端构造无效路径。
- 未改变成功响应、页面展示或业务流程；新增/更新回测 API 契约测试覆盖合法资源调用与非法 ID 分支。
- 全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 774 项测试通过，生产构建 14.45 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 WhyDrawer 数据状态统一

- `WhyDrawer.vue` 接入共享 `createDataState`，将追因分析明确建模为 loading、error、success、empty 状态；保留既有错误文案、重试按钮和抽屉交互。
- 内容区改用统一 success 状态判断，避免页面继续由多个局部布尔值隐式决定是否展示数据。
- WhyDrawer 专项测试 6/6 通过；全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 774 项测试通过，生产构建 13.60 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 KPI 决策质量过滤契约补齐

- 根据 `CognitionController.getKpiReport` 实际请求参数，补齐 `decisionQualitySignalSource`、`decisionQualityStrategyType`、`decisionQualityInterval`、`decisionQualityAccountId` 的前端类型声明与查询参数透传。
- 保持已有零值过滤语义及 KPI 埋点失败静默策略不变；新增请求断言覆盖四个决策质量过滤项。
- 全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 774 项测试通过，生产构建 19.42 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 监控趋势查询边界统一

- `getDqTrend` 与 `getSourceTrend` 统一规范化 `limit`：仅接受正安全整数，非法值回退 60，超过 1200 的值封顶，避免构造无意义或过大的趋势查询。
- 测试通过真实 Axios adapter 配置检查最终请求参数，未改变监控响应和页面状态语义。
- 全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 779 项测试通过，生产构建 11.11 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 Dashboard 趋势消费边界收敛

- `useDashboardWorkspace` 的 DQ 趋势与来源覆盖趋势改为直接消费 `getDqTrend`/`getSourceTrend` 已验证的数组，不再在页面层把非法响应降级为空数组。
- 保留页面自身的字段映射与倒序展示逻辑；异常继续进入既有局部降级状态，不改变用户可见文案和刷新流程。
- Dashboard 专项测试 12/12 通过；全量 `npm run verify` 退出码 0：ESLint、Prettier、类型检查通过，109 文件 / 779 项测试通过，生产构建 10.57 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 Dashboard 趋势契约复验

- 复验页面移除重复解包后的实际调用链，确认监控 API 的数组边界与 Dashboard 字段映射、倒序展示逻辑保持一致。
- 全量 `npm run verify` 退出码 0：109 文件 / 779 项测试通过，生产构建 11.53 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 DQ 可疑事件响应契约统一

- 基于 `MonitorController.dqSuspect` 的真实返回结构，为 `getDqSuspectEvents` 增加 `summary` 对象、`bySource` 数组和 `items` 数组的结构校验，并校验数组元素均为对象。
- DQ 工作台改为消费已验证的响应，保留空数组作为稀疏数据的正常状态，不再把缺失结构的成功响应伪装成空结果。
- DQ/监控专项测试 32/32 通过；全量 `npm run verify` 退出码 0：109 文件 / 779 项测试通过，生产构建 12.41 秒。未启动后端或执行浏览器端到端验收。

## 2026-09-09 DQ 可疑事件查询边界统一

- 根据 `MonitorController.dqSuspect` 的实际范围，将 `minSigma` 规范化到 0–100，`recentHours` 规范化到 1–168，`limit` 规范化到 10–500；非法值使用后端默认等价值。
- 通过真实 Axios adapter 断言最终查询参数，保持稀疏结果和已有 DQ 工作台状态语义不变。
- 监控专项测试 28/28 通过；全量 `npm run verify` 退出码 0：109 文件 / 779 项测试通过，生产构建 10.86 秒。未启动后端或执行浏览器端到端验收。
