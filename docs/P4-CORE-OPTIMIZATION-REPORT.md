# P4 核心优化任务报告

> 本报告是 P4 阶段的核心优化入口。P4 不以扩展新功能为目标，而是把 P0-P3 已经落地的实时分析、告警、Agent、数据质量、模拟盘、前端工作台与工程门禁，收敛成更可信、更可验证、更可维护的生产级闭环。
>
> 本报告不按文件行数定义治理成败。行数只能作为复杂区域定位信号，不能作为拆分、重构或质量判断的唯一标准。

---

## 1. 技术摘要

当前项目已经完成从“可运行平台”到“有治理能力的平台”的关键跃迁：本地最小栈可启动并登录，API 无版本号契约已固化，Python sidecar 承担 Agent 推理，P2 告警简报、SYNTHETIC 证据标识、纸面交易、P3 工程治理、CI 契约门禁与 ReleaseGate 已经形成基础。

P4 不应继续横向增加模块。最有价值的方向是把已有能力做成闭环：数据可信、证据可信、运行可信、决策可复盘。换句话说，P4 的目标不是“更大”，而是“更准、更稳、更可审查”。

本报告将 P4 收敛为 7 条核心任务：

1. 架构事实源统一。
2. Agent 严格证据化。
3. 告警证据链升级。
4. 纸面交易实时化。
5. 生产配置门禁。
6. 决策质量 KPI 闭环。
7. 热点模块治理。

这 7 条任务都能在当前代码中找到真实依据，也都能定义可验证的完成标准。P4 的最终验收不是“文档写完”，而是每条任务都有代码级守卫、测试、可观测指标或产品页面证据。

---

## 2. 当前事实基线

### 2.1 已完成基础

| 领域 | 当前事实 | 主要依据 |
| --- | --- | --- |
| 本地运行 | `local-minimal-up.sh` 已验证 API、前端、Python、ClickHouse、登录、Flink 核心作业 | `docs/P2-RUNTIME-VERIFICATION.md` |
| API 契约 | 对外接口保持 `/api/{resource}`，禁止 `/api/v1`、`/api/v2` | `crypto-api-service/API.md` |
| Agent 边界 | Chat/session 类路由 Python-primary，Java 侧有所有权注册表 | `CognitionRouteOwnership.java` |
| Python sidecar 安全 | `/ready` 与 `/api/cognition/**` 需要 `X-Internal-Token`，`/health` 与 `/metrics` 公开 | `crypto-cognition-py/app/security.py` |
| Java legacy LLM | Java LLM 默认禁用，需显式配置 `crypto.llm.legacy-java-enabled=true` | `LlmClient.java` |
| 数据质量 | DWD quality gate、去重、隔离队列、迟到事件计数已经落地 | `DwdEtlJob.java` |
| 发布门禁 | ReleaseGate 覆盖 schema、Flink、WS、collector、freshness、DQ、Kafka topic contract 等 | `ReleaseGateService.java` |
| 纸面交易 | 后端复用回测撮合与绩效计算，确保不接真实下单 | `PaperTradingService.java`、`PaperTradingEngine.java` |
| 前端治理 | 路由角色、核心 e2e、复杂组件拆分已有 P3 收口记录 | `docs/P3-IMPLEMENTATION-SPEC.md` |

### 2.2 当前未闭合的关键链路

| 闭环 | 当前状态 | P4 判断 |
| --- | --- | --- |
| Agent 回答闭环 | Prompt 要求先用工具，但实现允许无 tool_calls 时直接自由文本返回 | 需要硬约束 |
| 告警证据闭环 | brief 有 evidence refs，但 nodeId 是 `e0/e1` 临时编号 | 需要稳定 provenance |
| 模拟盘闭环 | API 支持写入 Bar，前端主要由人工输入实时 Bar | 需要接实时行情/信号 |
| 生产配置闭环 | Java/Python 有部分 prod fail-fast，本地脚本仍会写默认 admin 和 placeholder LLM | 需要环境隔离门禁 |
| 决策质量闭环 | 已有 outcome eval 表与模型 outcome 组件，但尚未作为产品级质量 KPI 主线 | 需要统一指标体系 |
| 文档事实闭环 | `crypto-cognition/README.md` 与当前 Python sidecar 方向冲突，SDK 仍出现 Multi-Agent 叙事 | 需要统一事实源 |
| 维护质量闭环 | 热点模块责任密度较高，console/告警残留仍可见 | 需要按风险和责任拆解 |

---

## 3. P4 总目标

P4 的总目标：

> 不扩展新模块，围绕现有能力完成“证据可信、运行可信、决策可复盘”的生产级闭环。

P4 完成后，系统应满足以下效果：

- 用户看到的每个重要分析结论，都能追溯到明确的数据源、工具调用、时间窗口和证据类型。
- Agent 不能绕过项目数据直接给金融判断。
- 高严重度告警不仅能生成简报，还能沉淀可复盘的证据与结果。
- 纸面交易不再只是手动演示，而是能接实时行情/信号，形成模拟决策结果。
- 生产环境不会误用本地默认密码、placeholder LLM、宽松数据库认证或开发 CORS。
- 决策质量可以被量化：命中率、误报率、采纳率、收益/回撤、延迟和数据新鲜度都有指标。
- 大模块治理以职责、测试和变更风险为准，不做机械拆分。

---

## 4. P4 核心任务矩阵

| 编号 | 任务 | 优先级 | 依赖 | 完成形态 |
| --- | --- | --- | --- | --- |
| P4-1 | 架构事实源统一 | P0 | 无 | 文档和 README 与当前代码一致，旧叙事明确标历史 |
| P4-2 | Agent 严格证据化 | P0 | P4-1 可并行 | Agent 无工具证据不得输出金融判断 |
| P4-3 | 告警证据链升级 | P0 | P4-2 | brief evidence refs 绑定稳定证据节点 |
| P4-4 | 纸面交易实时化 | P1 | P4-3 可并行 | 模拟盘可接实时行情/信号流 |
| P4-5 | 生产配置门禁 | P0 | 无 | prod profile 禁止开发默认值 |
| P4-6 | 决策质量 KPI 闭环 | P1 | P4-2、P4-3、P4-4 | 建议、采纳、结果、质量指标可回放 |
| P4-7 | 热点模块治理 | P1 | 无 | 以 characterization tests 驱动的低风险拆解 |

---

## 5. P4-1 架构事实源统一

### 问题证据

- `docs/P3-IMPLEMENTATION-SPEC.md` 明确当前方向是 Python-primary、Java-fallback/Java-only 路由清晰化。
- `crypto-api-service/API.md` 明确 Chat/session 由 Java 门面转发到 Python sidecar。
- `crypto-cognition/README.md` 仍描述 `crypto-cognition` 作为嵌入式 JVM 认知层，强调“排除外部微服务”。
- `crypto-cognition-sdk/README.md` 仍描述 “Multi-Agent ReAct” 与 v1 路径叙事，和当前 P3 边界不完全一致。

### 优化方向

把“当前事实”从“散落在 P2/P3/API/README 里”收敛成一致叙事：

- `docs/P3-IMPLEMENTATION-SPEC.md` 保持为 P3 历史事实源。
- 本 P4 报告保持为 P4 核心优化入口。
- `crypto-cognition/README.md` 改为历史 ADR 或明确说明该模块当前不再代表 Agent 主路径。
- `crypto-cognition-py/README.md` 明确 Python sidecar 是当前 Agent/LLM 推理主路径。
- `crypto-cognition-sdk/README.md` 去掉 “Multi-Agent 联邦协同” 这类未被当前代码支持的表达。
- 根 README 增加当前运行形态总览：Java API 门面、Python Agent sidecar、Flink/ClickHouse 数据链路、Vue3 前端。

### 验收标准

- 搜索 `Multi-Agent`、`Embedded Cognition Layer`、`v1/v2` 等历史叙事时，不再被当作当前架构事实。
- README 与 `API.md` 对 `/api/cognition/chat`、`/api/cognition/agent/chat` 的职责描述一致。
- 新增或更新文档不超过必要文件；不再新增分散的 `P4-*` 子文档。
- 增加根目录文档一致性测试，至少校验 README/API/P4 中的核心架构关键词不冲突。

### 预期价值

降低后续多轮 AI、人工审查和新人接手时的误判风险。这个任务不直接增加功能，但会显著减少“按旧架构继续开发”的返工概率。

### 非目标

- 不重写所有历史文档。
- 不删除历史 ADR，但必须明确其历史状态。

---

## 6. P4-2 Agent 严格证据化

### 问题证据

`crypto-cognition-py/app/agent/orchestrator.py` 的系统提示要求：

- 回答市场、风险、告警、套利、数据质量、运维问题前必须调用至少一个项目数据工具。
- 最终回答必须调用 `final_answer` tool。
- 不允许自由文本直接作答。

但当前实现中，当模型未返回 `tool_calls` 时，会把 `resp.text` 当作最终答案直接返回。这意味着模型可以绕过工具证据，给出未经项目数据支撑的市场判断。

### 优化方向

把“提示词要求”升级为“代码硬约束”：

- 引入 `requires_grounding(query)` 或等价策略，对市场、风险、告警、套利、数据质量、运维类问题强制工具取证。
- 无 `tool_calls` 时不得直接返回自由文本；应进入 grounding fallback，至少执行 `query_kline`、`query_alerts`、`query_arbitrage_events` 或问题相关工具。
- 如果工具全部失败或返回空，应返回“项目内证据不足”，并列出失败工具，而不是给出泛化判断。
- `final_answer` 只有在至少一个工具成功或明确标注数据缺失后才允许返回。
- AgentResponse 增加或利用现有字段表达 `grounded=true/false`、`evidence_count`、`data_missing_reason`。

### 验收标准

- 新增 Python 单测：LLM 返回自由文本且无 tool_calls 时，Agent 不直接返回该文本。
- 新增 Python 单测：至少一个 grounding tool 成功后，回答包含工具证据摘要。
- 新增 Python 单测：所有工具失败时，回答明确标注数据缺失且 `is_template_fallback=true` 或等价降级字段。
- 前端 Chat/brief 展示中能看出回答是否来自项目证据。
- 禁止为通过测试而只改 prompt；必须有代码路径守卫。

### 预期价值

这是金融分析平台的核心信任边界。完成后，Agent 从“看起来会分析”变为“没有证据就不装懂”。

### 非目标

- 不引入自动交易。
- 不引入复杂多 Agent 框架。
- 不把所有问题都强制走 LLM；确定性查询仍可保持工具/模板路径。

---

## 7. P4-3 告警证据链升级

### 问题证据

`crypto-cognition-py/app/routers/brief.py` 已经为告警简报生成 `evidence_refs`，并且前端可以展示 brief。但当前 `EvidenceRef.node_id` 是按步骤生成的 `e0/e1/...`，并不是稳定的证据节点 ID。

这可以支持 UI 展示，却不足以支持长期审计和复盘，因为后续很难从 `e0` 反查当时的行情窗口、工具调用、数据源、新鲜度和原始 payload。

### 优化方向

把 evidence ref 从“展示编号”升级为“可追溯证据节点”：

- 为每次 brief 生成稳定 `brief_id` 或复用 `alert_id + generated_at`。
- 每个工具步骤生成稳定 evidence node id，例如 `brief:{alertId}:{stepIndex}:{toolName}`。
- EvidenceRef 增加或映射以下字段：`tool_name`、`source`、`provenance`、`observed_at`、`window_start`、`window_end`、`freshness_ms`、`payload_hash`。
- Java 保存 alert metadata 时保留完整 evidence refs，而不是只保存 summary/recommendation。
- 前端 brief 展示保留简洁，但详情抽屉能看到证据来源和 SYNTHETIC/DERIVED/OBSERVED。

### 验收标准

- Python brief 单测固定 evidence node id 稳定生成。
- Java `AlertBriefService` 测试固定 metadata 中存在完整 evidence refs。
- 前端告警详情测试覆盖 evidence refs 展示，SYNTHETIC 证据必须明显降级。
- 任意一条高严重度告警 brief 可以从 alert metadata 反查到工具名、证据类型和生成时间。

### 预期价值

这会把告警简报从“AI 文案”升级为“可复盘的告警证据包”。后续做决策质量 KPI、误报分析、案例库沉淀，都依赖这一步。

### 非目标

- 不要求一次性建设完整图数据库。
- 不要求保存过大的原始行情 payload；可以先保存摘要和 payload hash。

---

## 8. P4-4 纸面交易实时化

### 问题证据

当前模拟盘后端设计是合理的：`PaperTradingEngine` 是 `BacktestTradingEngine` 的薄封装，撮合、手续费、滑点和绩效复用回测引擎，且 `advisoryOnly=true`。

但前端 `PaperTradingWorkspace.vue` 仍主要通过人工输入 open/close 和 BUY/HOLD/SELL 来写入 Bar。这说明它更像“手动验证工具”，还不是用户期待的实时模拟盘。

### 优化方向

把模拟盘从手动 Bar 输入升级为可接实时数据和策略信号的闭环：

- 新增后端只读/模拟服务层：从实时 Kline 或最近 fused ticker 构造 Bar，不接真实交易接口。
- 支持账户绑定 `symbol + strategyType + interval`，由系统周期性或前端触发拉取最新 Bar。
- 信号来源优先级明确：手动信号、策略信号、模型信号三类分开标注。
- 前端增加“实时喂数状态”：最新 Bar 时间、数据新鲜度、信号来源、下一次刷新时间。
- 保留手动 Bar 模式，但明确标注为调试模式。

### 验收标准

- 后端单测：实时 Bar feed 不会调用任何真实下单接口。
- 后端单测：同一账户重复处理同一 Bar 不应重复成交，或必须有明确幂等策略。
- 前端测试：实时模式和手动模式有清晰状态区分。
- API.md 更新 `/api/paper-trading` 的实时 feed 语义。
- 纸面交易页面可展示持仓、交易、收益、回撤、数据新鲜度和信号来源。

### 预期价值

模拟盘会从“功能存在”变为“能验证系统建议质量”。它是决策质量闭环的核心落点，不是为了交易自动化，而是为了复盘建议是否有效。

### 非目标

- 不接真实交易所下单。
- 不提供自动执行策略。
- 不把模拟收益包装成真实收益能力。

---

## 9. P4-5 生产配置门禁

### 问题证据

项目已经有一些生产安全基础：

- Java `SecurityConfigProperties` 对 JWT secret 做长度与弱 secret 检查。
- Java `application-prod.yml` 关闭 Swagger、收紧 Actuator。
- Python `llm_client.py` 在 `ENV=prod` 且 LLM 未配置时 fail-fast。
- Python sidecar 对内部路由执行 token 校验。

但仍存在需要明确隔离的开发默认：

- `scripts/local-minimal-up.sh` 会写入 `APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD=admin123456`。
- `scripts/local-minimal-up.sh` 会写入 `LLM_PRIMARY_MODEL=local-placeholder` 与 placeholder key。
- `docker-compose.yml` 中 Postgres 使用 `POSTGRES_HOST_AUTH_METHOD=trust`。
- compose 仍默认把 Python `ENV` 设为 prod，但本地 LLM placeholder 与 prod fail-fast 之间需要更清晰的环境语义。

### 优化方向

建立生产配置红线：

- 明确 local/dev compose 与 production compose/profile 的边界。
- 生产 profile 禁止以下值：`admin123456`、`changeme`、`replace_with`、`local-placeholder`、空 internal token、Postgres trust。
- API 启动时在 `prod` profile 对 bootstrap admin 默认密码 fail-fast。
- Python sidecar 在 `ENV=prod` 下对 internal token、LLM、Java callback token 做 fail-fast。
- 增加根目录配置契约测试，扫描脚本和 compose，确保开发默认不会被标记为生产推荐路径。

### 验收标准

- 新增配置门禁测试覆盖 Java prod profile、Python prod settings、compose/local 脚本。
- 本地最小启动仍然顺畅，但日志明确标注 local-only 默认值。
- 生产启动文档列出必须注入的 secret 和禁止项。
- CI 至少运行不依赖真实 secret 的配置契约测试。

### 预期价值

避免“本地一键启动很好用”演变成“生产误用本地默认值”。这是从 demo-ready 走向 production-ready 的必要边界。

### 非目标

- 不要求立即引入 Kubernetes 或 Vault。
- 不要求一次性替换整个 docker-compose 部署方式。

---

## 10. P4-6 决策质量 KPI 闭环

### 问题证据

项目已经有模型信号、outcome eval、模型治理、回测归因、告警简报、纸面交易等基础件，但它们还没有汇成产品级“决策质量”指标体系。

当前可以知道系统发出了什么信号、生成了什么简报、跑了什么模拟，但还需要进一步回答：

- 哪类告警经常误报？
- Agent 建议是否被用户采纳？
- 采纳后的模拟结果如何？
- 信号在不同市场状态下命中率如何？
- 数据延迟和证据质量是否影响建议质量？

### 优化方向

建立决策质量事实表和展示闭环：

- 定义一条建议事件：来源可以是 alert brief、Agent chat、model signal、paper trading signal。
- 记录建议上下文：symbol、时间、证据节点、provenance、信号方向、置信度、数据新鲜度。
- 记录用户反馈：采纳、忽略、标记有用、标记误导、人工备注。
- 记录 outcome：指定 horizon 内收益、最大回撤、方向是否命中、是否触发风险阈值。
- 前端增加“决策质量”视图或嵌入现有分析/模型治理页面，不新建大模块也可以。

### 核心指标建议

| 指标 | 定义 | 价值 |
| --- | --- | --- |
| Alert Precision | 告警在指定 horizon 内被结果验证为有效的比例 | 衡量误报 |
| Signal Hit Rate | BUY/SELL/HOLD 在不同 horizon 的方向命中率 | 衡量策略方向质量 |
| Accepted Recommendation Rate | 用户采纳或标记有用的建议比例 | 衡量产品可用性 |
| Evidence Coverage | 带 OBSERVED/DERIVED 证据的建议占比 | 衡量证据完整性 |
| Synthetic Exposure | 含 SYNTHETIC 证据的建议占比 | 衡量降级风险 |
| Outcome Return Bps | 建议方向对齐后的收益 bps | 衡量结果价值 |
| Max Adverse Excursion | 建议后最大不利波动 | 衡量风险 |
| Data Freshness At Decision | 决策时关键数据最大延迟 | 衡量实时性影响 |

### 验收标准

- 至少一种建议来源完成完整链路：生成建议 → 保存证据 → 用户反馈或系统 outcome → 前端展示。
- outcome 计算有单测，明确 horizon、方向、收益和风险口径。
- 前端可以按 symbol、建议来源、provenance、horizon 查看质量指标。
- 报表中明确区分“观测结果”和“推断解释”。

### 预期价值

这是“真实决策质量闭环”的核心。完成后，系统不只是会给建议，还能知道自己的建议有没有价值，并把低质量建议暴露出来继续改进。

### 非目标

- 不承诺真实收益。
- 不把回测或模拟结果宣传成生产交易效果。
- 不让 Agent 自动改策略参数。

---

## 11. P4-7 热点模块治理

### 问题证据

当前仍有多个责任密度较高的模块，例如：

- `DqIncidentMonitorService.java`
- `DataCollectorService.java`
- `DqQuarantineWorkbenchWorkspace.vue`
- `AnalysisService.java`
- `WhyDrawer.vue`
- `useMarketWorkspace.js`
- `MarketDataServiceImpl.java`
- `EvidenceCard.vue`
- `Login.vue`
- `AlertServiceImpl.java`
- `ReleaseGateService.java`
- `RuntimeLineageService.java`

这些文件的行数不是问题本身，但它们通常意味着多个职责、多个状态源或多个展示分支集中在一个地方。后续如果继续加逻辑，修改风险会越来越高。

同时，前端仍有不少直接 `console.*`，这不一定都是阻断问题，但说明 P3 的 console 收敛还没有覆盖到所有业务工作台。

### 优化方向

采用 characterization-first 治理：

- 先为当前行为补 characterization tests，固定外部行为。
- 再按职责拆出 helper/composable/service，不做一次性大爆炸重构。
- 每次只治理一个高风险边界，例如 DQ manual override、incident lifecycle、collector source routing、WhyDrawer evidence rendering。
- 以“测试更聚焦、职责更清晰、变更面更小”为成功标准。
- 前端 console 收敛到 `devLog/devWarn/devError` 或错误上报工具，生产构建不保留无意义输出。

### 优先治理顺序

1. `DqIncidentMonitorService.java`：手动接管、生命周期、remediation、WebSocket payload 混合度高。
2. `DqQuarantineWorkbenchWorkspace.vue`：数据加载、表单、实时事件、可视化状态集中。
3. `WhyDrawer.vue` 与 `EvidenceCard.vue`：证据呈现将承接 P4-3，必须更稳定。
4. `DataCollectorService.java`：采集运行状态、source 管理和降载逻辑风险较高。
5. `AnalysisService.java` / `MarketDataServiceImpl.java`：查询/分析职责继续向领域 facade 收敛。

### 验收标准

- 每个被治理模块先新增或扩展 characterization tests。
- 每次拆分后 public 行为不变。
- 不以“减少多少行”为验收标准。
- 直接业务 `console.*` 数量下降，并有测试或构建配置保证生产不泄露调试输出。
- 对 P4-3/P4-6 依赖的证据展示组件完成更高强度测试。

### 预期价值

降低后续改动的脆弱性，减少“修一个点坏另一个页面/链路”的概率。这个任务的价值不在漂亮结构，而在让 P4 证据链和决策 KPI 的改动能安全落地。

### 非目标

- 不做全仓库格式化。
- 不为拆分而拆分。
- 不追求把所有文件变小。

---

## 12. 推荐实施顺序

### 第一批：先封住信任边界

1. P4-1 架构事实源统一。
2. P4-5 生产配置门禁。
3. P4-2 Agent 严格证据化。

原因：这三项决定系统是否会被误解、误部署、误回答。它们是后续闭环的安全地基。

### 第二批：打通证据和告警复盘

4. P4-3 告警证据链升级。
5. P4-7 中与 WhyDrawer/EvidenceCard/AlertDetail 相关的前端治理。

原因：告警简报是用户最容易接触到的 AI 结果，必须先做到可追溯。

### 第三批：让模拟盘承接决策结果

6. P4-4 纸面交易实时化。
7. P4-6 决策质量 KPI 闭环第一版。

原因：只有实时模拟和 outcome 统计接起来，系统才真正能回答“这个建议到底有没有用”。

### 第四批：持续治理热点模块

8. P4-7 剩余热点模块治理。

原因：热点治理应伴随真实变更推进，不应该脱离业务闭环做大规模重构。

---

## 13. P4 完成定义

P4 不能只用“任务勾选”判定完成。建议使用以下完成定义：

- 架构叙事一致：README、API、P4 报告、SDK 文档不再互相矛盾。
- Agent 回答有硬性证据门禁：无工具证据不得输出市场/风险判断。
- 告警 brief 可追溯：每个 evidence ref 能反查工具、来源、时间和 provenance。
- 模拟盘可实时喂数：至少支持一个交易对从实时行情/信号进入模拟账户。
- 生产配置有 fail-fast：prod 不接受本地默认密码、placeholder LLM、空 token 和宽松数据库认证。
- 决策质量有首版指标：至少完成一种建议来源的 outcome 评估和前端展示。
- 热点治理有测试保护：每次拆分都有 characterization tests，且不以行数作为成功指标。

---

## 14. 真实闭环设计

P4 追求的闭环不是“AI 自动交易”，而是下面这条链：

```text
真实数据进入
  -> 数据质量校验
  -> 分层存储和新鲜度监控
  -> 告警 / 信号 / Agent 建议
  -> 证据节点固化
  -> 用户查看和反馈
  -> 纸面交易或 outcome 回算
  -> 决策质量 KPI
  -> 阈值 / 策略 / 模型 / 提示词改进建议
  -> 再验证
```

这条链可以真实完成，但要守住三条原则：

1. Agent 只建议，不执行。
2. 每个结论必须有证据或明确标注证据缺失。
3. 质量提升来自 outcome 回算和人工复盘，不来自夸大模型能力。

---

## 15. 风险与边界

| 风险 | 说明 | P4 控制方式 |
| --- | --- | --- |
| 把治理变成文档膨胀 | P2 已暴露过文档分散问题 | P4 只保留本报告为核心入口，实施记录不拆散 |
| 把 Agent 证据化做成 prompt 文案 | Prompt 不能提供硬保证 | 必须有代码守卫和单测 |
| 模拟盘被误解为真实交易 | 金融产品风险高 | 页面、API、字段保持 advisory/simulation 标识 |
| 生产门禁影响本地体验 | 本地一键启动仍重要 | local/dev 与 prod 分离，而不是删除本地默认 |
| 重构破坏现有行为 | 热点模块复杂 | characterization tests 先行，小步迁移 |
| KPI 指标口径漂移 | 决策质量指标容易被误读 | 指标定义、horizon、样本量、provenance 同步展示 |

---

## 16. 本报告的证据来源

本报告基于以下本地文件和代码审查，不依赖外部资料：

- `docs/P2-RUNTIME-VERIFICATION.md`
- `docs/P3-IMPLEMENTATION-SPEC.md`
- `crypto-api-service/API.md`
- `crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/CognitionRouteOwnership.java`
- `crypto-api-service/src/main/java/com/crypto/api/service/LlmClient.java`
- `crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java`
- `crypto-api-service/src/main/java/com/crypto/api/service/PaperTradingService.java`
- `crypto-api-service/src/main/java/com/crypto/api/service/support/PaperTradingEngine.java`
- `crypto-cognition-py/app/security.py`
- `crypto-cognition-py/app/settings.py`
- `crypto-cognition-py/app/llm_client.py`
- `crypto-cognition-py/app/agent/orchestrator.py`
- `crypto-cognition-py/app/routers/brief.py`
- `crypto-flink-jobs/src/main/java/com/crypto/flink/job/DwdEtlJob.java`
- `crypto-frontend/src/features/paper-trading/PaperTradingWorkspace.vue`
- `crypto-cognition/README.md`
- `crypto-cognition-sdk/README.md`
- `scripts/local-minimal-up.sh`
- `docker-compose.yml`

---

## 17. 当前实施状态

### 2026-06-19：第一批信任边界与告警证据闭环

已推进：

- P4-1 架构事实源统一：根 README、历史 cognition README、SDK README 与 Python-primary Agent/LLM 主路径对齐；新增根目录架构契约测试，继续保证 P4 不拆分为多份子文档。
- P4-5 生产配置门禁：本地 compose 默认 `COGNITION_PY_ENV=dev`；Postgres trust 标注 local-only；Python sidecar prod 对 internal token、Java callback token、LLM base/model/key fail-fast；Java prod profile 禁止 bootstrap admin 使用本地默认或 placeholder 密码。
- P4-2 Agent 严格证据化：无 tool calls 不再允许自由文本金融判断；`final_answer` 必须建立在至少一个成功项目工具观测之上；工具全失败时返回“项目内证据不足”并保持 template fallback。
- P4-3 告警证据链基础闭环：Python brief evidence node 从 `e0/e1` 升级为 `brief:{alertId}:{stepIndex}:{toolName}`；evidence refs 携带 `toolName/source/provenance/observedAt/windowStart/windowEnd/freshnessMs/payloadHash`；Java metadata 保留完整 `brief.evidenceRefs`，并在 sidecar 漏 refs 时补 DERIVED 审计节点；前端告警详情展示证据来源，SYNTHETIC 明确降级。

当前验证命令集中在根目录治理、Python sidecar、Java alert brief/admin bootstrap 与前端告警/Chat 组件测试；后续继续推进 P4-4、P4-6 与 P4-7 时，仍需保持本报告为唯一 P4 状态入口。

### 2026-06-19：P4-4 纸面交易实时化第一版

已推进：

- 后端新增只读实时喂数路径：`POST /api/paper-trading/accounts/{accountId}/feed/realtime` 从 `MarketDataService` 读取最新 Kline 构造模拟 Bar，Kline 缺失时降级读取 fused ticker；该路径只写本地 paper trading 快照，不接真实下单。
- `PaperTradingEngine` 增加同一账户重复 Bar 时间戳幂等保护，避免实时 feed 重试导致 pending signal 重复登记或提前成交。
- 模拟盘快照新增 `feedMode`、`interval`、`lastBarTimestamp`、`signalSource`、`dataSource`、`dataFreshnessMs`，并持久化到 `paper_trading_position`，页面刷新后仍可回看最近一次喂数状态。
- 前端纸面交易页面增加“实时喂数状态”，明确区分“实时模式”和“调试模式”；手动 Bar payload 标记 `MANUAL_DEBUG`，实时模式展示数据新鲜度、信号来源、行情来源和最新 Bar 时间。
- `crypto-api-service/API.md` 与 paper-trading OpenAPI baseline 已同步新增 realtime feed 语义。

验证范围：

- Java 覆盖 `PaperTradingEngineTest`、`PaperTradingRealtimeFeedSourceTest`、`PaperTradingServiceTest`、`PaperTradingPersistenceServiceTest`、`PaperTradingControllerIntegrationTest`、`PaperTradingOpenApiContractTest`、`MysqlInitSchemaContractTest`。
- 前端覆盖 `PaperTradingWorkspace.test.js`。

剩余：

- P4-4 当前完成的是“前端触发的实时喂数第一版”，尚未引入后端定时自动喂数；这不影响“模拟盘可接实时行情/信号流”的第一版验收，但若后续要做周期调度，应单独加调度幂等和速率限制测试。
- P4-6 决策质量 KPI 仍需基于告警/Agent/模拟盘 outcome 串起建议质量指标。

### 2026-06-19：P4-6 决策质量 KPI 第一刀

已推进：

- 选定“模型信号建议 → ClickHouse outcome 评估 → 分析页后验面板”为首个 P4-6 最小闭环，不新增新模块。
- `/api/analysis/model/outcomes` 在既有 hit/miss/neutral、收益 bps、方向对齐收益基础上，新增 `sampleCount`、`observedOutcomeCount`、`outcomeCoverage`、`syntheticExposure`、`metricScope`、`provenance`，用于区分观测结果与推断解释。
- 前端 `ModelOutcomePanel` 增加样本数、证据覆盖、Synthetic 暴露、指标口径和来源展示；`useAnalysisWorkbench` 已把新增字段映射进面板状态。
- `crypto-api-service/API.md` 补充 `/model/outcomes` 的决策质量 KPI 语义。

验证范围：

- Java 覆盖 `AnalysisAdvancedControllerTest`。
- 前端覆盖 `ModelOutcomePanel.test.js` 与 `Analysis.test.js`。

剩余：

- 当前 P4-6 只完成“模型信号”这一种建议来源的 outcome 观测闭环；告警 brief、Agent chat、paper trading signal 的建议事件与用户反馈/采纳率仍未统一入同一质量视图。
- `Accepted Recommendation Rate`、人工反馈、按 provenance/horizon/symbol 的统一筛选仍需后续小步实现。

### 2026-06-19：P4-7 证据展示热点治理第一刀

已推进：

- 选定 `WhyDrawer.vue` 与 `EvidenceCard.vue` 作为 P4-7 第一批治理对象，因为它们直接承接 P4-3 告警证据链和 P4-6 决策质量反馈。
- 新增 `WhyDrawer.test.js` characterization tests，固定初始打开、告警简报、证据节点相关度排序、SYNTHETIC 证据透传、反馈提交和证据下钻事件。
- 修复 `WhyDrawer` 在 `modelValue=true` 初始挂载时，immediate watcher 可能早于 `fetchAnalysisData` 初始化执行导致的崩溃边界。
- 用户提交 ACCEPT/REJECT/UNSURE 反馈时，`alert_action` KPI 事件 now carries 证据审计上下文：traceId、模型、证据节点数、OBSERVED/DERIVED/SYNTHETIC 数量、节点 ID、brief evidence node ID。
- 证据下钻按钮补充 `evidence_drilldown` KPI 事件，记录被下钻节点的 nodeId、nodeType、provenance 和 traceId，便于后续把“看了哪些证据”纳入决策复盘。
- `WhyDrawer.vue` 与 `EvidenceCard.vue` 的直接 `console.*` 已收敛到 `devLog` 入口，避免证据链关键组件继续散落业务日志。

验证范围：

- 前端覆盖 `WhyDrawer.test.js`。

剩余：

- 这次治理只覆盖 WhyDrawer/EvidenceCard 第一刀；P4-7 中的 DQ workbench、collector/source routing、Analysis/Market 服务职责仍需后续按 characterization-first 小步推进。
- P4-6 仍需要把 alert brief、Agent chat、paper trading signal 的建议事件和 Accepted Recommendation Rate 汇到统一质量视图。

### 2026-06-19：P4-6 告警追因反馈采纳率口径修正

已推进：

- `/api/cognition/kpi` 在原有 MTTD、总决策数、ACCEPT/REJECT 计数基础上，新增 `unsureCount` 与 `acceptedRecommendationRate`。
- 修正反馈 KPI 的存疑口径：当前前端提交的是 `UNSURE`，历史查询只统计 `HOLD` 会低估存疑反馈；现在 `unsureCount` 合并 `UNSURE/HOLD`，同时保留旧 `holdCount` 字段作为兼容别名。
- OpenAPI cognition baseline 与 `crypto-api-service/API.md` 已同步该非破坏性响应字段扩展。
- 分析页已把 `/api/cognition/kpi` 接入现有 `ModelOutcomePanel`，在“信号后验评估”中展示告警反馈采纳率、ACCEPT/REJECT/UNSURE 计数与 MTTD，让人工反馈不再只停留在接口层。

验证范围：

- Java 覆盖 `CognitionControllerTest` 与 `CognitionOpenApiContractTest`。
- 前端覆盖 `ModelOutcomePanel.test.js` 与 `Analysis.test.js`。

剩余：

- 该项完成的是告警追因反馈的 Accepted Recommendation Rate 基础口径和前端可见化；还未把 Agent chat、paper trading signal 与模型 outcome 汇成统一决策质量视图。

### 2026-06-19：P4-6 决策质量来源覆盖视图

已推进：

- 在现有 `ModelOutcomePanel` 内新增“决策质量来源覆盖”区域，不新增新页面或新模块。
- 将模型信号 outcome 样本与告警追因反馈 KPI 放在同一个质量视图下展示：模型侧展示样本数、已观测结果数、指标口径与 provenance；告警侧展示反馈总数、采纳率、A/R/U 计数与 MTTD。
- 该区域用于明确当前 P4-6 已覆盖的两类来源：`model-outcome` 与 `alert-feedback`，避免用户误以为命中率、采纳率和证据覆盖是彼此无关的零散指标。

验证范围：

- 前端按 TDD 增补 `ModelOutcomePanel.test.js`，先红灯确认缺少“决策质量来源覆盖”，实现后通过。

剩余：

- 该视图仍是 P4-6 的统一展示入口第一步；Agent chat 与 paper trading signal 尚未纳入同一来源覆盖矩阵，后续需要先定义建议事件与 outcome/反馈口径，再接入前端。

### 2026-06-19：P4-7 分析工作台日志治理守卫

已推进：

- 将 `useAnalysisWorkbench.js` 纳入前端构建卫生测试的日志治理守卫，避免 P4-6 决策质量加载链路继续散落直接 `console.*`。
- `useAnalysisWorkbench.js` 的模型信号、多周期共振、风控决策、质量报告、管道状态、链上证据、模型漂移、模型后验、模型评分卡、模型治理、告警反馈 KPI、分析主报告与回测归因日志已收敛到 `devWarn/devError`。
- 该治理保持原有 partial failure 行为：非主报告数据加载失败仍只降级记录，主报告失败仍设置 `loadError`，不改变用户页面流程。

验证范围：

- 前端按 TDD 扩展 `frontend-build-hygiene.test.js`，先红灯命中 `useAnalysisWorkbench.js` 的直接 `console.*`，实现后通过。

剩余：

- 当前只治理分析工作台这一条 P4-6 相关高价值链路；其余业务工作台仍需继续按 characterization-first 小步收敛直接 `console.*`。

### 2026-06-19：P4-7 Agent Chat 入口日志治理守卫

已推进：

- 将 `ChatPanel.vue` 纳入前端构建卫生测试的 Agent Chat 入口日志治理守卫，避免 Python-primary Agent 对话入口继续散落直接 `console.*`。
- `ChatPanel.vue` 的历史会话加载、会话详情加载、删除会话、发送聊天失败日志已收敛到 `devError`。
- 保持既有用户可见降级行为不变：会话详情失败仍提示 `ElMessage.error`，删除失败仍提示删除失败，发送失败仍插入推理故障消息。

验证范围：

- 前端按 TDD 扩展 `frontend-build-hygiene.test.js`，先红灯命中 `ChatPanel.vue` 的直接 `console.*`，实现后通过。
- 回跑 `ChatPanel.test.js` characterization tests，确认会话加载、会话选择、发送和组件交互行为不回退。

剩余：

- 当前只治理 Agent Chat 入口日志，不拆 ChatPanel 行为；后续若继续收敛该模块职责，应继续以现有 characterization tests 为边界，小步抽出副作用管理或错误处理 helper。

### 2026-06-19：P4-7 DQ 隔离工作台日志治理守卫

已推进：

- 将 `DqQuarantineWorkbenchWorkspace.vue` 纳入前端构建卫生测试的日志治理守卫，避免 P4 点名的数据质量热点工作台继续散落直接 `console.*`。
- `DqQuarantineWorkbenchWorkspace.vue` 的 DQ 数据加载、人工接管、释放人工接管、确认 incident 失败日志已收敛到 `devError`。
- 保持既有用户可见降级行为不变：加载失败、人工接管失败、释放失败、确认失败仍通过 `ElMessage.error` 给出明确提示；页面状态、WebSocket 事件合并和人工处置 payload 不变。

验证范围：

- 前端按 TDD 扩展 `frontend-build-hygiene.test.js`，先红灯命中 `DqQuarantineWorkbenchWorkspace.vue` 的直接 `console.*`，实现后通过。
- 回跑 `DqQuarantineWorkbench.test.js` characterization test，确认隔离摘要、实时 DQ 事件合并、incident 事件合并和核心文案不回退。

剩余：

- 当前只治理 DQ 工作台的日志边界，不拆 DQ 工作台职责；后续若治理人工接管、incident lifecycle 或 WebSocket payload，应先补更细粒度 characterization tests。
- 后续日志治理切片已继续推进到告警、运行总览、套利、共享交易对、回测、布局、策略、交易对管理与日志基础设施；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 告警工作台日志治理守卫

已推进：

- 新增 `AlertsWorkspace.test.js` 页面级 characterization test，固定告警列表加载、统计透传、通知路由概览加载，以及 WebSocket `alertBrief` 合并到当前告警的行为。
- 将 `AlertsWorkspace.vue` 纳入前端构建卫生测试的日志治理守卫，避免告警证据链入口继续散落直接 `console.*`。
- `AlertsWorkspace.vue` 的预警加载、通知路由概览、标记已读、通知已读、通知重试、解除、批量标记、删除、批量删除、清理过期失败日志已收敛到 `devWarn/devError`。
- 保持既有用户可见降级行为不变：失败仍通过 `ElMessage.error` 给出原提示；删除/批量删除/清理的取消分支仍不报错；alert brief 合并逻辑不变。

验证范围：

- 前端先补 `AlertsWorkspace.test.js` characterization test，确认现有页面加载和 brief 合并行为可回归验证。
- 前端按 TDD 扩展 `frontend-build-hygiene.test.js`，先红灯命中 `AlertsWorkspace.vue` 的直接 `console.*`，实现后通过。
- 回跑 `AlertsSectionComponents.test.js`，确认告警统计、管理卡片事件和详情证据 refs 展示不回退。

剩余：

- 当前只治理 Alerts 工作台日志边界，不拆分告警页面职责；后续若继续治理告警操作副作用、通知路由或 brief 合并，应继续先补更细粒度 characterization tests。
- 后续日志治理切片已继续推进到运行总览、套利、共享交易对、回测、布局、策略、交易对管理与日志基础设施；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 运行总览日志治理守卫

已推进：

- 将 `useDashboardWorkspace.js` 纳入前端高频基础设施日志治理守卫，避免运行总览的数据流、行情、K 线、预警、DQ 和多源健康加载链路继续散落直接 `console.*`。
- `useDashboardWorkspace.js` 的市场数据、K 线、预警、数据流、DQ 指标、DQ 趋势、多源健康与源覆盖率趋势失败日志已收敛到 `devWarn/devError`。
- 保持既有运行降级行为不变：市场/K 线空数据仍设置 warning 或保留空数组，API 失败仍更新服务状态，数据流失败仍只标记 kafka/flink warning，实时订阅与轮询节奏不变。

验证范围：

- 前端按 TDD 扩展 `frontend-build-hygiene.test.js`，先红灯命中 `useDashboardWorkspace.js` 的直接 `console.*`，实现后通过。
- 回跑 `Dashboard.test.js`，确认 WebSocket 订阅降频、fallback 轮询、实时 BTC 价格更新、Flink running job 选择与总览展示不回退。

剩余：

- 当前只治理运行总览 composable 的日志边界，不拆 dashboard 业务状态；后续若继续治理数据流/DQ/行情加载职责，应先补 composable 或页面级 characterization tests。
- 后续日志基础设施收尾已将 `main.js` / `errorReporter.js` 纳入全局源码守卫；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 套利工作台日志治理守卫

已推进：

- 将 `ArbitrageWorkbenchWorkspace.vue` 纳入前端构建卫生测试的日志治理守卫，避免套利监控入口继续散落直接 `console.*`。
- `ArbitrageWorkbenchWorkspace.vue` 的数据加载失败日志已收敛到 `devError`，保留原有 `ElMessage.error('加载套利工作台失败')` 用户可见提示。
- 保持既有套利监控行为不变：24h 唯一机会、平均净价差、套利频率、最近机会、路线筛选和 WebSocket 实时套利事件合并逻辑不变。

验证范围：

- 前端按 TDD 扩展 `frontend-build-hygiene.test.js`，先红灯命中 `ArbitrageWorkbenchWorkspace.vue` 的直接 `console.*`，实现后通过。
- 回跑 `ArbitrageWorkbench.test.js`，确认汇总指标、路线展示、实时套利事件合并、来源类型和价差归一化不回退。

剩余：

- 当前只治理套利工作台日志边界，不拆套利成本/事件归一化逻辑；后续若继续治理套利模块，应先围绕 `arbitrageCost`、实时事件去重和 REST/WS 数据形态补更细粒度 characterization tests。
- 后续日志治理切片已继续推进到共享交易对、回测、布局、策略、交易对管理与日志基础设施；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 共享交易对选择链路日志治理守卫

已推进：

- 新增 `SymbolSelector.test.js` characterization tests，固定用户偏好交易对加载、当前选择不在偏好内时切换到首个偏好交易对、加载失败时保留默认交易对。
- 新增 `useSymbols.test.js` characterization tests，固定共享 composable 的偏好加载、默认 fallback、loading 归零与失败降级行为。
- 将 `useSymbols.js` 纳入高频基础设施日志治理守卫，将 `SymbolSelector.vue` 纳入共享符号选择日志守卫。
- `SymbolSelector.vue` 与 `useSymbols.js` 的偏好加载失败日志已收敛到 `devWarn`，避免行情、套利、分析、纸面交易等共享入口继续散落直接 `console.warn`。

验证范围：

- 前端按 TDD 先让 `SymbolSelector.test.js`、`useSymbols.test.js` 与 `frontend-build-hygiene.test.js` 红灯命中直接 `console.warn`/未调用 `devWarn`，实现后通过。
- 回跑使用共享交易对选择链路的 `Market.test.js`、`Analysis.test.js`、`ArbitrageWorkbench.test.js`、`PaperTradingWorkspace.test.js`，确认偏好加载与页面行为不回退。

剩余：

- 当前只治理共享交易对选择链路，不改变用户偏好 API、默认交易对列表或页面筛选语义。
- 后续日志基础设施收尾已将 `main.js` / `errorReporter.js` 纳入全局源码守卫；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-6/P4-7 决策与运行 API 入口日志治理守卫

已推进：

- 新增 `cognition.test.js` API characterization tests，固定 `trackKpiEvent` 会写入 `clientTs`、规范化可选字段，并且埋点失败时保持用户主流程静默。
- 新增 `monitor.test.js` API characterization tests，固定 `getDataFlowOverview` 的成功返回、空 payload fail-fast 与请求失败重抛语义。
- 将 `cognition.js` 与 `monitor.js` 纳入前端高频基础设施日志治理守卫。
- `trackKpiEvent` 的失败诊断从直接 `console.warn` 收敛到 `devWarn`，保留“不打扰用户主流程”的决策质量埋点边界。
- `getDataFlowOverview` 的运行概览失败诊断从直接 `console.warn` 收敛到 `devWarn`，保留原有重抛行为，让 Dashboard 层继续按现有降级逻辑处理。

验证范围：

- 前端按 TDD 先让 `cognition.test.js`、`monitor.test.js` 与 `frontend-build-hygiene.test.js` 红灯命中未调用 `devWarn`/直接 `console.warn`，实现后通过。
- 回跑 `Analysis.test.js` 与 `Dashboard.test.js`，确认决策质量 KPI 展示和运行总览数据流入口不回退。

剩余：

- 当前只治理 P4-6/P4-7 相关 API 入口，不改变后端 API、KPI 事件 schema 或 Dashboard 降级策略。
- 后续日志基础设施收尾已覆盖 `main.js` 与 `errorReporter.js`；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 回测复盘链路日志治理守卫

已推进：

- 新增 `BacktestWorkspace.test.js` characterization tests，固定策略列表加载失败时保留默认策略、回测执行失败时保留用户可见错误提示。
- 新增 `BacktestRunHistoryPanel.test.js` characterization tests，固定最近回测列表加载、加载失败时清空历史并结束 loading 的降级行为。
- 将 `BacktestWorkspace.vue` 与 `BacktestRunHistoryPanel.vue` 纳入 `frontend-build-hygiene.test.js` 日志治理守卫，避免回测复盘链路继续散落直接 `console.*`。
- 回测创建失败、策略加载失败、历史加载失败诊断已收敛到 `devError/devWarn`，不改变 `ElMessage` 用户提示、默认策略 fallback、历史清空和回测结果展示行为。

验证范围：

- 前端按 TDD 先让 `BacktestWorkspace.test.js`、`BacktestRunHistoryPanel.test.js` 与 `frontend-build-hygiene.test.js` 红灯命中未调用 `devError/devWarn` 或直接 `console.*`，实现后通过。
- 回跑 `BacktestSectionComponents.test.js`，确认回测配置、结果与历史相关组件行为不回退。

剩余：

- 当前只治理回测复盘链路日志边界，不改变回测 API、撮合逻辑、归因口径或纸面交易实时 feed。
- 后续日志基础设施收尾已覆盖 `main.js` 与 `errorReporter.js`；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 全局布局未读数日志治理守卫

已推进：

- 扩展 `Layout.test.js` characterization test，固定未读预警数接口失败时全局未读数归零、系统健康状态降级为 `warning`。
- 将 `AppLayoutWorkspace.vue` 纳入 `frontend-build-hygiene.test.js` 日志治理守卫，避免所有页面都会经过的布局入口继续散落直接 `console.*`。
- 未读数加载失败诊断已收敛到 `devError`，不改变路由菜单、用户信息加载、WebSocket 连接、轮询节奏或用户可见布局行为。

验证范围：

- 前端按 TDD 先让 `Layout.test.js` 与 `frontend-build-hygiene.test.js` 红灯命中未调用 `devError` / 直接 `console.error`，实现后通过。

剩余：

- 当前只治理全局布局未读数失败日志，不改变认证、登出、WebSocket 或通知中心 API 语义。
- 后续日志基础设施收尾已覆盖 `main.js` 与 `errorReporter.js`；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 交易对管理工作台日志治理守卫

已推进：

- 新增 `SymbolManagementWorkspace.test.js` characterization tests，固定交易对配置加载失败、候选交易对加载失败、计价货币加载失败、候选池加载失败、交易所目录同步失败时的降级行为。
- 将 `SymbolManagementWorkspace.vue` 纳入 `frontend-build-hygiene.test.js` 日志治理守卫，避免 Admin 交易对配置入口继续散落直接 `console.*`。
- 交易对配置、候选池、批量导入、候选状态和目录同步失败诊断收敛到 `devError`；候选交易对与计价货币列表这类可降级辅助数据失败诊断收敛到 `devWarn`。
- 保持既有用户可见行为不变：失败提示、列表清空、候选状态回滚、loading 清理和目录同步后的刷新链路不变。

验证范围：

- 前端按 TDD 先让 `SymbolManagementWorkspace.test.js` 与 `frontend-build-hygiene.test.js` 红灯命中未调用 `devError/devWarn` 或直接 `console.*`，实现后通过。

剩余：

- 当前只治理交易对管理工作台日志边界，不改变 SymbolConfig API、候选池导入、目录同步参数、权限边界或数据采集启停语义。
- 后续日志基础设施收尾已覆盖 `main.js` 与 `errorReporter.js`；当前 `crypto-frontend/src` 不再保留直接 `console.*`。

### 2026-06-19：P4-7 策略配置工作台日志治理守卫

已推进：

- 新增 `StrategiesWorkspace.test.js` characterization tests，固定策略参数 JSON 解析失败时降级为空对象、空策略列表不注入默认策略、策略列表加载失败时清空列表并保留用户可见 warning。
- 将 `StrategiesWorkspace.vue` 纳入 `frontend-build-hygiene.test.js` 日志治理守卫，避免策略创建、更新、删除、启停等配置类入口继续散落直接 `console.*`。
- 参数解析失败诊断收敛到 `devWarn`，空列表与开发态过程信息收敛到 `devLog`，策略加载/保存/删除/启停失败诊断收敛到 `devError`。
- 保持既有业务行为不变：后端 ApiResponse/PageResult/数组三种返回形态兼容、enabled 归一化、失败时用户提示与状态回滚逻辑不变。

验证范围：

- 前端按 TDD 先让 `StrategiesWorkspace.test.js` 与 `frontend-build-hygiene.test.js` 红灯命中未调用 `devWarn/devLog/devError` 或直接 `console.*`，实现后通过。

剩余：

- 当前只治理策略配置工作台日志边界，不改变策略 API、参数 schema、启停语义或权限边界。
- 后续交易对管理与日志基础设施收尾已完成；当前 `crypto-frontend/src` 不再保留直接 `console.*`，由 `frontend-build-hygiene.test.js` 全局守卫。

### 2026-06-19：P4-7 前端直接日志全局源码守卫

已推进：

- `main.js` 的 Vue warning handler 改为 `devWarn`，避免入口文件继续直接写控制台。
- `errorReporter.js` 保留开发环境错误可见性、Sentry 转发、beacon 转发、去重和有界缓冲，但改为间接控制台引用，避免源码残留直接 `console.*`。
- `frontend-build-hygiene.test.js` 新增全局源码扫描，递归检查 `crypto-frontend/src/**/*.js` 与 `crypto-frontend/src/**/*.vue`，禁止直接 `console.log/warn/error/info/debug`。
- 独立 `rg -n "console\\.(log|warn|error|info|debug)" crypto-frontend/src` 复核无输出。

验证范围：

- 前端按 TDD 先让 `frontend-build-hygiene.test.js` 红灯命中 `main.js` / `errorReporter.js` 的直接 `console.warn`，实现后通过。
- 回跑 `errorReporter.test.js`，确认错误缓冲、去重和 Sentry 转发行为不回退。

剩余：

- 当前完成的是前端源码直接日志治理，不代表所有热点模块职责已经完成拆解；P4-7 后续仍应围绕 DQ incident lifecycle、collector/source routing、Analysis/Market 服务职责继续做 characterization-first 治理。

### 2026-06-19：P4-7 DQ incident 实时事件证据上下文守卫

已推进：

- 扩展 `DqIncidentMonitorServiceTest` characterization test，固定定时刷新触发的 DQ incident WebSocket payload 必须同时包含 `type=DQ_INCIDENT`、`triggerType=SCHEDULED_REFRESH`、`remediation`、`manualOverride` 与 `acknowledgement`。
- `DqIncidentMonitorService` 将实时事件触发来源统一收敛到 `buildRealtimePayload(...)`，手动接管、释放、确认 incident 与 scheduled refresh 走同一套 payload 组装入口。
- 该改动不改变 DQ 阈值、remediation 决策、Redis key、REST API 或 WebSocket topic，只补齐实时事件可回放时的触发来源证据。

验证范围：

- 按 TDD 先用 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证红灯：scheduled refresh payload 缺少 `triggerType=SCHEDULED_REFRESH`。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 6 个测试通过。
- 加跑 `DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest`，共 20 个测试通过，覆盖 DQ incident 服务、DQ autonomy 读取链路与 monitor controller 集成边界。

剩余：

- 当前只治理 DQ incident 实时事件 payload 的证据上下文，不拆分 manual override、incident lifecycle、remediation、gap report 等内部职责。
- 后续若继续治理 `DqIncidentMonitorService`，应围绕手动接管过期、ack 生命周期、remediation audit 与 lifecycle transition 分别补 characterization tests，再小步提取领域 helper；仍不以减少行数作为成功标准。

### 2026-06-19：P4-7 DQ incident ack 生命周期审计守卫

已推进：

- 扩展 `DqIncidentMonitorServiceTest` characterization test，固定 incident ack 后必须新增 lifecycle audit，且审计 payload 包含 `triggerType=INCIDENT_ACKNOWLEDGED`、`operatorActionRequired=false` 和 `acknowledged` 原因。
- `DqIncidentMonitorService` 的 lifecycle audit 判断从只看 `lifecycleStatus/status`，扩展为同时比较 `lifecycleReason` 与 `operatorActionRequired`。
- lifecycle audit payload 新增 `triggerType`、`previousReason`、`previousOperatorActionRequired`，使 ack-pending 到 acknowledged 这类同状态内的关键责任变化可复盘。
- 该改动不改变 DQ incident REST API、WebSocket topic、remediation 决策或 ack TTL，只补齐审计链路。

验证范围：

- 按 TDD 先用 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证红灯：ack 后没有带 `INCIDENT_ACKNOWLEDGED` 的 lifecycle audit。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 6 个测试通过。
- 加跑 `DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest`，共 20 个测试通过，确认 DQ incident 服务、DQ autonomy 读取链路与 monitor controller 集成边界不回退。

剩余：

- remediation audit 目前仍主要记录计划变化本身，后续应继续补 `triggerType` / previous plan 摘要，让自动计划、人工接管和恢复事件的来源更容易审计。
- 手动接管过期后的自动恢复审计仍需单独 characterization tests 固定，不应和本次 ack 生命周期变更混在一起。

### 2026-06-19：P4-7 DQ remediation audit 来源与前态守卫

已推进：

- 扩展 `DqIncidentMonitorServiceTest` characterization test，固定人工接管改变 remediation plan 时，remediation audit 必须包含 `triggerType=MANUAL_OVERRIDE_APPLIED`、`previousAction`、`previousExchange`、`previousSuppressedSymbols` 与新的 `action`。
- `DqIncidentMonitorService` 的 remediation audit 写入入口新增触发来源参数；scheduled refresh 使用 `SCHEDULED_REFRESH`，手动接管/释放/ack 路径沿用各自 trigger。
- remediation audit payload 新增 previous plan 摘要：`previousActive`、`previousAction`、`previousScope`、`previousExchange`、`previousForceLoadShedding`、`previousPauseExchange`、`previousSuppressedSymbols`、`previousReason`。
- 该改动不改变 DQ remediation 决策、Redis key、REST API、WebSocket topic 或前端展示字段，只增强历史记录可复盘性。

验证范围：

- 按 TDD 先用 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证红灯：manual override 触发的 UPDATED remediation audit 缺少 `triggerType` 和 previous plan 字段。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 6 个测试通过。
- 加跑 `DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest`，共 20 个测试通过，确认 DQ incident 服务、DQ autonomy 读取链路与 monitor controller 集成边界不回退。

剩余：

- 手动接管过期后自动恢复到 auto plan 的审计已在下一小节单独固定，包含 previous/current plan 与恢复原因。
- remediation history 前端目前仍主要展示 `changeType/action/reason`，后续如要展示 trigger/previous 摘要，应先补 DQ 工作台 characterization tests。

### 2026-06-19：P4-7 DQ manual override 过期恢复审计守卫

已推进：

- 扩展 `DqIncidentMonitorServiceTest` characterization test，固定人工接管过期后，下一次 `SCHEDULED_REFRESH` 自动恢复到 auto remediation plan 时必须写入 remediation audit。
- 该 audit 必须同时保留 previous/current plan：例如从 `PAUSE_EXCHANGE_AND_REDUCE_LOAD` 恢复到 `REDUCE_LOAD_AND_SUPPRESS_SYMBOLS` 时，记录 `previousAction`、`previousExchange`、`previousSuppressedSymbols` 与新的 `action/exchange`。
- remediation audit 新增 `manualOverrideExpired=true`、`recoveryReason=manualOverrideExpired`、`manualOverrideOperator`、`manualOverrideTicketId`、`manualOverrideExpireAt` 等过期接管上下文，让“为什么自动恢复”可回放。
- manual override audit 同步新增自然过期事件：当上一状态仍 active、下一次刷新读到已过期 inactive 接管时，写入 `MANUAL_EXPIRED`，并保留 operator、ticket、action、exchange 与 suppressed symbols，避免人工接管历史只看到 apply/release。
- 该改动不改变自动 remediation 决策、人工接管 TTL、Redis key、REST API、WebSocket topic 或前端展示字段，只增强历史审计证据。

验证范围：

- 按 TDD 先用 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证红灯：过期人工接管恢复 audit 已有 previous/current plan，但缺少 `manualOverrideExpired` 与接管来源上下文。
- 再次扩展同一测试验证 `MANUAL_EXPIRED` manual override audit 先红灯，确认自然过期事件此前没有进入人工接管历史。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 7 个测试通过。
- 加跑 `DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest`，共 21 个测试通过，确认 DQ incident 服务、DQ autonomy 读取链路与 monitor controller 集成边界不回退。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，19 个测试通过。

剩余：

- remediation history 前端展示已在下一小节补齐 `triggerType`、previous plan 和 manual override expiry 摘要。
- `DqIncidentMonitorService` 仍未做职责拆分；后续若继续治理，应在当前 audit/lifecycle/remediation 行为已被测试固定的基础上，小步抽出 audit payload 或 manual override helper。

### 2026-06-19：P4-7 DQ remediation history 前端证据摘要守卫

已推进：

- 扩展 `DqQuarantineWorkbench.test.js` characterization test，将后端 remediation audit 新增字段纳入前端可见验收：`triggerType=SCHEDULED_REFRESH`、previous/current plan、`manualOverrideExpired=true`、operator/ticket。
- `DqQuarantineWorkbenchWorkspace.vue` 的“最近处置审计”卡片新增审计摘要：来源、前态到当前态、人工接管过期恢复原因，以及 operator/ticket 锚点。
- “人工接管审计”卡片对 `MANUAL_EXPIRED` 增加“自然过期”展示，让用户能区分主动释放和 TTL 到期恢复。
- 该改动不新增页面、不改 API、不改变 DQ 表单交互和实时事件合并，只把已经落地的审计字段呈现出来，补齐后端证据到前端复盘入口的最后一段。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/views/DqQuarantineWorkbench.test.js` 红灯，确认页面缺少 `来源：定时刷新` 等审计摘要。
- 实现后回跑同一命令，`DqQuarantineWorkbench.test.js` 1 个测试通过。
- 加跑 `npm run test:unit -- src/views/DqQuarantineWorkbench.test.js tests/unit/frontend-build-hygiene.test.js`，共 16 个测试通过，确认 DQ 工作台与前端日志卫生守卫不回退。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，19 个测试通过。

剩余：

- DQ 工作台仍是一个较大的热点组件；本次只补审计证据展示，不拆数据加载、表单、副作用和实时事件职责。后续若拆分，应继续先补更细粒度 characterization tests。
- 当前展示仍是摘要级，若后续要做完整 remediation audit drawer 或时间线，应先明确字段契约和交互验收，避免把 P4 治理变成新功能扩张。

### 2026-06-19：P4-7 DQ audit payload helper 小步拆分

已推进：

- 新增包内 `DqIncidentAuditPayloads`，把 remediation audit payload 的字段拼装、previous/current plan 摘要、manual override 过期上下文和 changeType 推导从 `DqIncidentMonitorService` 中抽出。
- 新增 `DqIncidentAuditPayloadsTest`，直接固定 audit payload 的纯函数契约：`triggerType`、`previousAction/Scope/Exchange/SuppressedSymbols`、当前 `action/scope/suppressedSymbols`、`manualOverrideExpired`、`recoveryReason`、operator/ticket 等字段。
- `DqIncidentMonitorService` 保持 Redis key、写入时机、TTL、REST API、WebSocket topic 与 remediation 决策不变，只委托 helper 构建 payload。
- 这次治理不以减少行数为目标；价值在于把 DQ audit 证据契约从服务副作用中分离出来，后续继续治理 manual override、lifecycle、gap report 时可在更小边界内验证。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `DqIncidentAuditPayloads` helper 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 9 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 23 个测试通过，确认 DQ incident 服务、DQ autonomy 与 monitor controller 集成边界不回退。

剩余：

- `DqIncidentMonitorService` 中 lifecycle audit、manual override audit、gap report、realtime payload 仍集中在服务内；后续应继续按 characterization-first 小步抽取，而不是一次性重构。
- DQ 工作台前端仍可继续拆数据加载、表单副作用和实时事件合并，但必须先补更细粒度 characterization tests。

### 2026-06-19：P4-7 DQ lifecycle audit payload helper 小步拆分

已推进：

- 在既有 `DqIncidentAuditPayloads` 中新增 lifecycle audit payload 组装入口，把 `previousLifecycleStatus`、`lifecycleStatus`、`previousStatus`、`status`、`previousReason`、`reason`、`previousOperatorActionRequired`、`operatorActionRequired` 等证据字段从 `DqIncidentMonitorService` 中抽出。
- 扩展 `DqIncidentAuditPayloadsTest`，直接固定 incident ack / lifecycle transition 场景的 payload 字段，确保触发来源、前态、现态、严重级别、隔离事件数、交易所和原因码都可单独验证。
- `DqIncidentMonitorService` 仍保留“是否需要写 lifecycle audit”的状态变化判断、Redis key、trim、TTL 和异常降级逻辑，只委托 helper 构建 payload。
- 该治理继续遵循“不以文件行数为标准”：抽取依据是 lifecycle audit 字段已经成为可复盘证据契约，必须脱离服务副作用单独测试。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `lifecycleAuditPayload(...)` helper 方法不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 10 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 24 个测试通过，确认 DQ incident 服务、DQ autonomy 与 monitor controller 集成边界不回退。

剩余：

- manual override audit、gap report、realtime payload 仍可继续按同样模式小步抽取；每一步都应先固定纯 payload 或外部行为。
- 目前 DQ 后端治理仍聚焦证据契约可测试性，尚未拆服务调度、Redis 读写和状态机决策边界。

### 2026-06-19：P4-7 DQ manual override audit payload helper 小步拆分

已推进：

- 在 `DqIncidentAuditPayloads` 中新增 manual override audit payload 组装入口，把 `snapshot.toMap()`、`changeType`、`auditAt` 的审计字段拼装从 `DqIncidentMonitorService` 中抽出。
- 扩展 `DqIncidentAuditPayloadsTest`，固定 `MANUAL_APPLIED` 场景的 `active`、`action`、`scope`、`exchange`、`suppressedSymbols`、`operator`、`note`、`ticketId`、`updatedAt`、`expireAt`、`auditAt` 等字段。
- `DqIncidentMonitorService` 保留 Redis key、trim、TTL、异常降级与写入时机，只委托 helper 构建 payload。
- 该治理不是按行数拆分；价值在于让人工接管 apply/release/expire 的审计证据字段可被纯函数测试保护。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `manualOverrideAuditPayload(...)` 方法不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 11 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 25 个测试通过。

剩余：

- gap report、realtime payload 仍可继续按同样模式小步抽取；Redis 读写、状态机决策、调度边界仍未拆。
- DQ 后端治理仍应保持 characterization-first，不应为了减少 `DqIncidentMonitorService` 行数而做一次性重构。

### 2026-06-19：P4-7 DQ realtime payload helper 小步拆分

已推进：

- 新增包内 `DqIncidentRealtimePayloads`，把 DQ WebSocket 实时事件最外层 payload 组装从 `DqIncidentMonitorService` 中抽出。
- 新增 `DqIncidentRealtimePayloadsTest`，固定 `type=DQ_INCIDENT`、`triggerType`、incident snapshot 字段、`remediation`、`manualOverride`、`acknowledgement` 的证据上下文。
- `DqIncidentMonitorService` 保留实时事件触发时机、remediation/gap 细节、Redis/REST/WebSocket topic 与 DQ 决策不变，只委托 helper 构建最外层实时事件 payload。
- 该治理继续按职责边界推进：价值在于让前端实时 DQ 事件的证据包结构可单独测试，而不是为了减少服务文件行数。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRealtimePayloadsTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `DqIncidentRealtimePayloads` 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRealtimePayloadsTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 8 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 26 个测试通过。

剩余：

- `remediationPayload` 内部的 `autoSuppression` 与 `gapReport` 已在下一小节小步抽出为纯 payload helper。
- Redis 读写、状态机决策、调度边界仍未拆，后续治理必须继续保持外部行为测试保护。

### 2026-06-19：P4-7 DQ gap report payload helper 小步拆分

已推进：

- 新增包内 `DqIncidentGapReportPayloads`，把 DQ gap report 与 auto suppression 的 payload 组装从 `DqIncidentMonitorService` 中抽出。
- 新增 `DqIncidentGapReportPayloadsTest`，固定 gap report 的 `status/windowMinutes/recentQuarantinedEvents/affectedSymbols/affectedSources/topExchange/topReasonCode/latestQuarantinedAt`、`impactedSymbols/suppressedSymbols`、`replayRecommended`、`recommendedReplayScope` 与 `generatedAt`。
- 同一测试固定 auto suppression 的 `enabled/active/scoreTriggered/scoreThreshold/minRejectedDqScore/cooldownMs/expireAt`，让“为什么建议重放、为什么触发抑制”的证据字段可被纯函数测试保护。
- `DqIncidentMonitorService` 保留 Redis key、写入 TTL、实时广播触发、状态机决策、remediation plan 计算和 REST/WebSocket 行为不变，只委托 helper 生成 payload。
- 该治理继续遵循“不以文件行数为标准”：抽取依据是 gap report / auto suppression 已经成为 DQ 复盘证据包的一部分，需要脱离服务副作用单独验证。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentGapReportPayloadsTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `DqIncidentGapReportPayloads` 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 14 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 28 个测试通过。

剩余：

- DQ incident 的 Redis 读写、状态机决策、调度边界仍在 `DqIncidentMonitorService`；后续若继续治理，应继续先补 characterization tests，再小步抽出读写或状态计算边界。
- 前端 DQ 工作台目前展示 gap/remediation 摘要而非完整时间线；若要扩展 UI，应先明确字段契约和验收，避免把治理变成新功能扩张。

### 2026-06-19：P4-1 Python sidecar README 架构叙事守卫

已推进：

- 扩展 `tests/test_p4_architecture_contract.py`，将 `crypto-cognition-py/README.md` 纳入 P4 架构事实源守卫。
- `crypto-cognition-py/README.md` 顶部能力描述去除 `Multi-Agent` 当前能力宣称，继续只描述已经落地的 Python-primary 推理与工具编排能力。
- 该治理不是为了调整措辞；价值在于防止后续人工或 AI 基于 README 把未落地架构误判为当前主路径。
- 仍然保持 P4 单一核心报告，不新增分散 `P4-*` 子文档。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py -q` 红灯，确认失败于 `crypto-cognition-py/README.md` 残留 `Multi-Agent`。
- 修复后回跑同一命令，6 个 P4 架构契约测试通过。

剩余：

- P4-1 当前只补齐 Python sidecar README 漏网守卫；若后续继续发现历史叙事残留，应优先扩展同一个根目录架构契约测试，而不是新增新的 P4 文档。

### 2026-06-19：P4-5 生产配置红线入口守卫

已推进：

- 扩展 `tests/test_p4_production_config_contract.py`，将根 README 与 `.env.example` 纳入 P4-5 生产配置红线守卫。
- `Readme.md` 新增简短“生产配置红线”入口，明确本地脚本和默认 compose 只服务本地开发，生产必须显式设置 `COGNITION_PY_ENV=prod` 并注入真实 secret。
- `.env.example` 新增 P4 production required secrets 清单，覆盖数据库、JWT、Java/Python internal token、bootstrap admin、LLM base/model/key，并显式列出生产禁用值：`admin123456`、`local-placeholder`、`POSTGRES_HOST_AUTH_METHOD=trust`、`changeme*`、`replace_with*`、空 token 与空 LLM 凭据。
- 该治理不改变本地一键启动路径；价值在于让生产启动前的必填项和禁止项成为可测试事实，避免 local-only 默认值被误当生产部署说明。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_production_config_contract.py -q` 红灯，确认失败于 README 未记录生产红线、`.env.example` 未列完整 prod sidecar 必填项和禁止值。
- 修复后回跑同一命令通过。

剩余：

- 当前只完成入口文档与模板清单守卫；如果后续新增真实生产 compose/profile，应继续增加配置契约测试，确保 `POSTGRES_HOST_AUTH_METHOD=trust`、本地密码和 placeholder LLM 不会进入生产 profile。

### 2026-06-19：P4-2 Agent 项目证据白名单守卫

已推进：

- 扩展 `crypto-cognition-py/tests/test_agent_orchestrator.py`，固定模型只调用 `get_now` 这类非项目数据工具后不得解锁 `final_answer`。
- `AgentOrchestrator` 新增 `PROJECT_EVIDENCE_ACTIONS` 白名单，只有行情、告警、套利、资金费率、链上、案例、证据图、模型预测、特征快照等项目数据工具成功观测后，才允许接受模型最终回答。
- `get_now` 仍可作为辅助工具使用，但不能单独证明“已有项目证据”，因此不能支撑买入/卖出/风险等金融判断。
- 该改动不新增 Agent 能力、不改变工具调用协议，只收紧 P4-2 的信任边界，避免“调用了一个工具”被误等价为“拿到了项目数据证据”。

验证范围：

- 按 TDD 先跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py -q` 红灯，确认失败于 `get_now -> final_answer` 被错误接受并直接返回“可以直接买入”。
- 修复后回跑同一命令，14 个 Agent orchestrator 测试通过。

剩余：

- 当前修复的是“非项目数据工具不能解锁最终回答”的硬边界；数据质量/运维类问题后续如需更精确证据，应优先补只读 DQ/ops 工具或现有 internal endpoint 的证据工具，并继续保持 Agent 只建议不执行。

### 2026-06-19：P4-2 Agent DQ/运维问题只读证据工具守卫

已推进：

- 新增 Python Agent 只读工具 `query_dq_suspect_events`，复用 Java 内部接口 `/api/internal/suspect` 读取跨源数据质量可疑事件，不新增公开 API，不引入任何下单、改参数、发消息或资金相关副作用。
- `ToolRegistry` 默认注册该工具，工具清单测试固定真实 registry 不会漏注册。
- `AgentOrchestrator` 将 `query_dq_suspect_events` 纳入 `PROJECT_EVIDENCE_ACTIONS`，使其成为可支撑数据质量/运维类回答的项目证据来源。
- fallback grounding 增加 DQ/ops 查询识别：命中“数据质量 / DQ / 运维 / pipeline / latency / freshness”等问题时，优先拉取 `query_dq_suspect_events` 与 `query_alerts`，而不是只用行情、告警、套利三件套泛化回答。
- fallback 证据摘要新增 `DQ可疑事件 N 条`，让用户能看出数据质量判断来自项目内 DQ 证据，而不是模型自由文本。

验证范围：

- 按 TDD 先跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py -q` 红灯，确认失败于“数据质量现在有没有异常”仍只拉 `query_kline/query_alerts/query_arbitrage_events`。
- 实现后回跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py tests/test_tools_and_registry.py -q`，22 个测试通过。

剩余：

- 当前 DQ/ops grounding 首先覆盖跨源可疑事件和告警证据；更完整的运行证据，如 release-gate、pipeline、scheduler、freshness、source health，目前仍主要在 Java `/api/monitor/**` 公共鉴权接口和前端运行页内。若后续要让 Agent 回答更细的运维问题，应先设计只读 internal evidence endpoint 或受控转发工具，并继续保持“只建议、不执行”。

### 2026-06-19：P4-2 Agent ops runtime 只读证据工具守卫

已推进：

- 新增 Java 内部只读端点 `/api/internal/ops/runtime`，聚合 `releaseGate`、`pipeline`、`scheduler`、`freshness` 与 `sourceHealth`，并统一标记 `source=java-monitor-internal`、`provenance=OBSERVED`。
- 该端点只复用现有 monitor/release gate/latency/source health 读路径；单项读取失败只返回该字段的 `error`，不执行调度、修复、参数变更、通知或任何交易相关副作用。
- 新增 Python Agent 只读工具 `query_ops_runtime`，通过 Java internal endpoint 获取运行态证据，不新增公开 API。
- `ToolRegistry` 默认注册 `query_ops_runtime`，`AgentOrchestrator` 将其纳入 `PROJECT_EVIDENCE_ACTIONS`，数据质量/运维类 fallback 现在按 `query_ops_runtime -> query_dq_suspect_events -> query_alerts` 采集项目证据。
- fallback 证据摘要新增运行态状态，例如 `运行态 releaseGate=PASS, pipeline=HEALTHY, scheduler=RUNNING, sourceHealth=HEALTHY`，让运维判断能被追溯到项目内运行证据。
- `crypto-api-service/API.md` 已同步 internal endpoint 清单；该变更不触碰公开 OpenAPI baseline。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认缺少 `getOpsRuntimeEvidence()` 与构造器依赖。
- 实现后回跑同一命令，`InternalDataControllerTest` 3 个测试通过。
- 按 TDD 先跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py tests/test_tools_and_registry.py -q` 红灯，确认 registry 缺 `query_ops_runtime` 且 DQ/ops fallback 未采集运行态。
- 实现后回跑同一命令，22 个测试通过。

剩余：

- 当前 source health 读口径已在下一小节收敛为共享事实源服务；当时 Redis 存储层仍沿用既有 `RedisTemplate` / JSON 兼容读取，该剩余项已在 2026-06-20 的 source health Redis JSON 字符串事实源收口小节继续完成。
- Agent 仍只建议不执行；若后续要做“运行修复建议”，也只能输出建议和证据，不得调用调度、修复或配置变更类副作用接口。

### 2026-06-19：P4-2 source health 运行证据事实源收敛

已推进：

- 新增 `SourceHealthEvidenceService`，将 source health 的 Redis JSON 字符串解析、`STARTING` fallback、状态判定、selected source coverage 与 selected source connectivity 组装从控制器中抽出为共享只读事实源服务。
- `MonitorController.sources` 与 `InternalDataController.getOpsRuntimeEvidence` 复用同一个 source health 服务，移除内部运行态证据端点对 `MonitorController` 的控制器间依赖。
- 新增 `SourceHealthEvidenceServiceTest`，固定 JSON 字符串读取、selected sources 心跳新鲜度、`DEGRADED` 状态、coverage 计算和缺失全局 payload 时的 `STARTING` fallback。
- 该治理不新增公开 API，不改变 `/api/monitor/sources` 响应语义，不执行修复、调度、参数变更、通知、交易或资金相关副作用。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=SourceHealthEvidenceServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `SourceHealthEvidenceService` 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=SourceHealthEvidenceServiceTest,MonitorControllerIntegrationTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 16 个测试通过。
- `MonitorOpenApiContractTest` 初次暴露 WebMvc 测试上下文缺少 `SourceHealthEvidenceService` 测试 bean；补齐测试依赖后单测通过。
- 最终加跑 `mvn -pl crypto-api-service -am -Dtest=SourceHealthEvidenceServiceTest,MonitorControllerIntegrationTest,InternalDataControllerTest,MonitorOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 17 个测试通过。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，22 个测试通过；`git diff --check` 无空白错误。

剩余：

- 当时 Redis 存储口径仍是既有兼容读取；彻底迁移到 `StringRedisTemplate` + JSON 字符串已在后续 source health 收口小节单独覆盖写入端、监控读端、DQ incident 读口径和回归契约。
- 运行态证据仍只读、只建议；后续如果继续增强 DQ/ops Agent 证据摘要，只能增加可追溯 evidence，不得加入调度、修复或配置变更工具。

### 2026-06-19：P4-5 Python sidecar prod alias 门禁一致性

已推进：

- 修正 `crypto-cognition-py/app/settings.py` 的生产运行时校验：不再只检查固定 `COGNITION_*` 原始环境变量名，而是检查 Pydantic 已解析后的有效配置值。
- 生产门禁现在与配置别名保持一致，接受 `.env.example` 与 compose 已文档化/映射的 `LLM_PRIMARY_BASE_URL`、`LLM_PRIMARY_MODEL`、`LLM_PRIMARY_API_KEY`，也接受 sidecar 入站 token 兼容别名 `PY_SIDECAR_INTERNAL_TOKEN`。
- 弱值检查同样基于解析后的有效配置值，补充拒绝 `admin123456`，避免本地默认密码或 token 形态进入 Python sidecar 生产运行态。
- 该治理不改变本地默认启动；只收紧 `ENV=prod` 时的 fail-fast 语义，让“生产配置红线”同时覆盖真实运行值和文档化别名。

验证范围：

- 按 TDD 先跑 `PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_prod_settings_gate.py -q` 红灯，确认失败于 `LLM_PRIMARY_*` 与 `PY_SIDECAR_INTERNAL_TOKEN` 别名被生产校验误判为缺失。
- 实现后回跑同一命令，14 个测试通过。
- 加跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest -q`，Python sidecar 测试通过，1 个 live golden-set 测试按环境变量条件跳过。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，22 个测试通过；`git diff --check` 无空白错误。
- 尝试运行 `uv run ruff check app/settings.py tests/test_prod_settings_gate.py`，当前 uv 环境中未安装 `ruff`，失败原因为 `Failed to spawn: ruff`，不属于代码语法或测试失败。

剩余：

- 当前覆盖 Python sidecar 的 prod alias 与弱值门禁；Java API 的 prod secret、compose 生产 profile、数据库 trust 禁用仍按既有守卫推进。若后续新增真实 production compose/profile，应继续把这些红线纳入根目录配置契约测试。

### 2026-06-19：P4-5 Java JWT prod profile 与弱值门禁收紧

已推进：

- 扩展 `SecurityConfigPropertiesTest`，固定 `production` profile 与 `prod` profile 都必须按生产环境处理，不能因为 profile 名称差异绕过 JWT secret fail-fast。
- `SecurityConfigProperties` 的生产 profile 判定从只识别 `prod` 扩展为识别 `prod` / `production`。
- Java API JWT weak secret pattern 补充 `admin123456`，确保 P4 红线中的本地默认密码形态不会因为长度足够而进入生产 JWT secret。
- 该治理不改变 dev/test 的本地便利路径；弱 secret 在非生产 profile 仍按既有逻辑告警，在生产 profile 直接阻断启动。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=SecurityConfigPropertiesTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `production + replace_with...` 与 `prod + admin123456...` 均未被旧实现阻断。
- 实现后回跑同一命令，8 个测试通过。

剩余：

- 当前覆盖 Java API 的 JWT secret 门禁与 Python sidecar prod settings 门禁；数据库 `POSTGRES_HOST_AUTH_METHOD=trust` 仍只在本地 compose 标注为 local-only。若后续新增真实 production compose/profile，应将数据库认证方式纳入机器可执行契约。

### 2026-06-19：P4-5 Kubernetes prod overlay 生产门禁补强

已推进：

- 扩展根目录 `test_p4_production_config_contract.py`，将 `deploy/k8s/overlays/prod` 纳入 P4-5 生产配置门禁，而不是只校验 compose、README 和 `.env.example`。
- 固定 prod k8s overlay 必须显式设置 `SPRING_PROFILES_ACTIVE=prod`，避免 Java API 在生产 overlay 下沿用 `application.yml` 的默认 `dev` profile。
- `deploy/k8s/base/secret.yaml` 明确 P4 生产 secret 占位：JWT、数据库、Java internal token、Python sidecar inbound token、Java callback token、bootstrap admin password、LLM base/model/key；base 仍保持空值以保证仓库不存真实 secret。
- `deploy/k8s/overlays/prod/secret-patch.yaml` 声明上述 P4 必填 secret 的环境变量替换入口，生产部署必须由 Sealed Secrets、Vault 或 CI/CD 注入真实值。
- 该治理不新增 Python sidecar k8s deployment，不改变现有 k8s 服务拓扑；本次只封住已经存在的 prod overlay 配置边界。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_production_config_contract.py -q` 红灯，确认失败于 prod k8s secret patch 缺少 internal token、bootstrap admin、LLM secret，以及 prod configmap 未设置 `SPRING_PROFILES_ACTIVE=prod`。
- 实现后回跑同一命令，8 个 P4-5 配置契约测试通过。

剩余：

- 当前 k8s manifests 仍未部署 Python sidecar，因此该切片不声称完成 k8s 生产全栈拓扑；如果后续要把 Python Agent sidecar 纳入 k8s 生产部署，应单独补 deployment/service/network policy 与 `/api/cognition/*` 转发验证。
- 数据库 `POSTGRES_HOST_AUTH_METHOD=trust` 仍仅存在于默认本地 compose；若未来新增 production compose/profile，仍需继续把 trust 禁用纳入机器契约。

### 2026-06-19：P4-2 Agent grounded 元数据与 Chat 可见化

已推进：

- `AgentResponse` 新增 `grounded`、`evidenceCount`、`dataMissingReason` 语义，让调用方不再只能从文案推断回答是否有项目证据。
- `AgentOrchestrator` 的成功路径和 fallback 路径统一基于项目证据白名单计算 evidence count；只有成功的项目数据工具观测才算 grounding，`get_now` 等辅助工具不能解锁金融判断。
- 所有项目数据工具失败时，Agent 继续返回 template fallback，并显式标记 `grounded=false`、`evidenceCount=0` 与缺失原因，避免把“调用过工具”误展示为“已有项目证据”。
- 前端 `cognition` API 映射新增 grounded 元数据；Chat 消息气泡会把新字段传给 `ChatStepTimeline`。
- `ChatStepTimeline` 新增“项目证据 N 项 / 项目证据不足”标识；历史旧消息如果没有显式 grounded 字段，则从已有 steps 中按项目证据工具白名单推断，避免为了展示字段强行做存量数据迁移。
- 该治理不新增 Agent 执行能力，不新增副作用工具，不允许下单、改参数、发消息或资金划转；它只是把 P4-2 的信任边界从后端响应传递到前端可见层。

验证范围：

- 按 TDD 先跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py -q` 红灯，确认缺少 `grounded` / `evidence_count` / `data_missing_reason` 字段会导致既有 Agent 响应契约测试失败。
- 按 TDD 先跑 `cd crypto-frontend && npm run test:unit -- src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatMessageBubble.test.js src/api/cognition.test.js` 红灯，确认前端缺少 grounded 字段映射与证据可见标识。
- 实现后回跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py tests/test_tools_and_registry.py -q`，22 个测试通过。
- 实现后回跑 `cd crypto-frontend && npm run test:unit -- src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatPanel.test.js src/api/cognition.test.js`，13 个测试通过。
- 加跑 `cd crypto-frontend && npm run test:unit -- tests/unit/frontend-build-hygiene.test.js`，15 个前端构建卫生测试通过。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，25 个测试通过；`git diff --check` 无空白错误；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅输出 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 存量历史消息若在该字段落库前已经生成，仍依赖 steps 推断；这属于向后兼容显示，不追溯改写历史数据。
- Agent chat、alert brief、paper trading signal 仍未完全合并到同一个决策质量来源矩阵；这属于 P4-6 后续闭环，不应混入本次 P4-2 信任边界切片。

### 2026-06-19：P4-2 Agent grounded 元数据持久化

已推进：

- `cog_chat_message` 新增兼容列 `grounded`、`evidence_count`、`data_missing_reason`，并通过 `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` 支持既有表平滑补列。
- `ChatSessionStore.add_message` 支持写入 grounded 元数据；`get_messages` 会把这些字段随历史消息返回。
- `/api/cognition/agent/chat` 保存 assistant 消息时，把 `AgentResponse.grounded/evidence_count/data_missing_reason` 一并落库，重新打开会话时不再只依赖前端推断。
- `StoredChatMessage` 响应模型补齐这些字段；FastAPI 仍按 camelCase 输出，前端已有 `grounded/evidenceCount/dataMissingReason` 映射。
- 该治理不迁移旧历史消息，不改变会话隔离、历史上下文拼接或 Agent 推理流程；价值在于让新生成的 Agent 回答具备可回放的证据状态。

验证范围：

- 按 TDD 先跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_session_store.py -q` 红灯，确认 `add_message` 不支持 grounded 参数，DDL 也缺少三列。
- 按 TDD 先跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_session_store.py tests/test_agent_router.py -q` 红灯，确认 `/chat` 路由没有把 `AgentResponse` 的 grounded 元数据传给 session store。
- 实现后回跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_session_store.py tests/test_agent_router.py -q`，14 个测试通过。
- 加跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py tests/test_tools_and_registry.py tests/test_session_store.py tests/test_agent_router.py -q`，36 个测试通过。
- 加跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest -q`，完整 Python sidecar 测试通过，1 个 live golden-set 测试按环境变量条件跳过。

剩余：

- 旧历史消息不会被回填 grounded 三字段；前端仍会从 steps 做兼容推断。若未来需要对旧数据做审计级精确回填，应单独设计一次性迁移脚本和校验报告。
- 当前只解决 Agent chat 历史回放的证据状态持久化；alert brief 和 paper trading signal 的统一建议事件仍归 P4-6 决策质量闭环处理。

### 2026-06-19：P4-6 Agent Chat 决策质量来源覆盖收口

已推进：

- Agent Chat 成功回复已通过前端 `trackKpiEvent` 写入 `agent_chat_response` 事件，事件 `extra` 包含 `sessionId`、`messageId`、`grounded`、`evidenceCount`、`dataMissingReason`、fallback 状态和 step 数量。
- `trackKpiEvent` 将对象型 `extra` 规范化为 JSON 字符串，保持与 Java `KpiEventRequest.extra` / ClickHouse `extra_json` 字段契约一致。
- `/api/cognition/kpi` 新增 Agent Chat 证据覆盖指标：`agentChatCount`、`agentGroundedCount`、`agentMissingEvidenceCount`、`agentGroundedRate`。
- KPI 查询从“反馈表 + Agent 事件表强耦合 SQL”拆为两段只读查询；`cog_kpi_event` 缺失或读取失败时，只将 Agent 指标降级为 0，不清空已有 Why/告警反馈 KPI。
- `ModelOutcomePanel` 的“决策质量来源覆盖”已加入 `Agent 对话` 行，展示回复数、证据覆盖率、有证据/证据不足数量。
- `useAnalysisWorkbench` 和 `Analysis.test.js` 已固定 `/api/cognition/kpi` 的 Agent 字段映射，避免后续页面层丢字段。
- `crypto-api-service/API.md` 与 `openapi-cognition-baseline.json` 已同步 cognition KPI 的非破坏性响应字段扩展。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldKeepFeedbackKpiWhenAgentEventQueryFails -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认旧实现把反馈 KPI 和可选 Agent KPI 事件表强耦合。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，20 个测试通过。
- `npm run test:unit -- src/api/cognition.test.js src/features/copilot/components/ChatPanel.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，11 个测试通过。
- `npm run test:unit -- tests/unit/frontend-build-hygiene.test.js`，15 个测试通过。
- `python3 -m pytest tests -q`，25 个测试通过。
- `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0。

剩余：

- 当前完成的是 Agent Chat 作为第三类来源进入来源覆盖矩阵，并展示证据覆盖率；它仍不是完整 outcome 评估。
- Agent Chat 的人工“采纳/有用/误导”反馈和后续收益/风险 outcome 仍未进入统一事实表，后续应继续小步设计建议事件与反馈口径。
- Paper trading signal 仍未纳入同一来源覆盖矩阵；需要先明确模拟信号与 outcome horizon 的对应关系，再接入 P4-6。

### 2026-06-19：P4-6 Paper Trading Signal 决策质量来源覆盖收口

已推进：

- 模拟盘手动调试 Bar 与实时 Bar feed 都会通过前端 `trackKpiEvent` 写入 `paper_trading_signal` 事件，事件 `extra` 包含 `accountId`、`feedMode`、`signal`、`signalSource`、`dataSource`、`dataFreshnessMs`、`interval`、`advisoryOnly`、`lastBarTimestamp`、`strategyType`。
- 该埋点只记录模拟盘信号来源覆盖，不改变模拟盘只读边界；不会接真实下单，不会自动执行策略，不会改参数、发消息或触碰资金。
- `/api/cognition/kpi` 新增模拟盘来源覆盖指标：`paperTradingSignalCount`、`paperTradingRealtimeCount`、`paperTradingManualCount`、`paperTradingRealtimeRate`。
- KPI 查询保持三段独立降级：反馈 KPI、Agent Chat KPI、Paper Trading KPI 分开读；`cog_kpi_event` 缺失或读取失败时，只将对应可选来源指标降级为 0，不清空已有反馈 KPI。
- `ModelOutcomePanel` 的“决策质量来源覆盖”加入 `模拟盘信号` 行，展示信号总数、实时占比、实时/调试拆分。
- `useAnalysisWorkbench` 与 `Analysis.test.js` 已固定 `/api/cognition/kpi` 的 paper trading 字段映射，避免页面层丢字段。
- `crypto-api-service/API.md` 与 `openapi-cognition-baseline.json` 已同步 cognition KPI 的非破坏性响应字段扩展。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认模拟盘缺少 `paper_trading_signal` 埋点、来源覆盖面板缺少 `模拟盘信号`、分析页没有映射 paper trading KPI。
- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 paper trading KPI 字段和 builder/getter。
- 实现后回跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，5 个测试通过。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，20 个测试通过。
- 加跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js tests/unit/frontend-build-hygiene.test.js`，20 个测试通过。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，25 个测试通过。
- `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0。

剩余：

- 当前完成的是 paper trading signal 作为第四类来源进入来源覆盖矩阵，并展示实时/调试来源比例；它仍不是完整 outcome 评估。
- Paper trading 的 horizon 收益、最大不利波动、方向命中和风险阈值结果尚未统一进入决策质量事实表；后续应基于已有模拟盘持仓/成交和 outcome 口径继续小步设计。
- Agent Chat 的人工“采纳/有用/误导”反馈仍未进入统一事实表；P4-6 还需要继续把来源覆盖推进为结果闭环。

### 2026-06-19：P4-6 Paper Trading Outcome 首版观测口径

已推进：

- 模拟盘 `paper_trading_signal` KPI 事件在已有来源上下文基础上，新增携带 `resultTotalReturnPct`、`resultMaxDrawdownPct`、`resultWinRatePct`、`resultTotalTrades`、`resultFinalCapital`。
- 这些字段来自 `PaperTradingSnapshot.result`，也就是现有 backtest/paper trading engine 的模拟结果；它们不代表真实交易收益，不触发下单、改参数、发消息或资金相关副作用。
- `/api/cognition/kpi` 新增模拟盘 outcome 首版观测字段：`paperTradingOutcomeCount`、`paperTradingAvgReturnPct`、`paperTradingAvgMaxDrawdownPct`、`paperTradingAvgWinRatePct`。
- paper trading KPI 查询继续基于 `cog_kpi_event` 独立降级：只有携带 `resultTotalReturnPct` 的事件计入 outcome count；缺 result 的事件仍只计入来源覆盖，不会污染平均收益/回撤/胜率。
- `ModelOutcomePanel` 的 `模拟盘信号` 行从“信号数/实时占比”升级为“信号数/结果数 + 实时/调试拆分 + 均收/回撤/胜率”，让来源覆盖向结果观测前进一步。
- `useAnalysisWorkbench` 与 `Analysis.test.js` 已固定这些新增字段的页面映射，避免后续 API 字段在前端被静默丢弃。
- `crypto-api-service/API.md` 与 `openapi-cognition-baseline.json` 已同步 cognition KPI 的非破坏性响应字段扩展。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认模拟盘事件缺 result outcome 字段、来源覆盖面板不展示结果数和平均模拟表现、分析页未映射新增字段。
- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 paper trading outcome 字段和 builder/getter。
- 实现后回跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，5 个测试通过。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，20 个测试通过。
- 加跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js tests/unit/frontend-build-hygiene.test.js`，20 个测试通过。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，25 个测试通过。
- `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0。

剩余：

- 当前 outcome 是“每次 paper trading feed 后 snapshot 累计表现”的首版观测口径，还不是严格按单条建议 signal 的固定 horizon outcome 归因。
- 方向命中、最大不利波动、风险阈值触发、按 symbol/source/horizon 过滤仍需后续基于建议事件事实表或更细粒度 paper trading trade/equity 事实继续小步实现。
- Agent Chat 的人工“有用/误导/采纳”反馈仍未闭合；P4-6 还需要继续把来源覆盖推进为建议级质量事实。

### 2026-06-19：P4-6 Agent Chat 人工反馈首版闭环

已推进：

- Agent 回复气泡新增“有用/误导”人工反馈动作；用户消息不展示该反馈入口。
- `ChatMessageBubble` 只负责抛出结构化反馈事件，`ChatMessageList` 只做事件透传，`ChatPanel` 统一写入 `agent_chat_feedback` KPI 事件，保持 API 副作用集中在对话入口。
- `agent_chat_feedback` 事件携带 `sessionId`、`messageId`、`feedback`、`grounded`、`evidenceCount`、`dataMissingReason`、fallback 状态，便于后续复盘“用户认为有用/误导的回答是否真的有项目证据”。
- 对于 grounded 元数据落库前生成的历史消息，前端反馈事件复用 `ChatStepTimeline` 同口径的项目证据推断，避免旧消息反馈被误记为无证据。
- `/api/cognition/kpi` 新增 Agent 人工反馈指标：`agentFeedbackCount`、`agentHelpfulCount`、`agentMisleadingCount`、`agentHelpfulRate`。
- `ModelOutcomePanel` 的 `Agent 对话` 行从“回复数/证据覆盖”升级为“回复数/证据覆盖 + 人工反馈数/有用率/误导数”，让 Agent 建议质量进入同一个决策质量来源覆盖入口。
- `useAnalysisWorkbench` 与 `Analysis.test.js` 已固定这些新增字段的页面映射，避免后续 API 字段被前端静默丢弃。
- `crypto-api-service/API.md` 与 `openapi-cognition-baseline.json` 已同步 cognition KPI 的非破坏性响应字段扩展。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatPanel.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认缺少 Agent 反馈按钮、事件透传、质量面板展示和页面映射。
- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 Agent 反馈字段和 builder/getter。
- 实现后回跑 `npm run test:unit -- src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatPanel.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，11 个测试通过。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，20 个测试通过。
- `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0。

剩余：

- 本小节先覆盖“有用/误导”两类人工质量标记；“采纳参考/忽略”已在下一小节继续收口，人工备注仍未覆盖。
- Agent Chat 反馈仍是人工质量信号，不是收益/风险 outcome；后续若要纳入固定 horizon 结果，应先定义建议事件事实表、symbol/horizon/方向和证据节点关联，不能把自由文本反馈包装成金融结果。
- 本次仍保持 Agent 只建议不执行；反馈事件不触发下单、改参数、发消息或资金相关副作用。

### 2026-06-19：P4-6 Agent Chat 采纳参考口径闭环

已推进：

- Agent 回复气泡在“有用/误导”之外新增“采纳参考/忽略”动作；用户消息仍不展示反馈入口。
- `ChatMessageBubble` 继续只抛出结构化反馈事件，`ChatMessageList` 透传，`ChatPanel` 统一写入 `agent_chat_feedback` KPI 事件，避免反馈写入散落到展示组件。
- `agent_chat_feedback` 新增 `ADOPTED` 与 `IGNORED` 两类反馈值，事件仍携带 `sessionId`、`messageId`、`grounded`、`evidenceCount`、`dataMissingReason` 与 fallback 状态。
- `/api/cognition/kpi` 新增 `agentAdoptedCount`、`agentIgnoredCount`、`agentAdoptionRate`；其中 `agentAdoptionRate=ADOPTED/(ADOPTED+IGNORED)`，不混入“有用/误导”的质量反馈分母。
- `ModelOutcomePanel` 的 `Agent 对话` 行新增采纳参考口径展示，让 Agent 反馈从“质量标记”继续推进到“人工处置标记”。
- `useAnalysisWorkbench` 与 `Analysis.test.js` 已固定新增字段映射，避免 `/api/cognition/kpi` 字段在前端被静默丢弃。
- `crypto-api-service/API.md` 与 `openapi-cognition-baseline.json` 已同步 cognition KPI 的非破坏性响应字段扩展。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatPanel.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认缺少“采纳参考/忽略”按钮、事件写入、质量面板展示和页面映射。
- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 Agent 采纳字段和 builder/getter。
- 实现后回跑 `npm run test:unit -- src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatPanel.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，11 个测试通过。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，20 个测试通过。
- `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0。

剩余：

- “采纳参考”只表示用户把 Agent 建议纳入人工判断参考，不代表自动执行，也不代表建议已经产生金融收益。
- Agent Chat 仍未具备固定 horizon 的收益/风险 outcome 归因；后续应先定义建议事件事实表，明确 symbol、horizon、方向、证据节点和反馈之间的关联。
- 人工备注仍未纳入统一决策质量事实；如果后续要做备注，应先定义脱敏、存储、检索和前端展示边界。
- 本次继续保持 Agent 只建议不执行；反馈事件不触发下单、改参数、发消息、资金相关动作或通知发送。

### 2026-06-19：P4-7 DQ lifecycle transition helper 小步拆分

已推进：

- 新增包内 `DqIncidentLifecycleTransitions`，把 DQ incident 生命周期状态机从 `DqIncidentMonitorService` 中抽出为纯计算 helper。
- 新增 `DqIncidentLifecycleTransitionsTest`，固定 active incident + remediation 进入 `MITIGATING`、ack 后不再要求人工动作、同一生命周期状态保留原 `updatedAt`、信号恢复时从 `RECOVERING` 进入 `CLOSED`。
- `DqIncidentMonitorService` 保留 Redis 读写、lifecycle audit 写入、WebSocket 实时广播、remediation 计算和 REST 行为，只在 `withLifecycleState(...)` 内委托 helper 计算状态。
- 该治理继续不以文件行数为标准；价值在于把 P4 报告点名的 DQ 状态机决策边界从服务副作用中剥离出来，后续可以在不启动 Redis/WebSocket 的情况下验证生命周期口径。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentLifecycleTransitionsTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentLifecycleTransitions` helper 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentLifecycleTransitionsTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 10 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 31 个测试通过。

剩余：

- DQ incident 的 Redis 读写与调度边界仍在 `DqIncidentMonitorService`；后续如果继续治理，应先固定读写契约或 scheduler 触发契约，再小步抽出，不应一次性重构。
- 当前 lifecycle helper 只承接状态机计算，不承接审计 payload；审计字段仍由既有 `DqIncidentAuditPayloads` 负责，保持证据 payload 与状态计算边界分离。

### 2026-06-19：P4-7 DQ audit history Redis list store 小步拆分

已推进：

- 新增包内 `DqIncidentAuditHistoryStore`，把 DQ remediation、manual override、incident ack、incident lifecycle 四类 audit history 的 Redis list 读写边界从 `DqIncidentMonitorService` 中抽出。
- 新增 `DqIncidentAuditHistoryStoreTest`，固定 audit history 读取 limit clamp、Map key 字符串归一化、非 Map/空 Map 过滤、Redis 读取异常返回空列表、写入时 `leftPush/trim/expire(7 days)` 与写入异常降级。
- `DqIncidentMonitorService` 保留原有 Redis key、audit payload 生成、写入时机、REST API、WebSocket topic 和 DQ 决策行为，只委托 store 处理 audit list 的通用读写。
- 该治理不迁移 Redis 存储技术栈，也不声明完成 `StringRedisTemplate` 迁移；价值在于先把重复 Redis list 操作集中到可测试边界，为后续 JSON 字符串口径迁移降低风险。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditHistoryStoreTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentAuditHistoryStore` 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditHistoryStoreTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 11 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 35 个测试通过。

剩余：

- DQ incident 的 current snapshot、current remediation、manual override、acknowledgement 和 gap report value key 已在下一小节收口到 `DqIncidentCurrentStateStore`；当时剩余的 audit history list JSON 字符串迁移已在后续 `StringRedisTemplate` 收口小节完成。
- 调度边界仍在 `DqIncidentMonitorService.refresh()` / `ScheduledJobCoordinator`，后续如治理 scheduler 触发，应先补 scheduled refresh characterization tests，避免影响本地运行和监控刷新节奏。

### 2026-06-19：P4-7 DQ current state Redis value store 小步拆分

已推进：

- 新增包内 `DqIncidentCurrentStateStore`，把 DQ incident current snapshot、current remediation plan、current gap report、manual override、incident acknowledgement 五类 Redis value key 读写边界从 `DqIncidentMonitorService` 中抽出。
- 新增并扩展 `DqIncidentCurrentStateStoreTest`，固定 `monitor:dq:incident:current` 与 `monitor:dq:gap-report:current` 的 10 分钟 TTL、`control:collector:dq:remediation:current` 使用 remediation plan 自身 TTL、manual override 与 acknowledgement 使用调用方提供 TTL，以及读取时 Map key 字符串归一化。
- `DqIncidentMonitorService` 保留 payload 生成、active/expire 判定、TTL 计算、状态机决策、审计写入、WebSocket 广播、REST API 和调度行为，只委托 store 处理 current value key 的通用 Redis 读写。
- current value key 写入从对象 Map 调整为 JSON 字符串；读取端兼容旧 Map 和新 JSON 字符串，避免运行中旧 key 尚未过期时断链。
- 该治理仍不声明完成 `StringRedisTemplate` 迁移；价值在于先把 current value key 的跨模块 JSON 字符串契约集中到可测试边界，为后续按 key 族切换模板类型降低风险。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentCurrentStateStore` helper 不存在。
- 扩展测试后再次按 TDD 红灯，确认 `readManualOverride()`、`persistManualOverride(...)`、`readAcknowledgement()`、`persistAcknowledgement(...)` 方法缺失。
- 第三次按 TDD 红灯，确认当前 store 仍写入 Map 而非 JSON 字符串，且无法解析 JSON 字符串读取结果。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 16 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 44 个测试通过。

剩余：

- DQ incident current value 读写边界已收口到 `DqIncidentCurrentStateStore`，且写入值已是 JSON 字符串；当时剩余的 `StringRedisTemplate` 模板切换已在下一小节继续收口。
- 调度边界仍在 `DqIncidentMonitorService.refresh()` / `ScheduledJobCoordinator`，后续如治理 scheduler 触发，应先补 scheduled refresh characterization tests，避免影响本地运行和监控刷新节奏。

### 2026-06-20：P4-7 DQ current state Redis value store StringRedisTemplate 收口

已推进：

- `DqIncidentCurrentStateStore` 底层模板从 `RedisTemplate<String, Object>` 切换为 `StringRedisTemplate`，五类 DQ current value key 现在按 Redis 字符串读写 JSON payload。
- `DqIncidentMonitorService` 构造器在该小节当时明确区分两类 Redis 依赖：`RedisTemplate<String, Object>` 继续承接 source health 与 audit history list，`StringRedisTemplate` 专门承接 current snapshot、current remediation、current gap report、manual override、acknowledgement 这些跨模块 current value key；后续小节已继续收口 audit history 与 source health。
- `DqIncidentCurrentStateStoreTest` 改为直接验证 `ValueOperations<String, String>`，移除 current value 写入路径上的 `Object` captor 和 Map 写入口径，避免“写的是 JSON 字符串但模板仍是对象模板”的半迁移状态继续存在。
- `DqIncidentMonitorServiceTest` 固定 scheduled refresh、manual override、incident acknowledgement 的 current value 写入必须命中 `StringRedisTemplate`，同时在该阶段刻意保留两条未收口边界：source health 对象读路径与 audit history 对象 list 写路径；这两个边界已在后续小节分别收口。
- 该治理仍不以文件行数为标准；价值在于把 P4 报告前一小节明确列出的剩余风险落到代码契约上，进一步落实跨模块 Redis JSON 字符串 + `StringRedisTemplate` 的运行约定。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentCurrentStateStore` 与 `DqIncidentMonitorService` 仍只接受 `RedisTemplate<String,Object>`。
- 实现后回跑同一命令，`DqIncidentCurrentStateStoreTest` 9 个测试、`DqIncidentMonitorServiceTest` 7 个测试通过，共 16 个测试通过。

剩余：

- audit history list 当时仍沿用既有 `RedisTemplate` 对象写入；该剩余项已在下一小节按 list JSON 读写契约继续收口。
- 该阶段 source health Redis JSON 字符串事实源尚未收口；该剩余项已在后续 source health Redis JSON 字符串事实源收口小节连同写入端、`SourceHealthEvidenceService`、`MonitorController.sources` 与 `/api/internal/ops/runtime` 回归一起推进。
- 调度边界仍在 `DqIncidentMonitorService.refresh()` / `ScheduledJobCoordinator`，后续治理 scheduler 触发时仍应先补 characterization tests。

### 2026-06-20：P4-7 DQ audit history Redis list store StringRedisTemplate 收口

已推进：

- `DqIncidentAuditHistoryStore` 底层模板从 `RedisTemplate<String, Object>` 切换为 `StringRedisTemplate`，DQ remediation、manual override、incident acknowledgement、incident lifecycle 四类 audit history list 现在统一 leftPush JSON 字符串。
- audit history 读取端从 `List<Object>` / Map 过滤改为 `List<String>` / JSON 解析；非法 JSON、空 JSON 对象和空值会被过滤，不影响整批历史读取。
- `DqIncidentMonitorService` 在该小节继续明确区分 Redis 边界：当时 DQ current value keys 与 audit history list 已由 `StringRedisTemplate` 承接，source health 对象读路径尚未迁移；该读路径已在后续 source health 收口小节改为共享事实源服务。
- `DqIncidentAuditHistoryStoreTest` 固定 list JSON 读写、limit clamp、trim、7 天 expire 与 Redis 异常降级。
- `DqIncidentMonitorServiceTest` 固定 scheduled refresh、manual override、manual override expire、incident ack 等路径的 audit history 写入必须命中 `StringRedisTemplate.opsForList()`，并解析 JSON 验证 trigger、previous/current plan、ack lifecycle 等关键审计字段。
- 该治理继续不以文件行数为标准；价值在于把 DQ 复盘证据链从对象 Redis 模板推进到跨模块可审查的 JSON 字符串契约，减少运行时序列化歧义。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAuditHistoryStoreTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentAuditHistoryStore` 仍只接受 `RedisTemplate<String,Object>`。
- 实现后回跑同一命令，`DqIncidentAuditHistoryStoreTest` 4 个测试、`DqIncidentMonitorServiceTest` 7 个测试通过，共 11 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 44 个测试通过。

剩余：

- 该阶段 source health 仍停留在“共享解释服务 + 旧存储读写”的中间态；该剩余项已在下一小节连同 collector 写入端与 `/api/monitor/sources`、`/api/internal/ops/runtime` 回归一起推进。
- 调度边界仍在 `DqIncidentMonitorService.refresh()` / `ScheduledJobCoordinator`；下一步如继续治理 DQ 后端，应先补 scheduler trigger characterization tests。
- 现有 Redis 中如残留旧对象序列化 audit list item，`StringRedisTemplate` 读端不会把它包装成可信 JSON 证据；生产迁移时应依赖 7 天 TTL 自然过期或单独设计一次性清理脚本，不能在读端静默伪造历史。

### 2026-06-20：P4-2 source health Redis JSON 字符串事实源收口

已推进：

- `crypto-collector` 的 `SourceHealthService` 从 `RedisTemplate<String, Object>` 切换为 `StringRedisTemplate`，`monitor:source:health:global` 与 `monitor:source:health:symbol:*` 现在写入 JSON 字符串，coverage/degraded 等标量监控 key 写入字符串值。
- `crypto-api-service` 的 `SourceHealthEvidenceService` 与 `SourceHealthMetricsScheduler` 从 `RedisTemplate<String, Object>` 切换为 `StringRedisTemplate`，source health 读口径现在以 Redis JSON 字符串为事实源。
- `DqIncidentMonitorService` 不再直接读取 `monitor:source:health:global`，改为复用 `SourceHealthEvidenceService.getSourceHealth(null)`；DQ incident、`/api/monitor/sources` 与 `/api/internal/ops/runtime` 现在共享同一 source health 证据解释口径。
- `MonitorControllerIntegrationTest` 将 `/api/monitor/sources` 的 source health fixture 改为 JSON 字符串，覆盖 selected source connectivity 与 heartbeat stale 诊断。
- 新增 `SourceHealthServiceTest`，固定 collector 写端必须把全局 source health payload 写成可解析 JSON 字符串，并验证 `trackedSymbols`、`activeSymbols`、`expectedSources`、`globalCoverage`、`sourceActiveSymbols` 等关键字段。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,DqIncidentMonitorServiceTest,MonitorControllerIntegrationTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 API 读端、scheduler 与 DQ incident 构造器仍要求 `RedisTemplate<String,Object>`。
- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=SourceHealthServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 collector 写端仍要求 `RedisTemplate<String,Object>`。
- 实现后回跑 API 目标测试，`InternalDataControllerTest` 3 个、`MonitorControllerIntegrationTest` 11 个、`SourceHealthMetricsSchedulerTest` 1 个、`SourceHealthEvidenceServiceTest` 2 个、`DqIncidentMonitorServiceTest` 7 个通过，共 24 个测试通过。
- 实现后回跑 collector 目标测试，`SourceHealthServiceTest` 1 个测试通过。

剩余：

- 该小节只收口 source health 相关 Redis key；项目中仍存在其他领域的 `RedisTemplate<String, Object>` 使用，例如 market/fusion/model/strategy 等内部对象读写路径，不能由本小节推断为全项目 Redis 模板迁移完成。
- 现有 Redis 中如残留旧 Java 对象序列化的 source health value，新的 `StringRedisTemplate` 读端不会把它包装成可信 JSON 证据；source health key 默认 5 分钟 TTL，可依赖自然过期，若生产环境需立即切换则应单独设计一次性清理或滚动重启步骤。
- DQ scheduler 触发边界当时仍在 `DqIncidentMonitorService.refresh()` / `ScheduledJobCoordinator`，该剩余项已在下一小节先补 scheduler trigger characterization tests，再继续收口。

### 2026-06-20：P4-7 DQ scheduler trigger 边界 characterization

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定 `refresh()` 必须只通过 `ScheduledJobCoordinator.run("dq-incident-monitor", action)` 触发业务刷新。
- 当 coordinator 返回 `false` 表示跳过时，`refresh()` 现在返回 `false`，且不得触碰 ClickHouse、source health 证据服务或 WebSocket 推送，当前 snapshot 保持 `STARTING`。
- 当 coordinator 放行动作时，`refresh()` 返回 `true`，并由 coordinator 内部执行 `refreshInternal()`，再进入既有 DQ incident 评估、current state 持久化、audit 和实时事件逻辑。
- `@Scheduled` 方法的返回值仅作为测试和未来运行观测边界使用；Spring 定时触发仍忽略该返回值，不新增 API、不改变调度频率、不改变 DQ 阈值、Redis key、WebSocket topic 或 remediation 决策。
- 该治理不以 `DqIncidentMonitorService` 行数变化为目标；价值在于先把报告中多次列为剩余风险的 scheduler 触发边界变成可测试契约，为后续拆状态机、读写边界或调度指标打底。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `refresh()` 仍为 `void`，无法观察 coordinator 执行/跳过结果。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 9 个测试通过。

剩余：

- 当前只固定 scheduler trigger 的执行/跳过边界；`refreshInternal()` 内部仍承接 DQ 评估、状态持久化、audit、remediation 和实时广播，后续若继续拆分仍必须先补对应 characterization tests。
- Redis scheduler 的分布式锁、execution guard、fallback-local 细节已有 `RedisScheduledJobCoordinatorTest`/`SchedulerCoordinatorMonitorServiceTest` 覆盖；本小节不重复治理 coordinator 实现本身。

### 2026-06-20：P4-7 DQ refresh result 结构化边界

已推进：

- 在 scheduler trigger 契约已固定之后，继续给 `DqIncidentMonitorService.refreshInternal()` 增加同包可见 `DqRefreshResult`，显式承载 raw snapshot、最终 lifecycle snapshot、前后 remediation plan、manual override、acknowledgement、DQ incident broadcast 与 system message broadcast outcome。
- `refreshInternal()` 从纯副作用入口收敛为“计算 refresh result → 提交 current state/audit/realtime 副作用 → 返回 result”的结构；这让后续继续拆分评估、持久化、审计或调度指标时有可测试的中间事实，而不是只能从 Redis/WebSocket 调用反推。
- 新增 characterization test 固定 burst + source degraded 场景下的 refresh result：raw/final status 均为 `ALERT`、lifecycle 为 `MITIGATING`、operator action required、remediation action 为 `PAUSE_EXCHANGE_AND_REDUCE_LOAD`、manual override 与 acknowledgement 均 inactive、两类广播 outcome 均为 true。
- `DqRefreshResult` 不作为 REST/API 契约暴露，只用于服务内部和同包测试；本小节不改变 DQ 阈值、Redis key、WebSocket topic、manual override/ack REST 行为或 remediation 决策。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqRefreshResult` 不存在，`refreshInternal()` 无法返回结构化刷新结果。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 10 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 53 个测试通过。

剩余：

- 当前只是给 scheduled refresh 建立结构化中间事实；`applyCurrentState(...)` 的手动接管、释放、ack 路径仍保留既有流程，后续如继续治理应先补相应 result/side-effect characterization。
- `refreshInternal()` 内部的 DQ 评估查询与 remediation symbol summary 查询仍直接依赖 `ClickHouseRepository`；如继续拆 source routing / query boundary，应围绕真实查询入参、异常降级和 source health evidence 先补测试。

### 2026-06-20：P4-7 collector DQ remediation JSON 控制命令收口

已推进：

- `DataCollectorService` 的 DQ remediation 控制命令读取边界收紧为：只要注入了 `StringRedisTemplate`，就以 `control:collector:dq:remediation:current` 的 JSON 字符串为唯一事实源；旧 `RedisTemplate<String,Object>` Map fallback 只保留给未注入 `StringRedisTemplate` 的旧单测/兼容构造路径。
- 新增 collector characterization tests，固定 JSON 字符串 remediation plan 会驱动 Binance symbol suppression，同时验证有 `StringRedisTemplate` 时即使 key 缺失，也不得回退读取旧对象 payload，避免迁移期残留对象命令继续影响生产采集运行。
- 该治理与前序 API `DqIncidentCurrentStateStore` JSON 字符串写入契约闭合：Java API 写 JSON 字符串，collector 读 JSON 字符串，跨模块 DQ 控制命令不再依赖 Java 对象序列化。
- 本小节不改变 load shedding 决策、subscription switch/rollback 逻辑、Redis key 名称、DQ remediation payload schema 或交易所连接策略。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=DataCollectorServiceSwitchTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于有 `StringRedisTemplate` 且 JSON key 缺失时仍读取旧对象 Redis fallback。
- 实现后回跑同一命令，`DataCollectorServiceSwitchTest` 9 个测试通过。
- 加跑 `mvn -pl crypto-collector -am -Dtest=DataCollectorServiceSwitchTest,DataCollectorServiceConnectionTest,DataCollectorServiceLeadershipTest,DataCollectorServiceRateTest,SourceHealthServiceTest,CollectorLeadershipCoordinatorTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 41 个测试通过。

剩余：

- collector 中 Kafka monitor stats、leadership、行情内部状态等仍存在 `RedisTemplate<String,Object>` 使用；这些不是本次 DQ 跨模块控制命令边界，后续如治理应逐 key 分析读写方和迁移成本。
- DataCollectorService 的 symbol planning、subscription switching 与 load shedding orchestration 仍集中在同一服务内；下一步如继续 P4-7，应优先围绕 source routing / load profile decision 的纯计算边界补测试，而不是按文件大小拆分。

### 2026-06-20：P4-7 collector source routing policy 纯函数边界

已推进：

- 在 `CollectorLoadSheddingPolicy` 中新增 `applyDqSuppression(...)`，把 DQ remediation 对交易所、暂停交易所、按标准交易对过滤的 source routing 决策从 `DataCollectorService` 私有方法中抽出。
- `DataCollectorService.reconcileLoadSheddingState()` 现在只委托 policy 计算 DQ suppression 后的 OKX / Binance / Bybit 目标交易对，再继续沿用既有 load shedding、subscription switch、rollback 与 source health baseline 流程。
- 新增 policy 级 characterization tests，固定 inactive command 原样保留配置交易对、matching exchange pause 返回空列表、Binance 原始 symbol 通过标准交易对过滤且保持原顺序。
- 该治理不改变 Redis key、DQ remediation schema、load shedding 激活窗口、订阅切换/回滚逻辑或交易所连接策略；价值在于把 collector source routing 的一段纯决策从 WebSocket 编排副作用中分离出来，后续可以继续围绕 load profile plan 做更小粒度验证。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=DataCollectorServiceRateTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `CollectorLoadSheddingPolicy.applyDqSuppression(...)` 不存在。
- 实现后回跑同一命令，`DataCollectorServiceRateTest` 13 个测试通过。
- 加跑 `mvn -pl crypto-collector -am -Dtest=DataCollectorServiceSwitchTest,DataCollectorServiceConnectionTest,DataCollectorServiceLeadershipTest,DataCollectorServiceRateTest,SourceHealthServiceTest,CollectorLeadershipCoordinatorTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 44 个测试通过。

剩余：

- 这次只抽出 DQ suppression source routing 决策；完整 load profile plan、subscription switch/rollback 仍在 `DataCollectorService` 中，后续应继续先补 characterization tests，再把“计算目标 profile”和“提交订阅副作用”分开。
- collector 其他 RedisTemplate 使用仍需逐 key 审查读写双方，不能由本次 DQ source routing policy 提取推断为 collector Redis 治理完成。

### 2026-06-20：P4-7 collector load profile plan 纯计算边界

已推进：

- 在 `CollectorLoadSheddingPolicy` 中新增 `LoadProfilePlan` 与 `planLoadProfile(...)`，把 ingress load shedding 状态切换、DQ suppression、force load shedding、核心交易对选择和 reason 组装收敛为纯计算结果。
- `DataCollectorService.reconcileLoadSheddingState()` 现在先计算 `LoadProfilePlan`，再把 plan 交给既有 `applyLoadProfile(...)` 提交订阅切换、回滚和 source health baseline 副作用。
- 新增 policy 级 characterization tests，固定 ingress 压力激活时选择核心交易对、DQ suppression 必须先于强制核心选择执行，且 reason 保持既有审计语义。
- 本小节不改变 Redis key、DQ remediation schema、load shedding 时间窗口、WebSocket 重建、订阅回滚或交易所连接策略；价值在于把“目标 profile 应该是什么”和“如何提交 WebSocket 副作用”切成两个更可测试的边界。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=DataCollectorServiceRateTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因为 `CollectorLoadSheddingPolicy.LoadProfilePlan` 与 `planLoadProfile(...)` 不存在。
- 实现后回跑同一命令，`DataCollectorServiceRateTest` 15 个测试通过。
- 加跑 `mvn -pl crypto-collector -am -Dtest=DataCollectorServiceSwitchTest,DataCollectorServiceConnectionTest,DataCollectorServiceLeadershipTest,DataCollectorServiceRateTest,SourceHealthServiceTest,CollectorLeadershipCoordinatorTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 46 个测试通过。

剩余：

- `applyLoadProfile(...)`、`switchSubscriptions(...)`、`commitLoadProfile(...)` 与 `rollbackLoadProfile(...)` 仍在 `DataCollectorService` 中，后续如果继续治理应先固定“提交计划失败时回滚原 profile”的更细粒度 characterization，再考虑抽出提交器。
- `DataCollectorService` 中 Kafka monitor stats、leadership、行情连接恢复等 Redis/Object 与 WebSocket 生命周期职责仍未拆分；这些边界应继续逐项验证，不应因为已有 plan 提取就声明 collector 治理完成。

### 2026-06-20：P4-7 collector load profile 提交器小步拆分

已推进：

- 新增包内 `CollectorLoadProfileState`，把 active/target profile 的 OKX、Binance、Bybit 交易对和两类 load shedding 状态从 `DataCollectorService` 私有 record 中提升为可测试值对象。
- 新增包内 `CollectorLoadProfileApplier`，固定 load profile 提交流程：profile 未变化时不触碰订阅和提交；profile 变化时先切订阅再提交状态；目标提交失败时必须切回 previous profile 并提交 previous state。
- `DataCollectorService.applyLoadProfile(...)` 现在只负责 normalization、切换意图日志和把 `switchSubscriptions(...)` / `commitLoadProfile(...)` 作为回调交给提交器；错误与回滚日志仍保留在服务编排层，避免提交器单测输出预期异常栈。
- 本小节不改变 Redis key、DQ remediation schema、load shedding plan、WebSocket rebuild 顺序、source health baseline 语义或交易所连接策略；价值在于把报告上一小节留下的“提交计划失败时回滚原 profile”从服务副作用里抽成独立可测试契约。
- 这不是按文件大小拆分。拆分依据是“订阅提交/状态提交/回滚”已经是 collector 运行可信边界，必须能在不启动 WebSocket 和 Redis 的情况下验证。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=CollectorLoadProfileApplierTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `CollectorLoadProfileState` / `CollectorLoadProfileApplier` 边界不存在。
- 实现后回跑同一命令，`CollectorLoadProfileApplierTest` 3 个测试通过，覆盖 unchanged skip、changed commit、target commit failure rollback。
- 加跑 `mvn -pl crypto-collector -am -Dtest=CollectorLoadProfileApplierTest,DataCollectorServiceSwitchTest,DataCollectorServiceConnectionTest,DataCollectorServiceLeadershipTest,DataCollectorServiceRateTest,SourceHealthServiceTest,CollectorLeadershipCoordinatorTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 49 个测试通过，确认 collector 切换、连接、领导权、降载、source health 回归不退化。

剩余：

- `switchSubscriptions(...)` 具体 WebSocket rebuild、`commitLoadProfile(...)` 的 source health baseline 副作用仍在 `DataCollectorService`，这是刻意保留的运行编排边界；后续如继续治理，应先固定 rebuild 失败、baseline 失败、rollback 失败三类服务级 characterization。
- `DataCollectorService` 中 Kafka monitor stats、leadership、行情连接恢复等 Redis/Object 与 WebSocket 生命周期职责仍未拆分；这些不应由本次提交器抽取推断为 collector 热点治理完成。

### 2026-06-20：P4-7 collector load profile baseline 原子提交守卫

已推进：

- 扩展 `DataCollectorServiceSwitchTest`，固定目标 profile 的 source health baseline 提交失败时，`DataCollectorService` 不得在 baseline 回调期间提前暴露 target active profile。
- `commitLoadProfile(...)` 的提交顺序调整为：先用目标 profile 刷新 source health expected coverage baseline，baseline 成功后再发布 `activeOkxSymbols/activeBinanceSymbols/activeBybitSymbols`、load shedding 标志和 tracked symbols。
- 该改动封住了一个运行可信边界：如果 baseline 提交失败，collector 不会短暂把自身 active profile 标记为已切到目标 profile，避免后续监控、reconnect 分组或 source coverage 判断读到未提交成功的状态。
- 本小节不改变 load profile plan、WebSocket rebuild 顺序、DQ remediation schema、Redis key 或交易所连接策略；它只收紧“状态发布必须晚于 baseline 提交成功”的原子性。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=DataCollectorServiceSwitchTest#reconcileLoadSheddingShouldNotExposeTargetProfileBeforeBaselineCommitSucceeds -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败原因是 baseline 回调期间 `activeOkxSymbols` 已经变成 target `[BTC-USDT]`。
- 实现后回跑同一命令通过，固定 baseline 失败时 active profile 仍保持 previous `[BTC-USDT, ETH-USDT]`。
- 加跑 `mvn -pl crypto-collector -am -Dtest=CollectorLoadProfileApplierTest,DataCollectorServiceSwitchTest,DataCollectorServiceConnectionTest,DataCollectorServiceLeadershipTest,DataCollectorServiceRateTest,SourceHealthServiceTest,CollectorLeadershipCoordinatorTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 50 个测试通过，确认 collector 切换、连接、领导权、降载、source health 回归不退化。

剩余：

- 当前已固定 baseline 失败不污染 active profile；但 rollback switch 本身失败后的运行态恢复仍只能依赖服务日志与现有状态，后续如继续治理，应先补“rollback switch 失败”和“rollback baseline 失败”的服务级 characterization。
- `DataCollectorService` 的 WebSocket rebuild 细节、Kafka monitor stats、leadership、行情连接恢复等职责仍未拆分；这些边界应继续逐项验证，不应因为 baseline 原子性收紧就声明 collector 热点治理完成。

### 2026-06-20：P4-7 collector load profile 失败阶段可观测性

已推进：

- `CollectorLoadProfileApplier.ApplyResult` 新增结构化失败阶段：`TARGET_SWITCH`、`TARGET_COMMIT`、`ROLLBACK_SWITCH`、`ROLLBACK_COMMIT`。
- `CollectorLoadProfileApplier` 将目标订阅切换、目标状态提交、回滚订阅切换、回滚状态提交四段 catch 拆开，避免运行时只看到一个模糊的 switch/rollback error。
- `DataCollectorService` 的 load profile 失败日志现在输出 `originalStage` 与 `rollbackStage`，baseline 失败会被标记为 `TARGET_COMMIT`，rollback rebuild 失败会被标记为 `ROLLBACK_SWITCH`，rollback baseline 失败会被标记为 `ROLLBACK_COMMIT`。
- 该治理不改变 load profile plan、WebSocket rebuild 顺序、source health baseline 原子提交、Redis key、DQ remediation schema 或交易所连接策略；价值在于把上一小节留下的 rollback switch / rollback baseline 运行风险先变成可诊断、可测试的事实。
- 这仍不是按文件大小拆分。拆分依据是 collector 降载切换失败时的恢复阶段会影响运行排障和后续可观测指标，必须先具备明确阶段语义。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=CollectorLoadProfileApplierTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于缺少 `FailureStage`、`originalFailureStage()` 与 `rollbackFailureStage()`。
- 实现后回跑同一命令，`CollectorLoadProfileApplierTest` 6 个测试通过，覆盖 unchanged skip、changed commit、target commit rollback、target switch failure、rollback switch failure、rollback commit failure。
- 加跑 `mvn -pl crypto-collector -am -Dtest=CollectorLoadProfileApplierTest,DataCollectorServiceSwitchTest,DataCollectorServiceConnectionTest,DataCollectorServiceLeadershipTest,DataCollectorServiceRateTest,SourceHealthServiceTest,CollectorLeadershipCoordinatorTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 53 个测试通过，确认 collector 切换、连接、领导权、降载、source health 回归不退化。

剩余：

- 当前完成的是失败阶段结构化和日志可诊断性；如果后续要把 rollback switch / rollback baseline 转成运行指标、告警或 ReleaseGate 观测项，应先定义字段和阈值，再补测试。
- `DataCollectorService` 的 WebSocket rebuild 细节、Kafka monitor stats、leadership、行情连接恢复等职责仍未拆分；这些边界应继续逐项验证，不应因为失败阶段可观测性增强就声明 collector 热点治理完成。

### 2026-06-20：P4-7 collector load profile 失败阶段指标化

已推进：

- 新增 `CollectorLoadProfileMetrics`，通过 Micrometer 暴露低基数 counter：`collector.load_profile.apply{outcome=...}` 与 `collector.load_profile.failure{stage=...,phase=...}`。
- `DataCollectorService` 在每次 load profile apply 返回后记录指标，失败阶段沿用上一小节的结构化结果：target switch、target commit、rollback switch、rollback commit。
- 指标 tag 不包含 reason、symbol、exception message 等高基数字段，只保留 outcome/stage/phase，避免运行监控本身引入 Prometheus cardinality 风险。
- 该治理不改变 load profile plan、WebSocket rebuild 顺序、source health baseline 原子提交、Redis key、DQ remediation schema 或交易所连接策略；价值在于把“日志可诊断”推进到“运行可观测”，便于后续 ReleaseGate、告警或仪表盘接入。
- 这仍不是按文件大小治理。抽取依据是 collector 降载切换失败属于生产运行可信边界，需要能被指标系统稳定观测，而不是只靠人工翻日志。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-collector -am -Dtest=CollectorLoadProfileMetricsTest,DataCollectorServiceSwitchTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于缺少 `CollectorLoadProfileMetrics`。
- 实现后回跑同一命令，`CollectorLoadProfileMetricsTest` 1 个测试、`DataCollectorServiceSwitchTest` 11 个测试通过，共 12 个测试通过。
- 加跑 `mvn -pl crypto-collector -am -Dtest=CollectorLoadProfileMetricsTest,CollectorLoadProfileApplierTest,DataCollectorServiceSwitchTest,DataCollectorServiceConnectionTest,DataCollectorServiceLeadershipTest,DataCollectorServiceRateTest,SourceHealthServiceTest,CollectorLeadershipCoordinatorTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 55 个测试通过，确认 collector 切换、连接、领导权、降载、source health 与新增指标回归不退化。

剩余：

- 当前只暴露 collector load profile apply/failure 指标；尚未把这些指标接入 ReleaseGate、告警规则或前端运行总览。后续如接入，应先定义阈值、窗口、降噪策略和展示口径。
- `DataCollectorService` 的 WebSocket rebuild 细节、Kafka monitor stats、leadership、行情连接恢复等职责仍未拆分；这些边界应继续逐项验证，不应因为指标化完成就声明 collector 热点治理完成。

### 2026-06-20：P4-7 DQ command current state result 结构化边界

已推进：

- 在 `DqIncidentMonitorService` 中为手动接管、释放人工接管、incident ack 共用的 `applyCurrentState(...)` 增加同包可见 `DqCurrentStateResult`，显式承载 previous snapshot、当前 lifecycle snapshot、previous/effective remediation plan、manual override、acknowledgement、triggerType 与两类广播 outcome。
- `applyManualOverride(...)`、`releaseManualOverride(...)`、`acknowledgeIncident(...)` 的公开返回契约保持不变；结构化 result 只用于服务内部和同包测试，不新增 REST/API 字段，不改变 Redis key、WebSocket topic、DQ 阈值、remediation 决策或人工操作语义。
- 新增 characterization test 固定 `MANUAL_OVERRIDE_RELEASED` 这类命令路径会返回可审查的 current-state result：保留前态 `ALERT`，当前 lifecycle 仍为 `MITIGATING`，effective plan 为 `PAUSE_EXCHANGE_AND_REDUCE_LOAD`，manual override / acknowledgement 状态和广播 outcome 均可直接断言。
- 该治理不以减少行数为目标；价值在于把此前只靠 Redis/WebSocket 副作用反推的命令路径，推进为可测试的中间事实，为后续拆 `applyCurrentState(...)` 的持久化、audit、realtime broadcast 副作用打底。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqCurrentStateResult` 不存在且 `applyCurrentState(String)` 仍为 private。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 11 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 54 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health 与 monitor/internal controller 边界不回退。

剩余：

- 当前只是让命令路径产生结构化中间事实；`applyCurrentState(...)` 内部仍直接提交 current state、remediation audit、realtime WebSocket 与 system message 副作用。后续如继续治理，应先分别固定这些副作用的 result/失败降级契约，再小步拆出提交器。
- `refreshInternal()` 与 `applyCurrentState(...)` 仍分别维护 scheduled refresh 和命令触发两套提交流程；后续若要统一，应先证明 triggerType、manual override expiry、ack lifecycle audit 和广播节流语义不会被混淆。

### 2026-06-20：P4-7 DQ command realtime broadcast 失败降级契约

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定命令路径 `applyCurrentState("MANUAL_OVERRIDE_RELEASED")` 在 DQ incident WebSocket 推送抛异常时，不得继续发送 system message，也不得把异常向上抛给手动接管、释放或 ack 调用方。
- `DqIncidentMonitorService` 新增内部 `DqBroadcastResult` 与 `publishRealtimePayload(...)`，把 DQ realtime payload 推送和 system message 推送的 outcome 显式记录到 `DqCurrentStateResult` / `DqRefreshResult`。
- 命令路径在 realtime 推送失败时仍保留已经计算并提交的 current snapshot 与 effective remediation plan，返回 `dqIncidentBroadcasted=false`、`systemMessageBroadcasted=false`，让调用方和测试能区分“状态已更新”与“广播失败”。
- scheduled refresh 路径也复用同一广播 helper；只有 DQ incident payload 实际推送成功时才推进 `lastBroadcastAtMs` / `lastBroadcastStatus`，避免推送失败后错误消耗广播冷却窗口。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override / ack 语义或 remediation 决策；价值在于把上一小节留下的 realtime/system message 副作用失败边界变成可测试契约。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `webSocketPushService.pushDqIncident(...)` 抛出 `websocket unavailable` 会穿透 `applyCurrentState(...)`。
- 实现降级后回跑同一命令，`DqIncidentMonitorServiceTest` 12 个测试通过；测试日志保留预期 warning，证明异常被捕获并降级。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 55 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health 与 monitor/internal controller 边界不回退。

剩余：

- current state 持久化失败、remediation audit 写入失败和 realtime broadcast 失败仍不是统一提交器模型；本小节只固定广播失败降级契约，不声称完成 `applyCurrentState(...)` 全部副作用拆分。
- `WebSocketPushService` 当前真实实现内部也会捕获部分推送异常，因此 `DqBroadcastResult` 只能反映实现或代理向上抛出的失败，不能证明客户端一定收到消息；后续如需要端到端 delivery 语义，应单独设计 ack/metrics，而不是把本地方法调用成功当作投递成功。
- `refreshInternal()` 与 `applyCurrentState(...)` 仍分别维护 scheduled refresh 和命令触发提交流程；后续统一前仍需继续证明 triggerType、manual override expiry、ack lifecycle audit 和广播节流语义不会被混淆。

### 2026-06-20：P4-7 DQ current-state/audit 提交结果边界

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定命令路径 current state Redis 写入失败时，`applyCurrentState(...)` 不再把异常穿透为不可观察失败，而是返回 `currentStatePersisted=false`，并跳过 remediation audit 与 realtime/system message 广播。
- 扩展同一测试，固定 remediation audit list 写入失败时，current state 提交仍可成功，realtime/system message 仍按既有语义广播，但 `DqCurrentStateResult` 返回 `remediationAuditRequired=true`、`remediationAuditPersisted=false`。
- `DqIncidentAuditHistoryStore.append(...)` 从 `void` 改为返回 boolean；仍保留原有异常吞吐和 warning 行为，但调用方现在能把 audit 写入成败纳入结构化结果。
- `DqIncidentMonitorService` 新增内部 `DqStateSubmissionResult` / `DqAuditResult`，并让 scheduled refresh 与 command current-state 共用 `submitCurrentState(...)`：先提交 current state，再记录 remediation audit，最后按需广播 realtime payload。
- 当 current state 提交失败时，后续 audit 与 broadcast 会被抑制，避免前端或审计链看到一个无法在 Redis current state 中回放的实时状态；当只有 audit 写入失败时，则保留运行态广播，但在 result 中清晰标注审计失败。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override / ack 公开返回契约或 remediation 决策；价值在于把 current-state、audit、broadcast 三类副作用从“只能靠异常/日志猜测”推进到同一个可测试提交结果。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqCurrentStateResult` 缺少 `currentStatePersisted()`、`remediationAuditRequired()`、`remediationAuditPersisted()` 结果字段。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 14 个测试通过；测试日志保留预期 Redis/WebSocket warning，证明三类失败都被结构化降级或记录。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 57 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health 与 monitor/internal controller 边界不回退。

剩余：

- 当前仍是服务内部的提交结果边界，还没有抽出独立 submitter 类；`applyCurrentState(...)` 和 `applyRefreshResult(...)` 仍在同一个服务内编排状态计算、提交和广播。
- current state 提交失败后，manual override / acknowledgement 这类前置命令 key 可能已经写入；本小节只阻止未持久化 current state 被继续 audit/broadcast，不声称实现跨 Redis key 事务。
- lifecycle audit、manual override expiry audit 仍在 scheduled refresh 的 current state 提交前执行；如果后续要把所有 audit 都纳入统一提交器，应先补对应 characterization tests，避免破坏 ack lifecycle 与 manual override expire 语义。

### 2026-06-20：P4-7 DQ scheduled audit 提交顺序守卫

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定 scheduled refresh 在 current state Redis 写入失败时，不得先写入 `monitor:dq:incident:lifecycle:audit`。
- 扩展同一测试，固定 manual override 自然过期场景下，如果 scheduled refresh 的 current state 写入失败，也不得先写入 `monitor:dq:remediation:manual:audit`。
- `DqIncidentMonitorService.applyRefreshResult(...)` 的 scheduled audit 写入顺序调整为：先 `submitCurrentState(...)`，只有 `currentStatePersisted=true` 后才写 lifecycle audit 与 manual override expiry audit。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、remediation 决策、manual override TTL 或命令路径 ack lifecycle 行为；价值在于把上一小节留下的“scheduled audit 早于 current state”缺口收口，避免审计历史出现无法从 current state 回放的 scheduled 状态。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 current state 写入失败后仍提前写入 lifecycle audit 与 manual override expiry audit。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 16 个测试通过；测试日志保留预期 Redis/WebSocket warning，证明失败被结构化降级而非穿透。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 59 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health 与 monitor/internal controller 边界不回退。

剩余：

- 当前仍是 `applyRefreshResult(...)` 内部的顺序守卫，还没有抽出独立 state/audit/realtime submitter。
- scheduled refresh 的 lifecycle/manual-expiry audit 写入失败本身已在下一小节纳入 `DqRefreshResult` 的结构化结果；后续如果继续统一提交器，应继续保留这些 outcome 字段和对应 characterization tests。
- current state 提交失败时，服务内存中的 `latestSnapshot/latestRemediationPlan/latestManualOverride/latestAcknowledgement` 已经更新；本小节只阻止未持久化状态继续产生 scheduled audit/broadcast，不声称实现内存态与 Redis 态的事务回滚。

### 2026-06-20：P4-7 DQ scheduled audit outcome 结构化边界

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定 scheduled lifecycle audit 写入失败时，`DqRefreshResult` 必须返回 `lifecycleAuditRequired=true`、`lifecycleAuditPersisted=false`。
- 扩展同一测试，固定 manual override 自然过期 audit 写入失败时，`DqRefreshResult` 必须返回 `manualOverrideExpiryAuditRequired=true`、`manualOverrideExpiryAuditPersisted=false`。
- `persistIncidentLifecycleAuditIfNeeded(...)` 与 `persistManualOverrideExpiryAuditIfNeeded(...)` 从纯副作用 `void` 改为返回 `DqAuditResult`；command 路径仍保持原公开行为，只是 scheduled refresh 会把结果透传到结构化 result。
- `DqRefreshResult` 新增 scheduled audit outcome 字段：`lifecycleAuditRequired/lifecycleAuditPersisted/manualOverrideExpiryAuditRequired/manualOverrideExpiryAuditPersisted`。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、remediation 决策、manual override TTL、ack lifecycle 或广播节流语义；价值在于让 scheduled refresh 的 current state、remediation audit、lifecycle audit、manual expiry audit、broadcast outcome 都能被同一个刷新结果审查，而不是依赖日志猜测。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqRefreshResult` 缺少 `lifecycleAuditRequired()`、`lifecycleAuditPersisted()`、`manualOverrideExpiryAuditRequired()`、`manualOverrideExpiryAuditPersisted()`。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 18 个测试通过；测试日志保留预期 Redis/WebSocket warning，证明 audit 写入失败被结构化记录而非穿透。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 61 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health 与 monitor/internal controller 边界不回退。

剩余：

- 当前仍未抽出独立 submitter；`applyRefreshResult(...)` 继续在服务内编排 current state、audit 与 broadcast。
- scheduled audit outcome 已可观察，但 lifecycle/manual expiry audit 失败不会阻断 current state 和 broadcast；这是保留运行态可用性的显式策略，后续如果要变更为阻断策略，必须先定义告警/ReleaseGate 口径并补测试。
- current state 提交失败时的内存态提前暴露风险已在下一小节收口；后续仍需关注 manual override / acknowledgement 前置命令 key 与 current state key 之间的跨 Redis key 非事务边界。

### 2026-06-20：P4-7 DQ current state 失败不暴露未持久化内存态

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定命令路径 current state Redis 写入失败时，`DqCurrentStateResult` 可以返回候选 `ALERT` snapshot，但 `service.getCurrentSnapshot()` 必须仍停留在上一个已提交状态；初始状态下就是 `STARTING`，且当前 remediation plan 仍为 inactive。
- 扩展同一测试，固定 scheduled refresh current state Redis 写入失败时，也不得把候选 `ALERT` snapshot 和 active remediation plan 提前暴露到 `latestSnapshot/latestRemediationPlan`。
- 命令路径 current state 写入失败时，除 remediation audit 和 realtime/system message 已被抑制外，现在也明确不得写 lifecycle audit，避免审计历史出现无法从 current state 回放的命令状态。
- `DqIncidentMonitorService.applyRefreshResult(...)` 调整为先提交 current state，只有 `currentStatePersisted=true` 后才更新 `latestSnapshot/latestRemediationPlan/latestManualOverride/latestAcknowledgement` 并继续写 scheduled lifecycle/manual expiry audit。
- `DqIncidentMonitorService.applyCurrentState(...)` 调整为先计算候选 lifecycle snapshot，再提交 current state；只有持久化成功后才更新 `latestSnapshot/latestRemediationPlan` 并写 command lifecycle audit。
- `acknowledgeIncident(...)` 不再为了构造 ack payload 提前写 `latestSnapshot`；需要当前 incident 状态时只读取候选 snapshot，避免 ack command 在 current state 提交失败时污染内存态。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override/ack 公开返回契约、remediation 决策或广播节流语义；价值在于让前端和监控接口看到的内存 current state 继续代表“至少已成功提交过的状态”，而不是一次失败刷新计算出的候选状态。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 current state 写入失败后 `getCurrentSnapshot()` 仍提前变成 `ALERT`。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 18 个测试通过；测试日志保留预期 Redis/WebSocket warning，证明失败被结构化降级而非穿透。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 61 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health 与 monitor/internal controller 边界不回退。

剩余：

- manual override / acknowledgement 这类命令仍会先写各自 control/current key 与 audit，再尝试提交 DQ current state；本小节只保证失败的候选 DQ current state 不污染 `latestSnapshot/latestRemediationPlan`，不声明跨 Redis key 事务。
- `DqCurrentStateResult` 缺少 command lifecycle audit outcome 的风险已在下一小节收口；后续统一提交器时应继续保留这些 outcome 字段和测试。
- 当前仍未抽出独立 submitter；不过 state、audit、broadcast 和内存发布顺序已经被测试固定，为后续安全拆分提供了边界。

### 2026-06-20：P4-7 DQ command lifecycle audit outcome 结构化边界

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定命令路径 `INCIDENT_ACKNOWLEDGED` 在 current state 已成功提交、但 lifecycle audit list 写入失败时，`DqCurrentStateResult` 必须返回 `lifecycleAuditRequired=true`、`lifecycleAuditPersisted=false`。
- `DqCurrentStateResult` 新增 `lifecycleAuditRequired/lifecycleAuditPersisted` 字段，与 `DqRefreshResult` 的 scheduled lifecycle audit outcome 语义对齐。
- `DqIncidentMonitorService.applyCurrentState(...)` 现在保留 command lifecycle audit 的 `DqAuditResult`，只有 current state 持久化成功后才尝试写 lifecycle audit，并把写入结果透传给结构化 result。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override/ack 公开返回契约、remediation 决策或广播语义；价值在于让命令路径 current state、remediation audit、lifecycle audit、broadcast outcome 都可以从同一个 result 审查，而不是只靠日志或 Redis 副作用反推。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqCurrentStateResult` 缺少 `lifecycleAuditRequired()` 与 `lifecycleAuditPersisted()`。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 19 个测试通过；测试日志保留预期 Redis/WebSocket warning，证明 lifecycle audit 写入失败被结构化记录而非穿透。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 62 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health 与 monitor/internal controller 边界不回退。

剩余：

- command manual override apply/release 与 acknowledgement 的前置 key/audit 写入仍不是跨 Redis key 事务；当前只把后续 DQ current-state 提交链路的 outcome 结构化。
- `DqCurrentStateResult` 仍是同包测试和服务内部边界；独立 submitter 已在下一小节收口，后续如果继续统一 command/scheduled refresh 编排，应继续固定 triggerType、manual override expiry、ack lifecycle、broadcast 冷却上的差异。
- 当前 lifecycle audit 失败仍不会阻断 current state 和广播；这是与 scheduled refresh 保持一致的可用性优先策略，若未来改为阻断，需要先定义 ReleaseGate/告警口径并补测试。

### 2026-06-20：P4-7 DQ current-state/audit/broadcast submitter 小步拆分

已推进：

- 新增同包 `DqIncidentStateSubmitter`，把 DQ current state、remediation audit、DQ realtime WebSocket 与 system message 的提交顺序从 `DqIncidentMonitorService` 中抽出为独立提交边界。
- 新增 `DqStateSubmissionRequest`、`DqStateSubmissionResult`、`DqAuditResult`、`DqBroadcastResult` 顶层包内类型，让 scheduled refresh 与 command current-state 路径继续共用同一套结构化 outcome。
- 新增 `DqIncidentStateSubmitterTest`，固定 current state 写入失败时必须抑制 remediation audit 与 broadcast，且 remediation audit 写入失败时 current state 与 realtime/system message 仍按既有可用性策略继续。
- `DqIncidentMonitorService` 继续负责 DQ 状态计算、lifecycle、manual override、ack、gap/remediation/realtime payload 组装；submitter 只负责提交副作用顺序与失败降级，不把重构扩张成新功能或新决策。
- 清理 `DqIncidentMonitorServiceTest` 中的泛型 Mockito 单点 warning：用类型化 helper 和 `clearInvocations((Object) ...)` 消除文件级 unchecked 编译提示，避免 P4 热点治理继续留下可见质量噪声。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override/ack 公开返回契约、lifecycle/remediation 决策或广播冷却语义；价值在于把“状态提交、审计提交、实时广播”的运行可信边界从大服务中切出来并单独测试。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentStateSubmitterTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentStateSubmitter` 与 `DqStateSubmissionRequest` 尚不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest,DqIncidentStateSubmitterTest -Dsurefire.failIfNoSpecifiedTests=false -Dmaven.compiler.showWarnings=true clean test`，共 21 个测试通过，且 `DqIncidentMonitorServiceTest` 不再出现 unchecked 编译提示。
- 用临时 `javac --release 21 -Xlint:unchecked -proc:none` 单独编译 `DqIncidentMonitorServiceTest.java`，无 unchecked 输出，确认编辑器提示对应的真实编译警告已收口。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 64 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、source health、monitor/internal controller 与新 submitter 边界不回退。

剩余：

- `DqIncidentMonitorService` 仍负责 command 与 scheduled refresh 的整体编排、payload 组装和内存态发布；本小节只抽出提交副作用，不声称完成状态机/调度/Redis 读写全部拆分。
- command manual override apply 的前置 key/audit outcome 已在下一小节结构化；release 与 acknowledgement 的前置 key/audit 写入仍不是跨 Redis key 事务，当前 submitter 只覆盖后续 DQ current-state 提交链路。
- lifecycle/manual-expiry audit 仍由服务在 current state 持久化成功后编排；如果未来要把这些 audit 也纳入同一个提交器，必须先固定 scheduled refresh 与 command 的差异语义，避免把可用性优先策略误改为阻断策略。

### 2026-06-20：P4-7 DQ manual override apply 前置 outcome 结构化边界

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定 `applyManualOverrideWithResult(...)` 在 manual override audit 写入失败时，必须显式返回 `manualOverrideAuditPersisted=false`，同时不阻断后续 DQ current-state 提交。
- `DqIncidentMonitorService.applyManualOverride(...)` 的公开返回契约保持不变，仍只返回 `DqManualOverrideSnapshot`；新增同包可见 `DqManualOverrideCommandResult` 只服务内部治理和 characterization test，不新增 REST/API 字段。
- `DqManualOverrideCommandResult` 显式承载 manual override snapshot、前置 control key 写入成功事实、manual audit required/persisted outcome，以及后续 `DqCurrentStateResult`，让命令链路不再只能靠 Redis 副作用和日志反推。
- 该治理不改变 Redis key、WebSocket topic、DQ 阈值、manual override TTL、remediation 决策或 audit 失败可用性策略；价值在于把 P4-7 剩余的命令前置副作用继续推进为可测试事实。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqManualOverrideCommandResult` 与 `applyManualOverrideWithResult(...)` 尚不存在。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 20 个测试通过；测试日志保留预期 manual override audit warning，证明 audit 失败被结构化记录且 current-state 提交仍继续。

剩余：

- 本小节只覆盖 manual override apply；manual override release 的前置 key/audit outcome 已在下一小节结构化，incident acknowledgement 的前置 key/audit outcome 仍未结构化。
- 前置 control key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；当前只是让 apply 路径的 outcome 可以被测试和回放审查。
- 如果后续继续治理 release/ack，应保持公开 REST 返回不变，先补红测固定失败降级与 current-state 语义，再做小步结构化。

### 2026-06-20：P4-7 DQ manual override release 前置 outcome 结构化边界

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定 `releaseManualOverrideWithResult(...)` 在 manual override release audit 写入失败时，必须返回 `manualOverrideAuditPersisted=false`，同时不阻断后续 DQ current-state 提交。
- `DqIncidentMonitorService.releaseManualOverride(...)` 的公开返回契约保持不变，仍只返回 `DqManualOverrideSnapshot`；新增同包可见 release result 入口复用 `DqManualOverrideCommandResult`，不新增 REST/API 字段。
- release 路径现在与 apply 路径一样显式承载前置 control key 写入成功事实、manual audit required/persisted outcome，以及后续 `DqCurrentStateResult`，让人工接管 apply/release 两条命令链路具备同一套可审查中间事实。
- 该治理不改变 Redis key、WebSocket topic、DQ 阈值、manual override TTL、remediation 决策或 audit 失败可用性策略；价值在于把人工释放接管的前置副作用从“日志可见”推进到“测试可见、结果可回放”。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `releaseManualOverrideWithResult(...)` 尚不存在。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 21 个测试通过；测试日志保留预期 manual override audit warning，证明 release audit 失败被结构化记录且 current-state 提交仍继续。

剩余：

- incident acknowledgement 的前置 key/audit outcome 已在下一小节结构化；DQ command 前置 key/audit 的 apply/release/ack 三条主路径现在都具备同包可见结果对象。
- apply/release 的前置 control key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；当前只是让两条人工接管路径的 outcome 可被测试和回放审查。
- 如果后续继续治理 DQ command 链路，应保持公开 REST 返回不变，先补红测固定失败降级与 current-state 语义，再做小步结构化。

### 2026-06-20：P4-7 DQ incident acknowledgement 前置 outcome 结构化边界

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定 `acknowledgeIncidentWithResult(...)` 在 incident acknowledgement audit 写入失败时，必须返回 `acknowledgementAuditPersisted=false`，同时不阻断后续 DQ current-state 提交。
- `DqIncidentMonitorService.acknowledgeIncident(...)` 的公开返回契约保持不变，仍只返回 `DqIncidentAcknowledgement`；新增同包可见 `DqIncidentAcknowledgementCommandResult` 只服务内部治理和 characterization test，不新增 REST/API 字段。
- acknowledgement 路径现在与 manual override apply/release 一样显式承载前置 acknowledgement current key 写入成功事实、ack audit required/persisted outcome，以及后续 `DqCurrentStateResult`，让三条 DQ command 主路径都具备可审查中间事实。
- `persistAcknowledgementAudit(...)` 从纯副作用 `void` 改为返回 boolean，复用 `DqIncidentAuditHistoryStore.append(...)` 的既有失败降级语义；audit 失败仍不阻断 current-state 提交。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、ack TTL、lifecycle/remediation 决策或 audit 失败可用性策略；价值在于把 DQ command 前置链路最后一个“只能靠日志/Redis 副作用反推”的边界推进为测试可见、结果可回放。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentAcknowledgementCommandResult` 与 `acknowledgeIncidentWithResult(...)` 尚不存在。
- 实现后回跑同一命令，`DqIncidentMonitorServiceTest` 22 个测试通过；测试日志保留预期 incident acknowledgement audit warning，证明 ack audit 失败被结构化记录且 current-state 提交仍继续。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 67 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、submitter、source health、monitor/internal controller 边界不回退。
- 加跑根目录治理测试 `python3 -m pytest tests -q`，25 个测试通过；`git diff --check` 无空白错误；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅输出 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；当前目标是让 apply/release/ack 的 outcome 可被测试和回放审查，而不是伪造事务一致性。
- `DqIncidentMonitorService` 仍负责 command 与 scheduled refresh 的整体编排、payload 组装、lifecycle audit 和内存态发布；后续如继续治理，应在现有 result 边界之上继续小步拆分，不应按文件行数做机械拆分。
- ack audit 失败仍不会阻断 acknowledgement current key 或 DQ current-state 提交；这是与 manual override audit、lifecycle audit 保持一致的可用性优先策略，若未来改为阻断，需要先定义告警/ReleaseGate 口径并补测试。

### 2026-06-20：P4-7 DQ supplemental audit submitter 小步拆分

已推进：

- 新增同包 `DqIncidentSupplementalAuditSubmitter`，把 scheduled lifecycle audit 与 manual override 自然过期 audit 的 required/persisted 判断从 `DqIncidentMonitorService` 中抽出。
- 新增 `DqIncidentSupplementalAuditSubmitterTest`，固定 lifecycle 证据变化才写 audit、lifecycle 证据未变化不触碰 Redis list、manual override 从 active 变成自然过期时写入 `MANUAL_EXPIRED`。
- `DqIncidentMonitorService` 仍负责 scheduled refresh / command 编排、current state 提交、payload 组装和内存态发布；本次只把 supplemental audit 的提交边界变成独立可测试单元。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override TTL、ack lifecycle、remediation 决策或 audit 失败可用性策略；价值在于让 scheduled supplemental audit 不再只能通过大服务副作用间接验证。
- 这不是按文件行数拆分。拆分依据是 lifecycle/manual-expiry audit 已经是 P4 DQ 复盘证据链的一部分，且它们的“是否应写入”规则需要在不启动完整 DQ 服务编排的情况下单独验证。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentSupplementalAuditSubmitterTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentSupplementalAuditSubmitter` 不存在。
- 实现后回跑同一命令，`DqIncidentSupplementalAuditSubmitterTest` 3 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentSupplementalAuditSubmitterTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 25 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentSupplementalAuditSubmitterTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 70 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、state submitter、supplemental audit submitter、source health、monitor/internal controller 边界不回退。

剩余：

- `DqIncidentMonitorService` 仍负责 command 与 scheduled refresh 的整体编排、payload 组装和内存态发布；本次只抽出 supplemental audit，不声明完成状态机、调度或 Redis 读写全部拆分。
- lifecycle/manual-expiry audit 失败仍不会阻断 current state 和 broadcast；这是与现有 command lifecycle/manual override/ack audit 保持一致的可用性优先策略，若未来改为阻断，需要先定义 ReleaseGate/告警口径并补测试。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；本次没有伪造事务一致性，只继续把 outcome 边界做成可测试事实。

### 2026-06-20：P4-7 DQ runtime state 小步拆分

已推进：

- 新增同包 `DqIncidentRuntimeState`，把 `DqIncidentMonitorService` 内的 latest snapshot、remediation plan、manual override、acknowledgement 与 broadcast cooldown 内存态抽出为独立运行态边界。
- 新增 `DqIncidentRuntimeStateTest`，固定 committed state 必须作为同一组 runtime snapshot 发布，并固定 broadcast cooldown 只有在成功 `markBroadcasted(...)` 后才被消费；这避免“候选状态”或失败广播提前污染内存态。
- `DqIncidentMonitorService` 继续负责 scheduled refresh / command 编排、payload 组装、current state 提交、supplemental audit 和 lifecycle/remediation 决策；runtime state 只负责内存态读写与广播节流状态，不新增 REST/API 字段，不改变 Redis key、WebSocket topic、DQ 阈值或 audit 失败可用性策略。
- `DqIncidentMonitorServiceTest` 中的旧反射辅助从直接写服务旧字段，调整为通过 `runtimeState.publishAcknowledgement(...)` 发布测试所需 acknowledgement，避免测试继续依赖已经被拆出的旧字段名。
- 这不是按文件行数拆分。拆分依据是内存 current state 与 broadcast cooldown 已经是 P4 DQ 运行可信边界：前端和监控接口看到的 runtime state 应代表已提交/明确发布过的状态，广播冷却也只能在成功广播后推进。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRuntimeStateTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentRuntimeState` 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRuntimeStateTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 24 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentSupplementalAuditSubmitterTest,DqIncidentRuntimeStateTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 72 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、state submitter、supplemental audit submitter、runtime state、source health、monitor/internal controller 边界不回退。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRuntimeStateTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false -Dmaven.compiler.showWarnings=true clean test`，共 24 个测试通过，且本次改动没有引入 unchecked 编译提示。

剩余：

- `DqIncidentMonitorService` 仍负责 command 与 scheduled refresh 的整体编排、payload 组装、lifecycle audit、manual override expiry 与 current state 提交；本次只抽出 runtime memory state，不声明完成状态机、调度或所有副作用拆分。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；runtime state 只保证内存态发布顺序与广播冷却语义，不伪造事务一致性。
- 如果后续继续治理 DQ 服务，应优先围绕 refresh orchestration、command orchestration 或 payload assembly 的具体边界补 characterization tests，再小步拆分，不应按文件大小或行数作为治理目标。

### 2026-06-20：P4-7 DQ remediation effective plan 纯决策边界

已推进：

- 新增同包 `DqIncidentRemediationPlans`，把“人工接管是否覆盖自动 remediation plan、如何生成 effective plan”的纯决策逻辑从 `DqIncidentMonitorService` 中抽出。
- 新增 `DqIncidentRemediationPlansTest`，固定 inactive manual override 必须保留 auto plan；active manual override 必须生成带 incident status/reason、recent quarantined events、top reason、suppressed symbols、TTL、operator/ticket/note reason 的 effective plan。
- `DqIncidentMonitorService` 的 scheduled refresh 与 command current-state 路径继续使用同一 effective plan 口径，但现在只负责调用 helper，不再在服务内部拼装 manual override reason 和 impacted symbol payload。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override TTL、remediation action/scope 语义、audit 失败可用性策略或广播节流语义；价值在于把 DQ remediation 决策中最容易被 command/scheduled 路径混淆的一段纯逻辑变成独立可测试事实。
- 这不是按文件行数拆分。拆分依据是 effective remediation plan 会直接影响 collector DQ control command、DQ realtime payload、gap report 和 audit 复盘，是运行可信与决策可回放的核心边界。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRemediationPlansTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentRemediationPlans` 不存在。
- 实现后回跑同一命令，`DqIncidentRemediationPlansTest` 3 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRemediationPlansTest,DqIncidentRuntimeStateTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 27 个测试通过，确认服务主路径和 runtime state 边界不回退。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentSupplementalAuditSubmitterTest,DqIncidentRuntimeStateTest,DqIncidentRemediationPlansTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 75 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、state submitter、supplemental audit submitter、runtime state、remediation plans、source health、monitor/internal controller 边界不回退。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentRemediationPlansTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false -Dmaven.compiler.showWarnings=true clean test`，共 25 个测试通过，且本次改动没有引入 unchecked 编译提示。

剩余：

- `DqIncidentMonitorService.buildRemediationPlan(...)` 仍负责从 ClickHouse quarantine summary 查询 impacted symbols 并生成 auto plan；本次只抽出 manual override 覆盖 auto plan 的 pure decision，不声明完成 remediation 全部决策拆分。
- scheduled refresh 与 command current-state 的 orchestration 仍在 `DqIncidentMonitorService`；后续如果继续治理，应优先固定 refresh/command orchestration 的输入输出事实，再小步拆分。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；effective plan helper 只保证计划口径一致和可测，不伪造事务一致性。

### 2026-06-20：P4-7 DQ auto remediation plan 取证/决策边界

已推进：

- 新增同包 `DqIncidentAutoRemediationPlans`，把自动 remediation plan 的纯决策口径从 `DqIncidentMonitorService.buildRemediationPlan(...)` 中抽出。
- 新增 `DqIncidentAutoRemediationPlansTest`，固定三类核心口径：稳定状态不需要 impacted symbol 明细、低 DQ 分即使未达到 burst 阈值也可触发 suppress、ALERT 且 impacted symbols 达到 limit 时进入 `PAUSE_EXCHANGE_AND_REDUCE_LOAD`。
- 扩展 `DqIncidentMonitorServiceTest`，固定稳定/无压力 incident 即使存在 top exchange，也不得调用 `queryDqQuarantineSymbolSummaryByRecentMinutes(...)`；避免无效 ClickHouse 读，也避免把“历史 top exchange”误当作必须取证的 active remediation。
- `DqIncidentMonitorService.buildRemediationPlan(...)` 现在只负责判断是否需要查询 ClickHouse impacted symbols，并把 snapshot、query result 与配置交给纯 helper 生成 auto plan；manual override 覆盖仍继续由 `DqIncidentRemediationPlans` 处理。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、manual override TTL、collector control command schema、audit 失败可用性策略或广播节流语义；价值在于把“什么时候取证”和“如何生成自动计划”从大服务副作用中进一步拆开。
- 这不是按文件行数拆分。拆分依据是 auto remediation plan 会影响 collector DQ 控制命令、gap report、realtime payload 与 audit 复盘，属于运行可信和决策可回放边界。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于稳定 incident 仍调用 `queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3)`。
- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAutoRemediationPlansTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `DqIncidentAutoRemediationPlans` helper 不存在。
- 实现后回跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAutoRemediationPlansTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 26 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentSupplementalAuditSubmitterTest,DqIncidentRuntimeStateTest,DqIncidentAutoRemediationPlansTest,DqIncidentRemediationPlansTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 79 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、state submitter、supplemental audit submitter、runtime state、auto/effective remediation plans、source health、monitor/internal controller 边界不回退。

剩余：

- `DqIncidentMonitorService` 仍负责 scheduled refresh 与 command current-state 的整体编排、payload 组装、lifecycle audit、manual override expiry 与内存态发布；本次只拆 auto remediation plan 的取证/决策边界，不声明完成 DQ 服务全部治理。
- impacted symbol 明细查询失败在下一小节已收口为显式降级：不伪造 suppressed symbols，不暂停整个 exchange，但保留 exchange-level load shedding 并标注 `impactedSymbols=unavailable`。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；auto plan helper 只保证计划判断可测和取证查询更克制，不伪造事务一致性。

### 2026-06-20：P4-7 DQ impacted symbol 取证失败降级守卫

已推进：

- 扩展 `DqIncidentAutoRemediationPlansTest`，固定 impacted symbol 明细不可用时的业务口径：不伪造 `suppressedSymbols`，不暂停整个 exchange，但保留 `ALERT` 下的 `forceLoadShedding=true`，并在 reason 中标注 `impactedSymbols=unavailable`。
- 扩展 `DqIncidentMonitorServiceTest`，固定 `queryDqQuarantineSymbolSummaryByRecentMinutes(...)` 抛出异常时，`refreshInternal()` 不再被 ClickHouse 明细查询打断，而是继续提交 current state、生成可回放 remediation plan，并把明细缺失暴露到 reason。
- `DqIncidentMonitorService.buildRemediationPlan(...)` 现在把 impacted-symbol 查询异常收敛为可审查的降级输入：记录 warning，传入空明细与 `impactedSymbolsAvailable=false`；auto plan helper 负责生成不伪造 symbol 的降级计划。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、collector control command schema、manual override 优先级、audit 失败可用性策略或广播节流语义；价值在于避免非核心取证明细查询失败拖垮整条 DQ incident refresh。
- 这不是按文件行数拆分。拆分依据是 impacted-symbol 明细只是 auto remediation 的证据增强项，而 current state、source health、incident severity 与 exchange-level 降载建议仍应在查询失败时保持可回放。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentAutoRemediationPlansTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `buildAutoPlan(...)` 尚不支持 `impactedSymbolsAvailable=false`，且服务层 symbol summary 查询异常会打断 refresh。
- 实现后回跑同一命令，`DqIncidentAutoRemediationPlansTest` 4 个测试、`DqIncidentMonitorServiceTest` 24 个测试通过，共 28 个测试通过。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentSupplementalAuditSubmitterTest,DqIncidentRuntimeStateTest,DqIncidentAutoRemediationPlansTest,DqIncidentRemediationPlansTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 81 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、state submitter、supplemental audit submitter、runtime state、auto/effective remediation plans、source health、monitor/internal controller 边界不回退。

剩余：

- 当前小节只覆盖 impacted-symbol 明细查询失败；`evaluateCurrentIncident()` 的 quarantine summary、reason summary、exchange summary 与 source health 主证据查询失败已在下一小节收口为 `UNKNOWN` 降级，不再打断 refresh。
- 降级计划保留 `forceLoadShedding=true` 但没有 `suppressedSymbols`，collector 会进入核心交易对降载而不会执行 symbol suppression；这是有意选择，不把缺失明细伪造成可执行过滤列表。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；本次只提升取证失败下的 refresh 连续性和 reason 可审查性，不伪造事务一致性。

### 2026-06-20：P4-7 DQ primary evidence 取证失败 UNKNOWN 降级守卫

已推进：

- 扩展 `DqIncidentMonitorServiceTest`，固定 `queryDqQuarantineSummaryByRecentMinutes(...)` 抛出异常时，`refreshInternal()` 不再被主证据查询打断，而是生成 `UNKNOWN` 快照并继续提交 current state。
- 明确主证据缺失业务口径：不伪造 quarantine count、top reason、top exchange 或 source health；不触发 remediation；不发送 DQ realtime/system broadcast；在 status reason 与 remediation reason 中标注 `primaryEvidence=unavailable`。
- `DqIncidentMonitorService.evaluateCurrentIncident()` 现在只捕获 quarantine summary、reason summary、exchange summary 与 source health 四类主证据读取异常；后续状态计算代码不被 catch 包裹，避免把代码 bug 伪装成证据缺失。
- `DqIncidentRuntimeState.shouldBroadcast(...)` 对 `UNKNOWN` 明确返回 false，避免把 `STARTING -> UNKNOWN` 的证据缺失状态当作告警推送。
- `DqIncidentAutoRemediationPlans` 对 `UNKNOWN` incident 保持 inactive plan，并保留原始证据缺失 reason，避免把未知态压成 `stable`。
- 该治理不改变 Redis key、REST API、WebSocket topic、DQ 阈值、collector control command schema、manual override 优先级、audit 失败可用性策略或广播节流语义；价值在于让主证据不可用时也能形成可回放运行状态，而不是让 scheduler refresh 直接失败。
- 这不是按文件行数拆分。拆分依据是主证据链是 DQ incident 的可信性边界：没有项目证据时只能说明证据不可用，不能输出假 PASS、假 ALERT 或可执行 suppress/pause 建议。

验证范围：

- 按 TDD 先跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest#refreshInternalShouldDegradeToUnknownWhenPrimaryEvidenceQueryFails -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `clickhouse unavailable` 从 `evaluateCurrentIncident()` 穿透到 `refreshInternal()`。
- 实现后回跑同一命令，1 个目标测试通过，测试日志保留预期 primary evidence warning。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentMonitorServiceTest,DqIncidentRuntimeStateTest,DqIncidentAutoRemediationPlansTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 31 个测试通过，确认 UNKNOWN 降级、runtime broadcast 与 auto remediation plan 边界不回退。
- 加跑 `mvn -pl crypto-api-service -am -Dtest=DqIncidentCurrentStateStoreTest,DqIncidentAuditHistoryStoreTest,DqIncidentLifecycleTransitionsTest,DqIncidentGapReportPayloadsTest,DqIncidentRealtimePayloadsTest,DqIncidentAuditPayloadsTest,DqIncidentStateSubmitterTest,DqIncidentSupplementalAuditSubmitterTest,DqIncidentRuntimeStateTest,DqIncidentAutoRemediationPlansTest,DqIncidentRemediationPlansTest,DqIncidentMonitorServiceTest,DqAutonomyMonitorServiceTest,MonitorControllerIntegrationTest,SourceHealthEvidenceServiceTest,SourceHealthMetricsSchedulerTest,InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 82 个测试通过，确认 DQ current state、audit history、lifecycle、gap/realtime payload、state submitter、supplemental audit submitter、runtime state、auto/effective remediation plans、source health、monitor/internal controller 边界不回退。

剩余：

- 当前主证据降级固定的是“证据读取失败 -> UNKNOWN current state”；如果后续要对 reason summary、exchange summary 或 source health 的单项失败做“部分证据可用”展示，应先定义部分证据的 provenance 与 UI 口径，不能把缺失字段静默当 0。
- `UNKNOWN` 不广播 DQ realtime/system message；这避免误报，但也意味着前端只会在主动拉取 current state 时看到证据缺失。该主动感知缺口已在下一小节通过 ReleaseGate DQ readiness 信号收口，而不是复用告警广播。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；本次只提升主证据失败下的 refresh 连续性和 reason 可审查性，不伪造事务一致性。

### 2026-06-20：P4-7 DQ UNKNOWN 运行门禁可见化

已推进：

- 将 DQ incident current-state 接入 `ReleaseGateService` 的 DQ readiness 检查：当 `DqIncidentMonitorService.getCurrentSnapshot()` 返回 `UNKNOWN` 时，`/api/monitor/release-gate` 现在会失败，并在 `dqQuarantine.incidentStatus`、`incidentReason` 与 `reasons` 中暴露证据缺失原因。
- 该切片只把主证据不可用的 UNKNOWN 变成低噪声运行门禁信号，不复用 DQ realtime/system broadcast，避免把“证据不可用”推成告警误报。
- `dqQuarantine` 原有隔离事件 burst 检查保持不变；当隔离事件为 0 但 current-state UNKNOWN 时，ReleaseGate 仍会通过 `incidentStatus=UNKNOWN` 与 `incidentReason=primaryEvidence=unavailable,...` 标记 FAIL。
- `crypto-api-service/API.md` 已同步 `/api/monitor/release-gate` 的 DQ incident current-state 可见语义。
- 该治理不改变 Redis key、DQ incident refresh、WebSocket topic、collector control command、DQ 阈值、manual override/ack 语义或 API 路径；价值在于把上一小节的“UNKNOWN 不广播导致只能主动拉取发现”风险，收敛到发布门禁/运行健康入口。
- 这不是按文件行数治理。拆分依据是 DQ 主证据可用性属于运行可信边界，应该进入健康/门禁信号，而不是靠业务告警广播或前端偶然刷新发现。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldFailWhenDqIncidentPrimaryEvidenceIsUnavailable -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `ReleaseGateService` 还没有 DQ incident 依赖，且 `DqQuarantineCheck` 缺少 `incidentStatus/incidentReason`。
- 实现后回跑同一命令，1 个目标测试通过。
- 加跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，共 22 个测试通过，确认 ReleaseGate 服务逻辑与 monitor controller 返回 payload 不回退。

剩余：

- 当前 ReleaseGate 只对 `UNKNOWN` 主证据不可用做强阻断；若后续要把 `WARN/ALERT` incident 状态也纳入发布门禁，需要先定义发布阻断等级、窗口和降噪策略，不能简单把所有业务告警等同于发布失败。
- `dqQuarantine` 字段现在同时承载隔离 burst 与 incident UNKNOWN readiness；运行总览首版前端可见化已在下一小节收口。若未来要进一步细分为独立 `dqIncident` 对象，应先定义响应契约和 UI 验收。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；本次只增强运行门禁可见性，不伪造事务一致性。

### 2026-06-20：P4-7 DQ UNKNOWN 运行总览前端可见化

已推进：

- 前端 `monitor` API 新增 `getReleaseGate()`，让运行总览能读取 `/api/monitor/release-gate` 的 DQ readiness 结果，而不是只读取 `/monitor/dq`、source health 和 data-flow overview。
- `useDashboardWorkspace` 在数据流刷新链路中读取 ReleaseGate，并把 `dqQuarantine.incidentStatus` 与 `incidentReason` 映射为 DQ 面板已有的 `incident.status/statusReason`。
- `DashboardWorkspace` 复用现有 `DataQualityPanel` 的“当前事件态/升级原因”区域展示 ReleaseGate DQ incident 子信号；当后端返回 `UNKNOWN + primaryEvidence=unavailable` 时，运行总览会直接显示证据缺失状态，而不是要求用户进入 DQ 工作台主动拉取 current state。
- 该切片不新增页面、不改变视觉结构、不改变 DQ realtime/system broadcast、不改变后端 API 路径；价值在于把上一小节后端 ReleaseGate 门禁信号真正接到用户日常运行入口。
- 这不是按文件行数治理。拆分依据是 DQ 主证据可用性已经成为运行可信门禁，必须在前端运行总览形成可见闭环，避免“后端可观测、前端不可见”的半闭环。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/api/monitor.test.js src/views/Dashboard.test.js` 红灯：`getReleaseGate is not a function`，且 Dashboard 未调用 ReleaseGate。
- 实现 `getReleaseGate`、Dashboard composable 映射与 DataQualityPanel 传参后，回跑同一命令，2 个测试文件共 9 个测试通过。

剩余：

- 当前运行总览复用 `DataQualityPanel` 的 incident 展示槽位；如果后续需要把 ReleaseGate DQ readiness 与 DQ incident 原始 current-state 并列展示，应先明确字段来源、优先级和文案，避免用户误以为 ReleaseGate 本身就是 DQ 事件源。
- 当前只把 `UNKNOWN` 主证据缺失传到前端；是否将 `WARN/ALERT` 发布阻断等级纳入运行总览，需要先定义后端 ReleaseGate 口径。
- DQ command 前置 key、前置 audit 与后续 DQ current-state key 之间仍不是跨 Redis key 事务；本次只完成后端门禁信号到前端可见层的闭环，不伪造事务一致性。

### 2026-06-20：P4-7 DQ UNKNOWN 运行总览视觉等级守卫

已推进：

- 在上一小节已经把 ReleaseGate DQ `UNKNOWN` 接入运行总览后，继续补齐 `DataQualityPanel` 组件级守卫，避免 UNKNOWN 虽然有文案但视觉标签仍被渲染为 `success`。
- `DataQualityPanel` 将 DQ incident 状态等级集中映射：`ALERT=danger`、`WATCH/UNKNOWN=warning`、`PASS=success`，其他启动/未评估态为 `info`。
- “当前事件态”和“升级原因”复用同一状态等级，UNKNOWN 主证据缺失会以 warning class 展示，而不是被误导成稳定或正常。
- 该治理不新增页面、不改变 API、不改变 ReleaseGate 口径、不改变 DQ current-state 或 broadcast 逻辑；价值在于把“主证据不可用”从后端门禁到运行总览 UI 的风险语义补齐。
- 这不是按文件行数治理。拆分依据是 UNKNOWN 属于证据可信缺口，前端视觉等级必须和运行可信语义一致。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/components/DataQualityPanel.test.js` 红灯，确认 `UNKNOWN` incident tag 当前收到的是 `success`。
- 实现集中状态映射后，回跑 `npm run test:unit -- src/components/DataQualityPanel.test.js src/views/Dashboard.test.js`，2 个测试文件共 6 个测试通过，确认 DQ 面板视觉等级和 Dashboard ReleaseGate 可见化不回退。

剩余：

- 当前只固定 DQ panel 对 `UNKNOWN` 的 warning 语义；如果后续要把 `WARN/ALERT` ReleaseGate 阻断等级纳入同一面板，需要先定义后端响应字段和优先级，不能由前端自行推断。
- 运行总览仍复用现有 `DataQualityPanel` incident 槽位；若未来要并列展示 ReleaseGate readiness 与 DQ raw current-state，应先补字段来源和 UI 文案测试。

### 2026-06-20：P4-7 DQ UNKNOWN 运行总览来源标识守卫

已推进：

- 在运行总览通过 ReleaseGate 展示 DQ `UNKNOWN` 后，继续补齐来源可见性：Dashboard 将 `dqQuarantine.incidentStatus/incidentReason` 映射到 DQ 面板时，同时标记 `source=release-gate` 与 `sourceLabel=发布门禁`。
- `DataQualityPanel` 在 incident 带来源时显示“事件来源”，让用户能区分这是 ReleaseGate readiness 信号，而不是 DQ 原始 current-state 槽位自己生成的事件。
- 面板保留复用能力：没有 `source/sourceLabel` 时不显示来源行，避免影响分析工作台等仍使用原始 DQ incident 数据的页面。
- 该治理不新增页面、不改变 API、不改变 ReleaseGate 阻断口径、不改变 DQ current-state、remediation 或 broadcast 逻辑；价值在于把上一个小节留下的“用户可能误认事件源”的回溯风险收口。
- 这不是按文件行数治理。拆分依据是 P4 要求证据可信和可回溯，运行态 UI 展示必须携带足够的来源语义。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/components/DataQualityPanel.test.js src/views/Dashboard.test.js` 红灯，确认 DQ 面板没有“事件来源”，Dashboard 也没有把 ReleaseGate 来源传递给 incident。
- 实现来源映射与条件展示后，回跑 `npm run test:unit -- src/components/DataQualityPanel.test.js src/views/Dashboard.test.js tests/unit/frontend-build-hygiene.test.js`，3 个测试文件共 21 个测试通过。

剩余：

- 当前来源标识只覆盖运行总览从 ReleaseGate 读取的 DQ readiness；如果未来要并列展示 ReleaseGate readiness 与 DQ raw current-state，应新增明确的双来源字段与 UI 优先级测试。
- `WARN/ALERT` 是否进入 ReleaseGate 阻断仍未定义；不能因为前端已有来源标识就扩大后端发布门禁语义。

### 2026-06-20：P4-7 DQ ReleaseGate 读取失败显式 UNKNOWN

已推进：

- 在运行总览读取 `/api/monitor/release-gate` 失败时，Dashboard 不再只记录日志并停留在 `STARTING` 或旧状态，而是将 DQ incident 显式标为 `UNKNOWN`。
- 失败原因写入 `statusReason=releaseGate=unavailable,error=...`，来源仍标记为 `source=release-gate` / `sourceLabel=发布门禁`，使用户知道这是发布门禁 readiness 证据不可用，而不是 DQ 事件稳定。
- 该治理不改变后端 ReleaseGate、DQ current-state、DQ realtime/system broadcast 或 API 路径；只补齐前端读取失败的可信降级语义。
- 这不是新增功能。价值在于避免运行总览在门禁读取失败时显示“未评估”或旧稳定态，从而掩盖运行证据不可用。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/views/Dashboard.test.js` 红灯，确认 ReleaseGate 请求失败时页面仍显示 `dq-panel STARTING not-evaluated-yet`。
- 实现失败降级后，回跑 `npm run test:unit -- src/components/DataQualityPanel.test.js src/views/Dashboard.test.js tests/unit/frontend-build-hygiene.test.js`，3 个测试文件共 22 个测试通过。

剩余：

- 当前只是前端读取失败的显式 UNKNOWN，不代表后端 ReleaseGate 自身已经计算出 DQ UNKNOWN；两者通过 `source/reason` 区分。
- 若后续要把 ReleaseGate 读取失败纳入全局服务健康或通知，需要先定义窗口、阈值和降噪策略，不能因为一次请求失败就直接触发业务告警。

### 2026-06-20：P4-7 DQ ReleaseGate readiness 契约缺失显式 UNKNOWN

已推进：

- 在运行总览成功读取 `/api/monitor/release-gate` 但响应缺少 `dqQuarantine.incidentStatus` 时，Dashboard 不再把 DQ incident 显示为 `STARTING/not-evaluated-yet`。
- 该场景现在显式降级为 `UNKNOWN`，并用 `statusReason=releaseGateDqQuarantine=missing` 标记这是 ReleaseGate DQ readiness 子契约缺失，而不是 DQ 尚未评估或稳定。
- `source=release-gate` / `sourceLabel=发布门禁` 保持不变，方便用户和后续审查把“请求失败”和“字段缺失”两类证据不可用场景区分开。
- 该治理不改变后端 API、不改变 ReleaseGate 计算逻辑、不改变 DQ current-state 或广播语义；只防止前端把关键运行门禁字段缺失显示成无害状态。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/views/Dashboard.test.js` 红灯，确认 ReleaseGate 返回 `{ status: 'PASS' }` 且无 `dqQuarantine` 时，页面仍显示 `dq-panel STARTING not-evaluated-yet 发布门禁`。
- 实现缺字段降级后，回跑 `npm run test:unit -- src/components/DataQualityPanel.test.js src/views/Dashboard.test.js tests/unit/frontend-build-hygiene.test.js`，3 个测试文件共 23 个测试通过。

剩余：

- 当前只固定前端对 `dqQuarantine.incidentStatus` 缺失的降级；后端仍应通过 OpenAPI/contract test 保证 `/api/monitor/release-gate` 正常响应包含该字段。
- 如果未来将 `dqQuarantine` 拆成独立 `dqIncident` 响应对象，应同步更新 Dashboard 映射、API.md 与契约测试，避免再次出现“字段缺失被显示为未评估”的问题。

### 2026-06-20：P4-7 DQ ReleaseGate readiness 后端契约守卫

已推进：

- 收口上一小节留下的后端契约风险：`crypto-api-service/API.md` 已声明 `/api/monitor/release-gate` 的 `dqQuarantine.incidentStatus/incidentReason`，但 `openapi-monitor-baseline.json` 的 `DqQuarantineCheck` schema 仍缺少这两个字段。
- 扩展根目录 `tests/test_api_docs_contract.py`，固定当 API.md 声明 ReleaseGate DQ incident readiness 字段时，monitor OpenAPI baseline 的 `DqQuarantineCheck` schema 也必须暴露 `incidentStatus` 与 `incidentReason`。
- 同步刷新 `crypto-api-service/api-baseline/openapi-monitor-baseline.json`，使 OpenAPI baseline 与当前 `ReleaseGateService.DqQuarantineCheck` 代码契约一致。
- 扩展 `MonitorControllerIntegrationTest`，固定 `/api/monitor/release-gate` 的正常 JSON 返回也包含 `dqQuarantine.incidentStatus=PASS` 与 `dqQuarantine.incidentReason=stable`。
- 该治理不改变后端计算逻辑、不新增 API 路径、不改变 ReleaseGate 阻断口径；价值在于把前端已经防御的字段缺失风险，进一步前移到后端契约和 baseline 守卫。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py -q` 红灯，确认失败于 monitor baseline 的 `DqQuarantineCheck` 缺少 `incidentStatus`。
- 生成当前代码 OpenAPI head 后确认 `DqQuarantineCheck` 已包含 `incidentStatus/incidentReason`，并用 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-monitor-baseline.json --head crypto-api-service/target/openapi-monitor-head.json --fail-on-risky` 验证 breaking/risky 均为 0。
- 同步 baseline 与 controller 断言后，回跑 `python3 -m pytest tests/test_api_docs_contract.py -q`，4 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=MonitorControllerIntegrationTest,MonitorOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，12 个测试通过。

剩余：

- 当前仍沿用 `dqQuarantine` 同时承载隔离 burst 与 DQ incident readiness 的兼容设计；如果未来拆为独立 `dqIncident` 响应对象，必须同步更新 Dashboard 映射、API.md、OpenAPI baseline 与根目录契约测试。
- `WARN/ALERT` 是否进入 ReleaseGate 阻断仍未定义；本次只固定 `incidentStatus/incidentReason` 字段存在性，不扩大发布门禁语义。

### 2026-06-20：P4-6 Paper Trading 方向命中首版口径

已推进：

- 收口 P4-6 中“模拟盘结果仍缺方向命中口径”的一段缺口：`paper_trading_signal` KPI 事件已经携带 `signal` 与 `resultTotalReturnPct`，但 `/api/cognition/kpi` 之前只聚合收益、最大回撤和胜率均值，无法回答 BUY/SELL 方向是否被模拟结果验证。
- `/api/cognition/kpi` 新增 `paperTradingDirectionEvaluatedCount`、`paperTradingDirectionHitCount`、`paperTradingDirectionHitRate`。首版只统计带 BUY/SELL `signal` 且带 `resultTotalReturnPct` 的模拟盘事件：BUY 在模拟收益大于 0 时命中，SELL 在模拟收益小于 0 时命中；HOLD 或缺信号事件不进入方向评估分母。
- 前端分析页 `decisionFeedbackKpi` 接入新增字段，`ModelOutcomePanel` 在“模拟盘信号”来源覆盖行展示“方向命中 X% · hit/evaluated”。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性响应扩展。
- 该治理不改变模拟盘撮合、不新增真实交易、不让 Agent 或前端执行下单/改参数/发消息；价值在于把已有模拟盘事件从“有收益均值”推进到“可评价方向质量”的更真实决策质量闭环。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `CognitionKpiResponse` 缺少 direction 字段。
- 实现后回跑同一目标测试，1 个测试通过，确认 SQL 包含 BUY/SELL 方向命中口径并映射响应字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认组件未展示方向命中、分析页未透传 `paperTradingDirectionHitRate`。
- 实现前端映射与展示后，回跑同一命令，2 个测试文件共 3 个测试通过。
- 运行 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并用 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky` 确认 breaking/risky 均为 0 后同步 baseline。

剩余：

- 当前方向命中率只基于已有 KPI 事件中的 `signal + resultTotalReturnPct`，不是固定 horizon 的行情 outcome 事实表；后续若要做统一建议级质量事实，应继续定义 symbol、horizon、方向、证据节点和模拟/观测结果的关联。
- 实时 feed 事件若不带 BUY/SELL `signal`，不会进入方向命中分母；这避免把无方向的实时喂数事件硬算成质量结果。若后端实时 feed 后续返回明确信号，应通过现有字段自然纳入。
- 风险阈值触发、最大不利波动、按 symbol/source/horizon 过滤仍未完成；这些应作为后续 P4-6 切片继续推进。

### 2026-06-20：P4-6 Paper Trading 风险越界首版口径

已推进：

- 收口上一小节留下的“模拟盘结果缺风险阈值触发口径”缺口：`paper_trading_signal` KPI 事件已经携带 `resultMaxDrawdownPct`，但 `/api/cognition/kpi` 之前只展示平均最大回撤，无法回答“有多少模拟盘信号已经触碰风险阈值”。
- `/api/cognition/kpi` 新增 `paperTradingRiskEvaluatedCount`、`paperTradingRiskBreachCount`、`paperTradingRiskBreachRate`、`paperTradingRiskBreachThresholdPct`。首版只统计带 `resultMaxDrawdownPct` 的模拟盘事件，风险越界定义为模拟最大回撤绝对值达到 `2.0%`。
- 前端分析页 `decisionFeedbackKpi` 接入新增字段，`ModelOutcomePanel` 在“模拟盘信号”来源覆盖行展示“风险越界 X% · breach/evaluated · 阈值 2.00%”。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性响应扩展。
- 该治理不改变模拟盘撮合、不接真实交易、不执行下单、不改策略参数、不发通知；价值在于把已有模拟盘结果从“平均回撤可见”推进到“风险越界样本可计数”的更真实决策质量闭环。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `CognitionKpiResponse` 缺少 risk breach 字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js` 红灯，确认面板缺少“风险越界 50.00% · 1 / 2 · 阈值 2.00%”。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test`，1 个目标测试通过。
- 实现后回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，2 个测试文件共 3 个测试通过，确认组件展示和分析页字段透传不回退。
- 运行 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并用 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky` 确认 breaking/risky 均为 0 后同步 baseline。

剩余：

- 当前风险越界率仍基于每次 `paper_trading_signal` 事件快照中的累计最大回撤，不是单条建议固定 horizon 的最大不利波动事实表。
- `2.0%` 是首版模拟盘展示阈值；如果后续要按策略、symbol、账户、市场状态配置阈值，必须先定义字段来源、默认值和 API/UI 口径，不能把展示阈值误包装成生产风控。
- 按 symbol/source/horizon 过滤、固定 horizon outcome、建议事件事实表和 Max Adverse Excursion 仍未完成；这些应作为后续 P4-6 切片继续推进。

### 2026-06-20：P4-6 Paper Trading 当前交易对过滤口径

已推进：

- 收口上一小节留下的“按 symbol/source 过滤仍未完成”的一段真实缺口：模拟盘 `paper_trading_signal` KPI 事件已经带有顶层 `symbol`，并在 `extra` 中带有 `feedMode`，但 `/api/cognition/kpi` 之前只能返回全局混合样本。用户在分析页查看 `BTC-USDT` 时，可能把其他交易对的模拟盘结果误读为当前交易对质量。
- `/api/cognition/kpi` 新增可选查询参数 `symbol` 与 `paperTradingFeedMode`。这两个参数只过滤模拟盘 `paper_trading_signal` 来源质量指标，不改变告警反馈 KPI 与 Agent Chat KPI 口径，避免把尚未定义完整过滤语义的来源强行混在一起。
- 后端对 `symbol` 做白名单规范化，只接受常见交易对字符；`paperTradingFeedMode` 只接受 `REALTIME` 与 `MANUAL_DEBUG`，避免把查询参数直接拼成任意 ClickHouse 条件。
- 前端 `getKpiReport` 支持 query params；分析页加载决策质量 KPI 时默认传入当前 `selectedSymbol`，让“模拟盘信号/方向命中/风险越界”等质量指标优先对齐当前交易对。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性查询参数扩展。
- 该治理不新增交易功能、不改变模拟盘撮合、不执行下单、不改参数、不发通知；价值在于减少全局样本混杂导致的决策质量误读。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiBySymbolAndFeedMode -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `getKpiReport(symbol, paperTradingFeedMode)` 还不存在。
- 按 TDD 先跑 `npm run test:unit -- src/api/cognition.test.js src/views/Analysis.test.js` 红灯，确认前端 API 未发送 params，分析页也未把当前 `symbol` 传给 KPI 查询。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiBySymbolAndFeedMode -Dsurefire.failIfNoSpecifiedTests=false test`，1 个目标测试通过。
- 实现后回跑 `npm run test:unit -- src/api/cognition.test.js src/views/Analysis.test.js`，2 个测试文件共 6 个测试通过。
- 运行 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，确认 `/api/cognition/kpi` 包含 `symbol,paperTradingFeedMode` 查询参数，并用 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky` 确认 breaking/risky 均为 0 后同步 baseline。

剩余：

- 当前只完成 `symbol` 与 `paperTradingFeedMode` 对模拟盘来源指标的过滤；`signalSource`、`strategyType`、`interval`、账户维度、固定 horizon 仍未纳入查询参数。
- 告警反馈与 Agent Chat KPI 还没有统一建议事件事实表，因此本次没有强行套用 `symbol` 过滤；后续必须先让对应事件可靠携带 symbol/evidence node/horizon，再扩展统一过滤。
- 当前仍不是固定 horizon 的建议级 outcome；Max Adverse Excursion、按 horizon 的收益/回撤与统一建议事件事实表仍需继续推进。

### 2026-06-20：P4-6 Paper Trading KPI 过滤范围可见化

已推进：

- 收口上一小节留下的一个可回溯缺口：分析页已经默认把当前交易对传给 `/api/cognition/kpi`，后端也会规范化并应用 `symbol/paperTradingFeedMode`，但响应和面板没有展示“服务端实际应用的过滤范围”。如果参数非法、被忽略或后续默认变化，用户只能相信请求侧传参，无法从结果本身审查口径。
- `CognitionKpiResponse` 新增 `paperTradingScopeSymbol` 与 `paperTradingScopeFeedMode`，表示后端规范化后实际应用的模拟盘 KPI 范围；未应用过滤时返回 `ALL`。
- `CognitionController` 将同一个 `PaperTradingKpiScope` 同时用于 ClickHouse SQL 条件和响应字段，避免 SQL 过滤与响应口径分叉；查询失败时也保留有效 scope，便于区分“当前交易对无数据/查询失败”和“全局口径”。
- 前端 `useAnalysisWorkbench` 接入新增字段，`ModelOutcomePanel` 在“模拟盘信号”来源行展示“范围 BTC-USDT / 全部喂数”这类口径提示。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性响应扩展。
- 该治理不新增过滤维度、不改变告警反馈或 Agent Chat KPI 口径、不改变模拟盘撮合、不执行下单、不改参数、不发通知；价值在于让已经生效的 P4-6 过滤口径变成用户可见、契约可验证的事实。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiBySymbolAndFeedMode -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `CognitionKpiResponse` 缺少 `paperTradingScopeSymbol/paperTradingScopeFeedMode`。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认模拟盘来源行未展示过滤范围。
- 实现后回跑上述 Java 目标测试，1 个测试通过；回跑前端目标测试，2 个测试文件共 3 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，21 个测试通过。
- 用 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky` 验证 breaking/risky 均为 0，并确认 OpenAPI head 中两个 scope 字段均为 string 后同步 baseline。

剩余：

- 当前仍只展示 `symbol` 与 `paperTradingFeedMode` 的实际范围；`signalSource`、`strategyType`、`interval`、账户维度、固定 horizon 仍未纳入查询参数或 scope。
- 该 scope 只描述模拟盘 `paper_trading_signal` 来源指标，不代表告警反馈或 Agent Chat 已按同一交易对过滤；统一过滤仍依赖后续建议事件事实表。
- `ALL` 代表对应维度未过滤，不代表全市场数据质量足够或样本完整；前端后续若增加筛选控件，应继续把服务端实际应用 scope 回显，而不是只显示用户选择值。

### 2026-06-20：P4-6 Paper Trading KPI 决策上下文范围扩展

已推进：

- 收口上一小节留下的真实缺口：模拟盘 `paper_trading_signal` KPI 事件已经携带 `signalSource`、`strategyType` 与 `interval`，但 `/api/cognition/kpi` 之前只能按 `symbol/paperTradingFeedMode` 过滤并展示范围，分析页仍可能把不同信号来源、策略或周期的模拟盘样本混算到同一质量视图。
- `/api/cognition/kpi` 新增可选查询参数 `paperTradingSignalSource`、`paperTradingStrategyType` 与 `paperTradingInterval`。这些参数只过滤模拟盘 `paper_trading_signal` 来源指标，不改变告警反馈和 Agent Chat KPI 口径。
- 后端对新增参数做服务端规范化：信号来源和策略类型只接受安全 token，周期只接受常见 `1m/5m/15m/1h` 这类时间粒度格式；非法值按未过滤处理，不拼入 ClickHouse 条件。
- `CognitionKpiResponse` 新增 `paperTradingScopeSignalSource`、`paperTradingScopeStrategyType` 与 `paperTradingScopeInterval`，与 SQL scope 使用同一对象生成；查询失败时也保留规范化后的 scope，便于复盘“查的是哪个口径”。
- 前端 `getKpiReport` 支持新增 query params；分析页默认把当前分析周期作为 `paperTradingInterval` 传入，避免当前周期质量视图混入其他周期样本。
- `ModelOutcomePanel` 将模拟盘来源行的范围展示从“交易对/喂数”扩展为“交易对/喂数/信号来源/策略/周期”，让服务端实际应用口径直接可见。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性查询参数和响应字段扩展。
- 该治理不新增交易执行、不改变模拟盘撮合、不让 Agent 或前端下单/改参数/发消息；价值在于把已有模拟盘质量指标进一步限定到真实决策上下文，降低跨来源、跨策略、跨周期样本混淆。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 5 参数 KPI 查询入口和新增 scope 字段不存在。
- 按 TDD 先跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未发送新增参数、面板未展示完整范围、分析页未传当前周期。
- 实现后回跑上述 Java 目标测试，1 个测试通过；回跑前端目标测试，3 个测试文件共 7 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，21 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-cognition test`，沙箱内首次因 `HttpLlmClientTest` 本地 HTTP server 绑定回环端口被拒失败；按权限规则非沙箱重跑后 111 个测试通过。
- 回跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js tests/unit/frontend-build-hygiene.test.js`，4 个测试文件共 22 个测试通过。
- 运行 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0；并确认 OpenAPI head 中 `/api/cognition/kpi` 暴露新增查询参数与 5 个 scope 响应字段。

剩余：

- 当前过滤仍只作用于模拟盘 `paper_trading_signal` 来源指标；告警反馈、Agent Chat、模型 outcome 尚未统一到同一建议事件事实表，不能强行套用同一过滤语义。
- 当前默认只把分析页周期传入模拟盘 KPI；`signalSource` 与 `strategyType` 需要等前端有明确筛选控件或用户选择来源后再传，不应凭空默认过滤。
- 账户维度、固定 horizon、建议级 outcome、Max Adverse Excursion 与统一采纳率仍未完成；这些应继续作为后续 P4-6 小切片推进。

### 2026-06-20：P4-6 Paper Trading KPI 账户范围过滤

已推进：

- 收口上一小节留下的“账户维度”缺口：模拟盘 `paper_trading_signal` KPI 事件已经在 `extra.accountId` 中携带账户 ID，但 `/api/cognition/kpi` 之前只能按交易对、喂数、信号来源、策略和周期过滤，多个模拟账户的结果仍可能混算到同一质量视图。
- `/api/cognition/kpi` 新增可选查询参数 `paperTradingAccountId`。该参数只过滤模拟盘 `paper_trading_signal` 来源指标，不改变告警反馈、Agent Chat 或模型 outcome KPI 口径。
- 后端对账户 ID 做保留大小写的安全 token 规范化，只允许常见账户 ID 字符；非法值按未过滤处理，不拼入 ClickHouse 条件。保留大小写是为了兼容 `paper-...`、UUID 等真实账户标识，不把账户 ID 误当作 symbol 处理。
- `CognitionKpiResponse` 新增 `paperTradingScopeAccountId`，并与 SQL 过滤使用同一个 `PaperTradingKpiScope` 生成；查询失败时也保留规范化后的账户范围，方便复盘实际查询口径。
- 前端 `getKpiReport` 支持 `paperTradingAccountId` 参数，分析页 `decisionFeedbackKpi` 接入 `paperTradingScopeAccountId`，`ModelOutcomePanel` 将模拟盘来源行的范围展示扩展为“交易对 / 喂数 / 信号来源 / 策略 / 周期 / 账户”。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性查询参数和响应字段扩展。
- 该治理不新增真实交易、不改变模拟盘撮合、不让 Agent 或前端下单/改参数/发消息；价值在于减少多账户模拟样本混杂，避免把某个账户策略质量误读为全局模拟盘质量。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 6 参数 KPI 查询入口和 `paperTradingScopeAccountId` 不存在。
- 按 TDD 先跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未发送账户参数、面板未展示账户范围、分析页未透传账户 scope。
- 实现后回跑上述 Java 目标测试，1 个测试通过；回跑前端目标测试，3 个测试文件共 7 个测试通过。
- 运行 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并用 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky` 验证 breaking/risky 均为 0 后同步 baseline。
- 程序化确认 OpenAPI head 中 `/api/cognition/kpi` 暴露 `paperTradingAccountId` 查询参数，`CognitionKpiResponse` schema 暴露 `paperTradingScopeAccountId`。

剩余：

- 当前分析页没有明确的模拟盘账户选择器，因此不会默认传 `paperTradingAccountId`；只有后续 UI 或用户选择明确账户后才应发送账户过滤，避免凭空缩小样本。
- 账户过滤仍只作用于模拟盘 `paper_trading_signal` 来源指标；告警反馈、Agent Chat、模型 outcome 尚未统一到同一建议事件事实表，不能强行套用账户语义。
- 固定 horizon、建议级 outcome、Max Adverse Excursion 与统一采纳率仍未完成；这些应继续作为后续 P4-6 小切片推进。

### 2026-06-20：P4-6 Paper Trading KPI 结果/风险口径显式化

已推进：

- 收口上一小节留下的“固定 horizon、建议级 outcome、Max Adverse Excursion 尚未完成”带来的展示风险：当前 `/api/cognition/kpi` 已经返回模拟盘收益、回撤、方向命中和风险越界，但这些指标仍来自 `paper_trading_signal` 事件中的模拟账户累计快照字段，容易被用户误读为单条建议发出后的固定 horizon outcome 或 MAE。
- `CognitionKpiResponse` 新增 `paperTradingOutcomeMode` 与 `paperTradingRiskMetricType`。当前固定返回 `CUMULATIVE_SNAPSHOT` 与 `SNAPSHOT_MAX_DRAWDOWN`，明确表示模拟盘 outcome 是累计快照结果，风险指标是累计最大回撤快照。
- `CognitionController` 在正常查询、空结果和 ClickHouse 降级路径均返回这两个口径字段，避免“有数据时标注、无数据时丢标注”的不一致。
- 前端 `decisionFeedbackKpi` 接入新增字段，`ModelOutcomePanel` 在“模拟盘信号”行展示“结果口径 累计快照”和“风险口径 累计最大回撤”，让用户在看到均收/回撤/风险越界时同时看到真实口径。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性响应扩展，并明确这些字段不是固定 horizon outcome、不是 Max Adverse Excursion，也不会触发任何自动交易、策略参数变更、通知发送或资金动作。
- 该治理不新增交易执行、不改变模拟盘撮合、不改变 SQL 聚合口径；价值在于把当前指标的真实边界前置暴露，降低“已有风险指标等于生产级建议级 outcome”的误读。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `CognitionKpiResponse` 缺少 `getPaperTradingOutcomeMode/getPaperTradingRiskMetricType`。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认面板未展示结果/风险口径，分析页也未透传新增字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过；回跑上述前端目标测试，2 个测试文件共 3 个测试通过。
- 运行 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，同步 `openapi-cognition-baseline.json` 后，`python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky` 显示 breaking/risky 均为 0。
- 程序化确认 OpenAPI head 中 `CognitionKpiResponse` schema 暴露 `paperTradingOutcomeMode` 与 `paperTradingRiskMetricType`，类型均为 string。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，21 个测试通过。
- 回跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js tests/unit/frontend-build-hygiene.test.js`，4 个测试文件共 22 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-cognition test`，111 个测试通过。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，10 个测试通过；`git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仍只返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 这次只把当前模拟盘 KPI 的真实口径显式化，仍未实现固定 horizon 的建议级 outcome 事实表。
- `SNAPSHOT_MAX_DRAWDOWN` 仍然不是 Max Adverse Excursion；后续若要做 MAE，必须从建议触发时刻后的行情路径或成交路径计算，而不能复用账户累计最大回撤冒充。
- 统一采纳率、告警反馈、Agent Chat、模型 outcome 与模拟盘结果仍缺同一建议事件事实表；这是 P4-6 后续的核心闭环，而不是通过继续堆展示字段解决。

### 2026-06-20：P4-6 Paper Trading KPI 口径字段 OpenAPI 允许值守卫

已推进：

- 收口上一小节留下的契约治理缺口：`API.md` 已经明确 `paperTradingOutcomeMode=CUMULATIVE_SNAPSHOT` 与 `paperTradingRiskMetricType=SNAPSHOT_MAX_DRAWDOWN`，但 OpenAPI baseline 之前只把两个字段暴露成普通 string。客户端和 CI 只能知道字段存在，不能知道当前允许值是受控口径。
- 根目录 `tests/test_api_docs_contract.py` 新增文档-OpenAPI 契约测试：当 `API.md` 声明两个模拟盘 KPI 口径字段与枚举值时，`openapi-cognition-baseline.json` 的 `CognitionKpiResponse` schema 必须同步暴露对应字段和单值 enum。
- `OpenApiConfig` 新增 API 层 schema customizer，只在 `CognitionKpiResponse` 上为 `paperTradingOutcomeMode` 与 `paperTradingRiskMetricType` 写入 enum 和英文描述。没有把 swagger 注解依赖下沉到 `crypto-cognition` DTO 模块，避免认知模块被 Web/OpenAPI 职责污染。
- `OpenApiConfigTest` 新增轻量单测，直接验证 customizer 会把两个字段标成 `CUMULATIVE_SNAPSHOT` 与 `SNAPSHOT_MAX_DRAWDOWN`，并保留口径描述。
- 同步刷新 cognition OpenAPI baseline；该治理不改变运行时 JSON 值、不改变 SQL、不改变模拟盘撮合，也不新增任何交易执行能力。价值在于让“当前只是累计快照/累计最大回撤”的口径边界进入 CI 门禁，而不是只停留在页面文案。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py -q` 红灯，确认失败于 `CognitionKpiResponse.paperTradingOutcomeMode` 只有 `type=string`、缺少 `enum=["CUMULATIVE_SNAPSHOT"]`。
- 实现 OpenAPI customizer 后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest -Dsurefire.failIfNoSpecifiedTests=false test`，2 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，生成 cognition OpenAPI head，1 个测试通过。
- 同步 `openapi-cognition-baseline.json` 后，程序化确认 head 中 `paperTradingOutcomeMode.enum=["CUMULATIVE_SNAPSHOT"]`、`paperTradingRiskMetricType.enum=["SNAPSHOT_MAX_DRAWDOWN"]`，且两个字段都有 description。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py -q`，5 个测试通过。
- 运行 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，11 个测试通过；`git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仍只返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 当前允许值是单值 enum，准确表达“当前已实现口径”；未来如果引入固定 horizon outcome 或 MAE，必须先新增实际计算逻辑和验收测试，再扩展 enum，而不是只改文档。
- OpenAPI enum 只守住客户端契约；固定 horizon、建议级 outcome 事实表、MAE 和统一采纳率仍然是未完成的 P4-6 核心闭环。

### 2026-06-20：P4-6 Paper Trading KPI 建议级关联锚点

已推进：

- 收口 P4-6 中“统一建议级质量事实仍缺关联锚点”的基础缺口：此前 `paper_trading_signal` 事件已经携带账户、交易对、信号、来源、周期和累计快照结果，但缺少稳定的建议级 trace key。后续即使补固定 horizon outcome 或 MAE，也难以可靠回答“这个结果对应哪一次建议、从哪个 K 线时间点开始评估”。
- 前端 `PaperTradingWorkspace` 写入 `paper_trading_signal` KPI 事件时，新增 `decisionTraceId` 与 `decisionTriggerTimestamp` 到 `extra`。`decisionTraceId` 由模拟账户、交易对、周期、触发时间、信号来源和信号组成；`decisionTriggerTimestamp` 对手动 Bar 使用提交的 bar timestamp，对实时喂数使用后端 snapshot 的 `lastBarTimestamp`。
- 手动调试事件示例形态：`paper:{accountId}:{symbol}:{interval}:{timestamp}:MANUAL:{signal}`；实时事件没有明确 BUY/SELL/HOLD 时，signal 段使用 `UNSPECIFIED`，避免把无方向事件硬塞进方向质量分母。
- `crypto-api-service/API.md` 已说明这两个字段只提供建议级关联元数据，不代表 fixed-horizon outcome 或 Max Adverse Excursion 已经计算完成。
- 该治理不新增交易执行、不改变模拟盘撮合、不改变 KPI 聚合 SQL；价值在于为后续建议级事实表、固定 horizon outcome 与 MAE 留下可回放、可审计的事件锚点。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js` 红灯，确认 `paper_trading_signal.extra` 缺少 `decisionTraceId` 与 `decisionTriggerTimestamp`。
- 实现后回跑同一命令，1 个测试文件共 2 个测试通过。
- 回跑 `npm run test:unit -- src/features/paper-trading/PaperTradingWorkspace.test.js tests/unit/frontend-build-hygiene.test.js`，2 个测试文件共 17 个测试通过。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，11 个测试通过；`git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仍只返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 当前只是事件关联锚点，不是固定 horizon outcome 计算；还没有从建议触发时间后的行情路径生成收益、方向命中或 MAE 事实。
- `decisionTraceId` 由前端事件侧生成，能覆盖当前手动/实时模拟盘 UI 埋点；若后续增加后端定时模拟盘或 Agent 直接建议事件，必须在对应后端事件源复用同一命名规则或上移为共享生成逻辑。

### 2026-06-20：P4-6 Paper Trading KPI 可回放锚点覆盖率

已推进：

- 收口上一小节留下的可审查缺口：`paper_trading_signal` 事件已经写入 `decisionTraceId` 与 `decisionTriggerTimestamp`，但 `/api/cognition/kpi` 之前无法量化这些事件中有多少真正具备后续回放/对账所需锚点。
- `/api/cognition/kpi` 新增 `paperTradingTraceableCount` 与 `paperTradingTraceableRate`。首版口径为：`paper_trading_signal` 事件中同时具备非空 `decisionTraceId` 与正数 `decisionTriggerTimestamp` 的数量 / 全部 `paper_trading_signal` 数量。
- KPI 查询仍保持三段独立降级：反馈 KPI、Agent Chat KPI、Paper Trading KPI 分开读；模拟盘事件表读取失败时只把模拟盘可选指标降级为 0，不清空已有反馈或 Agent 指标。
- 分析页决策质量来源覆盖中的“模拟盘信号”行新增“可回放 xx% · n / total”展示，让用户能直接看到模拟盘信号是否具备建议级 trace 锚点。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性响应扩展；根目录契约测试新增守卫，要求 API.md 提到该字段时 baseline schema 也必须暴露字段和类型。
- 该治理不新增交易执行、不改变模拟盘撮合、不计算固定 horizon outcome、不计算 MAE；价值在于把“已有建议级锚点是否覆盖”变成可度量、可展示、可契约验证的事实。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `CognitionKpiResponse` 缺少 `getPaperTradingTraceableCount/getPaperTradingTraceableRate`。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认面板未展示“可回放”覆盖率，分析页未透传 trace 覆盖字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py -q` 红灯，确认 API.md / cognition baseline 还未同步 `paperTradingTraceableCount`。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test`，2 个测试通过。
- 回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，2 个测试文件共 3 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过，并确认 OpenAPI head 中两个字段分别为 `integer/int64` 与 `number/double`。
- 同步 cognition OpenAPI baseline 后，运行 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，breaking/risky 均为 0。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py -q`，6 个测试通过。

剩余：

- 当前可回放覆盖率只证明事件具备建议级锚点，不代表固定 horizon outcome、建议级收益事实或 MAE 已完成。
- 下一步如果继续推进 P4-6，应优先定义统一建议事件事实表或固定 horizon outcome 计算，而不是继续堆展示字段；否则不同来源的“采纳、结果、风险”仍会停留在并列指标，无法形成真正的建议级质量闭环。

### 2026-06-21：P4-6 固定 Horizon Outcome / MAE 纯计算边界

已推进：

- 收口 P4-6 中“固定 horizon outcome、Max Adverse Excursion 仍未完成”的底层口径风险：此前 `SignalOutcomeEvaluationScheduler` 私有计算了模型信号的收益、方向对齐收益和 outcome，但 MAE 口径不存在，未来 Paper Trading 或统一建议事件若各自手写计算，容易产生收益/风险口径漂移。
- 新增 `FixedHorizonOutcomeCalculator` 作为可复用的纯计算边界：输入 `signal`、`signalTs`、`horizonMinutes`、horizon 内 K 线和中性阈值，输出 entry price、exit price、return bps、aligned return bps、max adverse excursion bps 与 outcome。
- BUY 的 MAE 口径为 horizon 内最低价相对 entry 的最大下行不利波动；SELL 的 MAE 口径为 horizon 内最高价相对 entry 的最大上行不利波动；HOLD 的 MAE 口径为 horizon 内高/低价相对 entry 的最大绝对偏离。
- `SignalOutcomeEvaluationScheduler` 复用该计算器生成现有 `ads_signal_outcome_eval_1m` 的 entry/exit/return/aligned/outcome 字段，减少模型信号闭环与后续建议级闭环之间的口径分叉。
- 该治理不新增 API、不改 OpenAPI baseline、不新增交易执行、不改变模拟盘撮合、不把 MAE 写入旧 outcome 表；价值在于先把固定 horizon 收益与 MAE 的核心定义落为代码级契约，后续再接入 Paper Trading 或统一建议事件事实表。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=FixedHorizonOutcomeCalculatorTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `FixedHorizonOutcomeCalculator` 不存在。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=FixedHorizonOutcomeCalculatorTest,SignalOutcomeEvaluationSchedulerTest -Dsurefire.failIfNoSpecifiedTests=false test`，2 个测试类共 5 个测试通过。

剩余：

- 当前 MAE 只是纯计算结果，尚未进入 ClickHouse 事实表、API 响应或前端展示；不能据此宣称 Paper Trading 已完成固定 horizon outcome 或 MAE 闭环。
- 下一步应在不破坏现有 `ads_signal_outcome_eval_1m` 的前提下，设计统一建议事件事实表或扩展新的建议级 outcome 表，把 `decisionTraceId`、horizon、收益、aligned return、MAE、provenance 和用户反馈关联起来。

### 2026-06-21：P4-6 模型信号 MAE 事实列与前端摘要

已推进：

- 收口上一小节留下的“MAE 只在纯计算器里、没有进入事实链路”的真实缺口：`FixedHorizonOutcomeCalculator` 已经能计算固定 horizon 的最大不利波动，但 `ads_signal_outcome_eval_1m`、`/api/analysis/model/outcomes` 和前端“信号后验评估”之前都无法保存或展示这个风险字段。
- `ads_signal_outcome_eval_1m` 新增 `max_adverse_excursion_bps Decimal(12, 4)`；共享 ClickHouse schema 同时加入 `ALTER TABLE ... ADD COLUMN IF NOT EXISTS`，让存量 volume 在 API 启动 schema initializer 时也能幂等补列；`ReleaseGateService` 把该列纳入 schema 必备列，避免本地/生产 schema 漂移时静默上线。
- `SignalOutcomeEvaluationScheduler` 写入 outcome 事实时同步写入 `maxAdverseExcursionBps`；`FeatureModelRepository` 的插入、明细查询、线上生效查询和 scorecard 聚合均同步该列与 `avg_max_adverse_excursion_bps`。
- `/api/analysis/model/outcomes` 新增 `avgMaxAdverseExcursionBps` 汇总，前端 `ModelOutcomePanel` 在“信号后验评估”摘要中展示“最大不利波动”，并通过 `useAnalysisWorkbench` 从 API 透传该字段。
- `crypto-api-service/API.md` 已同步说明 `/model/outcomes` 返回最大不利波动 bps；根目录 P4 架构契约测试要求 DDL、ReleaseGate 与仓储同时包含 `max_adverse_excursion_bps`。
- 该治理不新增交易执行、不改变 Agent 只建议边界、不改变 Paper Trading 撮合、不宣称统一建议事实表已经完成。价值在于把模型信号后验评估从“只有收益方向”推进到“收益 + 不利路径风险”都进入事实、API 与前端可见链路。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=SignalOutcomeEvaluationSchedulerTest -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认失败于 `ModelSignalOutcomeRecord` 缺少 `maxAdverseExcursionBps`。
- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py -q` 红灯，确认失败于 ClickHouse DDL 缺少 `max_adverse_excursion_bps`；补 DDL 后又补存量表迁移守卫并再次红灯，确认共享 schema 缺少 `ALTER TABLE ads_signal_outcome_eval_1m ... ADD COLUMN IF NOT EXISTS max_adverse_excursion_bps`。
- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=AnalysisAdvancedControllerTest#modelOutcomesShouldExposeHitRateAndAlignedReturnSummary -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `/model/outcomes` 未返回 `avgMaxAdverseExcursionBps`。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示“最大不利波动”且分析页未透传该字段。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,FixedHorizonOutcomeCalculatorTest,SignalOutcomeEvaluationSchedulerTest,AnalysisAdvancedControllerTest,ReleaseGateServiceTest,FeatureModelRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`，37 个测试通过。
- 回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js tests/unit/frontend-build-hygiene.test.js`，3 个测试文件共 18 个测试通过。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，13 个测试通过。

剩余：

- 当前 MAE 已进入模型信号 outcome 事实链路，但仍不是 Paper Trading 建议级固定 horizon outcome；`paper_trading_signal` 的 `decisionTraceId` / `decisionTriggerTimestamp` 仍只是可回放锚点。
- 统一建议事件事实表仍未完成，告警反馈、Agent Chat、模型 outcome 与模拟盘结果还没有在同一 `decisionTraceId` 下形成完整质量闭环。

### 2026-06-21：P4-6 Agent Chat 建议级 Trace 锚点覆盖率

已推进：

- 收口 P4-6 中 Agent Chat 质量闭环的一个真实缺口：此前 `agent_chat_response` 与 `agent_chat_feedback` 已经写入 session/message、grounding、反馈和采纳信息，但缺少显式稳定的 `decisionTraceId` 与 `decisionTriggerTimestamp`。后续即使要把人工反馈、证据覆盖和可能的 outcome 串到同一次建议，也缺少可回放锚点。
- 前端 `ChatPanel` 为 Agent 回复统一补充 `decisionTraceId=agent:{sessionId}:{messageId}` 与 `decisionTriggerTimestamp`。新回复和历史会话消息都走同一补齐逻辑；用户提交“有用/误导”或“采纳参考/忽略”反馈时，反馈 KPI 事件复用同一个 trace 锚点。
- `/api/cognition/kpi` 新增 `agentTraceableCount` 与 `agentTraceableRate`。首版口径为：`agent_chat_response` 事件中同时具备非空 `decisionTraceId` 与正数 `decisionTriggerTimestamp` 的数量 / 全部 `agent_chat_response` 数量。
- 分析页“决策质量来源覆盖”中的 Agent Chat 行新增“可追踪 xx% · n / total”展示，让用户能看到 Agent 回复是否具备后续复盘/对账所需锚点，而不是只看证据覆盖、人工反馈或采纳率。
- `crypto-api-service/API.md` 与 cognition OpenAPI baseline 已同步该非破坏性响应扩展；根目录 API 文档契约测试新增守卫，要求 API.md 说明 Agent Chat trace 字段时 baseline schema 也必须暴露 `agentTraceableCount` 与 `agentTraceableRate`。
- 该治理不新增交易执行、不改变 Python-primary Agent 推理边界、不触发下单、改参数、发消息或资金相关副作用。价值在于把 Agent 建议从“有反馈、有证据覆盖”推进到“回复与反馈具备稳定可回放锚点”。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/ChatPanel.test.js` 红灯，确认 `agent_chat_response.extra` 和 `agent_chat_feedback.extra` 缺少 `decisionTraceId` / `decisionTriggerTimestamp`。
- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 `getAgentTraceableCount/getAgentTraceableRate`。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示“可追踪”覆盖率，分析页未透传 trace 覆盖字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py -q` 红灯，确认 API.md / cognition baseline 还未同步 `agentTraceableCount`。
- 实现后回跑 `npm run test:unit -- src/api/cognition.test.js src/features/copilot/components/ChatPanel.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js tests/unit/frontend-build-hygiene.test.js`，5 个测试文件共 27 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，21 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-cognition test`，111 个测试通过。

剩余：

- 当前 Agent Chat trace 覆盖率只证明回复和反馈具备建议级锚点，不代表自由文本建议已经能做固定 horizon 收益/风险 outcome 归因。
- Agent Chat、告警反馈、模型信号 outcome 与模拟盘结果仍缺统一建议事件事实表；下一步应优先定义共享的建议事件事实，而不是继续给并列 KPI 堆展示字段。

### 2026-06-21：P4-6 统一决策 Trace Read Model 首版

已推进：

- 收口上一小节留下的“不同来源仍只是并列 KPI 字段”的真实缺口：Agent Chat、模拟盘、告警反馈和证据下钻已经分别携带 trace 或 evidence 上下文，但后端没有一个统一读模型能回答“这些事件是否属于同一次建议/反馈链路”。
- 在 ClickHouse 共享 schema 中新增 `ads_decision_trace_event` view，从既有 `cog_kpi_event` 标准化出 `decision_trace_id`、`decision_source`、`event_role`、`decision_trigger_ts_ms`、`feedback_action`、`outcome_mode` 与 `risk_metric_type`。首版覆盖 `agent_chat_response`、`agent_chat_feedback`、`paper_trading_signal`、`alert_action`、`evidence_drilldown`。
- `decision_trace_id` 优先读取 `decisionTraceId`，其次兼容告警证据链已有 `traceId`，最后用 `alert:{alertId}` 兜底；这样不会强行把所有旧事件改写成新格式，也不会丢掉 P4-3 已有告警证据审计上下文。
- `decision_source` 将事件归一为 `AGENT_CHAT`、`PAPER_TRADING`、`ALERT_WHY`；`event_role` 将事件归一为 `SUGGESTION`、`FEEDBACK`、`EVIDENCE_INTERACTION`。这让后续固定 horizon outcome、人工反馈和证据交互能围绕同一个 trace id 做 join，而不是继续散在各自 SQL 里。
- ReleaseGate canonical schema 纳入 `ads_decision_trace_event` 的必备列，避免本地/生产缺少该 read model 时仍被误判为可上线。
- 该治理不新增公开 API、不改 OpenAPI、不新增交易执行、不改变 Agent 只建议边界、不计算新的金融结果。价值在于先把“统一建议事件事实”的读取边界落为可验证 schema，再继续接入 outcome/反馈对账。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py -q` 红灯，确认失败于 DDL 缺少 `CREATE VIEW IF NOT EXISTS ads_decision_trace_event`。
- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 ReleaseGate 健康快照中没有 `ads_decision_trace_event` schema key。
- 实现后回跑 `python3 -m pytest tests/test_p4_architecture_contract.py -q`，8 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest,ClickHouseSchemaInitializerTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。
- 回跑 `python3 -m pytest tests/test_p4_architecture_contract.py tests/test_api_docs_contract.py -q`，15 个测试通过。

剩余：

- 当前 `ads_decision_trace_event` 是 read model，不是物化 outcome 事实表；它统一了 trace/event 语义，但尚未把模型 outcome、固定 horizon 收益、MAE 和人工反馈全部落到同一张建议级结果事实中。
- 告警反馈当前兼容 `traceId` 和 `alert:{alertId}` 兜底，仍未统一成 `decisionTraceId` 命名；后续若要做跨来源严格 join，应把告警 brief/Why 的建议事件也补成稳定 `decisionTraceId`。

### 2026-06-21：P4-6 告警 Why 反馈 Trace 字段标准化

已推进：

- 收口上一小节留下的“告警反馈仍依赖 `traceId` 兼容兜底”的真实缺口：`ads_decision_trace_event` 已经能读取 `decisionTraceId`，但 WhyDrawer 写入的 `alert_action` 与 `evidence_drilldown` 仍只带 `traceId`，后续严格 join 时会继续依赖 read model 的 fallback 逻辑。
- `WhyDrawer` 的 evidence audit extra 统一增加 `decisionTraceId=alert:{alertId}:{traceId}` 与 `decisionTriggerTimestamp`。前者优先使用业务 `alertId` 和 Why correlation trace，缺 trace 时退化为 `alert:{alertId}`；后者来自告警 `triggerTime`，缺失时才退回抽屉打开时间。
- 显式反馈 `alert_action` 和证据下钻 `evidence_drilldown` 复用同一 trace 生成逻辑，保证“用户采纳/否决/存疑”和“查看过哪些证据节点”可以在同一个建议 trace 下回放。
- `crypto-api-service/API.md` 已补充该 KPI 事件语义，明确 trace 元数据只用于复盘、质量统计和 read model join，不触发下单、改参数、发消息或资金相关副作用。
- 该治理不新增公开 API、不改 OpenAPI baseline、不改变告警反馈提交接口、不改变 Agent 推理边界。价值在于减少 `ads_decision_trace_event` 对兼容兜底的依赖，让告警 Why 进入与 Agent Chat、Paper Trading 一致的 trace 元数据口径。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js` 红灯，确认 `alert_action.extra` 与 `evidence_drilldown.extra` 缺少 `decisionTraceId` / `decisionTriggerTimestamp`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_why_traceability_event_fields_are_documented -q` 红灯，确认 `API.md` 未记录 `alert_action` / `evidence_drilldown` 的标准 trace 字段。
- 实现后回跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js`，1 个测试文件共 3 个测试通过。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_why_traceability_event_fields_are_documented -q`，1 个测试通过。

剩余：

- 告警 Why 事件已经具备标准 trace 元数据，但仍不是建议级 outcome 事实；后续需要把 brief/Why 建议、用户反馈、证据交互和固定 horizon 结果落到同一建议级结果事实表。
- 抽屉关闭时自动上报的无 verdict `alert_action` 已在下一小节收敛为独立 `alert_view_duration` 事件；后续仍需把该浏览时长信号纳入建议级回放视图，而不是纳入人工反馈分母。

### 2026-06-21：P4-6 告警 Why 被动关闭事件隔离

已推进：

- 收口上一小节留下的真实口径风险：Why 抽屉关闭时原本自动写入无 verdict 的 `alert_action`，会把“看过但没有提交反馈”的浏览行为混入人工采纳率、否决率或 outcome 反馈分母。
- 前端 `WhyDrawer` 将被动关闭改为写入 `alert_view_duration` KPI 事件，只记录 `latencyMs`、`interaction=DRAWER_CLOSE`、`hasVerdict=false` 与同一组 `decisionTraceId` / `decisionTriggerTimestamp` / evidence audit extra。显式提交 ACCEPT/REJECT/UNSURE 时才继续写入 `alert_action`。
- ClickHouse `ads_decision_trace_event` read model 纳入 `alert_view_duration`，并将它归为 `ALERT_WHY` + `EVIDENCE_INTERACTION`，保证“看过但没有反馈”的证据浏览轨迹可回放，但不会被当成人工反馈事件。
- `crypto-api-service/API.md` 明确 `alert_view_duration` 是浏览/离开信号，不进入人工采纳率、否决率或 outcome 反馈分母；trace 元数据仍只用于复盘、质量统计和 read model join，不触发下单、改参数、发消息或资金相关副作用。
- 该治理不新增公开 API、不改 OpenAPI baseline、不改变反馈提交接口、不改变 Agent 推理边界。价值在于把“决策反馈”和“证据浏览行为”分开，降低 P4-6 决策质量指标被被动 UI 行为污染的风险。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js` 红灯，确认被动关闭仍会发出 `alert_action`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_why_traceability_event_fields_are_documented -q` 红灯，确认 `API.md` 未记录 `alert_view_duration` 及其不进入人工采纳率口径。
- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events -q` 红灯，确认 ClickHouse read model 未覆盖 `alert_view_duration`。
- 实现后回跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js`，1 个测试文件共 4 个测试通过。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_why_traceability_event_fields_are_documented -q`，1 个测试通过。
- 回跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events -q`，1 个测试通过。
- 扩展回跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js src/features/copilot/components/ChatPanel.test.js tests/unit/frontend-build-hygiene.test.js`，3 个测试文件共 24 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，16 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- `alert_view_duration` 当前只作为 KPI/read model 事件存在，尚未进入前端质量面板的独立浏览时长指标；这不是本切片目标，后续若要展示应先定义浏览时长分位数或无反馈率口径。
- 告警 Why、Agent Chat、模型 outcome 与 Paper Trading 仍缺统一建议级结果事实表；本切片只修正反馈分母污染，不声称已经完成完整 outcome 闭环。

### 2026-06-21：P4-6 历史无反馈 alert_action 分类修正

已推进：

- 收口上一小节之后仍存在的历史数据风险：前端未来已将被动关闭写为 `alert_view_duration`，但旧版本已经写入的无 verdict `alert_action` 仍会在 `ads_decision_trace_event` read model 中被宽泛归为 `FEEDBACK`。
- ClickHouse `ads_decision_trace_event` 的 `event_role` 口径改为：`agent_chat_feedback` 直接归为 `FEEDBACK`；`alert_action` 只有在 `extra_json` 中存在 `verdict` 或 `feedback` 时才归为 `FEEDBACK`；无 verdict/feedback 的历史 `alert_action` 归为 `EVIDENCE_INTERACTION`。
- 该治理不新增公开 API、不改 OpenAPI baseline、不改前端行为、不改 KPI 写入接口。价值在于让统一 trace read model 对历史数据更诚实，避免“旧的浏览关闭事件”在后续建议级事实表或复盘查询中继续伪装成人工反馈。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events -q` 红灯，确认失败于 DDL 中仍存在 `event_type IN ('agent_chat_feedback', 'alert_action')` 的宽泛反馈分类。
- 实现后回跑同一命令，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_p4_architecture_contract.py -q`，8 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该修正只改善 read model 分类，不迁移或删除历史原始 `cog_kpi_event`；原始事件仍保留，用于审计回放。
- 告警 Why、Agent Chat、模型 outcome 与 Paper Trading 仍缺统一建议级结果事实表；后续应在事实表层继续区分 `SUGGESTION`、`FEEDBACK`、`EVIDENCE_INTERACTION` 与 outcome。

### 2026-06-21：P4-6 前端 KPI 埋点开发者契约同步

已推进：

- 收口 `alert_view_duration` 拆分后的前端开发者契约缺口：`trackKpiEvent` 实现已经能透传任意事件类型，但源码注释仍只列出 `alert_view`、`alert_action` 与 `evidence_drilldown`，后续开发者容易继续把被动关闭当作人工反馈事件。
- `crypto-frontend/src/api/cognition.js` 的标准事件说明补充 `alert_view_duration`，明确它表示 WhyDrawer 浏览/离开耗时，不计入人工反馈。
- `crypto-frontend/src/api/cognition.test.js` 增加轻量源码契约测试，守住 `alert_view_duration` 与“浏览/离开”语义说明，避免前端埋点说明再次与 API.md / ClickHouse read model 漂移。
- 该治理不改变运行行为、不新增 API、不改 OpenAPI baseline。价值在于把同一事件口径同步到前端开发入口，降低后续埋点误用风险。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/api/cognition.test.js` 红灯，确认失败于 `cognition.js` 未包含 `alert_view_duration`。
- 实现后回跑同一命令，1 个测试文件共 5 个测试通过。
- 扩展回跑 `npm run test:unit -- src/api/cognition.test.js src/features/copilot/components/WhyDrawer.test.js src/features/copilot/components/ChatPanel.test.js tests/unit/frontend-build-hygiene.test.js`，4 个测试文件共 29 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，16 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该契约只守住源码注释与 API helper 层；更高层的浏览时长指标是否展示，仍需要先定义无反馈率/停留时长分位数等产品口径。

### 2026-06-21：P4-6 建议级质量 Fact View 首版

已推进：

- 收口此前多处剩余中反复出现的“缺统一建议级结果事实表”基础缺口：`ads_decision_trace_event` 已经能把 Agent Chat、Paper Trading、告警 Why 的事件标准化为 trace/event role，但仍需要一个按 `decisionTraceId` 聚合的一行一建议 read model，才能回答“这一条建议有没有建议事件、反馈、证据交互和 outcome 锚点”。
- ClickHouse schema 新增只读 view `ads_decision_quality_fact`，从 `ads_decision_trace_event` 按 `decision_trace_id` 聚合出 `first_event_time`、`last_event_time`、`suggestion_event_count`、`feedback_event_count`、`evidence_interaction_count`、`has_suggestion`、`has_feedback`、`has_evidence_interaction`、`has_outcome`、`feedback_action`、`outcome_mode` 与 `risk_metric_type`。
- `ReleaseGateService` 将 `ads_decision_quality_fact` 纳入 canonical schema 必备项，避免生产环境缺少建议级质量 read model 时仍被误判为可上线。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不改 Agent 只建议边界、不计算新的金融收益。价值在于把“事件级 trace”推进到“建议级质量事实入口”，为后续接固定 horizon outcome、MAE 和人工反馈对账提供稳定表面。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，确认失败于 DDL 缺少 `CREATE VIEW IF NOT EXISTS ads_decision_quality_fact`。
- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 ReleaseGate schema snapshot 中没有 `ads_decision_quality_fact`。
- 实现后回跑上述 Python 架构契约，1 个测试通过。
- 实现后回跑上述 Java ReleaseGate 目标测试，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，17 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- `ads_decision_quality_fact` 当前仍是只读聚合 view，不是物化结果事实表；它能说明 trace 下是否存在 outcome 锚点，但不计算固定 horizon 收益、aligned return 或 MAE。
- 模型信号 outcome、Paper Trading outcome 与告警/Agent 人工反馈仍未全部落到同一张物化事实表；后续应在该 view 之上继续接入真正的建议级 outcome 对账。

### 2026-06-21：P4-6 建议级 Fact View 累计快照 Outcome 数值锚点

已推进：

- 收口上一小节留下的“fact view 只能说明是否有 outcome 锚点、不能承载已有结果数值”的缺口：Paper Trading 的 `paper_trading_signal` 事件已经在 `extra_json` 中携带 `resultTotalReturnPct`、`resultMaxDrawdownPct` 与 `resultWinRatePct`，但 `ads_decision_trace_event` / `ads_decision_quality_fact` 之前只保留 `outcome_mode` 与 `risk_metric_type`，导致建议级回放仍要回原始 JSON 才能读累计快照结果。
- `ads_decision_trace_event` 新增 `outcome_return_pct`、`outcome_max_drawdown_pct`、`outcome_win_rate_pct`，分别从既有 `resultTotalReturnPct`、`resultMaxDrawdownPct`、`resultWinRatePct` 抽取。
- `ads_decision_quality_fact` 同步把这三个数值聚合到同一个 `decision_trace_id`，让建议级 fact view 可以直接承载已有 Paper Trading 累计快照结果。
- `ReleaseGateService` 将三个 outcome 数值列纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境 read model 与本地 schema 漂移。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不计算 fixed horizon outcome、不把累计快照伪装成真实收益。价值在于把已经存在的模拟盘结果数值移动到建议级事实入口，减少后续质量对账对原始 JSON 的依赖。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL 缺少 `outcome_return_pct` / `outcome_max_drawdown_pct` / `outcome_win_rate_pct`。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。该 Java 目标测试用于确认最终 ReleaseGate 健康路径，但本切片的 RED 证据来自 P4 架构契约。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，17 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 这三个数值仍然是 Paper Trading / backtest engine 的累计快照结果，不是单条建议发出后的固定 horizon outcome。
- 后续仍需要把固定 horizon return、aligned return、MAE 和 provenance 与 `decision_trace_id` 关联起来，才能完成真正的建议级 outcome 对账。

### 2026-06-21：P4-6 建议级 Fact View Paper Trading 回放维度

已推进：

- 收口上一小节留下的“fact view 有累计结果数值，但缺回放过滤上下文”的真实缺口：`paper_trading_signal.extra` 已经携带 `accountId`、`feedMode`、`signal`、`signalSource`、`strategyType` 与 `interval`，但 `ads_decision_trace_event` / `ads_decision_quality_fact` 之前没有把这些维度标准化出来，导致后续按账户、实时/手动、信号来源、策略类型或周期复盘时仍要回原始 JSON。
- `ads_decision_trace_event` 新增 `account_id`、`feed_mode`、`signal`、`signal_source`、`strategy_type` 与 `timeframe`，分别从既有 `extra_json` 字段抽取；`timeframe` 对应前端事件里的 `interval`，避免在 read model 中继续暴露可能和 SQL 语义混淆的列名。
- `ads_decision_quality_fact` 同步按 `decision_trace_id` 聚合这些维度，使一行建议级 fact 同时具备 trace、来源、结果数值和模拟盘回放过滤上下文。
- `ReleaseGateService` 将这些维度列纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境 read model 缺列时仍被误判为可上线。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不计算 fixed horizon outcome、不把累计快照伪装成真实收益。价值在于把已有模拟盘 KPI 上下文推进到建议级事实入口，让后续质量复盘可以按真实产品维度过滤和对账。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL 缺少 `account_id` / `feed_mode` / `signal` / `signal_source` / `strategy_type` / `timeframe`。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，17 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- 这些维度只解决 Paper Trading 建议级回放和过滤，不代表已经完成固定 horizon outcome、aligned return 或 MAE 对账。
- 后续仍需要把模型信号 outcome、Paper Trading outcome、告警/Agent 人工反馈和 provenance 汇入更完整的建议级质量事实链路。

### 2026-06-21：P4-6 Paper Trading 模拟 Outcome Provenance 标识

已推进：

- 收口上一小节留下的“fact view 已承载模拟结果数值和回放维度，但缺真实性标签”的关键风险：Paper Trading 的累计收益、最大回撤和胜率来自模拟账户 / backtest engine，不是实盘收益；如果建议级 fact view 不暴露 provenance，后续质量对账和展示容易把模拟结果误读成真实交易结果。
- `ads_decision_trace_event` 新增 `outcome_provenance`。事件显式携带 `outcomeProvenance` 或 `provenance` 时优先使用该值；否则 `paper_trading_signal` 默认标记为 `SYNTHETIC`，把模拟盘 outcome 的真实性边界直接落到 read model。
- `ads_decision_quality_fact` 同步按 `decision_trace_id` 聚合 `outcome_provenance`，让一行建议级 fact 同时具备 trace、来源、回放维度、结果数值和真实性标签。
- `ReleaseGateService` 将 `outcome_provenance` 纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境缺少模拟结果真实性标签时仍被误判为可上线。
- `crypto-api-service/API.md` 补充 `/api/cognition/kpi` 的 Paper Trading 语义：统一 trace/fact read model 会把模拟结果的 `outcome_provenance` 标记为 `SYNTHETIC`，这些字段不是实盘收益，也不会触发自动交易、改参数、通知或资金动作。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不计算 fixed horizon outcome、不把累计快照伪装成真实收益。价值在于把 P2/P4 的“模拟/合成必须诚实标识”硬约束推进到建议级质量事实入口。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL 缺少 `outcome_provenance`。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_simulated_outcome_provenance_is_documented -q` 红灯，确认 `API.md` 未说明 `outcome_provenance` / `SYNTHETIC` / 不是实盘收益。
- 文档同步后回跑上述 API 文档契约，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，18 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- `outcome_provenance=SYNTHETIC` 只说明模拟结果真实性边界，不代表已经有真实成交或真实资金收益。
- 固定 horizon return、aligned return、MAE、样本 horizon 与模型/告警/Agent 反馈的统一 outcome 对账仍未完成。

### 2026-06-21：P4-6 Paper Trading 只读模拟边界 Fact 标识

已推进：

- 收口上一小节之后仍存在的“只读模拟边界只能在前端/后端快照中看到，统一 fact view 不可审计”的缺口：`paper_trading_signal.extra` 已经携带 `advisoryOnly`，后端 `PaperTradingSnapshot` 也有 `advisoryOnly=true`，但 `ads_decision_trace_event` / `ads_decision_quality_fact` 之前没有把该边界标准化出来。
- `ads_decision_trace_event` 新增 `advisory_only`。事件显式携带 `advisoryOnly` 时使用该值；旧的 `paper_trading_signal` 事件没有显式字段时，按 P2/P4 “Paper Trading 永远只模拟、不接真实下单”的约定默认视为只读模拟。
- `ads_decision_quality_fact` 同步按建议级 trace 聚合 `advisory_only`：只有存在建议事件且该 trace 下所有建议事件都保持 advisory-only 时，fact 才为 true；未来若有事件显式传入 `advisoryOnly=false`，该 trace 会在 fact 层暴露出来。
- `ReleaseGateService` 将 `advisory_only` 纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境缺少只读边界审计字段时仍被误判为可上线。
- `crypto-api-service/API.md` 补充 `/api/cognition/kpi` 的事件契约：`paper_trading_signal.extra.advisoryOnly` 表示只读模拟路径，统一 trace/fact read model 暴露 `advisory_only` 用于审计该建议级 trace 是否仍保持只读模拟边界。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不改模拟盘撮合。价值在于把“不会下单、不会改参数、不会触碰资金”的边界从行为约定推进到建议级质量事实入口和 ReleaseGate schema 门禁。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL 缺少 `advisory_only`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_advisory_only_trace_field_is_documented -q` 红灯，确认 `API.md` 未说明 `advisoryOnly` / `advisory_only` / 只读模拟。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 文档同步后回跑上述 API 文档契约，1 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，19 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- `advisory_only` 只证明建议 trace 没有声明越过只读模拟边界，不代表已经证明所有运行时路径都不可能产生副作用；真实下单/改参数/发消息的红线仍需要继续由代码扫描、工具注册表测试和 API 边界测试共同守住。
- 固定 horizon outcome、aligned return、MAE 与真实反馈统一对账仍未完成。

### 2026-06-21：P4-6 Paper Trading 累计快照样本上下文

已推进：

- 收口上一小节之后仍存在的“fact view 有收益/回撤/胜率，但缺样本解释上下文”的缺口：前端 `paper_trading_signal.extra` 已携带 `resultTotalTrades` 与 `resultFinalCapital`，但 `ads_decision_trace_event` / `ads_decision_quality_fact` 之前只暴露收益、最大回撤和胜率，后续复盘无法直接判断该累计快照是 0 笔交易、少量交易还是已有资金基准变化。
- `ads_decision_trace_event` 新增 `outcome_trade_count` 与 `outcome_final_capital`，分别从既有 `resultTotalTrades` 与 `resultFinalCapital` 抽取。
- `ads_decision_quality_fact` 同步按 `decision_trace_id` 聚合这两个字段，让建议级 fact view 可以直接承载模拟盘累计快照的样本量与资金上下文。
- `ReleaseGateService` 将 `outcome_trade_count` 与 `outcome_final_capital` 纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境 read model 缺少样本上下文字段时仍被误判为可上线。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不计算 fixed horizon outcome、不把累计快照伪装成真实成交。价值在于降低 P4-6 决策质量复盘中“只看收益率、不看交易样本和资金基准”的误读风险。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL 缺少 `outcome_trade_count` / `outcome_final_capital`。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，19 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- `outcome_trade_count` 与 `outcome_final_capital` 仍然来自 Paper Trading 累计快照，不代表真实成交数量或真实资金余额。
- 建议触发后的 fixed horizon return、aligned return、MAE 与用户反馈统一对账仍未完成。

### 2026-06-21：P4-6 Paper Trading 数据来源与新鲜度 Fact 上下文

已推进：

- 收口上一小节之后仍存在的“fact view 有模拟结果和样本上下文，但缺数据来源/新鲜度”的缺口：前端 `paper_trading_signal.extra` 已携带 `dataSource` 与 `dataFreshnessMs`，API 也强调实时喂数需要展示数据来源和数据新鲜度，但 `ads_decision_trace_event` / `ads_decision_quality_fact` 之前没有把这两个字段标准化出来。
- `ads_decision_trace_event` 新增 `data_source` 与 `data_freshness_ms`，分别从既有 `dataSource` 与 `dataFreshnessMs` 抽取。
- `ads_decision_quality_fact` 同步按 `decision_trace_id` 聚合这两个字段，让建议级 fact view 可以直接回答这次模拟盘建议来自实时 Kline、手动调试或其他来源，以及事件记录时的数据新鲜度。
- `ReleaseGateService` 将 `data_source` 与 `data_freshness_ms` 纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境 read model 缺少数据来源/新鲜度审计字段时仍被误判为可上线。
- `crypto-api-service/API.md` 补充 `/api/cognition/kpi` 的事件契约：`paper_trading_signal.extra.dataSource/dataFreshnessMs` 会映射到统一 trace/fact read model 的 `data_source/data_freshness_ms`，用于审计建议级 trace 的数据来源和数据新鲜度。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不计算 fixed horizon outcome。价值在于降低 P4-6 决策质量复盘中“只看模拟结果，不知道结果由什么数据源和多新数据驱动”的误读风险。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL 缺少 `data_source` / `data_freshness_ms`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_data_freshness_trace_fields_are_documented -q` 红灯，确认 `API.md` 未说明 `data_source` / `data_freshness_ms` read model 映射。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 文档同步后回跑上述 API 文档契约，1 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，20 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- `data_freshness_ms` 是事件记录时的来源新鲜度上下文，不代表后续 outcome 评估时行情路径的新鲜度。
- fixed horizon outcome、aligned return、MAE 与真实反馈统一对账仍未完成。

### 2026-06-21：P4-6 Paper Trading 触发 K 线 Fact 锚点

已推进：

- 收口上一小节之后仍存在的“fact view 有数据来源/新鲜度，但缺显式触发 Bar 时间”的缺口：前端 `paper_trading_signal.extra` 已携带 `lastBarTimestamp`，`decisionTriggerTimestamp` 也通常由它派生，但 `ads_decision_trace_event` / `ads_decision_quality_fact` 之前没有保留显式 Bar 锚点，后续复盘难以区分“真实触发 K 线时间”和 fallback 的客户端事件时间。
- `ads_decision_trace_event` 新增 `last_bar_ts_ms`，从既有 `lastBarTimestamp` 抽取。
- `ads_decision_quality_fact` 同步按 `decision_trace_id` 聚合 `last_bar_ts_ms`，让建议级 fact view 可以直接定位该模拟盘建议对应的触发 K 线或模拟 Bar。
- `ReleaseGateService` 将 `last_bar_ts_ms` 纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境 read model 缺少 Bar 级审计锚点时仍被误判为可上线。
- `crypto-api-service/API.md` 补充 `/api/cognition/kpi` 的事件契约：`paper_trading_signal.extra.lastBarTimestamp` 会映射到统一 trace/fact read model 的 `last_bar_ts_ms`，用于审计建议级 trace 对应的触发 K 线或模拟 Bar。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不计算 fixed horizon outcome。价值在于把建议级质量事实从“有触发时间”推进到“有明确 Bar 级触发锚点”，减少后续 replay/outcome 对账时的时间口径歧义。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL 缺少 `last_bar_ts_ms`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_last_bar_trace_field_is_documented -q` 红灯，确认 `API.md` 未说明 `last_bar_ts_ms` read model 映射。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 文档同步后回跑上述 API 文档契约，1 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，21 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- `last_bar_ts_ms` 只是建议事件自身的触发 Bar 锚点，不代表已经完成该 Bar 之后固定 horizon 行情路径回放。
- fixed horizon return、aligned return、MAE 与用户反馈统一对账仍未完成。

### 2026-06-21：P4-6 建议级 Fact View 聚合确定性治理

已推进：

- 收口 `ads_decision_quality_fact` 首版 read model 中的确定性风险：此前 `decision_source`、`symbol`、`feedback_action`、outcome 数值和 Paper Trading 上下文字段大量使用 `any/anyIf` 聚合；在 ClickHouse 中这类聚合不表达“最新事件”，同一 `decision_trace_id` 下如果后续出现多次反馈、更新后的累计快照或补充 outcome 事件，fact view 可能抽到任意一条非空值。
- `ads_decision_quality_fact` 将建议来源、交易对、告警 ID、反馈动作、outcome mode / risk metric / provenance、模拟账户、feed mode、数据来源/新鲜度、触发 Bar、信号、策略、周期和累计 snapshot outcome 字段统一改为 `argMaxIf(..., event_time, 条件)`。
- 计数类字段仍保留 `countIf`，first/last event time 仍保留 `min/max`，`advisory_only` 仍按建议事件集合判断；本次只修正“事实值取哪一条事件”的确定性问题。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增列、不新增交易执行，也不声称已完成 fixed horizon outcome。价值在于让一行建议级 fact 更接近“当前最新可审计事实”，而不是 ClickHouse 执行计划下的任意非空样本。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，确认失败于 DDL 中仍是 `any/anyIf` 聚合。
- 实现后回跑同一命令，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，21 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- `argMaxIf(..., event_time, ...)` 解决的是同一 trace 下最新非空事实值选择，不解决同 timestamp 多事件的稳定排序；若后续出现同毫秒多 outcome 更新，应增加事件序列或 ingestion offset 作为 tie-breaker。
- fixed horizon return、aligned return、MAE 与真实反馈统一对账仍未完成。

### 2026-06-21：P4-6 Fixed-Horizon Outcome Fact 承载面

已推进：

- 收口上一小节之后仍存在的“统一 fact view 只有累计快照结果，没有固定 horizon outcome 承载字段”的缺口：项目已经有 `FixedHorizonOutcomeCalculator` 和模型信号 `ads_signal_outcome_eval_1m` 的 MAE 事实列，但 `ads_decision_trace_event` / `ads_decision_quality_fact` 还不能承载建议级 fixed-horizon 结果字段，后续即使有事件写入也只能回原始 JSON 查询。
- `ads_decision_trace_event` 新增 fixed-horizon outcome 字段：`outcome_horizon_minutes`、`outcome_return_bps`、`outcome_aligned_return_bps`、`outcome_max_adverse_excursion_bps`、`outcome_label`、`outcome_evaluated_at_ms`，分别从 `extra.outcomeHorizonMinutes/outcomeReturnBps/outcomeAlignedReturnBps/outcomeMaxAdverseExcursionBps/outcomeLabel/outcomeEvaluatedAt` 抽取。
- 当事件携带 fixed-horizon outcome 字段但未显式给出 `outcomeMode` 时，read model 将 `outcome_mode` 标准化为 `FIXED_HORIZON`；当携带 `outcomeMaxAdverseExcursionBps` 且未显式给出 `riskMetricType` 时，`risk_metric_type` 标准化为 `MAX_ADVERSE_EXCURSION`。
- `ads_decision_quality_fact` 同步按 `decision_trace_id` 聚合这些 fixed-horizon 字段，并沿用上一小节的 `argMaxIf(..., event_time, ...)` 最新非空事实选择策略。
- `ReleaseGateService` 将这些字段纳入 `ads_decision_trace_event` 与 `ads_decision_quality_fact` 的 canonical schema 必备项，避免生产环境 read model 缺少 fixed-horizon 承载面时仍被误判为可上线。
- `crypto-api-service/API.md` 补充 `/api/cognition/kpi` 事件语义：这些字段只是统一 trace/fact read model 的固定窗口 outcome 承载契约，不代表当前模拟盘 KPI 已自动完成 fixed-horizon 计算。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增交易执行、不新增调度计算，也不把累计快照伪装成 fixed-horizon outcome。价值在于先让统一建议级事实表具备稳定承载面，后续再把实际计算出的 fixed horizon return、aligned return、MAE 与反馈对账接入同一 `decision_trace_id`。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，2 个测试失败，确认 DDL / ReleaseGate 缺少 fixed-horizon outcome 字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_fixed_horizon_trace_outcome_fields_are_documented -q` 红灯，确认 `API.md` 未说明 fixed-horizon outcome 字段与边界。
- 实现后回跑上述 Python 架构契约，2 个测试通过。
- 文档同步后回跑上述 API 文档契约，1 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。

剩余：

- 当前只是 read model 承载面：还没有把 Paper Trading 建议触发后的 K 线窗口实际回放并写出 `outcomeReturnBps/outcomeAlignedReturnBps/outcomeMaxAdverseExcursionBps`。
- 模型信号 outcome、Paper Trading outcome、告警/Agent 人工反馈仍需要进一步按 `decision_trace_id` 合并为真正的建议级质量闭环。

### 2026-06-21：P4-6 Fact View 最新事实 Tie-Breaker

已推进：

- 收口上一小节之后仍存在的“同一毫秒多事件可能让 `argMaxIf(..., event_time, ...)` 打平”的确定性风险：建议级 fact view 已经不再用 `any/anyIf` 任意取值，但如果同一个 `decision_trace_id` 下有多条事件拥有相同 `event_time`，仅按 `event_time` 仍可能无法稳定表达“较新的事实”。
- `ads_decision_quality_fact` 的所有最新非空事实字段统一改为 `argMaxIf(value, tuple(event_time, decision_trigger_ts_ms), condition)`。在同一事件时间下，进一步使用建议触发时间锚点参与排序，降低同毫秒多事件抽到旧值或任意值的概率。
- 计数类字段、first/last event time 与 `advisory_only` 集合判断不变；本切片只收紧事实值选择的排序键。
- 该治理不新增公开 API、不改 OpenAPI baseline、不新增列、不计算新的金融结果、不新增交易执行。价值在于让建议级 fact view 的“最新事实”选择更可解释、更接近可审计回放，而不是只依赖单一事件时间戳。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q` 红灯，确认 DDL 中还没有 `tuple(event_time, decision_trigger_ts_ms)`。
- 实现后回跑同一命令，1 个测试通过。

剩余：

- `tuple(event_time, decision_trigger_ts_ms)` 仍不是全局严格序列号；如果未来出现同一 `decision_trace_id`、同一 `event_time`、同一 `decision_trigger_ts_ms` 的多次更新，仍应引入 ingestion offset、event id 或 sequence 作为最终 tie-breaker。
- Paper Trading fixed-horizon outcome 实际回放写入仍未完成。

### 2026-06-21：P4-6 Paper Trading 1m Fixed-Horizon Outcome Read Model

已推进：

- 收口上一小节留下的“只有 fixed-horizon 字段承载面、没有实际回放来源”的缺口：Paper Trading 的 `paper_trading_signal` 已具备 `decisionTraceId`、`lastBarTimestamp`、`symbol`、`signal`、`timeframe` 等锚点，ClickHouse 已有 `dws_kline_1m`，但统一建议级质量链路还没有从真实 K 线窗口回放出固定 horizon outcome。
- 新增只读 view `ads_paper_trading_fixed_horizon_outcome_1m`，从 `ads_decision_trace_event` 中筛选 Paper Trading 建议事件，按 `last_bar_ts_ms` join 触发 K 线和下一根 1m K 线，计算 1 分钟 `return_bps`、`aligned_return_bps`、`max_adverse_excursion_bps` 与 `outcome_label`。
- outcome 语义明确为 `FIXED_HORIZON`，风险口径为 `MAX_ADVERSE_EXCURSION`，`outcome_provenance` 标记为 `DERIVED`，表示结果来自既有 K 线事实的只读回放，不是实盘成交，也不触发交易、改参数、发消息或资金动作。
- `ReleaseGateService` 将该 view 纳入 canonical schema 必备项，避免生产环境缺少 Paper Trading fixed-horizon 回放入口时仍被误判为可上线。
- 该治理不新增公开 API、不改 OpenAPI baseline、不写入 KPI、不改模拟盘撮合、不改变 Agent 只读边界。价值在于把 Paper Trading 从“只有累计快照结果”推进到“至少有一个可回放的固定窗口 outcome read model”。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_paper_trading_fixed_horizon_outcome_view_replays_one_minute_klines -q` 红灯，确认 DDL 缺少 `ads_paper_trading_fixed_horizon_outcome_1m`。
- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 ReleaseGate health path 缺少新 view schema 对齐。
- 实现后回跑上述 Python 架构契约，1 个测试通过。
- 实现后回跑上述 Java ReleaseGate 目标测试，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，23 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- 该 view 当前只覆盖 1m horizon 且只读，不物化、不汇回 `/api/cognition/kpi`，也不把结果写回原始 KPI 事件。
- 1m outcome label 暂用零阈值方向命中口径；如果要与模型 outcome 的中性阈值完全一致，应把阈值作为配置或字段显式纳入。
- 告警、Agent、模型信号与 Paper Trading 的最终统一质量看板和用户反馈对账仍未完成。

### 2026-06-21：P4-6 Paper Trading Fixed-Horizon KPI 可见化

已推进：

- 收口上一小节留下的“1m fixed-horizon outcome read model 已存在，但还没有汇回质量指标入口”的缺口：`ads_paper_trading_fixed_horizon_outcome_1m` 如果只能被人工查 SQL，产品仍无法回答“当前模拟盘建议有多少条已经完成固定窗口回放，命中率、方向对齐收益和 MAE 是多少”。
- `/api/cognition/kpi` 新增 Paper Trading fixed-horizon 只读回放聚合字段：`paperTradingFixedHorizonOutcomeCount`、`paperTradingFixedHorizonHitRate`、`paperTradingFixedHorizonAvgReturnBps`、`paperTradingFixedHorizonAvgAlignedReturnBps`、`paperTradingFixedHorizonAvgMaeBps`、`paperTradingFixedHorizonOutcomeMode=FIXED_HORIZON`、`paperTradingFixedHorizonRiskMetricType=MAX_ADVERSE_EXCURSION`。
- 聚合 SQL 只读查询 `ads_paper_trading_fixed_horizon_outcome_1m`，并复用既有 Paper Trading KPI scope：`symbol`、`feed_mode`、`signal_source`、`strategy_type`、`timeframe`、`account_id`。这样分析页按交易对/周期查看时，不会把其他模拟盘样本混入当前质量视图。
- 累计快照 KPI 与 fixed-horizon KPI 拆开降级：`cog_kpi_event` 读取失败时不会清空反馈 KPI；fixed-horizon view 读取失败时只把 fixed-horizon 指标降级为 0，不影响已有累计快照指标。
- 前端 `ModelOutcomePanel` 的“模拟盘信号”质量卡展示 fixed-horizon 样本数、命中率、1m 平均收益、方向对齐收益和 MAE，使用户能直接区分“累计账户快照”和“固定窗口 K 线回放”。
- OpenAPI cognition baseline 与 `API.md` 同步新增字段和语义边界；该治理不新增端点、不写 KPI 事件、不物化 view、不新增交易执行、不改变模拟盘撮合，也不把 fixed-horizon 结果伪装成真实成交。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 fixed-horizon KPI 字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` / cognition baseline 尚未说明这些字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js` 红灯，确认前端质量卡没有展示 fixed-horizon 指标。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope,CognitionControllerTest#shouldKeepFeedbackKpiWhenAgentEventQueryFails,OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues -Dsurefire.failIfNoSpecifiedTests=false test`，4 个测试通过。
- 实现后回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，3 个前端测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并只刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_kpi_semantic_modes_are_documented_in_cognition_baseline tests/test_api_docs_contract.py::test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline -q`，2 个契约测试通过。

剩余：

- fixed-horizon KPI 当前只覆盖 1m read model，不覆盖 5m/15m/30m 等 horizon，也没有配置中性阈值。
- 该 KPI 仍是聚合可见化，不会把结果写回原始 KPI 事件，也不会形成每条建议的持久化物化事实。
- 告警、Agent、模型信号与 Paper Trading 的统一建议级质量看板、人工反馈对账和长期样本治理仍未完成。

### 2026-06-21：P4-6 统一建议级 Fact 闭环覆盖率

已推进：

- 收口上一小节留下的“统一建议级质量看板仍未完成”的一个真实缺口：`ads_decision_quality_fact` 已经把 Agent Chat、Paper Trading、告警 Why 的事件聚合到同一 `decisionTraceId`，但 `/api/cognition/kpi` 与前端还无法回答“这些建议级 trace 中，有多少真正闭合到了反馈、证据交互或 outcome 锚点”。
- `/api/cognition/kpi` 新增只读聚合字段：`decisionQualityFactCount`、`decisionQualitySuggestionCount`、`decisionQualityFeedbackLinkedCount`、`decisionQualityOutcomeLinkedCount`、`decisionQualityEvidenceLinkedCount`、`decisionQualityFeedbackLinkedRate`、`decisionQualityOutcomeLinkedRate`、`decisionQualityEvidenceLinkedRate`。
- 聚合 SQL 只读查询 `ads_decision_quality_fact`，以 `has_suggestion` 的 fact 数作为闭环分母，分别统计 `has_feedback`、`has_outcome`、`has_evidence_interaction` 的闭合率。这样不会把只有浏览/反馈但没有建议事件的历史 trace 误计入建议闭环分母。
- 该 fact view 查询与反馈、Agent、Paper Trading 查询分开降级；如果 `ads_decision_quality_fact` 缺失或读取失败，只把这组统一闭环指标降级为 0，不清空已有告警反馈、Agent、模拟盘或 fixed-horizon KPI。
- 前端 `ModelOutcomePanel` 在“决策质量来源覆盖”中新增“建议级闭环”行，展示建议数/fact 数、反馈闭合率、Outcome 闭合率和证据交互闭合率。该行用于说明链路是否接上，不把它解读为收益质量或自动执行能力。
- `API.md` 与 cognition OpenAPI baseline 已同步这些字段和语义边界；该治理不新增端点、不新增交易执行、不改变 Agent 只建议边界、不改模拟盘撮合，也不把闭环覆盖率伪装成收益指标。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 `decisionQuality*` builder/getter。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` / cognition baseline 尚未说明 `ads_decision_quality_fact` KPI 字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端没有“建议级闭环”展示，分析页也未映射这些字段。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldKeepFeedbackKpiWhenAgentEventQueryFails,CognitionControllerTest#shouldReturnEmptyKpiOnException -Dsurefire.failIfNoSpecifiedTests=false test`，3 个测试通过。
- 实现后回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，3 个前端测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并只刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`，1 个契约测试通过。

剩余：

- 这组指标只衡量建议级 trace 是否闭合到反馈、证据交互或 outcome 锚点，不衡量 outcome 的正负收益、MAE 分布或反馈质量本身。
- 模型信号 outcome 目前仍在 `ads_signal_outcome_eval_1m` / `/api/analysis/model/outcomes` 链路中，尚未完全纳入同一 `ads_decision_quality_fact` 建议级口径。
- 告警、Agent、模型信号与 Paper Trading 的长期样本治理仍需要进一步做按来源、symbol、horizon、provenance 和时间窗口的可审计质量分层。

### 2026-06-21：P4-6 模型信号纳入统一建议级 Fact

已推进：

- 收口上一小节留下的“模型信号 outcome 仍在独立链路”的真实缺口：`ads_model_signal_1m` 和 `ads_signal_outcome_eval_1m` 已经支撑模型信号后验评估，但统一 `ads_decision_trace_event` / `ads_decision_quality_fact` 此前只覆盖 Agent Chat、告警 Why 与 Paper Trading，导致 `/api/cognition/kpi` 的建议级闭环覆盖率看不到模型信号这一类建议。
- `ads_decision_trace_event` 通过只读 `UNION ALL` 纳入模型信号链路：`ads_model_signal_1m` 映射为 `decision_source=MODEL_SIGNAL`、`event_type=model_signal`、`event_role=SUGGESTION`；`ads_signal_outcome_eval_1m` 映射为同一 deterministic `decision_trace_id` 下的 `event_type=model_signal_outcome`、`event_role=OUTCOME`。
- 模型信号 trace id 使用 `model:{symbol}:{timeframe}:{modelName}:{signalTs}`，让同一信号的建议事件与多个 horizon 的后验 outcome 可以归并到同一建议级 fact，而不会依赖前端埋点或新增写入路径。
- 模型 outcome 的 `horizon_minutes`、`return_bps`、`aligned_return_bps`、`max_adverse_excursion_bps`、`outcome` 与 `evaluated_at` 被映射到统一 fact 已有的 fixed-horizon outcome 字段；`outcome_mode=FIXED_HORIZON`、`risk_metric_type=MAX_ADVERSE_EXCURSION`、`outcome_provenance=DERIVED`，明确它来自既有后验事实的只读投影。
- `API.md` 同步说明 `ads_model_signal_1m` / `ads_signal_outcome_eval_1m` 会进入统一建议级闭环；该治理不新增公开端点、不改 OpenAPI schema、不写回 KPI 事件、不改变模型信号生成或后验评估调度，也不触发交易、改参数、发消息或资金动作。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events -q` 红灯，确认 `ads_decision_trace_event` 未使用 `UNION ALL` 纳入 `ads_model_signal_1m` / `ads_signal_outcome_eval_1m`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_model_signal_outcome_is_documented_in_decision_quality_fact_scope -q` 红灯，确认 `API.md` 未说明模型信号与模型 outcome 已进入统一建议级 fact scope。
- 实现后回跑上述架构契约测试，1 个测试通过。
- 文档同步后回跑上述 API 文档契约测试，1 个测试通过。
- 回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 个测试通过。

剩余：

- 模型信号现在能进入统一 fact 闭环，但 `/api/cognition/kpi` 当前只返回总体闭合率；后续如要做来源分层，需要在 KPI 层按 `decision_source=MODEL_SIGNAL / AGENT_CHAT / PAPER_TRADING / ALERT_WHY` 分组展示。
- 同一模型信号可能有多个 horizon outcome；当前 fact 用 `argMaxIf(..., tuple(event_time, decision_trigger_ts_ms), ...)` 选择最新非空 outcome 字段，适合总体闭合率，但不适合作为完整 horizon 分布分析。
- 如果后续要比较 1m/5m/30m 等 horizon 的长期质量，应新增按 horizon 分层的只读聚合，而不是把多个 horizon 压成一个“最新 outcome”。

### 2026-06-21：P4-6 MODEL_SIGNAL 来源闭合率可见化

已推进：

- 收口上一小节留下的“模型信号已进入统一 fact，但只能被总闭合率掩盖”的缺口：`ads_decision_quality_fact` 已经能把 `MODEL_SIGNAL` 建议与 outcome 聚合到同一建议级 trace，但 `/api/cognition/kpi` 与前端此前只展示全链路总建议闭合率，无法回答“模型信号这一路自己的后验 outcome 覆盖是否接上”。
- `/api/cognition/kpi` 新增 `decisionQualityModelSignalSuggestionCount`、`decisionQualityModelSignalOutcomeLinkedCount` 与 `decisionQualityModelSignalOutcomeLinkedRate`，只读查询 `ads_decision_quality_fact`，以 `has_suggestion AND decision_source = 'MODEL_SIGNAL'` 为模型信号分母，以 `has_outcome` 为模型信号 outcome 闭合判断。
- 前端 `ModelOutcomePanel` 在“建议级闭环”行补充 `MODEL_SIGNAL Outcome` 脚注，让用户同时看到总体 outcome 闭合率和模型信号来源闭合率，避免模型信号质量被 Agent、告警或模拟盘样本稀释。
- `API.md` 与 cognition OpenAPI baseline 同步新增字段和语义边界；该治理不新增公开端点、不写 KPI 事件、不改变模型信号生成/后验调度、不触发交易、改参数、发消息或资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少 `decisionQualityModelSignal*` builder/getter。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` / cognition baseline 未说明 `decision_source=MODEL_SIGNAL` 的来源分层字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端“建议级闭环”卡没有展示 `MODEL_SIGNAL Outcome`。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldKeepFeedbackKpiWhenAgentEventQueryFails,CognitionControllerTest#shouldReturnEmptyKpiOnException -Dsurefire.failIfNoSpecifiedTests=false test`，3 个测试通过。
- 实现后回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，3 个前端测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`，1 个契约测试通过。

剩余：

- 本轮只补 `MODEL_SIGNAL` 来源的 outcome 闭合率，没有一次性展开 `AGENT_CHAT`、`ALERT_WHY`、`PAPER_TRADING` 的完整来源矩阵；后续应在真实产品需要来源对比时再做分组视图，避免过早堆字段。
- 该指标仍只回答“是否闭合到 outcome 锚点”，不评价 outcome 的正负收益、MAE 分布或多 horizon 质量。
- 多 horizon 模型信号仍被统一 fact 压缩为最新非空 outcome 字段；长期质量分析需要单独按 horizon 聚合。

### 2026-06-21：P4-6 建议级质量来源分层结构化

已推进：

- 收口上一小节留下的“来源分层需要做，但不能继续按来源堆顶层字段”的治理缺口：如果继续给 `AGENT_CHAT`、`ALERT_WHY`、`PAPER_TRADING` 复制 `MODEL_SIGNAL` 那组三个字段，`/api/cognition/kpi` 会快速膨胀，前端也会变成硬编码来源矩阵。
- `/api/cognition/kpi` 新增结构化列表 `decisionQualitySourceBreakdown`。它按 `GROUP BY decision_source` 从 `ads_decision_quality_fact` 只读聚合，每行包含 `decisionSource`、`suggestionCount`、`feedbackLinkedCount`、`outcomeLinkedCount`、`evidenceLinkedCount`、`feedbackLinkedRate`、`outcomeLinkedRate` 与 `evidenceLinkedRate`。
- 原有总闭合率与上一节新增的 `decisionQualityModelSignal*` 顶层字段保留，保证兼容；后续新增来源对比时优先扩展 `decisionQualitySourceBreakdown`，不再继续为每个来源堆顶层字段。
- 前端 `ModelOutcomePanel` 在“建议级闭环”行补充“来源分层”脚注，动态展示各来源 outcome 闭合率，例如 `MODEL_SIGNAL 66.67% · 2 / 3`、`PAPER_TRADING 50.00% · 1 / 2`，让用户能同时看到总体闭合率和来源差异。
- `API.md` 与 cognition OpenAPI baseline 同步新增结构化 schema；该治理不新增公开端点、不写 KPI 事件、不改变任何下游执行路径，也不触发交易、改参数、发消息或资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认缺少 `DecisionQualitySourceKpi` 与 `decisionQualitySourceBreakdown` 承载面。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` / cognition baseline 未说明结构化来源分层。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示“来源分层”，分析页也未映射该数组。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 实现后回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，3 个前端测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`，1 个契约测试通过。

剩余：

- `decisionQualitySourceBreakdown` 仍只衡量闭合覆盖，不评价收益方向、MAE、人工反馈质量或来源样本可信度。
- 当前来源分层未加入 symbol、horizon、provenance 与时间窗口维度；如果用于生产运营对比，应继续做带过滤条件的来源趋势或分层查询，而不是只看全量累计。
- 顶层 `decisionQualityModelSignal*` 字段为兼容和快捷展示保留；后续如果前端完全切到结构化来源列表，可以再评估是否淡化这些来源专用字段。

### 2026-06-21：P4-6 来源分层 Outcome 质量摘要

已推进：

- 收口上一小节留下的“来源分层只看闭合覆盖，不看 outcome 质量”的真实缺口：`decisionQualitySourceBreakdown` 已能回答各来源是否闭合到 outcome，但无法回答已闭合样本的命中率、方向对齐收益和 MAE。
- `/api/cognition/kpi` 的 `decisionQualitySourceBreakdown` 每行新增 `outcomeHitRate`、`avgOutcomeAlignedReturnBps` 与 `avgOutcomeMaeBps`，继续通过 `GROUP BY decision_source` 只读聚合 `ads_decision_quality_fact`。
- 聚合口径保持来源结构化列表，不继续给 `AGENT_CHAT`、`ALERT_WHY`、`PAPER_TRADING` 追加来源专用顶层字段，避免 API schema 和前端硬编码继续膨胀。
- 前端 `ModelOutcomePanel` 的“来源分层”脚注同时展示覆盖率与 outcome 质量；没有 outcome 的来源明确显示“质量未闭合”，避免把 0% 误读为真实质量表现。
- `API.md` 与 cognition OpenAPI baseline 同步新增 schema 和语义边界：这些字段只是来源级只读质量摘要，不代表真实收益承诺，也不会触发自动交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `DecisionQualitySourceKpi` 缺少 outcome 质量字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端来源分层仍只展示闭合覆盖。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 OpenAPI baseline 缺少新字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端测试，3 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前仍是全量累计来源摘要，未按 symbol、horizon、provenance 或时间窗口分层；生产运营对比需要后续在真实使用场景下补过滤/趋势口径。
- 来源级 `avgOutcomeAlignedReturnBps` 与 `avgOutcomeMaeBps` 来自统一 fact 当前最新 outcome 字段，不适合解释多 horizon 分布；多 horizon 长期质量应新增按 horizon 的只读聚合。
- 人工反馈质量仍主要在 Agent Chat/告警反馈独立口径中展示，尚未与来源级 outcome 质量合成一个“综合评分”。

### 2026-06-21：P4-6 来源级 Outcome Provenance 暴露

已推进：

- 收口上一小节留下的“来源级 outcome 质量摘要缺少 provenance 可信度层”的真实缺口：来源分层已经展示命中率、方向对齐收益与 MAE，但如果不同时暴露 OBSERVED / DERIVED / SYNTHETIC 构成，用户仍可能把派生结果或模拟结果误读为同等可信的真实观测。
- `/api/cognition/kpi` 的 `decisionQualitySourceBreakdown` 每行新增 `observedOutcomeCount`、`derivedOutcomeCount`、`syntheticOutcomeCount` 与 `syntheticOutcomeRate`，继续按 `GROUP BY decision_source` 只读聚合 `ads_decision_quality_fact`。
- 聚合口径使用 `outcome_provenance` 区分 OBSERVED、DERIVED、SYNTHETIC；`syntheticOutcomeRate` 以该来源已闭合 outcome 数为分母，专门暴露来源级 SYNTHETIC outcome 暴露率。
- 前端 `ModelOutcomePanel` 的来源分层脚注在展示覆盖率、命中率、方向收益和 MAE 后，继续展示 `OBS/DER/SYN` 计数与 `Synthetic` 暴露率；无 outcome 的来源仍显示“质量未闭合”。
- `API.md` 与 cognition OpenAPI baseline 同步新增 schema 和语义边界；该治理不新增公开端点、不写 KPI 事件、不改变 Agent/模拟盘只读边界，也不触发自动交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `DecisionQualitySourceKpi` 缺少来源级 outcome provenance 字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端来源分层没有展示 `OBS/DER/SYN` 与 Synthetic 暴露率。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 OpenAPI baseline 缺少新字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端测试，3 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前 provenance 暴露仍是全量累计来源摘要，尚未支持按 symbol、horizon、时间窗口或 `outcome_provenance` 过滤/趋势分析。
- `SYNTHETIC` 暴露率只说明 outcome 来源可信层级，不自动判定该来源质量好坏；真实运营时仍需结合样本量、收益分布、MAE 与反馈质量共同判断。
- 如果后续把来源级质量用于 ReleaseGate 或运营门禁，应先定义阈值、窗口和最小样本量，不能直接用全量累计比例做上线判断。

### 2026-06-21：P4-6 建议级质量 Symbol 范围贯穿

已推进：

- 收口上一小节留下的“来源/provenance 仍是全量累计摘要”的真实缺口之一：`/api/cognition/kpi` 已经接收 `symbol`，分析页也默认传入当前交易对，但此前 `ads_decision_quality_fact` 总体闭合率与 `decisionQualitySourceBreakdown` 仍按全局聚合，导致用户在 BTC-USDT 页面看到的建议级质量可能混入其他交易对样本。
- `CognitionController` 复用既有 `normalizeKpiSymbol` 白名单，把规范化后的 `symbol` 同时应用到 `ads_decision_quality_fact` 总体 KPI SQL 与 `GROUP BY decision_source` 来源分层 SQL；非法或空 symbol 仍按 `ALL` 未过滤处理。
- `/api/cognition/kpi` 响应新增 `decisionQualityScopeSymbol`，明确服务端实际应用到建议级 read model 的交易对范围；前端 `ModelOutcomePanel` 在“建议级闭环”行展示 `建议级范围 BTC-USDT` 或 `建议级范围 全部交易对`，避免范围不可见。
- `API.md` 与 cognition OpenAPI baseline 同步更新：`symbol` 现在过滤建议级 read model 总体/来源分层与模拟盘质量指标，但不改变告警反馈和 Agent Chat KPI 口径；该治理不新增端点、不写 KPI 事件、不改变 Agent/模拟盘只读边界，也不触发自动交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `ads_decision_quality_fact` 查询未包含 `symbol = 'BTC-USDT'`。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示 `建议级范围 BTC-USDT`，且 Analysis 视图未把 `decisionQualityScopeSymbol` 传入 outcome panel。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` 与 cognition baseline 未覆盖 `decisionQualityScopeSymbol`。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端测试，3 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 本轮只把建议级 read model 的 symbol 范围贯穿到累计 KPI；尚未支持按 horizon、时间窗口或 `outcome_provenance` 做过滤/趋势分析。
- 告警反馈与 Agent Chat KPI 仍保持全局口径，这是当前 API 文档明确的边界；如果未来要按 symbol 过滤，需要先保证事件表中的 symbol 质量与历史兼容策略。
- 该范围过滤提高了当前交易对页面的可信度，但仍不能替代样本量门槛、窗口化统计和 ReleaseGate 阈值治理。

### 2026-06-21：P4-6 建议级质量 Outcome Horizon 范围贯穿

已推进：

- 收口上一小节留下的“来源/provenance 仍未按 horizon 分层”的真实缺口：模型信号、模拟盘和统一建议级 fact 已经携带 `outcome_horizon_minutes`，但 `/api/cognition/kpi` 此前只能返回跨 horizon 压缩后的 outcome 闭合率、命中率、方向收益、MAE 与 provenance 构成，用户在 1m/5m/30m 分析上下文中容易把不同固定窗口结果混读。
- `/api/cognition/kpi` 新增可选查询参数 `decisionQualityOutcomeHorizonMinutes`，服务端只接受 1..10080 分钟的正整数；非法、空值或越界值按未过滤处理，并通过响应字段 `decisionQualityScopeOutcomeHorizonMinutes=ALL` 暴露实际口径。
- `CognitionController` 将该 horizon 范围只应用到 `ads_decision_quality_fact` 中 outcome 相关字段：总体 outcome 闭合数/率、`MODEL_SIGNAL` outcome 闭合数/率、来源分层 outcome 闭合、命中率、方向对齐收益、MAE 与 OBSERVED/DERIVED/SYNTHETIC provenance 统计。建议分母、反馈闭合、证据交互闭合保持原建议级分母，避免把尚未闭合到该 horizon 的建议从质量分母中隐藏。
- 前端分析页把当前模型分析周期映射为分钟数并传给 `/api/cognition/kpi`；`ModelOutcomePanel` 在“建议级闭环”行展示 `建议级范围 BTC-USDT / 30m` 或 `建议级范围 全部交易对 / 全部窗口`，让用户能看到当前质量指标是否已经限定到固定 outcome 窗口。
- `API.md` 与 cognition OpenAPI baseline 同步新增请求参数和响应字段；该治理不新增端点、不写 KPI 事件、不改变 Agent/模拟盘只读边界，也不触发自动交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `getKpiReport` 尚不接收 `decisionQualityOutcomeHorizonMinutes`，响应也缺少 `decisionQualityScopeOutcomeHorizonMinutes`。
- 按 TDD 先跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未传 `decisionQualityOutcomeHorizonMinutes`，也未展示 `建议级范围 BTC-USDT / 30m`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` 与 cognition baseline 未覆盖 horizon 参数和响应范围字段。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test`，1 个测试通过。
- 实现后回跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，3 个前端测试文件通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`，1 个契约测试通过。

剩余：

- 当前 horizon 范围仍是单窗口过滤，不是多 horizon 对比视图；如果要比较 1m/5m/30m 长期质量，应新增只读分组/趋势聚合，而不是把多个窗口压成一个最新 outcome。
- 该过滤依赖 `ads_decision_quality_fact.outcome_horizon_minutes` 的当前投影结果；没有 outcome 或尚未闭合到该 horizon 的建议仍留在建议分母中，这是刻意保持分母诚实，不是缺失。
- 仍未支持按时间窗口、最小样本量或 `outcome_provenance` 做 ReleaseGate/运营阈值治理；后续若用于生产门禁，必须先定义窗口、阈值和最小样本口径。

### 2026-06-21：P4-6 建议级质量最近时间窗口贯穿

已推进：

- 收口上一小节留下的“建议级质量仍是全量累计”的真实缺口：symbol 与 horizon 已经能限定范围，但如果不限定时间窗口，历史样本会稀释近期模型、Agent、告警或模拟盘质量变化，生产判断容易被旧样本掩盖。
- `/api/cognition/kpi` 新增可选查询参数 `decisionQualityLookbackHours`，服务端只接受 1..8760 小时的正整数；非法、空值或越界值按未过滤处理，并通过响应字段 `decisionQualityScopeLookbackHours=ALL` 暴露实际口径。
- `CognitionController` 将 lookback 范围应用到 `ads_decision_quality_fact.decision_trigger_ts_ms`，即只过滤统一建议级 read model 的 fact 行；告警反馈 KPI、Agent Chat KPI 与模拟盘累计 KPI 保持原口径，不被该参数隐式改变。
- 分析页默认把建议级质量限定为最近 72h，并继续传入当前交易对与当前模型周期对应的 outcome horizon；`ModelOutcomePanel` 在“建议级闭环”行展示 `建议级范围 BTC-USDT / 30m / 72h`，让用户看到当前质量指标的交易对、固定窗口和最近时间范围。
- `API.md` 与 cognition OpenAPI baseline 同步新增请求参数和响应字段；该治理不新增端点、不写 KPI 事件、不改变 Agent/模拟盘只读边界，也不触发自动交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `getKpiReport` 尚不接收 `decisionQualityLookbackHours`，响应也缺少 `decisionQualityScopeLookbackHours`。
- 按 TDD 先跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未传 `decisionQualityLookbackHours`，也未展示 `建议级范围 BTC-USDT / 30m / 72h`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` 与 cognition baseline 未覆盖 lookback 参数和响应范围字段。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test`，2 个测试通过。
- 实现后回跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js`，3 个前端测试文件、8 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`，1 个契约测试通过。

剩余：

- 当前 lookback 是分析页默认 72h 与 API 可选参数，不是用户可配置的完整时间范围控件；如果要给运营使用，应补 UI 控制、默认值说明和空样本状态。
- 该时间窗口过滤基于 `decision_trigger_ts_ms`，适合“最近触发的建议质量”；如果要分析“最近完成 outcome 的建议”，需要另建以 `outcome_evaluated_at_ms` 为准的只读视角。
- 仍未定义最小样本量、SYNTHETIC 上限、收益/MAE 阈值等 ReleaseGate 或运营门禁规则；下一步应先做只读阈值说明和状态分级，不能直接把 72h 累计指标当生产门禁。

### 2026-06-21：P4-6 建议级质量只读状态分级

已推进：

- 收口上一小节留下的“72h 指标不能直接当生产门禁”的真实缺口：当前建议级质量已经能按 symbol、horizon 与 lookback 过滤，但 UI 仍可能把小样本或高 SYNTHETIC outcome 暴露误读为生产可用质量。
- `/api/cognition/kpi` 新增只读解释字段：`decisionQualityReadinessStatus`、`decisionQualityReadinessReason`、`decisionQualityMinSuggestionCount`、`decisionQualityMaxSyntheticOutcomeRate` 与 `decisionQualitySyntheticOutcomeRate`。
- 状态规则固定在服务端且只用于解释：建议样本数低于 30 时为 `INSUFFICIENT_SAMPLE`；建议样本足够但 outcome 样本为 0 时为 `NO_OUTCOME`；SYNTHETIC outcome 比例超过 20% 时为 `HIGH_SYNTHETIC`；其余为 `READY`。该顺序避免小样本阶段被其它指标误导。
- `CognitionController` 在原 `ads_decision_quality_fact` 只读聚合中增加总体 SYNTHETIC outcome 比例，不新增写入路径，不新增交易执行，不改 Agent/模拟盘只读边界。
- 前端 `ModelOutcomePanel` 在“建议级闭环”脚注展示“只读状态 样本不足 / 可审查 / 结果缺失 / 合成偏高”、样本阈值、Synthetic 上限与当前 Synthetic outcome 比例，明确它是可解释状态而不是发布门禁。
- `API.md` 与 cognition OpenAPI baseline 同步新增字段和语义边界；该治理不阻断发布、不改配置、不触发告警发送或任何资金动作。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 尚缺只读状态字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示“只读状态 样本不足 · 样本阈值 30 · Synthetic 上限 20.00% · 当前 50.00%”，分析页也未映射这些字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` 与 cognition baseline 未覆盖 readiness 字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前状态分级仍是只读解释，不是 ReleaseGate 或运营门禁；如果要升级为门禁，需要补窗口、最小样本、SYNTHETIC 上限、收益/MAE 阈值、豁免机制和审计记录。
- 阈值当前固定为 30 条建议样本与 20% SYNTHETIC outcome 上限，适合先防误读；不同来源或交易对是否需要不同阈值，仍需要真实样本分布验证。
- 该状态只看总体建议级 fact，不替代来源级趋势、horizon 分布、收益/MAE 分位数或人工反馈质量分析。

### 2026-06-21：P4-6 来源级建议质量只读状态

已推进：

- 收口上一小节留下的“总体状态可能掩盖单一来源风险”的真实缺口：总体建议级 readiness 可以提示当前 symbol / horizon / lookback 范围的整体样本和 SYNTHETIC 暴露，但 `decisionQualitySourceBreakdown` 中某个来源仍可能样本不足、缺 outcome 或 SYNTHETIC 暴露偏高。
- `/api/cognition/kpi` 的 `decisionQualitySourceBreakdown` 每行新增只读解释字段：`readinessStatus`、`readinessReason`、`minSuggestionCount` 与 `maxSyntheticOutcomeRate`。
- 来源级状态沿用总体状态顺序：先判断建议样本是否低于 30，再判断 outcome 是否缺失，再判断 SYNTHETIC outcome 比例是否超过 20%，最后才标记 `READY`。这样避免小样本来源被其它指标提前误导。
- 前端 `ModelOutcomePanel` 在来源分层摘要中展示每个来源的“状态 样本不足 / 结果缺失 / 合成偏高 / 可审查”，让用户能在同一行看到来源级闭合率、收益/MAE、provenance 构成和 readiness。
- `API.md` 与 cognition OpenAPI baseline 已同步来源级字段和语义边界；该状态仍是解释性只读指标，不是来源级 ReleaseGate，不阻断发布、不改配置、不触发任何交易、通知或参数变更。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `DecisionQualitySourceKpi` 缺少来源级 readiness 字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认来源分层未展示来源级状态，分析页映射未透传字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 baseline item schema 缺少来源级 readiness 字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 来源级状态仍使用统一阈值，不代表不同来源已经拥有独立的生产阈值；后续如果要做来源级运营门禁，需要基于真实样本分布定义来源/交易对/周期差异化阈值和豁免机制。
- 当前只展示状态与静态阈值，尚未展示来源级趋势、样本分布、收益/MAE 分位数或人工反馈质量演化。

### 2026-06-21：P4-6 来源级 Outcome 分布摘要

已推进：

- 收口上一小节留下的“来源级只看均值可能掩盖尾部风险”的真实缺口：`decisionQualitySourceBreakdown` 已能展示命中率、平均方向对齐收益与平均 MAE，但均值会把收益左尾和极端不利波动抹平，用户难以判断某个来源是否只是少数大样本拉高了平均表现。
- `/api/cognition/kpi` 的 `decisionQualitySourceBreakdown` 每行新增只读分布字段：`p10OutcomeAlignedReturnBps`、`p50OutcomeAlignedReturnBps` 与 `p95OutcomeMaeBps`。
- `CognitionController` 继续只读聚合 `ads_decision_quality_fact`，用 `quantileExactIf(0.1/0.5/0.95)` 计算来源级方向对齐收益 P10/P50 与 MAE P95；无闭合 outcome 样本时返回 0，避免空样本误导为真实分布。
- 前端 `ModelOutcomePanel` 在来源分层摘要中展示“分布 P10/P50 对齐 … / … bps · P95 MAE … bps”，让来源级命中率、均值、尾部收益、尾部风险和 provenance 构成能在同一行复核。
- `API.md` 与 cognition OpenAPI baseline 已同步新增字段和语义边界；这些字段仍是只读质量摘要，不代表真实收益承诺，不写 KPI 事件，不阻断发布，也不触发交易、通知、参数变更或其它副作用。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `DecisionQualitySourceKpi` 缺少来源级分位数字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认来源分层未展示分布摘要，分析页映射未透传字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 OpenAPI baseline item schema 缺少分位数字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 分布摘要仍是当前 scope 的静态聚合，不是趋势图；如果要判断质量正在改善还是恶化，需要继续做来源级时间序列或对比窗口。
- 当前分布只覆盖已经闭合到 outcome 的样本；未闭合建议仍通过闭合率和 readiness 暴露，不应被分布字段误读为“缺失样本已被评估”。

### 2026-06-21：P4-6 来源级分布样本数暴露

已推进：

- 收口上一小节留下的“分位数缺少样本基数”的真实缺口：来源级 P10/P50/P95 已能暴露收益左尾和 MAE 尾部风险，但如果只有少量非空收益/MAE 样本，分位数本身容易被误读为高置信分布。
- `/api/cognition/kpi` 的 `decisionQualitySourceBreakdown` 每行新增 `outcomeReturnSampleCount` 与 `outcomeMaeSampleCount`，分别表示参与方向对齐收益均值/分位数、MAE 均值/分位数的非空样本数。
- `CognitionController` 继续只读聚合 `ads_decision_quality_fact`，通过 `countIf(... isNotNull(outcome_aligned_return_bps))` 与 `countIf(... isNotNull(outcome_max_adverse_excursion_bps))` 暴露分布样本数，不新增写入路径，不改变建议、反馈或 outcome 口径。
- 前端 `ModelOutcomePanel` 在来源分层摘要中展示“分布样本 收益 N / MAE N”，让用户能同时看到闭合样本数、分布样本数、分位数、provenance 与 readiness。
- `API.md` 与 cognition OpenAPI baseline 已同步字段和语义边界；这些字段仍是只读解释，不代表真实收益承诺，不触发交易、通知、参数变更或发布阻断。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `DecisionQualitySourceKpi` 缺少分布样本数字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认来源分层未展示分布样本数，分析页映射未透传字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 OpenAPI baseline item schema 缺少样本数字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 样本数只解释当前分布可信度，不替代来源级趋势或置信区间；下一步如果要判断变化方向，应做对比窗口或时间序列。
- 当前仍使用统一最小建议样本阈值，尚未根据来源、交易对、周期或市场 regime 建立差异化阈值。

### 2026-06-21：P4-6 来源级对比窗口闭合率

已推进：

- 收口上一小节留下的“来源级静态分布无法判断变化方向”的真实缺口：来源分层已经能展示当前 scope 的闭合率、收益/MAE 分布、样本数、provenance 与 readiness，但用户仍无法判断某个来源最近窗口相对上一等长窗口是在改善还是恶化。
- `/api/cognition/kpi` 的 `decisionQualitySourceBreakdown` 每行新增 `previousSuggestionCount`、`previousOutcomeLinkedCount`、`previousOutcomeLinkedRate` 与 `outcomeLinkedRateDelta`。
- 当请求传入 `decisionQualityLookbackHours` 时，来源分层查询会同时读取当前窗口和上一等长窗口；当前来源指标仍只按当前窗口计数，上一窗口只用于对比字段，避免上一窗口数据污染当前闭合率、收益分布或 readiness。
- 未传 `decisionQualityLookbackHours` 时，上一窗口字段返回 0，明确表示该请求没有趋势对比口径；这比把全量累计强行解释成趋势更诚实。
- 前端 `ModelOutcomePanel` 在来源分层中展示“上一窗 闭合率 / 样本”和“变化 pct”，让运营看到来源级 outcome 闭合能力是否在最近窗口改善或下滑。
- `API.md` 与 cognition OpenAPI baseline 已同步字段和语义边界；该治理仍是只读解释，不新增端点、不写 KPI 事件、不阻断发布，也不触发交易、通知、参数变更或其它副作用。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `DecisionQualitySourceKpi` 缺少上一窗口字段，且来源分层 SQL 尚未暴露上一窗口聚合。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端来源分层未展示“上一窗”和“变化”。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 cognition OpenAPI baseline 缺少新字段。
- 实现后回跑上述 Java 目标测试，2 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前对比窗口只比较 outcome 闭合率变化，不评价收益/MAE 分布是否同步改善；后续如要判断真实决策质量提升，应继续补收益、MAE、命中率的窗口对比或趋势序列。
- 对比窗口依赖 `decision_trigger_ts_ms` 和调用方传入的 lookback；它回答“最近触发建议的闭合变化”，不等同于“最近完成 outcome 的变化”。
- 变化量仍未进入 ReleaseGate 或生产门禁；如果未来要用于门禁，需要叠加最小样本、SYNTHETIC 上限、收益/MAE 阈值和审计豁免机制。

### 2026-06-21：P4-6 来源级 Outcome 质量对比窗口

已推进：

- 收口上一小节留下的“只比较闭合率，不评价结果质量是否同步改善”的真实缺口：来源级闭合率变高并不代表命中率、方向对齐收益或 MAE 变好；如果只看闭合率，运营会误把“更多 outcome 已闭合”当成“决策质量提升”。
- `/api/cognition/kpi` 的 `decisionQualitySourceBreakdown` 每行新增 `previousOutcomeHitRate`、`outcomeHitRateDelta`、`previousAvgOutcomeAlignedReturnBps`、`avgOutcomeAlignedReturnBpsDelta`、`previousAvgOutcomeMaeBps`、`avgOutcomeMaeBpsDelta`、`previousOutcomeReturnSampleCount` 与 `previousOutcomeMaeSampleCount`。
- 这些字段只在请求传入 `decisionQualityLookbackHours` 时表示上一等长窗口结果质量与当前窗口相对上一窗口的变化量；未传 lookback 时上一窗口条件为 false，字段返回 0，避免全量累计被误读为趋势。
- MAE 变化量定义为“当前平均 MAE - 上一窗口平均 MAE”，正数表示平均最大不利波动变大，负数表示平均不利波动下降；这让收益改善和风险改善可以分开审查。
- 前端 `ModelOutcomePanel` 在来源分层中展示上一窗命中率、命中变化、上一窗对齐收益、收益变化、上一窗 MAE、MAE 变化和上一窗收益/MAE 样本数，让闭合率、结果质量和样本可信度能在同一行复核。
- `API.md` 与 cognition OpenAPI baseline 已同步字段和语义边界；该治理仍是只读解释，不新增端点、不写 KPI 事件、不阻断发布，也不触发交易、通知、参数变更或其它副作用。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `DecisionQualitySourceKpi` 缺少上一窗口结果质量字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端来源分层未展示上一窗命中率、收益/MAE 变化和上一窗样本数。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 cognition OpenAPI baseline 缺少新字段。
- 实现后回跑上述 Java 目标测试，2 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前仍是来源级两窗口对比，不是完整时间序列；如果要识别持续恶化、短期噪声或 market regime 切换，需要补按时间 bucket 的趋势视图。
- 当前对比口径仍以 `decision_trigger_ts_ms` 为窗口边界；它适合“最近触发建议的质量变化”，不等同于“最近完成 outcome 的质量变化”。
- 这些指标只用于解释和审查，不能直接作为 ReleaseGate；升级为门禁前仍需最小样本、SYNTHETIC 上限、收益/MAE 阈值、置信区间与豁免审计。

### 2026-06-21：P4-6 建议级质量窗口锚点透明化

已推进：

- 收口上一小节留下的“窗口口径容易被误读”的真实缺口：`decisionQualityLookbackHours` 与来源级上一窗口对比都按
  `ads_decision_quality_fact.decision_trigger_ts_ms` 过滤，但接口和前端只显示 `72h`，用户容易误认为这是 outcome 完成时间窗口。
- `/api/cognition/kpi` 响应新增 `decisionQualityScopeWindowAnchor=DECISION_TRIGGER_TS_MS`，明确服务端实际应用的最近小时窗口锚点。
- `CognitionController` 在正常查询、异常降级和空 KPI 响应中都回传同一锚点；这只是只读口径说明，不改变 SQL 窗口、不新增写入路径、不触发交易、通知、参数变更或发布阻断。
- 前端 `useAnalysisWorkbench` 透传该字段，`ModelOutcomePanel` 将建议级范围展示为
  `建议级范围 BTC-USDT / 30m / 72h / 触发时间`，让交易对、horizon、lookback 与时间锚点在同一行可审查。
- `API.md` 与 cognition OpenAPI baseline 已同步字段和语义边界，明确 `DECISION_TRIGGER_TS_MS` 不是 outcome 完成时间。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,CognitionControllerTest#shouldFilterPaperTradingKpiByDecisionContextScope -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 DTO builder 和响应 getter 缺少 `decisionQualityScopeWindowAnchor`。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示 `/ 触发时间`，Analysis 视图未把窗口锚点透传到面板。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md`/OpenAPI baseline 尚未共同覆盖窗口锚点字段。
- 实现后回跑上述 Java 目标测试，2 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前只暴露窗口锚点，不新增 outcome 完成时间窗口视图；如果运营需要回答“最近完成 outcome 的质量变化”，应另建基于 `outcome_evaluated_at_ms` 的只读聚合或时间序列。
- 当前前端将 `DECISION_TRIGGER_TS_MS` 显示为“触发时间”；如果未来增加其它锚点，需要同步映射文案与 API 枚举/契约说明。

### 2026-06-21：P4-6 Outcome 评估完成度透明化

已推进：

- 收口上一小节留下的“只有触发时间窗口，不知道 outcome 是否真的完成评估”的真实缺口：`ads_decision_quality_fact`
  已有 `outcome_evaluated_at_ms`，但 `/api/cognition/kpi` 和前端没有暴露该时间字段的覆盖情况，用户只能看到 outcome 闭合率，却不知道这些 outcome 是否具备完成评估时间、完成到什么时候、平均滞后多久。
- `/api/cognition/kpi` 响应新增 `decisionQualityOutcomeEvaluatedCount`、
  `decisionQualityOutcomeEvaluationCoverageRate`、`decisionQualityAvgOutcomeEvaluationLagMs` 与
  `decisionQualityLatestOutcomeEvaluatedAtMs`。
- `CognitionController` 继续只读聚合 `ads_decision_quality_fact`，以当前 symbol / horizon / trigger lookback scope 下的已闭合 outcome 为分母，统计具备 `outcome_evaluated_at_ms` 的样本数、覆盖率、`outcome_evaluated_at_ms - decision_trigger_ts_ms` 平均滞后和最近完成评估时间。
- 前端 `useAnalysisWorkbench` 透传这些字段，`ModelOutcomePanel` 在“建议级闭环”中展示“评估完成 100.00% · 2 / 2 · 平均滞后 60.0s · 最新完成 ...”，让 outcome 闭合和完成时间可信度能一起审查。
- `API.md` 与 cognition OpenAPI baseline 已同步字段和语义边界；这些字段仍是只读透明度指标，不改变 `decisionQualityLookbackHours=DECISION_TRIGGER_TS_MS` 的窗口口径，不新增 outcome 完成时间筛选，不触发交易、通知、参数变更或发布阻断。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 DTO builder 和响应 getter 缺少 outcome 评估完成度字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示评估完成率、平均滞后和最近完成时间，Analysis 视图未透传这些字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md`/OpenAPI baseline 尚未共同覆盖 outcome 评估完成度字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前新增的是完成时间透明度，不是 outcome 完成时间窗口筛选；如果要回答“最近完成 outcome 的质量变化”，仍需要新增基于 `outcome_evaluated_at_ms` 的只读窗口或时间序列。
- 平均滞后只说明当前 scope 下已完成 outcome 的处理时延，不代表收益质量；必须继续和命中率、收益/MAE、样本数、provenance、SYNTHETIC 暴露率一起解释。
- 如果未来把完成时延纳入生产门禁，需要先定义窗口、样本阈值、允许滞后、异常时间戳处理和豁免审计，不能直接把平均滞后作为发布阻断条件。

### 2026-06-21：P4-6 Outcome 评估时序异常透明化

已推进：

- 收口上一小节留下的“完成时延可信度仍可能被脏时间戳污染”的真实缺口：`outcome_evaluated_at_ms`
  如果早于 `decision_trigger_ts_ms`，原平均滞后会被负数样本拉低，用户可能误判 outcome 评估链路更快、更稳定。
- `/api/cognition/kpi` 响应新增 `decisionQualityOutcomeEvaluationInvalidCount` 与
  `decisionQualityOutcomeEvaluationInvalidRate`，显式暴露完成评估时间早于触发时间的异常样本数和异常率。
- `CognitionController` 继续只读聚合 `ads_decision_quality_fact`；时序异常样本进入 invalid 计数/比例，平均滞后和最近完成时间只统计
  `outcome_evaluated_at_ms >= decision_trigger_ts_ms` 的非负时序样本，避免异常时间戳污染完成时延解释。
- 前端 `useAnalysisWorkbench` 透传新字段，`ModelOutcomePanel` 在“建议级闭环”中展示
  “时序异常 50.00% · 1 / 2”，让用户能同时看到完成覆盖率、异常率、平均滞后和最近完成时间。
- `API.md` 与 cognition OpenAPI baseline 已同步字段和语义边界；该治理只解释数据时序质量，不改变触发时间 lookback，
  不新增 outcome 完成时间筛选，不写 KPI 事件，不阻断发布，也不触发交易、通知、参数变更或其它副作用。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `CognitionKpiResponse` 缺少时序异常字段。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未展示“时序异常 50.00% · 1 / 2”，Analysis 视图未透传这些字段。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` 与 cognition baseline 未覆盖时序异常字段。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 实现后回跑上述前端目标测试，2 个测试文件、3 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前只暴露负滞后时序异常，不自动修复或丢弃底层事实；如果异常率升高，需要追溯事件写入端、模型 outcome 计算链路或 ETL 时间字段来源。
- 该字段仍不是 outcome completion time window；如果要回答“最近完成 outcome 的质量变化”，仍需要新增基于
  `outcome_evaluated_at_ms` 的只读窗口或时间序列。
- 时序异常率只解释完成时间字段质量，不直接代表收益质量、模型质量或发布可用性；仍需和样本数、命中率、收益/MAE、provenance 与 SYNTHETIC 暴露率联合判断。

### 2026-06-21：P4-6 Outcome 完成时间窗口锚点

已推进：

- 收口上一小节留下的“仍不能回答最近完成 outcome 的质量变化”的真实缺口：此前
  `decisionQualityLookbackHours` 固定按 `decision_trigger_ts_ms` 过滤，只能回答“最近触发的建议质量”，不能用同一 KPI 口径查看“最近完成评估的 outcome 质量”。
- `/api/cognition/kpi` 新增可选请求参数 `decisionQualityWindowAnchor`，默认仍为 `DECISION_TRIGGER_TS_MS`；显式传
  `OUTCOME_EVALUATED_AT_MS` 时，建议级 fact 总体聚合与来源级当前/上一窗口对比都改用
  `outcome_evaluated_at_ms` 过滤，并要求完成时间非空。
- `CognitionController` 的窗口 scope 现在统一封装触发时间窗口与完成时间窗口；上一等长窗口在完成时间锚点下也使用
  `outcome_evaluated_at_ms`，避免把“最近触发”和“最近完成”混在同一趋势解释里。
- 前端 `getKpiReport` 透传 `decisionQualityWindowAnchor`，分析页默认显式传 `DECISION_TRIGGER_TS_MS` 固定现有行为；
  `ModelOutcomePanel` 将 `OUTCOME_EVALUATED_AT_MS` 显示为“完成时间”，避免直接暴露枚举造成误读。
- `API.md` 与 cognition OpenAPI baseline 已同步新增请求参数；该治理只切换只读聚合窗口锚点，不新增写入、不改变 outcome 计算、不写 KPI 事件、不触发交易、通知、参数变更或 ReleaseGate 阻断。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldFilterDecisionQualityKpiByOutcomeEvaluationWindowAnchor -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 Java API 签名与 scope 尚不支持完成时间窗口锚点。
- 按 TDD 先跑 `npm run test:unit -- src/api/cognition.test.js src/components/ModelOutcomePanel.test.js src/views/Analysis.test.js` 红灯，确认前端未透传 `decisionQualityWindowAnchor`，面板未把 `OUTCOME_EVALUATED_AT_MS` 映射为“完成时间”，分析页默认调用也未显式固定触发时间锚点。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 `API.md` 与 OpenAPI baseline 未覆盖 `decisionQualityWindowAnchor`。
- 实现后回跑 Java 目标测试 `shouldFilterDecisionQualityKpiByOutcomeEvaluationWindowAnchor` 与 `shouldFilterPaperTradingKpiByDecisionContextScope`，2 个测试通过。
- 实现后回跑上述前端目标测试，3 个测试文件、8 个用例通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 当前完成的是同一 KPI 的窗口锚点切换，不是完整 outcome 完成时间序列；如果要观察质量连续恶化或恢复，仍需要按时间 bucket 的只读趋势视图。
- `OUTCOME_EVALUATED_AT_MS` 窗口会把分母限定为具备完成时间的 fact，适合评估“最近完成 outcome”质量，不应拿来替代“最近触发建议”的覆盖率或未闭合样本监控。
- 完成时间窗口仍然只是解释和审查工具，不是 ReleaseGate；升级为生产门禁前仍需定义最小完成样本、时延阈值、异常时间戳处理、provenance 上限和豁免审计。

### 2026-06-21：P4-6 Window Anchor OpenAPI 枚举契约

已推进：

- 收口上一小节留下的契约严谨性缺口：`API.md` 已声明 `decisionQualityWindowAnchor` 只允许
  `DECISION_TRIGGER_TS_MS` / `OUTCOME_EVALUATED_AT_MS`，但 cognition OpenAPI baseline 仍只是裸
  `string`，SDK、前端和契约审查无法从机器契约识别允许值。
- `OpenApiConfig` 在 cognition KPI OpenAPI customizer 中为 `/api/cognition/kpi` 查询参数
  `decisionQualityWindowAnchor` 写入 enum 与说明，明确该参数只能在 trigger time 与 outcome evaluation
  time 两种只读窗口锚点之间选择。
- `openapi-cognition-baseline.json` 已刷新；该参数 schema 现在带有
  `["DECISION_TRIGGER_TS_MS", "OUTCOME_EVALUATED_AT_MS"]` enum，与 `API.md` 的请求参数说明一致。
- 该治理只收紧 API 机器契约表达，不改变接口路径、不改变默认行为、不新增写入、不触发 ReleaseGate 或任何交易、通知、参数变更等副作用。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `decisionQualityWindowAnchor` schema enum 为 `null`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 cognition baseline 中该参数缺少 `enum`。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues,CognitionControllerTest#shouldFilterDecisionQualityKpiByOutcomeEvaluationWindowAnchor,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，3 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，26 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- OpenAPI enum 只固定允许值机器契约；窗口过滤语义仍由 `CognitionController` scope 测试、`API.md` 和前端展示文案共同约束。
- 若未来增加新的窗口锚点，必须同时更新参数归一化、OpenAPI enum、`API.md`、前端文案和 P4 契约测试，避免再次出现“文档知道、机器契约不知道”的漂移。

### 2026-06-21：P4-6 Window Anchor 响应回显枚举契约

已推进：

- 收口上一小节留下的对称契约缺口：请求参数 `decisionQualityWindowAnchor` 已有 OpenAPI enum，
  但响应字段 `decisionQualityScopeWindowAnchor` 仍是裸 `string`。这会让调用方知道“可传什么”，却不能从
  机器契约确认服务端“实际回显的窗口锚点”也只能落在同一组允许值内。
- `OpenApiConfig` 复用同一组 `DECISION_TRIGGER_TS_MS` / `OUTCOME_EVALUATED_AT_MS` 枚举值，同时约束
  `/api/cognition/kpi` 请求参数与 `CognitionKpiResponse.decisionQualityScopeWindowAnchor` 响应字段。
- `API.md` 补充响应字段会回显同一枚举值，用于确认本次 KPI 聚合实际采用的窗口锚点。
- `openapi-cognition-baseline.json` 已刷新；响应字段 schema 现在带有 enum 与说明，避免 SDK、前端类型生成和契约审查继续把它当作任意字符串。
- 该治理只收紧 API 机器契约和人工文档一致性，不改变默认窗口、不改变聚合 SQL、不新增写入、不触发 ReleaseGate 或任何自动执行。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `decisionQualityScopeWindowAnchor` schema enum 为 `null`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 cognition baseline 中响应字段缺少 `enum`。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues,CognitionControllerTest#shouldFilterDecisionQualityKpiByOutcomeEvaluationWindowAnchor,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，3 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，26 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该切片只保证请求/响应两端窗口锚点 enum 一致；窗口过滤语义仍由 Controller scope 测试覆盖。
- 若未来引入新的窗口锚点，仍必须同时更新参数归一化、响应回显、OpenAPI enum、`API.md`、前端文案和契约测试。

### 2026-06-21：P4-6 Readiness 状态枚举契约

已推进：

- 收口 P4-6 建议级质量只读状态的机器契约缺口：`API.md` 已明确总体
  `decisionQualityReadinessStatus` 与来源级 `readinessStatus` 只允许
  `READY`、`INSUFFICIENT_SAMPLE`、`NO_OUTCOME`、`HIGH_SYNTHETIC`，但 cognition OpenAPI baseline
  仍将两者暴露为裸 `string`。
- `OpenApiConfig` 现在复用同一组 readiness 枚举，同时约束 `CognitionKpiResponse.decisionQualityReadinessStatus`
  与 `DecisionQualitySourceKpi.readinessStatus`。
- `openapi-cognition-baseline.json` 已刷新；总体与来源级 readiness schema 均带有 enum 与说明，避免前端、SDK
  或契约审查把只读状态当作任意字符串处理。
- 该治理只收紧 API 机器契约表达，不改变 readiness 计算逻辑、不改变阈值、不阻断 ReleaseGate、不触发交易、
  通知、参数变更或任何自动执行。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `decisionQualityReadinessStatus` schema enum 为 `null`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 cognition baseline 中总体 readiness 字段缺少 `enum`。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues,CognitionControllerTest#shouldFilterDecisionQualityKpiByOutcomeEvaluationWindowAnchor,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，3 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，26 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该切片只固定 readiness 允许值；状态判定优先级、样本阈值和 SYNTHETIC 比例阈值仍由 `CognitionController`
  聚合逻辑与 Controller 测试约束。
- 如果未来增加新的 readiness 状态，必须同步 Controller 判定、OpenAPI enum、`API.md`、前端展示文案和契约测试。

### 2026-06-21：P4-6 Paper Trading Feed Mode 枚举契约

已推进：

- 收口模拟盘 KPI 范围过滤的机器契约缺口：`API.md` 与 `CognitionController` 已明确
  `paperTradingFeedMode` 只接受 `REALTIME` / `MANUAL_DEBUG`，非法值按未过滤处理；响应
  `paperTradingScopeFeedMode` 会回显服务端规范化后的范围。但 cognition OpenAPI baseline 中请求参数与响应字段仍是裸
  `string`。
- `OpenApiConfig` 现在为 `/api/cognition/kpi` 查询参数 `paperTradingFeedMode` 写入 enum
  `["REALTIME", "MANUAL_DEBUG"]`，并为 `CognitionKpiResponse.paperTradingScopeFeedMode` 写入
  `["ALL", "REALTIME", "MANUAL_DEBUG"]`。
- `API.md` 补充 `paperTradingScopeFeedMode` 只会回显 `ALL`、`REALTIME` 或 `MANUAL_DEBUG`，避免调用方把任意字符串当作有效模拟盘 feed 范围。
- `OpenApiConfigTest` 改为按参数名查找 `/api/cognition/kpi` 查询参数 schema，避免后续新增参数枚举时依赖参数顺序。
- 该治理只收紧 API 机器契约和人工文档一致性，不改变模拟盘过滤逻辑、不改变非法值按未过滤处理的安全规范化、不新增写入、不触发任何交易或自动执行。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `paperTradingScopeFeedMode` schema enum 为 `null`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q` 红灯，确认 cognition baseline 中 `paperTradingFeedMode` 参数缺少 `enum`。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test` 生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues,CognitionControllerTest#shouldFilterDecisionQualityKpiByOutcomeEvaluationWindowAnchor,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，3 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，26 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该切片只固定 feed mode 的请求/响应枚举契约；具体过滤 SQL、非法值归一化和 response scope 回显仍由 `CognitionController` 测试约束。
- `paperTradingSignalSource`、`paperTradingStrategyType`、`paperTradingInterval` 与 `paperTradingAccountId` 当前仍按安全规范化字符串过滤；如未来要收窄为枚举，必须先确认真实业务允许值不会被误杀。

### 2026-06-21：P4-6 Decision Source 枚举契约

已推进：

- 收口决策质量来源分层的机器契约缺口：`ads_decision_trace_event` / `ads_decision_quality_fact`
  中的 `decision_source` 不是任意字符串，而是统一 read model 固定映射出的来源桶；
  但 cognition OpenAPI baseline 中 `DecisionQualitySourceKpi.decisionSource` 仍只是裸 `string`。
- 基于当前 ClickHouse read model 固化 `decisionSource` 允许值：
  `AGENT_CHAT`、`PAPER_TRADING`、`ALERT_WHY`、`MODEL_SIGNAL`、`UNKNOWN`。
  其中 `UNKNOWN` 表示 KPI 事件暂未能归入已知建议来源桶，必须显式出现在契约中，避免客户端忽略降级桶。
- `OpenApiConfig` 为 `DecisionQualitySourceKpi.decisionSource` 写入 enum 与说明；
  `API.md` 同步列出当前只读来源桶，并明确该字段只用于分层解释和客户端类型处理，不允许作为交易、参数变更、
  通知发送或 ReleaseGate 阻断动作的触发条件。
- `DecisionQualitySourceKpi` 字段注释同步完整来源桶；`openapi-cognition-baseline.json` 已刷新。
  该治理只收紧 API 机器契约和人工文档一致性，不改变 SQL、默认行为、接口路径、不新增写入、不触发任何自动执行。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=OpenApiConfigTest#cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues -Dsurefire.failIfNoSpecifiedTests=false test` 红灯，确认 `decisionSource` schema enum 为 `null`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 未列出 `AGENT_CHAT` 等来源桶，baseline 也缺少 `decisionSource` enum。
- 实现后回跑上述 Java 目标测试，1 个测试通过。
- 按 `crypto-api-service/api-baseline/README.md` 用 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`
  生成 cognition OpenAPI head，并刷新 `openapi-cognition-baseline.json`。
- 刷新后回跑上述 API 文档契约，1 个测试通过。

剩余：

- 该切片只固定当前 read model 已知来源桶；如果未来新增建议来源，必须同步 ClickHouse read model、Controller 聚合、
  OpenAPI enum、`API.md`、前端展示文案和契约测试。
- `UNKNOWN` 是透明度降级桶，不是业务质量失败本身；若 `UNKNOWN` 占比升高，需要追溯 KPI 事件写入端或来源映射规则，
  不应由前端或 SDK 静默丢弃。

### 2026-06-21：P4-3 Brief Evidence Provenance 契约硬化

已推进：

- 收口告警自动简报证据链的 sidecar 契约缺口：Java `EvidenceNode.provenance` 已经在 OpenAPI 中约束为
  `OBSERVED`、`DERIVED`、`SYNTHETIC`，但 Python brief 的 `EvidenceRef.provenance` 仍是裸 `str`。
  这会让 `/api/cognition/brief/generate` 的证据来源可信度只停留在约定层，前端和 SDK 很难把 SYNTHETIC
  视觉降权、审计降权和后续质量统计作为机器契约处理。
- `crypto-cognition-py/app/routers/brief.py` 将 `EvidenceRef.provenance` 收紧为
  `Literal["OBSERVED", "DERIVED", "SYNTHETIC"]`，让 Pydantic schema 与运行时校验同时拒绝未声明 provenance。
- 同一响应的 `isAdvisoryOnly` 从普通 `bool` 收紧为 `Literal[True]`，让 sidecar schema 明确告警简报永远只建议、不执行。
  该字段仍由生成路径硬编码为 `true`，不触发下单、改参数、发消息或任何资金相关副作用。
- 新增 Python 契约测试，直接检查 Pydantic schema 暴露 provenance enum 与 `isAdvisoryOnly` const，并断言非法 provenance
  与 `isAdvisoryOnly=false` 都会被 Pydantic 拒绝。

验证范围：

- 按 TDD 先跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_brief_router.py::test_brief_response_schema_constrains_provenance_and_advisory_only -q`
  红灯，确认 `EvidenceRef` schema 中 `provenance` 缺少 `enum`。
- 实现后回跑同一单测，1 个测试通过。
- 扩展回跑 `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_brief_router.py -q`，
  10 个测试通过，覆盖 brief 方向信号、稳定 evidence node、DERIVED/OBSERVED provenance、禁执行词清洗、引用补齐和 summary 截断。

剩余：

- 当前硬化的是 Python sidecar 的 Pydantic 契约；Java API baseline 不包含该内部 sidecar 端点，因此没有对应
  `openapi-cognition-baseline.json` 刷新项。
- 当前 `uv` 环境没有 `ruff` 可执行文件，`uv run ruff check app/routers/brief.py tests/test_brief_router.py`
  未能执行；本轮已通过 pytest 覆盖行为和 schema，后续若恢复 ruff 依赖，应把这两个文件纳入 Python 静态检查。

### 2026-06-21：P4-3 Alert Brief Java Provenance 边界清洗

已推进：

- 收口上一小节留下的跨语言链路风险：Python sidecar 已经用 Pydantic schema 限制
  `EvidenceRef.provenance` 只能是 `OBSERVED`、`DERIVED`、`SYNTHETIC`，但 Java
  `AlertBriefService` 仍会把 sidecar 返回的非三值 provenance 原样持久化到 alert metadata 并通过
  `/topic/alert-brief` 推送给前端。
- `AlertBriefService` 在持久化和 WebSocket 推送前对 `evidenceRefs` 做边界清洗：
  合法值会规范化为大写三值；非法或未声明值会降级为 `DERIVED`，同时保留 `originalProvenance`
  并写入 `provenanceWarning=INVALID_PROVENANCE_NORMALIZED`。
- 缺失 `evidenceRefs` 时原有 Java fallback 仍生成 `DERIVED` 审计节点；这次改动只加固已有 refs 的 provenance，
  不改变 brief 触发条件、异步执行、metadata 保存位置、WebSocket topic 或 Agent 只建议不执行边界。
- `API.md` 补充 `/topic/alert-brief` payload 的 `evidenceRefs.provenance` 三值契约与非法 provenance
  降级行为，避免实时通道只列 topic、不说明证据可信度字段。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=AlertBriefServiceTest#submitBriefGenerationShouldNormalizeUndeclaredEvidenceProvenance -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认 Java 侧会把 `UNDECLARED` provenance 原样保存。
- 实现后回跑同一 Java 目标测试，1 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=AlertBriefServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  5 个测试通过，覆盖 off-thread 调度、metadata 持久化、完整 evidence refs 保存、refs 缺失 fallback 与非法 provenance 降级。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_brief_evidence_provenance_contract_is_documented -q`
  红灯，确认 `API.md` 缺少 `/topic/alert-brief` 的 `evidenceRefs` payload 说明。
- 文档补齐后回跑同一契约测试，1 个测试通过。

剩余：

- 当前清洗策略是“非法 provenance 降级为 DERIVED 并保留原始值”，不会丢弃 sidecar 返回的证据节点；
  如果后续要把非法 provenance 作为运维告警或质量 KPI，应再增加计数指标，不能直接把 warning 当作发布阻断。
- 前端目前应按 `provenance=DERIVED` 与 `provenanceWarning` 审慎展示；若需要专门的 warning UI，
  应在 `AlertsDetailDialog` / `WhyDrawer` 的 characterization tests 保护下单独推进。

### 2026-06-21：P4-3 Alert Brief Provenance Warning 前端可见化

已推进：

- 收口上一小节的产品侧缺口：Java 已经把非法 provenance 降级为 `DERIVED`，并保留
  `originalProvenance` 与 `provenanceWarning=INVALID_PROVENANCE_NORMALIZED`，但告警详情页只显示规范化后的
  `DERIVED`，用户无法知道该证据曾出现未声明来源标记。
- `AlertsDetailDialog.vue` 现在会透传 `originalProvenance` / `original_provenance` 与
  `provenanceWarning` / `provenance_warning`，并在证据行显示“来源标记已规范化：原始值 → 当前值”。
- 保留原有 `SYNTHETIC` 降级提示；规范化 warning 只补充证据可信度透明度，不改变告警简报、反馈、证据下钻或任何自动执行行为。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/alerts/components/AlertsSectionComponents.test.js`
  红灯，确认告警详情只显示 `DERIVED`，未显示“来源标记已规范化”和原始值 `UNDECLARED`。
- 实现后回跑同一测试文件，6 个测试通过，覆盖告警统计、管理卡片事件、告警简报、证据 refs、SYNTHETIC 降级和 provenance warning 展示。

剩余：

- 当前可见化覆盖 `AlertsDetailDialog`；`WhyDrawer` 侧如果也直接消费同一 warning 字段，应继续用 characterization tests 单独补齐。
- 前端只是透明展示 warning，不负责修复 sidecar 数据；若 warning 占比升高，仍应在后端或 KPI 层新增计数和告警。

### 2026-06-21：P4-3 WhyDrawer Provenance Warning 前端可见化

已推进：

- 收口上一小节留下的 `WhyDrawer` 可见性缺口：告警详情页已经能显示 `provenanceWarning`，但
  `WhyDrawer` 只把 brief evidence refs 写入反馈/下钻审计事件，用户在解释抽屉里看不到来源标记曾被规范化。
- `WhyDrawer.vue` 现在会从 `alertRecord.metadata.brief.evidenceRefs` / `evidence_refs` 读取
  `provenanceWarning` / `provenance_warning` 与 `originalProvenance` / `original_provenance`，
  并在自动简报区显示“来源标记已规范化：原始值 → 当前值”。
- 同一轮把 `briefEvidenceNodeIds` 改为复用规范化后的 brief evidence refs 列表，避免非数组 refs 或 snake/camel
  字段差异导致反馈审计路径脆弱。该改动不新增下单、参数变更、消息发送或任何副作用。
- 顺手收口 `API.md` 中 `/topic/alert-brief` 说明段落切断 WebSocket topic 表格的文档结构问题：
  topic 表保持连续，payload 说明移到表格之后，避免 `/topic/price` 等行在 Markdown 中脱离表格。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js` 红灯，
  确认 `WhyDrawer` 文本缺少“来源标记已规范化”。
- 实现后回跑同一测试文件，5 个测试通过，覆盖告警简报、provenance warning 展示、证据排序、反馈审计、
  证据下钻和被动关闭耗时事件。
- 扩展回跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js tests/unit/frontend-build-hygiene.test.js`，
  2 个测试文件共 20 个测试通过。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_websocket_topic_table_is_not_broken_by_alert_brief_notes -q`
  红灯，确认 `API.md` 的说明段落后仍出现 topic 表格行。
- 移动说明段落后回跑同一契约测试，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，
  28 个测试通过；`git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print`
  仍只返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 前端现在覆盖 `AlertsDetailDialog` 与 `WhyDrawer` 两个直接消费 brief evidence refs 的入口；如果未来新增
  brief 展示入口，必须同步 warning 可见化测试。
- 当前仍只做用户侧透明提示；若需要监控非法 provenance 频率，应在后端或决策质量 KPI 层新增计数，而不是让前端承担质量统计。

### 2026-06-21：P4-3/P4-6 Alert Brief Provenance Warning KPI 闭环

已推进：

- 收口上一小节留下的后端质量度量缺口：前端已经能展示 `provenanceWarning`，但系统还不能回答“告警自动简报中有多少
  evidence provenance 被 Java API 规范化过”。这会让数据可信治理停留在单条记录可见，无法进入 KPI 趋势审查。
- 新增共享的 `KpiEventService`，把原本散落在 `CognitionController.trackKpiEvent` 的 `cog_kpi_event`
  写入逻辑收敛为一个只写服务。写入失败只记录 fallback log，不影响业务请求，也不触发下单、改参数、发消息或 ReleaseGate
  阻断。
- `AlertBriefService` 在 brief metadata 成功持久化并推送 `/topic/alert-brief` 后记录 `alert_brief_generated`
  事件；事件 `extra` 包含 `evidenceRefCount`、`provenanceWarningCount`、`hasProvenanceWarning`、
  `isAdvisoryOnly=true` 和 `model`。该事件只用于质量观测，不改变告警简报的只建议边界。
- 同步补齐 `alert_brief_generated.alert_id` 的可追溯性边界：如果 sidecar brief 显式返回 `alertId=null` 或
  字符串 `"null"`，KPI 写入会回退到已持久化告警记录的 `alertId`，再不行才使用数据库 id，避免质量事件被写成不可关联的
  `"null"`。
- `/api/cognition/kpi` 新增 `alertBriefCount`、`alertBriefProvenanceWarningCount`、
  `alertBriefProvenanceWarningRate`，从 `cog_kpi_event.extra_json.hasProvenanceWarning` 聚合 provenance warning
  频率；ClickHouse 查询失败时这些新增指标降级为 0，不影响其他 KPI 返回。
- `API.md` 和 `openapi-cognition-baseline.json` 已同步上述字段与事件语义，明确该 KPI 是透明度和质量追踪指标，不是自动执行
  或发布阻断依据。

验证范围：

- 按 TDD 先跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#shouldGetKpiReportSuccessfully,AlertBriefServiceTest#submitBriefGenerationShouldRecordProvenanceWarningKpiEvent -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认新增 `KpiEventService` / KPI 字段尚未实现时编译失败。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_brief_provenance_warning_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 和 cognition OpenAPI baseline 缺少 `alert_brief_generated` 及新响应字段。
- 实现后回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest,AlertBriefServiceTest,KpiEventServiceTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  29 个测试通过，覆盖 KPI 聚合、brief 成功持久化后的事件写入、共享 KPI writer 和 cognition OpenAPI 生成。
- 继续按 TDD 补跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=AlertBriefServiceTest#submitBriefGenerationShouldUseExistingAlertIdForKpiWhenBriefAlertIdIsNull -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认当前实现会把 KPI `alert_id` 写成字符串 `"null"`；修复后同一测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=AlertBriefServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  7 个测试通过，覆盖原有 brief 持久化、provenance 清洗、KPI warning 写入和 null alertId 回退。
- 回跑 `python3 tools/api/openapi_diff.py --base crypto-api-service/api-baseline/openapi-cognition-baseline.json --head crypto-api-service/target/openapi-cognition-head.json --fail-on-risky`，
  输出 `breaking: 0`、`risky: 0`、`non_breaking: 0`、`info: 0`。
- 回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，
  29 个测试通过，覆盖 API 文档、OpenAPI baseline 和 P4 架构治理约束。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该切片完成的是 provenance warning 的频率可见性，不是告警阈值、自动通知或 ReleaseGate 阻断；如果 warning 比例升高，
  后续应先做来源分层和根因审计，再决定是否进入质量门禁。
- `alert_brief_generated` 当时尚未写入 `ads_decision_trace_event` 作为 `SUGGESTION`；该缺口已在下一小节按只读
  read model 口径收敛。
- 当前指标未按 sidecar model、symbol、brief 生成失败原因分层；如后续需要定位具体模型或交易对的问题，应新增有测试保护的
  分层查询，而不是让前端自行统计。

### 2026-06-21：P4-6 Alert Brief 进入统一建议级 Trace Read Model

已推进：

- 收口上一小节留下的决策质量分母缺口：`alert_brief_generated` 已经能记录 provenance warning KPI，但还没有进入
  `ads_decision_trace_event` / `ads_decision_quality_fact`。这会导致“自动简报本身是一条建议”在统一建议级质量闭环里不可见。
- `AlertBriefService` 写入 `alert_brief_generated` 时，`extra` 现在携带
  `decisionTraceId=alert:{alertId}` 与 `decisionTriggerTimestamp=告警触发时间`。这样 read model 会以原始告警触发时间作为
  lookback/window 锚点，而不是把简报生成时间误当作建议触发时间。
- `ads_decision_trace_event` 将 `alert_brief_generated` 映射为 `decision_source='ALERT_WHY'`、
  `event_role='SUGGESTION'`，并读取 `isAdvisoryOnly` 保持只建议边界。该映射只改变只读 read model 口径，不新增表、
  不写 outcome、不触发下单、改参数、发消息或 ReleaseGate 阻断。
- `API.md` 同步说明 alert brief 事件会作为 `ALERT_WHY` 来源的 `SUGGESTION` 进入统一建议级 read model，
  且该事实不代表 outcome 已经闭合。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_trace_event_read_model_normalizes_existing_kpi_events -q`
  红灯，确认 `ads_decision_trace_event` 未包含 `alert_brief_generated`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 未说明 alert brief 事件作为 `ALERT_WHY` / `SUGGESTION` 进入统一 read model。
- 按 TDD 继续跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=AlertBriefServiceTest#submitBriefGenerationShouldRecordProvenanceWarningKpiEvent -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认 `alert_brief_generated.extra` 缺少 `decisionTraceId` / `decisionTriggerTimestamp`。
- 实现后回跑同一 Java 目标测试，1 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl crypto-api-service -am -Dtest=AlertBriefServiceTest,ReleaseGateServiceTest#evaluateShouldPassWhenSchemaBacktestAndFlinkAreHealthy -Dsurefire.failIfNoSpecifiedTests=false test`，
  8 个测试通过，覆盖 brief KPI trace 元数据、原有 brief 行为与 release gate schema 就绪检查。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，
  29 个测试通过，覆盖 API 文档、P4 单文档约束和统一 trace/fact read model 契约。

剩余：

- `alert_brief_generated` 现在进入建议分母；当时告警 Why 的显式反馈仍可能使用 `alert:{alertId}:{traceId}` 级别的
  trace。该 trace 口径已在下一小节统一为 alert 级 `decisionTraceId`。
- 该切片没有新增 outcome 计算；alert brief 的 `has_outcome` 仍应为 false，直到存在真实或明确标记 provenance 的 outcome
  事件。不能为了提高闭合率把生成简报本身当作 outcome。
- brief evidence refs 的数量和 provenance warning 频率仍由 `alertBrief*` KPI 观察；统一 fact 暂不新增 evidence ref
  计数字段，避免把“生成时引用了证据”和“用户实际点击/复核了证据”混为一类。

### 2026-06-21：P4-6 Alert Why 与 Brief Trace 锚点统一

已推进：

- 收口上一小节留下的跨前后端 trace 口径缺口：后端 `alert_brief_generated` 已经使用
  `decisionTraceId=alert:{alertId}` 进入统一建议级 read model，但前端 `WhyDrawer` 的 `alert_action`、
  `evidence_drilldown` 与 `alert_view_duration` 仍使用 `alert:{alertId}:{traceId}`。这会导致同一告警的自动简报建议、
  用户反馈和证据交互被拆成不同 `decisionTraceId`，无法在 `ads_decision_quality_fact` 中闭合。
- `WhyDrawer` 现在把 `decisionTraceId` 统一为 alert 级 `alert:{alertId}`；原 Why 分析 correlation id 继续通过
  `traceId` 单独保留，用于排查具体追因请求，不作为建议级聚合锚点。
- `API.md` 同步说明告警 Why 侧 `alert_action` / `evidence_drilldown` 使用
  `decisionTraceId=alert:{alertId}`，并明确 `traceId` 只保留 correlation id。该改动只影响质量复盘和 read model join，
  不触发下单、改参数、发消息或任何资金相关副作用。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js` 红灯，
  确认 `alert_action`、`evidence_drilldown` 和 `alert_view_duration` 仍写入
  `decisionTraceId=alert:{alertId}:{traceId}`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_why_traceability_event_fields_are_documented -q`
  红灯，确认 `API.md` 仍未说明 alert 级 `decisionTraceId` 与独立 `traceId` 的分工。
- 实现后回跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js`，
  5 个测试通过，覆盖 brief 展示、provenance warning、反馈审计、证据下钻和被动关闭时长事件。
- 扩展回跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js tests/unit/frontend-build-hygiene.test.js`，
  2 个测试文件共 20 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，
  29 个测试通过，覆盖 API 文档、P4 单文档约束和统一 trace/fact read model 契约。

剩余：

- 该切片统一了建议级聚合锚点，但还没有为 alert brief 补 outcome 事件；`has_outcome` 仍应保持 false，直到有真实或明确
  provenance 的 outcome 事件进入同一 `decisionTraceId`。
- 多次打开同一告警 Why 会写入同一个 alert 级 `decisionTraceId` 下的多条 evidence interaction，这是正确的累计行为；
  如果未来需要区分单次查看会话，应新增独立 session 字段，而不是再把 session id 塞回 `decisionTraceId`。

### 2026-06-21：P4-6 Alert View 打开事件 Trace 元数据补齐

已推进：

- 收口告警 Why 链路的入口事件缺口：`alert_action`、`evidence_drilldown` 与 `alert_view_duration`
  已经携带 alert 级 `decisionTraceId`，但用户打开追因抽屉时写入的 `alert_view` 仍只有 `alertId` / `symbol`，
  raw KPI 事件本身无法按同一建议锚点回放。
- `WhyDrawer` 的 `alert_view` 现在写入 `extra.interaction=DRAWER_OPEN`、`decisionTraceId=alert:{alertId}`、
  `decisionTriggerTimestamp=告警触发时间` 与 `traceId=null`。打开事件发生在 Why 分析请求返回前，因此不伪造
  correlation id；后续反馈/证据下钻仍会在 `traceId` 中保留真实 Why correlation id。
- `API.md` 同步说明 `alert_view` 是 DRAWER_OPEN 入口观测事件，可在 Why 分析返回前写入，不进入人工采纳率、否决率
  或 outcome 反馈分母。该改动不把 `alert_view` 新增为 `ads_decision_trace_event` 的 evidence interaction；
  统一 read model 中仍由 `alert_view_duration` / `evidence_drilldown` 承担证据交互口径，避免“只打开抽屉”被误读为
  已完成证据复核。

验证范围：

- 按 TDD 先跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js` 红灯，
  确认 `alert_view.extra` 为空，无法解析 `decisionTraceId`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_why_traceability_event_fields_are_documented -q`
  红灯，确认 `API.md` 未说明 `alert_view` 与 `DRAWER_OPEN` 口径。
- 实现后回跑 `npm run test:unit -- src/features/copilot/components/WhyDrawer.test.js`，
  5 个测试通过，覆盖打开、关闭、反馈、证据下钻与 provenance warning 展示。
- 实现后回跑 `python3 -m pytest tests/test_api_docs_contract.py::test_alert_why_traceability_event_fields_are_documented -q`，
  1 个测试通过。

剩余：

- `alert_view` 当前只是 raw KPI 入口事件；如果未来希望把“打开抽屉”也作为 read model 的 evidence interaction，
  必须先明确这是否会夸大 evidence linked rate，并用独立事件角色或字段区分“打开页面”和“实际复核证据”。
- 打开事件的 `traceId` 在设计上可为空；如果未来需要追踪每次打开会话，应新增 session 字段，不应把临时会话 id 拼进
  `decisionTraceId`。

### 2026-06-21：P4-6 Paper Trading Fixed-Horizon 汇入统一 Fact

已推进：

- 收口 Paper Trading fixed-horizon outcome 的统一闭环缺口：此前 `ads_paper_trading_fixed_horizon_outcome_1m`
  已经能从 1m K 线只读回放出收益、方向对齐收益、MAE 与 outcome label，`/api/cognition/kpi` 也能单独展示这些聚合指标；
  但 `ads_decision_quality_fact` 仍只从 `ads_decision_trace_event` 聚合，导致来源分层里的 `PAPER_TRADING`
  outcome 闭合率、收益/MAE、provenance 和完成时间不一定能看到同一 fixed-horizon 结果。
- 调整 ClickHouse read model 依赖顺序：先定义 `ads_decision_trace_event`，再定义
  `ads_paper_trading_fixed_horizon_outcome_1m`，最后定义 `ads_decision_quality_fact`。这样 fact view 可以安全地把
  fixed-horizon 回放结果作为只读 outcome 事件汇入。
- 同步补齐旧 volume 升级语义：启动 DDL 会先按依赖倒序 `DROP VIEW IF EXISTS` 这三个只读 read model，再按依赖正序重建，
  避免 `CREATE VIEW IF NOT EXISTS` 在已有 ClickHouse 库中静默保留旧 SQL 定义。
- `ads_decision_quality_fact` 的输入从单一 `ads_decision_trace_event` 扩展为
  `ads_decision_trace_event UNION ALL paper_trading_fixed_horizon_outcome`。新增的 outcome 事件使用
  `decision_source='PAPER_TRADING'`、`event_role='OUTCOME'`、`outcome_mode='FIXED_HORIZON'`、
  `risk_metric_type='MAX_ADVERSE_EXCURSION'` 与 `outcome_provenance='DERIVED'`，并保留同一
  `decision_trace_id`、`account_id`、`feed_mode`、`signal`、`signal_source`、`strategy_type`、`timeframe`
  和 `decision_trigger_ts_ms`。
- 随后收口 fact view 输入的列顺序风险：`ads_decision_quality_fact` 不再使用
  `SELECT * FROM ads_decision_trace_event`，而是显式投影 trace view 的全部输入列，避免后续
  `ads_decision_trace_event` 增列或重排时让 UNION 静默错位。
- `API.md` 同步说明 `ads_paper_trading_fixed_horizon_outcome_1m` 的 fixed-horizon outcome 会汇入
  `ads_decision_quality_fact`，在统一来源分层中参与 `has_outcome`、收益、MAE、provenance 与完成时间统计。
  这仍是只读 join 结果，不物化写回 KPI 事件，不改变模拟盘撮合，也不触发交易、参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q`
  红灯，确认 fixed-horizon view 当时定义在 fact 之后，且 fact 没有汇入
  `paper_trading_fixed_horizon_outcome`。
- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_decision_quality_fact_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 未说明 fixed-horizon outcome 汇入统一 fact。
- 按 TDD 继续跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_quality_read_models_are_recreated_for_existing_volumes -q`
  红灯，确认既有 DDL 缺少 read model drop/recreate 语义，旧 volume 可能保留过时 view 定义。
- 实现 fixed-horizon 汇入后回跑前两个目标测试，均通过。
- 补齐 view 刷新语义后，回跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_quality_read_models_are_recreated_for_existing_volumes tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q`，
  2 个测试通过。
- 继续按 TDD 跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id -q`
  红灯，确认 fact view 仍依赖 `SELECT * FROM ads_decision_trace_event`；改为显式列投影后同一测试通过。

剩余：

- 当前只把 1m fixed-horizon 回放结果汇入统一 fact；5m/15m/30m horizon、多 horizon 对比和中性阈值仍未定义。
- `ads_decision_quality_fact` 仍是只读 view，不是物化事实表；如果未来需要高频查询或长期审计快照，应再单独设计物化策略、
  刷新幂等和延迟监控。
- Paper Trading fixed-horizon outcome 使用 `DERIVED` provenance，表示来自 K 线事实的回放推导，不应被解释为实盘成交或真实资金收益。

### 2026-06-21：P4-6 Fixed-Horizon 评估时间确定化

已推进：

- 收口上一小节留下的审计回放隐患：`ads_paper_trading_fixed_horizon_outcome_1m` 之前用 `now64(3)` 作为
  `evaluated_at`，这会让同一条 fixed-horizon outcome 在不同查询时刻返回不同完成时间，进而污染
  `ads_decision_quality_fact.outcome_evaluated_at_ms`、完成时延、最近完成时间与窗口锚点解释。
- 现在 fixed-horizon outcome 的 `evaluated_at` 改为 `base.exit_time + INTERVAL 1 MINUTE`，也就是 exit bar
  的收盘完成时间。该时间完全由 K 线事实和 horizon 规则推导，查询可重复、可回放、可审计。
- `API.md` 同步说明 fixed-horizon 评估完成时间使用 exit bar close 时间，不是查询时刻。该改动仍保持只读回放，
  不写回 KPI 事件、不改变模拟盘撮合，也不触发交易、参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_paper_trading_fixed_horizon_outcome_view_replays_one_minute_klines tests/test_api_docs_contract.py::test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 DDL 仍使用 `now64(3)`，且 API 文档未说明 fixed-horizon 评估时间不是查询时刻。
- 实现后回跑同一命令，2 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，30 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  13 个 Java 测试通过，覆盖 ClickHouse DDL 初始化与 ReleaseGate schema readiness。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仍只返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 当前确定化的是 1m fixed-horizon 回放；未来新增 5m/15m/30m horizon 时，必须沿用“由 exit bar close 时间推导”的确定性评估时间口径。

### 2026-06-21：P4-6 Paper Trading 回放锚点语义补齐

已推进：

- 收口 fixed-horizon 回放的另一个文档/契约风险：当前 Java 实时 Kline feed 使用 `KlineData.openTime` 作为
  `PaperTradingBarRequest.timestamp`，前端再把该值写入 KPI `extra.lastBarTimestamp`，ClickHouse read model
  也按 `dws_kline_1m.open_time` 对齐 entry bar。代码链路是一致的，但 API 文档此前只说“触发 K 线或模拟 Bar”，
  没有明确这是 K 线 open time，后续若被误改成 close time，会让 fixed-horizon replay 找不到 entry bar 或错位。
- `API.md` 现在明确 `lastBarTimestamp` 表示 K 线 open time，fixed-horizon read model 按
  `dws_kline_1m.open_time` 对齐 entry bar，且它不是 K 线 close time。
- 该改动不改变接口字段、不修改 OpenAPI schema、不新增端点，只把当前代码事实写入契约，避免追踪锚点语义漂移。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_traceability_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 未说明 `lastBarTimestamp` 的 open time 语义和 ClickHouse 对齐字段。
- 实现后回跑同一命令，1 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，30 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=PaperTradingRealtimeFeedSourceTest,PaperTradingServiceTest,ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  16 个 Java 测试通过，覆盖 Kline openTime 到 Bar timestamp、模拟盘快照 lastBarTimestamp、ClickHouse DDL 初始化与 ReleaseGate schema readiness。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仍只返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 当前契约固定的是 1m Kline open-time 锚点；若未来支持非 1m fixed-horizon 或 ticker fallback 的 fixed-horizon
  replay，需要为对应 entry/exit 对齐规则另加测试和文档，不能复用含糊的“触发时间”描述。

### 2026-06-21：P4-6 Fixed-Horizon 回放资格收紧

已推进：

- 收口上一小节留下的 ticker fallback / manual debug 风险：`ads_paper_trading_fixed_horizon_outcome_1m`
  已经明确依赖 `dws_kline_1m.open_time`，但旧 SQL 只要 `last_bar_ts_ms` 恰好能 join 到 K 线就会产出 outcome。
  这会让 `MANUAL_DEBUG` 或 `FUSED_TICKER` 在时间巧合下混入“由真实 K 线 fixed-horizon 回放”的质量统计。
- read model 现在只纳入 `feed_mode='REALTIME'` 且 `data_source='REALTIME_KLINE'` 的 Paper Trading 建议，
  并要求 `last_bar_ts_ms` 对齐 1m open time（`modulo(last_bar_ts_ms, 60000)=0`）。这样 fixed-horizon outcome
  的 entry bar 来源、时间锚点和 K 线事实表对齐规则保持一致。
- `API.md` 同步说明 fixed-horizon KPI 只纳入 `REALTIME_KLINE` / `REALTIME`，不会纳入 `MANUAL_DEBUG` 或
  `FUSED_TICKER`。该改动不新增端点、不写回 KPI、不改变模拟盘撮合，只收紧只读质量回放的生产口径。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_p4_architecture_contract.py::test_paper_trading_fixed_horizon_outcome_view_replays_one_minute_klines tests/test_api_docs_contract.py::test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 DDL 未限定 `REALTIME_KLINE` / `REALTIME`，且 API 文档未说明 fixed-horizon replay eligibility。
- 实现后回跑同一命令，2 个测试通过。
- 扩展回跑 `python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py -q`，30 个测试通过。
- 扩展回跑 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=PaperTradingRealtimeFeedSourceTest,PaperTradingServiceTest,ClickHouseSchemaInitializerTest,ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  16 个 Java 测试通过，覆盖实时 Kline feed、模拟盘快照、ClickHouse DDL 初始化与 ReleaseGate schema readiness。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仍只返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 当前收紧的是 1m Kline fixed-horizon replay。若未来要让 `FUSED_TICKER` 或 `MANUAL_DEBUG` 也进入固定窗口回放，
  需要单独定义 ticker-to-bar 对齐、manual timestamp 校验、provenance 与前端说明，不能复用当前 Kline 资格。

### 2026-06-21：P4-6 Fixed-Horizon Outcome Label 口径透明化

已推进：

- 收口 fixed-horizon KPI 的命中率解释缺口：`ads_paper_trading_fixed_horizon_outcome_1m` 已经在 DDL 中用
  `outcome_label` 区分 `HIT`、`MISS` 与 `NEUTRAL`，但 `/api/cognition/kpi` 文档此前只列出
  `paperTradingFixedHorizonHitRate` 字段，没有说明 BUY / SELL / HOLD 的标签口径和 hit rate 分母。
- `API.md` 现在明确固定窗口 outcome label 语义：BUY 的 `return_bps > 0` 为 `HIT`、`< 0` 为 `MISS`、
  `= 0` 为 `NEUTRAL`；SELL 的 `return_bps < 0` 为 `HIT`、`> 0` 为 `MISS`、`= 0` 为 `NEUTRAL`；
  HOLD 仅 `return_bps = 0` 为 `HIT`，否则为 `MISS`。
- 同步说明 `paperTradingFixedHorizonHitRate` 以 `outcome_label='HIT'` 的样本数除以所有
  fixed-horizon outcome 样本数，不按收益非空样本另设分母。这样前端、报告和后续质量复盘不会把命中率误读为
  只在非零收益样本上计算，或把 HOLD 的微小波动误判为中性。
- 前端 `ModelOutcomePanel` 的“模拟盘信号”卡片同步展示“命中口径 outcome_label=HIT / 全部固定窗口样本”，
  避免页面只暴露 fixed-horizon 命中率数字而隐藏标签和分母。
- 收口 fixed-horizon 空样本透明度：后端在样本数为 0 时会返回 0 值字段，这是兼容当前 DTO 的空聚合表现，
  但这些 0 不代表真实命中率、收益或 MAE 为 0。`API.md` 已说明这一点，前端在
  `paperTradingFixedHorizonOutcomeCount=0` 时显示“固定窗口暂无回放样本 · 待 REALTIME_KLINE 1m entry/exit bar 闭合”，
  不再展示“命中 0.00% / 均收 +0.00 bps”等容易被误读的质量数字。
- 该治理不新增字段、不改 OpenAPI schema、不改变 DDL 计算、不改变模拟盘撮合，也不触发交易、参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先跑 `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 缺少 `BUY: return_bps > 0 为 HIT` 等 outcome label 口径说明。
- 补齐 `API.md` 后回跑同一命令，1 个测试通过。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js` 红灯，确认前端 fixed-horizon 行只显示
  “固定窗口 2 条 / 命中 50.00%”，没有展示 hit rate 标签和分母口径。
- 补齐 `ModelOutcomePanel` 展示后回跑同一命令，1 个前端测试通过。
- 按 TDD 继续为 `paperTradingFixedHorizonOutcomeCount=0` 增加前端红灯测试，确认 UI 会把空样本显示成
  “固定窗口 0 条 / 命中 0.00% · 1m 均收 +0.00 bps”。
- 实现无样本文案后回跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js`，2 个前端测试通过。
- 按 TDD 为 API 空样本语义补充文档契约测试，先跑
  `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 未说明样本数为 0 时 0 值只代表暂无完成回放样本；补齐后同一命令 1 个测试通过。

剩余：

- 当前 `NEUTRAL` 只覆盖 BUY / SELL 的精确零收益，HOLD 则仅精确零收益算 `HIT`。如果未来要引入 bps 容忍阈值、
  手续费后收益阈值或按品种波动率自适应阈值，必须先新增 DDL/API/前端/测试的统一口径，不能直接改现有 label 语义。
- 当前 hit rate 分母是所有 fixed-horizon outcome 样本；如果未来需要排除 `NEUTRAL` 的 adjusted hit rate，
  应新增独立字段并清楚命名，不能复用 `paperTradingFixedHorizonHitRate`。

### 2026-06-22：P4-6 Fixed-Horizon Readiness 状态透明化

已推进：

- 收口 fixed-horizon KPI 的另一个生产可信度缺口：此前 `ads_paper_trading_fixed_horizon_outcome_1m`
  查询失败、读模型缺失和真实无样本都会通过同一组 0 值返回到 API/前端。这样前端虽然可以避免把 0 解读为质量表现，
  但仍无法区分“还没有 completed replay 样本”和“ClickHouse read model 不可用”。
- `/api/cognition/kpi` 新增只读解释字段 `paperTradingFixedHorizonReadinessStatus` 与
  `paperTradingFixedHorizonReadinessReason`。状态枚举为 `READY`、`NO_SAMPLE`、`UNAVAILABLE`：
  `READY` 表示 fixed-horizon read model 查询成功且存在 completed 样本；`NO_SAMPLE` 表示查询成功但当前过滤范围内无完成样本；
  `UNAVAILABLE` 表示 read model 缺失或查询失败。
- Java 查询路径现在在 `queryPaperTradingFixedHorizonKpi` 中按 outcome count 和异常路径设置 readiness，并在
  `mergePaperTradingKpi` 以及最终 `getKpiReport` 响应 builder 中完整传播。异常路径仍保持 200 响应和 0 值兼容，
  但不再把不可用状态伪装成空样本。
- `OpenApiConfig` 为 `paperTradingFixedHorizonReadinessStatus` 固化 OpenAPI enum，并刷新
  `crypto-api-service/api-baseline/openapi-cognition-baseline.json`。`API.md` 同步解释这两个字段和 0 值降级占位语义。
- 前端 `ModelOutcomePanel` 识别 `UNAVAILABLE` 时显示“固定窗口读模型不可用 · fixed_horizon_read_model_unavailable”，
  不再显示“待 REALTIME_KLINE 1m entry/exit bar 闭合”，避免把基础设施/读模型问题误读为数据尚未闭合。
- 该治理不新增端点、不改变 DDL 计算、不改变模拟盘撮合、不触发交易、参数变更、通知发送或资金动作；新增字段只用于只读透明度解释。

验证范围：

- 按 TDD 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认 `CognitionKpiResponse` 缺少 readiness 字段；补字段后继续红灯，确认外层响应 builder 未传播状态；补齐传播后
  21 个 Java 测试通过。
- 按 TDD 先跑 `npm run test:unit -- src/components/ModelOutcomePanel.test.js` 红灯，确认 `UNAVAILABLE`
  会被显示成“暂无回放样本”；实现后 3 个前端测试通过。
- 按 TDD 先跑
  `python3 -m pytest tests/test_api_docs_contract.py::test_paper_trading_fixed_horizon_kpi_fields_are_documented_in_cognition_baseline -q`
  红灯，确认 `API.md` 与 OpenAPI baseline 未覆盖 readiness 字段；补齐 `API.md`、OpenAPI enum 和 cognition baseline 后
  1 个契约测试通过。
- 回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  cognition OpenAPI 契约测试通过并生成 head 快照，随后同步到 baseline。

剩余：

- fixed-horizon readiness 当前只描述 read model 查询状态，不等同于整体生产发布门禁。若未来要把 read model
  freshness、ClickHouse 延迟或 DDL 版本纳入状态，应新增更明确的 freshness/version 字段或 ReleaseGate 项，不能把所有问题压进
  `UNAVAILABLE`。
- 当前前端只在模拟盘信号卡片中展示 fixed-horizon readiness；若后续新增独立 fixed-horizon 明细表或趋势图，也必须复用同一状态字段，
  不得只显示 0 值指标。

### 2026-06-23：P4-6 Analysis 页 Fixed-Horizon Readiness 传播收口

已推进：

- 收口上一小节留下的前端真实数据流缺口：后端 `/api/cognition/kpi` 已返回
  `paperTradingFixedHorizonReadinessStatus` 与 `paperTradingFixedHorizonReadinessReason`，`ModelOutcomePanel`
  也能识别 `UNAVAILABLE`，但分析页中间层 `useAnalysisWorkbench` 只拷贝 fixed-horizon 数值、mode 与 risk type，
  没有把 readiness 字段写入 `decisionFeedbackKpi`。
- 这会导致真实分析页仍把读模型不可用吞成空字段，组件无法展示“固定窗口读模型不可用”，用户仍可能把 ClickHouse read model
  缺失误读为暂无回放样本。
- `useAnalysisWorkbench` 现在为 fixed-horizon readiness 设置默认 `NO_SAMPLE / no_completed_fixed_horizon_outcome`，
  并在应用 `/api/cognition/kpi` 响应时完整透传服务端状态与原因。该改动不新增 API、不改 OpenAPI baseline、不改后端聚合口径，
  只修复前端状态层传播。

验证范围：

- 按 TDD 先扩展 `Analysis.test.js`，让分析页 stub 显式读取 `feedbackKpi.paperTradingFixedHorizonReadinessStatus`
  与 `feedbackKpi.paperTradingFixedHorizonReadinessReason`，并让 mock KPI 返回
  `UNAVAILABLE / fixed_horizon_read_model_unavailable`。
- 先跑 `npm run test:unit -- src/views/Analysis.test.js` 红灯，确认页面文本中 fixed-horizon readiness 位置为空，
  说明 `useAnalysisWorkbench` 吞字段。
- 补齐 `useAnalysisWorkbench` 默认值与响应映射后，回跑同一命令，2 个前端视图测试通过。

剩余：

- 该切片只修复分析页数据流传播；如果后续新增独立 fixed-horizon 明细表、趋势图或 dashboard 卡片，仍必须复用同一
  readiness 字段，不能绕过 `decisionFeedbackKpi` 直接展示 0 值。

### 2026-06-23：P4-6 KPI Event 辅助路径异常隔离

已推进：

- 收口 KPI 事件入口的生产可信度缺口：`/api/cognition/kpi/event` 是 Agent Chat、告警 Why、Paper Trading 等质量闭环的辅助埋点入口，
  前端与接口注释都要求“失败不打扰用户主流程”。`KpiEventService` 已经能吞掉 ClickHouse 写入失败，但 controller 直接调用服务层，
  如果服务层自身抛出运行时异常，REST 接口仍会失败，破坏“质量埋点不可阻断主流程”的边界。
- `CognitionController.trackKpiEvent` 现在在 controller 层也隔离 `KpiEventService` 异常，返回成功响应并记录概要日志。
  日志只包含 `eventType`、`alertId`、`symbol` 与失败原因，不记录 `extra` payload，避免把证据详情或用户上下文写入降级日志。
- 该改动不新增 API、不改变事件 schema、不改变 ClickHouse 表结构、不触发交易/改参数/发消息等副作用；只把 P4-6 质量事件入口从
  “服务层容错”补强为“接口边界也容错”。

验证范围：

- 按 TDD 先新增 `CognitionControllerTest.trackKpiEventShouldNotBlockUserFlowWhenEventSinkFails`，mock
  `KpiEventService.recordRawEvent` 抛出 `RuntimeException("clickhouse unavailable")`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#trackKpiEventShouldNotBlockUserFlowWhenEventSinkFails -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认异常会从 controller 冒泡。
- 加 controller 层异常隔离后回跑同一命令，1 个 Java 测试通过。

剩余：

- 该切片只保证 KPI 事件写入失败不会阻断用户主流程；它不保证事件一定被持久化。若后续需要更强审计，应设计独立重试队列、
  死信告警或本地缓冲，并明确容量、幂等和敏感字段策略。

### 2026-06-23：P4-6 KPI Event Type 规范化

已推进：

- 收口 KPI 事件质量聚合的输入规范缺口：`KpiEventService.recordRawEvent` 之前只判断 `eventType.isBlank()`，
  但不会 trim。若上游传入 `"  agent_chat_response  "` 这类带空白的事件类型，事件会成功写入 ClickHouse，
  但后续 `/api/cognition/kpi` 里的 `countIf(event_type = 'agent_chat_response')` 无法计入，导致 Agent Chat、
  告警简报或模拟盘等质量事件在 read model 聚合中漏统。
- `KpiEventService` 现在统一 trim `eventType` 后再判断和入库，降级日志也使用规范化后的事件类型。
  该改动不新增事件类型、不改变表结构、不改变 API 契约，只保护已有 KPI 聚合口径不被输入空白污染。

验证范围：

- 按 TDD 先新增 `KpiEventServiceTest.recordRawEventShouldTrimEventTypeBeforeInsert`，构造
  `"  agent_chat_response  "` 事件类型并断言最终写入参数必须是 `"agent_chat_response"`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest#recordRawEventShouldTrimEventTypeBeforeInsert -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认当前实现会原样写入带空白的事件类型。
- 实现 trim 后回跑同一命令，1 个 Java 测试通过。

剩余：

- 当前只规范化 `eventType`，因为它直接决定现有 ClickHouse 聚合是否命中。`symbol`、`alertId` 等字段若未来需要更严格规范，
  应按各自业务语义单独定义大小写、空值、长度和脱敏规则，不能一刀切处理。

### 2026-06-25：P4-6 KPI Event Extra JSON 空值规范化

已推进：

- 收口 KPI 事件入口的另一个输入质量缺口：`KpiEventService.recordEvent(..., extra)` 在 `extra=null` 时会把
  `extra_json` 写成字符串 `"null"`，`recordRawEvent(..., extraJson)` 在调用方未传 extra 时还可能把 JDBC null
  传给 ClickHouse `String` 列。虽然这些事件的 `event_type` 仍有机会被统计，但后续大量
  `JSONExtract*` / `JSONHas` 聚合都默认 `extra_json` 是 JSON 对象，空值形态会降低 read model 的可解释性和入库稳定性。
- `KpiEventService` 现在把缺失或空白的 extra 统一规范化为 `{}`，保留已有非空 JSON payload 原样入库。
  该治理不解析、不改写业务字段，不新增事件类型、不改变表结构、不改变公开 API 契约；只保证“无额外上下文”的 KPI 事件也以稳定 JSON 对象形态进入质量闭环。
- 该改动继续保持 KPI 事件为辅助质量埋点：失败不阻断用户主流程，不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先新增 `KpiEventServiceTest.recordEventShouldPersistEmptyJsonObjectWhenExtraIsNull`，并先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest#recordEventShouldPersistEmptyJsonObjectWhenExtraIsNull -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧实现实际写入 `"null"` 而不是 `{}`。
- 补充 `KpiEventServiceTest.recordRawEventShouldPersistEmptyJsonObjectWhenExtraJsonIsMissing`，覆盖 `/api/cognition/kpi/event`
  直接缺失 `extra` 的 raw 写入路径。
- 实现后回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest#recordEventShouldPersistEmptyJsonObjectWhenExtraIsNull+recordRawEventShouldPersistEmptyJsonObjectWhenExtraJsonIsMissing -Dsurefire.failIfNoSpecifiedTests=false test`，
  2 个 Java 测试通过。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest,CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  26 个 Java 测试通过，覆盖 KPI 事件服务、`/api/cognition/kpi/event` 异常隔离与 controller 既有聚合行为。

剩余：

- 当前只规范化缺失或空白 extra 为 `{}`，不校验非空字符串是否为合法 JSON 对象。若未来要强制 `extra_json`
  只能是对象，应先定义非法 JSON 的处理策略、兼容已有前端 payload，并用契约测试覆盖，避免把辅助埋点变成主流程阻断点。

### 2026-06-25：P4-6 KPI Event Extra JSON 对象契约硬化

已推进：

- 收口上一小节留下的非空坏 payload 风险：`extra_json` 即使不为空，也可能是非法 JSON、数组、字符串或其他非对象 JSON。
  这些形态会让 `/api/cognition/kpi` 与 `ads_decision_trace_event` 中大量依赖对象字段的 `JSONExtract*` / `JSONHas`
  读模型聚合变得不可解释，甚至把“坏埋点 payload”误当成某类质量信号缺失。
- `KpiEventService.recordRawEvent` 现在只接受 JSON 对象形态的 `extra_json`；缺失、空白、非法 JSON 或非对象 JSON
  都规范化为 `{}` 后入库。合法 JSON 对象保留原始字段，不解析改写业务内容。
- `API.md` 同步明确 `/api/cognition/kpi/event.extra` 必须是 JSON 对象字符串，且服务端会把缺失、空白、非法 JSON 或非对象 JSON
  规范化为 `{}`；该处理只保护 KPI read model 稳定性，不阻断用户主流程，也不触发交易、策略参数变更、通知发送或资金动作。
- 该治理不新增公开 API、不改变 OpenAPI schema、不改变 ClickHouse 表结构、不改变既有事件类型；它只收紧原始事件辅助字段的可解析边界。

验证范围：

- 按 TDD 先新增 `KpiEventServiceTest.recordRawEventShouldPersistEmptyJsonObjectWhenExtraJsonIsInvalid` 与
  `KpiEventServiceTest.recordRawEventShouldPersistEmptyJsonObjectWhenExtraJsonIsNotObject`，并先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest#recordRawEventShouldPersistEmptyJsonObjectWhenExtraJsonIsInvalid+recordRawEventShouldPersistEmptyJsonObjectWhenExtraJsonIsNotObject -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧实现会把坏 JSON 与 JSON 数组原样写入 `extra_json`。
- 实现 JSON 对象规范化后回跑同一命令，2 个 Java 测试通过。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest,CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  28 个 Java 测试通过，覆盖 KPI 事件服务 6 个测试和 Cognition controller 22 个测试。
- 按 TDD 先新增 `tests/test_api_docs_contract.py::test_kpi_event_extra_json_object_contract_is_documented` 并先跑红灯，
  确认 `API.md` 未说明 `extra` 对象契约；补齐 API 文档后，同一测试 1 个通过，完整
  `python3 -m pytest tests/test_api_docs_contract.py -q` 为 20 个测试通过。

剩余：

- 当前策略选择“坏 extra 降级为空对象并保留事件”，优先保证辅助埋点不阻断主流程。若未来需要审计坏 payload 的比例，
  应新增安全计数或采样日志，但不能记录完整 `extra` 原文，避免把证据详情或用户上下文写入日志。

### 2026-06-25：P4-6 前端 KPI Extra 对象契约源头收口

已推进：

- 收口上一小节之后仍存在的前端源头风险：后端已能把非法或非对象 `extra_json` 降级为 `{}`，但前端
  `trackKpiEvent` 仍会把数组、非法 JSON 字符串或不可序列化对象发给 `/api/cognition/kpi/event`。
  这虽然不会阻断主流程，却会让后端兜底更频繁触发，并把原本可控的前端埋点契约退化为“靠后端吞坏 payload”。
- `crypto-frontend/src/api/cognition.js` 的 `normalizeKpiExtra` 现在只发送 JSON 对象字符串：合法对象字符串原样保留，
  普通对象序列化后发送；缺失、空白、非法 JSON、数组、字符串、数字、不可序列化对象等非对象形态统一发送 `{}`。
- 该治理不新增事件类型、不改变 API 路径、不改变后端 schema，也不改变“埋点失败不打扰用户主流程”的边界；价值在于把
  P4-6 质量事件的输入契约从前端源头就约束住，减少 read model 降级噪声。

验证范围：

- 按 TDD 先新增前端测试覆盖合法 JSON 对象字符串、数组 extra 与非法 JSON 字符串 extra，并先跑
  `npm run test:unit -- src/api/cognition.test.js` 红灯，确认旧实现会把数组写成 `[{...}]` 字符串、把坏 JSON 字符串原样发送。
- 实现前端对象契约规范化后回跑同一命令，`crypto-frontend/src/api/cognition.test.js` 8 个测试通过。

剩余：

- 前端与后端现在都会把坏 extra 降级为 `{}`，但目前没有单独统计“前端坏 payload 被降级”的比例。若未来需要治理埋点质量，
  应增加不含原文 payload 的计数指标，而不是记录完整 `extra`。

### 2026-06-25：P4-6 前端 KPI Event 调用边界容错

已推进：

- 收口前端 KPI helper 的辅助路径边界缺口：`trackKpiEvent(null)` 之前会同步读取 `payload.eventType` 并抛错，
  空白 `eventType` 也会继续尝试发请求；这与 P4-6 “KPI 埋点失败不打扰用户主流程”的边界不一致。
- 同时修复 `latencyMs=0` 被 `payload.latencyMs || null` 吞成 `null` 的问题。0ms 是有效测量值，丢失后会降低
  KPI 事件延迟统计的精度。
- `trackKpiEvent` 现在先规范化 `eventType`：缺失或空白时直接返回 resolved Promise，不发请求、不抛错；
  非空事件类型会 trim 后发送。`latencyMs` 与 `symbol` 改用 nullish 处理，避免把有效 0 值误判为空。
- 该治理不新增 API、不改变事件类型、不改变后端 schema，也不改变 “request 失败仅 devWarn 诊断、不打扰用户” 的既有行为。

验证范围：

- 按 TDD 新增 `crypto-frontend/src/api/cognition.test.js` 用例覆盖 `trackKpiEvent(null)`、空白 `eventType`
  与 `latencyMs=0`。先跑 `npm run test:unit -- src/api/cognition.test.js` 红灯，确认旧实现会同步抛错、发送空事件请求、
  并把 0ms 改成 `null`。
- 实现后回跑同一命令，`crypto-frontend/src/api/cognition.test.js` 11 个测试通过。

剩余：

- 当前只在公共 helper 层固定辅助埋点的调用边界；业务组件仍需要保证传入的 `decisionTraceId`、`decisionTriggerTimestamp`
  等语义字段完整。后续若发现某个组件漏传 trace 锚点，应继续按组件级 characterization test 小步收口。

### 2026-06-25：P4-6 KPI Event Extra JSON 降级计数

已推进：

- 收口上一小节留下的埋点质量可观测性缺口：后端与前端已经把非法或非对象 `extra_json` 降级为 `{}`，但此前无法知道这类降级发生了多少次。
  这会让上游组件长期发送坏 payload 的问题被静默吞掉，后续排查 `/api/cognition/kpi` 或统一建议级 read model 指标缺口时缺少入口信号。
- `KpiEventService` 现在注册 Micrometer counter `kpi.event.extra_json.normalized{reason="invalid_or_non_object"}`。
  只有非空但非法 JSON 或非对象 JSON 被降级时计数；缺失/空白 extra 表示“无额外上下文”，仍规范化为 `{}`，但不计入坏 payload 指标。
- 降级日志只记录异常概要，不记录完整 `extra` 原文；计数器也只使用低基数 `reason` 标签，避免把证据详情、用户上下文或高基数字段暴露到日志/指标系统。
- 该治理不新增公开 API、不改变 OpenAPI baseline、不改变 ClickHouse 表结构、不改变事件类型，不触发交易、策略参数变更、通知发送或资金动作。
  价值在于让 P4-6 辅助埋点的输入质量从“仅能兜底”推进到“可度量、可审查”。

验证范围：

- 按 TDD 先新增 `KpiEventServiceTest.recordRawEventShouldCountInvalidExtraJsonWithoutRecordingPayload`，并先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest#recordRawEventShouldCountInvalidExtraJsonWithoutRecordingPayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧构造器没有 `MeterRegistry`，新的降级计数契约尚不存在。
- 实现 Micrometer counter 后回跑同一命令，1 个 Java 测试通过，覆盖非法 JSON 与 JSON 数组各计数 1 次、合法 JSON 对象不计数。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest,CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  29 个 Java 测试通过，覆盖 KPI 事件服务 7 个测试和 Cognition controller 22 个测试。

剩余：

- 当前只统计后端实际降级次数，不按 `eventType`、`symbol`、`alertId` 或调用组件打标签，避免高基数和敏感上下文泄露。
  如果未来确实需要定位具体来源，应先定义低基数来源枚举和脱敏策略，再扩展指标标签。

### 2026-06-25：P4-6 KPI Event Map Extra 序列化失败保事件

已推进：

- 收口上一小节之后仍存在的后端事件丢失风险：`KpiEventService.recordEvent(..., Map extra)` 是 Java 侧服务写入
  `alert_brief_generated` 等质量事件的入口。此前只要 `extra` 中出现循环引用或其他 Jackson 无法序列化的对象，整个
  KPI 事件会被 catch 后仅写 fallback log，ClickHouse 不会留下这条事件事实。
- 这与 P4-6 的目标冲突：坏 extra 应该降级为 `{}` 并可度量，而不是让建议、反馈或简报事件从质量闭环中消失。
- `KpiEventService` 现在把 Map 序列化失败降级为 `{}` 后继续调用 `recordRawEvent` 入库，并复用
  `kpi.event.extra_json.normalized` 指标，以低基数 `reason="serialization_failed"` 计数。
- 降级日志只保留异常类型，不再把 Jackson 的长引用链或 payload 细节写入日志，避免证据详情、用户上下文或异常对象结构泄露到日志系统。
- 该治理不新增公开 API、不改变 OpenAPI baseline、不改变 ClickHouse 表结构、不改变事件类型，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 先新增 `KpiEventServiceTest.recordEventShouldPersistEmptyJsonObjectWhenExtraSerializationFails`，构造 self-referential
  `Map` 作为 `extra`，并先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest#recordEventShouldPersistEmptyJsonObjectWhenExtraSerializationFails -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧实现没有任何 ClickHouse 写入调用，整条事件被丢弃。
- 实现序列化失败降级后回跑同一命令，1 个 Java 测试通过，覆盖事件仍写入、`extra_json={}`、`serialization_failed`
  计数为 1。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest,CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  30 个 Java 测试通过，覆盖 KPI 事件服务 8 个测试和 Cognition controller 22 个测试。

剩余：

- 该切片只保证 Java Map extra 序列化失败时不丢事件；如果未来要进一步定位是哪类服务源头产生坏 Map，应先定义低基数来源标签或受控审计字段，
  不能直接把任意 `extra` 内容、异常引用链或业务对象结构写入日志。

### 2026-06-25：P4-6 前端 KPI Extra 降级安全诊断

已推进：

- 收口前端源头仍然过静默的问题：`trackKpiEvent` 已经能把数组、非法 JSON 字符串或不可序列化对象降级为 `{}`，
  但降级发生在前端时没有任何诊断信号。这样后端虽然能兜底并计数，前端具体调用点仍可能长期发送坏 `extra` 而无人察觉。
- `crypto-frontend/src/api/cognition.js` 现在让 `normalizeKpiExtra` 同时返回规范化值和低基数原因；
  当且仅当发生坏 payload 降级时，`trackKpiEvent` 通过 `devWarn` 写入安全诊断：
  `eventType` 与 `reason`，不包含 `extra` 原文、`alertId`、`symbol` 或任何证据/用户上下文。
- 当前原因包括 `invalid_json_string`、`non_object_json` 与 `serialization_failed`，与后端降级指标保持同一类语义，
  便于定位前端源头和后端计数之间的偏差。
- 该治理不新增 API、不改变后端 schema、不改变 ClickHouse 表结构、不触发交易、策略参数变更、通知发送或资金动作；
  价值在于把 P4-6 KPI 事件的前端源头质量从“只会吞掉坏 extra”推进到“可诊断、但不泄露 payload”。

验证范围：

- 按 TDD 新增 `crypto-frontend/src/api/cognition.test.js` 用例覆盖数组 extra 与非法 JSON 字符串 extra 的降级诊断，并先跑
  `npm run test:unit -- src/api/cognition.test.js` 红灯，确认旧实现不会调用 `devWarn`。
- 实现后回跑同一命令，`crypto-frontend/src/api/cognition.test.js` 13 个测试通过。
- 测试同时断言诊断调用不包含构造的 `must-not-log` 原始 payload 内容，避免为了可诊断性牺牲证据/用户上下文安全。

剩余：

- 当前前端诊断是开发/运行日志级信号，不是 Prometheus 指标，也不做采样聚合。若未来发现坏 extra 降级频率高，
  应优先通过后端低基数指标和具体前端调用点测试定位，而不是把完整 payload 上报到远端日志。

### 2026-06-25：P4-6 KPI Event Controller 降级日志脱敏

已推进：

- 收口 KPI 事件入口的另一处日志边界风险：`CognitionController.trackKpiEvent` 在服务层抛异常时会降级返回成功，
  但此前日志 `reason` 直接使用 `e.getMessage()`。如果下游异常 message 拼入了 payload、SQL 片段或业务对象内容，
  controller 层会把这些内容写入日志。
- 这与前几节“坏 extra 不记录原文”“辅助埋点失败不打扰主流程”的边界不一致。P4-6 需要保留质量事件入口的可诊断性，
  但不能把证据详情、用户上下文或坏 payload 原文带进日志。
- `CognitionController.trackKpiEvent` 现在只记录异常类型 `e.getClass().getSimpleName()` 作为 reason，继续保留
  `eventType`、`alertId`、`symbol` 这组低成本定位字段，不记录异常 message 或 `extra` 原文。
- 该治理不新增 API、不改变 OpenAPI baseline、不改变 ClickHouse 表结构、不改变事件类型，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增 `CognitionControllerTest.trackKpiEventShouldNotLogEventExtraWhenEventSinkFails`，让 mock
  `KpiEventService.recordRawEvent` 抛出包含 `must-not-log` 的异常 message，并用 Logback `ListAppender` 捕获 controller 日志。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=CognitionControllerTest#trackKpiEventShouldNotLogEventExtraWhenEventSinkFails -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会写出 `must-not-log`。
- 改为记录异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`。

剩余：

- 该切片只治理 `/api/cognition/kpi/event` controller 降级日志；其他 API 边界如果直接记录异常 message，仍需按具体业务和敏感字段风险逐处审查。
  不应全局机械替换，因为有些错误 message 是面向用户或运维的明确契约，需要先区分安全边界。

### 2026-06-25：P4-6 KPI Event Service 写入失败 Debug 日志脱敏

已推进：

- 继续收口 KPI 事件链路的日志边界风险：controller 层已经不记录异常 message，但 `KpiEventService.recordRawEvent`
  在 ClickHouse 写入失败时，debug 日志仍使用 `e.getMessage()`。如果 JDBC、驱动或测试替身把 SQL 参数、业务对象或
  `extra_json` payload 拼进异常 message，debug 日志会绕过前面已经完成的 `extra_json` 规范化和 controller 脱敏。
- 这与 P4-6 的质量事件原则冲突：辅助埋点失败不能打断用户主流程，也不能把证据详情、用户上下文、坏 payload 或 SQL 参数
  写入日志系统。
- `KpiEventService.recordRawEvent` 的写入失败 debug 日志现在只记录异常类型 `e.getClass().getSimpleName()`，
  info 级降级日志继续保留低成本定位字段 `eventType`、`alertId`、`symbol`、`latencyMs`、`clientTs`，
  不记录异常 message 或 `extra_json` 原文。
- 该治理不新增 API、不改变 OpenAPI baseline、不改变 ClickHouse 表结构、不改变 KPI event schema，也不触发交易、
  策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增 `KpiEventServiceTest.recordRawEventShouldNotLogWriteFailurePayloadInDebugMessage`，让 mock
  `JdbcTemplate.update` 抛出包含 `must-not-log` 的异常 message，并用 Logback `ListAppender` 在 DEBUG 级别捕获
  `KpiEventService` 日志。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest#recordRawEventShouldNotLogWriteFailurePayloadInDebugMessage -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧实现会输出 `KPI event write failed: clickhouse failed for payload must-not-log`。
- 改为记录异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=KpiEventServiceTest,CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  32 个 Java 测试通过，覆盖 KPI 事件服务 9 个测试和 Cognition controller 23 个测试。
- 回跑 `PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py -q`，20 个测试通过。
- 回跑 `PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_p4_architecture_contract.py -q`，11 个测试通过。
- `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该切片只治理 KPI event service 写入失败 debug 日志；更宽范围的异常 message 日志仍需按业务上下文逐处审查。
  后续不应做无差别全局替换，而应优先覆盖携带用户输入、证据 payload、SQL 参数、token、密钥或交易上下文的边界。

### 2026-06-25：P4-5/P4-6 ClickHouse 查询异常 Message 脱敏

已推进：

- 收口数据查询边界的默认异常 message 泄露风险：`ClickHouseQueryException(String sqlKey, Throwable cause)` 此前会把
  `cause.getMessage()` 直接拼进自身 message。ClickHouse/JDBC 底层异常 message 可能包含 SQL 片段、查询参数、token、
  payload 或业务上下文；一旦上层日志、异常处理或测试辅助读取 `exception.getMessage()`，这些内容就可能绕过 API 层的通用错误响应脱敏。
- `ClickHouseQueryException` 现在保留 `sqlKey` 和原始 `cause` 链，但默认 message 只包含底层异常类型
  `cause.getClass().getSimpleName()`，不再复制底层 message。`GlobalExceptionHandler.handleClickHouseQuery` 仍可通过
  cause 类型判断 timeout / unavailable / generic 语义，不影响现有 HTTP 状态码映射。
- 该治理不新增公开 API、不改变 OpenAPI baseline、不改变 ClickHouse 查询 SQL、不改变用户可见错误文案，也不触发交易、
  策略参数变更、通知发送或资金动作。价值在于把数据查询失败从“可能携带底层 SQL/payload 的异常文本”推进到
  “保留诊断键和异常类型、敏感细节留在 cause 链和受控堆栈”的边界。

验证范围：

- 按 TDD 新增 `ClickHouseQueryExceptionTest.constructorShouldNotExposeCauseMessageContainingSqlOrPayload`，构造包含
  `SELECT *`、`payload` 与 `must-not-log` 的底层异常 message。
- 首次运行目标测试时失败在异常 message 缺少异常类型；调整断言顺序后再次运行同一命令红灯，确认旧实现会把
  `must-not-log` 泄入 `ClickHouseQueryException.getMessage()`。
- 改为只记录异常类型后回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseQueryExceptionTest#constructorShouldNotExposeCauseMessageContainingSqlOrPayload -Dsurefire.failIfNoSpecifiedTests=false test`，
  1 个 Java 测试通过。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  25 个 Java 测试通过，覆盖异常类、全局异常处理器、Kline 查询仓储和 ClickHouse repository limit 行为。

剩余：

- 该切片只治理 `ClickHouseQueryException` 默认 message；扫描中仍能看到部分仓储、source impl 与通用异常处理日志直接记录
  `e.getMessage()`。后续应按“是否可能携带用户输入、SQL 参数、证据 payload、token/secret 或交易上下文”逐处加测试治理，
  不做机械全局替换。

### 2026-06-25：P4-5/P4-6 Kline Canonical Fallback 日志脱敏

已推进：

- 继续收口上一小节留下的数据查询日志风险：`ClickHouseKlineRepository` 的 canonical Kline 查询失败后会回退 legacy 表，
  这是正常运行降级路径，但此前 warn 日志直接记录 `e.getMessage()`。如果底层 ClickHouse/JDBC 异常 message 包含 SQL、
  token、查询参数或 payload，warn 级运行日志会泄露这些内容。
- `ClickHouseKlineRepository` 现在对 canonical → legacy fallback 相关 warn 日志使用低基数异常类型
  `e.getClass().getSimpleName()`，包括 canonical K 线、最新 K 线、批量最新 K 线、24h 统计和 N 分钟前价格的 fallback。
- fallback 行为保持不变：canonical 查询失败时继续回退 legacy 表；只改变日志中的失败原因表达，不改变 SQL、返回值、
  API 契约、OpenAPI baseline、ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 价值在于把“可用性优先的正常降级日志”从可能泄露底层 SQL/payload，推进到只暴露 `symbol`、`interval`/窗口和异常类型，
  让生产日志更适合长期保留与审计。

验证范围：

- 按 TDD 新增
  `ClickHouseKlineRepositoryTest.queryLatestCanonicalKlinesBatchShouldNotLogCanonicalFailurePayloadWhenFallbackToLegacy`，
  让 canonical 查询抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，同时 mock legacy 查询返回成功。
- 首次运行目标测试时失败在缺少异常类型；调整断言顺序后再次运行同一命令红灯，确认旧 warn 日志会输出
  `SELECT * FROM dws_kline_1m WHERE token='must-not-log' AND payload='{secret}'`。
- 改为记录异常类型后回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest#queryLatestCanonicalKlinesBatchShouldNotLogCanonicalFailurePayloadWhenFallbackToLegacy -Dsurefire.failIfNoSpecifiedTests=false test`，
  1 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  26 个 Java 测试通过，覆盖 Kline 仓储 fallback、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 Kline canonical fallback warn 日志；同一仓储内 legacy 查询失败、source impl 查询失败和通用异常处理器中仍有
  `e.getMessage()` 使用点。后续应继续按“正常降级路径、可能进入长期日志、可能携带用户输入/SQL/payload”的优先级逐处收口。

### 2026-06-25：P4-5/P4-6 Kline Legacy Batch 最新价日志脱敏

已推进：

- 继续收口同一仓储内 legacy 查询失败日志风险：`ClickHouseKlineRepository.queryLatestKlinesBatch` 是批量读取最新 K 线的高频路径，
  查询失败时会返回空 `Map` 做降级，但此前 warn 日志直接记录 `e.getMessage()`。如果底层 ClickHouse/JDBC 异常 message 拼入
  SQL、token、查询参数或 payload，运行日志会泄露这些内容。
- `queryLatestKlinesBatch` 现在和 canonical fallback 一样，只记录低基数异常类型 `e.getClass().getSimpleName()`，
  保留 `interval` 这个排查维度，不记录底层异常 message。
- 降级行为保持不变：legacy 批量最新 K 线查询失败时仍返回空结果，不改变 SQL、返回值、API 契约、OpenAPI baseline、
  ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 价值在于把高频读路径的失败日志从“可能携带底层 SQL/payload”推进到“保留查询维度和异常类型”，让生产日志更适合长期留存和审计。

验证范围：

- 按 TDD 新增
  `ClickHouseKlineRepositoryTest.queryLatestKlinesBatchShouldNotLogLegacyFailurePayloadWhenReturningEmptyRows`，
  让 legacy 批量查询抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest#queryLatestKlinesBatchShouldNotLogLegacyFailurePayloadWhenReturningEmptyRows -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧 warn 日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为记录异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`、
  `payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  27 个 Java 测试通过，覆盖 Kline 仓储 legacy/canonical 失败日志、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 legacy 批量最新 K 线失败 warn 日志；同一仓储内单 symbol 最新 K 线、time-offset K 线、open price、
  24h stats、batch open price，以及 source impl 与通用异常处理器中仍有 `e.getMessage()` 使用点。
  后续继续按“高频路径、长期日志、可能携带用户输入/SQL/payload”的风险顺序逐处用测试收口。

### 2026-06-25：P4-5/P4-6 Kline Legacy 单标的最新价日志脱敏

已推进：

- 继续治理同一风险族中的单交易对最新 K 线读取：`ClickHouseKlineRepository.queryLatestKline` 是 legacy 表单标的最新价查询路径，
  查询失败时返回 `null` 降级，但此前 `error` 日志直接记录 `e.getMessage()` 并传入完整 `Throwable`。
  这比普通格式化 message 风险更高，因为堆栈首行也会携带底层异常 message，可能泄露 SQL、token、查询参数或 payload。
- `queryLatestKline` 现在只记录 `failureReason(e)` 返回的低基数异常类型，不再记录底层异常 message，也不把完整异常对象传给日志。
- 行为保持不变：查询失败仍返回 `null`，不改变 SQL、返回值、API 契约、OpenAPI baseline、ClickHouse schema，
  也不触发交易、策略参数变更、通知发送或资金动作。
- 价值在于把基础行情读取失败日志从“可能在 message 与 stack trace 双重泄露底层细节”推进到只暴露异常类型，
  让生产日志更适合长期保存、审计与跨团队排查。

验证范围：

- 按 TDD 新增
  `ClickHouseKlineRepositoryTest.queryLatestKlineShouldNotLogLegacyFailurePayloadWhenReturningNull`，
  让 legacy 单标的最新 K 线查询抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，
  并把 Logback formatted message 与 throwable proxy message 一并纳入断言。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest#queryLatestKlineShouldNotLogLegacyFailurePayloadWhenReturningNull -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`、
  `payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  28 个 Java 测试通过，覆盖 Kline 仓储 legacy/canonical 失败日志、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理单标的最新 K 线 legacy 查询失败日志；同一仓储内 time-offset K 线、open price、24h stats、
  batch open price，以及 source impl 与通用异常处理器中仍有 `e.getMessage()` 或完整 throwable 日志点。
  后续继续按“是否高频、是否长期留存、是否可能携带用户输入/SQL/payload/secret”的风险顺序逐处推进。

### 2026-06-25：P4-5/P4-6 Kline Legacy 24h Statistics 日志脱敏

已推进：

- 继续治理 Kline legacy 读路径中 error 级日志的敏感信息泄露风险：`query24hStatistics` 与
  `query24hStatisticsBatch` 在 ClickHouse 查询失败时返回空 `Map` 降级，但此前日志同时记录 `e.getMessage()`
  并传入完整 `Throwable`，底层 JDBC/ClickHouse 异常 message 可能在格式化日志和堆栈首行中泄露 SQL、token、
  查询参数或 payload。
- 这两个 24h statistics 失败日志现在只记录 `failureReason(e)` 返回的异常类型，不再记录底层异常 message，
  也不把完整异常对象传给日志。
- 行为保持不变：单标的与批量 24h 统计查询失败时仍返回空 `Map`，不改变 SQL、返回值、API 契约、OpenAPI baseline、
  ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 价值在于把常用行情统计失败日志从“可能泄露底层查询细节”推进到“只暴露异常类型”，继续提高生产日志长期留存和审计安全性。

验证范围：

- 按 TDD 新增
  `ClickHouseKlineRepositoryTest.query24hStatisticsShouldNotLogFailurePayloadWhenReturningEmptyMap` 与
  `ClickHouseKlineRepositoryTest.query24hStatisticsBatchShouldNotLogFailurePayloadWhenReturningEmptyMap`，
  让单标的和批量 legacy 24h 查询分别抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，
  并把 Logback formatted message 与 throwable proxy message 一并纳入断言。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest#query24hStatisticsShouldNotLogFailurePayloadWhenReturningEmptyMap+query24hStatisticsBatchShouldNotLogFailurePayloadWhenReturningEmptyMap -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，2 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`、
  `payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  30 个 Java 测试通过，覆盖 Kline 仓储 legacy/canonical 失败日志、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 legacy 24h statistics 两条 error 日志；同一仓储内 time-offset K 线、open price、batch open price
  仍有 `e.getMessage()` 使用点。通用异常处理器测试输出中仍能看到故意构造的异常堆栈，后续应独立评估是否需要改变
  `GlobalExceptionHandler` 的 error 级日志策略，避免和仓储局部降级日志混为一谈。

### 2026-06-25：P4-5/P4-6 Kline Legacy Time Offset / Open Price 日志脱敏

已推进：

- 收口 `ClickHouseKlineRepository` 内最后一组 legacy 读取失败日志：`queryKlineByTimeOffset`、`getOpenPriceBefore`
  与 `getOpenPriceBeforeBatch` 此前都在降级返回 `null` 或空 `Map` 时记录 `e.getMessage()`。
  底层 JDBC/ClickHouse 异常 message 可能包含 SQL、token、查询参数或 payload，进入长期运行日志后会削弱 P4-5/P4-6 的生产日志边界。
- 三处日志现在统一记录 `failureReason(e)` 返回的低基数异常类型；单标的路径还把日志里的 symbol 改为已规范化的 `dbSymbol`，
  避免记录原始输入形态。
- 行为保持不变：time-offset K 线失败仍返回 `null`，单标的 open price 失败仍返回 `null`，批量 open price 失败仍返回空 `Map`；
  不改变 SQL、返回值、API 契约、OpenAPI baseline、ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 完成本切片后，`ClickHouseKlineRepository` 内部扫描 `e.getMessage()` 已无命中；该仓储的 Kline 查询失败日志不再直接复制底层异常 message。

验证范围：

- 按 TDD 新增
  `ClickHouseKlineRepositoryTest.queryKlineByTimeOffsetShouldNotLogFailurePayloadWhenReturningNull`、
  `ClickHouseKlineRepositoryTest.getOpenPriceBeforeShouldNotLogFailurePayloadWhenReturningNull` 与
  `ClickHouseKlineRepositoryTest.getOpenPriceBeforeBatchShouldNotLogFailurePayloadWhenReturningEmptyMap`，
  分别让三条 legacy 路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest#queryKlineByTimeOffsetShouldNotLogFailurePayloadWhenReturningNull+getOpenPriceBeforeShouldNotLogFailurePayloadWhenReturningNull+getOpenPriceBeforeBatchShouldNotLogFailurePayloadWhenReturningEmptyMap -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，3 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`、
  `payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  33 个 Java 测试通过，覆盖 Kline 仓储 legacy/canonical 失败日志、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- 回跑 `rg -n "e\\.getMessage\\(\\)" crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseKlineRepository.java`，
  无输出，确认该仓储内同类直接 message 日志点清零。

剩余：

- 该切片只完成 `ClickHouseKlineRepository` 内部同类日志治理；报告前文已指出 source impl、其他仓储与
  `GlobalExceptionHandler` 仍需独立按风险分层审查。尤其通用异常处理器当前测试会输出完整异常堆栈，
  是否应调整为异常类型/受控 trace id，需要单独设计用户可诊断性与日志脱敏之间的边界，不能机械套用仓储降级策略。

### 2026-06-25：P4-5/P4-6 ClickHouse Metadata Repository 日志脱敏

已推进：

- 继续治理 ClickHouse 读仓储的生产日志边界：`ClickHouseMetadataRepository` 的 `querySymbolList`、
  `countKlineData` 与 `countKlineBySymbol` 是市场交易对列表和 K 线统计的基础元数据路径，失败时会降级返回空列表或 0。
  此前三处 error 日志同时记录 `e.getMessage()` 并传入完整 `Throwable`，底层 JDBC/ClickHouse 异常 message
  可能在 formatted message 或堆栈首行中泄露 SQL、token、查询参数或 payload。
- 三处日志现在统一只记录 `failureReason(e)` 返回的异常类型，不再记录底层异常 message，也不把完整异常对象传给日志。
- 行为保持不变：交易对列表失败仍返回空列表，K 线总数/单交易对数量失败仍返回 0；不改变 SQL、返回值、API 契约、
  OpenAPI baseline、ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 价值在于把市场基础元数据失败日志从“可能泄露底层查询细节”推进到“只暴露异常类型”，延续 Kline 仓储已经收口的生产日志安全边界。

验证范围：

- 按 TDD 新增
  `ClickHouseMetadataRepositoryTest.querySymbolListShouldNotLogFailurePayloadWhenReturningEmptyList`、
  `ClickHouseMetadataRepositoryTest.countKlineDataShouldNotLogFailurePayloadWhenReturningZero` 与
  `ClickHouseMetadataRepositoryTest.countKlineBySymbolShouldNotLogFailurePayloadWhenReturningZero`，
  分别让三条 metadata 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，
  并把 Logback formatted message 与 throwable proxy message 一并纳入断言。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseMetadataRepositoryTest#querySymbolListShouldNotLogFailurePayloadWhenReturningEmptyList+countKlineDataShouldNotLogFailurePayloadWhenReturningZero+countKlineBySymbolShouldNotLogFailurePayloadWhenReturningZero -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，3 个 Java 测试通过，日志包含 `RuntimeException`，不再包含 `must-not-log`、
  `payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  43 个 Java 测试通过，覆盖 metadata/Kline 仓储失败日志、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 `ClickHouseMetadataRepository`；`ClickHouseDqRepository`、`ClickHouseArbitrageRepository`、
  `FeatureModelRepository`、source impl 与部分 service/controller 中仍有 `e.getMessage()` 日志点。后续仍需按
  “是否长期留存、是否携带 SQL/payload/user input/secret、是否是正常降级路径”的优先级逐处加测试治理。

### 2026-06-25：P4-5/P4-6 GlobalExceptionHandler 5xx 日志脱敏

已推进：

- 收口上一小节留下的通用异常处理器日志风险：`GlobalExceptionHandler` 对用户响应已经隐藏内部细节，但
  `NullPointerException`、`ClickHouseQueryException`、`DataAccessResourceFailureException`、timeout 与兜底
  `Exception` 路径此前仍会在 error 日志中记录 `e.getMessage()` 并传入完整 `Throwable`。
  底层异常 message 或 cause 链可能携带 SQL、token、查询参数、证据 payload 或业务上下文。
- 这些 server-side 5xx/503/504 兜底日志现在只记录异常类型和受控字段：
  `type=...`，ClickHouse 额外保留 `sqlKey` 与 cause 类型。日志不再复制底层异常 message，也不再写出完整 throwable proxy 链。
- 用户可见响应保持不变：NPE 仍返回 500 通用数据异常，ClickHouse timeout/unavailable/generic 仍映射到
  504/503/500，DataAccess unavailable 仍返回 503，timeout 仍返回 504，兜底 Exception 仍返回 500。
- 本切片不触碰参数校验、业务异常、认证鉴权等 4xx/业务语义路径，因为那些路径的 message 经常就是用户输入错误或业务契约，
  需要单独定义“日志可诊断性 vs 输入脱敏”的策略，不能和 server-side 5xx 兜底混为一谈。

验证范围：

- 按 TDD 新增
  `GlobalExceptionHandlerTest.handleNullPointerShouldNotLogSensitiveExceptionMessage`、
  `handleExceptionShouldNotLogSensitiveExceptionMessage`、
  `handleDataAccessUnavailableShouldNotLogSensitiveExceptionMessage`、
  `handleTimeoutShouldNotLogSensitiveExceptionMessage` 与
  `handleClickHouseQueryShouldNotLogSensitiveCauseMessage`，用包含 `SELECT *`、`payload` 与
  `must-not-log` 的异常 message/cause 驱动。
- 测试捕获 Logback formatted message 和 throwable proxy cause 链，避免出现“格式化日志脱敏，但堆栈首行仍泄露”的假修复。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=GlobalExceptionHandlerTest#handleNullPointerShouldNotLogSensitiveExceptionMessage+handleExceptionShouldNotLogSensitiveExceptionMessage+handleDataAccessUnavailableShouldNotLogSensitiveExceptionMessage+handleTimeoutShouldNotLogSensitiveExceptionMessage+handleClickHouseQueryShouldNotLogSensitiveCauseMessage -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型/受控字段后回跑同一命令，5 个 Java 测试通过，日志包含
  `NullPointerException`、`RuntimeException`、`DataAccessResourceFailureException`、`QueryTimeoutException` 与
  `ClickHouseQueryException`，不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=GlobalExceptionHandlerTest,ClickHouseQueryExceptionTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  21 个 Java 测试通过，覆盖全局异常响应格式、状态码、ClickHouse 异常 message 脱敏与新增日志边界。

剩余：

- `GlobalExceptionHandler` 中仍有若干 `warn` 级 `e.getMessage()`：请求体解析、认证鉴权、业务异常、数据校验与非法参数。
  这些路径有些会把 message 返回给用户，有些只进日志；后续应按“是否包含用户输入、是否进入长期日志、是否属于业务契约”
  单独分层治理，不能为了清零 `getMessage()` 而破坏现有 4xx/业务错误可诊断性。

### 2026-06-25：P4-5/P4-6 GlobalExceptionHandler 4xx 安全边界日志脱敏

已推进：

- 在上一轮 5xx/503/504 日志脱敏基础上，继续收口 `GlobalExceptionHandler` 中“用户响应已经是通用文案”的
  4xx 安全边界日志：请求体 JSON 解析失败、`AccessDeniedException` 鉴权失败与 `AuthenticationException`
  认证失败。
- 这三条路径此前不会把内部异常 message 返回给前端，但 warn 日志仍直接记录 `e.getMessage()`。
  解析器、认证链或安全框架异常 message 可能携带请求体片段、token、SQL-like payload 或调试上下文，
  长期留存后会削弱 P4 的生产日志边界。
- 三处日志现在只记录异常类型 `type=...`，保留基本诊断能力，不再复制异常 message，也不改变用户响应。
- 行为保持不变：JSON 解析失败仍返回 400 通用请求体格式错误，拒绝访问仍返回 403 通用权限不足，
  认证失败仍返回 401 通用重新登录提示；不改变 API 契约、OpenAPI baseline、鉴权策略、路由或业务错误码。

验证范围：

- 按 TDD 新增
  `GlobalExceptionHandlerTest.handleNotReadableShouldNotLogSensitiveParserMessage`、
  `handleAccessDeniedShouldNotLogSensitiveExceptionMessage` 与
  `handleAuthenticationShouldNotLogSensitiveExceptionMessage`，用包含 `SELECT *`、`payload` 与
  `must-not-log` 的异常 message 驱动。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=GlobalExceptionHandlerTest#handleNotReadableShouldNotLogSensitiveParserMessage+handleAccessDeniedShouldNotLogSensitiveExceptionMessage+handleAuthenticationShouldNotLogSensitiveExceptionMessage -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，3 个 Java 测试通过，日志分别包含
  `HttpMessageNotReadableException`、`AccessDeniedException` 与 `InsufficientAuthenticationException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=GlobalExceptionHandlerTest,ClickHouseQueryExceptionTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  24 个 Java 测试通过，覆盖全局异常响应格式、状态码、5xx/4xx 日志脱敏与 ClickHouse 查询异常 message 脱敏。

剩余：

- 当前 `GlobalExceptionHandler` 仍保留业务异常、数据校验异常与非法参数异常的 `e.getMessage()` 使用点。
  这些 message 同时参与 API 响应，属于业务契约与用户纠错语义，后续不能以“清零 getMessage”为目标机械修改；
  应单独设计受控错误码、可公开字段、输入截断/脱敏与 trace id 关联策略，再用契约测试锁住前端兼容性。

### 2026-06-25：P4-5/P4-6 GlobalExceptionHandler 业务/校验日志脱敏

已推进：

- 收口上一小节留下的业务/校验类日志边界：`BusinessException`、`DataValidationException` 与
  `IllegalArgumentException` 的 message 仍需要作为 API 响应返回给调用方，用于前端展示和用户纠错；
  但这些 message 不必原样进入长期运行日志。
- 三条路径此前 warn 日志直接记录 `e.getMessage()`。如果上游把 SQL-like payload、token、查询参数、
  策略名或用户输入拼入异常 message，日志会复制这些内容并扩大审计面。
- 现在日志层只记录低风险诊断字段：业务异常保留 `bizCode/status/type`，数据校验和非法参数保留异常类型。
  API 响应中的 message 完全保持原有语义，不改变前端可见错误、不改变 HTTP 状态、不改变业务错误码。
- 完成本切片后，`GlobalExceptionHandler` 内对 `e.getMessage()` 的使用只剩响应构造，不再出现在日志格式化参数中；
  这不是机械清零 message，而是把“对用户公开的错误语义”和“长期留存日志字段”分离。

验证范围：

- 按 TDD 新增
  `GlobalExceptionHandlerTest.handleBusinessShouldNotLogSensitiveMessageButKeepResponseMessage`、
  `handleDataValidationShouldNotLogSensitiveMessageButKeepResponseMessage` 与
  `handleIllegalArgumentShouldNotLogSensitiveMessageButKeepResponseMessage`，用包含 `SELECT *`、`payload` 与
  `must-not-log` 的 message 驱动。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=GlobalExceptionHandlerTest#handleBusinessShouldNotLogSensitiveMessageButKeepResponseMessage+handleDataValidationShouldNotLogSensitiveMessageButKeepResponseMessage+handleIllegalArgumentShouldNotLogSensitiveMessageButKeepResponseMessage -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为低风险诊断字段后回跑同一命令，3 个 Java 测试通过；断言同时确认 API 响应 message 仍保留原文，
  日志不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=GlobalExceptionHandlerTest,ClickHouseQueryExceptionTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  27 个 Java 测试通过，覆盖全局异常响应格式、状态码、5xx/4xx/业务校验日志脱敏与 ClickHouse 查询异常 message 脱敏。
- 回跑
  `rg -n "log\\.(warn|error)\\(.*e\\.getMessage\\(\\)|e\\.getMessage\\(\\)" crypto-api-service/src/main/java/com/crypto/api/config/GlobalExceptionHandler.java`，
  只剩响应构造行，无日志参数命中。

剩余：

- `handleValidation`、`handleTypeMismatch`、`handleMissingParam`、`handleNoResource`、`handleMethodNotSupported`
  与 `handleMediaTypeNotSupported` 仍会记录受控的字段名、方法、路径或 Content-Type。这些不是本轮的
  `e.getMessage()` 泄露面，但其中路径和 Content-Type 仍属于用户可控输入；后续若要进一步收紧，应按“字段长度截断、
  控制字符清洗、trace id 关联”的方向单独设计，避免影响 404/405/415 可诊断性。

### 2026-06-25：P4-5/P4-6 ClickHouse Arbitrage Repository 日志脱敏

已推进：

- 继续沿着生产配置门禁与决策质量 KPI 闭环治理 ClickHouse 读仓储的日志边界：
  `ClickHouseArbitrageRepository` 的套利摘要、活跃交易对摘要、路线摘要与套利明细查询是套利监控页面和相关质量分析的直接数据来源。
  四条路径在 ClickHouse/JDBC 查询失败时都会降级返回空 `Map` 或空 `List`，但此前 warn 日志直接记录 `e.getMessage()`。
  底层异常 message 可能包含 SQL、token、查询参数或 payload，进入长期运行日志后会削弱生产日志安全边界。
- 四处 fallback 日志现在统一只记录 `failureReason(e)` 返回的低基数异常类型，例如 `RuntimeException`；
  不再复制底层异常 message，也不传入完整 throwable。
- 行为保持不变：失败时仍返回空摘要或空列表；不改变 SQL、查询参数规范化、返回值、API 契约、OpenAPI baseline、
  ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 价值在于把套利监控这条用户可见链路的异常降级从“可能泄露底层查询细节”推进到“只暴露异常类型”，
  与 Kline/metadata 仓储的日志脱敏边界保持一致。

验证范围：

- 按 TDD 新增
  `ClickHouseArbitrageRepositoryTest.queryArbitrageSummaryShouldNotLogFailurePayloadWhenReturningEmptyMap`、
  `queryArbitrageSymbolSummaryShouldNotLogFailurePayloadWhenReturningEmptyList`、
  `queryArbitrageRouteSummaryShouldNotLogFailurePayloadWhenReturningEmptyList` 与
  `queryArbitrageAlertsShouldNotLogFailurePayloadWhenReturningEmptyList`，
  分别让四条套利读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，
  并断言 Logback formatted message 与 throwable proxy message 都不泄露敏感片段。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseArbitrageRepositoryTest#queryArbitrageSummaryShouldNotLogFailurePayloadWhenReturningEmptyMap+queryArbitrageSymbolSummaryShouldNotLogFailurePayloadWhenReturningEmptyList+queryArbitrageRouteSummaryShouldNotLogFailurePayloadWhenReturningEmptyList+queryArbitrageAlertsShouldNotLogFailurePayloadWhenReturningEmptyList -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_arbitrage_alerts WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，4 个 Java 测试通过，日志包含 `RuntimeException`，不再包含
  `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  52 个 Java 测试通过，覆盖套利、metadata、Kline 仓储失败日志、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- 回跑 `rg -n "e\\.getMessage\\(\\)" crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseArbitrageRepository.java`
  无输出（`rg` exit 1 表示无匹配），确认该仓储内同类直接 message 日志点清零。
- 回跑 P4 相关守卫：
  `PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py -q`，20 个测试通过；
  `PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_p4_architecture_contract.py -q`，11 个测试通过；
  `PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_p4_production_config_contract.py -q`，8 个测试通过；
  `git diff --check` 无输出；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅输出
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该切片只治理 `ClickHouseArbitrageRepository`；`ClickHouseDqRepository`、`FeatureModelRepository`、source impl
  与部分 service/controller 中仍有 `e.getMessage()` 日志点。后续仍需按“是否长期留存、是否携带 SQL/payload/user input/secret、
  是否是正常降级路径、是否影响前端可诊断性”的优先级逐处加测试治理，不能机械追求全局字符串清零。

### 2026-06-25：P4-5/P4-6 ClickHouse DQ Repository 日志脱敏

已推进：

- 继续治理 ClickHouse 读仓储的生产日志边界：`ClickHouseDqRepository` 是数据质量看板、隔离摘要、
  隔离原因/来源/交易对摘要与隔离事件明细的数据来源。八条查询路径在 ClickHouse/JDBC 查询失败时都会降级返回空
  `Map` 或空 `List`，但此前 warn 日志直接记录 `e.getMessage()`。
- 底层异常 message 可能包含 SQL、token、查询参数或 payload；DQ 事件还可能包含异常交易数据字段或用户筛选参数。
  这些内容进入长期日志后，会削弱 P4 的数据可信审计边界。
- 八处 fallback 日志现在统一只记录 `failureReason(e)` 返回的低基数异常类型，例如 `RuntimeException`；
  不再复制底层异常 message，也不传入完整 throwable。
- 行为保持不变：失败时仍返回空指标、空摘要或空明细；不改变 SQL、参数规范化、返回值、API 契约、
  OpenAPI baseline、ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 价值在于把数据质量这条生产可信链路的异常降级从“可能泄露底层查询细节”推进到“只暴露异常类型”，
  与 Kline、metadata、arbitrage 仓储的日志脱敏边界保持一致。

验证范围：

- 按 TDD 新增
  `ClickHouseDqRepositoryTest.queryDqMetricsShouldNotLogFailurePayloadWhenReturningEmptyList`、
  `queryDqQuarantineSummaryShouldNotLogFailurePayloadWhenReturningEmptyMap`、
  `queryDqQuarantineReasonSummaryShouldNotLogFailurePayloadWhenReturningEmptyList`、
  `queryDqQuarantineSummaryByRecentMinutesShouldNotLogFailurePayloadWhenReturningEmptyMap`、
  `queryDqQuarantineReasonSummaryByRecentMinutesShouldNotLogFailurePayloadWhenReturningEmptyList`、
  `queryDqQuarantineExchangeSummaryShouldNotLogFailurePayloadWhenReturningEmptyList`、
  `queryDqQuarantineSymbolSummaryShouldNotLogFailurePayloadWhenReturningEmptyList` 与
  `queryDqQuarantineEventsShouldNotLogFailurePayloadWhenReturningEmptyList`。
- 这些测试分别让八条 DQ 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，
  并断言 Logback formatted message 与 throwable proxy message 都不泄露敏感片段。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseDqRepositoryTest#queryDqMetricsShouldNotLogFailurePayloadWhenReturningEmptyList+queryDqQuarantineSummaryShouldNotLogFailurePayloadWhenReturningEmptyMap+queryDqQuarantineReasonSummaryShouldNotLogFailurePayloadWhenReturningEmptyList+queryDqQuarantineSummaryByRecentMinutesShouldNotLogFailurePayloadWhenReturningEmptyMap+queryDqQuarantineReasonSummaryByRecentMinutesShouldNotLogFailurePayloadWhenReturningEmptyList+queryDqQuarantineExchangeSummaryShouldNotLogFailurePayloadWhenReturningEmptyList+queryDqQuarantineSymbolSummaryShouldNotLogFailurePayloadWhenReturningEmptyList+queryDqQuarantineEventsShouldNotLogFailurePayloadWhenReturningEmptyList -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_dq_event_quarantine WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，8 个 Java 测试通过，日志包含 `RuntimeException`，不再包含
  `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  65 个 Java 测试通过，覆盖 DQ、套利、metadata、Kline 仓储失败日志、ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- 回跑 `rg -n "e\\.getMessage\\(\\)" crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseDqRepository.java`
  无输出（`rg` exit 1 表示无匹配），确认该仓储内同类直接 message 日志点清零。

剩余：

- 该切片只治理 `ClickHouseDqRepository`；`FeatureModelRepository`、source impl 与部分 service/controller 中仍有
  `e.getMessage()` 日志点。后续仍需按“是否长期留存、是否携带 SQL/payload/user input/secret、是否是正常降级路径、
  是否影响前端可诊断性”的优先级逐处加测试治理。
- `queryDqQuarantineSymbolSummaryByRecentMinutes` 仍在日志中记录 `exchange` 字段；当前测试只覆盖异常 message 脱敏。
  若后续要进一步治理用户可控字段，应按统一输入截断/控制字符清洗策略推进，避免每个仓储各自实现一套口径。

### 2026-06-25：P4-5/P4-6 Feature Model Repository 日志脱敏

已推进：

- 继续治理模型信号与后验评估读仓储的生产日志边界：`FeatureModelRepository` 是特征快照、模型信号、
  active 模型信号、模型漂移、信号后验评估与 active-path 评分卡的数据来源，直接影响“真实决策质量闭环”的可审计性。
- 十五条读/存在性检查路径在 ClickHouse/JDBC 查询失败时会降级返回空 `List`、空 `Map` 或 `false`，
  但此前 warn/debug 日志直接记录 `e.getMessage()`。底层异常 message 可能包含 SQL、token、查询参数、
  模型名、payload 或评估上下文，进入长期日志后会削弱 P4 的模型质量审计边界。
- 十五处 fallback 日志现在统一只记录 `failureReason(e)` 返回的低基数异常类型，例如 `RuntimeException`；
  不再复制底层异常 message，也不传入完整 throwable。
- 行为保持不变：失败时仍按原路径返回空结果或 `false`；不改变 SQL、参数规范化、返回值、API 契约、
  OpenAPI baseline、ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。
- 本切片保留此前已存在的 `max_adverse_excursion_bps` 相关改动，不回退、不扩展接口，只在日志边界和测试上补强。

验证范围：

- 按 TDD 新增十五个 `FeatureModelRepositoryTest.*ShouldNotLogFailurePayload*` 测试，覆盖：
  最新特征快照、特征快照区间、特征快照存在性、模型信号存在性、latest active 模型信号、模型漂移存在性、
  待评估模型信号、信号后验存在性、模型信号、active 模型信号、模型漂移、信号后验评估、active-path 后验评估、
  后验评分卡与 active-path 后验评分卡。
- 这些测试让相关 ClickHouse 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，
  并断言 Logback formatted message 与 throwable proxy message 都不泄露敏感片段；debug 路径显式开启 logger DEBUG
  后验证，避免只覆盖 warn 路径。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=FeatureModelRepositoryTest#queryLatestFeatureSnapshotsShouldNotLogFailurePayloadWhenReturningEmptyList+queryFeatureSnapshotsShouldNotLogFailurePayloadWhenReturningEmptyList+existsFeatureSnapshotShouldNotLogFailurePayloadWhenReturningFalse+existsModelSignalShouldNotLogFailurePayloadWhenReturningFalse+queryLatestActiveModelSignalShouldNotLogFailurePayloadWhenReturningEmptyMap+existsModelDriftShouldNotLogFailurePayloadWhenReturningFalse+querySignalsForOutcomeEvaluationShouldNotLogFailurePayloadWhenReturningEmptyList+existsSignalOutcomeShouldNotLogFailurePayloadWhenReturningFalse+queryModelSignalsShouldNotLogFailurePayloadWhenReturningEmptyList+queryActiveModelSignalsShouldNotLogFailurePayloadWhenReturningEmptyList+queryModelDriftsShouldNotLogFailurePayloadWhenReturningEmptyList+querySignalOutcomeEvaluationsShouldNotLogFailurePayloadWhenReturningEmptyList+queryActiveSignalOutcomeEvaluationsShouldNotLogFailurePayloadWhenReturningEmptyList+querySignalOutcomeScorecardsShouldNotLogFailurePayloadWhenReturningEmptyList+queryActiveSignalOutcomeScorecardsShouldNotLogFailurePayloadWhenReturningEmptyList -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_model_signal_1m WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，15 个 Java 测试通过，日志包含 `RuntimeException`，不再包含
  `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  84 个 Java 测试通过，覆盖 FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、ClickHouse repository limit、
  ClickHouse 查询异常和全局异常处理器。
- 回跑 `rg -n "e\\.getMessage\\(\\)" crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java`
  无输出（`rg` exit 1 表示无匹配），确认该仓储内同类直接 message 日志点清零。
- 回跑 P4 相关守卫：
  `python3 -m pytest tests/test_api_docs_contract.py -q`，20 个测试通过；
  `python3 -m pytest tests/test_p4_architecture_contract.py -q`，11 个测试通过；
  `python3 -m pytest tests/test_p4_production_config_contract.py -q`，8 个测试通过；
  `git diff --check` 退出码 0，但提示 `FeatureModelRepository.java` 将进行 CRLF/LF 规范化；
  `find docs -maxdepth 1 -name 'P4-*.md' -print` 仅输出 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。

剩余：

- 该切片只治理 `FeatureModelRepository`；source impl 与部分 service/controller 中仍有 `e.getMessage()` 日志点。
  后续仍需按“是否长期留存、是否携带 SQL/payload/user input/secret、是否是正常降级路径、是否影响前端可诊断性”
  的优先级逐处加测试治理。
- `FeatureModelRepository` 的部分 debug 日志仍记录已通过白名单的 symbol/model/ts/horizon 字段；当前测试只覆盖异常
  message 脱敏。若后续要进一步治理用户可控字段，应统一做字段长度截断、控制字符清洗和 trace id 关联。

### 2026-06-25：P4-5/P4-6 Source Health Repository 日志脱敏

已推进：

- 继续治理运行证据链的 ClickHouse 读仓储边界：`ClickHouseSourceHealthRepository` 是
  `ads_source_health_1m` 源健康指标的读取入口，支撑 source health、运行态证据和生产可信监控。
- 该路径在 ClickHouse/JDBC 查询失败时会降级返回空 `List`，但此前 warn 日志直接记录 `e.getMessage()`。
  底层异常 message 可能包含 SQL、token、查询参数或 payload；一旦进入长期日志，会削弱 P4 对运行证据链的生产日志边界。
- 失败日志现在只记录 `failureReason(e)` 返回的低基数异常类型，例如 `RuntimeException`；
  不再复制底层异常 message，也不传入完整 throwable。
- 行为保持不变：失败时仍返回空列表；不改变 SQL、limit 参数、返回值、API 契约、OpenAPI baseline、
  ClickHouse schema，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `ClickHouseSourceHealthRepositoryTest.querySourceHealthMetricsShouldNotLogFailurePayloadWhenReturningEmptyList`，
  让 source health 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message，
  并断言 Logback formatted message 与 throwable proxy message 都不泄露敏感片段。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseSourceHealthRepositoryTest#querySourceHealthMetricsShouldNotLogFailurePayloadWhenReturningEmptyList -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_source_health_1m WHERE token='must-not-log' AND payload='{secret}'`。
- 改为只记录异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，不再包含
  `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  86 个 Java 测试通过，覆盖 source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 `ClickHouseSourceHealthRepository`；`InternalDataController`、Cognition source impl、
  WebSocket push、Kafka consumer、collector 连接处理与部分 service/controller 中仍有 `e.getMessage()` 日志点。
  后续仍需按“是否长期留存、是否携带 SQL/payload/user input/secret、是否是正常降级路径、是否影响前端可诊断性”
  的优先级逐处加测试治理。
- 当前测试只覆盖异常 message 脱敏。若后续要进一步治理 limit、symbol、exchange、topic、path 等用户或运行态字段，
  应统一做字段长度截断、控制字符清洗和 trace id 关联，而不是在每个仓储里各自实现口径。

### 2026-06-25：P4-2/P4-5 Internal Kline Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：`InternalDataController.getKline` 是 Python sidecar
  调用 `/api/internal/kline` 获取行情证据的基础入口之一，直接影响 Agent 是否能基于项目数据回答市场问题。
- 该路径在 ClickHouse/JDBC 查询失败时此前会同时把 `e.getMessage()` 写入 warn 日志，并通过响应字段
  `error` 原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、查询参数或 payload；
  一旦被 sidecar 纳入工具失败上下文，可能进一步进入 Agent 降级回答、会话记录或运行日志。
- `/api/internal/kline` 失败时现在只返回稳定错误码 `internal_data_unavailable` 与低基数 `errorType`，
  日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充内部 grounding 工具失败响应应收敛为稳定错误码和低基数异常类型，
  并明确 `/kline` 失败时返回 `error=internal_data_unavailable`、`errorType` 与空 `klines`。
- 行为保持只读：失败时仍返回空 `klines` 与 `count=0`；不改变 SQL、查询参数、路由、鉴权、OpenAPI baseline、
  Python Agent 推理所有权，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getKlineShouldNotLogOrReturnSensitiveFailurePayload`，让 `/api/internal/kline`
  读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用 `error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getKlineShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  4 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径与新增 Kline 失败脱敏边界。

剩余：

- 该切片只治理 `/api/internal/kline`；同类内部接口 `/alerts`、`/alert/{alertId}`、`/arbitrage`、
  `/onchain`、`/model/prediction`、`/model/outcome/hit-rate`、`/feature/snapshot`、`/orderbook`、
  `/suspect`、`/cases/recall` 与 `/ops/runtime` 的失败路径仍有 `e.getMessage()` 日志或响应点。
  后续应继续按工具使用频率和证据敏感度分批加测试治理，避免一次性大改破坏 sidecar 降级语义。
- 当前只把底层异常 message 从 Kline 工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-06-25：P4-2/P4-5 Internal Model Prediction Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的 `get_model_prediction` 工具会经 Java client
  调用 `/api/internal/model/prediction` 获取模型信号证据，该证据会影响告警简报、市场分析和模型质量解释。
- 该路径在 ClickHouse/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、模型查询参数或 payload；
  一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、会话记录或运行日志。
- `/api/internal/model/prediction` 失败时现在只返回稳定错误码 `internal_data_unavailable` 与低基数 `errorType`，
  日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充 `/model/prediction` 的失败响应：HTTP 500、
  `error=internal_data_unavailable` 与 `errorType`。
- 行为保持只读：成功路径、404 `no_prediction`、SQL、查询参数、路由、鉴权、OpenAPI baseline、
  Python Agent 推理所有权均不改变，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getModelPredictionShouldNotLogOrReturnSensitiveFailurePayload`，让
  `/api/internal/model/prediction` 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用 HTTP 500、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getModelPredictionShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_model_signal_1m WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  5 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline 失败脱敏边界与新增 model prediction 失败脱敏边界。
- 进一步回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  91 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 `/api/internal/model/prediction`；同类内部接口 `/alerts`、`/alert/{alertId}`、`/arbitrage`、
  `/onchain`、`/model/outcome/hit-rate`、`/feature/snapshot`、`/orderbook`、`/suspect`、`/cases/recall`
  与 `/ops/runtime` 的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从模型预测工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-06-25：P4-2/P4-5 Internal Alerts Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的 `query_alerts` 工具会经 Java client
  调用 `/api/internal/alerts` 获取告警证据；该工具也是告警简报、市场分析、套利分析和运维/DQ 问题 fallback
  的默认 grounding 入口之一。
- 该路径在 MyBatis/数据库读取失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、查询条件或 payload；
  一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/alerts` 失败时现在只返回空 `alerts`、`count=0`、稳定错误码 `internal_data_unavailable`
  与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充 `/alerts` 的失败响应字段，保持内部 grounding 工具失败契约可回溯。
- 行为保持只读：成功路径、查询条件、limit 上限、路由、鉴权、OpenAPI baseline、Python Agent 推理所有权均不改变，
  也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getAlertsShouldNotLogOrReturnSensitiveFailurePayload`，让 `/api/internal/alerts`
  读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用空 `alerts`、`count=0`、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getAlertsShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM alert_record WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  6 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、model prediction 与 alerts 失败脱敏边界。
- 进一步回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  92 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 `/api/internal/alerts`；同类内部接口 `/alert/{alertId}`、`/arbitrage`、`/onchain`、
  `/model/outcome/hit-rate`、`/feature/snapshot`、`/orderbook`、`/suspect`、`/cases/recall` 与 `/ops/runtime`
  的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从告警列表工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-06-25：P4-2/P4-5 Internal Arbitrage Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的 `query_arbitrage_events` 工具会经 Java client
  调用 `/api/internal/arbitrage` 获取跨所套利信号证据；该工具也是 P2 告警简报、套利分析和 Agent 默认 grounding
  工具集的一部分。
- 该路径在 ClickHouse/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、交易对参数、时间窗口或 payload；
  一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/arbitrage` 失败时现在只返回空 `events`、`count=0`、稳定错误码 `internal_data_unavailable`
  与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充 `/arbitrage` 的失败响应字段，保持内部 grounding 工具失败契约可回溯。
- 行为保持只读：成功路径、查询 SQL、时间窗口过滤、路由、鉴权、OpenAPI baseline、Python Agent 推理所有权均不改变，
  也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getArbitrageShouldNotLogOrReturnSensitiveFailurePayload`，让 `/api/internal/arbitrage`
  读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用空 `events`、`count=0`、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getArbitrageShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_arbitrage_alerts WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  7 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、model prediction、alerts 与 arbitrage
  失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  93 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 `/api/internal/arbitrage`；同类内部接口 `/alert/{alertId}`、`/onchain`、
  `/model/outcome/hit-rate`、`/feature/snapshot`、`/orderbook`、`/suspect`、`/cases/recall` 与 `/ops/runtime`
  的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从套利事件工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-06-25：P4-2/P4-5 Internal Alert Detail Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的 `get_alert_by_id` 会经 Java client
  调用 `/api/internal/alert/{alertId}` 获取单条告警上下文；`build_evidence_graph` 会使用该入口构建告警证据图。
- 该路径在 `AlertService` 或 `AlertRecordMapper` 读取失败时此前会把 `e.getMessage()` 写入 warn 日志，
  并通过响应字段 `error` 原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、告警查询条件或 payload；
  一旦进入工具失败上下文，可能进一步扩散到 Agent 证据图、降级回答、会话记录或运行日志。
- `/api/internal/alert/{alertId}` 的 500 失败现在只返回稳定错误码 `internal_data_unavailable` 与低基数
  `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message；404 `alert_not_found` 保持不变。
- `crypto-api-service/API.md` 同步补充 `/alert/{alertId}` 的失败响应字段，保持内部 grounding 工具失败契约可回溯。
- 行为保持只读：成功路径、数字 id 与业务 alert id 的查询策略、404 语义、路由、鉴权、OpenAPI baseline、
  Python Agent 推理所有权均不改变，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getAlertByIdShouldNotLogOrReturnSensitiveFailurePayload`，让 `/api/internal/alert/{alertId}`
  读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用 HTTP 500、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getAlertByIdShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM alert_record WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  8 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、alerts、alert detail、
  model prediction 与 arbitrage 失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  94 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。

剩余：

- 该切片只治理 `/api/internal/alert/{alertId}`；同类内部接口 `/model/outcome/hit-rate`、
  `/feature/snapshot`、`/orderbook`、`/suspect`、`/cases/recall` 与 `/ops/runtime` 的失败路径仍需继续按工具使用频率
  和证据敏感度分批治理。
- 当前只把底层异常 message 从单条告警详情工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-06-25：P4-2/P4-5 Internal Onchain Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的 `fetch_onchain_near` 工具会经 Java client
  调用 `/api/internal/onchain` 获取触发时刻附近的链上转账证据；该证据可能包含 tx hash、地址、金额、方向和来源。
- 该路径在 ClickHouse/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、交易对参数、时间窗口、tx/address payload
  或业务上下文；一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/onchain` 失败时现在只返回空 `events`、`count=0`、稳定错误码 `internal_data_unavailable`
  与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充 `/onchain` 的失败响应字段，保持内部 grounding 工具失败契约可回溯。
- 行为保持只读：成功路径、查询 SQL、时间窗口过滤、路由、鉴权、OpenAPI baseline、Python Agent 推理所有权均不改变，
  也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getOnchainShouldNotLogOrReturnSensitiveFailurePayload`，让 `/api/internal/onchain`
  读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用空 `events`、`count=0`、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getOnchainShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM dwd_onchain_transfer_norm WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  9 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、alerts、alert detail、
  model prediction、arbitrage 与新增 onchain 失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  95 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- P4 守卫回跑：`tests/test_api_docs_contract.py` 20 passed、`tests/test_p4_architecture_contract.py` 11 passed、
  `tests/test_p4_production_config_contract.py` 8 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print`
  仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- `git diff --check` 通过，仅保留既有提示：
  `warning: CRLF will be replaced by LF in crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java.`

剩余：

- 该切片只治理 `/api/internal/onchain`；同类内部接口 `/model/outcome/hit-rate`、`/orderbook`、
  `/suspect`、`/cases/recall` 与 `/ops/runtime` 的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从链上事件工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-06-27：P4-2/P4-5 Internal Feature Snapshot Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的 `compute_feature` 工具会经 Java client
  调用 `/api/internal/feature/snapshot` 获取 RSI、MACD、波动率、regime、feature version 与特征窗口等模型解释证据。
- 该路径在 ClickHouse/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、交易对参数、特征窗口、payload 或业务上下文；
  一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/feature/snapshot` 失败时现在只返回 HTTP 500、稳定错误码 `internal_data_unavailable`
  与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message；404 `no_snapshot` 保持不变。
- `crypto-api-service/API.md` 同步补充 `/feature/snapshot` 的失败响应字段，保持内部 grounding 工具失败契约可回溯。
- 行为保持只读：成功路径、查询 SQL、时间过滤、404 语义、路由、鉴权、OpenAPI baseline、Python Agent 推理所有权均不改变，
  也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getFeatureSnapshotShouldNotLogOrReturnSensitiveFailurePayload`，让 `/api/internal/feature/snapshot`
  读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用 HTTP 500、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getFeatureSnapshotShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_feature_snapshot_1m WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  10 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、alerts、alert detail、
  model prediction、arbitrage、onchain 与新增 feature snapshot 失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  96 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- P4 守卫回跑：`tests/test_api_docs_contract.py`、`tests/test_p4_architecture_contract.py`、
  `tests/test_p4_production_config_contract.py` 合计 39 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print`
  仅返回 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- `git diff --check` 通过，仅保留既有提示：
  `warning: in the working copy of 'crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java', CRLF will be replaced by LF the next time Git touches it`。

剩余：

- 该切片只治理 `/api/internal/feature/snapshot`；同类内部接口 `/orderbook`、`/suspect`、
  `/cases/recall` 与 `/ops/runtime` 的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从特征快照工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-07-06：P4-2/P4-5 Internal Model Outcome Hit Rate Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的历史命中率证据会经 Java client
  调用 `/api/internal/model/outcome/hit-rate`，从 `ads_signal_outcome_eval_1m` 聚合模型信号在固定 horizon
  下的样本数、命中率与方向对齐收益，用于告警简报和解释链路中的 historicalHitRate 证据。
- 该路径在 ClickHouse/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、交易对、horizon、signal、payload
  或业务上下文；一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/model/outcome/hit-rate` 失败时现在只返回 `historicalHitRate=null`、稳定错误码
  `internal_data_unavailable` 与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充 `/model/outcome/hit-rate` 的内部失败响应字段，保持 Java ↔ Python
  grounding 工具失败契约可回溯。
- 行为保持只读：成功聚合 SQL、无样本返回 `historicalHitRate=null`、非法方向信号短路、路由、鉴权、
  OpenAPI baseline、Python Agent 推理所有权均不改变，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getModelOutcomeHitRateShouldNotLogOrReturnSensitiveFailurePayload`，让
  `/api/internal/model/outcome/hit-rate` 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用 `historicalHitRate=null`、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getModelOutcomeHitRateShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_signal_outcome_eval_1m WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  11 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、alerts、alert detail、
  model prediction、model outcome hit-rate、arbitrage、onchain 与 feature snapshot 失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  97 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- P4 守卫回跑：`PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py tests/test_p4_production_config_contract.py -q`
  合计 39 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- 泄露模式复查
  `rg -n "internal/model/outcome/hit-rate failed: \\{}|model/outcome/hit-rate.*e\\.getMessage\\(\\)|e\\.getMessage\\(\\).*model/outcome/hit-rate" crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java`
  无命中，确认该端点没有残留 `e.getMessage()` 日志/响应模式。
- `git diff --check` 通过，仅保留既有提示：
  `warning: in the working copy of 'crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java', CRLF will be replaced by LF the next time Git touches it`。

剩余：

- 该切片只治理 `/api/internal/model/outcome/hit-rate`；同类内部接口 `/suspect`、
  `/cases/recall` 与 `/ops/runtime` 的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从历史命中率工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-07-06：P4-2/P4-5 Internal Orderbook Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的盘口/融合价格证据会经 Java client
  调用 `/api/internal/orderbook`，从 `dws_fused_ticker_1s` 读取触发时刻附近的 `fused_price`、
  `source_prices`、`source_weights` 与 `confidence`，用于告警简报、Agent 解释和数据质量追问中的市场微结构证据。
- 该路径在 ClickHouse/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过 HTTP 500 响应字段
  `error` 原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、交易对、时间戳、payload
  或业务上下文；一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/orderbook` 失败时现在只返回 HTTP 500、稳定错误码 `internal_data_unavailable`
  与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message；404 `no_orderbook` 保持不变。
- `crypto-api-service/API.md` 同步补充 `/orderbook` 的内部失败响应字段，保持 Java ↔ Python grounding 工具失败契约可回溯。
- 行为保持只读：成功查询 SQL、最近时点选择、404 语义、路由、鉴权、OpenAPI baseline、Python Agent 推理所有权均不改变，
  也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getOrderbookSnapshotShouldNotLogOrReturnSensitiveFailurePayload`，让
  `/api/internal/orderbook` 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用 HTTP 500、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getOrderbookSnapshotShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM dws_fused_ticker_1s WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  12 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、alerts、alert detail、
  model prediction、model outcome hit-rate、orderbook、arbitrage、onchain 与 feature snapshot 失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  98 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- P4 守卫回跑：`PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py tests/test_p4_production_config_contract.py -q`
  合计 39 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- 泄露模式复查
  `rg -n "internal/orderbook failed: \\{}|internal/orderbook failed: \\{\\}|orderbook.*e\\.getMessage\\(\\)|e\\.getMessage\\(\\).*orderbook" crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java`
  无命中，确认该端点没有残留 `e.getMessage()` 日志/响应模式。
- `git diff --check` 通过，仅保留既有提示：
  `warning: in the working copy of 'crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java', CRLF will be replaced by LF the next time Git touches it`。

剩余：

- 该切片只治理 `/api/internal/orderbook`；同类内部接口 `/cases/recall` 与 `/ops/runtime`
  的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从盘口快照工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-07-06：P4-2/P4-5 Internal Suspect Events Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的跨源可疑事件证据会经 Java client
  调用 `/api/internal/suspect`，从 `ads_dq_suspect_events` 读取 3-sigma 偏离、source median、
  consensus median、deviation 与 deviation sigma，用于数据质量追问、告警简报和 Agent 解释中的异常来源证据。
- 该路径在 ClickHouse/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、交易对、时间窗口、payload
  或业务上下文；一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/suspect` 失败时现在只返回空 `events`、`count=0`、稳定错误码 `internal_data_unavailable`
  与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充 `/suspect` 的内部失败响应字段，保持 Java ↔ Python grounding
  工具失败契约可回溯。
- 行为保持只读：成功查询 SQL、start/end 时间过滤、排序和 limit、路由、鉴权、OpenAPI baseline、
  Python Agent 推理所有权均不改变，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getSuspectEventsShouldNotLogOrReturnSensitiveFailurePayload`，让 `/api/internal/suspect`
  读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用空 `events`、`count=0`、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getSuspectEventsShouldNotLogOrReturnSensitiveFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM ads_dq_suspect_events WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  13 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、alerts、alert detail、
  model prediction、model outcome hit-rate、orderbook、suspect、arbitrage、onchain 与 feature snapshot 失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  99 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- P4 守卫回跑：`PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py tests/test_p4_production_config_contract.py -q`
  合计 39 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- 泄露模式复查
  `rg -n "internal/suspect failed: \\{}|internal/suspect failed: \\{\\}|suspect.*e\\.getMessage\\(\\)|e\\.getMessage\\(\\).*suspect" crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java`
  无命中，确认该端点没有残留 `e.getMessage()` 日志/响应模式。
- `git diff --check` 通过，仅保留既有提示：
  `warning: in the working copy of 'crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java', CRLF will be replaced by LF the next time Git touches it`。

剩余：

- 该切片只治理 `/api/internal/suspect`；同类内部接口 `/ops/runtime`
  的失败路径仍需继续按工具使用频率和证据敏感度分批治理。
- 当前只把底层异常 message 从跨源可疑事件工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-07-06：P4-2/P4-5 Internal Case Recall Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的相似案例证据会经 Java client
  调用 `/api/internal/cases/recall`，用 30 维特征向量查询 PostgreSQL/pgvector 的 `cog_case_library`，
  返回历史案例、后验收益、最大回撤与 similarity，用于告警简报、Agent 解释和案例库质量闭环。
- 该路径在 PostgreSQL/JDBC 查询失败时此前会把 `e.getMessage()` 写入 warn 日志，并通过响应字段 `error`
  原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、向量参数、limit、payload
  或业务上下文；一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、brief 证据步骤、会话记录或运行日志。
- `/api/internal/cases/recall` 失败时现在只返回空 `cases`、`count=0`、稳定错误码 `internal_data_unavailable`
  与低基数 `errorType`，日志只记录 `reason=异常类型`，不再复制底层异常 message。
- `crypto-api-service/API.md` 同步补充 `/cases/recall` 的内部失败响应字段，保持 Java ↔ Python grounding
  工具失败契约可回溯。
- 行为保持只读：30 维向量校验、pgvector 查询 SQL、`k` 上限、路由、鉴权、OpenAPI baseline、
  Python Agent 推理所有权均不改变，也不触发交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.recallCasesShouldNotLogOrReturnSensitiveFailurePayload`，让
  `/api/internal/cases/recall` 读路径抛出包含 `SELECT *`、`payload` 与 `must-not-log` 的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 `error` 字段均不泄露敏感片段，
  并确认响应使用空 `cases`、`count=0`、`error=internal_data_unavailable`、`errorType=RuntimeException`。
- 首次 RED 暴露测试桩误用 varargs matcher，修正为 `queryForList(anyString(), any(Object[].class))` 后重新 RED；
  旧日志输出 `SELECT * FROM cog_case_library WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  14 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、历史命中率口径、Kline、alerts、alert detail、
  model prediction、model outcome hit-rate、orderbook、suspect、case recall、arbitrage、onchain 与 feature snapshot
  失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  100 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- P4 守卫回跑：`PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py tests/test_p4_production_config_contract.py -q`
  合计 39 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- 泄露模式复查
  `rg -n "internal/cases/recall failed: \\{}|internal/cases/recall failed: \\{\\}|cases/recall.*e\\.getMessage\\(\\)|e\\.getMessage\\(\\).*cases/recall" crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java`
  无命中，确认该端点没有残留 `e.getMessage()` 日志/响应模式。
- `git diff --check` 通过，仅保留既有提示：
  `warning: in the working copy of 'crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java', CRLF will be replaced by LF the next time Git touches it`。

剩余：

- 该切片只治理 `/api/internal/cases/recall`；同类内部接口 `/ops/runtime` 的失败路径仍需继续按运行态证据结构
  和敏感度单独治理。
- 当前只把底层异常 message 从案例召回工具失败上下文移除；Python sidecar 对工具失败的展示、会话保存和
  `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。

### 2026-07-07：P4-2/P4-5 Internal Ops Runtime Grounding 失败边界脱敏

已推进：

- 继续治理 Agent grounding 内部数据接口的失败边界：Python sidecar 的运维/数据质量只读证据会经 Java client
  调用 `/api/internal/ops/runtime`，聚合 release gate、pipeline、scheduler、freshness 与 source health，
  用于回答运行态、数据新鲜度、发布门禁和 source health 问题。
- 该路径的 `readRuntimeSignal` 在单个 signal 读取失败时此前会把 `e.getMessage()` 写入 warn 日志，
  并通过该 signal 的 `error` 字段原样返回给 Python sidecar。底层异常 message 可能包含 SQL、token、
  运行态 payload、配置上下文或内部组件细节；一旦进入工具失败上下文，可能进一步扩散到 Agent 降级回答、
  会话记录、brief 证据步骤或运行日志。
- `/api/internal/ops/runtime` 的单个运行态 signal 失败时现在只返回 `status=UNAVAILABLE`、
  稳定错误码 `internal_data_unavailable` 与低基数 `errorType`；日志只记录 `reason=异常类型`，
  不再复制底层异常 message。
- 顶层证据包仍保留 `source=java-monitor-internal`、`provenance=OBSERVED`、`observedAt` 与其他可用 signal，
  保持 partial failure 语义，避免一个证据源不可用就抹掉整包运行态上下文。
- `crypto-api-service/API.md` 同步补充 `/ops/runtime` 的单 signal 失败响应字段，保持 Java ↔ Python
  grounding 工具失败契约可回溯。
- 行为保持只读：成功聚合逻辑、路由、鉴权、OpenAPI baseline、Python Agent 推理所有权均不改变，
  也不触发调度、修复、交易、策略参数变更、通知发送或资金动作。

验证范围：

- 按 TDD 新增
  `InternalDataControllerTest.getOpsRuntimeEvidenceShouldNotLogOrReturnSensitiveRuntimeFailurePayload`，让
  `/api/internal/ops/runtime` 的 `releaseGate` signal 抛出包含 `SELECT *`、`payload` 与 `must-not-log`
  的异常 message。
- 测试同时断言 Logback formatted message / throwable proxy message 和返回给 sidecar 的 signal `error`
  字段均不泄露敏感片段，并确认失败 signal 使用 `status=UNAVAILABLE`、`error=internal_data_unavailable`、
  `errorType=RuntimeException`，顶层 `source`、`provenance` 与 `observedAt` 仍保留。
- 先跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest#getOpsRuntimeEvidenceShouldNotLogOrReturnSensitiveRuntimeFailurePayload -Dsurefire.failIfNoSpecifiedTests=false test`
  红灯，确认旧日志会输出 `SELECT * FROM release_gate_runtime WHERE token='must-not-log' AND payload='{secret}'`。
- 改为稳定错误码和异常类型后回跑同一命令，1 个 Java 测试通过，日志包含 `RuntimeException`，
  不再包含 `must-not-log`、`payload` 或 `SELECT *`。
- 扩展回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  15 个 Java 测试通过，覆盖 ops runtime 只读证据聚合、ops runtime 失败脱敏、历史命中率口径、Kline、
  alerts、alert detail、model prediction、model outcome hit-rate、orderbook、suspect、case recall、arbitrage、
  onchain 与 feature snapshot 失败脱敏边界。
- 进一步顺序回跑
  `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH mvn -pl crypto-api-service -am -Dtest=InternalDataControllerTest,ClickHouseSourceHealthRepositoryTest,FeatureModelRepositoryTest,ClickHouseDqRepositoryTest,ClickHouseArbitrageRepositoryTest,ClickHouseMetadataRepositoryTest,ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,ClickHouseQueryExceptionTest,GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false test`，
  101 个 Java 测试通过，覆盖内部数据控制器、source health、FeatureModel、DQ、套利、metadata、Kline 仓储失败日志、
  ClickHouse repository limit、ClickHouse 查询异常和全局异常处理器。
- P4 守卫回跑：`PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py tests/test_p4_production_config_contract.py -q`
  合计 39 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- 泄露模式复查
  `rg -n "internal/ops/runtime .*failed: \\{}|internal/ops/runtime.*failed: \\{\\}|internal/ops/runtime.*e\\.getMessage\\(|e\\.getMessage\\(\\).*internal/ops/runtime|safeErrorMessage" crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java`
  无命中，确认该端点没有残留 `e.getMessage()` 日志/响应模式，且旧的 `safeErrorMessage` 已移除。
- `git diff --check` 通过，仅保留既有提示：
  `warning: in the working copy of 'crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java', CRLF will be replaced by LF the next time Git touches it`。

剩余：

- 该切片只治理 `/api/internal/ops/runtime` 的 Java 侧运行态 grounding 失败边界；Python sidecar 对工具失败的展示、
  会话保存和 `data_missing_reason` 分类仍应继续审查，确保不会把 Java 内部错误细节扩散到用户可见回答。
- Java 内部 grounding 接口的主要显式失败泄露路径已基本收口；后续日志治理应继续按“是否长期留存、是否携带 SQL/payload/user input/secret、
  是否进入 Agent 或前端可见上下文”的风险标准推进，而不是按文件行数或机械扫描数量推进。

### 2026-07-07：P4-2 Python Agent Tool Failure 二次扩散边界脱敏

已推进：

- 继续治理 Java 内部 grounding 接口脱敏后的第二层边界：Python sidecar 的 `AbstractTool.execute`
  此前会把任意工具异常包装为 `"{ExceptionType}: {exception_message}"` 放入 `Observation.error`。
  若某个 Java client、HTTP client、未来工具或测试替身抛出的异常 message 含 SQL、token、payload、内部
  `/api/internal` 路径或配置细节，该错误会继续进入 Agent `steps`、OpenAI tool message、模板降级回答、
  会话保存和前端可见 trace。
- `AgentOrchestrator` 此前也直接把失败 `Observation.error` 写入 `ChatStep.observation`，并作为 tool message
  回灌给下一轮 LLM；`_summarize_evidence` 又会把该 error 拼进“失败或空返回”文案。
- 现在工具基类捕获异常时只返回低基数错误：`{ExceptionType}: tool_execution_failed`，不再复制异常 message。
- `AgentOrchestrator` 新增失败 observation 二次脱敏入口：写入 step / tool message 前，如果错误文本含
  SQL-like 片段、token、payload、secret、authorization、`/api/internal`、`Java API` 或长度异常，
  统一收敛为 `{prefix}: tool_execution_failed`；低基数、已分类的错误码（例如 `clickhouse_down`、
  `tool_timeout`）仍可保留，避免把所有可诊断状态磨平。
- 行为保持只读：不新增工具、不改变工具成功结果、不改变 Agent 推理所有权、不触发下单、改参数、发消息、
  调度修复或资金动作；只是收紧失败信息进入 LLM、session 与前端展示前的边界。

验证范围：

- 按 TDD 新增 `test_tool_execute_sanitizes_exception_payload`，构造工具抛出
  `SELECT * FROM tool_payload WHERE token='must-not-log' AND payload='{secret}'`。
  先跑
  `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_tools_and_registry.py::test_tool_execute_sanitizes_exception_payload tests/test_agent_orchestrator.py::test_sensitive_tool_error_is_sanitized_before_steps_and_llm_messages -q`
  红灯，确认旧 `Observation.error` 会原样包含 `SELECT *`、`must-not-log` 与 `payload`。
- 同步新增 `test_sensitive_tool_error_is_sanitized_before_steps_and_llm_messages`，构造 registry 返回敏感
  `Observation.error`，验证失败 step、回灌给 LLM 的 tool message 和最终 `AgentResponse` JSON
  均不含敏感片段。
- 实现后回跑同一命令，2 个 Python 测试通过，确认工具异常与 orchestrator 失败观测都被脱敏。
- 扩展回跑
  `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest tests/test_agent_orchestrator.py tests/test_tools_and_registry.py tests/test_session_store.py tests/test_agent_router.py -q`，
  38 个 Python 测试通过，覆盖 Agent grounding、工具只读红线、工具失败继续循环、session grounded 元数据持久化和 chat router 元数据传递。
- 完整回跑
  `cd crypto-cognition-py && PYTHONDONTWRITEBYTECODE=1 uv run pytest -q` 通过；其中 1 个 live golden-set 测试因未设置
  `GOLDEN_RUN_LIVE=1`、`LLM_PRIMARY_BASE_URL`、`LLM_PRIMARY_MODEL`、`LLM_PRIMARY_API_KEY` 按条件跳过。
- P4 守卫回跑：`PYTHONDONTWRITEBYTECODE=1 python3 -m pytest tests/test_api_docs_contract.py tests/test_p4_architecture_contract.py tests/test_p4_production_config_contract.py -q`
  合计 39 passed；`find docs -maxdepth 1 -name 'P4-*.md' -print` 仅返回
  `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
- 应用代码泄露模式复查
  `rg -n "error=f\"\\{type\\(e\\).__name__\\}: \\{e\\}\"|Observation\\([^\\n]*error=f\"|SELECT \\* FROM .*must-not-log|must-not-log.*payload" crypto-cognition-py/app`
  无命中；扩大到 `crypto-cognition-py/tests` 时只命中新加 RED 用例中的故意敏感样本。
- `git diff --check` 通过，仅保留既有提示：
  `warning: in the working copy of 'crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java', CRLF will be replaced by LF the next time Git touches it`。

剩余：

- 该切片治理的是 Python Agent/tool failure 文本边界；仍需后续审查 alert brief 生成链路的失败 evidence refs、
  前端 trace 展示和 `data_missing_reason` 枚举是否足够细分，避免“已脱敏但不可诊断”。
- 当前策略按风险关键词和长度脱敏，不以文件行数作为治理标准；后续若引入新的工具错误枚举，应优先增加低基数错误码和测试，
  而不是恢复原始异常 message。

### 2026-07-12：P4 最终收口启动与失败证据真实性闭环

已推进：

- 重新按当前工作区复核 P4 真实进度，确认剩余风险已从功能缺失转为失败边界、运行态证据与最终验收；P4 继续以本报告为唯一状态入口。
- DQ 当前状态、审计历史、实时广播、主证据查询、受影响交易对、人工覆盖和 incident acknowledgement 的失败日志不再复制底层异常 message，只保留异常类型。
- DQ 主证据失败时的 `statusReason` 从携带原始 `exception.getMessage()` 收敛为
  `primaryEvidence=unavailable,errorType={ExceptionType}`，避免 SQL、token、payload 经 Redis、ReleaseGate 或前端继续扩散。
- Cognition KPI、Why 更新、Python Sidecar 转发和 LLM 诊断降级日志统一只保留异常类型；KPI 查询失败仍保持 partial failure 和兼容的 0/UNAVAILABLE 响应。
- Python Agent 将无项目证据进一步分类为 `project_evidence_unavailable`、`project_evidence_timeout`、
  `project_evidence_empty` 或既有 fallback reason；空字典不再算成功项目证据。
- Alert brief 不再为失败工具步骤生成普通 evidence ref，也不再把未知 provenance 默认成 `OBSERVED`。
  无证据时保留 `type=evidence_unavailable`、`provenance=DERIVED` 的审计锚点，同时明确
  `grounded=false`、`evidenceCount=0` 与低基数 `dataMissingReason`。
- Java 持久化、WebSocket push 和 `alert_brief_generated` KPI 继续保留上述字段；前端告警详情把该状态显示为
  “项目证据不可用”，并将 fallback ref 标为“审计锚点”，不再展示成正常证据来源。

验证范围：

- RED：DQ 状态/审计/广播 3 个日志测试真实捕获 `SELECT *`、token 与 payload；DQ 主证据测试确认原始 message 同时进入日志和 `statusReason`；Cognition KPI/LLM 测试确认同一敏感 message 会在多条降级日志扩散。
- GREEN：`CognitionControllerTest`、`DqIncidentMonitorServiceTest`、`DqIncidentStateSubmitterTest`、
  `DqIncidentAuditHistoryStoreTest` 合计 57 个 Java 测试通过。
- RED/GREEN：Agent all-tools-failed 与 brief failed-grounding 两个 Python 用例先失败后通过；Java brief KPI/日志 2 个用例通过；前端告警详情 7 个用例通过。

剩余：

- 本切片完成失败语义和用户可见真实性收口；仍需执行当前工作区的全量 Java/Python/前端/SDK/API/OpenAPI/CI 门禁。
- P4 的最终完成仍以全栈启动、登录、真实行情、Agent、告警简报、Paper Trading fixed-horizon 与 KPI 运行态证据为准，不能用单元测试替代。

### 2026-07-12：P4 最终运行验收与工程收口

结论：

- P4 定义的代码、契约、测试和本地全栈运行验收已完成。结论限定为“可信链路具备生产验收基础”，不等同于策略已经证明盈利，也不把一个 Paper Trading outcome 样本解释为统计显著性。
- 本轮没有新增 P4 状态文档；实现、RED/GREEN 证据、运行结果和剩余统计风险继续只沉淀在本报告。

运行审查发现并修复：

- PostgreSQL 本地端口改为可配置的默认 `15432`；最小启动脚本会校验跳过 Maven 构建时所需 jar，Python sidecar 构建上下文排除本地虚拟环境。
- ClickHouse P4 read model 修复 aggregate alias collision，并新增每次起栈都会执行的 `clickhouse-migrator`；在已有 volume 中删除 `ads_decision_quality_fact` 后重跑 migrator，view 能自动恢复并返回真实行数。
- ClickHouse 统一使用 UTC，修复 Kline 被解释为未来 8 小时、fixed-horizon 无法对齐 entry bar 的问题。
- Agent 默认最大步骤收敛为 4，Java sidecar 超时调整为 60 秒；模型返回空 `final_answer` 时不再输出 `(empty)`，而是进入带 `fallbackReason=empty_final_answer` 的 grounded fallback。
- `/api/internal/orderbook` 不再把 fused ticker 伪装成盘口，改为复用 canonical `OrderbookSource`；真实运行返回 Binance `OBSERVED`、`synthetic=false` 和双边各 20 档深度。
- arbitrage internal SQL 改为 canonical 字段映射；ReleaseGate 补齐 P4 read model/onchain allowlist，并修复 ClickHouse DateTime 查询携带纳秒导致 recent count 静默为 0 的问题。
- Paper Trading snapshot、MySQL position 和前端 KPI 传播补齐 `signal`，使 `REALTIME_KLINE` 建议能进入 1m fixed-horizon read model；OpenAPI/API.md/baseline 同步。
- DWS Kline 与 Feature Snapshot 属于低吞吐、延迟敏感流，原先继承通用 `batchSize=100`，只能等待 checkpoint 刷盘，导致 ReleaseGate freshness 在 221-311 秒间振荡。两条 sink 现在使用 `batchSize=1`，高吞吐 sink 保持原批量策略。
- `ads_feature_snapshot_1m.ts` 是 1m Kline open time，完整 bar 产生时天然已有约 60 秒 event-time lag；其健康/失效 SLA 明确为 180/360 秒，其他表继续保持 120/300 秒。ReleaseGate 仍只接受 `HEALTHY`，没有放宽为接受任意 `DEGRADED`。
- Why-Engine 模板降级第一句此前缺少引用，违反“fallback 也通过 CitationLinter”的契约；补充引用后，真实模型偶发格式降级仍能返回合规、可追溯结果。
- Dashboard E2E 补齐 release-gate mock，消除误导性 401；console error 断言按来源 URL 区分业务资源失败与明确的 WebSocket/fonthost 外部噪声。前端 P4 文件完成 Prettier 与 ESLint 清理，最终 ESLint 为 0 error / 0 warning。

TDD 与门禁结果：

- RED/GREEN 新增或更新：ClickHouse alias/migrator、空 final answer、internal arbitrage/orderbook、ReleaseGate allowlist/DateTime、Paper Trading signal、UTC 契约、低延迟 sink、Feature open-time SLA、Why fallback citation、E2E release-gate mock 与资源错误分类。
- JDK21 全量 Maven：common 119、collector 149、flink 132、cognition 111、api 696，全部 0 failure / 0 error / 0 skip。
- Python sidecar：119 collected；默认全量 118 passed、1 个 live 用例按开关跳过。随后显式启用真实 LLM 的 Golden Set 20 条，修复 fallback 引用后为 20/20；其中 18 条为模型合规输出，2 条为合规模板降级，不能把后两条记作模型成功。
- 前端：66 files / 301 unit tests 通过，Prettier check、ESLint 和 production build 通过；核心 Playwright 18/18，最终日志统计 `HTTP 401=0`、client console error=0。
- SDK 7/7；仓库 P4/API/生产配置契约 56/56；六域 OpenAPI contract 6/6，全部 diff 为 breaking=0、risky=0；Prometheus config 与 7 条规则通过 promtool；`git diff --check` 通过。

最终真实运行证据：

- admin 登录 HTTP/code 200，token 正常返回；前端 HTML 200，7 个核心 Flink 作业全部 `RUNNING`。
- ReleaseGate 最终为 `PASS`、`ready=true`、`failures=[]`、`schemaReady=true`；freshness PASS，DWS Kline 实测 lag 47 秒，Feature 实测原始 open-time lag 166 秒且状态 HEALTHY，collector 为 `PASS_LEADER`，Flink checkpoint 为 PASS。
- orderbook：`BTC-USDT` / Binance / `OBSERVED` / `synthetic=false`，20 bid + 20 ask；Redis depth 已有真实快照。
- Agent 真实调用约 20 秒返回 grounded fallback，带 13 条 evidence refs；不执行交易、参数修改或通知。CRITICAL alert brief 真实生成约 24 秒，`grounded=true`、`evidenceCount=11`、`dataMissingReason=null`、`isAdvisoryOnly=true`。
- Paper Trading 真实 `REALTIME_KLINE` 样本已形成 1 条 signal、1 条 traceable decision、1 条 fixed-horizon outcome；readiness=`READY`，return=-3.8405 bps、aligned return=-3.8405 bps、MAE=4.9802 bps。该结果是 DERIVED 回放事实，不是实盘成交或盈利证明。

P4 完成后的持续运营边界：

- 单样本只能证明数据、关联和计算链路闭合，不能证明策略质量。生产使用前仍需持续积累跨 symbol、市场状态和时间窗口的 outcome，预先定义最小样本量、置信区间、基准策略、费用/滑点和漂移阈值后再评估决策有效性。
- Golden Set 20/20 证明当前样本上的引用与降级契约，不代表未来模型输出永久 100%；应在受控环境持续运行并分别统计模型成功、模板降级、超时和引用拒绝率。
- P4 没有解除只读红线：Agent 和 brief 仍只建议不执行；SYNTHETIC 必须显式标记；任何交易执行、自动参数修改或外部消息副作用都不属于本阶段成果。

### 2026-07-12：持续运行复核与最终验收口径

持续运行复核对上面的点时 `PASS` 结论作如下限定和补充；本节是当前最终事实：

- 采集器重启后曾出现 OKX、Binance 和 Bybit 同时握手失败。旧实现会在 Bybit 的远端关闭回调线程中同步调用
  `connectToBybit`，而启动线程仍持有 `DataCollectorService` 监视器并等待 `connectBlocking()` 返回，形成跨线程锁等待；
  因此启动流程无法到达 `Collector runtime ready`，监控线程也不会启动。
- Bybit 快速重连现在由单飞异步调度器执行；采集运行时尚未 ready 时不在关闭回调中重入，运行时 ready 后才允许快速重连，
  并在 leadership 丢失或 shutdown 后拒绝重新建连。并发中的重复请求被抑制，避免重连风暴。
- `totalConnections` 只统计真实 `OPEN` 的去重客户端，不再把 symbol map 中残留的 `CLOSED` 客户端算作在线。
  本轮实测状态会在 `0`、`1`、`2` 间随外部网络变化，且与 `connections` 中的 OPEN/CLOSED 状态一致。
- 修复后的最差启动场景中，三个源首次握手均失败，采集器仍在约 2 秒内输出 `Collector runtime ready` 并启动
  `Exchange-WebSocket-Monitor`；首轮 30 秒监控周期恢复 Bybit，随后 OKX 也多次自动恢复。
- 持续观察超过 10 分钟，真实消息计数从 `0` 增长到 `2208`，期间无 dropped/throttled event。外部源存在间歇性断开，
  但至少一个源在线时 trade、DWD、Kline、Feature、Kafka 和 Flink 链路可恢复；所有源瞬时断开时 ReleaseGate 会因
  `collector.ingress` 和 freshness 失败而 fail-closed，不会把旧数据或关闭连接报告为健康。
- 本阶段运行验收口径明确为：至少一个真实数据源可持续产数，其他源失败必须可观测、可重连且不得阻塞主链路。
  “三个源同时稳定连通”受各交易所区域、TLS 和网络策略影响，作为后续网络专项验收，不再作为 P4 代码收口阻断项。
- Feature Snapshot 的 `ts` 是 1m Kline open time，且补偿调度受 execution guard 影响；在行情中断窗口可进入
  `DEGRADED`。新快照落库后可恢复，实测已从 `13:38` 推进到 `13:42`。ReleaseGate 仍只接受 HEALTHY，
  没有为了获得绿灯放宽门禁。

最终门禁复核：

- JDK21 Maven：common 119、collector 152、flink 132、cognition 111、api 696，全部通过；collector 新增的
  3 个测试覆盖 OPEN 连接计数、启动阶段关闭回调和异步单飞重连。
- Python sidecar 默认全量 118 passed、1 live skipped；SDK 7/7；仓库 P4/API/生产配置契约 56/56。
- 前端 301/301，ESLint 0 error / 0 warning，Prettier 和 production build 通过；核心 Playwright 18/18。
- 六域 OpenAPI 均为 breaking=0、risky=0；Prometheus 配置和 7 条规则通过 promtool；`git diff --check` 通过。

P4 收口结论：

- P4 的代码、契约、测试、登录与全栈运行闭环完成，系统在外部源波动时能够诚实降级和自动恢复，满足上述至少一个真实源的验收口径。
- 该结论不证明三个交易所网络同时稳定，也不证明策略盈利；这两项分别属于后续网络基础设施专项和需要统计样本的决策质量运营验收。

### 2026-07-26：P4 收口后审计与静默失效缺陷修复

背景：P4 于 2026-07-12 宣布收口且全量门禁为绿，但该批成果**始终未提交**。本轮对整仓做源码级复审，
发现一类此前门禁覆盖不到的缺陷——**静默失效**：功能不抛异常、测试不报错、日志无告警，
只是悄悄降级或悄悄不生效。逐项修复如下。

已推进：

- **Java → Python sidecar 内部鉴权缺失（4 处）**。`WhyEngineService`、`CepRuleCompiler`、
  `MonthlyReviewService`、`NarrativeReportService` 直连 sidecar 时只设 `Content-Type`，未带
  `X-Internal-Token`。token 启用后这些请求会被 sidecar 401，各自落入"优雅降级"分支，
  对外表现为"Python 推理不可用"。新增 `SidecarRequestFactory` 统一构造请求并注入令牌，
  `CognitionProperties.py.internalToken` 绑定既有的 `cognition.py.internal-token`
  （容器由 `COGNITION_PY_INTERNAL_TOKEN` 注入，与 `CognitionPyClient` 同源）。
  新增 `SidecarInternalTokenContractTest` 以源码扫描保证新调用点不会绕过工厂——
  该扫描当场发现了人工排查漏掉的第 4 处（`NarrativeReportService`）。
- **`CognitionRouter` 是死代码**。该类 204 行、含熔断器，但 `src/main` 与 `src/test` 引用数均为 0，
  唯一提及是 `WhyEngineService` 一行描述"由 CognitionRouter 自动回落"的 Javadoc，而该行为并不存在。
  已删除该类并修正 Javadoc：降级实际由各 Service 自身完成。
- **`/api/cognition/ops/diagnose` 路由所有权标注错误**。`OpsCopilotService` 只调用 Java `LlmGateway`，
  从不请求 Python，但注册表将其登记为 `JAVA_FALLBACK` 并声明了 pythonPath，响应还贴 `source=java-fallback`
  与空 `fallbackReason`——把"从未发生的降级"写进了审计字段。已改判 `JAVA_ONLY` 并停止贴元数据；
  `javaFallbackSuccess` 现在对非 fallback 路由 fail-fast。注意 `why` / `cep/compile` / `report/monthly`
  三条的 `JAVA_FALLBACK` 标注是准确的（Service 内部确实先代理 Python 再降级），未做改动。
- **Python 侧存在绕过 `LlmGateway` 的第二条 LLM 通道**。`app/llm_client.py` 被
  cep_compiler / ops_diagnoser / dq_diagnoser / monthly_reviewer / report_aggregator 五个模块使用，
  这些调用无响应缓存、不计预算、不写 `cog_llm_call_log`。已改为委托 `LlmGateway`，
  并按调用点补齐 `LlmPurpose`（NL_TO_RULE / OPS_DIAGNOSE / REPORT_MONTHLY / REPORT_DAILY）使预算与成本可分桶。
  保留两处既有语义：本地无密钥仍返回领域 mock；已配置 LLM 却全链路失败时抛错，
  让五个调用点各自的降级文案（含真实指标）照常生效，而不是返回网关的通用占位符。
- **LLM 成本恒为 0**。`LlmCallLogger.record()` 的 `cost_usd` 从未被 Gateway 传值，
  而 Grafana"LLM 成本与时延审计面板"仍按该列画总花费与成本趋势。现由 logger 依据
  `COGNITION_LLM_PRICE_{INPUT,OUTPUT}_PER_1M_USD` 自行折算；**未配置单价时保持 0 并把
  `status` 记为 `unpriced`**，不用估算值冒充真实成本，面板亦已加注说明避免把 0 误读为"开销可忽略"。
- **OTel / Langfuse 只有配置没有实现**。requirements 装了 langfuse 与 4 个 opentelemetry 包，
  settings 有 `otel_*` / `langfuse_*` 字段，compose 还注入 `OTEL_ENABLED`，
  但 `app/` 下没有任何 Instrumentor 或 TracerProvider 初始化代码。按"要么真接线、要么不留配置"
  全部移除，并加 `test_no_unwired_observability_config.py` 保证依赖、配置与实现不再脱节。
- **JWT 撤销 fail-open 不可观测**。`JwtRevocationService` 在 Redis 不可用时放行（与
  `InternalApiAuthInterceptor` 的 fail-closed 方向相反），此前仅一条 debug 日志。
  经评估保留 fail-open（fail-closed 会让 Redis 抖动造成全站登出，可用性代价过大），
  但补齐 `jwt.revocation.check.failures` 与 `jwt.revocation.write.failures` 两个指标
  （后者对应"用户以为登出、token 实则仍有效"）、两条 critical 告警规则，并在类注释写明这是刻意权衡。
- **跨产物基础设施缺口**。新增 `tests/test_infra_config_contract.py` 覆盖三条：
  collector 的 ClickHouse 默认库曾误写成 MySQL 的 `crypto_analysis`（建表脚本用 `crypto_data`，
  容器靠环境变量覆盖掩盖，本地裸跑会连到不存在的库）；`ads_dq_diagnosis` 在两个 init 脚本里重复定义；
  `KafkaTopics.contracts()` 漏登记 `CRYPTO_TRADES_SUSPECT`。
  补登记时发现该 topic 有生产者但刻意没有 Kafka 消费者（下游读 `ads_dq_suspect_events`），
  遂新增 `TopicLifecycle.PRODUCER_ONLY` 与 `requiresProducer()` / `requiresConsumer()`，
  使 ReleaseGate 仍校验生产者但不强求消费者，而不是为了过门禁把它降级成 OPTIONAL。
- **死代码清理**。删除 `evidence/store`（`EvidenceStore` + `ClickHouseEvidenceStore`，全仓无消费者）；
  移除 `OkxApiProperties` 的 `baseUrl` / `testBaseUrl` / `environment` / `getEffectiveBaseUrl()`
  ——collector 只走 WebSocket，没有任何 OKX REST 客户端，这几项自始至终无调用点。
- **新增常青架构文档 `docs/ARCHITECTURE.md`**，承载"系统是什么、数据怎么流"，
  与本报告（P4 阶段状态入口）职责分离，不新增 `P4-*` 子文档。

发现但**未**改动（属能力缺口，删除会把缺口固化）：

- `java_client.get_orderbook_snapshot` 与 `recall_similar_cases` 目前零调用点。前者意味着
  Agent 尚未消费真实盘口，而 `/api/internal/orderbook` 已是 P4 修正过的 canonical 实现；
  应补消费方（工具）而非删除端点。

验证范围（JDK 21）：

- Java 全量：common 119、collector 152、flink 132、cognition 118、api 699，合计 **1220，0 failure / 0 error**
  （基线 1210，净增 10：Why 令牌 2 + 配置绑定 3 + sidecar 契约扫描 2 + JWT 降级指标 3）。
- Python sidecar：**129 passed、1 live skipped**（基线 118，净增 11）；SDK 7/7。
- 仓库治理契约：**59 passed**（基线 56，净增 3）。
- 前端：66 files / **301 tests** 全绿，ESLint `--max-warnings=0` 通过，production build 通过。
- 六域 OpenAPI diff 全部 breaking=0、risky=0；Prometheus 规则 YAML 有效（promtool 由 CI 执行）；
  `git diff --check` 通过。

剩余：

- 本轮为静态与单元层面的收口；**未重新执行全栈运行验收**（起栈、登录、真实行情、Agent、
  告警简报、Paper Trading fixed-horizon）。2026-07-12 的运行结论仍是最近一次运行态事实，
  但其后已有本轮代码改动，正式发布前应重跑一次全栈验收。
- `.env.example` 未能补充 `COGNITION_LLM_PRICE_*` 说明（该文件在当前会话权限外），
  成本计价开关目前只在 `app/settings.py` 注释中说明。
- 全部改动仍未提交。
