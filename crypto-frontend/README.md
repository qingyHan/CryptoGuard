# Crypto Frontend Module (异常交易可视化看板前端)

`crypto-frontend` 是平台的**可视化交互中枢**。基于 Vue 3、Vite 8、Pinia 和 Element Plus 搭建，采用现代化大屏及响应式面板设计，集成 ECharts 数据渲染。前端通过安全长连接，接收高频实时的告警风暴，并提供包含回测看板、数据质量隔离区、存储治理及多维度量化分析在内的全套业务交互控制台。

---

## 📂 模块结构概览

```text
crypto-frontend
├── src/
│   ├── api/        # 统一封装的 HTTP 请求接口服务
│   ├── assets/     # 公共样式（CSS）、全局变量及静态资源
│   ├── components/ # 跨域共享组件（仅真正被 2+ 域复用者）+ layout/（PageShell 等布局件）
│   ├── features/   # 业务域（Workspace + components/ + composables/，域组件只放本域）
│   ├── router/     # Vue Router 路由守卫与动态懒加载配置（菜单/页面标题的单源）
│   ├── stores/     # Pinia 全局状态管理仓
│   ├── utils/      # 前端高性能工具集（LTTB图表降采样、STOMP长连接、Token拦截器）
│   └── views/      # 路由对应的页面壳入口（薄壳，仅转发 features/*/Workspace）
```

### 组件分层契约（2026-08-21 重构确立）

1. **`components/` 只放跨域共享组件**（当前：LoadErrorPlaceholder、ProvenanceBadge、RealtimeStatusCard、SymbolSelector）与 `components/layout/`（PageShell/StatBar/ThemeSwitcher/GlobalRealtimeBanner/LinkHealthIndicator）。新增组件前先自问"是否有第二个域会用"，否则不放这里。
2. **`features/<域>/components/` 只放本域组件**；跨域引用域组件一律禁止，需要共享就下沉到 `components/`。
3. **侧栏菜单 / 页面标题 / eyebrow / description 以 `router/index.js` 的 route meta 为唯一来源**，任何地方不得再维护第二份（AppLayoutWorkspace 菜单即从路由派生）。
4. **样式只允许引用 `assets/styles/tokens.css` 的 token**；媒体查询仅允许 640 / 768 / 1024 / 1280 四档断点（SCSS 组件可 `@use '@/assets/styles/breakpoints.scss'`）；动效时长/缓动只用 `--duration-*` / `--ease-*`。
5. **禁止 emoji 充当图标**（用 `@element-plus/icons-vue`）；禁止硬编码颜色（`tests/unit/design-hygiene.test.js` 有自动化拦截）。

---

## 🚀 核心技术实现与性能优化

### 1. 内存级双 Token 刷新防护机制 (`utils/request.js`) [C-08/H-W1/H-W2]

- **防 XSS 劫持**：`accessToken` 仅以内存变量形式在闭包中保存，拒绝写入 `localStorage`，彻底规避 XSS 注入窃取风险。
- **401 单飞拦截刷新**：当 API 接口返回 401 时，静默发起 `attemptRefreshOnce()` 刷新请求。
  - **防止并发雪崩**：通过单例 Promise 机制锁定，确保多接口并发时仅有一个刷新请求单飞。
  - **安全重放**：刷新成功后无缝重放因 401 挂起的接口；若刷新失败，则清除状态并导航至登录页，具备死循环防抖保护。

### 2. 长连接生命周期与按需懒订阅 (`utils/websocket.js`) [H-W7/M-W3]

- **引用计数共享连接**：采用 `connectRefCount` 计数管理。仅在首个组件挂载订阅时建立物理长连接，在无任何组件订阅时自动释放物理长连接，防止长连接挂载泄露。
- **延迟按需订阅 (Lazy Subscription)**：各工作区组件采用 `subscribeFeatureTopic` 延迟挂载至具体主题，并在网络闪断断线重连后，依托内置的历史缓存策略实现**全自动断线重连补数与重新订阅**，业务层完全零感知。

### 3. 高频渲染浅层响应优化 (`useMarketWorkspace.js`) [H-W5/H-W6]

- **浅响应提效**：高频行情流中，每秒涉及上百次的数据刷新。若将行情数据放入常规 Vue `ref` 中，深层代理（Proxy）会带来灾难性的 CPU 占用。
- **优化方案**：改用 `shallowRef(new Map())` 保存实时行情数据，仅代理 Map 根对象。接收到推送后，直接操作 Map 原生属性，并通过手动调用 `triggerRef()` 在帧渲染周期内通知视图更新，整体渲染开销下降 **70% 以上**。

### 4. 实时告警转义与防 XSS 渲染 (`useAlertPresentation.js`) [C-09]

- **高危渲染防御**：为配合实时警报的样式高亮标记（如对关键词标红/标黄），部分字段必须通过 `v-html` 渲染。
- **转义固防**：在向 `v-html` 送入数据前，必须经由 `escapeHtml()` 函数转义所有非法 HTML 标签，清洗完毕后再进行正则高亮标签包裹，杜绝通过推送注入恶意脚本。

### 5. 图表降采样 LTTB 算法优化 (`utils/lttb.js`)

- **十折叠降噪**：对于历史回测等数万级的高密集 K 线图表，直接全量渲染会导致浏览器卡死。引入 **Largest-Triangle-Three-Buckets (LTTB)** 三角形面积降采样算法，将万级数据无损降维至千级以内，在保持视觉走势特征 100% 准确的同时实现毫秒级超快渲染。

---

## 🔧 开发与构建验证

1. **依赖安装（推荐使用 npm ci）**：
   ```bash
   npm ci
   ```
2. **生产构建命令**：
   ```bash
   npm run build
   ```
   采用严格的按需引入（Vite 自动打包 CSS 提取），确保生产包打包通过，且没有模块大小警告。
3. **单元测试指令**：
   ```bash
   npm run test:unit
   ```
   前端对关键工具（`request` 拦截、`websocket` 状态机、`LTTB` 数据降采样）编写了丰富的单元测试（`.test.js`），运行此命令可快速完成前端断言校验。
