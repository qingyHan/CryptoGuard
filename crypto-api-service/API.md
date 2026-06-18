# CryptoGuard API 参考（前后端交互核心文档）

> 本文件是 **crypto-api-service** 对外 HTTP / WebSocket 接口的权威说明，作为前后端联调与开发的核心参考。
> 端点清单直接对应 `src/main/java/com/crypto/api/controller/*` 中的实际映射，改接口时请同步更新本文件。

---

## 0. 接口风格与版本策略（重要）

- **统一无版本号**：所有业务接口都是 `/api/{resource}` 形态，**不存在 `/api/v1`、`/api/v2` 等版本前缀**。
  历史上的 v1/v2 路径已彻底移除，前端只调用无版本路径。
- 这条约束由守卫测试固化：[`NoVersionedApiPathsTest`](src/test/java/com/crypto/api/config/NoVersionedApiPathsTest.java)
  会扫描主源码，一旦出现 `"/api/vN/..."` 路由字面量即 CI 失败。**新增接口不要再带版本号。**
- 接口演进采用"单一演进资源"策略：在同一 `/api/{resource}` 上向后兼容地扩展字段/查询参数，
  破坏性变更通过弃用流程（见 §6）平滑迁移，而不是另起一个版本前缀。

## 1. 基础约定

| 项 | 约定 |
|---|---|
| Base URL（开发） | 前端经 Vite 代理 `'/api' → http://127.0.0.1:18080`；容器内经 nginx 反代 |
| 内容类型 | `application/json;charset=UTF-8` |
| 鉴权 | `Authorization: Bearer <accessToken>`（除登录/注册/刷新/公开行情外都需要） |
| 时间 | 一律 UTC ISO-8601 字符串 |
| 实时通道 | STOMP over SockJS，端点 `/ws`（见 §5） |

### 统一响应包络 `ApiResponse<T>`

所有 REST 接口返回统一结构（[`dto/ApiResponse.java`](src/main/java/com/crypto/api/dto/ApiResponse.java)）：

```json
{
  "code": 0,
  "message": "success",
  "data": { },
  "timestamp": "2026-06-10T08:00:00Z",
  "traceId": "..."
}
```

- `code`：`0` 表示成功；非 0 为业务错误码（见下）。
- `data`：业务负载，可能是对象、数组或 `null`。
- `source` / `fallbackReason`：可选跨运行时审计字段；仅 Java-fallback legacy 路由返回，普通响应省略。
- 工厂方法：`ApiResponse.success(data)` / `ApiResponse.error(code, message)`。

### 业务错误码 `BizCode`（[`exception/BizCode.java`](src/main/java/com/crypto/api/exception/BizCode.java)）

| 段 | 含义 | 示例 |
|---|---|---|
| 1xxxx | 通用 | `10001` 参数非法、`10002` 资源不存在、`10004` 服务不可用 |
| 2xxxx | 认证/授权 | `20001` 未认证、`20002` 无权限 |
| 3xxxx | 资源/交易对 | `30001` 交易对不存在、`30002` 已存在 |
| 4xxxx | 回测/策略 | `40001` 回测参数非法、`40002` 运行不存在、`40003` 无权访问 |
| 5xxxx | 采集/Flink | `50001` 采集器不可用、`50002` Flink 不可用 |

HTTP 状态码与 `BizCode.httpStatus` 对齐（如 `20001 → 401`、`30001 → 404`）。

## 2. 认证流程

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/auth/login` | 登录，返回 `accessToken` + `refreshToken` |
| POST | `/api/auth/register` | 注册 |
| POST | `/api/auth/refresh` | 用 `refreshToken` 续签（**刷新令牌轮换**：旧 refresh 失效） |
| POST | `/api/auth/logout` | 注销 |
| GET | `/api/auth/me` | 当前登录用户信息 |

前端令牌模型：`accessToken` 仅存内存（抗 XSS），`refreshToken` 存 `localStorage` 以支持刷新页面后静默续签。
连接 WebSocket 前需确保 accessToken 就绪（`ensureAccessToken()`）。

### 2.1 安全前提与约束（务必遵守）

- **CSRF 关闭的前提**：`SecurityConfig` 关闭了 CSRF 防护。这是无状态 JWT 的标准做法，**成立的前提是令牌不通过 Cookie 自动随请求发送**——当前 `accessToken` 在内存、`refreshToken` 在 `localStorage`，由前端显式置于 `Authorization` 头，浏览器不会自动附带，故无 CSRF 面。
  > ⚠️ **若未来把任一令牌改为 Cookie 存储（含 httpOnly），必须同步恢复 CSRF 防护**（如 `XSRF-TOKEN` 双提交），否则引入 CSRF 漏洞。
- **客户端 IP 与可信代理边界**（限流/审计）：服务端经 [`ClientIpResolver`](src/main/java/com/crypto/api/config/ClientIpResolver.java) 解析真实 IP。仅当 TCP 对端落在 `crypto.security.trusted-proxies`（CIDR 列表，默认私网+回环）内时才采信 `X-Forwarded-For`/`X-Real-IP`；直连请求一律以 `remoteAddr` 为准，**伪造 XFF 无法绕过基于 IP 的限流**。
  > 生产部署要点：应用端口不要直接暴露公网；若反向代理在公网固定 IP，把其 CIDR 配进 `crypto.security.trusted-proxies`。
- **内部接口**：`/api/internal/**` 由 `InternalApiAuthInterceptor` 用 `X-Internal-Token` 常量时间比较鉴权（非 JWT），并依赖网络层（nginx/NetworkPolicy）限制可达性。

## 3. 公开 / 行情接口（GET 行情类免鉴权）

### 行情（`MarketRealtimeController` + `MarketDataController`，base `/api/market`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/market/price` | 实时融合价（`?symbol=&source=fused&sources=`）|
| GET | `/api/market/list` | 行情列表 |
| GET | `/api/market/kline` | K 线（`?symbol=&interval=1m&source=fused&limit=100`）|
| GET | `/api/market/spread` | 跨源价差 |
| GET | `/api/market/overview` | 市场总览 |
| GET | `/api/market/price/{symbol}` | 单标的价格 |
| GET | `/api/market/kline/{symbol}` | 单标的 K 线 |
| GET | `/api/market/24h/{symbol}` | 24h 统计 |
| GET | `/api/market/symbols` `/statistics` `/data` | 符号 / 统计 / 数据集 |
| GET | `/api/market/mappings` | 交易所符号映射（需鉴权）|

## 4. 业务接口（需鉴权）

### 预警 `AlertController`（base `/api/alerts`）

`GET /api/alerts`、`GET /{id}`、`PUT /{id}/read`、`PUT /{id}/resolve`、`PUT /batch-read`、
`DELETE /{id}`、`DELETE /batch`、`GET /statistics`、`GET /recent/{symbol}`、`GET /unread/count`、`DELETE /expired`

### 预警通知 `AlertNotificationController`（base `/api/alerts/notifications`）

`GET /overview`、`PUT /{id}/read`、`POST /retry-failed`、`GET /rules`、`POST /rules`、`DELETE /rules/{id}`

### 套利 `ArbitrageController`（base `/api/arbitrage`）

`GET /api/arbitrage/opportunities` — 跨交易所套利机会（**净价差判据**：已扣双边 taker 费 + 滑点后仍有净利才上报）

### 分析 `AnalysisController` + `AnalysisAdvancedController`（base `/api/analysis`）

基础：`/trend/{symbol}`、`/indicators/{symbol}`、`/anomaly/{symbol}`、`/levels/{symbol}`、`/sentiment/{symbol}`、`/report/{symbol}`、`/overview`、`/volatility/{symbol}`、`/correlation`

进阶：`/factors`、`/anomaly`、`/drift`、`/quality-report`、`/timeframe/confluence`、`/risk/decision`、`/onchain/exchange-flow`、`/dq/quarantine`、`/backtest/runs/recent`、`/attribution/{runId}`

模型治理：`/model/signals` `/model/drift` `/model/outcomes` `/model/scorecard` `/model/gate` `/model/governance`，
`POST /model/registry/{register|approve|promote|rollback}`（需 ADMIN/OPS）

### 回测 `BacktestRunController`（base `/api/backtests`）

`POST /runs`、`GET /runs/{runId}`、`GET /runs/{runId}/trades`、`GET /runs/{runId}/equity`、`GET /strategies`

### 模拟盘 `PaperTradingController`（base `/api/paper-trading`）

`POST /accounts` 创建单账户模拟盘；`GET /accounts/{accountId}` 读取当前快照；
`POST /accounts/{accountId}/bars` 写入实时 Bar + 信号；`GET /accounts/{accountId}/performance` 返回
`BacktestResult` 同形绩效；`GET /accounts/{accountId}/trades` 返回成交明细。

约束：模拟盘永远只写本地模拟仓位/成交，不接真实下单；撮合与绩效复用回测 `BacktestTradingEngine`
next-bar 成交口径和 `BacktestMetricsCalculator`。

### 策略 `StrategyController`（base `/api/strategies`）

`GET /`、`GET /{id}`、`GET /type/{strategyType}`、`GET /enabled`、`POST /`、`PUT /{id}`、`DELETE /{id}`、
`PUT /{id}/toggle`、`GET /symbol/{symbol}`、`GET /statistics`、`POST /validate`

### 数据质量 / 流监控 `MonitorController` + `DataFlowMonitorController`（base `/api/monitor`）

延迟/新鲜度/DQ：`/latency`、`/freshness`、`/dq`、`/dq/trend`、`/dq/incident`、`/dq/remediation`、`/dq/autonomy`、
`/dq/remediation/manual`(GET/POST)、`/dq/remediation/manual/release`、`/dq/incident/ack`(GET/POST)、`/dq/incident/lifecycle/history`

管线：`/pipeline`、`/scheduler`、`/release-gate`、`/sources`、`/sources/trend`、`/throughput`、
`/kafka/stats`、`/flink/jobs`、`/clickhouse/stats`、`/redis/stats`

### 数据血缘 `DataLineageController`（base `/api/lineage`）

`GET /nodes`、`GET /links`、`GET /summary`

### 风控配置 `RiskConfigController`（base `/api/risk/configs`）

`GET /`、`POST /`、`DELETE /{id}`

### 用户偏好 / 自定义交易对

- `UserPreferenceController`（base `/api/user/preferences`）：`GET/PUT /symbols`、`POST /symbols/custom`、`GET /symbols/quote-currencies`
- `UserSymbolController`（base `/api/user/symbols`）：`GET /`、`PUT /`

### 管理端（需 ADMIN / OPS）

- `AdminStorageController`（base `/api/admin`）：`/storage/overview`、`/storage/usage/trend`、`/lifecycle/policies`(GET/PUT)、`/lifecycle/jobs/run`(POST)、`/lifecycle/jobs/{jobId}`
- `AdminSymbolController`（base `/api/admin/symbols`）：`/catalog`、`POST /validate`、`POST /sync`
- `SymbolConfigController`（base `/api/symbol-config`，需 ADMIN）：增删改查 + `/active`、`/page`、`/{id}/toggle`、`/batch`、`/collectable`、`/candidates`、`/quote-currencies`、`/validate`

### 智能协同大脑 `CognitionController`（base `/api/cognition`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/why/{alertId}` | 预警归因（Why-Engine）|
| POST | `/feedback` | 反馈 |
| GET | `/kpi` ・ POST `/kpi/event` | KPI / 埋点 |
| POST | `/chat` | 智能对话（ReAct 原生 function-calling）|
| GET | `/chat/sessions` ・ GET `/chat/sessions/{sessionId}/messages` ・ DELETE `/chat/sessions/{sessionId}` | 会话（按 userId 隔离）|
| POST | `/cep/compile` ・ `/cep/dryrun` | 自然语言 → CEP 规则 |
| POST | `/sandbox/replay` ・ `/sandbox/share` ・ GET `/sandbox/gallery` ・ POST `/sandbox/gallery/{id}/like` | 反事实回放 |
| POST | `/diagnose` ・ `/ops/diagnose` ・ `/model/drift-check` ・ `/model/retrain` ・ `/scaling/suggestions` | 运维/模型诊断 |
| POST/GET | `/dashboard/save` `/dashboard/load/{id}` `/dashboard/share` `/dashboard/share/{shareCode}` `/dashboard/gallery` | 自定义看板 |
| POST | `/report/monthly` | 月度复盘 |

> `CognitionController` 是公开门面；其中对话/会话类请求由它**转发到 Python 推理 Sidecar**（见 §7）。

## 5. 实时通道（WebSocket / STOMP）

- 端点：`/ws`（SockJS），CONNECT 时通过 `Authorization: Bearer <accessToken>` 鉴权。
- Broker 前缀：`/topic`、`/queue`；应用前缀：`/app`（[`config/WebSocketConfig.java`](src/main/java/com/crypto/api/config/WebSocketConfig.java)）。
- 核心订阅主题：

| Topic | 内容 |
|---|---|
| `/topic/alerts`（及 `/statistics` `/unread-count` `/read-status`）| 预警实时推送 |
| `/topic/alert-brief` | 告警自动简报（高严重度告警的 Agent 只读建议简报） |
| `/topic/arbitrage` | 套利机会 |
| `/topic/price`、`/topic/market`、`/topic/market-stats` | 行情/价格 |
| `/topic/dq-quarantine`、`/topic/dq` | 数据质量隔离/事件 |
| `/topic/notification` | 个人通知 |
| `/topic/heartbeat` | 心跳 |

> 前端连接前必须先确保 accessToken 就绪，否则会降级为 HTTP 轮询。

## 6. 弃用策略（Deprecation）

- **当前没有任何弃用端点**：版本化前缀已彻底移除，早期单数 `/api/backtest/{macd,rsi,strategies}`
  便捷端点也已直接删除。[`DeprecatedApiRegistry`](src/main/java/com/crypto/api/config/DeprecatedApiRegistry.java)
  的生产清单为**空**。
- 这套"优雅下线"机制作为**可复用基建保留**（不是死代码）：将来要平滑退役任意端点时，
  只需在 registry 登记一条 `DeprecatedApiEndpoint`，框架会自动:
  - 注入符合规范的响应头：`Deprecation: true`、`Sunset: <RFC 1123 date>`（RFC 8594）、
    `Link: <successor>; rel="successor-version"`（RFC 8288 / RFC 5829）、`X-API-Successor`；
  - 在 OpenAPI 文档把该操作标记 `deprecated: true` 并附 `x-successor-path` / `x-sunset`。
- 机制本身由 `DeprecatedApiRegistryTest` / `DeprecatedApiInterceptorTest` / `OpenApiConfigTest`
  用注入的合成清单独立验证（与生产清单为空解耦），保证随时可用且行为正确。

## 7. 内部接口（Java ↔ Python，非公开）

- 前缀 `/api/internal`（[`InternalDataController`](src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java)），
  以 `X-Internal-Token` 鉴权，仅供 Python Sidecar 回调拉数：`/kline` `/alerts` `/arbitrage` `/onchain`
  `/model/prediction` `/feature/snapshot` `/orderbook` `/suspect` `/cases/recall` `/replay/run` 等。
- 反向：api-service 与 crypto-cognition 调 Python Sidecar 时统一走 **`/api/cognition/*`**（无版本号），
  例如 `/api/cognition/agent/chat`、`/api/cognition/why/analyze`、`/api/cognition/cep/compile`。

## 8. OpenAPI / Swagger

- 运行期可取机读规格：`GET /v3/api-docs`；开发环境开放 Swagger UI（`/swagger-ui.html`）。
- 契约测试（`src/test/java/com/crypto/api/openapi/*OpenApiContractTest`）会校验：规范路径存在且未弃用、
  且**任何 `/api/vN` 别名都不在规格中**。

### 8.1 API.md 与 OpenAPI baseline 对齐清单

下列精确路径来自 `crypto-api-service/api-baseline/openapi-*-baseline.json`。`tests/test_api_docs_contract.py`
要求每条 baseline 路径在本文显式出现，避免人工联调文档与 CI 契约门禁漂移。

- market：`/api/market/24h/{symbol}`、`/api/market/data`、`/api/market/kline`、`/api/market/kline/{symbol}`、`/api/market/list`、`/api/market/overview`、`/api/market/price`、`/api/market/price/{symbol}`、`/api/market/refresh/{symbol}`、`/api/market/spread`、`/api/market/statistics`、`/api/market/symbols`
- analysis：`/api/analysis/anomaly`、`/api/analysis/anomaly/{symbol}`、`/api/analysis/attribution/{runId}`、`/api/analysis/backtest/runs/recent`、`/api/analysis/correlation`、`/api/analysis/dq/quarantine`、`/api/analysis/drift`、`/api/analysis/factors`、`/api/analysis/indicators/{symbol}`、`/api/analysis/levels/{symbol}`、`/api/analysis/model/drift`、`/api/analysis/model/gate`、`/api/analysis/model/governance`、`/api/analysis/model/outcomes`、`/api/analysis/model/registry/approve`、`/api/analysis/model/registry/promote`、`/api/analysis/model/registry/register`、`/api/analysis/model/registry/rollback`、`/api/analysis/model/scorecard`、`/api/analysis/model/signals`、`/api/analysis/onchain/exchange-flow`、`/api/analysis/overview`、`/api/analysis/quality-report`、`/api/analysis/report/{symbol}`、`/api/analysis/risk/decision`、`/api/analysis/sentiment/{symbol}`、`/api/analysis/timeframe/confluence`、`/api/analysis/trend/{symbol}`、`/api/analysis/volatility/{symbol}`
- backtests：`/api/backtests/runs`、`/api/backtests/runs/{runId}`、`/api/backtests/runs/{runId}/equity`、`/api/backtests/runs/{runId}/trades`、`/api/backtests/strategies`
- paper-trading：`/api/paper-trading/accounts`、`/api/paper-trading/accounts/{accountId}`、`/api/paper-trading/accounts/{accountId}/bars`、`/api/paper-trading/accounts/{accountId}/performance`、`/api/paper-trading/accounts/{accountId}/trades`
- cognition：`/api/cognition/cep/compile`、`/api/cognition/cep/dryrun`、`/api/cognition/chat`、`/api/cognition/chat/sessions`、`/api/cognition/chat/sessions/{sessionId}`、`/api/cognition/chat/sessions/{sessionId}/messages`、`/api/cognition/dashboard/gallery`、`/api/cognition/dashboard/load/{id}`、`/api/cognition/dashboard/save`、`/api/cognition/dashboard/share`、`/api/cognition/dashboard/share/{shareCode}`、`/api/cognition/diagnose`、`/api/cognition/feedback`、`/api/cognition/kpi`、`/api/cognition/kpi/event`、`/api/cognition/model/drift-check`、`/api/cognition/model/retrain`、`/api/cognition/ops/diagnose`、`/api/cognition/report/monthly`、`/api/cognition/sandbox/gallery`、`/api/cognition/sandbox/gallery/{id}/like`、`/api/cognition/sandbox/replay`、`/api/cognition/sandbox/share`、`/api/cognition/scaling/suggestions`、`/api/cognition/why/{alertId}`
- monitor：`/api/monitor/clickhouse/stats`、`/api/monitor/dq`、`/api/monitor/dq/autonomy`、`/api/monitor/dq/incident`、`/api/monitor/dq/incident/ack`、`/api/monitor/dq/incident/ack/history`、`/api/monitor/dq/incident/lifecycle/history`、`/api/monitor/dq/remediation`、`/api/monitor/dq/remediation/history`、`/api/monitor/dq/remediation/manual`、`/api/monitor/dq/remediation/manual/history`、`/api/monitor/dq/remediation/manual/release`、`/api/monitor/dq/trend`、`/api/monitor/flink/jobs`、`/api/monitor/freshness`、`/api/monitor/kafka/stats`、`/api/monitor/latency`、`/api/monitor/overview`、`/api/monitor/pipeline`、`/api/monitor/redis/stats`、`/api/monitor/release-gate`、`/api/monitor/scheduler`、`/api/monitor/scheduler/stats`、`/api/monitor/sources`、`/api/monitor/sources/trend`、`/api/monitor/throughput`、`/api/monitor/update`
