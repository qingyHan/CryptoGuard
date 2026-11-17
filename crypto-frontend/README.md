# CryptoGuard 前端

CryptoGuard 量化风控与智能研判终端的浏览器端。React 19 · TypeScript 7 · Vite 8 · TanStack Router / Query · Tailwind CSS 4。

动手前先读 `../docs/frontend-rebuild/`（目标、架构、选型、视觉语言、工程规范、交付计划）与 `../AGENTS.md`。

## 环境

- Node.js `^22.22.2 || ^24.15.0 || >=26.0.0`（`package.json` 的 `engines`，即 jsdom 30 的引擎要求；24.x 须 ≥ 24.15）；npm。
- 本地后端默认在 `http://127.0.0.1:18080`，开发服务器把 `/api` 与 `/ws` 代理过去；可用环境变量 `CG_API_TARGET` 覆盖。
- E2E 预览默认监听回环地址的 `4173`；若被系统保留或占用，可用 `CG_E2E_PORT` 显式指定 1–65535 的端口。预览服务与浏览器共读该配置，端口不可用时仍立即失败，不自动复用已有服务。Docker 视觉验收继续使用容器内端口。

```bash
npm ci
npm run dev          # http://localhost:5173
```

## 常用命令

| 命令                                  | 作用                                                                                                                                                |
| ------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------- |
| `npm run verify:full`                 | 合并前必须通过：`verify` + 端到端测试                                                                                                               |
| `npm run verify`                      | 静态门禁 + 单元测试（含覆盖率阈值）+ 契约对账 + 构建 + 路由树新鲜度 + 产物安全扫描 + 体积预算                                                       |
| `npm run verify:static`               | 类型检查、Oxlint（类型感知）、Prettier、模块边界、未使用代码与依赖、红线、配色审计、令牌校验、E2E 断言检查                                          |
| `npm run test:unit` / `test:coverage` | Vitest（`app` 项目用 jsdom，`scripts` 项目用 node）；未被 MSW 处理的请求会让测试失败                                                                |
| `npm run test:e2e`                    | Playwright：先构建再用 `vite preview` 运行；首次需 `npx playwright install chromium`，或设置 `PLAYWRIGHT_CHROMIUM_EXECUTABLE` 指向已安装的 Chromium |
| `npm run verify:contracts`            | 列出已声明的基线端点数（x/139）；未登记的新端点、重复声明、无法解析的声明都会失败。`:strict` 在仍有缺失时失败（全部基线端点迁移完成后启用）         |
| `npm run build`                       | 构建后把 manifest 移到 `build-report/`（不随站点发布），并为文本资源预压缩 `.gz`（Nginx `gzip_static` 直接下发）                                    |
| `npm run verify:perf`                 | 按 `perf-budgets.json` 检查用户实际下载的体积：预压缩 `.gz` 与字体文件                                                                              |
| `npm run check:palette`               | 审计 `design/palette.json`：文字/徽标/控件对比度，正常与三种色觉缺陷下的语义色区分度                                                                |
| `npm run contracts:extract-baseline`  | 从 Vue 基线提交重新生成 `contracts/baseline-endpoints.json`（机器生成，不手改）                                                                     |

## 目录

```
src/
  app/       启动、Provider、路由实例（route-tree.gen.ts 由 TanStack Router 插件生成，勿手改）
  routes/    文件路由：search 校验、守卫、预取、懒加载页面
  pages/     页面组合
  domains/   业务领域：api（端点、DTO 校验、映射）· model（纯函数规则）· realtime · ui
  shared/    设计系统、图表、基础库、样式令牌
scripts/     门禁与构建脚本（node 直接运行 TypeScript，只允许可擦除语法）
tests/       全部测试，与生产代码分开（src/ 与 scripts/ 不得引用）
  app/       Vitest（jsdom）：单元、组件与路由集成测试，目录镜像 src/
  scripts/   Vitest（node）：门禁脚本的测试，目录镜像 scripts/
  e2e/       Playwright 用例；test 一律从 tests/e2e/fixtures.ts 导入（其自动 fixture 守卫运行结果）
  support/   测试支撑（以 @test/ 引用）：Vitest 初始化、MSW、后端样本、真实路由渲染
contracts/   基线端点清单（由 Vue 基线 b45fea30 提取）与新增端点登记
design/      配色唯一来源 palette.json（tokens.css 必须与之一致）
```

模块边界由 `.dependency-cruiser.cjs` 强制；红线规则见 `scripts/checks/red-line-rules.ts`（逐行规则）与 `scripts/checks/ast-red-line-rules.ts`（基于 SWC 语法树与词法作用域：`el['innerHTML']`、`Reflect.set(…)`、`'webdriver' in navigator`、`globalThis.fetch`、同名参数遮蔽、`declare const`、全局对象别名都会命中；注释不算代码。承诺范围见 `docs/frontend-rebuild/05-工程规范.md` 开头）。测试改写运行结果由 `scripts/checks/test-tampering.ts` 静态检查，并由 `scripts/lib/result-guards.ts` 在运行时兜底（失败的用例不能再被标为通过；setup 之后改动断言 matcher 或相等性比较器的用例会失败）；注释只写代码的作用与理由，不写审查、批次、门禁或决策编号（`no-process-markers`）。代码里不能关闭检查：`eslint-/oxlint-disable`、`v8/istanbul ignore` 注释与子目录 lint 配置都被拒绝，Oxlint 以 `--disable-nested-config` 运行。

## 工具链说明

- **TypeScript 7** 尚无稳定的编程 API：dependency-cruiser 因此通过 `@swc/core` 解析源码（运行时会提示缺少兼容的 TypeScript 编译器，属预期）；类型感知 lint 由 Oxlint 自带的 tsgolint（基于 TS 7）完成。
- **React Compiler** 通过 `@rolldown/plugin-babel` + `reactCompilerPreset` 启用，组件中默认不手写 `useMemo` / `useCallback`。
- **Git 钩子**：`npm install` 时 `prepare` 脚本把 Husky 安装到仓库根目录，提交时对暂存文件运行 Oxlint 与 Prettier 检查。类型检查与其余门禁不在钩子里，靠提交前手动运行 `verify:full`。
- **跳过的测试**：`test:coverage`、`test:e2e`（门禁用的两条命令）运行后由 `scripts/checks/check-test-results.ts` 读取运行器写入 `test-reports/` 的 JSON 报告，有用例未运行或被声明为预期失败即失败。`test:unit` 只是开发时的快捷命令，不做这项检查；只跑部分测试请用 `npx vitest run <路径>` 或 `npx playwright test <参数>`（`npm run test:e2e -- <参数>` 的参数会落到最后一条命令上）。
- **重新生成路由树**：用 `npm run build`（或 `npm run dev`）；本项目没有安装 TanStack 的 CLI，不要用 `npx tsr`（npm 上同名的 `tsr` 是无关的包）。
- **提交前的顺序**：先 `git add` 暂存，再 `npm run verify:full`。`check:route-tree` 以 Git 中的版本为准比对构建时重新生成的路由树；在非 Git 检出或路由树尚未暂存时，它会直接失败而不是放行。
- **Windows**：`vite preview` 在 Windows 上默认只监听 `::1`，Playwright 配置已显式 `--host 127.0.0.1`；`prepare` 脚本用当前 Node 执行 Husky 的 `bin.js`，不依赖 `node_modules/.bin` 下的 shell 垫片。
