# CryptoGuard 前端设计系统

> 状态：v1.3 已实施 · 2026-08-21
> 适用范围：`crypto-frontend/src/`
> 视觉定位：Bloomberg Terminal 的信息密度，结合 Linear 式编辑克制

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

| 用途      | token                    | 说明                    |
| --------- | ------------------------ | ----------------------- |
| 页面底色  | `--surface-page`         | 应用工作区背景          |
| 卡片      | `--surface-card`         | 常规内容容器            |
| 悬浮/选中 | `--surface-hover`        | 轻量状态反馈            |
| 弹层      | `--surface-elevated`     | Dialog、Popover、Drawer |
| 凹陷区    | `--surface-sunken`       | 表头、指标底衬          |
| 一级文字  | `--color-text-primary`   | 标题与关键数据          |
| 二级文字  | `--color-text-secondary` | 正文与说明              |
| 三级文字  | `--color-text-tertiary`  | 标签与弱提示            |

组件优先使用 `--surface-*` 语义别名；Element Plus 通过 `--el-*` 桥接到同一语义层。

### 2.2 数据颜色

- `--color-up` / `--color-down` 仅表示价格方向，当前沿用全球加密市场常见的涨绿跌红。
- `--color-severity-*` 仅表示告警严重度。
- `--color-cognition` 仅用于 Copilot、Why-Engine 和证据研判元素。
- 24H 高低价属于量级参考，必须保持中性，不能映射涨跌色。
- 颜色不能是唯一信息载体；涨跌同时显示符号，状态同时显示文字或图标。

### 2.3 字体与数字

- `--font-display`：PageShell 标题、关键总览数字，建立编辑层级。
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

| 场景         | token                                 |
| ------------ | ------------------------------------- |
| hover/focus  | `--duration-fast` / `--duration-base` |
| 页面入场     | `--duration-page`                     |
| 价格闪动     | `--duration-feedback`                 |
| 移动侧栏     | `--duration-drawer`                   |
| 骨架 shimmer | `--duration-shimmer`                  |
| 实时状态脉冲 | `--duration-pulse-*`                  |
| 旋转进度     | `--duration-spin`                     |
| 步骤时间线   | `--duration-stagger-*`                |

`prefers-reduced-motion: reduce` 必须关闭非必要动画，并将剩余过渡压缩到 `--duration-reduced`。

## 3. 组件分层

```text
src/
├── components/             跨两个及以上业务域的共享组件
│   ├── layout/             PageShell、StatBar、主题、全局状态与应用布局件
│   └── *.vue               纯共享能力，不包含领域 API
├── features/<domain>/
│   ├── <Domain>Workspace   页面编排与状态边界
│   ├── components/         仅该领域使用的组件
│   └── composables/        领域数据与交互逻辑
└── views/                  路由薄壳，不承载业务实现
```

当前根共享组件为 `LoadErrorPlaceholder`、`ProvenanceBadge`、`RealtimeStatusCard`、`SymbolSelector`；布局组件集中在 `components/layout/`。禁止跨领域直接导入另一个 `features/*/components`。

## 4. 页面与导航契约

- 13 个业务工作区统一由 `PageShell` 提供 eyebrow、H1、说明和 actions。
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

- 当前维护 19 张 Chromium 基线，覆盖 13 个业务工作区、Login、Register、404 及 Copilot/Why Drawer 关键状态。
- 截图固定动画、过渡和 caret，仅遮罩真实动态时钟；不得遮罩业务内容或错误区域。
- 最大差异比例为 1.5%。更新基线前必须确认差异源自预期设计修改，不能用放大阈值处理抖动。
- `pathTemplate` 不包含平台后缀，使同一 Chromium 基线可在 Windows 与 macOS 复用。
- Windows 默认单 worker，Mac/Linux 保留默认并发；`PLAYWRIGHT_WORKERS` 可显式覆盖。

## 9. 当前实现边界

截至 2026-08-21，设计系统代码内目标已经完成：

1. 组件和 Element Plus 覆盖中的 `!important` 为 0；仅全局 reduced-motion 强制降级保留 4 个必要声明。
2. 大型编排器已按真实所有权抽出反馈 KPI、K 线 option 和相邻样式。剩余文件仅在出现独立数据生命周期、复用消费者或可单独测试的领域边界时继续拆分，禁止按行数机械切割。
3. 99 个 Vue 文件当前有 123 处 `aria-*`，但验收依据是语义、键盘、对比度和 Axe 结果，而不是该数字。
4. 当前基线为 83 个 Vitest 文件/417 条测试、46 条 Playwright 测试和 19 张视觉快照。
5. Vite 开发环境的本地演示入口必须带有明确标识并与真实认证隔离；生产构建不得包含可用的认证绕过路径。

真实后端长数据、目标低配设备性能、macOS VoiceOver 与 Windows NVDA 仍需在发布环境人工验证；它们是外部验收边界，不应被描述为已由离线前端环境完成。
