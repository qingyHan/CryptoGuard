# CryptoGuard 综合工程审查与度量

> 审查基线：2026-07-30。本文是可复现的工程事实、能力台账、处置记录和演进约束，不是功能宣传。
> 按本轮约定，真实交易所/链上数据、真实 LLM、真实 pgvector、Podman 全栈与长期样本结论不在离线完成声明内。

## 1. 结论

项目不是空壳：实时采集/DQ、Flink 主链、告警、回测/模拟盘、认知 sidecar、运行治理均有可执行代码和
测试。首要风险也不是复制粘贴，而是能力所有权、运行时副作用、多套实现和“存在配置/路由即宣称完成”。

本轮没有沿既有结构小修小补：删除了无部署作业、无消费者 topic 链和伪模型闭环；修复跨运行时 404、
全部三组已观测互惠包依赖、假覆盖率门禁、调度双跑风险及多项高置信正确性问题；同时把 synthetic/bootstrap 模型、外部
数据依赖和未实现能力明确标出。保留项必须能回答 owner、输入、输出、失败语义、消费者和验证证据。

## 2. 可复现规模与质量基线

| 维度 | 2026-07-30 事实 |
|---|---|
| Java 生产 | 5 个 Maven 模块，478 个文件，75,095 行 |
| Java 测试 | 228 个文件，40,061 行；reactor 共 1,264 个测试 |
| 前端 | `src` 下 Vue/JS/TS 共 43,086 行；76 个 Vitest 文件、360 个测试；Playwright 10 个 spec、38 个测试 |
| Python sidecar | `src/crypto_cognition_sidecar` 5,344 行；145 passed、1 个 live golden-set 显式跳过；line 79% |
| Python SDK | `src/crypto_cognition_sdk` 13 个文件、552 行；8 passed |
| 仓库治理契约 | 90 passed（架构方向、命名/中文注释、路由 owner、topic/job、CI、schema 与静态分析 ratchet） |
| HTTP/存储 | Java method mapping 184；MySQL 初始化 26 表；ClickHouse 分层/认知表；pgvector case/chat store |
| 生产重复度 | jscpd 总体约 1.32%（Java 1.67%、JS 1.78%、Python 0.25%） |
| 静态分析 | SpotBugs 590 项、priority-1 为 0；558 项为可变引用暴露，其余为装箱/格式/序列化/构造器告警；已按模块+pattern 设只降不升 ratchet |
| 异常处理 | Java 生产 420 个 `catch (Exception/Throwable)`；已清除静态分析确认的不必要 broad catch，边界级降级仍需继续收敛 |
| 调度 | 18 个文件、23 个 `@Scheduled`；19 处有分布式协调/leader fencing，4 处为实例本地或幂等维护 |

JaCoCo 现在由 Maven verify 生命周期（CI 执行 `mvn clean install`）真实执行并阻断失败，不再被 Surefire 的 agent 参数覆盖：

| 模块 | line | branch | 强制下限（line / branch） |
|---|---:|---:|---:|
| common | 69.3% | 52.9% | 65% / 50% |
| collector | 60.7% | 42.8% | 55% / 40% |
| flink-jobs | 33.2% | 36.5% | 30% / 30% |
| cognition Java | 79.4% | 63.1% | 70% / 55% |
| API | 66.8% | 47.6% | 60% / 40% |

五个 Java 模块按指令数加权后的整体 line/branch 为 62.8% / 47.1%。

说明：门槛是防倒退 ratchet，不代表覆盖充分。Flink 仍是最薄弱模块；SpotBugs 总量也不能被“priority-1=0”
解释成无债务。当前 ratchet 禁止任何模块/pattern 增量和任何 priority-1；没有用全局 suppress 或无意义
defensive copy 把框架 DTO 告警伪装成已修复。

## 3. 功能实现深度台账

成熟度定义：

- **IMPLEMENTED_OFFLINE**：核心算法、边界和持久化/契约有离线自动化证据；真实连续运行另验。
- **CONDITIONAL**：代码真实，但依赖默认关闭、外部服务或未接通的下游。
- **EXTERNAL_ACCEPTANCE**：仓库只定义接入/消费契约，真实性依赖本轮排除的外部数据。
- **PLANNED**：不允许由占位类、路由或硬编码成功结果冒充已实现。
- **RETIRED**：已从生产源码、消费者、配置、契约、测试和文档主路径删除。

| 能力 | 成熟度 | 真实实现和边界 |
|---|---|---|
| JWT、RBAC、限流、内部鉴权、WebSocket ACL | IMPLEMENTED_OFFLINE | 安全过滤链和契约测试完整；生产 secret/可信代理/多节点 Redis 属运行验收 |
| OKX/Binance/Bybit 成交采集 | IMPLEMENTED_OFFLINE | 连接、重连、规范化、DQ、背压、leader fencing 均有测试；真实长跑排除 |
| 融合行情与源健康 | IMPLEMENTED_OFFLINE | Redis 源状态、加权中位数、ClickHouse 快照、推送均存在；融合定时器只允许 collector leader 执行；跨模块 market/DQ/source-health key 已由 `RedisKeys` 统一，market/fusion/DQ 值已切到显式 JSON/数字字符串契约 |
| depth 采集/盘口 API/流动性指标 | IMPLEMENTED_OFFLINE | producer、Redis 快照、`DepthLiquidityJob`、一分钟 ClickHouse 指标、聚合告警与条件 ReleaseGate 已闭环；统一开关默认关闭，真实深度流与 checkpoint 恢复待运行验收 |
| 资金费率/基差历史 | IMPLEMENTED_OFFLINE | 默认关闭的协调调度、严格上游校验、小时事实、历史 API、统一告警、Agent 历史优先降级和条件 ReleaseGate 已闭环；30 天连续性、真实告警送达与前端图表待后续阶段 |
| ODS→DWD→DWS→ADS | IMPLEMENTED_OFFLINE | 部署清单恰好 7 个 core Flink 作业；topic/class 机器校验；Flink/ClickHouse/throughput 监控按新鲜 subtask 分桶聚合；真实 checkpoint/吞吐排除 |
| 跨源 suspect/信任分 | IMPLEMENTED_OFFLINE | `DqSuspectEvent` 已成为 common 正式契约；偏离 σ 以短期热信号进入融合权重，滚动 DQ、偏离因子和最终逐源权重可观测；断连按缺失报价零权重和 coverage 处理，避免重复扣分 |
| 决策质量 horizon 统计 | IMPLEMENTED_OFFLINE | 独立 horizon fact 保留同 trace 多窗口 outcome；排除 synthetic 后输出成本后净收益、买入持有基准、Wilson/均值区间、分位数和成对窗口漂移；总体/来源/horizon 统一支持信号源、策略、周期和账户过滤；真实样本结论仍后置 |
| 跨所套利 | CONDITIONAL | Flink 作业、API、告警事件和工作台真实；作业默认可选，成交可行性需真实深度/费用数据 |
| 告警生命周期/去重/简报 | IMPLEMENTED_OFFLINE | 状态、审计、升级、WebSocket、通知路由有测试；外部邮件/webhook 送达率排除 |
| 外部通知重试 | IMPLEMENTED_OFFLINE | 失败扫描与重试真实；已接 Redis 调度租约和 5 分钟 execution guard，避免多副本重复外送 |
| 非严重告警邮件摘要 | IMPLEMENTED_OFFLINE | 上一 UTC 自然日按用户聚合；显式 EMAIL 规则、alertId 去重、候选截断声明、先持久化后外送、稳定幂等键和原载荷重试均有离线测试；真实提供方幂等与到达率排除 |
| 用户策略监控 | IMPLEMENTED_OFFLINE | CRUD、价格/量能规则、字符串 TTL 冷却和告警真实；它是分析预警，不执行订单 |
| 回测 | IMPLEMENTED_OFFLINE | 策略、费用/滑点、撮合、持久化/临时结果、确定性测试存在；历史真实数据质量排除 |
| 模拟盘 | IMPLEMENTED_OFFLINE | 与回测共享撮合内核，支持手工/自动喂价和决策轨迹；连续真实行情验收排除 |
| DQ 隔离、incident、自治处置 | IMPLEMENTED_OFFLINE | quarantine、诊断、审计、人工覆盖、处置指令/状态均存在；多节点故障注入排除 |
| collector 负载档位恢复 | IMPLEMENTED_OFFLINE | 目标切换/提交与回滚切换/提交失败均有 characterization；指标已强制注入生产构造链，最近结果进入状态接口，回滚失败以运行态不一致阻断 ReleaseGate；真实连接故障注入排除 |
| 模型信号、后验评估、注册表、闸门 | CONDITIONAL | 评分/评估/受限生命周期代码真实，操作者由认证上下文派生；内置 baseline/ONNX 明确为 synthetic/bootstrap，仍没有自动重训/影子晋升 |
| cognition chat/Why/CEP/诊断/report | CONDITIONAL | Python 主路径、Java 确定性降级和跨运行时双向独立 token/路由契约真实；对话会话由 Sidecar 独占并按 Java 身份校验；真实 LLM 质量和 pgvector 数据排除 |
| 认知案例回标、日报/周报 | CONDITIONAL | 算法/邮件编排真实，已通过 cognition 出站端口复用 Redis 分布式调度；外部数据/SMTP 排除 |
| Ops Copilot | CONDITIONAL | 仅使用部署版本、构建时间、实例/JVM 运行证据；LLM 质量和 ClickHouse 实际写入另验 |
| 反事实回放 | CONDITIONAL | Java 读取观测转账/K 线后生成显式 synthetic sensitivity scenario；证据缺失 fail-closed，输出禁止因果声明 |
| CEP 编译/dry-run | CONDITIONAL | 编译可走 Python + Java fallback；dry-run 仅支持 1–2 步 K 线确定性近似，严格拒绝超范围规则并公开 limitations |
| 扩缩容建议 | IMPLEMENTED_OFFLINE | `FlinkScalingAdvisor` 是有输入校验和测试的确定性 advisory calculator，不会直接变更集群 |
| 链上流 | EXTERNAL_ACCEPTANCE | schema、表和查询端存在，生产源/ETL 在仓库外；不能声称仓库已实现链上采集 |
| market stats 推送链 | RETIRED | producer 不存在、只消费旧 Redis key 的伪链已连同 topic/前端订阅/文档删除 |
| 自动模型重训/自动晋升 | RETIRED→PLANNED | 原实现伪造样本、模型 URI 和“24h 验证通过”；公开路由、服务、测试已删除，未来按真实流水线重建 |
| 三个重复告警 Flink 作业 | RETIRED | 从不部署且与主告警 owner 重复/错误，源码、测试和脚本引用已删除 |

## 4. 本轮已处置的工程问题

### P1/P2 正确性与真实性

- 修复 **JaCoCo 假门禁**：late-evaluated `argLine`、模块 line/branch 下限、`haltOnFailure=true`，CI 仅执行一次 reactor `clean verify`。
- 修复 Java 调用不存在的 Python `/api/cognition/report/aggregate`；增加 sidecar 路由及 Java 必需路由契约测试。
- 删除伪 `ModelRetrainService`/`ModelDriftService` 及两个公开写路由。原实现会在 ClickHouse 失败时伪造反馈、
  注册不存在的 ONNX URI，并硬编码“24h shadow validation passed”后立即晋升。
- 训练脚本默认从 ClickHouse fail-closed；synthetic 只能显式选择。内置模型元数据记录真实 SHA-256、
  `SYNTHETIC/bootstrap` provenance 和数据窗口；开发 LLM mock 返回 `fallback_used=true`、零 token/latency。
- 修复 Redis nullable increment、long 时间运算、错误 Map 迭代、显式 provenance 降级、动态 SQL 参数化和资源关闭吞错。
- 外部通知重试、案例回标、日报/周报加入分布式协调；融合行情只由 collector leader 刷新。

### 架构与契约

- 以 `RealtimeEventPublisher` 出站端口解除 `service → websocket`；安全属性归入 security，解除 `security → config`。
- 将 Sidecar HTTP 客户端/route registry 与 inbound internal controller 分包；把 494 行监控业务从 controller
  下沉为 `DataFlowMonitorService`，消除 `cognition.sidecar ↔ controller/service`。
- 将 `CognitionController` 从 2,087 行降至 639 行；`CognitionKpiQueryService` 从 1,380 行降至
  162 行，只组合 feedback、agent experience、decision quality、paper trading 四个 query provider。
  DQ 的跨运行时调用、结构校验与规则降级归入 `DqDiagnosisService`；控制器和聚合服务均不再持有
  `JdbcTemplate` 或 SQL，架构测试禁止回流。
- 删除 Java 全套 LLM 客户端、Prompt/密钥配置和重复告警解释链。Java → Python 统一依赖
  `CognitionSidecarGateway`，唯一 HTTP 适配器持有双向独立令牌、超时与低基数传输指标；DQ/Ops
  改为 Python 主路径加 Java 确定性规则降级。
- Python Sidecar 与 SDK 均迁入标准 `src` 布局；案例库收口为 Java 数据 owner，SDK 收口为 Java 公共
  API 客户端。新增源码规范门禁，统一 Python/Java/Vue 命名和新边界中文注释，并启用 Ruff format CI。
- DQ 诊断不再直接信任任意 LLM JSON：cause/action 必须来自受控枚举，confidence 必须位于 0–1，
  reason 必须非空，否则进入确定性规则降级；可变列表 DTO 使用 defensive copy。
- 月报删除“无样本默认 75% 胜率”和 `60 + rate × 40` 认知得分。由于 `cog_feedback_log` 没有
  `user_id`/outcome，现只公开全局建议接受率、样本数和 `AVAILABLE/NO_SAMPLE/UNAVAILABLE`，
  ClickHouse 新列保留真实语义，旧 `cognitive_score/verdict_accuracy` 仅兼容且不再写入。
- 以 build identity / market query port 消除 `service ↔ service.support`；最终 jdeps 未发现 API 内互惠包依赖。
- Ops Copilot 删除 Git shell/worktree 取证，改为 build/runtime evidence，并将 ClickHouse 字段迁移为
  `runtime_evidence`；删除 Python 中无人消费的 Ops 与调用不存在 Java 端点的 sandbox 路由。
- CEP dry-run 修复 `dws_kline_1m` 列名、规则范围静默截断和固定 30 天分母；无数据返回
  `INSUFFICIENT_DATA`，频率按实际覆盖窗口计算，不再把零匹配谎称为“漏报率 100%”。
- 前端 CEP 快捷命令改为消费真实 `totalTriggers/matchedTimes/status/engine/sampleBars/observedDays/limitations`；
  删除不存在的 Mini-Cluster 部署、虚构健康评级和“适合注入主网”结论，并用组件测试锁定。
- Kafka DWD 契约补齐 `CrossSourceValidator`、`TrustScoreRollingJob`；quarantine 两端和 7 个部署作业由根治理测试锁定。
- 删除不存在的 depth consumer 声明；路线图能力不再出现在“当前消费者”契约中。
- 删除无引用/纯转发代码：`FusedTicker` v2、`TimeSyncValidator`、`FusionCalculator`、
  `TechnicalFeatureCalculator`、Flink `TechnicalIndicators` 继承壳和 Python 自定义测试 runner/path 注入。
- 删除三个不部署的重复 Flink 作业；唯一价格/量能告警 owner 回归 `KlineAggregationJob`。
- 完整退役 `crypto-market-stats`：API listener/WebSocket、前端 subscription、Redis key、Kafka topic、部署脚本及测试同步清除。
- OpenAPI 六域 baseline 同步两条有意删除的伪模型路由；当前 diff 为零。

### 工程门禁

- 前端 ESLint、Prettier、Vitest、build；Python Ruff、pytest、SDK；模型产物验证；OpenAPI diff；仓库治理测试进入 CI。
- Python 运行/开发依赖在 `pyproject.toml` 以基础依赖和 `dev` extra 分层，pytest 收集范围固定；模型验证器不再把缺失 registry manifest 打印成 pass。
- SpotBugs 高优先级问题清零；修复 nullable query result、无效并发 monitor、吞关闭异常、死字段、
  重复分支和不必要 broad catch 后由 652 降至 590。新增 baseline 比较器按模块+pattern 禁止回升。

## 5. 仍需继续的结构性问题

| 优先级 | 问题与证据 | 失败方式 | 最低可接受演进 |
|---|---|---|---|
| P3 / RUNTIME | cognition 仍保留五类 Java 确定性降级，尚无真实流量窗口证明可删除 | 长期保留会增加包体、测试与语义漂移风险 | 按 ADR-0002 采集真实 fallback/结构失败率，达到阈值后逐路由另立删除 ADR |
| P2 | 巨型状态类：`DqIncidentMonitorService` 约 1,342 行、`DataCollectorService` 约 1,270 行 | incident/collector 的状态机、生命周期和副作用高度集中 | 按状态机、连接生命周期和副作用端口拆分，不再新增同类职责 |
| P2 | 425 个 broad catch | item/batch/system 失败语义混杂，可能误报成功 | 先治理写副作用、鉴权、模型晋升边界；异常需携带原因码和可观测结果 |
| P2 | Maven used-undeclared transitives | starter/上游变更导致隐式编译破坏 | 逐模块显式声明真实直接依赖，并为 starter 误报建立窄白名单 |
| P2 | SpotBugs 590 项存量，其中 558 项是 `EI_EXPOSE_REP*` | 框架 DTO 与真正所有权泄漏仍混在一起 | ratchet 已禁止新增；逐公共边界改 immutable DTO，依赖注入对象只允许有依据的窄 suppress |
| P2 | 122 个 Java 生产文件仍有 339 个英文说明注释块 | 搜索语义和接手体验不一致，批量机翻又可能破坏业务含义 | 已建立逐文件只降不升 ratchet，新文件上限为 0；后续按业务模块审查迁移 |

这些不是“已完成”的包装项。它们已被限定了边界、失败方式和退出条件，后续不得通过新增 helper、空接口或
硬编码成功状态关闭问题。

## 6. 长期规划可实施性

| 方向 | 判断 | 必要前提与停止条件 |
|---|---|---|
| 30 天决策质量闭环 | 可实施 | 连续喂数、中断恢复、口径冻结、最小样本量/置信区间；缺分母不发布收益结论 |
| Python cognition 全面主路径 | 可实施但迁移未完成 | 路由 owner、fallback telemetry、密钥迁出、混合版本回滚；每迁一路删除一份旧 owner |
| 多副本与自治恢复 | 有条件可实施 | Python sidecar 的 K8s 工作负载、Service、PDB 与最小网络策略已补齐；锁租约/fencing/幂等/重放仍需故障注入，静态清单不能替代 24h 双副本证据 |
| 真实模型训练闭环 | 可实施，当前未实现 | 数据集版本、可复现训练、artifact hash、离线门槛、canary、人工审批、回滚演练；禁止自动晋升占位 |
| depth/资金费率数据面 | 有明确价值假设 | 每条新管道必须先定义消费者、存储、告警和删除条件；没有下游不启用采集 |
| SSE/更多外送渠道 | 技术可行、优先级低 | 先量化 WebSocket/轮询和现有渠道的可靠性与用户价值 |
| 新工作台/新 Agent 工具 | 暂停横向扩张 | 先完成 cognition owner 收口、巨型类拆分和 Flink 覆盖率提升 |

推荐执行顺序：先按 ADR-0002 完成真实 fallback 观测和删除决策，再拆 DQ incident 与 collector 连接
生命周期，随后以 Flink 关键 job 为单位提高覆盖率与故障测试，最后才建设真实训练或新的数据管道。

## 7. 复现命令与证据边界

```bash
mvn clean install
mvn -q spotbugs:spotbugs
python3 tools/quality/spotbugs_baseline.py
python3 -m pytest tests -q

cd crypto-cognition-py
python3 -m ruff check src tests promptfoo
python3 -m ruff format --check src tests promptfoo
python3 -m pytest tests -q

cd ../crypto-cognition-sdk
python3 -m ruff check src tests examples
python3 -m ruff format --check src tests examples
python3 -m pytest tests -q

cd ../crypto-frontend
npm run lint:check
npm run format:check
npm run test:unit
npm run build
npm run test:e2e:core
```

离线通过只能证明代码、契约和确定性行为。真实行情连续性、外部送达、真实 LLM grounded quality、真实
pgvector 召回质量、多副本 24h 与全栈部署必须在对应运行环境留下时间窗、版本、样本量和失败记录后，才可升级成熟度。

## 8. 同日复核后的第二批落地

- 修复 Sidecar HTTP 指标在 query string 存在时无法归一化 session ID 的问题，禁止 user/session 值进入
  Prometheus `route` 标签；列表与消息路由均有回归测试。
- 本地 LLM 桩改为按 `LlmPurpose` 显式分派；月报不再依赖提示词关键字，也不再输出没有证据的心理诊断。
- 报告聚合器开始校验并使用 Java 传入的严重度分布；无效 JSON 明确标记为不可用，LLM 和规则降级
  两条路径都保留这项事实。
- 修复 Promptfoo 模板路径和真实案例召回命令；配置测试会验证模板真实存在，案例召回明确由 Java API
  拥有，`oracle` 只证明离线评测链路。
- Sidecar 包元数据、FastAPI 版本和 Python→Java caller header 收口到包内 `__version__`；运行与开发依赖
  收口到 `pyproject.toml`，CI 和镜像均直接安装包，删除重复 requirements 与无消费方的 lockfile。
- Python 中文注释门禁扩大到生产、测试、评测、示例、仓库工具与治理测试，现有范围内英文说明注释清零；
  SDK 示例文件统一为 `snake_case`。
- 环境模板明确平台 Compose 与 Sidecar 独立进程的责任，删除重复变量，并新增唯一性与映射契约测试。
- 文档按 architecture/development/plans/reviews/adr 语义目录治理；阶段规格和巨型实施流水账移出仓库，
  唯一有独立证据价值的 2026-06-12 运行记录保留为带日期历史快照。空包目录同步清理。

## 9. 全仓连续复核后的第三批落地

本批次从规划追踪矩阵继续向控制器、持久化、跨运行时、部署和浏览器边界下钻，采用“证据—失败方式—
影响—可靠修复”口径。以下结论均已落地代码与离线回归，不把真实运行排除项包装成完成：

- **模型治理**：注册接口不再接受 `ACTIVE/APPROVED/RETIRED` 等越级状态；审批、晋升和回滚分别限定合法
  前置状态，终态不能由注册覆盖；操作者、审批人和晋升人由认证上下文派生，客户端字段不再进入审计。
- **用户资源边界**：月报、反事实分享、看板（退役前审查）不再信任请求体或 query 中的 `userId`；私有资源
  读取必须匹配当前用户。共享回放不再公开稳定用户指纹，mutation JSON 递归删除敏感字段。
- **Sidecar 会话边界**：继续对话对现有 `sessionId` 执行原子所有权校验，历史读取再次带 owner 条件；Java
  路由模板拒绝 `../`、查询串和片段注入，避免外部用户借带内部令牌的网关访问其他 Sidecar 路由。
- **数据安全**：Sidecar 发现 legacy chat schema 时不再 `DROP` 会话/消息表，改为原位补列、角色回填和
  非空约束；回归测试明确禁止迁移 SQL 出现 `DROP TABLE`。
- **空壳退役**：`dashboard/save|load|share|gallery` 没有前端/SDK 消费者，对应 `user_dashboards` 又不在
  MySQL 初始化事实源，真实环境必然失败。该路由组、服务、实体、Mapper 和 mock-only 测试已一并删除；
  新增治理测试，任何 MyBatis `@TableName` 都必须在 MySQL schema 事实源中有建表定义。
- **运维与部署**：五个演练脚本从已退役 `/api/v2` 切到真实无版本路径；Kafka 压测必须携带 bearer token，
  监控读取失败立即停止，不能生成伪成功报告；该脚本进入 Windows PowerShell 语法门禁。stage API/前端
  HPA 范围已覆盖声明的 2 副本目标。
- **边界错误语义**：Sidecar 全局 500 不再回显内部异常文本；Python→Java 客户端对 alert path segment
  编码并把无效 JSON 转成稳定 502；公共 SDK 同样把无效 JSON/响应 envelope 映射为类型化 502。
- **生产可观测**：生产 Logback 改用 Spring Boot 结构化 Logstash encoder，避免手写 pattern 产生伪 JSON
  多行日志；SpotBugs 已清理死方法、Flink 构造器异常和部分真实可变引用，并同步下调 ratchet 上限。
- **E2E 真实性**：公开入口与受保护工作台分开治理；四个主题 spec 共享无后端 SockJS/STOMP 隔离。当前
  全量为 10 个 spec、38 个 Playwright 测试，CI core 仍只含 Dashboard/Market，不能误写成 47 个。

仍未声称完成：真实交易所/LLM/外送、完整栈、多副本 24h、30 天统计、自动训练编排、B11 legacy 停写、
SSE、P4 视觉门面与固定截图基线。这些项的缺失不会再由空路由、配置项、mock 测试或静态部署清单代替。
