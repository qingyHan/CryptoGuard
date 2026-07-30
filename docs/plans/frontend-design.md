# CryptoGuard 前端优化规划：架构收尾 × 视觉精修

> 制定于 2026-07-26，基于源码级诊断（tokens.css / global.css / App.vue / PageShell / 各工作台组件抽样通读）。
> 目标一句话：**简约但不简单，精致但不绚丽**——高密度专业数据工具的克制美学，不是营销页的炫技。
> 执行时机：`roadmap.md` 第 3 步（运行验收清偿后、数据积累期并行）。

---

## 1. 现状诊断：两代设计并存

前端**不是没有设计**——它有一套相当认真的设计体系，问题是**迁移只做了一半**，新旧两代在代码里并存：

### 新一代（已建成，质量高）

| 资产 | 位置 | 内容 |
|---|---|---|
| 设计 token 体系 | `src/assets/styles/tokens.css` | 自称"单一可信源"：brand 蓝 50–900、slate 中性灰、**涨绿/跌红金融语义色**、告警四级严重度色、认知层专用紫、8px 间距网格、圆角/阴影/动效 token。头部写明纪律："所有页面组件 ONLY 引用本文件 token，不再写硬编码颜色" |
| 版式愿景 | `src/components/layout/PageShell.vue` | 明文设计原则："Bloomberg Terminal × Linear 编辑感"——IBM Plex Serif 衬线大标题、英文小型大写 eyebrow、标题禁 emoji、入场淡入且尊重 `prefers-reduced-motion` |
| Element Plus 覆盖层 | `global.css` 前半 | 有论证的覆盖："B 端工具应明确可点击"（按钮弃渐变用实色）、"克制阴影，无 hover translate（避免数据卡片晃动）"、紧凑表格+大写表头 |
| 状态系统 | `LoadErrorPlaceholder.vue` | 加载/错误/重试/骨架行数的统一封装，Dashboard 等页已接入 |
| 工程卫生 | `frontend-build-hygiene.test.js` | 全源码禁 `console.*`；ESLint 0 warning；Prettier |

### 旧一代（残留，是"不精致感"的直接来源）

| 残留 | 证据 | 问题 |
|---|---|---|
| **旧 antd 色板** | `DashboardPriceChartCard.vue` 的 live-indicator 用 `#52c41a`；`global.css` 的 `.el-tag--success` 用 `rgba(82,196,26,.1)` + 遗留变量 `--success-color` | 新 token 的涨绿是 emerald `#10b981`——**同屏两种绿**，这是训练有素的眼睛立刻能察觉的廉价感来源 |
| **字体链断裂** | `App.vue` 对 `html,body,#app` 设了 `-apple-system` 系统字体栈，而 `global.css` 给 `body` 设的是 `var(--font-sans)`（IBM Plex 意图） | `#app` 的声明特异性更近，**页面正文实际继承系统字体，token 字体只在显式设置处生效**——设计愿景被静默架空 |
| 双重 reset | `App.vue` 与 `global.css` 各有一套 `* { margin:0; padding:0 }` + `App.vue` 硬编码背景 `#f0f2f5`（token 外的第三种灰） | 谁赢取决于加载顺序，脆弱 |
| 自相矛盾的工具类 | `global.css` 尾部仍保留 `gradient-bg`、`glass-effect`、`shadow-hover`（hover 上浮） | 与同文件前半"弃渐变、无 hover translate"的原则直接冲突 |
| 内联样式散落 | 如 `DashboardPriceChartCard.vue` 的 `style="margin-right: 10px"` | 绕过间距 token |
| **无暗色模式** | 全部样式文件仅有亮色值；滚动条 `#f1f1f1/#c1c1c1`、loading 遮罩 `rgba(255,255,255,.95)` 均硬编码亮色 | 行情工具的重度场景是夜间——这是同类产品的及格线缺失 |
| 图表配色未系统化 | ECharts option 在各 composable 内组装，无 `registerTheme`/集中主题模块 | 图表是行情工具的脸面，散装配色让整体观感失控 |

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
- ⏳ 剩余：约 565 行非 antd 系硬编码 hex（多为 element 默认灰阶）逐步迁 token；内联 `style="..."` 间距迁 class。

### P0-2 字体链修复

- ✅ **已完成（2026-07-26）**：`App.vue` 移除双重 reset、系统字体栈与硬编码 `#f0f2f5`，仅保留尺寸链路（html/body/#app 100%）+ token 背景；`global.css` 的 `var(--font-sans)` 自此真实生效。
- 验证 IBM Plex 链路真实生效（正文 `--font-sans`、标题 `--font-display`、数字 `--font-mono`）；若 IBM Plex 依赖网络字体，需内置 woff2 子集并 `font-display: swap`，离线环境回退栈要在 token 里声明。

### P0-3 暗色模式（结构性工程，不是刷色值）

- `tokens.css` 重构为语义两层：原始色阶（palette）不变，语义层（`--color-bg-page`/`--color-bg-card`/`--color-text-*`/`--color-border-*`）在 `:root` 与 `[data-theme="dark"]` 各给一套值。
- 暗色值独立设计：背景用 slate-900 系三层 surface（页 `#0b1220` 级 → 卡片 → 悬浮逐层提亮）；文字反转但**降一档对比**（纯白刺眼）；涨绿/跌红/严重度色做暗底降饱和微调；阴影改为边框+微光。
- 硬编码亮色清单逐一 token 化：滚动条、loading 遮罩、`.el-table` 表头底色、`.echarts-container` 白底。
- Element Plus 接 `html.dark` 官方暗色变量并与自有 token 对齐。
- 切换器放 AppLayout 头部（跟随系统 / 亮 / 暗三态，localStorage 持久化）；ECharts 主题联动（见 P0-4）。

### P0-4 ECharts 统一主题

- 新建 `src/assets/styles/chartTheme.js`：从 CSS token 读值生成亮/暗两套 `registerTheme`（轴线/分割线用 border token、文字用 text token、系列色 = 涨跌语义 + brand + cognition 的有序序列、tooltip 与卡片同底色同圆角）。
- 所有 `v-chart` 统一 `theme` 注入（可封一个 `useChart` composable 收口）；composable 内散装的 option 配色项删除，只留数据与布局。
- K 线图专项：涨跌蜡烛必须用 `--color-up`/`--color-down`；成交量柱同步；MA 线用低饱和辅助色不抢主线。

**P0 验收**：全站视觉巡检（13 路由 × 亮/暗）无第二种绿、无系统字体正文、无白底残留；`design-hygiene` 测试上线（见 §8）并全绿。

---

## 4. P1 版式与信息密度：专业终端的质感

- **数字排版全面落地**：`.tabular` 类（已存在，使用密度低）铺开到所有表格数值列、价格显示、KPI 数字；价格变动列右对齐；百分比统一两位小数+显式 `+/-` 号。
- **KPI/统计条重设计**：`DashboardOverviewStrip` 等统计位采用"大数字（衬线/等宽）+ 小标签（eyebrow 风格大写）+ 微趋势（迷你 sparkline 或箭头）"三段式，替代现在的普通文本堆叠。
- **表格密度分级**：数据密集表（告警列表、成交流水、DQ 事件）用紧凑行高 + 斑马纹关闭 + hover 高亮；配置类表（策略、交易对管理）保持标准密度。列宽策略：数值列定宽右对齐，文本列弹性。
- **卡片层级语言统一**：一级卡（页面主体）带 header 分隔线；二级卡（卡中卡）去 header 改用 eyebrow 小标题 + 无边框浅底；杜绝三层卡嵌套（发现即重构布局）。
- **严重度/来源色彩语言贯通**：告警严重度四色、provenance 三态（OBSERVED 实心 / DERIVED 描边 / SYNTHETIC 虚线+警示底）、认知紫（凡 AI 产出的内容统一紫系标识）——这三套语义色在所有工作台的呈现方式（tag 形态、图标、边框）完全一致，用户扫一眼就能分辨信息的性质与可信度。**这是本项目"证据可信"产品主张在视觉层的直接表达，优先级最高。**
- **空态升级**：`el-empty` 默认灰图标替换为引导性空态——一句话说明为什么空 + 一个动作按钮（如告警空态给"调整告警规则"入口，案例库空态说明"运行积累中，已收录 N 条"）。

---

## 5. P2 微交互与动效纪律

- **价格跳动**：涨跌闪烁（背景色 `--color-up-bg`/`--color-down-bg` 300ms 淡出）——高频行情工具"活着"的质感来源；用 CSS class 切换实现，避免 JS 动画开销；`realtimePrices` 已是 `shallowRef+Map`，配合得上高频更新。
- **数字滚动**：KPI 大数字变化用 count-up 过渡（250ms），表格内数字**不做**滚动（密集场景下是噪音）。
- **连接状态叙事**：`LinkHealthIndicator` 的 LIVE/OFFLINE 切换配 150ms 颜色过渡 + 断线时行情区域整体降饱和（`filter: saturate(.6)`）+ 顶部横幅——让"数据是旧的"从提示升级为体感。
- **路由与抽屉**：PageShell 入场淡入已有；WhyDrawer/详情抽屉统一 240ms `ease-out` 滑入；列表项展开用 height auto 过渡方案。
- **骨架屏一致化**：`LoadErrorPlaceholder` 的骨架行数按真实布局配置（图表位给图表形骨架），避免"骨架与实际内容形状不符"的跳变。
- 全部动效走 token（`--duration-*`/`--ease-*`），并全局尊重 `prefers-reduced-motion`。

---

## 6. P3 关键旅程动线（体验层，不只是好看）

- **告警 → Why → Chat 主动线**：这是全系统最强能力的展示线，但 copilot 入口层级过深。优化：告警行内直接给"追因"按钮（现有"让Copilot解释"提升视觉权重）；WhyDrawer 内证据卡点击即可下钻；从 Why 到 Chat 的转场携带上下文（已有 alertId 传递，补视觉连续性——抽屉变侧栏而非关了重开）。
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
- **视觉回归**：Playwright 对 13 路由 × 亮/暗 × 桌面宽度截图基线（`toHaveScreenshot`），纳入本地质量门禁（CI 可选，避免环境字体差异误报——基线机器固定）。
- **组件示例页**（轻量 storybook 替代）：一个 `/design` 内部路由陈列 token、五态、tag/严重度/provenance 语言——新组件先对照再开发。

---

## 9. 排期与验收

| 阶段 | 内容 | 规模 | 验收 |
|---|---|---|---|
| P0 | token 收口 + 字体链 + 暗色 + 图表主题 | 1 周 | 13 路由亮暗巡检通过；design-hygiene 全绿；单测/构建/e2e 不回退 |
| P1 | 版式密度 + 语义色贯通 + 空态 | 1 周 | provenance/严重度呈现全站一致；数字列全部等宽对齐 |
| P2 | 微交互 | 2–3 天 | 价格闪烁/断线降饱和可演示；reduced-motion 下全部静止 |
| P3 | 关键旅程 | 3–5 天 | 告警→Why→Chat 三步转场连续；五态巡检清单打勾 |
| P4 | 门面页定制 | 按需 | 仅在 P0–P3 完成且仍有投入意愿时启动 |

每阶段完成即跑全量前端门禁（301 单测 + ESLint + build + e2e core），并截图存档到 `docs/design/`（前后对比，作为视觉变更的"RED/GREEN"证据，延续项目的证据文化）。

## 10. 不做清单

- i18n 国际化（无国际用户）
- 完整 WCAG 审计（保留 reduced-motion 与对比度底线，不做全面 a11y 工程）
- 移动端深度适配（保留现有 768px 断点级降级即可；行情工具主场景是桌面多屏）
- 主题市场/多主题（亮暗两套之外不扩展）
- 品牌重塑/Logo 设计（超出代码范畴）
