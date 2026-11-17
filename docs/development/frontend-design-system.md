# CryptoGuard 前端设计系统（历史归档）

> **注意**：`crypto-frontend/` 已整体从 Vue 3 + Element Plus 重建为 React 19 + TypeScript 7（禁止保留 `el-*` 类名或兼容层）。当前现行前端视觉语言、令牌与工程规范一律以 [`docs/frontend-rebuild/04-视觉语言与设计系统.md`](../frontend-rebuild/04-视觉语言与设计系统.md) 与 [`docs/frontend-rebuild/05-工程规范.md`](../frontend-rebuild/05-工程规范.md) 为准。本文仅作历史检索保留。

> 状态：持续维护的设计约束；最近复核 2026-09-12。规范存在不等于全站已经验收。
> 适用范围：`crypto-frontend/src/`
> 视觉定位：克制的证据研究终端；升级依据与任务模板见 [前端专项研究](../plans/frontend-design.md)。

## 1. 设计目标

CryptoGuard 是实时市场监控与异常研判工具，不是营销展示站。界面需要优先保证：

1. 关键状态可在数秒内读懂，价格、质量、告警和链路健康有稳定层级。
2. 高密度但不拥挤，使用间距、字重、边框和表面层级分组，而不是堆叠强调色。
3. 亮暗主题语义一致，涨跌、严重度、认知层颜色不相互借用。
4. 桌面端适合长时间监控，移动端可以完成导航、查看与轻量处置。
5. 视觉反馈不伪造业务数据；动效只表达加载、状态变化和空间关系。

禁止使用渐变卡片、玻璃拟态大面、无意义悬浮、emoji 图标、硬编码颜色和装饰性随机数据。

## 2. 基础 token 契约

唯一可信源是 `src/assets/styles/tokens.css`。组件不得自行定义新的颜色、动效时长或缓动曲线。

### 2.1 表面与文字

| 用途 | token | 说明 |
| --------- | ------------------------ | ----------------------- |
| 页面底色 | `--surface-page` | 应用工作区背景 |
| 卡片 | `--surface-card` | 常规内容容器 |
| 悬浮/选中 | `--surface-hover` | 轻量状态反馈 |
| 弹层 | `--surface-elevated` | Dialog、Popover、Drawer |
| 凹陷区 | `--surface-sunken` | 表头、指标底衬 |
| 一级文字 | `--color-text-primary` | 标题与关键数据 |
| 二级文字 | `--color-text-secondary` | 正文与说明 |
| 三级文字 | `--color-text-tertiary` | 标签与弱提示 |

组件优先使用 `--surface-*` 语义别名；Element Plus 通过 `--el-*` 桥接到同一语义层。

### 2.2 数据颜色

- `--color-up` / `--color-down` 仅表示价格方向，当前沿用全球加密市场常见的涨绿跌红。
- `--color-severity-*` 仅表示告警严重度。
- `--color-cognition` 仅用于 Copilot、Why-Engine 和证据研判元素。
- 24H 高低价属于量级参考，必须保持中性，不能映射涨跌色。
- 颜色不能是唯一信息载体；涨跌同时显示符号，状态同时显示文字或图标。

### 2.3 字体与数字

- `--font-display`：仅用于少量关键总览数字；工作区 H1 使用 `--font-sans`，桌面 20px、移动端 18px。
- `--font-sans`：表单、导航、正文和操作控件。
- `--font-mono`：价格、数量、延迟、ID 与时间戳。
- 金融数字必须使用 `font-variant-numeric: tabular-nums`，保证列对齐和刷新稳定。

### 2.4 间距、栅格与断点

- 基础间距遵循 8px 网格，4px 只用于紧凑内部间隙。
- Element 栅格 gutter 允许 16px（卡片网格）或 24px（页面大区块）；当前实现统一为 16px。
- 响应式断点只允许 640 / 768 / 1024 / 1280 四档。
- 断点约束由 `tests/unit/design-hygiene.test.js` 自动验证，不能仅依赖代码审查。

### 2.5 动效

所有 timing 均来自 `--duration-*` 与 `--ease-*`：

| 场景 | token |
| ------------ | ------------------------------------- |
| hover/focus | `--duration-fast` / `--duration-base` |
| 页面入场 | `--duration-page` |
| 价格闪动 | `--duration-feedback` |
| 移动侧栏 | `--duration-drawer` |
| 骨架 shimmer | `--duration-shimmer` |
| 实时状态脉冲 | `--duration-pulse-*` |
| 旋转进度 | `--duration-spin` |
| 步骤时间线 | `--duration-stagger-*` |

`prefers-reduced-motion: reduce` 必须关闭非必要动画，并将剩余过渡压缩到 `--duration-reduced`。

## 3. 组件分层

```text
src/
├── components/ 跨两个及以上业务域的共享组件
│ ├── layout/ PageShell、StatBar、主题、全局状态与应用布局件
│ └── *.vue 纯共享能力，不包含领域 API
├── features/<domain>/
│ ├── <Domain>Workspace 页面编排与状态边界
│ ├── components/ 仅该领域使用的组件
│ └── composables/ 领域数据与交互逻辑
└── views/ 路由薄壳，不承载业务实现
```

当前根共享组件为 `LoadErrorPlaceholder`、`ProvenanceBadge`、`RealtimeStatusCard`、`SymbolSelector`；布局组件集中在 `components/layout/`。禁止跨领域直接导入另一个 `features/*/components`。

## 4. 页面与导航契约

- 业务工作区统一由 `PageShell` 提供紧凑 H1、说明和 actions；英文模块标识只在全局导航出现。
- 主滚动容器不叠加页面内边距；PageShell 顶部 16px、桌面水平 20px。标题说明与操作共用一行布局，窄屏允许自然换行，不截断操作。
- 血缘拓扑按端口方向连接；跨层边绕开中间节点。桑基图桌面按容器宽度布局，不按依赖层数强制拉宽；窄屏图表保留 720px 下限并在内部滚动，避免压成色块；等权链路只表示结构，不表示真实流量。
- 后台报价失败由页内状态反馈负责，不能每次轮询累加全局弹窗；手动失败仍提供反馈，恢复后清除状态，不更新旧数据时间。
- 侧栏标题、图标、角色可见性从 `router/index.js` 的 route meta 派生，不能再维护第二份菜单。
- 桌面侧栏支持 216px / 64px 展开收起，216px 可完整容纳品牌字标；移动端为 240px off-canvas，必须有遮罩关闭、路由后关闭和明确的展开状态。
- 顶部图标操作必须使用原生 `button` 或可访问的组件按钮，触控区域最小 44px。
- 应用提供“跳到主要内容”链接；主要内容容器可聚焦，键盘焦点使用统一 focus ring。

## 5. 加载、空、错误与降级

页面不得把失败展示为空数据：

- 加载：使用 `LoadErrorPlaceholder` 的 rows 或 chart 骨架。
- 空：说明为什么为空，并提供可恢复操作。
- 错误：保留错误状态和重试入口，使用 `role="alert"`。
- 部分数据源失败：保留健康数据，显示明确的降级说明。
- 实时链路断开：显示 polling/fallback，不得把轮询伪装成 LIVE。

## 6. 页面验收清单

每个页面合入前必须确认：

- 只引用设计 token，无局部颜色和 timing 字面量。
- PageShell 信息完整，主要操作位置稳定。
- 数字等宽；方向与严重度不只依赖颜色。
- 加载、空、错误、部分降级四种情况均可读。
- 所有操作可由键盘到达，focus 可见，图标按钮有可访问名称。
- 390px、768px、1440px 下无内容遮挡或横向溢出。
- 亮色与暗色主题的文字对比和图表颜色一致。
- reduced-motion 下无残留装饰动画。
- 单元测试、构建和相关 Playwright 场景通过。

## 7. 可访问性契约

无障碍完成度不能以 `aria-*` 的数量衡量，必须同时满足：

- 首选原生 `button`、`a`、表单控件和标题层级；不得给 Element Table 外壳伪造 `role="table"`。
- 图标按钮必须有 `aria-label`；`el-select`、`el-switch`、`el-progress`、`el-input-number` 必须有显式名称。该规则由 `tests/unit/design-hygiene.test.js` 静态约束。
- 键盘焦点必须可见。移动导航打开后焦点进入，关闭后回到触发按钮；模态 Drawer 打开时背景不可交互。
- 加载使用 `role="status"`，错误使用 `role="alert"`；颜色状态必须同时有文字、符号或图标。
- 所有业务工作区和公共入口都运行 Axe 浏览器审计，不允许为通过测试而禁用规则。
- WCAG 自动审计不替代 NVDA/VoiceOver 人工读屏；人工结果属于发布验收记录。

## 8. 视觉回归契约

- Chromium 基线覆盖业务工作区、Login、Register、404 及 Copilot/Why Drawer 关键状态；文件清单以 `tests/e2e/*-snapshots` 为准，不手工维护第二份数量统计。
- 截图固定动画、过渡和 caret，仅遮罩真实动态时钟；不得遮罩业务内容或错误区域。
- 最大差异比例为 1.5%。更新基线前必须确认差异源自预期设计修改，不能用放大阈值处理抖动。
- `pathTemplate` 不包含平台后缀，使同一 Chromium 基线可在 Windows 与 macOS 复用。
- Windows 默认单 worker，Mac/Linux 保留默认并发；`PLAYWRIGHT_WORKERS` 可显式覆盖。

## 9. 当前实现边界

当前已有统一 token、亮暗主题、页面壳、图表主题和自动化回归，值得复用；
不能据此宣称设计系统覆盖了全部真实数据状态。2026-09-12 研究确认未知值、模型证据协议、
错误反馈和短屏内容层级仍有缺口，定位与退出条件统一在前端专项研究中维护。

1. 只在出现独立数据生命周期、复用消费者或可单独测试的领域边界时拆分组件，禁止按行数机械切割。
2. 无障碍验收依据是语义、键盘、对比度和读屏效果，不是 `aria-*` 数量；当前测试结果只在实施台账记录。
3. Vite 本地演示必须明确标识并与真实认证隔离；生产构建不得包含可用的认证绕过路径。
4. 新增状态/布局先验证正常与失败分支，再更新截图，不能靠隐藏错误内容改善截图。

真实后端长数据、目标低配设备性能、VoiceOver/NVDA 仍需实测。固定数据集、本地 Docker、
浏览器和本机读屏可以在开发阶段验证，无须等待生产部署；未执行的检查必须保持待验证。
