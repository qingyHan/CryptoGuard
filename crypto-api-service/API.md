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

### 市场机器标识

交易对、来源、策略类型及状态码的大小写转换使用 `Locale.ROOT`，不随 JVM 默认语言变化。
风控配置的保存与解析、策略的保存与按交易对查询、策略监控共用 `SymbolUtils.normalizeSymbol`：
`-`、`_`、`/` 统一为 `-`；无分隔符且以 USDT、USDC、BUSD、TUSD、DAI、BTC、ETH 结尾的完整交易对按该计价币拆分。
例如 `linkusdt`、`link_usdt`、`link/usdt` 均对应 `LINK-USDT`，`ethusdc` 对应 `ETH-USDC`。
未知计价币不自行猜测，使用有分隔符的完整交易对；策略仍要求属于可采集池，风控空交易对仍表示 `*`。
自定义交易对与用户偏好还依据数据库计价币、首选计价币补全裸币名，属于各自领域规则。
本次未新增端点或响应字段，未迁移已有错误身份记录；开发数据按 D32 清理重取，不将旧记录视为新规则下已校正的数据。

### 运维控制台目录

`GET /api/admin/system/consoles` 仅 ADMIN/OPS 可读，返回原始 JSON 数组及 `Cache-Control: no-store`。
固定目录为 Flink、Grafana、Prometheus，各项包含 `id/name/status/checkScope/checkedAt/reason/consoleUrl/linkState/accessRoles`。
Flink 复用必需作业检查，`checkScope=REQUIRED_FLINK_JOBS`；`checkedAt` 是本次检查结束时刻，不是检查点或消息时间。
Grafana/Prometheus 未接探针，返回 `status=UNKNOWN`、`checkScope=NOT_CHECKED`、`reason=NO_PROBE`，不生成检查时间。
链接通过 `SYSTEM_CONSOLE_FLINK_URL`、`SYSTEM_CONSOLE_GRAFANA_URL`、`SYSTEM_CONSOLE_PROMETHEUS_URL` 显式配置，默认空。
只允许绝对 HTTP(S) URL，禁止用户信息、查询参数及片段；非法或未配置时不返回可跳转地址，`linkState` 分别为 `INVALID_CONFIGURATION`/`NOT_CONFIGURED`。
目录不探测这些跳转地址，亦不授予外部控制台权限；外部页面仍须自身认证及网络访问限制。数据库协议端口不作为网页链接。

### 管理员 AI 配置存在性快照

`GET /api/admin/settings/ai` 仅 `ROLE_ADMIN` 可访问（OPS 不具有该权限），不执行模型探测或写入。返回 `Cache-Control: no-store`。成功为原始 JSON 对象：`configurationSource=PROCESS_SETTINGS`、`forcedOff`、`canAttemptLlm`、`connectivity=NOT_TESTED`、`evidenceValidation=NOT_TESTED`、`timeoutSeconds`、`maxRetries`，以及 `providers` 中 primary/secondary 的 `hasEndpoint/hasModel/hasKey/configured` 布尔值。配置齐全不证明连接或证据有效；强制关闭时仍可显示字段齐全，但不能尝试 LLM。

Java 仅输出白名单字段，密钥、端点与模型原文不返回。Sidecar 禁用为 HTTP 503 / `reason=SIDECAR_DISABLED`，失败或合同不合法为 HTTP 502 / `reason=CONFIGURATION_UNAVAILABLE`，错误体只含 `code/reason`。读取来自 Sidecar `/internal/configuration/llm`，不是配置保存或热更新协议。设置页只读接入及本地正常旅程已验证；当前配置版本、预算和模型标识尚未纳入此合同，其他验证范围见实施台账。

### Kafka 生产侧观测与消费积压

`GET /api/monitor/kafka/stats` 和 `/api/monitor/overview` 的 `kafka` 汇总字段均使用 `RAW_TRADE_PRODUCER_ACKS`，即采集器对原始成交的 Kafka 写入确认。逐主题统计和 `/api/monitor/release-gate` 的 `kafkaTopics` 也携带 `observationScope`。Flink 主题的 `FLINK_OUTPUT_OBSERVATIONS` 来自作业输出旁路，可以包含重放，由独立的 Kafka sink 负责事务提交。主题门禁检查配置范围内的生产活动及其时效。检查点、存储入库、消息合同各有独立门禁。

`messagesReceived` 是 Redis 观测序列创建后的累计记录数。有效记录才提供 `messageTimeStatus=OBSERVED`、`lastMessageTime` 和 `lastMessageAgeMs`。缺测时主题为 `MISSING` 或 `UNOBSERVED`，原始汇总为 `STARTING`。非法或超前于读取时刻的观测标为 `ERROR`。原始汇总超过 30 秒为 `DEGRADED`，逐主题新鲜度由 `KAFKA_TOPIC_FRESHNESS_THRESHOLD_MS` 控制，默认 120 秒。

`messagesPerSecond` 由同一观测序列的两次可比较计数推得。最小采样间隔 `KAFKA_TOPIC_RATE_SAMPLE_INTERVAL_MS` 默认 5 秒，生产者批量写入使速率具有窗口估算性质。首读、序列重建、超龄和观测故障时速率缺省，只有两次可比较样本计数相同才产生 0。采集确认批写入间隔可通过 `collector.monitor.kafka-ack-flush-interval-ms` 调整，默认 5 秒。

`consumerLag` 与 `lag` 是同一组 broker 位移差。`OBSERVED` 仅覆盖存在提交位移且可比较的组分区，`NO_OFFSETS` 表示尚无提交位移，`UNAVAILABLE` 表示查询失败或无法比较。后两种状态省略积压值，Redis 生产观测故障期间仍可返回独立测得的积压。

### Flink 检查点证据

`GET /api/monitor/flink/jobs` 及总览中的 `flink.lastCheckpointTime` 仅在所有必需作业均有有效完成时间时给出最旧完成时间。
无检查点、查询失败、缺少必需作业或未来完成时间时为未知，不补当前时间；`checkpointTimeStatus` 为 `OBSERVED`/`UNKNOWN`。
逐作业 `requiredJobLastCheckpointTimes` 的未知值不表示为零时刻。
`checkpointCount` 是所有必需作业已完成检查点计数的最小值。只有全部必需作业都提供有效整数计数时才标记 `checkpointCountStatus=OBSERVED`，其中 `0` 表示实测为零。
作业缺席、查询失败或计数无效时汇总为 `checkpointCountStatus=UNKNOWN`，JSON 中省略汇总计数，`requiredJobCheckpointCounts` 仍保留成功取得的读数。
发布门禁 `flinkCheckpoint` 在汇总计数未知时同样省略 `checkpointCount` 并拒绝放行。缺少有效完成时间时省略 `lastCheckpointTime` 和 `checkpointAgeMs`。门禁和作业血缘分别报告计数未知、实测为零、完成时间未知和检查点过期。

### Flink REST 作业读数

覆盖 `GET /api/monitor/flink/jobs` 与监控总览中的 `flink`。REST 明确返回空 `jobs` 数组时，作业计数和 `runningTasks` 均为零；列表缺失、无效或含无效作业条目时，汇总计数未知。已读取的有效作业仍可展示，原有状态判定保持不变。

逐作业 `uptime` 和 `runningTasks` 分别来自非负整数 `duration` 和 `tasks.running`。有任一作业的运行任务数缺失、无效或无法用有符号 32 位整数表示时，或全部运行任务数之和超出该范围时，汇总 `runningTasks` 未知。零值仅由有效读数或已确认的空列表得出。未知读数在服务结果中为 `null`，可随 JSON 序列化配置省略。

### Flink 一分钟 K 线输出观测

`GET /api/monitor/flink/jobs` 与运行总览的 `flink` 在有证据时提供 `recordsProcessed`、`recordsPerSecond` 和 `lastMetricUpdate`。`observationScope=FLINK_KLINE_1M_OUTPUT_OBSERVATIONS` 及 `observationTopic=crypto-kline` 指明读数来自该主题输出旁路。累计数从 Redis 观测序列建立起计算，可包含重放。速率缺测时省略。作业列表保留 Flink REST 提供的身份、状态等证据，作业血缘只在具有相应数据来源的节点显示吞吐。

`GET /api/monitor/throughput` 返回同一观测范围内最近 60 个完整秒。`history` 每项都带 `timestamp`，成功记录的秒才带 `value`。`currentTimestamp` 是最后一个完整秒，`current` 仅在该秒有观测时给出。`metricBucketCount` 计有效分桶。`status` 为 `OBSERVED`、`UNOBSERVED` 或 `UNAVAILABLE`，Redis 读取失败时省略计数和分桶值。一次批写可补入仍保留的原观测秒。各值表示记录到的输出次数，Kafka 事务和 K 线缓存各有独立确认路径。

### 源健康快照时点资格

`GET /api/monitor/sources` 的 `updatedAt` 只保留 Collector 生产时间（毫秒），缺失时不补当前时间。
`retrievedAt` 是 API 读取时间，不代表行情事件时间或历史可见时间。
`available` 表示该聚合快照具有当前时间资格；`qualityStatus` 为 `CURRENT`、`MISSING_TIMESTAMP`、
`FUTURE_TIMESTAMP` 或 `STALE`（超过 180 秒）。不可用时 `status=UNKNOWN`，`missingReason` 给出原因，
保留的计数仅供诊断，不可据此认定当前系统稳定。`available=true` 不代表所有来源健康。
逐源 `connected` 同时要求快照可用、有活跃交易对及 180 秒内的非未来心跳；
`connectedSources` 和 `selectedSourceCoverage` 使用同一资格，不再仅由旧的活跃计数推定连接。
内部运行态接口复用该快照；DQ 事件计算遇到 `available=false` 返回证据不可用，而非 PASS。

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

请求的 `Accept` 无法匹配端点提供的表示时，返回 HTTP `406`。请求仍接受 `application/json` 时，错误响应使用
`ApiResponse`，其余返回空响应体。已知可用媒体类型时，响应 `Accept` 列出这些类型。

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
| POST | `/api/auth/login` | 登录，返回 `accessToken`；refresh token 通过 HttpOnly Cookie 写入 |
| POST | `/api/auth/register` | 注册 |
| POST | `/api/auth/refresh` | 使用 HttpOnly Cookie 续签（兼容接受请求体中的旧 `refreshToken`）；**刷新令牌轮换**：旧 refresh 失效 |
| POST | `/api/auth/logout` | 注销并清理 refresh Cookie；接口本身允许匿名调用，便于 access token 过期后退出 |
| GET | `/api/auth/me` | 当前登录用户信息 |

前端令牌模型：`accessToken` 仅存内存（抗 XSS），`refreshToken` 由服务端通过 `HttpOnly; SameSite=Lax` Cookie 管理，以支持刷新页面后静默续签。前后端若是不同 origin 但仍属于同一站点，前端请求需携带凭据；生产环境必须启用 `Secure`。若确需跨站点 Cookie，必须把 SameSite 改为受控的 `None`、同时启用 `Secure` 和 CSRF 防护。
连接 WebSocket 前需确保 accessToken 就绪（`ensureAccessToken()`）。

浏览器跨标签会话同步使用不含身份、令牌或草稿的随机代次标记；显式登录/登出发布，普通续签不发布。
收到其他标签页的会话变更或身份缓存删除时，本页清除内存令牌、卸载工作区并整页返回登录确认，
不调用登出接口清除另一标签页的新会话。当前页显式登出也销毁工作区和模块内状态；
迟到认证响应同时核对本页与共享代次，不能恢复旧账号。此机制是浏览器隐私清理，不替代后端鉴权，
不证明请求已经在服务端取消；真实双账号、休眠恢复与共享刷新 Cookie 的并发行为仍须独立验收。

### 2.1 安全前提与约束（务必遵守）

- **CSRF 约束**：access token 仍只通过 `Authorization` 头发送；refresh Cookie 仅作用于 `/api/auth`，并设置 `SameSite=Lax`，因此不会作为业务 API 的认证凭据自动附带。若放宽 Cookie 的 SameSite 策略、扩大 Path，或改用 Cookie 承载 access token，必须同步引入 CSRF 防护（如双提交令牌）并重新审查注销/刷新接口。
- **客户端 IP 与可信代理边界**（限流/审计）：服务端经 [`ClientIpResolver`](src/main/java/com/crypto/api/config/ClientIpResolver.java) 解析真实 IP。仅当 TCP 对端落在 `crypto.security.trusted-proxies`（CIDR 列表，默认私网+回环）内时才采信 `X-Forwarded-For`/`X-Real-IP`；直连请求一律以 `remoteAddr` 为准，**伪造 XFF 无法绕过基于 IP 的限流**。
  > 生产部署要点：应用端口不要直接暴露公网；若反向代理在公网固定 IP，把其 CIDR 配进 `crypto.security.trusted-proxies`。
- **内部接口**：`/api/internal/**` 由 `InternalApiAuthInterceptor` 用 `X-Internal-Token` 常量时间比较鉴权（非 JWT），并依赖网络层（nginx/NetworkPolicy）限制可达性。

## 3. 公开 / 行情接口（GET 行情类免鉴权）

### 行情（`MarketRealtimeController` + `MarketDataController`，base `/api/market`）

融合报价 `/api/market/price?source=fused` 的 `sourceTrust` 是实际用于权重计算的综合因子，
不是已验证可信概率。新增 `sourceRollingTrust` 按来源返回滚动评分资格，并与 `sources` 过滤一致：
`status` 为 CURRENT/MISSING/INVALID/FUTURE/STALE/ERROR；仅 CURRENT 提供有效 `score`，
其他状态的 score 为 null 或省略，`effectiveFactor=1` 只是沿用降级计算策略，不代表满信任。
`windowEnd`、`evaluatedAt` 为 Unix 毫秒，`maxAgeMs` 为允许年龄，均属于融合快照生成时的评估，
API 读取不会刷新这些时间。无此元数据的旧缓存返回空映射，不补造 CURRENT。
同一融合快照也通过价格 WebSocket 主题传递：collector 不再按数值价格去重，
已有融合调度每次成功均发布，故同价资格变化不会被采集端忽略。API 仍有 100ms 节流，
不保证所有中间快照送达；断线恢复仍须 HTTP 补读。推送不改写原始来源事件时间。
collector 用一次 Redis MGET 读取评分与窗口时间，正数配置 `TRUST_ROLLING_MAX_AGE_MS` 默认
300000ms；缓存 2h TTL 仅负责回收，不代表两小时内的评分均有效。当前 DQ 和跨源偏离惩罚
不因滚动评分不可用而被移除。前端多源对比已展示快照资格、有效评分、降级默认因子与评估时间，
明确标记为快照时状态而非当前实时有效性；旧缓存或自相矛盾的 CURRENT 元数据展示资格未知。
完整浏览器与真实 collector/API 联调验收仍在实施中。

报价响应新增 `quoteOrigin`，区别于表示请求路由的 `source`：`FUSED_SNAPSHOT` 为融合状态快照、
`SOURCE_SNAPSHOT` 为单源状态快照、`HISTORICAL_KLINE` 为历史 K 线兜底、`UNKNOWN` 为来源不明的旧缓存。
这些枚举只描述生成路径，不保证当前新鲜度；读取不会更新原始时间。历史兜底的 `confidence` 不伪造为零，
无有效评分时为空或省略。共享 PriceData 与缓存复制保留来源；模拟盘融合 tick 兜底拒绝非融合来源、
缺失/未来时间及非正价格，不再补造当前时间。历史 K 线仍可经显式 K 线路径读取。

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
| GET | `/api/market/funding-rates/{symbol}` | 资金费率与基差小时历史（`?hours=720&limit=720`）|
| GET | `/api/market/symbols` `/statistics` `/data` | 符号 / 统计 / 数据集 |

`GET /api/market/statistics` 和 `GET /api/market/overview` 共用行情聚合。每个交易对依次使用符合条件的 Redis 融合报价、
Redis 缓存的历史报价和 ClickHouse 最新一分钟收盘价。确认没有可用价格的交易对跳过该次聚合。
批量统计读取或实际需要的分钟收盘价读取失败时，返回既有错误信封。存储不可用返回 503，查询超时返回 504，其他查询故障返回 500。
| GET | `/api/market/mappings` | 交易所符号映射（需鉴权）|

资金费率接口的 `fundingRate`、`annualizedRate` 与 `basisRate` 均为小数比例：例如
`fundingRate=0.0001` 表示当前配置结算周期 0.01%；`annualizedRate` 是按
`fundingIntervalHours` 线性外推、未复利的简单年化。存在事实行时 `provenance=OBSERVED`，空历史返回
`provenance=NO_SAMPLE`，不得把无样本解释成零费率。

## 4. 业务接口（需鉴权）

### 预警 `AlertController`（base `/api/alerts`）

来源与归属：`sourceExchange=composite` 表示跨源市场分析，`unknown` 表示未提供来源；禁止解释成 OKX。
没有 userId/strategyId 的系统市场事件由 `SYSTEM_ALERT_TENANT_ID` 绑定运营工作区（本地默认 1）；
私有事件必须由生产者携带有效 tenantId。REST 的用户过滤与以下实时 Topic 保持一致。
历史已有记录不能仅凭默认值证明来源；`dqScore=null` 表示未提供，不表示满分或零分。

`GET /api/alerts`、`GET /{id}`、`PUT /{id}/read`、`PUT /{id}/resolve`、`PUT /batch-read`、
`DELETE /{id}`、`DELETE /batch`、`GET /statistics`、`GET /recent/{symbol}`、`GET /unread/count`、`DELETE /expired`

### 预警通知 `AlertNotificationController`（base `/api/alerts/notifications`）

告警、输入事件去重凭据、接收人和渠道载荷在同一事务内保存，后台分发器发送。
`PENDING` 表示等待发送（含静默期延期），`FAILED` 保留原载荷并重试；`DELIVERED` 仅表示
WebSocket broker 或外部提供方接受，不证明用户实际阅读。只有站内 `DELIVERED/READ` 可标记已读，
不能把外部通知或失败任务改成 `READ`。内部 `ALERT_EVENT` 任务不出现在个人通知概览。
概览 `summary.recentPending` 是最近查询窗口的待发送数量，`retryBacklog` 包含站内和外部失败。
站内消息携带稳定 `notificationId` 和 `queuedAt`，前端按身份去重；渠道请求重试复用原 payload 和幂等键。
渠道及接收人按接受时快照确定；之后订阅变化只影响新事件。默认开启失败重试，使用已有
`ALERT_NOTIFICATION_RETRY_ENABLED` / `ALERT_NOTIFICATION_RETRY_INTERVAL_MS` 控制；首次分发默认每秒检查。
无报价告警的 `currentPrice=null` 表示未知，不能显示成 0 或推断市场价格。

`GET /overview`、`PUT /{id}/read`、`POST /retry-failed`、`GET /rules`、`POST /rules`、`DELETE /rules/{id}`

### 套利 `ArbitrageController`（base `/api/arbitrage`）

`GET /api/arbitrage/opportunities` — 跨交易所套利事件工作台，包含独立作业与主链预警；不能把全部记录理解为已扣成本的可执行净收益。

- `spread_pct`单位为百分数，`spread_basis`标识`GROSS`（独立作业毛价差）或`NET`（主链净价差）。`source_type=merged`只表示事件来源去重，不改变保留报价的口径。
- 主链metadata的`netSpreadPct/grossSpreadPct`已是百分数；`roundTripCost/buyLegFee/sellLegFee/slippageBuffer`为比例，映射到`*_pct`时乘100。合法零值保留，缺失费用不默认零；仅净值缺失或无效时回落旧记录`changePercent`，无有效净值的记录不通过价差阈值筛选。
- 跨口径事件不直接比较价差大小；保留已有有效报价，同口径才取较大值，并整体替换报价、成本分解和置信度。独立作业先进入合并，因此双源均有效时保留独立作业报价口径。
- 缺失或非有限价差为未知；空有效样本的平均、最大价差为null，事件计数仍可为0。存储查询失败返回错误，不以成功空列表代替（资源不可用503、超时504、其他查询失败500）。
- 当前汇总仍可能混合毛/净口径，且基于有上限的读取样本；不得解释为全市场净收益统计。这两项限制仍在整改，未完成验收。

### 分析 `AnalysisController` + `AnalysisAdvancedController` + `DqAnalysisController`（base `/api/analysis`）

基础：`/trend/{symbol}`、`/indicators/{symbol}`、`/anomaly/{symbol}`、`/levels/{symbol}`、`/sentiment/{symbol}`、`/report/{symbol}`、`/overview`、`/volatility/{symbol}`、`/correlation`

进阶：`/factors`、`/anomaly`、`/drift`、`/quality-report`、`/timeframe/confluence`、`/risk/decision`、`/onchain/exchange-flow`、`/dq/quarantine`、`/backtest/runs/recent`、`/attribution/{runId}`

DQ 的 `/quality-report` 与 `/dq/quarantine` 由 `DqAnalysisController` / `DqAnalysisService` 提供。
响应中的缺口报告复用同一次读取的事件与处置计划，不承诺跨存储的全局原子快照。
审计历史只有实际空列表表示没有记录；读取故障或损坏记录使请求失败，不返回成功空历史。
依赖不可用返回安全的 503，损坏记录返回安全的 500；操作人、备注与工单仍只对 ADMIN/OPS 可见。

模型治理：`/model/signals` `/model/drift` `/model/outcomes` `/model/scorecard` `/model/gate` `/model/governance`，
`POST /model/registry/{register|approve|promote|rollback}`（需 ADMIN/OPS）

门控变更记录仍由 `history` 或 `gateHistory` 数组返回，旁边分别提供 `historyStatus` 或 `gateHistoryStatus`。
治理响应的 MySQL 注册表保留 `physicalRegistry.audits` 数组，并提供 `physicalRegistry.auditStatus`。
`AVAILABLE` 表示已读到记录，`EMPTY` 表示在本次查询范围内确认无记录，`UNAVAILABLE` 表示该部分读不到。
Redis 门控历史先检查全局保留窗口，再按交易对筛选并限制返回条数。窗口中存在损坏记录且仍读到目标交易对的有效记录时，
以 `PARTIAL` 返回可用记录；无法确认任何有效匹配时返回 `UNAVAILABLE`。
仅配置模式下，物理注册表审计为 `NOT_APPLICABLE`。`EMPTY`、`UNAVAILABLE` 和 `NOT_APPLICABLE` 的数组为空，消费方应以资格字段判断是否能显示为零。
审计读数独立于门控决策及注册表条目状态，单侧读取失败时仍返回有效的其余部分。旧服务省略资格字段，旧响应有记录时可继续展示。

受控训练与只读影子验证（均需 `ADMIN`/`OPS`）：

- `POST /api/analysis/model/training/runs`：人工显式发起固定入口的 ClickHouse 真实标签训练。该请求在受控 lifecycle deadline 内同步返回终态；候选注册事务失败会显式收口为 `FAILED/TRAINING_REGISTRATION_FAILED` 并清理该 run 的部分产物，不会遗留可复用候选。首个可部署模型契约固定为 `timeframe=1m`、`horizonMinutes=30`；其他周期或标签窗口必须先建立新的特征/模型规范并单独版本化，不能由本入口生成不兼容工件。请求仅可给出
  `modelName`、`modelVersion`、`timeframe`、`symbols`、`lookbackDays`、`horizonMinutes` 与
  `sampleLimit`；不接受 shell 命令、脚本/产物路径、数据源、模型角色/状态或操作者。功能默认关闭，
  必须由部署配置 `crypto.model.training.enabled=true` 启用。成功只登记为 `CANDIDATE`，不会审批、
  激活或发布模型；synthetic/bootstrap 数据、样本不足、哈希或 scorecard 不合法均失败关闭。
- `GET /api/analysis/model/training/runs?limit=20`：只读返回不可变训练运行及候选登记/失败审计。
- `POST /api/analysis/model/training/shadow-comparisons`：对受治理 baseline 与已验证候选，在同一只读
  `ads_feature_snapshot_1m` 时间窗口执行受控比较。请求仅可给出 `trainingRunId`、baseline 名称/版本、
  `symbols`、`timeframe`、`start`、`end`、`snapshotLimit`。响应和审计记录覆盖率、差异率、失败率、
  输入快照引用与候选 artifact hash；不写模型信号、active routing、告警、模拟盘、发布状态或模型生命周期。
- `GET /api/analysis/model/training/shadow-comparisons?limit=20`：只读返回影子比较审计。无自动调度、分数触发晋升或
  promotion API；候选仍必须经过人工 `APPROVED → ACTIVE` 路径。

以上训练与影子比较接口完成的是离线受控实现；真实 5,000+ 标签、ClickHouse 运行资源、长期
shadow 观测和人工审批仍为 `RUNTIME_PENDING`。

`/model/outcomes` 是当前决策质量 KPI 的首个观测闭环：返回命中/失误/中性、收益 bps、方向对齐收益、最大不利波动 bps、
`sampleCount`、`observedOutcomeCount`、`outcomeCoverage`、`syntheticExposure`、`metricScope`、`provenance`。
其中 `metricScope=OBSERVED_OUTCOME` 表示来自 ClickHouse outcome 事实表的观测结果，不是 Agent 推断解释。

### 回测 `BacktestRunController`（base `/api/backtests`）

`POST /runs`、`GET /runs/{runId}`、`GET /runs/{runId}/trades`、`GET /runs/{runId}/equity`、`GET /strategies`。

`POST /api/backtests/runs/{runId}/paper-trading-account` 只接受已认证调用者可访问、状态为 `SUCCESS` 且已持久化的回测运行 ID；服务端从持久化参数快照复制策略配置，创建或幂等返回一份新的 `REALTIME` 模拟盘账户。请求体不得携带策略、费用、回测结果、交易明细或数据版本。新账户不回放历史成交、权益曲线或仓位，仅返回 `accountId` 与安全来源披露字段 `sourceBacktestRunId`、`sourceDataVersion`、`sourceCodeVersion`。仅模拟；历史回测不代表未来表现；不会发送真实交易指令。

### 模拟盘 `PaperTradingController`（base `/api/paper-trading`）

`POST /accounts` 创建单账户模拟盘；`GET /accounts/{accountId}` 读取当前快照；
`POST /accounts/{accountId}/bars` 写入手动调试 Bar + 信号；`POST /accounts/{accountId}/feed/realtime`
从只读实时 Kline 构造模拟 Bar，Kline 缺失时降级读取 fused ticker；`GET /accounts/{accountId}/performance`
返回 `BacktestResult` 同形绩效；`GET /accounts/{accountId}/trades` 返回成交明细。

约束：模拟盘永远只写本地模拟仓位/成交，不接真实下单；撮合与绩效复用回测 `BacktestTradingEngine`
next-bar 成交口径和 `BacktestMetricsCalculator`。实时 feed 响应会返回 `feedMode`、`interval`、
`lastBarTimestamp`、`signal`、`signalSource`、`dataSource`、`dataFreshnessMs`，用于前端展示数据新鲜度、
实际应用信号与信号来源；前端写入 `paper_trading_signal` KPI 时必须使用响应中的 `signal`，确保实时建议可进入固定窗口回放。

### 策略 `StrategyController`（base `/api/strategies`）

`GET /`、`GET /{id}`、`GET /type/{strategyType}`、`GET /enabled`、`POST /`、`PUT /{id}`、`DELETE /{id}`、
`PUT /{id}/toggle`、`GET /symbol/{symbol}`、`GET /statistics`、`POST /validate`

### 数据质量 / 流监控 `MonitorController` + `DataFlowMonitorController`（base `/api/monitor`）

延迟/新鲜度/DQ：`/latency`、`/freshness`、`/dq`、`/dq/trend`、`/dq/suspect`、`/dq/incident`、`/dq/remediation`、`/dq/autonomy`、
`/dq/remediation/manual`(GET/POST)、`/dq/remediation/manual/release`、`/dq/incident/ack`(GET/POST)、`/dq/incident/lifecycle/history`

`GET /dq/suspect` 读取 `ads_dq_suspect_events`，可按 `symbol`、`source`、`minSigma`、`recentHours`、
`limit` 过滤，返回规范化后的有效查询范围、总览、来源聚合和按 `event_id` 去重的明细。
跨源证伪事件本身稀疏，空结果属于正常状态，不会被解释为查询失败。

管线：`/pipeline`、`/scheduler`、`/release-gate`、`/sources`、`/sources/trend`、`/throughput`、
`/kafka/stats`、`/flink/jobs`、`/clickhouse/stats`、`/redis/stats`

监控写入由各生产模块负责。原 `POST /api/monitor/update` 已退役，认证请求收到 403。监控域仅允许 ADMIN 与 OPS 调用上述 DQ 手工处置、解除处置和事件确认三项专用写操作。

`/release-gate` 的 `dqQuarantine` 检查同时暴露 DQ incident current-state 证据：当隔离事件未爆发但
DQ 主证据不可用导致 incident status 为 `UNKNOWN` 时，ReleaseGate 会失败，并在 `incidentStatus`、
`incidentReason` 与 `reasons` 中标明 `primaryEvidence=unavailable` 等原因，避免 UNKNOWN 只存在于主动拉取页。

`collectorIngress` 保留采集端实测的零。活动采集器缺少连接数、降载启用状态、压力模式或丢弃计数时不能通过。有压力时，需要确认当前降载方案已生效。非法、缺失或取不到的计数、布尔状态和压力比例可以缺省。显式备机仍按发布门禁的 leader 要求判断。

### 数据血缘 `DataLineageController`（base `/api/lineage`）

`GET /nodes`、`GET /links`、`GET /summary`

### 风控配置 `RiskConfigController`（base `/api/risk/configs`）

`GET /`、`POST /`、`DELETE /{id}`

`POST` 保存的 `exposureWarnPct`、`exposureLimitPct` 实际参与实时组合门禁；告警阈值须非负、阻断阈值须为正，且前者不得高于后者。
阈值允许大于 100%，须能无损保存到 `DECIMAL(8,4)`；权益须为正并符合 `DECIMAL(20,8)`。省略值使用默认策略值，显式非法/空数值返回 400，不默默替换。
风险比例继续采用已有 0.1～5% 限制规则。数据库查询失败不能作为“无配置”处理；真实无记录才使用内置默认，已存关键策略损坏返回安全错误。

`GET /api/analysis/risk/decision` 将有效策略与账户证据分别传入计算。账户持仓不可用、缺失或非法时，
`preTradeGate.status=UNKNOWN`、`allowed=false`，返回 `NO_TRADE`，账户派生的敞口、风险预算、VaR/ES 等为未知，保留行情方向与置信度。
有效且真实为零的持仓仍按选中阈值正常评估。配置读取的资源失败、超时、执行错误分别沿既有 503/504/500 合同返回；前端失败后撤下旧放行决策，允许重试。
数量按本接口既有 8 位参考精度向下量化，准入以数量乘价格的精确金额判断，显示金额再舍入；零规模返回 `ORDER_BELOW_PRECISION`、`BLOCKED/NO_TRADE`。
这仍是参考研判接口；请求权益覆盖不能制造账户证据，当前唯一生产账户适配器不可用，不代表实盘下单、交易所精度或未来账户快照时效已经实现。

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
| POST | `/chat` | 智能对话（受限调查工作流，原生 function-calling；`mode=agent|facts_only`）|
| POST | `/chat/stream` | 已认证 Agent 进度 SSE（`text/event-stream`；见下文协议）|
| GET | `/chat/sessions` ・ GET `/chat/sessions/{sessionId}/messages` ・ DELETE `/chat/sessions/{sessionId}` | 会话（按登录主体隔离；网关向 Sidecar 传递签名主体上下文）|
| POST | `/cep/compile` ・ `/cep/dryrun` | 自然语言 → CEP 规则；dry-run 为 1–2 步 K 线确定性近似器，非 Flink CEP 等价执行 |
| POST | `/sandbox/replay` ・ `/sandbox/share` ・ GET `/sandbox/gallery` ・ POST `/sandbox/gallery/{id}/like` | 反事实敏感性分析（synthetic scenario，非因果声明）与分享 |
| POST | `/diagnose` ・ `/ops/diagnose` ・ `/scaling/suggestions` | 运维/模型诊断 |
| POST | `/report/monthly` | 月度决策复盘；反馈指标仅为全局 ACCEPT 占比及样本状态，不是个人胜率/收益/认知评分 |

月报的 Java 与 Python 内部响应包含 `reportMarkdown` 和 `executionPath`。侧车成功生成时为 `SIDECAR`，使用侧车模板时为 `DETERMINISTIC_FALLBACK`。旧版本侧车省略该字段，或返回未知值时，Java 记录回复无效并生成本地模板。对外仍返回 Markdown 字符串。

> `CognitionController` 是公开门面；其中对话/会话类请求由它**转发到 Python 推理 Sidecar**（见 §7）。

#### Agent 对话进度 SSE：`POST /api/cognition/chat/stream`

- 端点要求普通登录鉴权。浏览器必须使用带 `Authorization: Bearer <access-token>` header 的 `fetch` 读取
  `text/event-stream`；不得将 JWT、内部 token 或任何凭据放入 URL、query string、`sessionId`、`requestId` 或 SSE event data。
- 请求的 `Accept` 须允许 `text/event-stream`。若不允许，网关在调用侧车前返回 HTTP `406`。
- 请求体与 `POST /api/cognition/chat` 共用 `ChatRequest`：`message` 必填，`symbol` 缺省为
  `BTC-USDT`；`message` 最大 8,000 个字符；`requestId` 必填，并须是本轮长度为 8–64 的稳定标识；新会话应由客户端预先创建稳定的
  `sessionId`。在首个有效 SSE 事件到达前需要降级到 JSON 时，两个字段必须原样复用。
- 每个事件使用 UTF-8 SSE `event:` + `data:` 帧；`data` 是版本化 envelope：

  ```json
  {"version":1,"sequence":1,"event":"session","payload":{}}
  ```

  允许的 event 为 `session`、`step`、`delta`、`final`、`error`、`done`。`sequence` 在单次连接内严格递增；
  单帧 JSON 不超过 64 KiB；`done` 最多一次且为唯一终态。最终答案只由一个或多个
  `delta.payload.text` 按序承载，`final.payload` 只携带除 `answer` 外的结构化 `AgentResponse` metadata，
  避免在终态重复大文本；客户端为兼容旧协议可在 `final.payload.answer` 存在时优先采用旧字段。`error` 后仍会尝试发送 `done`。
- 当前 `session`/`step` 展示实际编排进度，`delta` 在完整证据门禁和编排结束后携带最终答案文本；因此这是
  **进度 SSE**，而不是逐 token LLM 输出或可恢复 token 日志。没有持久事件日志，不支持任意 event-token
  断点续传。
- `(sessionId, requestId)` 在 Sidecar 持久 turn ledger 中原子 claim：已完成重试返回不可变的既有结果，
  正在执行的重复请求在 SSE 建连前返回 HTTP `409`，并通过 `X-Cognition-Error: chat_turn_in_progress`
  和数据库 lease 计算出的数字 `Retry-After` 秒数告知稳定原因与重试时机。公开 Java 网关只允许格式受控的
  Sidecar `detail` 穿过该 header，不会把任意上游正文或堆栈暴露给浏览器。前端仅在尚未收到任何有效
  `sequence` 时回退 JSON；一旦收到 `session` 或后续事件后断流，不得重放该请求，而应保留会话并让用户从历史中查看或显式提交新问题。
- 用户停止接收通过 `AbortController` 关闭浏览器请求，**不保证服务端已取消**。若断开被传递至 Sidecar 且任务尚未完成，取消分支清理部分消息和 `RUNNING` claim；若服务端已完成或断开未及时传递，结果仍可能持久化，客户端须从历史确认，不自动重发。本地真实验收已观察到停止接收后服务端完成、历史可恢复的分支。请求在 Sidecar 打开流之前失败时，公开网关返回 HTTP `503`；流已经开始后，客户端应按
  `error`/`done` 处理失败。真实反向代理缓冲、慢客户端背压、连接阈值、长链路超时和真实 LLM 行为均为
  `RUNTIME_PENDING`，不得据此宣称线上流式能力已经验收。

Sidecar 对响应体未启动、ASGI断连事件及响应体发送异常统一回收：已启动响应主动关闭迭代器，
生产者取消与等待使用有界清理，避免重复取消跳过会话状态回收。此机制不构成浏览器端的取消确认；
数据库不可用或清理超时仍需按租约与历史状态核对，不能将本地停止接收显示为服务端取消成功。

历史消息 `GET /api/cognition/chat/sessions/{sessionId}/messages` 保留原回答的
`isTemplateFallback`（可空布尔）与 `fallbackReason`（可空字符串），仅从同一会话、同一请求的
已完成轮次快照读取，不从正文猜测；用户消息和缺失元数据的旧消息为未知。
历史恢复不执行新的模型调用，也不表示降级回答已恢复模型推理能力。

K线动态视图使用原回答中的快照，不重新请求行情。内部K线合同的 `open_time` 为UTC时间、
查询结果为倒序；绘图只对副本按时间升序排列，再由最早/最晚收盘价计算区间涨跌。
前端兼容既有 `openTime/time` 与数组格式；缺失时间、重复时间、无效或非正OHLC、
高低价不能包含开收盘价时拒绝绘图并显示异常，空数组单独显示无样本。
缺失成交量不补零，而以未知量提示；这只是呈现资格，不证明样本连续、来源健康或结论有语义支持。

Agent 对话和会话端点的 Java→Python 调用同时携带 `X-Internal-Token` 与独立的
`X-Cognition-Principal`。后者由 `COGNITION_PRINCIPAL_SIGNING_SECRET` 生成，绑定 requestId、用户主体、
scope 和短有效期；Sidecar 在签名密钥启用时拒绝缺失、过期、scope 不匹配或篡改的上下文，并忽略请求体/
查询参数中的 userId。密钥轮换期间可通过 `COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION` 接受旧签名，
具体 prepare → activate → finalize 操作以部署手册为准。

`/api/cognition/kpi` 返回 Why/告警追因反馈的决策质量聚合：`mttdMs`、`totalDecisions`、
`acceptCount`、`rejectCount`、`unsureCount`、兼容旧字段 `holdCount`，以及
`acceptedRecommendationRate=acceptCount/totalDecisions`。其中 `unsureCount` 合并统计当前前端提交的
`UNSURE` 与历史兼容的 `HOLD`，用于 Accepted Recommendation Rate 闭环。
`ADMIN` 与 `OPS` 读取的反馈、对话、简报和模拟盘统计只包含本租户已确认归属的数据。
决策质量还包含共享的市场模型信号。月报中的全局建议接受率沿用独立基准。
`paperTradingAccountId` 和 `decisionQualityAccountId` 均先按模拟盘账户权限校验。
格式错误返回 400，账户不存在或不可见返回 404。
`/api/cognition/kpi/event` 的请求字段 `extra` 必须是 JSON 对象字符串；缺失、空白、非法 JSON 或非对象 JSON
会在服务端规范化为 `{}` 后写入 `cog_kpi_event.extra_json`。该规范化只保护 KPI read model 的
`JSONExtract*` / `JSONHas` 聚合稳定性，不会阻断用户主流程，也不会触发交易、策略参数变更、通知发送或资金动作。
告警 Why 侧的 `alert_view`、`alert_action` 与 `evidence_drilldown` KPI 事件会在 `extra` 中携带
`decisionTraceId=alert:{alertId}` 与 `decisionTriggerTimestamp`；前者用于把自动简报、告警追因反馈、
证据下钻和后续可能的 outcome 关联到同一次告警建议链路，后者表示告警触发时间；`traceId` 保留 Why 分析 correlation id，
用于排查具体追因请求。该 trace 元数据只用于复盘、质量统计和 read model join，不触发下单、改参数、发消息或资金相关副作用。
`alert_view.extra.interaction=DRAWER_OPEN` 表示用户打开追因抽屉；它可在 Why 分析返回前写入，因此 `traceId`
可以为空，但 `decisionTraceId` 与 `decisionTriggerTimestamp` 必须可用。该打开事件不进入人工采纳率、否决率或 outcome
反馈分母。
抽屉被动关闭时前端写入 `alert_view_duration` KPI 事件，记录查看时长与同一组 trace 元数据；该事件表示浏览/离开信号，
不进入人工采纳率、否决率或 outcome 反馈分母，显式提交 ACCEPT/REJECT/UNSURE 时才写入 `alert_action`。
该接口支持可选查询参数 `symbol`、`decisionQualityOutcomeHorizonMinutes`、`decisionQualityLookbackHours`、
`decisionQualityWindowAnchor`、`decisionQualitySignalSource`、`decisionQualityStrategyType`、
`decisionQualityInterval`、`decisionQualityAccountId`、`paperTradingFeedMode`、`paperTradingSignalSource`、
`paperTradingStrategyType`、`paperTradingInterval` 与 `paperTradingAccountId`；其中 `symbol` 会同时过滤
统一建议级 read model `ads_decision_quality_fact` 的总体闭合率、`decisionQualitySourceBreakdown` 来源分层与模拟盘
`paper_trading_signal` 来源质量指标；`decisionQualityOutcomeHorizonMinutes` 只过滤建议级 read model 中 outcome 相关的
闭合计数、命中率、收益、MAE 与 provenance 统计，不会把尚未闭合到该 horizon 的建议从建议分母中删除，也不改变告警反馈与
Agent Chat KPI 口径；`decisionQualityLookbackHours` 按 `ads_decision_quality_fact.decision_trigger_ts_ms`
过滤建议级 read model 的 fact 行，用于把累计质量视图限定到最近 N 小时，不改变告警反馈、Agent Chat 或模拟盘累计 KPI
口径；响应字段 `decisionQualityScopeWindowAnchor=DECISION_TRIGGER_TS_MS` 明确该最近小时窗口以建议触发时间为锚点，
不是 outcome 完成时间。四个 `decisionQuality*` 维度参数会同时过滤总体 fact、来源分层与 horizon 分布，
分别对应 `signal_source`、`strategy_type`、`timeframe` 与 `account_id`；比较不区分大小写，非法或超长值按
未过滤处理。它们只缩小只读统计样本，不改变 outcome 生成、成本假设、样本门槛或漂移阈值。
`paperTradingFeedMode` 仅接受 `REALTIME` 或
`MANUAL_DEBUG`，其他模拟盘范围参数会先做安全规范化，非法值按未过滤处理。分析页默认传入当前交易对
`symbol` 与当前分析周期 `paperTradingInterval`，避免把其他交易对的建议级 fact 或其他周期的模拟盘样本混入当前质量视图。
响应会回传 `decisionQualityScopeSymbol`、`decisionQualityScopeOutcomeHorizonMinutes`、
`decisionQualityScopeLookbackHours`、`decisionQualityScopeWindowAnchor`、`decisionQualityScopeSignalSource`、
`decisionQualityScopeStrategyType`、`decisionQualityScopeInterval` 与 `decisionQualityScopeAccountId`，表示服务端
规范化后实际应用到建议级 read model 的交易对、outcome 固定窗口、最近小时窗口、窗口锚点和四个决策上下文
范围；除窗口锚点外，值为 `ALL` 时代表该维度未过滤。
响应会回传 `paperTradingScopeSymbol`、`paperTradingScopeFeedMode`、`paperTradingScopeSignalSource`、
`paperTradingScopeStrategyType`、`paperTradingScopeInterval` 与 `paperTradingScopeAccountId`，表示服务端规范化后实际应用的模拟盘 KPI
范围；值为 `ALL` 时代表对应维度未过滤。`paperTradingScopeFeedMode` 只会回显 `ALL`、`REALTIME` 或
`MANUAL_DEBUG`。
同一响应还返回 Agent Chat 证据覆盖指标：`agentChatCount`、`agentGroundedCount`、
`agentMissingEvidenceCount`、`agentGroundedRate`，这些字段来自 `agent_chat_response` KPI 事件，
用于判断 Agent 回复是否有项目证据支撑。Agent Chat 的 `agent_chat_response` 与 `agent_chat_feedback`
事件会在 `extra` 中携带 `decisionTraceId=agent:{sessionId}:{messageId}` 与
`decisionTriggerTimestamp`，用于后续把回复、人工反馈和可能的 outcome 关联到同一次建议；
同一响应还返回 `agentTraceableCount` 与 `agentTraceableRate`，表示 Agent 回复事件中具备该回放锚点的覆盖率。
这些字段只用于复盘和质量统计，不触发下单、改参数、发消息或资金相关副作用。
Agent 事件表读取失败时只降级 Agent 指标，不应清空已有反馈 KPI。
当用户在 Agent 回复上标记“有用/误导”时，前端写入 `agent_chat_feedback` KPI 事件；同一响应还返回
`agentFeedbackCount`、`agentHelpfulCount`、`agentMisleadingCount`、`agentHelpfulRate`，
用于展示 Agent 建议的人工反馈质量。该反馈只用于决策质量复盘，不触发下单、改参数、发消息或资金相关副作用。
当用户把 Agent 回复标记为“采纳参考/忽略”时，仍写入 `agent_chat_feedback` KPI 事件，并返回
`agentAdoptedCount`、`agentIgnoredCount`、`agentAdoptionRate`；该采纳只表示用户把建议纳入人工判断参考，
不会触发任何自动交易、策略参数变更、通知发送或资金动作。
告警自动简报成功持久化后会写入 `alert_brief_generated` KPI 事件；事件 `extra` 携带
`evidenceRefCount`、`provenanceWarningCount` 与 `hasProvenanceWarning`，用于衡量 brief evidence refs
中有多少来源标记被 Java API 规范化为 `DERIVED`；同一事件还携带 `decisionTraceId=alert:{alertId}`
与 `decisionTriggerTimestamp=告警触发时间`，用于把自动简报建议锚定到原始告警而不是简报生成时刻。同一响应返回 `alertBriefCount`、
`alertBriefProvenanceWarningCount` 与 `alertBriefProvenanceWarningRate`，用于观察 sidecar/API
provenance 契约偏离频率；该指标只用于质量透明度和回溯审查，不代表告警有效性，不触发下单、改参数、发消息或发布阻断。
统一建议级 read model 中，alert brief 事件会作为 `ALERT_WHY` 来源的 `SUGGESTION` 进入
`ads_decision_trace_event` / `ads_decision_quality_fact`，并保留 `isAdvisoryOnly=true` 的只建议边界；
该映射只表示“自动简报本身是一条可回放建议”，不代表 outcome 已经闭合，也不触发自动交易、参数变更或通知发送。
同一响应还返回模拟盘信号来源覆盖指标：`paperTradingSignalCount`、`paperTradingRealtimeCount`、
`paperTradingManualCount`、`paperTradingRealtimeRate`，这些字段来自 `paper_trading_signal` KPI 事件，
用于区分实时喂数信号与手动调试信号；该指标只表示来源覆盖，不表示真实交易收益或自动执行。
`paper_trading_signal` 事件的 `extra` 会携带 `decisionTraceId` 与 `decisionTriggerTimestamp`：
前者由模拟账户、交易对、周期、触发时间、信号来源和信号拼成，用于后续把建议、模拟结果与固定 horizon outcome
关联到同一个可回放锚点；后者表示该次模拟盘建议的触发 K 线时间。当前这两个字段只提供建议级关联元数据，
不代表 fixed-horizon outcome 或 MAE 已经计算完成。
同一 `extra` 还携带 `advisoryOnly`，用于表明该事件来自只读模拟路径；统一 trace/fact read model 会暴露
`advisory_only`，用于审计该建议级 trace 是否仍保持只读模拟边界。
同一 `extra` 还携带 `dataSource` 与 `dataFreshnessMs`；统一 trace/fact read model 会暴露
`data_source` 与 `data_freshness_ms`，用于审计该建议级 trace 的数据来源和数据新鲜度。
同一 `extra` 还携带 `lastBarTimestamp`；统一 trace/fact read model 会暴露 `last_bar_ts_ms`，
用于审计该建议级 trace 对应的触发 K 线或模拟 Bar。`lastBarTimestamp` 表示 K 线 open time，
fixed-horizon read model 会按 `dws_kline_1m.open_time` 对齐 entry bar；它不是 K 线 close time。
统一 trace/fact read model 还保留 fixed-horizon outcome 承载字段：事件 `extra` 若携带
`outcomeHorizonMinutes`、`outcomeReturnBps`、`outcomeAlignedReturnBps`、
`outcomeMaxAdverseExcursionBps`、`outcomeLabel`、`outcomeEvaluatedAt`，则会映射为
`outcome_horizon_minutes`、`outcome_return_bps`、`outcome_aligned_return_bps`、
`outcome_max_adverse_excursion_bps`、`outcome_label`、`outcome_evaluated_at_ms`；对应
`outcome_mode` 为 `FIXED_HORIZON`，`risk_metric_type` 可为 `MAX_ADVERSE_EXCURSION`。
这些事件承载字段用于保存已经计算出的建议级固定窗口收益、方向对齐收益和 MAE；单个事件是否携带这些字段，
不代表当前模拟盘 KPI 已自动完成 fixed-horizon 计算。
`/api/cognition/kpi` 还会从统一建议级 read model `ads_decision_quality_fact` 聚合闭环覆盖率，
返回 `decisionQualityFactCount`、`decisionQualitySuggestionCount`、`decisionQualityFeedbackLinkedCount`、
`decisionQualityOutcomeLinkedCount`、`decisionQualityEvidenceLinkedCount`、`decisionQualityFeedbackLinkedRate`、
`decisionQualityOutcomeLinkedRate`、`decisionQualityEvidenceLinkedRate`、
`decisionQualityModelSignalSuggestionCount`、`decisionQualityModelSignalOutcomeLinkedCount` 与
`decisionQualityModelSignalOutcomeLinkedRate`、`decisionQualityScopeSymbol`、
`decisionQualityScopeOutcomeHorizonMinutes`、`decisionQualityScopeLookbackHours`、
`decisionQualityScopeWindowAnchor`、`decisionQualityScopeSignalSource`、
`decisionQualityScopeStrategyType`、`decisionQualityScopeInterval`、`decisionQualityScopeAccountId`，并返回
`decisionQualityReadinessStatus`、`decisionQualityReadinessReason`、`decisionQualityMinSuggestionCount`、
`decisionQualityMaxSyntheticOutcomeRate`、`decisionQualitySyntheticOutcomeRate` 与结构化来源分层
`decisionQualitySourceBreakdown`。其中 `has_suggestion` 的 fact
作为闭环分母，`has_feedback`、`has_outcome`、`has_evidence_interaction` 分别表示同一 `decisionTraceId`
是否已经关联人工反馈、outcome 锚点与证据交互。这些字段只衡量建议级链路是否闭合，不代表收益质量，
也不会触发任何自动交易、策略参数变更、通知发送或资金动作。`decision_source=MODEL_SIGNAL` 的来源分层字段
只衡量模型信号建议是否已经关联 outcome 锚点，避免模型信号的后验覆盖被全链路总闭合率掩盖。
`decisionQualityReadinessStatus` 是只读解释状态，可取 `READY`、`INSUFFICIENT_SAMPLE`、`NO_OUTCOME`、
`HIGH_SYNTHETIC`；当前阈值为最小建议样本数 `decisionQualityMinSuggestionCount=30` 与最大
SYNTHETIC outcome 比例 `decisionQualityMaxSyntheticOutcomeRate=0.20`。该状态只用于提示样本量和
合成暴露风险，不是 ReleaseGate，不会阻断发布、不会改配置，也不会触发任何自动执行。
请求参数 `decisionQualityWindowAnchor` 可选 `DECISION_TRIGGER_TS_MS`（默认）或
`OUTCOME_EVALUATED_AT_MS`。前者表示 `decisionQualityLookbackHours` 按建议触发时间
`decision_trigger_ts_ms` 过滤，适合回答“最近触发的建议质量”；后者表示同一 lookback 按
`outcome_evaluated_at_ms` 过滤且要求完成时间非空，适合回答“最近完成 outcome 的建议质量”。
响应字段 `decisionQualityScopeWindowAnchor` 会回显同一枚举值，用于确认本次 KPI 聚合实际采用的窗口锚点。
该参数只切换只读聚合窗口锚点，不新增写入、不改变 outcome 计算、不触发 ReleaseGate 或任何自动执行。
同一只读聚合还返回 outcome 完成时间透明度字段：`decisionQualityOutcomeEvaluatedCount`、
`decisionQualityOutcomeEvaluationCoverageRate`、`decisionQualityOutcomeEvaluationInvalidCount`、
`decisionQualityOutcomeEvaluationInvalidRate`、`decisionQualityAvgOutcomeEvaluationLagMs` 与
`decisionQualityLatestOutcomeEvaluatedAtMs`。这些字段来自 `ads_decision_quality_fact.outcome_evaluated_at_ms`，
用于说明已闭合 outcome 中有多少具备完成评估时间、完成时间覆盖率、从 `decision_trigger_ts_ms`
到完成评估的平均滞后以及最近完成评估时间；若 `outcome_evaluated_at_ms < decision_trigger_ts_ms`，
该样本会进入时序异常计数和异常率，平均滞后与最近完成时间只统计 `outcome_evaluated_at_ms >= decision_trigger_ts_ms`
的非负时序样本，避免脏时间戳污染完成时延；它们不改变当前 `decisionQualityLookbackHours` 的触发时间窗口口径，
也不是 outcome 完成时间筛选或 ReleaseGate。
`decisionQualitySourceBreakdown` 是按 `GROUP BY decision_source` 生成的来源级列表，每行包含
`decisionSource`、`suggestionCount`、`feedbackLinkedCount`、`outcomeLinkedCount`、`evidenceLinkedCount`、
`feedbackLinkedRate`、`outcomeLinkedRate`、`evidenceLinkedRate`、`previousSuggestionCount`、
`previousOutcomeLinkedCount`、`previousOutcomeLinkedRate`、`outcomeLinkedRateDelta`、
`previousOutcomeHitRate`、`outcomeHitRateDelta`、`previousAvgOutcomeAlignedReturnBps`、
`avgOutcomeAlignedReturnBpsDelta`、`previousAvgOutcomeMaeBps`、`avgOutcomeMaeBpsDelta`、
`previousOutcomeReturnSampleCount`、`previousOutcomeMaeSampleCount`、`outcomeHitRate`、
`avgOutcomeAlignedReturnBps`、`avgOutcomeMaeBps`、`outcomeReturnSampleCount`、
`outcomeMaeSampleCount`、`p10OutcomeAlignedReturnBps`、`p50OutcomeAlignedReturnBps`、
`p95OutcomeMaeBps`、`observedOutcomeCount`、`derivedOutcomeCount`、
`syntheticOutcomeCount`、`syntheticOutcomeRate`、`readinessStatus`、`readinessReason`、
`minSuggestionCount` 与 `maxSyntheticOutcomeRate`；其中 outcome 质量字段只在该来源已经闭合到 outcome 时
作为来源级结果质量摘要，分别表示 outcome 命中率、平均方向对齐收益 bps 与平均 MAE bps；
`previousSuggestionCount`、`previousOutcomeLinkedCount`、`previousOutcomeLinkedRate` 与
`outcomeLinkedRateDelta` 仅在请求传入 `decisionQualityLookbackHours` 时表示上一等长窗口的建议数、
outcome 闭合数、outcome 闭合率和当前窗口相对上一等长窗口的变化量；未传 lookback 时这些字段返回 0，
用于避免静态来源聚合被误读为趋势判断；
`previousOutcomeHitRate`、`outcomeHitRateDelta`、`previousAvgOutcomeAlignedReturnBps`、
`avgOutcomeAlignedReturnBpsDelta`、`previousAvgOutcomeMaeBps`、`avgOutcomeMaeBpsDelta`、
`previousOutcomeReturnSampleCount` 与 `previousOutcomeMaeSampleCount` 表示上一窗口结果质量、
当前窗口相对上一窗口的结果质量变化量，以及上一窗口收益/MAE 非空样本数；MAE 变化量为当前平均 MAE
减上一窗口平均 MAE，正数表示平均最大不利波动变大；
分位数字段分别表示方向对齐收益 P10、方向对齐收益 P50 与 MAE P95，用于暴露均值可能掩盖的收益左尾和尾部风险；
`outcomeReturnSampleCount` 与 `outcomeMaeSampleCount` 是对应收益/MAE 分布样本数，用于避免少量非空样本的分位数被误读为高置信分布；
provenance 字段按 `outcome_provenance` 暴露 OBSERVED / DERIVED / SYNTHETIC outcome 数量与
SYNTHETIC 暴露率，避免派生或模拟结果被误读为同等可信的真实观测。
来源级只读状态使用与总体建议级状态相同的解释口径：样本数低于 `minSuggestionCount` 时优先标记
`INSUFFICIENT_SAMPLE`，样本足够但 outcome 缺失时标记 `NO_OUTCOME`，SYNTHETIC outcome 比例超过
`maxSyntheticOutcomeRate` 时标记 `HIGH_SYNTHETIC`，否则为 `READY`；这些状态只用于指出来源级样本量、
结果缺失或合成暴露风险，不是来源级 ReleaseGate，也不会阻断发布或触发自动执行。
这些质量与 provenance 字段仍然来自统一建议级 read model 的只读聚合，不代表真实收益承诺，也不会触发自动交易。
后续新增来源对比应优先扩展该列表，避免继续为每个来源堆顶层字段。
同一响应还返回 `decisionQualityHorizonBreakdown`。该列表来自
`ads_decision_quality_horizon_fact`，一行对应一个 `decisionSource + outcomeHorizonMinutes`，不会把同一
`decisionTraceId` 的 1m/5m/30m outcome 压成最新一条。每行公开 `sampleCount`、`hitCount`、`hitRate`、
`hitRateCiLower/Upper`、`avgGrossAlignedReturnBps`、`avgNetAlignedReturnBps`、
`avgBuyHoldNetReturnBps`、`excessNetReturnVsBuyHoldBps`、`netReturnStddevBps`、
`meanNetReturnCiLowerBps/UpperBps`、净收益 P10/P50/P90、MAE 均值/P95、当前与上一等长窗口样本和均值漂移。
统计分母只包含收益字段完整且 `outcomeProvenance != SYNTHETIC` 的 outcome；排除数量通过
`excludedSyntheticCount` 公开。默认最小样本数 30、假设往返成本 10 bps、均值漂移告警阈值 20 bps，均由
环境变量显式配置。命中率区间采用 Wilson 95% 区间，均值区间采用样本标准差的 95% 正态近似；买入持有
基准使用相同决策时间锚点的原始标的收益并扣除同一往返成本。`statisticalStatus` 只可为
`READY / INSUFFICIENT_SAMPLE / NO_ELIGIBLE_OUTCOME`；`driftStatus` 只可为
`NOT_EVALUATED / STABLE / WARNING`，且仅当传入 lookback 且当前、上一等长窗口都达到最小样本数时评估。
这些字段是只读统计解释，不是收益承诺，不触发 ReleaseGate、模型晋升、参数变更或交易执行。
当前统一 read model 的 `decisionSource` 只读来源桶可取 `AGENT_CHAT`、`PAPER_TRADING`、`ALERT_WHY`、
`MODEL_SIGNAL` 或 `UNKNOWN`；其中 `UNKNOWN` 表示事件暂未能归入已知建议来源桶。该字段只用于分层解释和
客户端类型处理，不允许作为交易、参数变更、通知发送或 ReleaseGate 阻断动作的触发条件。
统一 trace/fact read model 还会把模型信号链路纳入同一建议级口径：`ads_model_signal_1m` 会被映射为
`MODEL_SIGNAL` 来源的 `model_signal` 建议事件，`ads_signal_outcome_eval_1m` 会被映射为同一
`decisionTraceId` 下的 `model_signal_outcome` outcome 事件，并把固定窗口收益、方向对齐收益与 MAE
映射到 `outcome_return_bps`、`outcome_aligned_return_bps` 与 `outcome_max_adverse_excursion_bps`。
这只是只读统一视图，不写回 KPI 事件，不改变模型信号生成、后验评估或任何交易执行路径。
`/api/cognition/kpi` 还会从只读 read model `ads_paper_trading_fixed_horizon_outcome_1m` 聚合模拟盘 1m 固定窗口回放质量，
返回 `paperTradingFixedHorizonOutcomeCount`、`paperTradingFixedHorizonHitRate`、
`paperTradingFixedHorizonAvgReturnBps`、`paperTradingFixedHorizonAvgAlignedReturnBps`、
`paperTradingFixedHorizonAvgMaeBps`、`paperTradingFixedHorizonOutcomeMode=FIXED_HORIZON` 与
`paperTradingFixedHorizonRiskMetricType=MAX_ADVERSE_EXCURSION`。这些字段来自既有 K 线事实的只读回放，
只纳入 `REALTIME_KLINE` / `REALTIME` 且 `lastBarTimestamp` 对齐 1m open time 的建议，不会纳入 `MANUAL_DEBUG` 或 `FUSED_TICKER`；
入场与结算各按交易对和分钟选取当前最高数据版本的整根 K 线，后台尚未合并的旧版本不参与计算。
评估完成时间使用 exit bar close 时间，不是查询时刻；不会写回原始 KPI 事件，不代表真实成交或真实资金收益，
也不会触发任何自动交易、策略参数变更、通知发送或资金动作。
`outcome_label` 的固定窗口命中口径为：BUY: `return_bps > 0` 为 `HIT`、`return_bps < 0` 为 `MISS`，
`return_bps = 0` 为 `NEUTRAL`；SELL: `return_bps < 0` 为 `HIT`、`return_bps > 0` 为 `MISS`，
`return_bps = 0` 为 `NEUTRAL`；HOLD: 仅 `return_bps = 0` 为 `HIT`，否则为 `MISS`。
`paperTradingFixedHorizonHitRate` 以 `outcome_label='HIT'` 的样本数除以所有 fixed-horizon outcome 样本数，
不按收益非空样本另设分母。
当 `paperTradingFixedHorizonOutcomeCount` 样本数为 0 时，`paperTradingFixedHorizonHitRate`、
`paperTradingFixedHorizonAvgReturnBps`、`paperTradingFixedHorizonAvgAlignedReturnBps` 与
`paperTradingFixedHorizonAvgMaeBps` 会返回 0；这些 0 值只表示暂无完成回放样本，不代表命中率、
收益或 MAE 的真实表现为 0。
同一响应还返回 `paperTradingFixedHorizonReadinessStatus` 与
`paperTradingFixedHorizonReadinessReason`，用于区分 fixed-horizon 只读回放状态：
`READY / NO_SAMPLE / UNAVAILABLE`。`READY` 表示读模型查询成功且已有 completed fixed-horizon 样本；
`NO_SAMPLE` 表示读模型查询成功但当前过滤范围内没有完成回放样本；`UNAVAILABLE` 表示
`ads_paper_trading_fixed_horizon_outcome_1m` 读模型不可用或查询失败，此时上述 0 值仍只代表降级占位，
不能解释为真实质量为 0。
`ads_paper_trading_fixed_horizon_outcome_1m` 的 fixed-horizon outcome 会汇入 `ads_decision_quality_fact`，
在统一来源分层中作为 `PAPER_TRADING` / `OUTCOME` 参与 `has_outcome`、收益、MAE、provenance 与完成时间统计；
这只是只读 join 结果，不物化写回 KPI 事件，也不改变模拟盘撮合或任何执行边界。
同一响应还返回 `paperTradingTraceableCount` 与 `paperTradingTraceableRate`，用于衡量
`paper_trading_signal` 事件中同时具备非空 `decisionTraceId` 与正数 `decisionTriggerTimestamp`
的可回放锚点覆盖率；该指标只说明事件是否具备后续回放/对账所需关联锚点，不表示建议收益已经按固定 horizon
完成评估。
当模拟盘事件携带 `resultTotalReturnPct`、`resultMaxDrawdownPct`、`resultWinRatePct` 等模拟结果字段时，
同一响应还返回 `paperTradingOutcomeCount`、`paperTradingAvgReturnPct`、
`paperTradingAvgMaxDrawdownPct`、`paperTradingAvgWinRatePct`，用于展示模拟盘建议结果的首版观测口径；
当事件同时携带 BUY/SELL `signal` 与模拟收益结果时，还返回 `paperTradingDirectionEvaluatedCount`、
`paperTradingDirectionHitCount`、`paperTradingDirectionHitRate`，其中 BUY 对应模拟收益大于 0、SELL 对应模拟收益小于 0
才计为方向命中。当事件携带 `resultMaxDrawdownPct` 时，还返回 `paperTradingRiskEvaluatedCount`、
`paperTradingRiskBreachCount`、`paperTradingRiskBreachRate`、`paperTradingRiskBreachThresholdPct`；
首版风险越界口径为模拟最大回撤绝对值达到 2.0%。响应同时返回 `paperTradingOutcomeMode` 与
`paperTradingRiskMetricType`：当前 outcome 口径为 `CUMULATIVE_SNAPSHOT`，表示事件携带的是模拟账户累计快照结果，
不是单条建议发出后的固定 horizon outcome；当前风险口径为 `SNAPSHOT_MAX_DRAWDOWN`，表示使用累计最大回撤快照，
不是 Max Adverse Excursion。统一 trace/fact read model 会把这些模拟结果的 `outcome_provenance`
标记为 `SYNTHETIC`；这些字段仍然只代表 paper trading / backtest engine 的模拟结果，不是实盘收益，
也不会触发任何自动交易、策略参数变更、通知发送或资金动作。

## 5. 实时通道（WebSocket / STOMP）

- 端点：`/ws`（SockJS），CONNECT 时通过 `Authorization: Bearer <accessToken>` 鉴权。
- Broker 前缀：`/topic`、`/queue`；应用前缀：`/app`（[`config/WebSocketConfig.java`](src/main/java/com/crypto/api/config/WebSocketConfig.java)）。
- 核心订阅主题：

| Topic | 内容 |
|---|---|
| `/topic/tenant/{tenantId}/alerts` | 工作区共享告警；无 userId |
| `/topic/tenant/{tenantId}/user/{userId}/alerts` | 用户私有告警；两个范围必须匹配认证主体 |
| `/topic/tenant/{tenantId}/alert-brief` | 工作区共享告警简报 |
| `/topic/tenant/{tenantId}/user/{userId}/alert-brief` | 用户私有告警简报 |
| `/topic/alerts`、`/topic/alert-brief` | 仅适用于显式公共载荷，禁止私有内容降级广播 |
| `/topic/arbitrage` | 套利机会 |
| `/topic/price/{symbol}` | 行情/价格 |
| `/topic/dq-quarantine`、`/topic/dq` | 数据质量隔离/事件 |
| `/user/queue/notifications` | 当前用户通知 |

WebSocket 仅用于服务端推送，客户端 STOMP `SEND` 被拒绝；已读、解除、统计等命令使用 REST。
已移除未被前端调用、且缺少 HTTP SecurityContext 的旧 `/app/alerts/*` 命令和 `/app/heartbeat`。
连接心跳由 STOMP 协议协商，不需要业务广播。私有 Topic 变更要求 API 与前端同批更新，禁止双播泄漏。

`/topic/alert-brief` payload 会携带 `evidenceRefs`，每个证据引用的 `provenance` 只能是
`OBSERVED`、`DERIVED` 或 `SYNTHETIC`。若 Java API 收到 sidecar 返回的未声明 provenance，会在持久化和推送前
降级为 `DERIVED`，同时保留 `originalProvenance` 并设置 `provenanceWarning=INVALID_PROVENANCE_NORMALIZED`；
前端应继续对 `SYNTHETIC` 视觉降权，并把带 warning 的证据按派生证据审慎展示。

简报 payload 同时携带 `grounded`、`evidenceCount` 与 `dataMissingReason`。失败或空返回的工具步骤不计入
`evidenceCount`，也不得标记为 `OBSERVED`；当所有项目工具均不可用时，`grounded=false`、
`evidenceCount=0`，`dataMissingReason` 使用低基数状态 `project_evidence_unavailable`、
`project_evidence_timeout`、`project_evidence_empty` 或 `missing_project_evidence`。此时 `evidenceRefs`
可包含 `type=evidence_unavailable`、`provenance=DERIVED` 的审计锚点，用于关联简报生成记录，但该锚点不代表市场观测证据。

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

### 模型信号证据合同

`GET /api/internal/model/prediction?symbol=BTC-USDT&ts=<ISO8601>` 与 Why 的
`MODEL_PREDICTION` 节点共用 `ModelPredictionSourceImpl.predictionAt`，只读
`ads_model_signal_active_1m`；按 `ts <= 请求时刻` 筛选，按 `ts DESC, updated_at DESC`
选最新记录。该查询不是“当时可知”保证：尚未按 availableAt 冻结修订版本。

规范字段为 `symbol`、`model_name`、`signal`、`score`、`score_semantics`、
`gate_status`、`gate_action`、`recommendation_status`、`model_version`、`feature_version`、
`ts`、`timeframe`、`source`、`provenance`。`ts` 使用带 `Z` 的 UTC 字符串，缺失保持 null；
`source=ads_model_signal_active_1m`、`provenance=DERIVED`，不是交易所直接观测。
当前 active 表未保存评分语义，故 `score_semantics=UNKNOWN`；不得根据模型名称把历史记录
标成概率或当前线性模型的未校准分数。`score=0` 是有效数值，不得替换成 0.5。

内部接口暂保留 `signal_time=ts`、`prediction_score=score`、`label=signal` 三个旧别名；
Why 节点与新消费者使用规范字段。无样本返回 HTTP 404 `no_prediction`，查询失败返回
HTTP 503 `internal_data_unavailable` 与脱敏 `errorType`，不得把失败伪装成无样本。
Why 响应新增 `collection_status`（Java 拥有，模型返回值不能覆盖），按节点类型报告本次查询状态：
`RETURNED` 非空返回、`EMPTY` 空匹配、`UNAVAILABLE` 不可用、`TIMEOUT` 超时、`BUSY` 收集器拒绝任务。
字段缺失视为未知，`RETURNED` 不等于证据质量合格；不可用不能解释成“市场事件未发生”。
本地降级摘要仅列出实际证据及来源标记，`drivers`、`counter_evidence`、`analogies` 为显式空列表；
案例原始数据仍在 `nodes` 中供复核，不以节点重要程度生成置信度/相似度，也不把模型节点自动当作反证。
引用校验允许空驱动列表，但仍拒绝缺失字段、空主张和不存在的引用；无证据的本地错误说明不伪造占位引用。
Java→Sidecar 请求使用 `collectionStatus`，Python 同时接受蛇形字段；前端以折叠详情展示每路状态。
收集器只能分类已暴露的异常，底层来源自行吞掉异常的剩余路径仍需逐项审查。
跨 Java/Python/Vue 的共享测试样例见
[`model-prediction.json`](src/test/resources/contracts/model-prediction.json)。

### 内部端点与失败约定

集合事实 `/kline`、`/alerts`、`/arbitrage`、`/onchain`、`/suspect`、`/cases/recall`
成功时均保留数据数组、`count`、`source`、`provenance`，Python 不再拆出数组后重造信封。
当前来源分别为 `canonical-kline`、`mysql/alert_record`、`clickhouse/ads_arbitrage_alerts`、
`clickhouse/dwd_onchain_transfer_norm`、`clickhouse/ads_dq_suspect_events`、`postgres/cog_case_library`；
聚合/规则/规范化结果标记 DERIVED，不能把内部查询成功等同交易所原始观测。
`/feature/snapshot` 声明 `clickhouse/ads_feature_snapshot_1m`；真实盘口声明
`redis/depth-snapshot/<exchange>`；事实读取不再生成合成盘口。
Agent 的统一来源/结构门槛拒绝未知/合成来源、错误/不可用、元数据空壳、数量不符及嵌套跨标的；
同一门槛用于回答、SSE 证据、动态图表和自动简报引用。真实零值保留。
`retrievedAt` 是来源读取时刻（缺失时 Sidecar 只补本次检索时间），不是事件时刻或 availableAt；
除下述盘口结构/时钟校验外，其他来源质量与全局历史当时可知、逐项结论支持仍未完成。
Java/Python 共用 [`arbitrage-evidence.json`](src/test/resources/contracts/arbitrage-evidence.json) 验证信封。

- 前缀 `/api/internal`（[`InternalDataController`](src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java)），
  以 `X-Internal-Token` 鉴权，仅供 Python Sidecar 回调拉数：`/kline` `/alerts` `/arbitrage` `/onchain`
  `/model/prediction` `/model/outcome/hit-rate` `/feature/snapshot` `/orderbook` `/suspect` `/ops/runtime`
  `/cases/recall` 等；反事实回放只由公开 Java `/api/cognition/sandbox/replay` 提供。
  内部 grounding 工具失败响应应逐步收敛为稳定错误码和低基数异常类型，避免把 SQL、token、payload 或底层异常 message
  传给 Python sidecar；`/kline` 失败时返回 `error=internal_data_unavailable` 与 `errorType`，并保留空 `klines`；
  `/alerts` 失败时返回空 `alerts`、`count=0`、`error=internal_data_unavailable` 与 `errorType`；
  `/alert/{alertId}` 失败时保留 404 `alert_not_found`，500 失败返回 `error=internal_data_unavailable` 与 `errorType`；
  `/arbitrage` 失败时返回空 `events`、`count=0`、`error=internal_data_unavailable` 与 `errorType`；
  `/onchain` 失败时返回空 `events`、`count=0`、`error=internal_data_unavailable` 与 `errorType`；
  `/feature/snapshot` 失败时返回 HTTP 500、`error=internal_data_unavailable` 与 `errorType`；
  `/model/prediction` 失败时返回 HTTP 503、`error=internal_data_unavailable` 与 `errorType`；
  `/model/outcome/hit-rate` 失败时返回 `historicalHitRate=null`、`error=internal_data_unavailable`
  与 `errorType`；
  `/orderbook` 复用 `OrderbookSource`，仅读取 Redis 最新真实 top-N 快照；成功必须包含
  `available=true`、`qualityStatus=PASSED`、`provenance=OBSERVED`、`synthetic=false`。
  无样本、坏快照、过期、未来或锚点之后数据返回 HTTP 200 的 `available=false`、
  `qualityStatus=REJECTED` 和稳定 `missingReason`，不返回 bids/asks/liquidity；基础设施故障为
  HTTP 503、`error=internal_data_unavailable` 与脱敏 `errorType`。旧空 Map 兼容路径仍为 404。
  `/suspect` 失败时返回空 `events`、`count=0`、`error=internal_data_unavailable` 与 `errorType`；
  `/cases/recall` 失败时返回空 `cases`、`count=0`、`error=internal_data_unavailable` 与 `errorType`。
  `/ops/runtime` 是只读运行态证据包，聚合 release gate、pipeline、scheduler、freshness 与 source health，
  供 Python Agent 回答数据质量/运维问题时 grounding 使用，不执行任何调度、修复或参数变更；单个运行态
  signal 读取失败时仅该 signal 返回 `status=UNAVAILABLE`、`error=internal_data_unavailable` 与 `errorType`，
  顶层证据包和其他可用 signal 保持返回。

盘口时间字段 `observedAt/receivedAt/retrievedAt/anchorAt` 使用带 UTC `Z` 的 ISO 8601。
`timeSource=EXCHANGE` 才有真实 observedAt；`RECEIVED` 时 observedAt=null，旧消息 UNKNOWN 被拒绝。
`timestamp/asOf` 是 epoch 毫秒的兼容快照时钟，不是历史可见性声明；`availableAt=null` 表示未记录。
`qualityScope=TOP_N_STRUCTURE_AND_REQUEST_TIME` 仅证明双边有序、正价格/数量、不交叉、标的/交易所一致，
以及快照/接收/锚点/读取时序和 `freshnessLimitMs` 校验；不证明跨源一致或全量订单簿完整。
`staleness` 是读取时刻减快照时钟的毫秒数。价格/绝对价差以报价币计，档位数量/深度以基础币计，
relativeSpread/imbalance1pct 是比例，不是百分数。
Java/Python 共用 [`orderbook-evidence.json`](src/test/resources/contracts/orderbook-evidence.json)；
Python 保留来源元信息，Why 不将 available=false 的盘口加入证据图。滚动更新先部署消费者
（Flink/API/Sidecar），再部署 collector，避免旧反序列化器拒绝新增字段。
旧 Redis 消息缺少 eventTimeSource 时不会被补造为交易所时钟，需等待新快照替换或原 TTL 过期。
- 反向：api-service 与 crypto-cognition 调 Python Sidecar 时统一走 **`/api/cognition/*`**（无版本号），
  例如 `/api/cognition/agent/chat`、`/api/cognition/why/analyze`、`/api/cognition/cep/compile`。

## 8. OpenAPI / Swagger

- 运行期可取机读规格：`GET /v3/api-docs`；开发环境开放 Swagger UI（`/swagger-ui.html`）。
- 契约测试（`src/test/java/com/crypto/api/openapi/*OpenApiContractTest`）会校验：规范路径存在且未弃用、
  且**任何 `/api/vN` 别名都不在规格中**。

### 8.1 API.md 与 OpenAPI baseline 对齐清单

下列精确路径来自 `crypto-api-service/api-baseline/openapi-*-baseline.json`。`tests/test_api_docs_contract.py`
要求每条 baseline 路径在本文显式出现，避免人工联调文档与 CI 契约门禁漂移。

- market：`/api/market/24h/{symbol}`、`/api/market/data`、`/api/market/funding-rates/{symbol}`、`/api/market/kline`、`/api/market/kline/{symbol}`、`/api/market/list`、`/api/market/overview`、`/api/market/price`、`/api/market/price/{symbol}`、`/api/market/refresh/{symbol}`、`/api/market/spread`、`/api/market/statistics`、`/api/market/symbols`
- analysis：`/api/analysis/anomaly`、`/api/analysis/anomaly/{symbol}`、`/api/analysis/attribution/{runId}`、`/api/analysis/backtest/runs/recent`、`/api/analysis/correlation`、`/api/analysis/dq/quarantine`、`/api/analysis/drift`、`/api/analysis/factors`、`/api/analysis/indicators/{symbol}`、`/api/analysis/levels/{symbol}`、`/api/analysis/model/drift`、`/api/analysis/model/gate`、`/api/analysis/model/governance`、`/api/analysis/model/outcomes`、`/api/analysis/model/registry/approve`、`/api/analysis/model/registry/promote`、`/api/analysis/model/registry/register`、`/api/analysis/model/registry/rollback`、`/api/analysis/model/scorecard`、`/api/analysis/model/signals`、`/api/analysis/onchain/exchange-flow`、`/api/analysis/overview`、`/api/analysis/quality-report`、`/api/analysis/report/{symbol}`、`/api/analysis/risk/decision`、`/api/analysis/sentiment/{symbol}`、`/api/analysis/timeframe/confluence`、`/api/analysis/trend/{symbol}`、`/api/analysis/volatility/{symbol}`
- backtests：`/api/backtests/runs`、`/api/backtests/runs/{runId}`、`/api/backtests/runs/{runId}/equity`、`/api/backtests/runs/{runId}/trades`、`/api/backtests/strategies`
- paper-trading：`/api/paper-trading/accounts`、`/api/paper-trading/accounts/{accountId}`、`/api/paper-trading/accounts/{accountId}/bars`、`/api/paper-trading/accounts/{accountId}/feed/realtime`、`/api/paper-trading/accounts/{accountId}/performance`、`/api/paper-trading/accounts/{accountId}/trades`
- cognition：`/api/cognition/cep/compile`、`/api/cognition/cep/dryrun`、`/api/cognition/chat`、`/api/cognition/chat/stream`、`/api/cognition/chat/sessions`、`/api/cognition/chat/sessions/{sessionId}`、`/api/cognition/chat/sessions/{sessionId}/messages`、`/api/cognition/diagnose`、`/api/cognition/feedback`、`/api/cognition/kpi`、`/api/cognition/kpi/event`、`/api/cognition/ops/diagnose`、`/api/cognition/report/monthly`、`/api/cognition/sandbox/gallery`、`/api/cognition/sandbox/gallery/{id}/like`、`/api/cognition/sandbox/replay`、`/api/cognition/sandbox/share`、`/api/cognition/scaling/suggestions`、`/api/cognition/why/{alertId}`
- monitor：`/api/monitor/clickhouse/stats`、`/api/monitor/dq`、`/api/monitor/dq/autonomy`、`/api/monitor/dq/incident`、`/api/monitor/dq/incident/ack`、`/api/monitor/dq/incident/ack/history`、`/api/monitor/dq/incident/lifecycle/history`、`/api/monitor/dq/remediation`、`/api/monitor/dq/remediation/history`、`/api/monitor/dq/remediation/manual`、`/api/monitor/dq/remediation/manual/history`、`/api/monitor/dq/remediation/manual/release`、`/api/monitor/dq/suspect`、`/api/monitor/dq/trend`、`/api/monitor/flink/jobs`、`/api/monitor/freshness`、`/api/monitor/kafka/stats`、`/api/monitor/latency`、`/api/monitor/overview`、`/api/monitor/pipeline`、`/api/monitor/redis/stats`、`/api/monitor/release-gate`、`/api/monitor/scheduler`、`/api/monitor/scheduler/stats`、`/api/monitor/sources`、`/api/monitor/sources/trend`、`/api/monitor/throughput`
