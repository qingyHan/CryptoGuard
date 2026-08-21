# CryptoGuard 前端优化规划：架构收尾 × 视觉精修

> 制定于 2026-07-26，基于源码级诊断（tokens.css / global.css / App.vue / PageShell / 各工作台组件抽样通读）。
> 目标一句话：**简约但不简单，精致但不绚丽**——高密度专业数据工具的克制美学，不是营销页的炫技。
> 当前状态：已在独立分支完成 P0–P3 的离线实现与 mock 验收；P4、固定截图基线和 `/design` 示例页未启动。
> 逐项核验见 `../reviews/planning-implementation-review-2026-07-30.md`。

---

## 1. 现状诊断：两代设计并存

前端**不是没有设计**——它有一套相当认真的设计体系，问题是**迁移只做了一半**，新旧两代在代码里并存：

### 新一代（已建成，质量高）

| 资产                | 位置                                  | 内容                                                                                                                                                                                                               |
| ------------------- | ------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| 设计 token 体系     | `src/assets/styles/tokens.css`        | 自称"单一可信源"：brand 蓝 50–900、slate 中性灰、**涨绿/跌红金融语义色**、告警四级严重度色、认知层专用紫、8px 间距网格、圆角/阴影/动效 token。头部写明纪律："所有页面组件 ONLY 引用本文件 token，不再写硬编码颜色" |
| 版式愿景            | `src/components/layout/PageShell.vue` | 明文设计原则："Bloomberg Terminal × Linear 编辑感"——IBM Plex Serif 衬线大标题、英文小型大写 eyebrow、标题禁 emoji、入场淡入且尊重 `prefers-reduced-motion`                                                         |
| Element Plus 覆盖层 | `global.css` 前半                     | 有论证的覆盖："B 端工具应明确可点击"（按钮弃渐变用实色）、"克制阴影，无 hover translate（避免数据卡片晃动）"、紧凑表格+大写表头                                                                                    |
| 状态系统            | `LoadErrorPlaceholder.vue`            | 加载/错误/重试/骨架行数的统一封装，Dashboard 等页已接入                                                                                                                                                            |
| 工程卫生            | `frontend-build-hygiene.test.js`      | 全源码禁 `console.*`；ESLint 0 warning；Prettier                                                                                                                                                                   |

### 旧一代（残留，是"不精致感"的直接来源）

| 残留             | 证据                                                                                                                                                  | 问题                                                                                                    |
| ---------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------- |
| **旧 antd 色板** | `DashboardPriceChartCard.vue` 的 live-indicator 用 `#52c41a`；`global.css` 的 `.el-tag--success` 用 `rgba(82,196,26,.1)` + 遗留变量 `--success-color` | 新 token 的涨绿是 emerald `#10b981`——**同屏两种绿**，这是训练有素的眼睛立刻能察觉的廉价感来源           |
| **字体链断裂**   | `App.vue` 对 `html,body,#app` 设了 `-apple-system` 系统字体栈，而 `global.css` 给 `body` 设的是 `var(--font-sans)`（IBM Plex 意图）                   | `#app` 的声明特异性更近，**页面正文实际继承系统字体，token 字体只在显式设置处生效**——设计愿景被静默架空 |
| 双重 reset       | `App.vue` 与 `global.css` 各有一套 `* { margin:0; padding:0 }` + `App.vue` 硬编码背景 `#f0f2f5`（token 外的第三种灰）                                 | 谁赢取决于加载顺序，脆弱                                                                                |
| 自相矛盾的工具类 | `global.css` 尾部仍保留 `gradient-bg`、`glass-effect`、`shadow-hover`（hover 上浮）                                                                   | 与同文件前半"弃渐变、无 hover translate"的原则直接冲突                                                  |
| 内联样式散落     | 如 `DashboardPriceChartCard.vue` 的 `style="margin-right: 10px"`                                                                                      | 绕过间距 token                                                                                          |
| **无暗色模式**   | 全部样式文件仅有亮色值；滚动条 `#f1f1f1/#c1c1c1`、loading 遮罩 `rgba(255,255,255,.95)` 均硬编码亮色                                                   | 行情工具的重度场景是夜间——这是同类产品的及格线缺失                                                      |
| 图表配色未系统化 | ECharts option 在各 composable 内组装，无 `registerTheme`/集中主题模块                                                                                | 图表是行情工具的脸面，散装配色让整体观感失控                                                            |

**诊断结论**：这不是"从零做设计"，而是**完成一次已经开始的迁移**——把新一代设计语言贯彻到每一个叶子组件，再补齐暗色模式与图表主题两块缺失的地基。这比从零做便宜得多，也是本规划可行性的基础。

---

## 2. 设计哲学：把"简约但不简单，精致但不绚丽"翻译成可判定的规则

原则必须可判定，否则会退化成品味争论。本项目的八条铁律：

1. **数据是主角，界面是舞台**——任何装饰性元素（渐变、玻璃拟态、大阴影、hover 上浮）一律不用；视觉层级只靠字重、字号、颜色深浅、留白四件套。
2. **色彩预算制**——一屏之内：中性灰阶承担 90% 面积；语义色（涨/跌/严重度/认知紫）只出现在传达信息的位置；brand 蓝只给可交互元素。**装饰性用色 = 0**。
3. **涨跌语义神圣不可侵犯**——`--color-up`/`--color-down` 只表达涨跌，绝不挪作"成功/失败"通用色；反之通用状态也不得用涨跌色（避免"红色=亏损"的误读焦虑）。
4. **数字优先的排版**——所有数据数字必须 `tabular-nums`（等宽对齐）；价格/百分比用 `--font-mono` 或 lining figures；大数字（KPI）可上 `--font-display` 衬线制造编辑感。
5. **动效只服务于状态变化**——价格跳动、连接状态切换、数据刷新可以有动效（≤300ms、`ease-out`）；页面装饰性动画为零；全部动效尊重 `prefers-reduced-motion`（PageShell 已示范）。
6. **每个状态都被设计**——加载（骨架）、空（引导性空态，不是一个灰图标）、错误（可重试）、部分失败（降级说明）、离线（WS 断线横幅）五态齐备才算完成一个视图。
7. **密度是专业工具的尊重**——默认紧凑（表格行高、卡片内距用 token 的紧凑档），不做消费级 App 的大留白；但层级间距必须守 8px 网格，密而不乱。
8. **暗色不是反色**——暗色模式独立设计 surface 层级（背景/卡片/悬浮三层）与降饱和语义色，不是亮色值取反。

---

## 3. P0 视觉地基（先做，其余全部依赖它）

### P0-1 token 收口：消灭第二种绿

2026-07-26 量化清点结果：旧 antd 色 **44 处 / 12 文件**；token 外硬编码 hex 共 **609 行**（features/views/components）；遗留别名变量使用方仅 tokens.css/global.css 两文件；`gradient-bg`/`glass-effect`/`shadow-hover`/`data-card`/`fade-in`/`slide-in` 六个工具类**零引用**。

- ✅ **已完成（2026-07-26，2026-07-29 复核）**：旧 antd 色 44 处全部替换为 token（含 `useDashboardWorkspace.js` 图表色对齐 brand-500 字面值）；遗留别名块删除——**顺带修复一个真实 bug：`--radius-sm: var(--radius-sm)` 等四条同名自引用按 CSS 规范构成变量环，曾使全站圆角 token 失效**；六个死工具类删除（前两者引用未定义的 `--gradient-primary`，本就渲染为透明）；`MarketTickerGrid` 三处装饰渐变改实色；DQ 工作台的遗留硬编码颜色、装饰渐变和 hover 位移同步收口，并把 14 张统计卡调整为桌面 7×2 平衡网格。
- **已归零（2026-07-30 第七批）**：生产 `src/**/*.vue|js` 已无本地 hex 或数值 `rgb/rgba`；颜色只由
  `tokens.css` 语义层提供，canvas 图表通过 `chartTheme.js` 读取计算值。`design-hygiene` 已从路由白名单
  升级为全生产源码扫描，后续新增任意本地色值会直接失败。

### P0-2 字体链修复

- ✅ **已完成（2026-07-26）**：`App.vue` 移除双重 reset、系统字体栈与硬编码 `#f0f2f5`，仅保留尺寸链路（html/body/#app 100%）+ token 背景；`global.css` 的 `var(--font-sans)` 自此真实生效。
- ✅ **已完成（2026-07-30）**：移除 `index.html` 的 Google Fonts 运行时请求；IBM Plex Sans Variable、
  IBM Plex Serif、IBM Plex Mono 与 JetBrains Mono 改由 Fontsource/OFL-1.1 包随 Vite 自托管，使用
  `font-display: swap`，中文仍按 token 声明回退到本机 PingFang/思源字体。

### P0-3 暗色模式（结构性工程，不是刷色值）

- **当前实现（2026-07-30，首批）**：已建立 `system/light/dark` 三态、localStorage 持久化、首屏同步脚本、
  Element Plus `html.dark` 对齐和 AppLayout 顶部切换器；语义 token 已有独立暗色 surface/文字/边框/状态色。
  Dashboard、全局实时横幅、数据管道与 DQ 主面板已通过真实浏览器亮暗截图复核，修复首轮暗色中的局部
  白底残留。13 个受保护工作台、登录/注册/404 公开入口和共享状态/时间控件均已完成，P0 工程实现收口。
- **浏览器 QA 修正**：无后端视觉检查暴露出 access token 续签在连续 502 下只做“同一时刻单飞”、没有
  失败冷却，多个页面轮询会持续触发 refresh。现增加 30 秒失败冷却，成功立即解除，401 清凭据语义不变；
  纯策略测试与请求层集成测试共同阻断回潮。
- **第二批迁移（2026-07-30，Market 路由）**：行情卡、汇总条、实时工具栏、多源对比和 K 线容器已全部
  改用暗色语义 surface/文字/边框；删去行情迷你图的渐变填充、扫光、辉光与伪脉冲，仅保留由真实
  open/high/low/last 生成的趋势线。Playwright 使用 mock 行情完成 10 项流程，并对暗色计算样式建立断言和截图。
- **第三批迁移（2026-07-30，Analysis 路由）**：数据管道、综合报告、情绪驱动、技术指标、多周期共振、
  风险决策、链上流向、模型后验和回测归因等叶子面板已收口到语义 token；移除 DQ 面积渐变、标题 emoji
  和布局内联样式。Playwright 使用 mock 数据校验三类嵌套 surface 并留存暗色截图。
- **第四批迁移（2026-07-30，Alerts/Copilot 路由）**：预警筛选、通知路由、详情简报、实时状态，以及
  Chat/Why/Evidence/动态视图完整子系统已合并到全局亮暗 surface；删除旧式玻璃拟态、独立暗色板、装饰渐变、
  辉光与 hover 位移。Playwright 同时验证预警面、独立智能研判工作台和统计条几何边界并留存暗色截图。
- **第五批迁移（2026-07-30，执行与策略工作台）**：Arbitrage、Strategies、Backtest、Paper Trading
  及共享回测历史/结果面板完成语义 token 收口；回测权益图改为活动主题取色并在切换时重算。同步修复策略
  开关失败时 Boolean 状态无法正确回滚、模拟盘活跃会话被后续表单编辑污染、回测历史行无法取消选择、
  延迟图表渲染定时器未清理四项逻辑问题；套利来源分解从无消费死状态变为可见的数据源健康标识。
  Playwright 以纯 mock 串行巡检四路由并验证暗色计算样式，不触发真实行情、撮合或回测任务。
- **第六批迁移（2026-07-30，治理工作台）**：Symbol Management、Storage Governance、Data Lineage
  完成语义 token 与活动图表主题收口，至此 13 个受保护工作台全部完成。工程审查同时修复管理 API
  `ApiResponse<T>` 未解包导致真实列表/概览长期读空、存储三接口任一失败拖垮整页、趋势未按时间排序、
  血缘视图越过 API 层直接请求、tooltip 未转义服务端文本、退化节点被重复计入风险汇总，以及空节点仍渲染
  空白 canvas 等问题。Playwright 以管理员 mock 会话巡检三路由和图布局切换，不执行同步或清理动作。
- **第七批迁移（2026-07-30，公开入口与全局归零）**：登录页删除自造暗色变量、扫光、辉光、装饰渐变
  和 hover 上浮，保留克制的专业终端信息结构并完全接入全局亮暗 token；注册、404、LinkHealthIndicator、
  TimeRangeSelector 同步收口。登录重定向限制为站内绝对路径，注册请求回归 `auth` API 边界，自定义时间区间
  从静默失败改为可见校验，嵌入表单的按钮显式使用 `type="button"`。Playwright 验证三公开入口暗色 surface、
  登录校验和无运行时错误；不调用真实认证服务。

- `tokens.css` 重构为语义两层：原始色阶（palette）不变，语义层（`--color-bg-page`/`--color-bg-card`/`--color-text-*`/`--color-border-*`）在 `:root` 与 `[data-theme="dark"]` 各给一套值。
- 暗色值独立设计：背景用 slate-900 系三层 surface（页 `#0b1220` 级 → 卡片 → 悬浮逐层提亮）；文字反转但**降一档对比**（纯白刺眼）；涨绿/跌红/严重度色做暗底降饱和微调；阴影改为边框+微光。
- 硬编码亮色清单逐一 token 化：滚动条、loading 遮罩、`.el-table` 表头底色、`.echarts-container` 白底。
- Element Plus 接 `html.dark` 官方暗色变量并与自有 token 对齐。
- 切换器放 AppLayout 头部（跟随系统 / 亮 / 暗三态，localStorage 持久化）；ECharts 主题联动（见 P0-4）。

### P0-4 ECharts 统一主题

- **当前实现（2026-07-30，首批）**：新增 `chartTheme.js` 从 CSS 语义 token 注册亮/暗两套主题；
  `vue-echarts` 通过全局响应式 `THEME_KEY` 自动重建实例，`useECharts` 也在主题变化时保留 option 并重建。
  Dashboard DQ 图表轴线已随主题切换；`ModelSignalDriftPanel` 两处直接实例也已改为活动主题初始化并在
  切换时重建，局部 tooltip/坐标轴色已删除、信号语义色改读 token。剩余工作是继续清除其他业务 option
  中覆盖主题的散装颜色。
- **Market K 线收口（2026-07-30）**：K 线、成交量、BUY/SELL 标记和支撑/压力线均从共享 token 读取
  canvas 实色，并在主题切换时重算；同时修复原实现把 ECharts `color/color0` 配成“上涨红、下跌绿”，
  与项目涨绿/跌红规则和成交量柱相反的可视化逻辑错误。单测同时校验蜡烛、成交量和叠加层语义。
- **Analysis 图表收口（2026-07-30）**：多币种走势删除局部色板，DQ 趋势删除局部折线色和面积渐变，
  统一交给共享主题；相关性热区和情绪环仅保留数值强度编码。浏览器 QA 同时修复空价格序列下 legend
  仍声明全部交易对、导致 ECharts 持续告警的逻辑错误。
- **Copilot 图表收口（2026-07-30）**：五类动态视图构造器改为显式接收活动主题色并随主题重算；EvidenceCard
  删除重复的 K 线/深度 option 实现，直接复用同一构造器。同步修复 Alerts `hasActiveFilters` 返回字符串、
  ECharts 涨跌语义分叉、统计条固定宽度总和超出页面导致文字重叠，以及 Element Plus `type="text"` 弃用。
- **回测图表收口（2026-07-30）**：权益曲线删除局部亮色 tooltip、阴影和渐变，颜色全部读取当前
  `resolvedTheme` 的 chart token；主题切换既重建实例也重算业务 option，避免暗色实例继续持有亮色 series。
- **Dashboard 最终收口（2026-07-30）**：价格曲线删除最后一处局部 brand 色和面积渐变，随活动主题重算
  series 色；至此生产 Vue/JS 图表与页面源码的本地颜色字面量归零。

- 新建 `src/assets/styles/chartTheme.js`：从 CSS token 读值生成亮/暗两套 `registerTheme`（轴线/分割线用 border token、文字用 text token、系列色 = 涨跌语义 + brand + cognition 的有序序列、tooltip 与卡片同底色同圆角）。
- 所有 `v-chart` 统一 `theme` 注入（可封一个 `useChart` composable 收口）；composable 内散装的 option 配色项删除，只留数据与布局。
- K 线图专项：涨跌蜡烛必须用 `--color-up`/`--color-down`；成交量柱同步；MA 线用低饱和辅助色不抢主线。

**P0 验收**：13 个受保护工作台 + 登录/注册/404 公开入口逐一完成亮/暗巡检，无第二种绿、无系统字体正文、
无白底残留；`design-hygiene` 测试上线（见 §8）并全绿。

**P0 完成状态（2026-07-30）**：工程实现、全量单测、ESLint、生产构建和分域 mock 浏览器验收已完成；
按本轮约束未启动真实行情、撮合、通知、存储清理或全栈运行。固定环境的全量亮/暗截图基线属于后续持续
视觉回归建设，不作为本轮大规模真实运行的替代品。

---

## 4. P1 版式与信息密度：专业终端的质感

### 完成状态（2026-07-30）

- 全局表格、描述列表、统计与分页启用 `tabular-nums`；右对齐数值列统一使用 `--font-mono`。数据型表格
  已去除斑马纹，策略/交易对等配置型表格保留标准密度，数据面与配置面的视觉职责不再混淆。
- 新增共享 `ProvenanceBadge`，以 OBSERVED 实心状态、DERIVED 品牌描边、SYNTHETIC 警示虚线表达证据
  来源；Copilot EvidenceCard 与预警详情复用同一组件，未知来源统一降级为 DERIVED，不再各自维护映射。
- `LoadErrorPlaceholder` 增加可操作空态契约；Market 和 Analysis 的核心空态提供明确恢复动作，避免只有灰色图标。
- 第二批为主要收益/价格/评分/计数列补齐显式右对齐，配合全局 mono 数值列规则；数据型表格去除斑马纹，
  策略、交易对等配置表继续保持标准密度。
- `ModelSignalDriftPanel` 删除一级卡内的两层 `el-card` 嵌套，改为无重复 header 的轻量二级 section；
  Model Outcome 的指标口径也接入同一 provenance 组件并移除标题 emoji。
- 其余独立空态已改为“为何为空 + 下一步是什么”的具体说明；有页面级刷新/筛选/运行控件的面板复用上游动作，
  核心全页空态直接提供按钮。P1 机器守卫验证数字规则、卡片层级和 provenance 复用契约，阶段完成。

- **数字排版全面落地**：`.tabular` 类（已存在，使用密度低）铺开到所有表格数值列、价格显示、KPI 数字；价格变动列右对齐；百分比统一两位小数+显式 `+/-` 号。
- **KPI/统计条重设计**：`DashboardOverviewStrip` 等统计位采用"大数字（衬线/等宽）+ 小标签（eyebrow 风格大写）+ 微趋势（迷你 sparkline 或箭头）"三段式，替代现在的普通文本堆叠。
- **表格密度分级**：数据密集表（告警列表、成交流水、DQ 事件）用紧凑行高 + 斑马纹关闭 + hover 高亮；配置类表（策略、交易对管理）保持标准密度。列宽策略：数值列定宽右对齐，文本列弹性。
- **卡片层级语言统一**：一级卡（页面主体）带 header 分隔线；二级卡（卡中卡）去 header 改用 eyebrow 小标题 + 无边框浅底；杜绝三层卡嵌套（发现即重构布局）。
- **严重度/来源色彩语言贯通**：告警严重度四色、provenance 三态（OBSERVED 实心 / DERIVED 描边 / SYNTHETIC 虚线+警示底）、认知紫（凡 AI 产出的内容统一紫系标识）——这三套语义色在所有工作台的呈现方式（tag 形态、图标、边框）完全一致，用户扫一眼就能分辨信息的性质与可信度。**这是本项目"证据可信"产品主张在视觉层的直接表达，优先级最高。**
- **空态升级**：`el-empty` 默认灰图标替换为引导性空态——一句话说明为什么空 + 一个动作按钮（如告警空态给"调整告警规则"入口，案例库空态说明"运行积累中，已收录 N 条"）。

---

## 5. P2 微交互与动效纪律

### 完成状态（2026-07-30）

- 行情卡价格变化从统一品牌蓝闪烁改为上涨绿/下跌红的 300ms 状态反馈，并在
  `prefers-reduced-motion` 下完全关闭；sparkline 的既有绘制动效继续遵守同一约束。
- `LinkHealthIndicator` 的 surface、边框和文字状态增加 token 化 150ms 过渡；WebSocket 断线时
  Market 数据面整体降饱和并降低不透明度，配合顶部轮询横幅形成一致的“数据可能陈旧”叙事。
- 新增共享 `AnimatedNumber`，仅用于 Dashboard 的价格、告警数、吞吐量、处理量和延迟等 KPI；首次渲染
  直接显示目标值，后续变化采用 250ms 缓出过渡，组件卸载会取消未完成帧。表格数值不接入该组件。
- WhyDrawer 使用共享 overlay 契约和 body Teleport；ChatPanel 已迁入独立工作台，不再继承 Drawer 动效或
  源页面高度。告警追因到完整对话改为显式路由转场。
- `LoadErrorPlaceholder` 新增 `rows/chart` 两种骨架语义，Dashboard 与 Analysis 的初始加载使用图表形骨架，
  减少通用文本条纹切换到数据图表时的版式跳变。
- 全局和组件级 `prefers-reduced-motion` 规则覆盖价格闪烁、实时状态点、数字变化及抽屉转场；设计守卫验证
  这些契约、断线数据面状态和图表骨架接入，P2 完成。

- **价格跳动**：涨跌闪烁（背景色 `--color-up-bg`/`--color-down-bg` 300ms 淡出）——高频行情工具"活着"的质感来源；用 CSS class 切换实现，避免 JS 动画开销；`realtimePrices` 已是 `shallowRef+Map`，配合得上高频更新。
- **数字滚动**：KPI 大数字变化用 count-up 过渡（250ms），表格内数字**不做**滚动（密集场景下是噪音）。
- **连接状态叙事**：`LinkHealthIndicator` 的 LIVE/OFFLINE 切换配 150ms 颜色过渡 + 断线时行情区域整体降饱和（`filter: saturate(.6)`）+ 顶部横幅——让"数据是旧的"从提示升级为体感。
- **路由与抽屉**：PageShell 入场淡入已有；WhyDrawer/详情抽屉统一 240ms `ease-out` 滑入；列表项展开用 height auto 过渡方案。
- **骨架屏一致化**：`LoadErrorPlaceholder` 的骨架行数按真实布局配置（图表位给图表形骨架），避免"骨架与实际内容形状不符"的跳变。
- 全部动效走 token（`--duration-*`/`--ease-*`），并全局尊重 `prefers-reduced-motion`。

---

## 6. P3 关键旅程动线（体验层，不只是好看）

### 完成状态（2026-07-30）

- 告警列表保留行内“智能追因”主操作；WhyDrawer 的证据卡支持点击与键盘直接下钻，父级将证据节点、告警和
  时间锚点路由到 Market，不再发送无人消费却提示成功的全局事件。
- WhyDrawer 新增“携带证据继续对话”，传递 alertId、Trace ID 和有序 evidence node IDs；完整 Chat 已从
  Alerts 第二层抽屉迁为 `/copilot` 一级智能研判工作台。Alerts 只拥有局部 Why 状态，Dashboard、Market、
  Analysis、Arbitrage、DQ 共用结构化上下文入口。相关 Chat KPI 不再把 alertId 固定记录为 null。
- Dashboard 主体明确重排为 SYSTEM HEALTH → MARKET INCIDENTS → WATCHLIST，先判断系统可信度，再处理市场
  事件，最后查看关注行情；预警与 K 线补齐可操作空态。
- 完成工作台五态巡检并建立 `docs/design/workbench-state-matrix.md`。Dashboard 区分部分源降级与全部源失败；
  Alerts、Strategies、Symbol Management、Arbitrage、DQ 主数据不再把请求错误伪装成空列表；Backtest 明示
  策略目录降级。全局离线责任继续由 AppLayout 统一承担。
- 阶段验收通过 76 个单测文件 / 360 项测试、ESLint、Prettier 和生产构建；12 项 Dashboard、Alerts/Copilot、
  执行及治理工作台 mock Playwright 用例通过。验收未启动 Java/Python 服务，也未访问真实交易所或通知通道。

- **告警 → Why → Chat 主动线**：已收口为“告警局部 Why → 携带稳定证据标识进入全局智能研判”。完整
  会话不再嵌入长预警页；业务启动提示使用一次性 launch store，URL 只保留 kind/symbol/alertId/时间锚点/
  evidence IDs。视口几何和 Why Teleport 已加入浏览器回归。
- **Chat 面板体验**：等待期的阶段提示已有轻量版；若 `roadmap.md` A6（SSE 流式）实施，在此阶段合并落地；消息内 view_spec 图表（`DynamicViewRenderer`）接入统一图表主题。
- **Dashboard 作为"指挥室"**：信息优先级重排——第一屏必须回答三个问题："系统健康吗（ReleaseGate/数据流）、市场有事吗（最新告警/异动）、我关注的怎么样（自选行情）"；当前的平铺卡片改为明确的视觉权重分层。
- **五态完备性巡检**：按 §2 第 6 条逐工作台补齐（重点：部分失败的降级说明——后端早已返回 partial failure 语义，前端要把"哪部分数据是旧的/缺的"说出来）。

---

## 7. P4 门面页定制（可选深化）

Element Plus 的组件气质上限决定了它到不了专业终端观感。**只对两个门面页**做超出组件库的定制（管理配置页保持 Element Plus，控制成本）：

- **Market 行情页**：自定义行情列表（替代 el-table）——密度、hover、涨跌闪烁完全可控；K 线区域全屏模式；周期切换用分段控件替代按钮组。
- **Dashboard**：自定义 KPI 组件与数据管道可视化（`DataPipelineBar` 升级为带流量动画的管道图，流量数字实时跳动）。
- 定制组件仍 100% 走 token，暗色自动适配。

---

## 8. 治理机制：让精致可持续（防回潮）

没有机器守卫，视觉纪律三个月内必然回潮。复用项目已验证的"卫生测试"模式：

- **`design-hygiene.test.js`**（加入 `frontend-build-hygiene` 家族）：
  1. 禁止 `tokens.css`/`chartTheme.js` 之外出现 hex 颜色字面量（含 rgba 数值形式；白名单机制给极少数例外）；
  2. 禁止旧 antd 色板五个值在任何文件出现；
  3. 禁止 `.vue` 模板内 `style="` 携带颜色/间距（布局性 width 等可白名单）;
  4. 禁止新增 `gradient`/`glass`/`translateY` hover 类装饰模式。

2026-07-30 已从 AppLayout、Dashboard、Market、Analysis、Alerts/Copilot、执行与治理工作台逐批扩大守卫；
第七批后已升级为全部生产 Vue/JavaScript 源码禁本地 hex/rgb，不再需要巨型白名单。装饰渐变与 hover 上浮
仍对关键 surface 清单逐批约束，行情、分析、Copilot、回测、存储与血缘 option 均验证活动主题取色；主题、
图表主题和自托管字体契约也由同一测试族保护。

- **后续：视觉回归**：Playwright 对 13 个受保护工作台及 3 个公开入口 × 亮/暗 × 桌面宽度建立截图基线
  （`toHaveScreenshot`），纳入本地质量门禁（CI 可选，避免环境字体差异误报——基线机器固定）。
- **后续：组件示例页**（轻量 storybook 替代）：一个 `/design` 内部路由陈列 token、五态、tag/严重度/provenance 语言——新组件先对照再开发。

---

## 9. 排期与验收

| 阶段 | 内容                                  | 当前状态 | 验收边界 |
| ---- | ------------------------------------- | -------- | -------- |
| P0   | token 收口 + 字体链 + 暗色 + 图表主题 | 已完成（离线） | mock 浏览器、单测、设计守卫和构建已覆盖；固定截图基线未建 |
| P1   | 版式密度 + 语义色贯通 + 空态          | 已完成（离线） | 真实数据密度仍需运行观察 |
| P2   | 微交互                                | 已完成（离线） | 真实高频数据性能仍需运行观察 |
| P3   | 关键旅程                              | 已完成（离线） | 告警→Why→Chat 已覆盖；回测→模拟盘连续旅程未覆盖 |
| P4   | 门面页定制                            | 可选、未启动 | 仅在有明确收益假设和投入意愿时启动 |

后续前端变更继续执行全量单测、ESLint、Prettier、build 与分层 E2E。可重建截图不得直接堆入 `docs/`；
只有确定了固定基线环境、更新策略和失败处理后，才提交 `toHaveScreenshot` 基线。

## 10. 不做清单

- i18n 国际化（无国际用户）
- 完整 WCAG 审计（保留 reduced-motion 与对比度底线，不做全面 a11y 工程）
- 移动端深度适配（保留现有 768px 断点级降级即可；行情工具主场景是桌面多屏）
- 主题市场/多主题（亮暗两套之外不扩展）
- 品牌重塑/Logo 设计（超出代码范畴）
