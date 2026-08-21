# ADR-0004：智能研判采用全局工作台与业务上下文入口

| 项 | 值 |
|---|---|
| 状态 | Accepted |
| 实施状态 | Completed（前端离线架构与浏览器契约） |
| 日期 | 2026-07-31 |

## 上下文

认知层的只读工具覆盖行情、预警、套利、数据质量、运行态、资金费率、链上活动、模型特征和案例召回，
但完整多轮 Chat 曾仅由 `AlertsWorkspace` 持有，并以第二层 Drawer 覆盖预警页面。这个实现混淆了两个边界：

- Why-Engine 是围绕单条告警的局部追因能力；
- Agent Chat 是跨业务域、带历史会话和长时推理的全局研判能力。

Drawer 未 Teleport 到 `body`，同时 `PageShell` 入场动画保留了 `transform` 末帧，导致固定定位遮罩以
长页面为包含块。预警内容越多，Chat 输入区越靠文档底部。即使只修正 CSS，完整会话仍会由 Alerts
错误拥有，其他业务页也无法携带结构化上下文进入。

## 决策

1. 新增受保护一级路由 `/copilot`，由 `CopilotWorkspace` 独占完整会话工作区的页面生命周期；
2. `ChatPanel` 只负责会话、消息、推理步骤和输入交互，不再创建 Drawer 或依赖 Alerts 可见状态；
3. `WhyDrawer` 保留在 Alerts，负责单告警证据追因，并使用 `append-to-body` 保证视口级遮罩；
4. Alerts 的“智能协同大脑”“从告警开始对话”和 Why 的“携带证据继续对话”统一导航到 `/copilot`；
5. Dashboard、Market、Analysis、Arbitrage、DQ 通过共享 `CopilotLaunchButton` 提供领域上下文入口；
6. `CopilotContext` 使用封闭的 `kind`、symbol、alertId、时间锚点、证据节点和来源路由；URL 只投影稳定
   标识，完整启动提示放在一次性 Pinia launch store 中，不进入地址栏；
7. Sidecar 继续独占会话和消息持久化；前端 launch store 不是第二份会话状态，消费后立即清空；
8. Agent 继续遵守“只建议、不执行”，独立工作台不得暗示下单、配置修改或生产处置已经发生；
9. `PageShell` 动画结束后不得保留 `transform`，避免其他固定定位 Dialog/Drawer 继承页面高度。

## 后果

- 智能研判成为与行情、预警、套利和 DQ 同级的产品能力，不再要求用户先进入预警管理。
- 告警 → Why → Chat 仍保留 alertId、Trace/evidence 节点和 symbol，但转场变为显式路由，可刷新、返回和分享
  稳定标识。
- Chat 页面固定在 AppLayout 的剩余视口内，只有会话列表和消息区滚动，输入区不随源页面长度移动。
- 新业务页无需复制 router/store 逻辑，只需使用共享启动按钮并提供 `CopilotContext`。
- 一次性启动提示刷新后不会恢复；稳定上下文仍可由 URL 恢复。若未来要求完整上下文跨刷新，应扩展 Sidecar
  会话元数据，而不是把提示词写入 URL 或复制服务端会话。

## 被拒方案

- 只给原 Chat Drawer 增加固定高度：修复表象，仍保留 Alerts 对全局能力的错误所有权。
- 只保留独立路由、删除业务入口：会丢失告警证据和当前 symbol 等高价值上下文。
- 全局永久悬浮完整 Chat Drawer：与长会话、历史浏览和动态图表的空间需求冲突，并制造第二套生命周期。
- 把完整提示词放在 query string：会进入浏览历史、日志和复制链接，扩大业务数据暴露面。
- 在 Pinia 复制会话与消息：与 Sidecar 持久化形成双重权威，增加恢复和一致性问题。

## 迁移与回滚

迁移不改变 `/api/cognition/chat*` 契约和 Sidecar 数据。回滚可删除 `/copilot` 路由及业务启动按钮，并恢复
旧 Chat 容器；不得回滚 `WhyDrawer append-to-body` 和 `PageShell` 的 fixed-containing-block 修复。
若发布后发现工作台布局问题，可仅回滚页面布局，服务端会话不需要迁移或回填。

## 复核触发器

- Sidecar 会话需要持久化 context kind、alertId 或 evidence node IDs；
- Agent 获得任何写入、配置或交易执行工具；
- 真 SSE 引入跨路由恢复、断线续传或后台推理任务；
- 移动端成为主要使用场景，需要重新评估会话栏和证据栏布局；
- 出现第二个完整 Chat 状态所有者或业务页面绕过 `CopilotContext` 自行拼接导航。
