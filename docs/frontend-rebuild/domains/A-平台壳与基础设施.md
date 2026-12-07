# 范围 A：平台壳与基础设施 —— 业务契约清单

> 出处路径均相对 `crypto-frontend/src`（测试与 e2e 以 `tests/...` 标注，后端以 `crypto-api-service/...` 标注）。
> 本范围按“子域”组织：A1 认证会话、A2 应用外壳、A3 实时与全局状态、A4 设置。每个子域沿用模板 9 节结构。

## A1 认证会话（/login → Login；/register → Register；路由守卫覆盖 `/` Layout 全部子路由；`/:pathMatch(.*)*` → NotFound）

### 1. 定位
为所有工作台提供身份建立、令牌续签、角色级 UX 守卫与跨标签会话隔离。`/login`、`/register`、NotFound 为 `meta.public`（router/index.js:30-40,222-227）；其余 Layout 子路由均需会话，`symbol-management` 需 `ROLE_ADMIN`，`storage-governance` 需 `ROLE_ADMIN|ROLE_OPS`（router/index.js:192,205）。前端角色判断仅为 UX gating，真实权限以后端每次接口校验为准（router/index.js:262-263；后端 SecurityConfig.java:84-101）。

### 2. 数据来源
| 调用 | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `login` | POST `/api/auth/login` | body `{username,password}`；**不带** Authorization（utils/request.js:37-43） | 登录表单提交（views/Login.vue:239） | 无 | `data.accessToken`（必须非空字符串，contracts/auth.js:44-50）、`data.user`（整对象写入 localStorage `user_profile`，api/auth.js:171-172）。后端另返回 `tokenType`、`expiresIn`（前端未使用），`refreshToken` 被 `@JsonIgnore`，只以 Cookie 下发（后端 dto/auth/AuthTokenResponse.java） |
| `registerAccount` | POST `/api/auth/register` | `{username,password,email,displayName}`，`displayName` 固定传 `username`（views/Register.vue:135-140） | 注册提交 | 无 | 仅校验 `userId` 为有限数、`username` 为字符串（contracts/auth.js:55-64）；结果不用于自动登录 |
| `fetchMe` | GET `/api/auth/me` | — | 冷启动预热（router/index.js:10-26）；外壳挂载 `loadCurrentUser`（features/layout/AppLayoutWorkspace.vue:594） | 无轮询 | `userId`、`username`、`displayName`、`roles`；`userId` 真值才写回 `user_profile`（api/auth.js:206-208）。后端 `AuthUserProfile` 还含 `tenantId`、`email`（会一并落入 localStorage） |
| `refreshToken` | POST `/api/auth/refresh` | 无 body；依赖 HttpOnly Cookie；固定 `errorFeedback:'inline'`（utils/request.js:69） | ①守卫发现内存无 token（router/index.js:250-257 → `ensureAccessToken`）②任何请求 401（utils/request.js:131-153） | 单飞 + 失败冷却 30s（见规则） | `data.accessToken`、`data.user`（`user` 缺失时会**删除**本地 profile，api/auth.js:257） |
| `logout` | POST `/api/auth/logout` | 无 body；带 Bearer 与 Cookie | 外壳账户菜单确认退出（AppLayoutWorkspace.vue:550-568） | 无 | 不读响应；`finally` 中清理（api/auth.js:226-238） |

后端真实行为（已核对）：
- Refresh Cookie：名 `crypto_refresh_token`（可配），`HttpOnly`、`SameSite=Lax`、`Path=/api/auth`、`Max-Age=refresh TTL`，`Secure` 由 `crypto.auth.refresh-cookie-secure` 控制，prod 为 true（后端 AuthController.java:35-47,103-115；application-prod.yml:49）。登出写 `Max-Age=0` 清除（AuthController.java:117-126）。**Cookie Path 固定 `/api/auth`**，因此前端 `baseURL` 必须保持 `/api` 同源前缀（utils/request.js:6），否则浏览器不会回送 Cookie——待确认部署是否存在跨域 `VITE_API_BASE_URL`。
- Refresh 也接受 body 中的 `refreshToken`，但前端从不发送（AuthController.java:67-69）；Cookie 缺失返回 400 `refreshToken is required`（AuthController.java:70-72）。
- Refresh 令牌**一次性轮换**：原子 `revoked=0→1`，并发第二个请求得到 401 "already rotated"（后端 AuthService.java:208-220）。
- TTL：access 默认 24h（`JWT_EXPIRATION` 86400000ms），refresh 默认 7 天（application.yml:184-185）。前端不使用 `expiresIn`，没有主动续签，只在 401 时续签。
- `/api/auth/login|register|refresh|logout` 与 `/ws/**` 为 permitAll（SecurityConfig.java:52-64）；`/api/auth/me` 需认证（:100）。认证失败统一 HTTP 401 + `{code:401,message:"认证失败，请重新登录"}`（GlobalExceptionHandler.java:129-135；EntryPoint 返回 `{"code":401,"message":"Unauthorized"}`，SecurityConfig.java:122-129）；权限不足 HTTP 403 `{code:403}`。
- JwtAuthenticationFilter 每次请求按 DB 重新加载用户状态与角色（status≠1 视为未认证），角色缺 `ROLE_` 前缀时补齐，用户无角色时默认 `ROLE_USER`（JwtAuthenticationFilter.java:206-233）；token 必须是 `access` 类型且 jti 未吊销（:210-215）。
- 登出吊销 refresh（DB+JWT 黑名单）以及当前 access jti（AuthService.java:255-267）。
- 注册：用户名重复抛 `IllegalArgumentException` → HTTP 400 + 原文消息；Bean Validation 失败 → HTTP 400 "field: msg; ..."（GlobalExceptionHandler.java:36-44,160-165）；`email` 后端为可选（RegisterRequest `@Email` 无 `@NotBlank`），前端为必填。

实时：无。

### 3. 业务规则与派生逻辑
**令牌存储**
1. Access token 只存模块内存变量 `accessTokenInMemory`（utils/request.js:8,178-185）；刷新页面即丢失，靠 Cookie 静默续签恢复。`getRefreshToken()` 恒返回 `null`（:14），`setAuthTokens` 的第二参数仅为兼容保留（:183-184）。
2. `clearAuthTokens` 清内存 token、重置续签冷却，并清理遗留明文键 `refresh_token`/`access_token`/`token`（utils/request.js:187-198）。
3. 用户资料（非敏感）持久化在 localStorage `user_profile`（api/auth.js:4,101-117），是角色守卫与菜单过滤的唯一本地来源；解析失败返回 `null`。

**请求拦截**
4. 所有请求 `withCredentials: true`、超时 30s（utils/request.js:23-30）。除 `/auth/login`、`/auth/register` 外，有 token 即附 `Authorization: Bearer`（:37-43）；每个 config 记下派发时 token（`dispatchedTokens` WeakMap，:36）。
5. 响应信封：`code` 存在且 ≠200 时——204（空态）、401、403 原样 resolve 交给业务层（:52-56,85-89）；其他业务码 reject 为 `Error(message)` 并附 `status=code`，非 inline 时 toast "业务请求失败"/message（:90-95）。**注意：业务码 401/403 是 resolve 而非 reject**，调用方必须自行判断 `code`。
6. 错误反馈所有权：`errorFeedback: 'inline'` 时一律不弹 toast（业务码、HTTP 错误、429），但仍 reject（:90,119,165；request-config.d.ts:5-6）。
7. 429：非 inline 且距上次 >10s 才弹 warning "请求频率过高，部分数据暂缓加载"（5s，grouping），inline 请求不消耗该节流窗口（:117-128）。
8. 主动取消（`ERR_CANCELED`）不弹错（:155-158）；其他 HTTP 失败 toast `请求失败(${status||'ERR'}): ${message}`（:167-172）。

**401 单飞续签与退避**
9. 旧会话隔离：401 响应若其派发时 token ≠ 当前内存 token，直接 reject，不续签、不清除新会话、不重放（utils/request.js:107-115）。
10. 每个请求最多因 401 重试一次（`__retried401`，:131-132）。`/auth/refresh`、`/auth/login` 自身 401 → 清 token 并 reject（:134-138）。
11. 单飞：并发 401 共享同一个 `refreshInFlight` Promise（:59-80）。成功后用最新 token 重发原请求（保留原 `errorFeedback`，:146-152）；失败时仅当 token 在等待期间未变才清除（:139-145）。
12. 退避 `createRefreshBackoff`：失败后 30s 内 `canAttempt()` 为 false（直接视为续签失败，不发请求）；成功、`setAuthTokens(非空)`、`clearAuthTokens` 都会立即解除冷却；`cooldownMs` 下限 1s（utils/refreshBackoff.js:1-27；utils/request.js:61,65,70,73,181,189）。
13. 二次 401 静默 reject，由路由守卫/页面决定跳转（:160-163）。**请求层本身不做跳转登录**。

**会话代次（防止迟到响应复活旧身份）**
14. `sessionRevision()` = JSON(`[本页 sessionGeneration, localStorage.crypto_guard_session_change, user_profile.userId]`)（api/auth.js:9-14）。`login`/`fetchMe`/`refreshToken` 在发请求前取快照，响应后 `assertCurrentSession` 不一致即抛 "认证会话已变更，请重试"，不写 token/profile（:16-18,158-166,198-204,246-253）。
15. `login`、`logout` 先自增 `sessionGeneration`（:157,216）；`logout` 只在代次未变时才清理（:232-237），因此"迟到的登出不清除更新的登录"。
16. 广播：显式 `login`（含同一用户再次登录）、演示会话创建、`logout` 写入随机 UUID 到 `crypto_guard_session_change`（:29-31,173,131,222,235）；**token 续签不广播**（避免标签页互踢）。值不含任何令牌（api/auth.test.js:263-279）。

**跨标签观察 `observeBrowserSession(onInvalidated)`**（api/auth.js:45-93；main.js:66-70）
17. 监听 `storage`：仅 localStorage 区域；key 为 `crypto_guard_session_change`、`null`（clear）或 `user_profile` 的 `userId` 变化（含变为 null/非法 JSON）才失效；同一用户的 displayName 更新、主题键、sessionStorage 事件均忽略（:58-65）。
18. 监听自定义事件 `crypto-guard-signed-out`（本标签登出时派发，:223,236）→ 原因 `signed-out`。
19. 冻结/恢复：`pagehide` 或 `visibilitychange=hidden` 记录修订快照；`pageshow`/可见时比对，变化即失效（:67-80），覆盖 BFCache 与冻结页丢失 storage 事件的情况。
20. 失效只执行一次：自增代次、清内存 token，回调；**不删除新账号资料与草稿、不调服务端登出**（:42,50-56）。
21. 回调动作（main.js:66-70）：`app.unmount()` 先停止流/订阅、清空私有视图，再 `window.location.replace('/login?reason=<session-changed|signed-out>')` 整页导航以销毁 Pinia 与模块级状态。

**开发演示会话**（仅 `import.meta.env.DEV`）
22. `startDevelopmentDemoSession`：生产构建抛错（api/auth.js:123-126）；设置固定 token `development-demo-access-token`、profile `{userId:-1, username:'local-demo', displayName:'本地演示', roles:[ROLE_ADMIN, ROLE_OPS]}`、localStorage `crypto_guard_development_demo_session='active'`，并广播（:19-26,127-137）。
23. `restoreDevelopmentDemoSession`：守卫每次导航先调用，有标记即恢复内存 token、缺 profile 时补写（:143-150；router/index.js:238-240）；**例外**：目标为 `/login?reason=session-changed` 时不恢复，避免跨标签变更后被演示会话自动顶替（router/index.js:236-240）。
24. 演示登出完全本地：不调后端，清标记/token/profile、广播并派发 signed-out（api/auth.js:218-225）。真实登录成功会清除演示标记（:170）。

**路由守卫 `authenticationGuard`**（router/index.js:235-271）
25. 顺序：恢复演示 → public 路由（`/login` 且已有 token → `/dashboard`；否则放行）→ 无 token 先 `ensureAccessToken()`（单飞续签）→ 失败跳 `/login?redirect=<to.fullPath>` → 冷启动 profile 预热 → 角色检查不通过跳 `/dashboard`。
26. `/login` 只在**内存已有 token** 时跳走，不会为 `/login` 发起续签（router/index.test.js:105-127），因此 Cookie 失效时不会在 login↔dashboard 间弹跳。
27. 冷启动预热 `warmProfileIfNeeded`：模块级一次性标志；已有缓存 profile 直接标记完成；无 token 不标记（下次再试）；`fetchMe` 失败也标记完成（router/index.js:9-26）。
28. 角色归一 `canAccessRouteMeta`：无 `meta.roles` 即放行；双方 trim+大写并补 `ROLE_` 前缀，任一命中即通过（router/routeAccess.js:1-16）。

**redirect 白名单**
29. 登录/演示成功后 `router.replace(resolveRedirect(route.query.redirect))`：仅接受以 `/` 开头且不以 `//` 开头的字符串，否则 `/dashboard`（views/Login.vue:226-229,246,262）。

**登录/注册表单**
30. 登录：字段失焦校验、输入即清错；空白视为空，错误文案 "身份凭证不能为空"/"安全访问密码不能为空"；提交中禁用；DEV 预填用户名 `admin`（views/Login.vue:190-224）。成功 toast "认证成功，欢迎回来"；无 token 时 toast `authData.message || '认证失败：后端未返回令牌'`；异常 toast `登录失败: ${response.data.message || error.message || '网络连接异常'}`（:239-250）。组件卸载后所有迟到结果被忽略（`disposed`，:182-185,232-252）。
31. 注册规则：用户名必填 3-20；邮箱必填且格式合法（blur+change）；密码必填 5-20；确认密码必须一致（views/Register.vue:100-124，与后端 RegisterRequest 一致，除 email 必填）。成功 `ElNotification` "账户创建成功 / 恭喜！您的账号 X 已就绪" 并 `push('/login')`（不自动登录）；失败 toast `注册失败: ${response.data.message || '注册请求遭遇阻断'}`（:143-156）。异步校验期间二次点击或卸载不重复提交（:126-133）。

**全局错误兜底**（main.js:44-59）：Vue errorHandler、`window.error`、`unhandledrejection` 统一进入 `reportFrontendError`（见 A3）。

### 4. 界面清单
- **登录页**（views/Login.vue:1-170）：左侧产品叙事面板（品牌、标语"为加密市场异常架设实时哨兵"、装饰性信号图、能力清单 4 条、页脚"安全通道 / 年份"）——纯展示；右侧访问卡：标题"登录"；副标题在 `?reason=session-changed` 时变为 `role=status` 提示"其他标签页的登录状态已变更，本页已清空旧会话。请重新登录。"（:75-78）。**`reason=signed-out` 没有专门文案**。表单：用户名（`autocomplete=username`）、密码（显示/隐藏切换按钮带 aria-label）、提交按钮（加载态"认证中…"）。DEV 下显示"进入本地演示"入口（"无需后端，仅用于查看界面与降级状态"）。底部"创建新账户"链接。响应式断点 1024/640，尊重 reduced-motion（Login.vue:733-759）。
- **注册页**（views/Register.vue:1-76）：卡片含 用户名/邮箱/密码/确认密码 + "立即注册" + "返回登录"。
- **404 页**（views/NotFound.vue）："404 / 页面不存在 / 您访问的页面可能已被移除或地址有误" + "返回首页"（replace `/dashboard`）。注意 NotFound 是 public，不经过会话校验。
- 弹窗：无（登出确认属 A2）。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 登录按钮 spinner + 禁用；注册按钮 loading |
| 空 | 不适用 |
| 错误 | 登录/注册 toast（见规则 30/31）；**非 401 的登录错误与所有注册 HTTP 错误会被拦截器先弹一次 `请求失败(...)`，页面再弹一次**（缺陷） |
| 权限不足 | 角色不符静默跳 `/dashboard`，无提示（router/index.js:266-268） |
| 会话失效 | 续签失败跳 `/login?redirect=`；跨标签变化整页跳 `/login?reason=` |
| 后端不可达 | 冷启动续签失败 → 30s 冷却内的再次导航不发请求直接跳登录 |
| 实时断开/部分失败 | 不适用 |

### 6. 交互与跨页联动
- URL：`/login?redirect=<fullPath>`（守卫写入，登录读取并白名单校验）；`/login?reason=session-changed|signed-out`（main.js 写入）。
- localStorage 键：`user_profile`、`crypto_guard_session_change`、`crypto_guard_development_demo_session`（DEV）；遗留清理 `refresh_token`/`access_token`/`token`。草稿类键（如 `copilot:chat:draft:user:<id>`）在跨标签失效时**必须保留**（api/auth.test.js:199-211）。
- 自定义 window 事件：`crypto-guard-signed-out`。
- 登录 → 默认 `/dashboard`；注册 → `/login`。

### 7. 测试揭示的必须行为
- **A-S7-01** 登出后迟到的 `refreshToken` 响应必须 reject 且不写 token（api/auth.test.js:31-58）。 有意变更 → 09 M69：会话已变时，迟到的续签被中止并丢弃，以「没有令牌」结束（`refreshOnce()` 为 false）而不抛错，不写入令牌。
- **A-S7-02** 登出后迟到的 `fetchMe` 响应必须 reject 且不写 profile（同上）。 有意变更 → 09 M69：用户资料不写浏览器存储，只在本页的查询缓存；会话在本页结束即整页跳转到登录页，迟到的资料随页面一起丢弃。
- **A-S7-03** 迟到的 logout 不得清除更新的登录（api/auth.test.js:60-79）。
- **A-S7-04** 外部登录先于 storage 事件时，迟到的 logout 同样不得清除更新的登录（api/auth.test.js:334-349）。 有意变更 → 09 M69：跨标签以 BroadcastChannel 通知登录与退出，不读 storage 事件；登录与退出都在跨标签的 Web Lock（`cg-session-refresh`）内执行，一个标签的退出进行中时，另一个标签的登录要等它结束。
- **A-S7-05** 契约边界：空 `accessToken`、缺 `userId` 的 profile 必须抛"认证响应格式无效"/"用户信息响应格式无效"（api/auth.test.js:87-94）。
- **A-S7-06** 演示会话创建/恢复不调用后端；演示登出本地完成并清标记（api/auth.test.js:119-147）。 有意变更 → 09 M29：不实现演示会话；登录页不提供演示入口，没有后端会话就只能登录。
- **A-S7-07** 冻结恢复（pagehide→pageshow）时若会话键或 userId 已变，必须失效且只失效一次；未变不失效；dispose 后不再响应（api/auth.test.js:163-191）。 有意变更 → 09 M33：页面恢复（往返缓存的 `pageshow`、`resume`、变为可见）时只比对 localStorage 中不透明的登录/退出标记（不含用户），变了就按广播的语义失效一次。
- **A-S7-08** 会话键变化、userId 变化/删除/非法、`localStorage.clear()`（key=null）都失效一次（api/auth.test.js:193-211）。 有意变更 → 09 M69：跨标签只认 `cg-session` 频道上的登录/退出消息，各失效一次，直到本标签再次登录；资料不在 localStorage，不因其变化失效；存储被清空时，页面恢复时因标记消失而失效。
- **A-S7-09** 失效时不删除新账号 profile 与其草稿、不调后端（同上）。
- **A-S7-10** 同用户 profile 元数据更新、主题键、sessionStorage 事件不失效（api/auth.test.js:213-223）。
- **A-S7-11** 本标签显式登出也触发 `signed-out` 失效（api/auth.test.js:225-233）。
- **A-S7-12** 外部失效后迟到的 login/refresh/me 必须以"认证会话已变更"拒绝（api/auth.test.js:235-261）。 有意变更 → 09 M69：迟到的登录以 SessionChangedError 拒绝、不保存令牌，表单提示「其他标签页刚刚变更了登录状态，请重新提交」；迟到的续签被中止并丢弃；资料读取不单独核对，会话结束即整页跳转。
- **A-S7-13** storage 事件尚未派发但 localStorage 已变时同样拒绝（api/auth.test.js:281-317）。 有意变更 → 09 M69：登录与续签经 Web Locks 跨标签串行，响应到达时不再同步读取 localStorage 核对；续签答复的用户与本标签不同即失效为 `session-changed`。
- **A-S7-14** 同 userId 仅 displayName 变化时允许（api/auth.test.js:319-332）。
- **A-S7-15** 显式登录（包括同用户）广播新代次，续签不广播，广播值不含 token（api/auth.test.js:263-279）。
- **A-S7-16** 旧会话的 401（login/refresh/普通写请求）在新会话建立后既不清除新 token，也不续签、不重放（utils/request.session.test.js:30-54）。
- **A-S7-17** 同会话 401 续签一次并用新 token 重放（utils/request.session.test.js:55-75）。
- **A-S7-18** 业务失败无论反馈模式都 reject（utils/request.session.test.js:79-94）。
- **A-S7-19** 仅非 inline 弹 toast；inline 时 403/429/503/网络错误原样 reject 且无 toast；后台 inline 429 不消耗前台节流；inline 所有权穿透续签与重放（utils/request.session.test.js:79-155）。 有意变更 → 09 M69：请求层没有反馈模式，从不弹提示、不导航；失败一律以分类后的 ApiError 交给调用方，由页面就地说明。
- **A-S7-20** 旧的续签失败不得清除新登录（utils/request.refresh.test.js:16-40）。
- **A-S7-21** 连续网络失败在冷却期只发一次 refresh（utils/request.refresh.test.js:46-71）。
- **A-S7-22** 冷却 30s 边界精确、成功立即解除、非法配置下限 1s（utils/refreshBackoff.test.js）。
- **A-S7-23** 守卫：`/login?reason=session-changed` 不恢复演示、不续签（router/index.test.js:94-103）。 有意变更 → 09 M29：没有演示会话可恢复；登录页无论带不带 reason 都不续签。
- **A-S7-24** 续签不可用时受保护页跳 `/login?redirect=` 且 `/login` 本身不再续签（router/index.test.js:105-127）。
- **A-S7-25** 有 token 访问 `/login` 跳 `/dashboard`（router/index.test.js:129-136）。
- **A-S7-26** 路由元数据：主工作台分 4 组且顺序为 观察/调查/验证/数据与运行，观察组为 dashboard/market/arbitrage，settings 为 footer（router/index.test.js:29-44）。
- （原 A-S7-27，移入 E 清单「交易对管理」§7：这是该页面的行为，随页面在 B5 编号并纳入行为门禁）路由元数据：主工作台共 13 个（同上）。
- （原 A-S7-28，移入 E 清单「交易对管理」§7：这是该页面的行为，随页面在 B5 编号并纳入行为门禁）角色规则：`symbol-management` 仅 ROLE_ADMIN，`storage-governance` 为 ROLE_ADMIN 或 ROLE_OPS，`data-lineage` 无角色要求（router/index.test.js:46-73）。
- **A-S7-29** 角色规则：Copilot 为一等已认证工作台，ROLE_USER 可进入（router/index.test.js:74-81）。
- **A-S7-30** 登录/注册卸载后迟到结果不弹提示、不导航（views/Login.test.js；views/Register.test.js）。
- **A-S7-31** 注册异步校验完成于卸载后不提交（views/Register.test.js）。 有意变更 → 09 M69：注册校验同步完成，校验与卸载之间没有窗口；提交后卸载，迟到的结果不显示任何内容。
- **A-S7-32** pending 时不重复提交（views/Login.test.js；views/Register.test.js）。
- （原 A-S7-33，移入 E 清单「交易对管理」§7：这是该页面的行为，随页面在 B5 编号并纳入行为门禁）e2e：ROLE_USER 访问 `/symbol-management` 落到 `/dashboard`（tests/e2e/auth-and-preference.spec.js:349-355）。
- **A-S7-34** e2e：`/login`、`/register` 通过 WCAG A/AA 自动审计（tests/e2e/accessibility.spec.js:88-97）。
- **A-S7-35** e2e：DEV 演示入口可从 `/login?redirect=/dashboard` 直达仪表盘（tests/e2e/frontend-shell-audit.spec.js:125-127）。 有意变更 → 09 M29：没有演示入口；从 `/login?redirect=/dashboard` 登录后直达仪表盘。

### 8. Vue 实现中的缺陷与坏味道
1. **双重错误提示**：登录非 401 失败（400/5xx/网络）与注册失败时，拦截器 toast `请求失败(...)` 后页面再 toast 一次（utils/request.js:165-172 + views/Login.vue:249-250、views/Register.vue:152-156）。新实现应让表单页使用 inline 反馈。
2. **跨标签续签竞争**：refresh Cookie 是一次性轮换的共享凭据（后端 AuthService.java:208-220），但单飞仅限单个标签内存（utils/request.js:60-80）。两个标签同时 401 → 其一得到 "already rotated" 401 → 清 token 并进入 30s 冷却，期间该标签导航会被踢到登录页。需要跨标签协调（如 BroadcastChannel/Web Locks）——待确认实际复现频率。
3. `refreshToken` 响应缺 `user` 时 `setUserProfile(null)` 会删除本地 profile，导致角色守卫按空角色判断（api/auth.js:257）；后端当前总是返回 user，但契约过脆。
4. 业务码 401/403 在拦截器中被 resolve（utils/request.js:56,87-89），调用方易把它当成功；各 API 只能逐一自行 unwrap。
5. 冷启动预热标志 `coldStartProfileWarmed` 为模块级且永不复位（router/index.js:9），登出→另一账号登录在同页内不会重新预热（目前依赖整页跳转规避）。
6. 角色不足时静默跳 `/dashboard`，没有任何"无权限"提示；NotFound 为 public 且"返回首页"不区分是否登录。
7. `reason=signed-out` 登录页没有对应提示文案；`?reason` 与 `?redirect` 互斥（整页跳转丢失原路径）。
8. 前端不利用 `expiresIn` 主动续签，所有续签都由一次失败的业务请求触发（多一次往返，且写请求会被重放——重放仅在 401 时，语义安全）。
9. `user_profile` 落盘包含 `email`、`tenantId` 等后端字段（api/auth.js:106 直接序列化整个对象）。
10. 注册前端要求邮箱必填，后端可选——口径不一致（views/Register.vue:115-118 vs RegisterRequest）。

### 9. 重设计机会（建议）
1. 建议：登录页区分 `session-changed` / `signed-out` / `expired` 三种来意并保留原 `redirect`，减少用户重新导航。
2. 建议：角色不足时展示"无权访问"页（含当前角色与需要角色），而非静默跳转。
3. 建议：注册成功后可直接进入登录态或预填用户名。
4. 建议：会话层统一为一个"认证状态机"（anonymous / renewing / authenticated / invalidated），UI 可据此展示续签中状态。
5. 建议：跨标签续签加锁，避免一次性 refresh 轮换导致的偶发登出。

## A2 应用外壳（`/` Layout，route name `Layout`，默认 redirect `/dashboard`）

### 1. 定位
所有已认证工作台共享的框架：侧栏任务导航（按权限过滤与分组）、账户菜单（设置/登出）、头部（模块标识与页面标题、链路健康、全局"更新"、预警未读铃）、全局实时降级横幅、Copilot 常驻/停靠容器，以及跨页复用的展示组件（PageShell、LoadErrorPlaceholder、ProvenanceBadge、RealtimeStatusCard、SymbolSelector、ThemeSwitcher）和主题体系。访问控制：任意已认证用户；菜单项按 `meta.roles` 过滤（AppLayoutWorkspace.vue:449-464）。

### 2. 数据来源
| 调用 | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `fetchMe` / `getUserProfile` | GET `/api/auth/me` / localStorage | — | 挂载 `loadCurrentUser`（AppLayoutWorkspace.vue:586-602） | 仅一次 | `displayName`→`username`→'Admin'；`roles` |
| `getUnreadCount` | GET `/api/alerts/unread/count` | `errorFeedback:'inline'` | 挂载 + 每 30s（AppLayoutWorkspace.vue:570-584,649,657-660） | 30s 定时；序号丢弃过期响应 | `parseUnreadCount`：`data` 或遗留 `count`（utils/unreadCountResponse.js:8-21） |
| `getDataFlowOverview` | GET `/api/monitor/overview`（timeout 10s） | inline | 挂载 + 每 30s（:300-322,650,659） | 30s；进行中复用同一 Promise | `kafka.status`、`flink.status`、`clickhouse.status` |
| `getSourceHealth` | GET `/api/monitor/sources` | `sources=[]`，inline | 同上（:323-345） | 同上 | `status`（HEALTHY/DEGRADED）、`updatedAt`（epoch ms） |
| `getMarketPrice` | GET `/api/market/price` | `symbol=marketStore.selectedSymbol`、`source='fused'`、`sources=[]`、inline | 挂载；每 3s 检查若当前 symbol 报价 `updatedAt` 超过 3s 则补拉；手动"更新"（:351-375,652-656） | 3s 兜底轮询；进行中复用 | 解包后整体写 `appStore.updatePrice`（`price`、`timestamp`、`sourcePrices`、`sourceEventTimes` 等） |
| `pageRefresh` 注入 | — | — | 手动"更新"时并行调用当前页注册的刷新函数（:289-290,380） | — | 目前仅行情页注册（features/market/composables/useMarketWorkspace.js:60,1145,1178） |

实时：外壳挂载时 `useWebSocket().connect()`、卸载 `disconnect()`（:283,651,673）；`appStore.wsConnected` 为真时订阅当前 `selectedSymbol` 的价格（`subscribeToPriceUpdate`，:389-400），symbol 或连接状态变化时先退订再重订；推送写入 `appStore.updatePrice` 并清除头部价格告警。推送与 HTTP 快照的合并规则见 A3 `updatePrice`（时间更早的快照不覆盖推送）。

### 3. 业务规则与派生逻辑
**导航**
1. 菜单从 router `Layout.children` 单源派生：排除 `meta.navigation==='footer'`（settings），按 `canAccessRouteMeta(meta, userRoles)` 过滤，缺分组归入 "其他"，icon 字符串映射到图标组件（缺省 DataAnalysis）（AppLayoutWorkspace.vue:435-464）。
2. 分组顺序 = 过滤后路由首次出现的分组顺序，过滤后为空的分组不显示（:467-475）。真实路由下为：观察(dashboard, market, arbitrage) / 调查(alerts, copilot, analysis) / 验证(strategies, backtest, paper-trading) / 数据与运行(dq-quarantine, symbol-management*, storage-governance*, data-lineage)（router/index.js:61-219；*需角色）。
3. 分组可折叠，状态仅由用户操作改变（内存 Set，不持久化）；导航到某路由时自动展开其所在分组，不影响其他分组（:477-489）。
4. 激活项 = `route.path` 精确匹配，`aria-current="page"`（:85-87,491）。
5. 用户角色先用缓存 profile 渲染，再以 `fetchMe` 结果覆盖；`fetchMe` 失败保留缓存角色（演示/离线可用）（:586-602）。
6. 桌面折叠：侧栏 216px ↔ 64px，折叠时隐藏分组标题与文字，链接带 `title` 提示，分组 `ul` 不再受折叠 Set 隐藏（:66-79,415-419）。
7. 移动端（`matchMedia('(max-width: 768px)')`）：侧栏成为离屏抽屉，宽 `min(280px, 100vw-32px)`；关闭时侧栏 `aria-hidden`+`inert`，打开时主区域 `aria-hidden`+`inert`；打开后焦点移到抽屉内"关闭侧边导航"按钮；Esc、遮罩点击、关闭按钮关闭并把焦点还给切换按钮；点击菜单项或路由变化关闭（不还焦点）；视口回到桌面自动关闭（:6-14,134-148,512-534,607-611,627-634）。
8. 切换按钮 aria-label：移动端 "打开/关闭侧边导航"，桌面 "折叠/展开侧边导航"，并带 `aria-expanded` 与 `aria-controls="primary-navigation"`（:152-164,420-430）。
9. 路由切换重置业务区 `.route-workspace` 的滚动（立即 + 下一帧），不重置窗口与停靠助手（:613-634）。

**头部**
10. 面包屑：`route.meta.eyebrow`（英文模块标识，≤1280px 隐藏）+ `route.meta.title`（缺省"概览"）（:167-170,492-493；CSS @media 1280）。
11. 链路健康 `LinkHealthIndicator`（≤768px 隐藏）——见下方组件规则。
12. "更新"按钮：并行执行头部价格刷新与 `pageRefresh`；进行中忽略重复点击；价格失败 toast "行情更新失败，请检查连接后重试"；页面刷新抛错 toast "部分行情更新失败，请稍后重试"（:376-388）。
13. 头部价格后台失败只显示页内条 `"{symbol} 行情快照请求失败；已有数据保留原始时间，可点击"更新"重试。"`（`role=status`），不弹 toast；成功或 symbol/连接变化时清除（:207-209,359-369,389-391）。
14. 未读铃：成功时徽标显示 `unreadCount`，为 0 隐藏；失败时徽标显示 `?`、tooltip "未读数获取失败，点击查看预警"、aria-label "查看预警消息：未读数获取失败"，并把 `api` 服务置 warning；点击跳 `/alerts`（:182-202,536-538,578-583）。解析严格：仅非负安全整数或纯数字字符串，`code≠200`、`null`、布尔、小数均视为失败且**保留上次计数**（unreadCountResponse.js:8-21；store `setUnreadCount` 拒绝非法值，stores/index.js:145-149）。
15. 未读数请求竞态：递增序号，仅最新请求结果生效；卸载后序号再递增使在途请求作废（:298-299,570-584,668）。

**系统健康派生**（AppLayoutWorkspace.vue:300-350 + stores/index.js:129-143）
16. 每轮 `refreshSystemHealth` 并发两项：overview 成功 → `api` = (未读数失败 ? warning : healthy)；kafka/flink/clickhouse 状态 `RUNNING`→healthy，`UNKNOWN`/`STARTING`/缺失→unknown，其余→warning；overview 失败 → `api`=error。
17. sources：`updatedAt` 必须是正数且 0 ≤ 距今 ≤ 180000ms（与源心跳 180s 过期门槛对齐）才算新鲜；新鲜时 HEALTHY→healthy、DEGRADED→warning、其他→unknown；不新鲜→unknown；请求失败→error（:323-345）。
18. store 聚合 `systemHealth`：任一 error/offline 或 warning/degraded → `degraded`；全部 healthy → `healthy`；否则 `checking`（stores/index.js:129-143）。**store 永远不会产生 `offline`/`error`**。
19. 侧栏状态行文案：healthy "已监测链路正常"；warning/degraded "部分链路异常"；error/offline "服务连接异常"；其他 "系统状态待确认"（:495-510）。

**账户与登出**
20. 账户只出现在侧栏底部：头像 + 名称（title 全名）+ DEV 演示徽标 "LOCAL DEMO"；设置按钮 aria-label `账户设置：{userName}`，下拉含"系统与设置"（push `/settings`，移动端关闭抽屉）与"退出登录"（:105-131,540-548）。
21. 登出：`ElMessageBox.confirm('确定要退出登录吗？','退出确认',{退出/取消, warning})`；取消则什么都不做；确认后调用 `logout()`，忽略服务端错误；若外壳已卸载（跨标签失效已整页跳转）则不再导航，否则 `router.replace('/login')`（:550-568）。资料清理由认证模块独占（A1 规则 15/24）。

**Copilot 容器**
22. `CopilotWorkspace` 首次进入 `Copilot` 路由才异步加载，此后随外壳常驻（同一实例）；在 `/copilot` 时全幅（`docked=false`），其他路由时为停靠态（`docked=true`），业务 `router-view` 在 Copilot 路由下 `v-show` 隐藏而非卸载（:217-224,268-280）。
23. 停靠可用性 `dockAvailable` = `#main-content` 宽度 > 1200px（给业务区保留至少 720px）（:636-644）。
24. 外壳卸载时清空 `copilotLaunchStore.pendingContext`，防止私有上下文泄漏给下一个账号（:663-666）。

**卸载清理**（:663-674）：断开 ResizeObserver、退订价格、清两个定时器、移除媒体查询监听、断开 WebSocket；`layoutDisposed` 使所有在途回调失效。

**共享组件规则**
25. `LinkHealthIndicator`（components/layout/LinkHealthIndicator.vue）：每 1s 重算。新鲜度 = 当前 symbol 报价中 `sourcePrices` 参与来源的 `sourceEventTimes` **最早值**距今；任一来源缺时间/非法/≤0 → "时间未知"；任一来源时间超前 now+5s → "时钟异常"（is-stale）。文案：<1s "实时"、<60s "Ns 前"、<1h "Nm 前"、否则 "Nh 前"。样式级别：WS 断开时看 HTTP 兜底（`lastDataUpdate` 距今 <30s → is-fallback，否则 is-offline）；WS 在线时 <5s is-fresh、<30s is-normal、≥30s is-stale、未知 is-waiting（:28-89）。tooltip 解释"LIVE 仅表示推送连接在线；行情年龄按本次融合参与来源中最早的事件计算，不使用融合重算或浏览器收取时间"（:91-102）。不使用浏览器收取时间作为新鲜度（LinkHealthIndicator.test.js:88-96）。
26. `RealtimeStatusCard`：状态优先级 reconnecting > active(live) > connected(standby) > offline；标签默认 LIVE/POLLING/RECONNECT/OFFLINE，可覆盖；`showMeta` 时显示对应 meta；aria-label `${title||'实时链路'}: ${label}`；三种变体 card/inline/stat（components/RealtimeStatusCard.vue:25-81）。
27. `GlobalRealtimeBanner`：可见条件 = 重连中 或 WS 未连 或 systemHealth ∈ {degraded, offline, warning, error}。状态优先级：reconnecting → offline(systemHealth offline/error) → fallback(WS 未连) → degraded。文案：重连"实时通道重连中/正在恢复 WebSocket 订阅，页面保留最新快照。/RECONNECT"；offline"实时通道不可用/API 或 WebSocket 健康状态异常…/OFFLINE"；fallback"实时通道已降级/当前使用 HTTP 轮询兜底，行情与预警仍会持续刷新。/POLLING"；degraded"监测链路异常"+ 细节（sources warning "行情源已降级，请检查来源覆盖与数据质量。"；sources error "行情源健康检查失败，不能确认来源可用性。"；其他 "已监测服务存在异常，请检查运行总览。"）+ "WS ONLINE"。附 `最后更新 MM-DD HH:mm:ss`（`role=status aria-live=polite`）（components/layout/GlobalRealtimeBanner.vue:32-77）。
28. `PageShell`：每页唯一语义 H1，标题/描述缺省取 `route.meta.title/description`；可选徽章、actions 槽（同行右侧）、meta 槽、`bare` 模式、`bodyClass`；入场淡入为纯 CSS 且 reduced-motion 关闭；不保留末帧 transform（避免 fixed 抽屉以其为包含块）（components/layout/PageShell.vue:17-80）。
29. `LoadErrorPlaceholder`：输入 `dataState`（优先）或旧布尔标志。优先级 loading → error/permission-denied → empty → 内容。权限拒绝：标题"无权访问此数据"、副标题"请联系管理员确认访问权限。"、**隐藏内容且无重试**；错误：标题缺省"数据加载失败"、副标题为字符串错误或"请检查网络连接后重试"，`retryable===true`（无 dataState 时总是）才显示"重新加载"；空：`emptyText||'暂无数据'` + 可选动作按钮；内容态下 STALE/DEGRADED 显示警告条（自定义 `warningText` 优先；否则 stale "当前展示历史数据，尚未获取最新结果。"、degraded "部分数据源不可用，当前结果不完整。"）。骨架有 rows/chart 两种（chart 7 根柱）（components/LoadErrorPlaceholder.vue:65-121）。
30. `ProvenanceBadge`：值大写归一，仅 OBSERVED(●，"直接观测证据") / DERIVED(◇，"由观测数据计算或推导的证据") / SYNTHETIC(!，"系统合成模拟数据，非真实观测") / UNKNOWN(?，"来源未声明或无法可靠判断")，其他一律 UNKNOWN（components/ProvenanceBadge.vue:20-37）。
31. `SymbolSelector`：默认候选 BTC/ETH/SOL/BNB/XRP/ADA-USDT；挂载时（`autoLoad`）拉 `getUserSymbolPreferences().selectedSymbols`，非空才替换候选；候选恒包含当前 `modelValue`，并去掉与 `prependOptions` 重复的值；仅当 `modelValue` 为空且不可清空时才用自选首项初始化；成功 emit `symbols-loaded`；失败保留默认并 devWarn，暴露 `preferenceDataState`(DEGRADED, `user_symbol_preferences_unavailable`, retryable)；标签把 `-` 显示为 `/`（components/SymbolSelector.vue:29-96）。
32. `ThemeSwitcher`：选项 跟随系统/浅色/深色；按钮文案 system 时为 `系统 · 深色|浅色`；当前项标"当前"（components/layout/ThemeSwitcher.vue:34-51）。仅在设置页使用（A4）。

**主题** `useTheme`（composables/useTheme.js）
33. 偏好 ∈ {system, light, dark}，非法值归一为 system；持久化 localStorage `crypto-guard-theme`；system 时跟随 `prefers-color-scheme` 并实时监听（:3-55）。
34. 应用方式：`<html data-theme=…>`、`class="dark"`（Element Plus 暗色）、`style.colorScheme`（:34-40）。ECharts 主题名 `crypto-guard-${resolved}`，经 `provide(THEME_KEY)` 全局注入（App.vue:16-18）。启动时 `registerChartThemes()` 从 CSS token 读值注册亮/暗两套图表主题（main.js:28-29；assets/styles/chartTheme.js:28-110）。
35. 存储失败仍应用主题，暴露 `themeStorageError`，下次成功写入后清除（:57-70）。

**Token 体系语义层级**（assets/styles/tokens.css，只总结不抄值）
- 原子层：brand 蓝阶、slate 中性灰阶（:19-42）。
- 语义层：金融涨跌 `--color-up*/--color-down*/--color-flat`（涨绿跌红，专用于价格方向，:43-52）；状态 success/warning/danger/info 各含 base/hover/bg/text/solid（:54-74）；告警严重级 critical/high/medium/low（:76-85）；认知层紫色 `--color-cognition*`（Why-Engine/Agent 专用，:87-91）；文字 primary/secondary/tertiary/disabled/inverse/accent；背景 page/card/hover/elevated/overlay/sunken/subtle；边框 base/light/strong/focus；全站唯一焦点环 `--focus-ring`（a11y 契约，:117-119）；导航控制轨 `--color-nav-*`（**亮暗模式保持不变**，e2e 断言导航背景在两主题相同，tests/e2e/frontend-shell-audit.spec.js:198-199）；资产色 btc/eth。
- 排版：display 衬线（标题/显眼数字）、sans（UI）、mono（数字/ID 对齐）、code（代码块）；字号 xs12/sm13/base14/md15/lg18/xl22/2xl28/3xl36；字重 400-700（:133-163）。
- 间距 8px 网格、圆角节制、阴影克制、动效时长族（fast150…spin3000，含 reduced 1ms）与缓动、z-index 分层 dropdown1000→notification1700（:165-226）。
- 别名层 `--surface-*`（组件优先引用，:228-235）；Element Plus 桥接 `--el-*`（:237-275）。
- 暗色层 `html.dark[data-theme='dark']`：调色板不反转，只重定义 surface/文字/边框与低饱和状态色（:278-374）。
- global.css：全站 `:focus-visible` 焦点环、鼠标焦点无环、表格等宽数字右对齐、断点契约仅 640/768/1024/1280 四档、reduced-motion 全局降级（global.css:92-101,177-200,249-265）。

### 4. 界面清单
- **侧栏**（上→下）：跳到主要内容链接（聚焦可见）→ 品牌（盾牌 logo + "CryptoGuard / 智能预警平台"，移动端附关闭按钮）→ 可滚动主导航（分组标题按钮 + 链接列表）→ 系统状态行（色点 + 文案，`role=status`，折叠时隐藏）→ 账户区（头像、名称、LOCAL DEMO 徽标、设置下拉）。
- **头部**：左：导航切换按钮、eyebrow + 页面标题；右：链路健康（实时状态 + "行情 N s 前"）、"更新"按钮、预警铃徽标。
- **头部下方**：全局实时横幅（条件显示）；头部价格失败条（条件显示）。
- **主体**：业务路由区（独立滚动）+ Copilot 容器（全幅或停靠）。
- 弹窗：登出确认（标题"退出确认"，正文"确定要退出登录吗？"，按钮 退出/取消）。
- 操作：见规则 12/14/20/21；均无权限差异（菜单项本身按角色过滤）。
- 表格/表单：无。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 加载 | 侧栏用户名先显示 'Admin' 或缓存名；系统状态"系统状态待确认"(checking)；"更新"按钮 loading |
| 空 | 未读为 0 隐藏徽标 |
| 错误 | 未读失败显示 `?`；overview/sources 失败经 store 变 degraded → 横幅"监测链路异常"；头部价格失败页内条；手动更新失败 toast |
| 权限不足 | 无权限的菜单项不渲染、空分组不渲染 |
| 数据陈旧 | LinkHealth 进入 is-stale/时钟异常/时间未知；sources 快照 >180s → unknown |
| 实时断开 | 横幅 fallback "实时通道已降级 / POLLING"；LinkHealth POLLING 或 OFFLINE；头部价格 3s 兜底轮询接管 |
| 重连中 | 横幅 RECONNECT（脉冲点） |
| 部分失败 | sources 降级不影响 kafka 等基础设施状态（Layout.test.js:353-369） |

### 6. 交互与跨页联动
- 铃 → `/alerts`；账户菜单 → `/settings`；登出 → `/login`。
- `provide('pageRefresh')`：页面可注册"全局更新"回调（当前仅行情页）。
- 键盘：Esc 关闭移动抽屉；跳转链接 `#main-content`（`tabindex=-1`）；可滚动导航区 `tabindex=0` 带 aria-label "可滚动主导航区域"。
- 本地持久化：仅主题（`crypto-guard-theme`）；侧栏折叠与分组折叠**不持久化**。
- 全局选中交易对 `marketStore.selectedSymbol`（默认 BTC-USDT，stores/index.js:187）驱动头部价格与新鲜度。

### 7. 测试揭示的必须行为
- **A-W7-01** 菜单按权限过滤后分组、不暴露受限空分组（views/Layout.test.js:203-236）。
- **A-W7-02** 分组折叠/展开 aria-expanded 正确（同上）。 有意变更 → 09 M69：分组不可折叠，是常显的二级标题；打开的页面所在的组在标题中写明「当前所在」。
- **A-W7-03** 桌面折叠后分组标题消失但链接仍可见并保留 aria-label（同上）。
- **A-W7-04** Copilot 工作区跨路由保持同一实例（views/Layout.test.js:238-313）。
- **A-W7-05** `docked` 随路由切换（同上）。 有意变更 → 09 M59：研判会话在证据坞与 `/copilot` 页共用一个控制器；在研判页时页面就是会话，坞只保留页面主题，顶栏不显示坞按钮。
- **A-W7-06** dockAvailable 阈值 >1200（同上）。 有意变更 → 09 M52：证据坞在 1280px 及以上并排于页面右侧，更窄时为覆盖面板。
- **A-W7-07** 卸载时销毁并清空 pendingContext（同上）。 有意变更 → 09 M69：会话在本页结束时整页跳转到登录页，内存中的研判上下文随页面销毁；外壳卸载时结束研判会话。
- **A-W7-08** 导航到路由自动展开其分组并 `aria-current=page`（同上）。 有意变更 → 09 M69：分组常显、不折叠；当前页的链接带 `aria-current=page`，所在组的标题写明「当前所在」。
- **A-W7-09** 账户只在侧栏（views/Layout.test.js:315-332）。 有意变更 → 09 M69：账户菜单在顶栏右端（窄屏在导航抽屉底部）；侧栏底部是「设置」链接与折叠按钮。
- **A-W7-10** 登出取消不调用 logout（同上）。
- **A-W7-11** 登出确认后调用一次 logout 并 `replace('/login')`（同上）。 有意变更 → 09 M69：确认后调用一次 logout，整页进入 `/login?reason=signed-out&redirect=<当前页>` 并提示「你已退出登录。」。
- **A-W7-12** 单一账户菜单，无独立设置行，头像 24（views/Layout.test.js:334-342）。 有意变更 → 09 M69：账户菜单（身份、「账户与设置」、「退出登录…」）在顶栏，侧栏底部另有独立的「设置」链接；头像 32px。
- **A-W7-13** 头部无主题切换与装饰时钟（views/Layout.test.js:344-351）。
- **A-W7-14** 源降级与基础设施状态独立（views/Layout.test.js:353-369）。
- **A-W7-15** 源恢复后回到 healthy（同上）。
- **A-W7-16** 源请求失败为 error（同上）。 有意变更 → 09 M69：监测读取失败时「监测接口」一行写明失败原因；各服务保留上次读数并标「读取失败，显示的是上次读数」，从未读到则为「状态未知」。
- **A-W7-17** `updatedAt` 缺失/0/负/非法/1/极大值都不能算健康（views/Layout.test.js:371-380）。 有意变更 → 09 M51：前端不按 `updatedAt` 判断新鲜度，以后端的证据可用性（`available`）与逐所连接状态为准；证据不可用时采集与覆盖都读作「证据不可用」（未知），从不当作健康。
- **A-W7-18** 手动更新失败 toast 指定文案（views/Layout.test.js:382-403）。 有意变更 → 09 M43：没有全局「更新」按钮，各区块按自己的节奏读取；读取失败就地说明并保留已有数据，恢复后提示消失。
- **A-W7-19** 后台报价失败用页内提示且不弹窗，手动成功后清除（同上）。 有意变更 → 09 M43：没有手动更新；脉搏条的报价读取失败时就地写「价格不可用」、不弹窗，之后一次读取成功即显示价格。
- **A-W7-20** 价格响应信封必须先解包以保留 `sourceEventTimes`（views/Layout.test.js:405-423）。
- **A-W7-21** 普通用户可见数据血缘与智能研判、不可见交易对管理/存储治理；admin+ops 全可见（views/Layout.test.js:425-480）。
- **A-W7-22** profile 接口不可用时保留缓存角色与 LOCAL DEMO 徽标（同上）。 有意变更 → 09 M69：不缓存资料与角色，也没有演示徽标；资料读不到时账户处写「身份未确认」并可重试，不显示猜测的名字。
- **A-W7-23** 未读失败走 devError、degraded、徽标 `?`，恢复后正常（views/Layout.test.js:499-527）。 有意变更 → 09 M42：没有未读铃；脉搏条的未读数从未读到时写「未知」，刷新失败时保留上次计数并以文字注明「未确认」。
- **A-W7-24** 未读数乱序响应保留最新（views/Layout.test.js:560-580）。
- **A-W7-25** 未读数非法结构 degraded 且保留计数（views/Layout.test.js:582-621）。
- **A-W7-26** 未读数支持 `{code,data}` 与遗留 `{count:'12'}`（同上）。 有意变更 → 09 M69：只接受后端实际返回的信封 `data` 中的非负整数；遗留的 `{count:'12'}` 与数字字符串视为格式无效。
- **A-W7-27** 移动端离屏抽屉、遮罩关闭（views/Layout.test.js:529-558）。
- **A-W7-28** e2e：390px 视口下抽屉 aria/inert/焦点流转（tests/e2e/auth-and-preference.spec.js:436-476；tests/e2e/frontend-shell-audit.spec.js:232-270）。
- **A-W7-29** e2e：Esc 关闭抽屉后焦点返回（同上）。
- **A-W7-30** e2e：选择菜单后关闭抽屉（同上）。
- **A-W7-31** e2e：桌面折叠宽度 64px（tests/e2e/frontend-shell-audit.spec.js:123-230）。
- **A-W7-32** e2e：桌面折叠后图标居中误差 ≤1px（同上）。
- **A-W7-33** e2e：设置页切换深色后 `html[data-theme=dark]`（同上）。
- **A-W7-34** e2e：切换深色后主体背景变化而导航背景不变（同上）。 有意变更 → 09 M69：侧栏随主题换色，与主体使用同一组表面令牌，不再保留亮暗不变的导航控制轨。
- **A-W7-35** e2e：铃 tooltip "预警消息"（同上）。 有意变更 → 09 M42：没有未读铃；未读预警数在脉搏条中以文字「未读预警」标注。
- **A-W7-36** e2e：登出对话框"退出确认"可取消（同上）。 有意变更 → 09 M69：登出对话框标题为「退出登录」，并说明这台浏览器上其他标签页也会一并退出；可取消。
- **A-W7-37** e2e：低高度 720px 仍显示品牌与系统状态（tests/e2e/frontend-shell-audit.spec.js:272-304）。
- **A-W7-38** e2e：行情页不再有局部实时工具栏，状态与"更新行情"统一在头部（同上）。 有意变更 → 09 M43：实时链路状态只在顶栏脉搏条；没有「更新行情」，行情中心各区块自行刷新。
- **A-W7-39** 横幅：源降级不描述为传输延迟；正常隐藏；断开显示 POLLING；重连优先；offline 用危险态且不显示 POLLING（components/layout/GlobalRealtimeBanner.test.js）。 有意变更 → 09 M42：不保留全局横幅；脉搏条的链路一格写「实时」「连接中」「重连中 · 轮询」「离线 · 轮询」「需要重新登录」，服务状态汇总另列，不计入链路。
- **A-W7-40** 链路健康全部分支（components/layout/LinkHealthIndicator.test.js:33-144）。 有意变更 → 09 M42：链路健康并入状态中心：链路一格给出连接状态与最近消息时间，各服务逐行给出状态、读数、原因与读取时间。
- **A-W7-41** RealtimeStatusCard 状态优先级（components/RealtimeStatusCard.test.js）。 有意变更 → 09 M42：没有 RealtimeStatusCard；实时链路状态只由外壳的 Hub 给出，在脉搏条与状态中心呈现。
- **A-W7-42** LoadErrorPlaceholder 权限态隐藏内容与重试、stale/degraded 警告、空态动作、图表骨架（components/LoadErrorPlaceholder.test.js）。 有意变更 → 09 M69：没有 LoadErrorPlaceholder；单读面板（ReadPanel）无权读取时只说明无权，不显示内容也不给重试；首次读取失败给出可重试的错误；刷新失败保留已有数据并标陈旧；空态由各页的 EmptyState 给出下一步。
- **A-W7-43** ProvenanceBadge 归一（components/ProvenanceBadge.test.js）。 有意变更 → 09 M69：没有统一的徽标组件；来源类型在模型层大写归一，只认 OBSERVED/DERIVED/SYNTHETIC/UNKNOWN，其余读作 UNKNOWN，由各页面以标签呈现。
- **A-W7-44** SymbolSelector 不覆盖显式选择/“全部”选项、仅空值初始化、失败保留默认（components/SymbolSelector.test.js）。 有意变更 → 09 M43：没有交易对选择器组件；行情中心以地址中的一个当前交易对为中心，自选列表的每一项是选择该交易对的按钮，自选读不到时列出全部跟踪的交易对并说明。
- **A-W7-45** 主题：跟随系统（composables/useTheme.test.js）。
- **A-W7-46** 主题：显式选择持久化（同上）。
- **A-W7-47** 主题：非法值退化（同上）。 有意变更 → 09 M32：存储的值无法识别时退回默认的浅色主题（「跟随系统」仍可选），而不是跟随系统。
- **A-W7-48** 主题：存储失败仍生效（同上）。
- （原 A-W7-49，移入 E 清单「数据血缘」§7：这是该页面的行为，随页面在 B5 编号并纳入行为门禁）可访问性：数据血缘页亮/暗主题通过 WCAG A/AA 自动审计（tests/e2e/accessibility.spec.js:72-86）。

### 8. Vue 实现中的缺陷与坏味道
1. **全局健康永远到不了 offline/error**：store 把 error 也聚合为 `degraded`（stores/index.js:133-134），因此侧栏"服务连接异常"与横幅 OFFLINE 危险态在生产中不可达（只在测试中直接赋值 `systemHealth='offline'` 触发）。
2. **通知中心缺失**：WebSocket 用户通知写入 `appStore.latestNotifications/unreadNotificationCount`（composables/useWebSocket.js:43；stores/index.js:112-127），但全仓没有任何组件渲染它们；铃只反映预警未读数并跳 `/alerts`。
3. 未读数失败会把 `api` 置 warning，下一次 overview 成功时又依赖 `unreadRequestFailed` 决定 api 状态（AppLayoutWorkspace.vue:306,582）——两个独立信号耦合在一个服务位上。
4. `LinkHealthIndicator` 向 Boolean prop 传入可能为 `null` 的 `fallbackAvailable`（LinkHealthIndicator.vue:6,48-51）。
5. 头部价格兜底以 3s 定时器轮询（即使 WS 正常也每 3s 检查），并与行情页自身轮询重复（AppLayoutWorkspace.vue:653-656）。
6. 用户名缺省硬编码 'Admin'（:411,595,599），后端不可达时会展示误导性身份。
7. `pageRefresh` 是隐式 provide/inject 单槽，只有行情页注册，其他页点击"更新"只刷新头部价格，语义不一致。
8. 外壳直接调用 4 个领域 API（auth/alert/monitor/market），健康派生逻辑内联在布局组件中，难以复用与测试。
9. 侧栏/分组折叠不持久化，刷新即丢。
10. 主题偏好跨标签不同步（无 storage 监听，useTheme.js 未处理）。

### 9. 重设计机会（建议）
1. 建议：把"链路健康 / 系统健康 / 未读"合并为一个可展开的状态中心（逐服务状态、最后成功时间、失败原因），替代当前分散的状态行、横幅与铃。
2. 建议：补齐通知中心抽屉，消费已存在的用户通知推送，支持已读与跳转。
3. 建议：全局"更新"改为显式"刷新当前页面数据"，由每个工作台注册，避免只有行情页生效。
4. 建议：持久化侧栏折叠与分组折叠偏好。
5. 建议：区分"降级（部分源）"与"不可用（API/WS 全断）"两级真实可达的告警。

## A3 实时与全局状态（无独立路由；由 Layout 外壳持有连接生命周期）

### 1. 定位
为所有工作台提供单一 STOMP/SockJS 实时连接（预警、告警简报、用户通知、价格、套利、DQ）、跨页共享的 Pinia 状态（连接态、系统健康、实时价格、最新预警、未读数、选中交易对），以及一组纯函数工具（刷新节奏策略、数据状态契约、响应解包、时间/数字格式化、降采样、Markdown 消毒、存储风险归一、错误上报）。访问控制：实时连接要求有效 access JWT（后端拒绝匿名 CONNECT，WebSocketConfig.java:100-136）。

### 2. 数据来源
**连接**：SockJS URL = `${location.protocol}//${location.host}${VITE_WS_ENDPOINT||'/ws'}`（utils/websocket.js:10,98-102）；STOMP `connectHeaders.Authorization = Bearer <内存 access token>`，`connectionTimeout` 10s，心跳收发 4s（:185-192）。连接前先 `await ensureAccessToken()`（必要时用 Cookie 静默续签，:141-145），仍无 token 则 emit `error` 并返回 false（不建连，:152-158）。

**后端实际推送目的地 × 订阅 ACL × 前端订阅 对照表**
（后端：WebSocketPushService.java；ACL：WebSocketConfig.java:144-224；前端：utils/websocket.js）

| 后端推送目的地（生产者） | 载荷 | 订阅 ACL | 前端是否订阅 | 前端分发 / 消费者 |
|---|---|---|---|---|
| `/topic/alerts`（告警无 tenantId 时，`pushAlert`，:125-145） | `AlertRealtimeView` | 公共主题白名单允许（:173） | 是，核心（:355） | `onAlert` → useWebSocket `appStore.addAlert`（composables/useWebSocket.js:38-40） |
| `/topic/tenant/{t}/alerts`（告警有 tenantId、无 userId） | 同上 | 需 token 租户 = t（:190-207,217） | 是，profile 有合法 `tenantId` 时（:356-359） | 同上 |
| `/topic/tenant/{t}/user/{u}/alerts`（私有告警，tenant/user 必须有效，:131-137） | 同上 | 需租户与 userId 均匹配（:208-215） | 是，profile 同时有 `tenantId`、`userId`（:368-371） | 同上 |
| `.../alerts/{symbol}`（`pushAlertToSymbol`，同范围追加交易对，:105-129） | 同上 | 前缀匹配允许 | **否** | — |
| `/topic/alert-brief`、`/topic/tenant/{t}/alert-brief`、`/topic/tenant/{t}/user/{u}/alert-brief`（`pushAlertBrief`，去掉 tenantId/userId 字段，:147-162） | 简报 Map（含 `alertId` 等） | 允许（:174,218） | 是，三种范围（:360-377） | `onAlertBrief` → 仅预警页 `mergeAlertBrief`（features/alerts/AlertsWorkspace.vue:644）；useWebSocket 不消费 |
| `/topic/price/{symbol}`（`pushPriceUpdate`，每 symbol 节流 100ms ≤10Hz，:277-305；源自 Redis `crypto:price`，RedisMessageListener.java:83-96） | collector 融合快照：`symbol`、`stdSymbol`、`price`、`lastPrice`、`fusedPrice`、`source:'fused'`、`sourcePrices`、`sourceWeights`、`sourceDq`、`sourceTrust`、`sourceRollingTrust`、`sourceEventTimes`、`confidence`、`timestamp`(ISO)（crypto-collector FusionPriceEngine.java:146-156,457-471） | 允许（:175） | 是，**按需** ref-count（`subscribeToPriceUpdate`，:453-484） | 每条消息先 emit 全局 `priceUpdate`（`{...payload, symbol: 订阅时的 symbol}`）→ useWebSocket 写 `appStore.updatePrice`；再调用该 symbol 的各订阅回调（外壳、仪表盘、行情页）（:330-344） |
| `/topic/arbitrage` 或 `/topic/tenant/{t}/arbitrage`（`pushArbitrage`：载荷为 `ArbitrageAlertEvent` 且有 tenantId 时走租户主题，:167-208；生产者：KafkaConsumerService.java:131、AlertNotificationDispatcher.java:115） | `ArbitrageAlertEvent` | 允许（:177,219） | **否（缺陷）**：仅 `subscribeFeatureTopic('arbitrage')` 会订阅，且全仓无调用 | `onArbitrage` 监听者：套利工作台（features/arbitrage/ArbitrageWorkbenchWorkspace.vue:662）——**永远收不到** |
| `/topic/arbitrage/{symbol}`（`pushArbitrageToSymbol`） | 同上 | 允许 | 否 | — |
| `/topic/dq-quarantine`（`pushDqQuarantine`，KafkaConsumerService.java:152） | `DqRejectedTradeEvent` | 允许（:179） | **否（缺陷）**：同上，仅 `subscribeFeatureTopic('dq-quarantine')` | `onDqQuarantine` 监听者：DQ 隔离台（features/dq/DqQuarantineWorkbenchWorkspace.vue:1507）——**永远收不到** |
| `/topic/dq-quarantine/{symbol}` | 同上 | 允许 | 否 | — |
| `/topic/dq-quarantine/incident`（`pushDqIncident`，DqIncidentStateSubmitter.java:85） | DQ 事件态 | 允许（前缀 `/topic/dq-quarantine`） | **否（缺陷）**：仅 `subscribeFeatureTopic('dq-quarantine-incident')` | `onDqIncident` 监听者：DQ 隔离台（:1508）——**永远收不到** |
| `/topic/system`（`broadcastSystemMessage`，DqIncidentStateSubmitter.java:94-96） | 系统消息（DQ 事件态载荷） | 允许（:184，注释说明此前漏配曾导致 ERROR 帧拆毁连接） | 是，核心（:391-401） | 仅 DEV `devLog`，**无业务消费** |
| `/user/queue/notifications`（`pushToUser(username)`，站内信渠道，AlertNotificationDispatcher.java:124） | 通知 Map（含 `notificationId`/`idempotencyKey`） | 仅允许该精确目的地（:169-171） | 是，核心（:381-389） | `onNotification` → `appStore.addNotification`（useWebSocket.js:42-44）——**无 UI 渲染**（见 A2 缺陷 2） |
| `/topic/admin/**` | — | 仅 ROLE_ADMIN（:165-168） | 否 | — |
| `/topic/market`、`/topic/dq`、`/topic/notification`、`/topic/heartbeat`、`/topic/public/**` | — | 白名单允许 | 否 | 后端未见对应生产者（待确认是否废弃） |

ACL 关键语义：任何不被允许的 SUBSCRIBE 都会被后端抛 `MessageDeliveryException` → STOMP ERROR 帧，**拆毁整条连接**（WebSocketConfig.java:144-153,182-183）。客户端 SEND 一律禁止（:139-142）。租户/用户主题的租户与 userId 取自 **JWT claim**（:119-124），而前端拼接目的地用的是 localStorage `user_profile` 的 `tenantId/userId`（utils/websocket.js:300-312）——两者不一致即触发 ERROR。

**HTTP 兜底策略**（纯函数，供各工作台使用）
| 策略 | 实时就绪条件 | 就绪节奏 | 兜底节奏 |
|---|---|---|---|
| `resolveMarketRefreshPlan`（utils/marketRefreshPolicy.js） | WS 已连且订阅交易对数 >0 | 15s，label "下次同步"，reason `websocket_live` | 3s，label "下次轮询"，reason `websocket_without_symbol_subscription` 或 `websocket_offline` |
| `resolveDashboardRefreshPlan`（utils/dashboardRefreshPolicy.js） | WS 已连且价格订阅数 >0 | market 15s / alerts 60s / kline 30s，mode `sync` | 三者均 3s，mode `fallback` |
| 外壳自身（A2） | — | 头部价格每 3s 检查（>3s 未更新则补拉）；未读与健康 30s | 同左 |

### 3. 业务规则与派生逻辑
**连接生命周期**（utils/websocket.js）
1. 引用计数：每次 `initWebSocket` +1；已连接直接复用；进行中的建连 Promise 被并发调用方共享，不并行创建客户端（:108-133）。`closeWebSocket` −1，归零才 `forceCloseWebSocket`（:540-546）。
2. `forceCloseWebSocket`：计数清零、`lifecycleEpoch++`（使在途建连作废）、退订全部、deactivate、清空价格订阅、feature 计数与**所有事件回调**（:548-563）。
3. 建连 15s 安全超时保证 Promise 必定 settle（:169-175）；动态 import SockJS/STOMP 失败视为降级（:247-250）。建连过程中若 epoch 变化或计数归零则放弃（:148-151,180-183）。
4. `onConnect`：置已连、重置重连计数、订阅核心主题 + 重订 ref-count>0 的 feature + 重订所有价格条目，emit `connect`（:194-200,351-413）。
5. `onWebSocketClose`：清空 broker 订阅句柄（价格条目保留回调、句柄置空），`reconnectAttempt = min(8, +1)`；若之前已连接，则把 `client.reconnectDelay` 写回为新的退避值并 emit `disconnect`，由 stompjs 自动重连；若尚未连上则放弃客户端并返回 false（:226-243,314-326）。
6. 退避：`min(30s, 3s × 2^attempt)` + 0~30% 抖动（:13-20）。
7. `onStompError`：emit `error`，deactivate 并丢弃客户端（:205-214）；`onWebSocketError` 仅在未连接时丢弃客户端（:215-225）。
8. 核心主题：`/topic/alerts`、`/topic/alert-brief`、租户/私有版本（profile 有合法正整数 `tenantId`/`userId` 时）、`/user/queue/notifications`、`/topic/system`（:351-401）。按需主题：arbitrage（有租户时用租户目的地）、dq-quarantine、dq-quarantine-incident，ref-count 订阅，归零才退订（:257-279,419-446）。
9. 价格订阅 ref-count：同一 symbol 只有一个 broker 订阅，多个回调共享；返回的句柄 `unsubscribe` 幂等，最后一个回调移除时才退订（:453-484）；`unsubscribeFromPriceUpdate(symbol, cb?)` 不传回调则清空该 symbol（:490-506）。未连接时 `subscribeToPriceUpdate` 返回 `null`（调用方需在连接后重订）（:454-457）。
10. 消息解析失败只记 devError，不中断（:293-295,341-343）；单个回调抛错被隔离（:81-87,334-340）。
11. 事件名别名：`connect|onConnect`、`alert|onAlert` 等均可（:49-74）；`onWebSocketEvent` 返回解绑函数（:513-520）。

**`useWebSocket` 与 store 的映射**（composables/useWebSocket.js）
12. `connect()`：先置 `wsReconnecting=true`，注册一次性监听（connect/disconnect/error/alert/notification/priceUpdate），建连失败则 `wsConnected=false, wsReconnecting=false`（即"降级为 HTTP 轮询"）（:80-98）。
13. 事件 → store：connect → connected=true、reconnecting=false；disconnect → connected=false、reconnecting=true；error → reconnecting=true；alert → `addAlert`；notification → `addNotification`；priceUpdate（有 symbol）→ `updatePrice`（:24-50）。
14. `disconnect()` 解绑并 `closeWebSocket()`、清两个标志（:100-105）；组件卸载只解绑监听不断开（:113-116）。`autoConnect` 参数默认 false，外壳手动调用。

**全局 store `useAppStore`**（stores/index.js:8-180）
15. `updatePrice(symbol, data)`：事件时间取 `timestamp ?? updateTime ?? time`（`parseDateTime`）；若已有事件时间而新数据无时间或更早 → **丢弃**（HTTP 快照不得覆盖更新的推送）；合并保留旧字段；新数据不含 `sourceEventTimes` 键时沿用旧值（列表轮询不抹掉逐源时间）；记录 `eventTime`、`updatedAt=Date.now()`，更新 `lastDataUpdate`；`realtimePrices` 为 shallowRef(Map) + 手动 trigger（:48-70）。
16. `clearPrice(symbol)`：空快照或权限撤销时移除旧报价（:72-75）。
17. `addAlert`：稳定 ID = `id ?? alertId ?? externalAlertId`；重复时若新 `dedupCount` 更小或 `updatedAt` 更早则忽略，否则合并并按 isRead 变化修正未读数，置顶；新告警置顶、上限 50、未读则 +1（:77-110）。
18. `addNotification`：ID = `notificationId ?? idempotencyKey ?? id`，重复忽略；置顶、上限 50、未读 +1（:112-127）。
19. 服务健康聚合与 `setUnreadCount` 校验见 A2 规则 14/18。`isOnline = wsConnected || systemHealth !== 'offline'`（:34）。
20. `useMarketStore`：默认 symbols 6 个、`selectedSymbol='BTC-USDT'`、`klineInterval='1h'`；行情/K 线缓存各上限 200（淘汰最旧 timestamp），`getCachedKlineData` 默认 maxAge 60s（stores/index.js:185-259）。

**实时价格合并到列表**（utils/marketRealtime.js）
21. 归一 symbol：大写、`_`/`/`→`-`、去空白（:7-17）。价格取 `lastPrice ?? price ?? fusedPrice`，支持数字、数字字符串、`[scale, value]` 数组（取第 2 项，兼容 Redis BigDecimal 序列化）、`{value}`/`{amount}`；≤0 或无 symbol 视为无效（:20-66）。`change24h` 只取同名字段，不把 `changePercent` 等短窗口变化冒充 24h（marketRealtime.test.js:39-43）。
22. 合并：仅更新匹配 symbol；列表项时间晚于推送时间则忽略（推送无时间按 0 处理 → 有时间的列表项不被覆盖）；方向 up/down 相对上一次推送价（或列表原价），产生 `priceFlash`；`clearPriceFlashFlags` 清除闪烁（:69-132）。

**数据状态契约**（utils/dataState.js）
23. 七态：loading/success/empty/stale/degraded/error/permission-denied；未知 state 归一为 loading（:6-14,43-55）。
24. `dataStateFromResponse` 优先级：permissionDenied > errorCode > isStale > degraded > 有数据?success:empty；权限拒绝时**清空 data**、`isStale=false`、`retryable=false`（:64-88）。
25. `isPermissionError`：`status` 或 `response.status` 为 401/403（:17-24）。

**响应解包**
26. `parseUnreadCount`（utils/unreadCountResponse.js:8-21）：见 A2；业务码非 200 抛"未读预警数量请求未成功"（带 status），格式不符抛"未读预警数量响应格式无效"。
27. `unwrapNotificationResponse`（utils/notificationResponse.js:8-16）：非对象/数组抛"通知响应格式无效"；`code≠200`（含 204/401/403）抛"通知请求未成功"带 status；否则返回 `data`（允许 null）或原对象（遗留）。再导出 `isNotificationPermissionError`。

**时间与数字口径**
28. `parseDateTime`（utils/datetime.js:17-67）：无时区 ISO/空格分隔字符串一律按 **UTC** 解析；Java LocalDateTime 数组 `[y,M,d,h,m,s,nanos]` 按 UTC（年 <1970 视为无效）；数字 >1e12 视为 ms，>1e9 视为秒，否则按 ms；10-17 位数字字符串按数字处理。
29. 展示一律用浏览器本地时区：`formatDateTime` → `YYYY-MM-DD HH:mm:ss`（可关日期/秒，缺省 `-`）；`formatTimeOnly`；`formatMonthDayTime` → `MM-DD HH:mm`（可带秒）（:70-101）。
30. 数字（utils/formatters.js）：`parseFiniteNumber` 只接受有限数或十进制字符串（null/空串/布尔不是 0，:11-20）；`formatPrice` en-US 千分位、默认 2 位、无效 `--`；`formatVolume` K/M/B 两位；`formatChange` 返回**绝对值**不含 `%`，无效 `'0.00'`（符号与颜色由调用方决定）；`formatNumber` 无效 `--`；`formatInteger` 四舍五入，无效 `'0'`；`normalizeSymbol` 分隔符归一，无分隔时按 USDT/USDC/BUSD/TUSD/DAI/BTC/ETH 后缀拆分，否则原样大写（:29-117）。
31. 降采样 `lttbDownsample`/`downsampleKlines`：长度 ≤ 阈值或阈值 <3 原样返回；保留首尾；K 线以 `close ?? closePrice ?? close_price` 为 y、`openTime` 为 x，默认上限 800 点，返回原始对象（utils/lttb.js）。
32. `renderMarkdown`：markdown-it（禁源码 HTML、linkify、单换行→`<br>`）+ DOMPurify（禁 style/iframe/form/script 标签与 style/on* 属性），外链强制 `target=_blank rel="noopener noreferrer"`（utils/markdown.js）。
33. `normalizeStorageRisk`：level ∈ CRITICAL/WARN/HEALTHY/UNKNOWN（映射中文标签、alert/tag 类型、标题、说明）；UNKNOWN 时 used/total/usageRate 置 null，并按 `reason`（`data-volume-path-missing`/`data-volume-unreadable`）给出具体说明；比率夹在 [0,1]（utils/storageRisk.js）。

**错误上报与日志**
34. `reportFrontendError(scope, error, extra)`：结构化（scope/message/stack/extra/url/userAgent/ts）；签名 = scope|message|stack 第二行，10s 内重复只入缓冲不外发；环形缓冲 50 条（`getRecentErrors`）；下游：存在 `window.Sentry` 则 captureException，配置 `VITE_ERROR_REPORTING_URL` 时 sendBeacon；**默认不外发**（utils/errorReporter.js:15-114）。
35. `devLog` 仅 DEV；`devWarn`/`devError` 生产也输出（通过 `globalThis.console` 绕过 terser drop_console）；`devError` 同时调用 `window.__errorReporter`（若注入）（utils/devLog.js）。注意 `devError` 不进入 `reportFrontendError` 缓冲——两个上报通道并存。

### 4. 界面清单
无独立界面。其状态由 A2 的链路健康、全局横幅、未读铃呈现。

### 5. 状态矩阵
| 状态 | 表现 |
|---|---|
| 无 token | 不建连，emit error → `wsReconnecting=true` 随后 connect() 失败置 false；外壳横幅 fallback |
| 建连中 | `wsReconnecting=true` → 横幅 RECONNECT |
| 已连接 | `wsConnected=true`；横幅只在系统健康降级时出现 |
| 断线自动重连 | disconnect → reconnecting；退避 3s→30s+抖动 |
| STOMP ERROR（鉴权失败/订阅被拒） | 客户端被丢弃且**不再重连**；store 仅收到 error，`wsConnected` 可能仍为 true（见缺陷） |
| 降级 | 各页按刷新策略转 3s 轮询；外壳 3s 头部价格兜底 |
| 数据陈旧 | `updatePrice` 拒绝旧快照；LinkHealth 计算来源年龄 |

### 6. 交互与跨页联动
- 外壳是唯一调用 `connect/disconnect` 的地方；各工作台只注册事件或订阅价格。
- 跨标签失效（A1）通过 `app.unmount()` 触发外壳卸载 → `wsDisconnect()` → 断开连接，再整页跳转。
- 环境变量：`VITE_WS_ENDPOINT`、`VITE_API_BASE_URL`、`VITE_ERROR_REPORTING_URL`。

### 7. 测试揭示的必须行为
- **A-R7-01** 无 token 时立即降级：不创建客户端、触发一次 error、状态为未连接（utils/websocket.test.js:100-111）。 有意变更 → 09 M34：没有令牌时先续签；续签被拒则停在「需要重新登录」、不建连；续签未应答则按断网退避重试。
- **A-R7-02** 建连携带 `Bearer <token>`，端点为同源 `/ws`（utils/websocket.test.js:113-204）。 有意变更 → 09 M69：仍携带 `Bearer <内存令牌>`、仍同源；走 SockJS 端点自带的原生 WebSocket 传输 `/ws/websocket`，不引入 sockjs-client。
- **A-R7-03** 连接即订阅 `/topic/alerts`、`/topic/alert-brief`、`/user/queue/notifications`、`/topic/system`（同上）。 有意变更 → 09 M69：没有「核心主题」：主题由用到它的页面在打开期间订阅（按目的地计数，最后一个离开时退订）；没有消费者的 `/user/queue/notifications` 与 `/topic/system` 不订阅。
- **A-R7-04** 新旧事件名都能收到 connect（同上）。 有意变更 → 09 M69：没有事件名接口；连接状态由 Hub 的状态给出（`useRealtimeStatus`）。
- **A-R7-05** 预警/简报消息解析后分发（同上）。
- **A-R7-06** 通知消息解析后分发（同上）。 有意变更 → 09 M69：不订阅站内通知队列（前端没有消费它的界面）。
- **A-R7-07** `subscribeFeatureTopic('arbitrage')` 后才订阅并分发（同上）。 有意变更 → 09 M64：套利页挂载时订阅公共与租户套利主题、离开时退订，推送只在页面打开期间分发。
- （原 A-R7-08，移入 E 清单「质量隔离台」§7：这是该页面的行为，随页面在 B5 编号并纳入行为门禁）`subscribeFeatureTopic('dq-quarantine')` 后才订阅并分发（同上）。
- **A-R7-09** 关闭时每个订阅句柄恰好退订一次并 deactivate（utils/websocket.test.js:206-216）。 有意变更 → 09 M69：外壳卸载时 Hub 直接关闭连接（连接关闭即结束其上的全部订阅）、取消待定的重连并忽略之后的回调，不逐个退订。
- **A-R7-10** profile 有 tenantId=7、userId=23 时订阅 `/topic/tenant/7/alerts|alert-brief` 与 `/topic/tenant/7/user/23/alerts|alert-brief`，套利 feature 用 `/topic/tenant/7/arbitrage`（utils/websocket.test.js:218-246）。
- **A-R7-11** store：更新价格写 `updatedAt` 与 `lastDataUpdate`（stores/index.test.js:56-113）。 有意变更 → 09 M35：推送进入按 Hub 各一个的外部报价仓、按动画帧合批；REST 快照只在查询缓存，显示两者中较新的一个；没有全局 `lastDataUpdate`，最近消息时间由 Hub 给出。
- **A-R7-12** store：同价但更新的信任状态与来源时间被接受（同上）。
- **A-R7-13** store：列表快照缺 `sourceEventTimes`/`sourcePrices` 时保留旧值（同上）。 有意变更 → 09 M35：推送与 REST 快照分开存放、不逐字段合并，显示较新的完整快照。
- **A-R7-14** store：预警重放/升级下未读数与严重级稳定，通知按 ID 去重但保留不同升级，最新置顶，上限 50（stores/index.test.js:115-152）。 有意变更 → 09 M56：前端不累计预警与通知；预警页把推送按预警去重后以提示条报告新预警数，点刷新读第 1 页；未读数始终取后端计数。
- **A-R7-15** store：健康聚合不受 WS 影响（stores/index.test.js:161-172）。
- **A-R7-16** store：非法未读数拒绝且不改状态（stores/index.test.js:186-194）。
- **A-R7-17** store：`isOnline` 仅在 WS 断且 offline 时为 false（stores/index.test.js:196-213）。 有意变更 → 09 M42：没有 `isOnline` 合成值；实时链路状态与服务状态分开呈现。
- **A-R7-18** 行情 store 缓存 maxAge（stores/index.test.js:216-285）。 有意变更 → 09 M69：不另设行情缓存仓；REST 快照由 TanStack Query 缓存，各区块按自己的刷新间隔重读。
- **A-R7-19** 实时价格：标量与 Redis BigDecimal 数组形态都能归一（utils/marketRealtime.test.js）。
- **A-R7-20** 实时价格：不把 changePercent 当 24h（同上）。
- **A-R7-21** 实时价格：已有观测快照时忽略更早或无时间的推送（同上）。
- **A-R7-22** 实时价格：未知 symbol 不改列表（同上）。
- **A-R7-23** 实时价格：闪烁可清除（同上）。 有意变更 → 09 M39：不做价格闪烁与数字动画，推送到达后的下一帧直接显示新值。
- **A-R7-24** 刷新策略：行情（utils/marketRefreshPolicy.test.js）。 有意变更 → 09 M43：有推送时列表 15 秒一读、没有推送时 5 秒，K 线 30 秒；不按订阅的交易对数分支。
- **A-R7-25** 刷新策略：运行总览（utils/dashboardRefreshPolicy.test.js）。 有意变更 → 09 M39：断线不改变节奏——监测 10 秒，预警、趋势与 K 线 30 秒，报价靠推送并以 5 秒 REST 兜底。
- **A-R7-26** dataState 优先级、权限拒绝清空内容、degraded 与 empty 区分（utils/dataState.test.js）。 有意变更 → 09 M69：没有七态 dataState；读取以 `viewOf` 表达：无权读取时丢弃数据，读取失败时保留上次数据并标失败；空与失败由各页分别呈现。
- **A-R7-27** 通知解包拒绝 204/401/403/500 与畸形值（utils/notificationResponse.test.js）。
- **A-R7-28** 未读解包拒绝 204/401/403/500 与畸形值（utils/unreadCountResponse.test.js）。
- **A-R7-29** 时间：无时区字符串、空格分隔按 UTC；epoch 兼容（utils/datetime.test.js）。
- **A-R7-30** 时间：LocalDateTime 数组按 UTC（同上）。 有意变更 → 09 M69：后端以文本序列化 LocalDateTime（`write-dates-as-timestamps: false`），前端只读文本与 epoch，数组不当作时间。
- **A-R7-31** 格式化（utils/formatters.test.js）。
- **A-R7-32** LTTB 降采样（utils/lttb.test.js）。 有意变更 → 09 M69：不做 LTTB；时间序列交给 Lightweight Charts，每秒保留一个点，点数由接口的条数与时间窗决定。
- **A-R7-33** Markdown XSS 消毒与外链（utils/markdown.test.js）。
- （原 A-R7-34，移入 E 清单「存储治理」§7：这是该页面的行为，随页面在 B5 编号并纳入行为门禁）存储风险归一（utils/storageRisk.test.js）。
- **A-R7-35** 错误上报去重/缓冲上限 50/不同 scope 分别上报（utils/errorReporter.test.js）。
- **A-R7-36** e2e：完全无后端时 SockJS/STOMP 被桩替换仍能渲染外壳（tests/e2e/auth-and-preference.spec.js:60-90,146-170）。

### 8. Vue 实现中的缺陷与坏味道
1. **`subscribeFeatureTopic` 从未被调用**（全仓仅定义与测试使用，utils/websocket.js:419-427）：套利工作台的 `onArbitrage`、DQ 隔离台的 `onDqQuarantine`/`onDqIncident` 监听永远收不到推送，这两个工作台实际只靠 HTTP 轮询，却展示依赖 WS 连接状态的 UI（ArbitrageWorkbenchWorkspace.vue:387,660-662；DqQuarantineWorkbenchWorkspace.vue:925,1505-1508）。`releaseFeatureTopic` 同样无调用。
2. **重连沿用旧 token**：`connectHeaders` 在客户端构造时固化（utils/websocket.js:187），stompjs 自动重连会继续使用该 token；access token 过期（默认 24h）或已吊销后重连 CONNECT 被拒 → `onStompError` 丢弃客户端且**永不重试**（:205-214），store 只收到 `error`（reconnecting=true）而 `wsConnected` 不会被置 false（无 `disconnect` 事件）——横幅/链路健康卡在"重连中"，直到整页刷新。
3. 订阅目的地由 localStorage profile 的 `tenantId/userId` 拼接，而后端按 JWT claim 校验；两者不一致（如租户变更、profile 被篡改/过期）会让 SUBSCRIBE 被拒并拆毁整条连接（utils/websocket.js:300-312 vs WebSocketConfig.java:144-153,205-213）。
4. 套利 feature 在有租户时**只**订阅租户主题，而独立套利作业事件（Kafka）若无 tenantId 只发往公共 `/topic/arbitrage`（WebSocketPushService.java:202-208；KafkaConsumerService.java:131）——即使修复缺陷 1 也会漏收公共事件（待确认作业是否填充 tenantId）。同理核心预警同时订阅公共与租户主题，依赖 `addAlert` 去重。
5. `/topic/system` 只在 DEV 打日志；`/user/queue/notifications` 写入 store 后无人渲染；按交易对细分的 `alerts/{symbol}`、`arbitrage/{symbol}`、`dq-quarantine/{symbol}` 均未利用。
6. 每条价格推送被写入 store 两次：全局 `priceUpdate` → useWebSocket `updatePrice`，以及外壳订阅回调再 `updatePrice`（composables/useWebSocket.js:46-50；AppLayoutWorkspace.vue:394-398）。
7. `forceCloseWebSocket` 清空**所有**事件回调（utils/websocket.js:560-562），已挂载工作台注册的监听在一次强制关闭后静默失效，必须重新挂载。
8. `useWebSocket.connect()` 先把 reconnecting 置 true（:82），而初次建连失败（无 token）时 `emit('error')` 也置 true，再由 connect 结果覆盖为 false——状态抖动。
9. 两套错误通道（`reportFrontendError` 缓冲 + `window.__errorReporter`）并存且互不汇总（utils/errorReporter.js、utils/devLog.js）。
10. `formatChange` 对无效值返回 `'0.00'`、`formatInteger` 返回 `'0'`，会把"未知"显示成"零"（与 `parseFiniteNumber` 的"null 不是 0"原则相悖）（utils/formatters.js:58-88）。
11. `marketStore` 的 `marketDataCache`/`klineDataCache` 与 `symbols` 默认列表与 SymbolSelector 默认列表重复定义（stores/index.js:186；components/SymbolSelector.vue:37-40）。

### 9. 重设计机会（建议）
1. 建议：把连接状态建模为显式状态机（idle/connecting/live/reconnecting/degraded/failed），并在 token 续签后以新 token 重建连接。
2. 建议：订阅目的地由服务端下发（或从 `/auth/me` 的 tenantId/userId 计算并与 JWT 同源），避免本地拼接越权导致整连接被拆。
3. 建议：按工作台声明式订阅（进入页面自动订阅 feature 主题、离开释放），并在 UI 上区分"推送中"与"轮询中"。
4. 建议：统一前端可观测性入口（一个上报通道 + 可选"最近错误"面板，缓冲已存在）。
5. 建议：利用按交易对细分的主题减少无关推送。

## A4 设置（/settings，route name `Settings`）

### 1. 定位
集中放置浏览器级外观偏好与面向管理/运维的只读系统信息：所有用户可改主题；`ROLE_ADMIN` 可查看 AI/模型配置状态；`ROLE_ADMIN|ROLE_OPS` 可查看外部系统控制台目录。路由无 `meta.roles`（任何已认证用户可进入），`meta.navigation='footer'` 不进主菜单，只能从侧栏账户菜单"系统与设置"进入（router/index.js:47-52；AppLayoutWorkspace.vue:124,540-543）。面板显隐依据**当前服务端身份**（`fetchMe`），不使用本地缓存 profile（SettingsWorkspace.vue:37-52）；后端同样强制：`/api/admin/settings/**` 仅 ADMIN，`/api/admin/system/consoles` ADMIN|OPS（SecurityConfig.java:89-90；AiConfigurationController `@PreAuthorize("hasRole('ADMIN')")`；SystemConsoleController `@PreAuthorize("hasAnyRole('ADMIN','OPS')")`）。

用户交易对偏好 API（`src/api/userPreference.js`）虽归属本范围，但**设置页并不使用它**；其消费者是 `SymbolSelector`（A2 规则 31）与行情页自选弹窗（features/market/composables/useMarketWorkspace.js:407-537，详见行情域清单）。

### 2. 数据来源
| 调用 | METHOD 路径 | 关键参数 | 触发时机 | 刷新/轮询策略 | 响应中被使用的字段 |
|---|---|---|---|---|---|
| `fetchMe` | GET `/api/auth/me` | — | 设置页挂载（SettingsWorkspace.vue:38-52） | 一次 | `roles` 是否含 `ROLE_ADMIN`/`ROLE_OPS` |
| `getAiConfiguration` | GET `/api/admin/settings/ai` | `errorFeedback:'inline'` | 面板挂载 + "刷新状态"（AiConfigurationPanel.vue:62-82） | 手动 | 见规则 3；**后端返回裸对象，无 ApiResponse 信封**，且带 `Cache-Control: no-store`；sidecar 关闭 → HTTP 503 `{code,reason:'SIDECAR_DISABLED'}`，读取失败 → 502 `CONFIGURATION_UNAVAILABLE`（后端 AiConfigurationController.java） |
| `getSystemConsoles` | GET `/api/admin/system/consoles` | inline | 面板挂载 + "刷新目录"（SystemConsolesPanel.vue:57-77） | 手动 | 见规则 6；**裸数组**，固定 flink/grafana/prometheus 三项，URL 来自环境变量 `SYSTEM_CONSOLE_*_URL`，仅 Flink 有服务端作业状态探测（后端 SystemConsoleController.java） |
| `getUserSymbolPreferences` | GET `/api/user/symbols` | 无 inline（失败会弹全局 toast） | SymbolSelector 挂载、行情页 | — | `selectedSymbols`（必需，非空字符串数组）；后端视图另含 `availableSymbols`、`maxSelectable`（contracts/userPreference.js:1-6；tests/e2e/auth-and-preference.spec.js:198-209） |
| `updateUserSymbolPreferences` | PUT `/api/user/symbols` | body `{symbols: string[]}`；发送前校验每项为非空字符串（api/userPreference.js:42-50,67-75） | 行情页保存自选 | — | 响应仅 `{selectedSymbols}`（后端 UserPreferenceController.java:47-63）；后端 `@NotEmpty`，空数组 → 400 |
| `addCustomUserSymbolPreference` | POST `/api/user/preferences/symbols/custom` | `{symbol, quoteCurrency}`，二者都需非空（api/userPreference.js:81-98） | 行情页"自动校验并添加" | — | `selectedSymbols`（必需）、`addedSymbol`、`maxSelectable`；非法交易对 → 400 业务错误 |
| `getUserSupportedQuoteCurrencies` | GET `/api/user/preferences/symbols/quote-currencies` | — | 行情页 | — | 数组，每项 `quoteCurrency` 非空字符串，可有 `symbolCount`（api/userPreference.js:24-39；contracts/userPreference.js:8） |

实时：无。

### 3. 业务规则与派生逻辑
1. 主题偏好：见 A2 规则 32-35；设置页标注"本浏览器偏好 / 立即应用于全部页面，不影响其他设备或用户账户"；存储失败时显示 `role=status` 提示"浏览器无法保存偏好，当前主题仅在本次会话生效。"（SettingsWorkspace.vue:3-18）。
2. 面板门控：`isAdmin = roles.includes('ROLE_ADMIN')`；`canReadConsoles = isAdmin || roles.includes('ROLE_OPS')`；`fetchMe` 失败两者都为 false（静默隐藏）（:38-51）。注意这里是**精确字符串匹配**，不像 `canAccessRouteMeta` 那样补 `ROLE_` 前缀（与 router/routeAccess.js:1-16 口径不同）。
3. AI 配置契约 `parseAiConfiguration`（api/aiConfiguration.js:4-48）——白名单解析，任何不一致都抛"AI 配置状态格式无效"而**不是**降级成"未配置"：
   - `configurationSource === 'PROCESS_SETTINGS'`；`connectivity` 与 `evidenceValidation` 必须为 `'NOT_TESTED'`；
   - `forcedOff`、`canAttemptLlm` 为布尔；`timeoutSeconds` 整数 1-300；`maxRetries` 整数 0-10；
   - `providers` 恰好 2 项且顺序为 `primary`、`secondary`；每项 `hasEndpoint/hasModel/hasKey/configured` 为布尔且 `configured === hasEndpoint && hasModel && hasKey`；
   - `canAttemptLlm === !forcedOff && 任一 provider.configured`；
   - 只输出白名单字段（未知/密钥字段被剥离，aiConfiguration.test.js:23-30）。
4. AI 状态主文案优先级：`forcedOff` → "环境强制禁用模型调用"；否则 `canAttemptLlm` → "配置齐备，尚未验证连接"；否则 "模型配置不完整"（AiConfigurationPanel.vue:10-18）。固定展示"配置来源：进程启动配置 · 只读"、"连接验证：未验证"、"证据能力验证：未验证"、超时 N 秒、最多重试 N 次；两个 provider（主模型/备用模型）各列接口地址/模型标识/访问密钥 "已配置|未配置"；脚注"刷新只读取配置，不调用模型；配置齐备不代表服务可用或结论已通过证据验证。"（:19-49）。
5. AI 失败：401/403 → "无权读取模型配置，请重新确认账户权限。"；其他（含 502/503 与契约无效）→ "配置状态暂不可用，请稍后刷新；当前无法判断模型配置。"（:70-77）。每次刷新先清空旧快照与错误（:65-66），失败时**不残留**旧数据。
6. 控制台目录契约 `parseSystemConsoles`（api/systemConsoles.js:3-72）——任何偏差抛"控制台目录格式无效"：
   - 恰好 3 项且顺序 `flink`、`grafana`、`prometheus`，`name` 非空；
   - `linkState ∈ {CONFIGURED, NOT_CONFIGURED, INVALID_CONFIGURATION}`；仅 CONFIGURED 时接受 `consoleUrl`，且必须是 http/https、不含用户名/密码/查询串/片段；非 CONFIGURED 时 `consoleUrl` 必须为空；
   - `accessRoles` 恰好为 `ROLE_ADMIN`、`ROLE_OPS` 两项；
   - flink：`checkScope='REQUIRED_FLINK_JOBS'`，`checkedAt` 为正安全整数且不超过 `Date.now()+60s`，`status ∈ {RUNNING, STARTING, FAILED, STOPPED, DEGRADED, DISCONNECTED, ERROR, UNKNOWN}`；
   - grafana/prometheus：必须 `status='UNKNOWN'`、`checkScope='NOT_CHECKED'`、`checkedAt` 为空、`reason='NO_PROBE'`（不接受伪造健康）。
7. 控制台展示：每行 名称 + 范围说明（NOT_CHECKED → "未接入健康探针"，否则 "必需 Flink 作业检查"）；状态标签映射 RUNNING "必需作业运行中"/STARTING "启动中"/FAILED "作业失败"/STOPPED "已停止"/DEGRADED "部分降级"/DISCONNECTED "连接失败"/ERROR "检查失败"/UNKNOWN "未确认"；有 `checkedAt` 显示本地化时间（`<time datetime=ISO>`）；有 URL 显示"打开控制台 ↗"（新标签、`rel="noopener noreferrer"`、aria-label "打开 X（新标签页）"），否则 "入口配置无效"/"入口未配置"；脚注"外部控制台使用独立权限；入口可打开不代表服务健康。"（SystemConsolesPanel.vue:9-36,46-55）。
8. 控制台失败：401/403 → "无权读取系统目录，请确认账户权限。"；其他 → "系统目录暂不可用，请稍后刷新。"；刷新先清空旧条目（:59-72）。
9. 两个面板：加载中忽略重复刷新；卸载后迟到结果丢弃；`aria-busy` 反映加载（AiConfigurationPanel.vue:2,62-85；SystemConsolesPanel.vue:2,57-80）。
10. 用户偏好解包（api/userPreference.js:4-40）：带 `code` 且 ≠200（含 204/401/403/500）抛"用户偏好请求未成功"并附 `status`；接受裸对象或 `{code:200,data}` 信封；`selectedSymbols` 缺失/含空串 → "用户交易对偏好响应格式无效"；计价货币项缺 `quoteCurrency` → "计价货币响应格式无效"；写入前参数非法直接同步抛错且不发请求（"用户交易对偏好请求格式无效"/"自定义交易对请求格式无效"）。

### 4. 界面清单
- 区块（上→下，PageShell 标题"系统与设置"）：
  1. **外观**（全员）：标题 + "本浏览器偏好"范围标签；行"界面主题"+ 说明 + ThemeSwitcher 下拉（跟随系统/浅色/深色，当前项标"当前"）；条件存储失败提示。
  2. **AI 与模型**（仅 ADMIN）：标题 + "刷新状态"按钮；状态行（主文案）→ 5 项定义列表 → 主/备模型配置项 → 脚注。
  3. **系统控制台**（ADMIN|OPS）：标题 + "刷新目录"按钮；3 行目录（名称/范围、状态/检查时间、入口链接或缺失说明）；脚注。≤640px 每行单列。
- 表格/表单/弹窗：无。
- 操作：主题选择（即时生效、持久化本地）；两个"刷新"按钮（只读，无二次确认；失败以 `role=alert` 页内文案反馈，不弹 toast）。

### 5. 状态矩阵
| 状态 | 外观 | AI 面板 | 控制台面板 |
|---|---|---|---|
| 加载 | — | "正在读取配置状态…"（role=status），按钮 loading | "正在读取控制台目录…" |
| 空 | — | 不适用（契约要求完整） | 不适用（固定 3 项） |
| 错误（可重试） | 存储失败提示 | 通用不可用文案，可点刷新 | 通用不可用文案，可点刷新 |
| 权限不足 | — | 面板不渲染（身份判定）；服务端 401/403 → "无权读取…"且清空旧数据 | 同左 |
| 身份获取失败 | — | 面板隐藏，无提示 | 面板隐藏，无提示 |
| 数据陈旧 | — | 明示"未验证" | Flink `checkedAt` 时间戳；其余明示未探测 |
| 实时断开 / 部分失败 | 不适用 | 不适用 | Flink 探测失败时后端返回 UNKNOWN + `CHECK_FAILED`，其余项仍可读 |

### 6. 交互与跨页联动
- 入口：侧栏账户菜单 → `/settings`；无 URL query。
- 外链：控制台在新标签打开。
- 本地持久化：`crypto-guard-theme`。
- 主题变化即时影响全局（含 ECharts 主题名注入）。

### 7. 测试揭示的必须行为
- **A-T7-01** AI 面板仅对服务端身份 ROLE_ADMIN 可见（features/settings/SettingsWorkspace.test.js:14-28）。
- **A-T7-02** 控制台面板对 ADMIN 与 OPS 可见、USER 不可见（同上）。
- **A-T7-03** 外观区始终有主题控件与"本浏览器偏好"（SettingsWorkspace.test.js:29-43）。
- **A-T7-04** 存储失败提示只在失败时出现并可消失（同上）。
- **A-T7-05** AI 面板披露"环境强制禁用"与"未验证"（features/settings/AiConfigurationPanel.test.js:63-79）。
- **A-T7-06** AI 面板 403 刷新后清除旧状态并显示"无权读取"；成功刷新后错误消失（同上）。
- **A-T7-07** AI 读取失败不得显示为"模型配置不完整"，而应显示"当前无法判断"（AiConfigurationPanel.test.js:80-86）。
- **A-T7-08** 控制台只对已配置链接渲染受保护的新标签链接，未探测项显示"未接入健康探针"（features/settings/SystemConsolesPanel.test.js）。
- **A-T7-09** 控制台 403 刷新清空链接并显示"无权读取"，恢复后重现（同上）。
- **A-T7-10** AI 契约：保留强制禁用、剥离未知秘密字段（api/aiConfiguration.test.js）。
- **A-T7-11** AI 契约：各类不一致输入全部抛错（同上）。
- **A-T7-12** AI 契约：请求为 GET `/admin/settings/ai` + inline（同上）。 有意变更 → 09 M69：请求为 GET `/admin/settings/ai`（裸 JSON）；请求层没有 inline 之分、从不弹提示，失败只在面板内说明。
- **A-T7-13** 控制台契约：结构偏差抛错（api/systemConsoles.test.js）。
- **A-T7-14** 控制台契约：未探测服务不得带健康状态或检查时间（同上）。
- **A-T7-15** 控制台契约：未配置链接保持 null（同上）。
- **A-T7-16** 控制台契约：请求为 GET `/admin/system/consoles` + inline（同上）。 有意变更 → 09 M69：请求为 GET `/admin/system/consoles`（裸 JSON）；请求层没有 inline 之分、从不弹提示，失败只在面板内说明。
- **A-T7-17** 偏好 API：业务码 401/403/204/500 必须 reject 并带 status（api/userPreference.test.js；api/userPreferenceResponse.test.js）。
- **A-T7-18** 偏好 API：裸对象与信封都支持（同上）。 有意变更 → 09 M69：每个端点声明自己的响应形态（信封或裸 JSON）并按声明解包；偏好接口只接受后端实际返回的信封。
- **A-T7-19** 偏好 API：读写路径与 body 形状（同上）。
- **A-T7-20** 偏好 API：畸形响应与非法入参在请求前抛错（同上）。 有意变更 → 09 M69：缺少 `selectedSymbols` 列表的答复整体判为失败，列表中读不出的项丢弃；写入的交易对只来自界面上的选择与后端校验过的代码，不另做请求前校验。
- **A-T7-21** e2e：自选保存后刷新页面仍保留选择（tests/e2e/auth-and-preference.spec.js:357-434）。
- **A-T7-22** e2e：自定义 `DOGEUSDT`→`DOGE-USDT`、`ETHBTC`→`ETH-BTC` 自动校验添加并勾选（同上）。 有意变更 → 09 M47：按代码加入由后端校验并立即关注；对话框内是草稿，保存时整表写回，取消时写回打开时的列表。
- **A-T7-23** e2e：从设置页切换深色主题后 `<html data-theme="dark">` 且菜单关闭（tests/e2e/frontend-shell-audit.spec.js:181-187）。 有意变更 → 09 M69：设置页以单选组即时切换主题（没有需要关闭的下拉菜单）；从命令面板切换主题后面板关闭。

### 8. Vue 实现中的缺陷与坏味道
1. 设置页角色判断用精确字符串 `roles.includes('ROLE_ADMIN')`，与全局 `canAccessRouteMeta` 的归一规则不一致（SettingsWorkspace.vue:43-44 vs router/routeAccess.js:1-7）；后端 /auth/me 已归一，当前无实际差异，但存在两套口径。
2. `fetchMe` 失败时管理员面板静默消失，没有"无法确认身份"提示（SettingsWorkspace.vue:46-50）。
3. 用户偏好 API 未使用 `errorFeedback:'inline'`：每个 SymbolSelector 挂载失败都会弹全局 toast，同时组件又内部降级为默认列表（api/userPreference.js:47-50；components/SymbolSelector.vue:84-87）。
4. 前端 `assertSymbols` 允许空数组，而后端 `@NotEmpty` 拒绝（api/userPreference.js:42-50 vs UserSymbolPreferenceUpdateRequest）。
5. 控制台 Flink `checkedAt` 校验以浏览器时钟 +60s 为上限，客户端时钟偏慢超过 60s 会导致**整个目录**被判为格式无效（api/systemConsoles.js:42）。〔审校修正〕
6. "用户偏好"在概念上属于设置，却只在行情页弹窗中可编辑，设置页没有入口。
7. `tests/unit/api-contract.test.js` 的用户偏好 schema 使用 `symbols` 字段、登录 `roles:['ADMIN']` 无前缀，与真实契约（`selectedSymbols`、`ROLE_*`）不符，且只校验手写 mock，属无效保护（tests/unit/api-contract.test.js:105-114,234-241）。

### 9. 重设计机会（建议）
1. 建议：在设置中加入"自选交易对"管理（复用同一 API），行情页弹窗作为快捷入口。
2. 建议：增加"账户"分区（用户名、显示名、角色、租户、会话/登出所有设备），把散落在侧栏的身份信息集中。
3. 建议：身份获取失败时显示可重试的提示，而非静默隐藏管理分区。
4. 建议：AI 与控制台面板显示"上次读取时间"，便于判断信息新鲜度。
5. 建议：主题设置可提供即时预览与跨标签同步。

---

## 附：tests/unit 中的平台级工程约束（新实现需等价满足的非功能契约）
- 所有原生表格滚动区域可键盘到达；不在非交互元素上绑定点击或 `role=button`；选择器/开关/进度/数字输入必须有显式可访问名称（tests/unit/design-hygiene.test.js:111-137）。
- `!important` 仅限全局 reduced-motion 覆盖；响应式断点只允许 640/768/1024/1280，栅格间距只允许 16/24（:139-178）。
- 界面不使用 emoji 作图标；动画/过渡时长必须走 token；生产源码不得出现颜色字面量（hex/rgb），核心外壳表面禁用装饰性渐变与 hover 上浮（:180-241,441-447）。
- 实时通道语义必须由共享状态组件表达（链路健康、预警统计条、DQ 台都用 RealtimeStatusCard；横幅保留 OFFLINE/POLLING 语义）（:243-256）。
- 字体自托管，不请求 Google Fonts（:216-225）；亮/暗各一套图表主题且从 CSS token 生成（:449-456）；数字等宽 `tabular-nums` 集中在全局样式（:322-334）。
- 外壳必须挂载全局实时横幅（:403-425）。
- 生产源码不得直接调用 `console.*`，基础设施日志统一经 devLog（tests/unit/frontend-build-hygiene.test.js:49-157）；Element Plus 按需引入、favicon 可用（:17-35）。
- `tests/unit/api-contract.test.js` 只验证手写 mock 与本地 schema，不构成真实契约（见 A4 缺陷 7）。

---

## 覆盖自检

**前端源码（crypto-frontend/src，全部完整阅读）**
- 认证会话：api/auth.js、utils/request.js、utils/refreshBackoff.js、views/Login.vue（脚本与模板全读；样式段只核对了媒体查询）、views/Register.vue（同上）、views/NotFound.vue、views/Layout.vue、views/Settings.vue、router/index.js、router/routeAccess.js、main.js、App.vue、contracts/auth.js、contracts/http.js、api-auth.d.ts、request-config.d.ts。
- 应用外壳：features/layout/AppLayoutWorkspace.vue（模板+脚本全读；样式段读到 760 行并核对其余媒体查询）、components/layout/PageShell.vue（脚本与模板；样式核对动画/媒体查询）、GlobalRealtimeBanner.vue、LinkHealthIndicator.vue、ThemeSwitcher.vue、index.js、components/LoadErrorPlaceholder.vue、ProvenanceBadge.vue（脚本+模板）、RealtimeStatusCard.vue（脚本+模板）、SymbolSelector.vue、composables/useTheme.js、assets/styles/tokens.css（按语义段落）、global.css（按选择器目录）、chartTheme.js。
- 实时与全局状态：utils/websocket.js、composables/useWebSocket.js、stores/index.js、utils/marketRealtime.js、dashboardRefreshPolicy.js、marketRefreshPolicy.js、dataState.js、notificationResponse.js、unreadCountResponse.js、errorReporter.js、devLog.js、datetime.js、formatters.js、lttb.js、markdown.js、storageRisk.js。
- 设置：features/settings/SettingsWorkspace.vue、AiConfigurationPanel.vue、SystemConsolesPanel.vue、api/aiConfiguration.js、api/systemConsoles.js、api/userPreference.js、contracts/userPreference.js。
- 为核实调用关系额外 grep：api/alert.js（getUnreadCount）、api/monitor.js（getDataFlowOverview/getSourceHealth）、api/market.js（getMarketPrice）、features/market/composables/useMarketWorkspace.js（pageRefresh、偏好 API）、features/arbitrage/ArbitrageWorkbenchWorkspace.vue、features/dq/DqQuarantineWorkbenchWorkspace.vue、features/alerts/AlertsWorkspace.vue、features/dashboard/composables/useDashboardWorkspace.js 中的 WebSocket 用法。

**测试（全部阅读）**
- 单测：api/auth.test.js、utils/request.refresh.test.js、utils/request.session.test.js、utils/refreshBackoff.test.js、router/index.test.js、views/Login.test.js、views/Register.test.js、views/Layout.test.js、components/layout/GlobalRealtimeBanner.test.js、components/layout/LinkHealthIndicator.test.js、components/LoadErrorPlaceholder.test.js、ProvenanceBadge.test.js、RealtimeStatusCard.test.js、SymbolSelector.test.js、composables/useTheme.test.js、utils/websocket.test.js、stores/index.test.js、utils/marketRealtime.test.js、dashboardRefreshPolicy.test.js、marketRefreshPolicy.test.js、dataState.test.js、notificationResponse.test.js、unreadCountResponse.test.js、errorReporter.test.js、datetime.test.js、formatters.test.js、lttb.test.js、markdown.test.js、storageRisk.test.js、features/settings/SettingsWorkspace.test.js、AiConfigurationPanel.test.js、SystemConsolesPanel.test.js、api/aiConfiguration.test.js、api/systemConsoles.test.js、api/userPreference.test.js、api/userPreferenceResponse.test.js（后几项 util/API 测试按用例清单与断言阅读）。
- tests/unit/api-contract.test.js、design-hygiene.test.js、frontend-build-hygiene.test.js。
- e2e：tests/e2e/auth-and-preference.spec.js、frontend-shell-audit.spec.js、accessibility.spec.js、support/backend-free-browser.js、support/accessibility.js（扫读）。

**后端（crypto-api-service，用于核实）**
- controller/AuthController.java、config/SecurityConfig.java、security/JwtAuthenticationFilter.java、service/AuthService.java（login/refresh/logout/currentUser/角色归一段）、dto/auth/*（AuthTokenResponse、AuthUserProfile、LoginRequest、RegisterRequest）、config/GlobalExceptionHandler.java（相关处理器）、application*.yml（JWT TTL、cookie secure）。
- config/WebSocketConfig.java、websocket/WebSocketPushService.java（全文）；生产者：listener/RedisMessageListener.java、service/AlertNotificationDispatcher.java、KafkaConsumerService.java、DqIncidentStateSubmitter.java、AlertBriefService.java（调用点）；crypto-collector FusionPriceEngine.java（价格载荷字段）。
- controller/AiConfigurationController.java、SystemConsoleController.java、UserPreferenceController.java、UserSymbolController.java（映射）、dto/UserSymbolPreferenceUpdateRequest.java、UserCustomSymbolRequest.java。

**未读/未深读及理由**
- 各 .vue 的 `<style>` 段：按模板铁律 3 不复述 CSS，只核对了媒体查询、reduced-motion 与 token 语义层级。
- tests/e2e/support/visual-regression.js：视觉快照工具，与业务契约无关。
- `features/copilot/*`、`features/market/*` 等其他域文件仅为核实与外壳/实时层的接口而 grep，不在本范围（由其他清单覆盖）。
- 待确认项：①部署中 `VITE_API_BASE_URL` 是否会跨域/改前缀（影响 refresh Cookie `Path=/api/auth` 回送）；②`crypto:price` 中 `symbol` 是否恒为 `BASE-QUOTE` 格式（FusionPriceEngine 写入 `stdSymbol` 同值，推测为标准格式）；③独立套利作业事件是否填充 `tenantId`；④`/topic/market|dq|notification|heartbeat|public/**` 在后端是否仍有生产者（未检出）。


## 2026-12-07 变更记录

| 原行为 | 新行为 | 原因与依据 |
|---|---|---|
| 桌面侧栏的页链接、组间距和设置区较高 | 收紧桌面间距，常见笔记本尺寸下主导航完整可见，矮屏仍可滚动 | 2026-12-07 浏览器标记 1–4 |
