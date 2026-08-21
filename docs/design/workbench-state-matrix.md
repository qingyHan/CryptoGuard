# 前端工作台状态矩阵

> 最后更新：2026-07-31
> 适用范围：`crypto-frontend` 的受保护工作台。本文记录状态责任与代码证据，不替代真实环境验收。

## 1. 状态语义

| 状态     | 判定                             | 展示要求                                                    | 禁止行为                         |
| -------- | -------------------------------- | ----------------------------------------------------------- | -------------------------------- |
| 加载     | 首次请求或用户主动刷新尚未完成   | 骨架、局部 loading 或按钮 loading；图表型页面使用图表形骨架 | 用全零 KPI 冒充已加载结果        |
| 空       | 请求成功，但当前范围确实无记录   | 说明为空的原因，并提供创建、重置筛选或重新加载动作          | 只显示“暂无数据”且没有下一步     |
| 错误     | 主数据请求失败，当前结果不可判断 | 持久错误说明和重试入口；toast 只作补充                      | 清空数据后渲染为空态             |
| 部分失败 | 多源请求中仍有可信结果可展示     | 明确缺失的来源/板块，并保留其余数据                         | 隐去失败来源或把合成值标成真实值 |
| 离线     | WebSocket 断开或实时链路不可用   | 全局离线横幅；实时数据面降饱和；保留轮询/历史数据说明       | 继续显示 LIVE 或暗示数据仍实时   |

## 2. 工作台责任矩阵

“事务态”表示错误只属于一次用户动作，不应替换整个工作台；例如回测运行失败、模拟盘写入失败。

| 工作台             | 加载                     | 空                                 | 错误                                       | 部分失败                                           | 离线                         | 主要代码证据                                         |
| ------------------ | ------------------------ | ---------------------------------- | ------------------------------------------ | -------------------------------------------------- | ---------------------------- | ---------------------------------------------------- |
| Dashboard          | 图表形初始骨架           | 预警与 K 线均为可操作空态          | 六类数据源全部不可用时进入可重试页错       | 列出失败来源并保留其余数据；DQ/服务状态独立降级    | 全局横幅；状态卡显示服务异常 | `DashboardWorkspace.vue`、`useDashboardWorkspace.js` |
| Market             | 页面骨架、行情卡 loading | 行情空态可重新加载                 | `LoadErrorPlaceholder` 可重试              | 多源健康与对比面板独立呈现                         | 数据面降饱和，轮询横幅保留   | `MarketWorkspace.vue`、`MarketTickerGrid.vue`        |
| Analysis           | 图表形初始骨架           | 无交易对时可重新读取               | `LoadErrorPlaceholder` 可重试              | 管道、DQ、模型证据各自表达来源与缺口               | 全局横幅                     | `AnalysisWorkspace.vue`                              |
| Alerts             | 列表骨架                 | 区分“无告警”与“筛选无结果”         | 主列表持久错误并可重试                     | 通知路由失败不覆盖主列表；证据 provenance 降级可见 | 统计条 + 全局横幅            | `AlertsWorkspace.vue`、`AlertsManagementCard.vue`    |
| Copilot            | 会话/推理阶段 loading    | 无历史时提供领域快捷指令           | 会话列表失败局部降级；发送失败保留当前消息 | grounded、evidenceCount 与 dataMissingReason 可见   | 全局横幅                     | `CopilotWorkspace.vue`、`ChatPanel.vue`               |
| Arbitrage          | 表格 loading             | 区分无机会与筛选无结果             | 持久错误 + 重新加载                        | 来源计数与估算成本标签独立呈现                     | 实时状态卡 + 全局横幅        | `ArbitrageWorkbenchWorkspace.vue`                    |
| Strategies         | 表格 loading             | 引导创建策略                       | 持久错误 + 重新加载                        | 不适用：列表为单一主源                             | 全局横幅                     | `StrategiesWorkspace.vue`                            |
| Backtest           | 运行按钮 loading         | 未运行时说明如何产生结果           | 运行错误为事务态                           | 策略目录失败时明确使用内置清单                     | 全局横幅                     | `BacktestWorkspace.vue`、`BacktestResultPanel.vue`   |
| Paper Trading      | 启动/喂数按钮 loading    | 未启动与等待 Bar 分别说明          | 启动、喂数错误为事务态                     | KPI 旁路失败只记录诊断，不破坏撮合主流程           | 全局横幅                     | `PaperTradingWorkspace.vue`                          |
| Symbol Management  | 表格与同步按钮 loading   | 引导新增或同步目录                 | 主列表持久错误 + 重新加载                  | 候选池与计价币查询独立失败，不覆盖主列表           | 全局横幅                     | `SymbolManagementWorkspace.vue`                      |
| Storage Governance | 刷新与作业按钮 loading   | 趋势空态说明观测不足               | 全部数据失败时显示错误通知，页面刷新可重试 | `Promise.allSettled` 列出容量、策略、趋势失败项    | 全局横幅                     | `StorageGovernanceWorkspace.vue`                     |
| Data Lineage       | 血缘专用 loading         | 无节点时说明尚未建立血缘           | 节点主源失败时持久错误 + 重试              | 链路失败时仍展示节点并明确降级                     | 全局横幅                     | `DataLineageWorkspace.vue`                           |
| DQ Quarantine      | 主表与动作按钮 loading   | 区分无隔离、无跨源可疑与筛选无结果 | 主数据持久错误 + 重新加载                  | suspect 请求失败不拖垮隔离主数据，并明确说明       | 实时状态卡 + 全局横幅        | `DqQuarantineWorkbenchWorkspace.vue`                 |

## 3. 共享责任与验收边界

- `AppLayoutWorkspace` 负责所有受保护路由的全局实时断线横幅；工作台只补充本领域的数据陈旧表达。
- `LoadErrorPlaceholder` 负责页面级加载、错误、空态；多源页面可以保留已有数据并使用 warning，而不是强制切换为页错。
- mutation 失败属于事务态：保留表单/旧数据、恢复乐观更新并显示错误，不应伪装成页面加载失败。
- 当前阶段使用单测、设计守卫和 mock Playwright 验证，不包含真实交易所、Sidecar、通知通道和生产存储验收。

## 4. 防回退证据

- `tests/unit/design-hygiene.test.js` 固定 Dashboard 三段优先级、关键工作台错误入口、Backtest 降级提示与全局离线责任。
- Dashboard 单测覆盖“一个来源失败仍展示”与“全部来源失败进入页错”。
- Alerts 与 DQ 单测覆盖主请求失败不会再呈现为空数据。
- `tests/e2e/alerts-copilot-theme.spec.js` 使用 mock API 验证告警、Why Teleport、独立工作台视口几何和携带证据
  对话链路，不触发真实认知服务。
