# CryptoGuard 规划与实现落地审查

> 审查日期：2026-08-09<br>
> 源码基线：`codex/frontend-optimization@2a90ba1` + 当前暂存实现<br>
> 证据范围：源码、配置、离线构建、单元/集成/契约/浏览器测试，以及 CI 配置和静态合同核验；“本地门禁通过”不等同于 GitHub Actions 全作业通过。Docker daemon 不可用，因此 API image build 与 packaged trainer smoke 未在本地执行。

## 1. 结论

当前规划的大部分离线开发项已经有真实实现，不是空框架；实施包证据统一收口在
[`implementation-evidence-ledger.md`](../plans/implementation-evidence-ledger.md)，路线图只保留优先级和当前决策，
防止已完成、部分完成、尚未开始和依赖真实环境的事项混在一起。审查发现的模型状态机、E2E 隔离、用户资源越权、
Sidecar 会话所有权以及训练/影子执行边界缺陷已在同轮关闭；B5 已具备默认关闭、人工触发、candidate-only 注册和
只读 shadow 的离线控制面，但真实训练与样本门槛仍是运行时事项，不能由接口或 mock 冒充完整重训闭环。

规划状态统一使用以下口径：

- `IMPLEMENTED_OFFLINE`：生产入口、边界和离线自动化证据齐备，真实运行另验。
- `PARTIAL`：已有真实实现，但验收链、消费者或关键约束未闭合。
- `PLANNED`：尚未实现，不以路由、配置或说明文档冒充完成。
- `RUNTIME_PENDING`：离线代码已完成，结论必须等待真实凭据、真实数据或持续运行。
- `OPTIONAL`：有明确触发条件，没有触发前不进入当前开发队列。

## 2. 拓展与纵深追踪矩阵

| 条目 | 审查状态 | 主要实现与测试证据 | 真实剩余 |
|---|---|---|---|
| A1 深度流动性 | IMPLEMENTED_OFFLINE | `DepthLiquidityJob`、`DepthLiquidityClickHouseSink`、`dws_depth_liquidity_1m`、条件 ReleaseGate 与作业测试 | 小流量盘口、checkpoint 恢复和告警送达 |
| A2 资金费率/基差 | IMPLEMENTED_OFFLINE | `FundingRateScheduler`、`dws_funding_rate_1h`、`query_funding_rate`、Market 费率/基差趋势卡片、开关与契约测试 | 30 天连续性、真实翻转告警 |
| A3 外送与摘要 | IMPLEMENTED_OFFLINE | `AlertNotificationRoutingService`、`AlertNotificationDigestScheduler`、Telegram/邮件/Webhook 契约与重试测试 | 真实提供方幂等和到达时延 |
| A4 模拟盘自动喂数 | IMPLEMENTED_OFFLINE | `PaperTradingAutoFeedScheduler`、协调器、`REALTIME_KLINE` 守卫和重复 Bar 测试 | 无人值守样本增长与多副本不双跑 |
| A5 案例索引/回标 | IMPLEMENTED_OFFLINE | `AlertCaseIndexService`、resolve/Why 接线与幂等测试 | 真实 pgvector 样本和召回质量 |
| A6 Agent SSE | IMPLEMENTED_OFFLINE + RUNTIME_PENDING | Python primary SSE 编排/turn ledger、Java 已认证透明代理、Vue `fetch` header 消费及 ADR/OpenAPI/API 合同已落地；完整 Sidecar suite 从 `/tmp` 执行并通过，A6 前端定向 29 项通过，完整 Maven reactor 退出码为 0 | 真实 PostgreSQL、LLM、代理缓冲、背压、长流 timeout、取消传播和容量 smoke |
| A7 suspect 闭环 | IMPLEMENTED_OFFLINE | common `DqSuspectEvent`、ClickHouse 查询、公开 API、DQ 工作台与契约测试 | 真实数据量下查询与去重观察 |
| B1 真实验收/30 天 | RUNTIME_PENDING | Sidecar 语义 outcome 指标和 ReleaseGate 已存在 | 路由级真实验证、长期运行和真实样本分母 |
| B2 多维信任 | IMPLEMENTED_OFFLINE | `CrossSourceValidator`、`TrustScoreRollingJob`、`FusionPriceEngine`、`RedisKeys` 和算法测试 | 历史回放与连续三源观测 |
| B3 决策质量统计 | IMPLEMENTED_OFFLINE | horizon fact、`DecisionQualityHorizonKpiQuery`、Wilson 区间、成本后收益和成对窗口测试 | 真实有效样本结论；风险阈值字段来源仍未定义 |
| B4 撮合口径 | IMPLEMENTED_OFFLINE | `PaperTradingEngine` 复用 `BacktestTradingEngine`，透明性契约测试覆盖重复 Bar | 真实历史数据质量不在离线结论内 |
| B5 模型重训闭环 | IMPLEMENTED_OFFLINE + RUNTIME_PENDING | 默认关闭的 ADMIN/OPS 固定 ClickHouse 训练、DB-time lease/fencing、candidate-only 注册、失败 artifact 清理和 read-only shadow 已具备离线控制面；完整 Maven reactor 1363 项通过，部署合同与严格模型 verifier 通过 | Docker daemon 不可用，API image/trainer smoke 与真实 MySQL mapper semantics 未本地执行；真实 5,000+ 标签、ClickHouse 资源 profile、三副本/RWX 准入、ingress disconnect 与人工 `APPROVED → ACTIVE` 仍待验收 |
| B6 评测对齐 | IMPLEMENTED_OFFLINE + RUNTIME_PENDING | promptfoo 与 `LLM_PRIMARY_*` 对齐并有防回退测试 | 真实凭据 L3 抽样与四率持续观测 |
| B7 多副本 | IMPLEMENTED_OFFLINE + RUNTIME_PENDING | Sidecar Deployment/Service/PDB/NetworkPolicy 和环境覆盖存在；stage API/前端 HPA 已覆盖 2 副本目标 | 双副本 24h、调度不双跑与故障接管 |
| B8 Redis 治理 | IMPLEMENTED_OFFLINE | `RedisKeys`、字符串/显式 JSON 值契约、生产源码回潮测试 | 升级窗口确认短 TTL 已覆盖 |
| B9 WebSocket ack | OPTIONAL | 当前广播结果只证明服务端本地调用，不证明客户端收到 | 仅在明确需要端到端投递确认时设计 ack/metrics |
| B10 E2E 扩容 | IMPLEMENTED_OFFLINE + RUNTIME_PENDING | `POST /api/backtests/runs/{runId}/paper-trading-account` 只从当前用户可访问的成功持久化 run 创建或幂等复用干净 `REALTIME` 模拟盘；来源字段、`source_owner_key` 并发唯一约束、API/OpenAPI 契约由完整 Maven reactor 覆盖，backend-free Playwright critical journeys 6 项通过，其中回测→模拟盘旅程验证无浏览器控制载荷且仅以 `accountId` 跳转 | 真实 MySQL 迁移、实时 K 线喂数、无数据解释与无人值守 outcome 样本 |
| B11 双写收敛 | PARTIAL + RUNTIME_PENDING | 已完成 reader/writer source inventory、K线/逐笔成交 characterization 合同与 static gate；现仍维持 legacy/canonical 双写 | 逐个 reader 的实测 parity、backfill/replay 恢复、30 天无意外 legacy reads 后才可另立停写/归档/TTL 包 |
| B12 工程卫生 | IMPLEMENTED_OFFLINE + RUNTIME_PENDING | crash-safe turn/training leases、exact binary migration definer、strict pinned OpenAPI validation、受限 DNS egress、源码规范、secret/generated hygiene 与最终独立复核均完成；Maven 1363 项、root governance 119 项、Sidecar/SDK/frontend/OpenAPI/model gates 通过 | Windows PowerShell/kubectl、Docker/Testcontainers、真实数据库/registry/目标集群证据保持 `RUNTIME_PENDING`；生产 bundle 仅在真实 release digests/ref 经人工 review 时生成 |

## 3. 前端规划追踪矩阵

| 阶段 | 审查状态 | 证据 | 未完成边界 |
|---|---|---|---|
| P0 视觉地基 | IMPLEMENTED_OFFLINE | token、亮暗主题、自托管字体、图表主题、设计守卫、单测和 mock Playwright | 固定环境全量亮暗截图基线未建 |
| P1 信息密度 | IMPLEMENTED_OFFLINE | provenance、数字排版、表格密度、空态和机器守卫 | 真实数据密度下仍需人工观察 |
| P2 微交互 | IMPLEMENTED_OFFLINE | 价格状态、连接叙事、`AnimatedNumber`、reduced-motion 和测试 | 真实高频数据下性能观察 |
| P3 关键旅程 | IMPLEMENTED_OFFLINE | 告警→Why→Chat、Dashboard 优先级、工作台五态矩阵，以及 backend-free critical journeys 6 项通过，其中包含回测→模拟盘连续旅程 | 真实后端、实时行情与持久化迁移仍需运行时验收 |
| P4 门面定制 | OPTIONAL / NOT_STARTED | 无已完成声明 | 只有 P0–P3 稳定且有明确收益假设时才启动 |
| 视觉回归与 `/design` | PLANNED | 当前只有 `page.screenshot` 产物，不是 `toHaveScreenshot` 基线；未发现 `/design` 路由 | 固定基线机器、截图版本策略和内部路由访问控制 |

前端确已在独立分支 `codex/frontend-optimization` 落地，原规划中“以后创建独立分支”的执行步骤已经失效。

## 4. 规划层已证实的问题

### P1（已修复）：模型治理状态机不能保证人工审批

- **证据**：`ModelVersionRegistry.registerModelArtifact` 接受任意 `status`，`ACTIVE` 会直接替换同角色活动版本；
  `promoteModelArtifact` 未要求目标处于 `APPROVED`；Controller 从请求体读取 `operator/approvedBy/promotedBy`。
- **失败方式**：OPS/ADMIN 可绕过审批直接激活模型，审计记录还可能把调用者伪装成任意操作人。
- **违反不变量**：B5 明确要求“scorecard 达标后仍需人工审批晋升，任何失败不得产生可晋升版本”。
- **最低修复**：注册只接受非活动预晋升状态；审批和晋升执行显式状态转换；审计操作者从认证上下文读取；
  非法转换失败关闭并有单元/安全集成测试。
- **落地结果**：注册只接受 `REGISTERED/TRAINED/CANDIDATE`；审批只接受训练/候选态，晋升只接受
  `APPROVED`，回滚只接受 `RETIRED`；操作者由认证上下文派生，非法转换测试和安全集成测试已通过。

### P1（已修复）：E2E 治理测试与浏览器隔离事实不一致

- **证据**：根级治理测试要求所有 spec 都包含认证和 socket 字符串，误把公开入口当受保护页；四个受保护主题
  spec 没有拦截 SockJS 模块与 `/ws/info`，会访问 Vite 后端代理。
- **失败方式**：公共页被迫加入无意义 mock，同时“声称无后端”的受保护用例实际产生后端连接错误。
- **最低修复**：显式分类 public/protected spec；共享一个受保护页无后端浏览器 mock；治理测试检查行为入口而非散落字符串。
- **落地结果**：新增共享 backend-free browser 隔离，四个主题 spec 不再访问真实 SockJS/STOMP；公开入口
  不再伪造认证依赖，根治理测试按 public/protected 责任检查。

### P2（已建立迁移准入）：B11 legacy 读方尚不能收敛

市场展示主路径已 canonical-first，但 `HistoryBackfillJob`、`InternalDataController`、
`BacktestDataService`、`ReplayValidationTool`、元数据和监控仍直接依赖 `kline_data/trade_details`。本轮已将完整清单、
K线逻辑键/时间边界/OHLCV 对比及逐笔 ODS/DWD 语义固定在
[`b11-legacy-dual-write-migration-design.md`](../plans/b11-legacy-dual-write-migration-design.md)，并由 source-level 合同阻止
双写 sink 或禁止项回潮；这**不是** reader 实测迁移完成。各读方通过 characterization 前，不得停双写或给 legacy 表设置淘汰 TTL。

### P2：当前文档固化易漂移计数和过期执行顺序

路线图的 spec 数、Git ahead 数、前端执行时机、Vue 组件数和路由数已与源码不一致。架构文档只保留稳定边界；
易变计数进入带日期审查并附重建命令，当前路线图只描述尚未完成的下一步。

## 5. 修正后的执行顺序

1. 模型治理状态机、E2E 无后端隔离、身份越权和会话存储数据安全 P1 已关闭；本轮可在当前环境执行的非 Docker 门禁已通过。API image build 与 packaged trainer smoke 未执行，不得据此宣称完整 CI 全绿。
2. 继续按 Java 公共契约/采集/Flink/认知/API、Python Sidecar/SDK、前端、数据与部署的顺序治理结构性债务；
   每个问题记录证据、失败方式、影响面和最小可靠修复。
3. 完成不依赖真实运行的高优先级修复、质量门禁和文档同步；不为追求“全绿”降低阈值或加入空壳。
4. 后置真实凭据 smoke、完整栈、多副本、30 天连续运行、真实模型训练和 B11 legacy 停写；A6 也只等待其明确的 PostgreSQL/LLM/代理/背压/timeout/取消运行时验收，不能退回计划态。
5. P4、WebSocket ack 仅在前置证据和收益假设成立时立项，不自动继承历史优先级。

## 6. 本轮离线延伸验收（2026-08-09）

本轮完成了当前环境可执行的离线门禁；CI 配置及静态部署合同已核验，但这不等同于完整 GitHub Actions 作业通过。Docker daemon 不可用，因此 API image build 与 packaged trainer smoke 未在本地执行；本机缺少 `onnx`，本地 trainer runtime 也未执行。

| 门禁 | 结果 |
|---|---|
| 完整 Maven reactor | 退出码 0 |
| Python Sidecar 全量测试 | 从 `/tmp` 执行以避免仓库本地 `.env` 自动加载；退出码 0，live golden-set 1 项因未提供真实 LLM 凭据按条件跳过 |
| Cognition SDK | 8 项通过 |
| 前端 lint / format | ESLint 零 warning；Prettier 通过 |
| 前端单元测试 | 79 个文件、383 项通过 |
| 前端生产构建 | Vite build 通过 |
| A6 前端定向测试 | 30 项通过 |
| Playwright core | 19 项通过 |
| Playwright critical journeys | 6 项通过 |
| 根治理测试 | 101 项通过 |
| 模型训练部署合同 | 4 项通过 |
| 模型 artifact verifier | PASS；警告缺失 `model_registry_manifest.json`，不代表 strict registry 校验完成 |
| API image build / packaged trainer smoke | 未执行：Docker daemon 不可用 |
| 本地 trainer runtime | 未执行：本地缺少 `onnx` |

这些结果支持 A6、B5 和 B10 的 `IMPLEMENTED_OFFLINE` 状态，但不提供真实运行结论。真实 PostgreSQL、ClickHouse、反向代理、SSE 长流及多副本运行证据继续标记为 `RUNTIME_PENDING`；静态部署合同、mock、backend-free 浏览器测试和 non-strict verifier PASS 均不得替代上述验收。`git diff --check` 已通过，只有既有文件的 CRLF→LF 提示；未进行破坏性的行尾重写。

## 7. 可复现命令

```bash
git rev-list --left-right --count origin/master...master
find crypto-frontend/tests/e2e -maxdepth 1 -name '*.spec.js'
rg -n '\btest\s*\(' crypto-frontend/tests/e2e --glob '*.spec.js'
rg -n 'kline_data|trade_details' crypto-api-service/src/main/java crypto-flink-jobs/src/main/java
rg -n 'SseEmitter|text/event-stream|EventSource' crypto-* --glob '!**/target/**' --glob '!**/node_modules/**'
python3 -m pytest tests -q
```
