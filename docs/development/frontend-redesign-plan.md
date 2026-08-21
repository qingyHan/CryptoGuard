# CryptoGuard 前端精致化重构方案与验收记录

> 版本：v1.3 · 2026-08-21
> 范围：`crypto-frontend/`（Vue 3 SPA）
> 实施分支：`refactor/frontend-design-system`
> 状态：代码内重构与本地真实运行验收已完成，进入目标设备人工验收

本文同时回答三个问题：原方案是否可靠、当前代码实际落地到哪里、完成结论由什么证据支撑。所有结论以源码、自动化测试和真实 Chromium 渲染为准，不沿用旧文档中的估算数字。

---

## 1. 结论

原方案的技术方向可靠：保留 Vue 3、Element Plus、ECharts、Pinia 和既有 token 体系，比更换框架更符合本项目的风险收益比；“高密度专业终端 + 编辑克制”也与实时行情、质量治理、告警和 AI 研判的产品定位一致。

实施时完成了四项关键纠偏：

1. 无障碍不再以 `aria-*` 数量作为完成标准，改为语义元素、可访问名称、键盘路径、焦点管理、WCAG 对比度和 Axe 浏览器审计。
2. `!important` 不是机械清零；组件和 Element Plus 覆盖全部清除，仅在全局 `prefers-reduced-motion` 强制降级中保留 4 个必要声明。
3. 大文件按数据所有权和交互边界拆分，不以行数作为唯一指标；图表 option、反馈 KPI 归一化和大段样式已从编排器中抽离。
4. 没有为“看起来更现代”引入运行时 UI 库。新增的 `@axe-core/playwright` 只存在于测试环境。

代码内 M1–M5 已完成。Windows 受限资源环境还完成了真实 API 登录、行情、告警和血缘摘要冒烟验证；尚需在真实发布设备进行的 NVDA/VoiceOver 人工读屏、低端设备性能和真实后端长数据压力验证，属于发布验收，不伪装为已经由本地最小链路证明。

## 2. 真实落地状态

| 里程碑            | 状态 | 已落地结果                                                                                                  |
| ----------------- | ---- | ----------------------------------------------------------------------------------------------------------- |
| M1 设计系统 2.0   | 完成 | token/Element Plus 桥接、亮暗主题、4 档断点、唯一 16px 栅格 gutter、统一 focus ring；组件 `!important` 为 0 |
| M2 组件与职责归位 | 完成 | 路由薄壳、领域 Workspace/组件/composable、4 个根共享组件；菜单由 route meta 单源派生；emoji 图标为 0        |
| M3 页面精致化     | 完成 | 13 个业务工作区统一 PageShell、状态层级、移动布局、亮暗主题与后端不可用降级；登录/注册/404 同步纳入主题体系 |
| M4 动效规范       | 完成 | 时长与缓动 token 化；价格、实时状态、骨架和步骤动效支持 `prefers-reduced-motion`                            |
| M5 a11y 与质量    | 完成 | 语义按钮、跳转主内容、移动导航焦点闭环、弹层 inert、控件显式名称、Axe 门禁、19 个视觉基线                   |

移动导航已从固定覆盖式侧栏改为 240px off-canvas：支持遮罩、Escape、路由切换后关闭、焦点进入/回收、背景 `inert`、`aria-expanded` 和至少 44px 的触控目标。

## 3. 技术栈与架构判断

| 层   | 选型                      | 决策与原因                                                    |
| ---- | ------------------------- | ------------------------------------------------------------- |
| 框架 | Vue 3 + Composition API   | 保留；当前组件和组合式函数边界清晰，无迁移收益                |
| 构建 | Vite 8                    | 保留；懒加载、分包和生产构建已验证                            |
| UI   | Element Plus              | 保留；通过公开 CSS 变量接入设计 token，不再依赖组件级权重战争 |
| 图表 | ECharts + vue-echarts     | 保留；注册项已 tree-shaking，画布颜色从主题 token 解析        |
| 状态 | Pinia                     | 保留；行情高频状态使用 `shallowRef + Map` 和有界缓存          |
| 实时 | STOMP + SockJS            | 保留；WebSocket 不可用时显示真实 polling/fallback 状态        |
| 测试 | Vitest + Playwright + Axe | 单元、真实浏览器流程、视觉与 WCAG 自动审计互补                |

```text
src/
├── views/                         路由薄壳；Login/Register 为公共入口
├── features/<domain>/
│   ├── <Domain>Workspace.vue      页面编排和领域状态边界
│   ├── components/                本领域展示与交互组件
│   └── composables/               本领域数据、图表和交互逻辑
├── components/
│   ├── layout/                    应用框架、PageShell、全局状态和主题
│   └── *.vue                      4 个真正跨域共享组件
├── composables/                   跨域组合能力
├── stores/                        app / market 状态
├── api/                           按后端领域拆分的 API
├── utils/                         格式化、时间、采样、退避和错误上报
└── assets/styles/                 tokens.css + global.css + 图表主题
```

强制依赖方向为 `views → features/Workspace → components/composables → api/store/utils`。业务域不得直接依赖另一个业务域的内部组件；确需复用时下沉为跨域共享能力。

## 4. 重要实现结果

### 4.1 设计系统和视觉

- `tokens.css` 是颜色、表面、排版、间距、圆角、阴影、焦点和动效的唯一可信源。
- 13 个工作区统一使用 PageShell，路由 meta 是标题、图标和角色可见性的唯一来源。
- 涨绿跌红沿用全球加密市场惯例；24H 高低价保持中性；告警严重度和认知紫不复用涨跌语义。
- 深色 Element Tag 使用独立的可访问文本色，覆盖异步“启动中”和零评分等运行状态。
- 390px 移动视口、桌面亮/暗主题均有真实浏览器覆盖。

### 4.2 交互与无障碍

- 原生按钮和 Element 控件均具备明确的可访问名称；设计卫生测试阻止新增未命名的 select、switch、progress 和 input-number。
- 应用提供“跳到主要内容”入口，全站 focus-visible 使用统一 token。
- Why Drawer 作为传送到 body 的模态弹层，打开时对应用根节点设置 `inert`，关闭和卸载时恢复。
- 表格不再伪造 ARIA table 角色；加载和错误状态分别使用 status/alert 语义。
- Axe 在全部 13 个业务工作区及公共入口运行，亮/暗代表态均不禁用规则。

### 4.3 结构与正确性修复

- `decisionFeedbackKpi.js` 集中处理反馈 KPI 默认值、旧枚举兼容和来源分布，显式的数值 0 不再被 `||` 错误替换为默认值。
- `klineChartOption.js` 负责 ECharts tree-shaking 注册、K 线 option、tooltip 和价量格式化；`useMarketWorkspace.js` 回归数据/交互编排职责。
- `WhyDrawer`、DQ 工作台、模型结果面板和聊天面板的大段样式移入相邻样式文件，模板、行为与视觉所有权分离。
- 告警和交易对管理的分页尺寸改为具名选择器；修复交易对管理切页后又被查询逻辑重置回第一页的真实缺陷。
- Windows Playwright 默认单 worker，规避 Vite 动态模块并发加载的偶发中断；Mac/Linux 仍可使用默认并发，且可通过 `PLAYWRIGHT_WORKERS` 覆盖。
- 路由切换会显式复位 Element Plus `el-main` 内部滚动容器；视觉回归也在截图前归一化该容器，避免 Axe/Playwright 为检查节点产生的滚动污染下一张基线。
- Vite 开发环境提供显式的“本地演示”会话：不请求认证后端、刷新后可恢复，并在应用头部持续显示 `LOCAL DEMO`；生产构建无法创建或恢复该会话。

### 4.4 大文件审查结论

目前仍有少量 800 行以上文件，但“行数大”不等于仍未完成：

- DQ Workspace 的样式已经外置，保留的模板与脚本共同编排隔离、诊断、筛选和处置流程；继续机械切分会制造跨组件状态同步。
- `useMarketWorkspace.js` 的图表构造已抽离，剩余部分负责同一行情会话的订阅、轮询、查询和交互状态。
- `useAnalysisWorkbench.js` 的反馈 KPI 归一化已抽离，剩余逻辑仍属于同一分析工作台会话。
- 其他大型 Workspace/渲染器只有在出现第二个稳定消费者或独立生命周期时再拆分。

后续评审应使用“是否存在独立数据所有权、生命周期或复用边界”判断，而不是设定任意行数阈值。

## 5. 自动化验收基线

- Vitest：83 个测试文件，417 条测试。
- Playwright：48 条场景被发现；默认无后端回归 47 条通过、真实运行冒烟 1 条按环境开关显式跳过。另以 `REAL_RUNTIME_SMOKE=true` 单独接入真实 API，管理员登录和 Dashboard/Market/Alerts 主路径通过。
- 视觉回归：19 张经确认的 Chromium 基线，使用稳定截图参数、动态时间遮罩和 1.5% 最大差异阈值。
- 截图路径移除操作系统后缀，同一 Chromium 基线可在 Windows 与 macOS 复用。
- ESLint、Prettier、Vite 生产构建和 `git diff --check` 均为最终门禁。

视觉基线只遮罩真实动态时间，不遮罩业务状态、数据区域或无障碍问题。Axe 不能替代人工读屏，但可以阻止已知 WCAG 规则回退。

## 6. 页面验收清单

- [x] 组件只引用设计 token，无局部硬编码颜色和 timing。
- [x] PageShell 信息完整，主要操作位置稳定。
- [x] 数字等宽；方向、严重度和链路状态不只依赖颜色。
- [x] 加载、空、错误和后端不可用降级均可读。
- [x] 键盘可达、focus 可见、图标按钮与复合控件有可访问名称。
- [x] 390px、768px、1440px 布局具备自动化或真实浏览器覆盖。
- [x] 亮色和暗色文字、状态标签及图表语义一致。
- [x] reduced-motion 下关闭非必要动画。
- [x] 单元、E2E、视觉回归、格式、静态检查和生产构建通过。

## 7. 发布前人工验收

以下项目依赖目标设备或真实服务，不是本次“仅启动前端”环境可以真实证明的代码问题：

1. 在 macOS VoiceOver 和 Windows NVDA 上各走一遍登录、导航、行情筛选、告警处置和 Why Drawer。
2. 最小真实后端的登录、行情、告警和血缘读取已验证；仍需验证超长交易对/告警列表、WebSocket 长连接和完整错误码文案。
3. 在目标最低配置设备采集长任务、图表缩放和连续行情更新的帧率与内存。

任何一项失败都应形成可复现用例并回补到自动化测试，而不是只保留人工检查记录。

---

相关契约见 `docs/development/frontend-design-system.md`。历史 v1.0 的问题数字已经失效，不再作为当前技术债引用。
