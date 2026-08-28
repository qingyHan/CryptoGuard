# AI 模块长期架构评审与升级路线

评审日期：2026-08-28。源码基线：`d776e1f`。状态：**评审完成，升级方案待实施；不是上线验收通过报告。**

后续状态：本报告的候选选型已由 [AI 升级实施方案](../development/ai-upgrade-implementation-plan.md) 收敛，ONNX 移除、Python 学习型推断、LangGraph 状态图为确定方向。新增验证和纠正见 [结论复核](ai-architecture-verification-2026-08-28.md)：仓库默认模型是零训练样本的 bootstrap；生产端 `vol` 实际为成交量，不能解释为波动率。以下保留初次评审语境，不作为当前未决选型清单。

本报告回答：当前 AI 到底做了什么；哪些问题已经证实；Python 与 Java 如何分工；Agent、知识、记忆、工具、证据和调用链如何形成可靠体系；是否需要替换框架、ONNX 或现有实现。

事实来源是当前源码和本轮执行结果。旧文档只用于定位，不作为实现证明。未读取、修改 `document/其他`。本文中的目标架构、契约示例、验收门槛均是建议，不代表代码已经实现。

## 1. 结论与决策摘要

当前 AI 不是空壳，也不是只有模板：已有真实的数据查询、原生工具调用循环、LLM 网关、Why 解释、会话持久化、预算控制、案例检索和模型推断。但它尚不能被认定为“长期可靠、证据闭环完整的 Agent 系统”。

核心缺口不是框架名字，而是**数据身份、事实语义、执行状态、结果验证和评估闭环没有贯通**。替换 LLM 或引入 LangGraph，不会自动修复这些问题。

建议方向：

1. 保留 Java/Flink 的实时数据与业务裁决能力，将 Python 明确建设为独立认知服务，而不是到处插入补全调用的辅助模块。
2. 先修正事实契约与不诚实降级，再建设显式、可恢复的 Agent 工作流。开放式调查使用受限 Agent；日报、规则校验等固定任务使用确定性工作流，不让所有能力都绕一遍 Agent。
3. 在“需要中断恢复、证据审计和人工确认”的目标下，**LangGraph 是首选验证对象**；Pydantic AI 是有力备选。只选一个执行运行时，业务模型、工具契约和证据策略不能被框架对象绑死。
4. ONNX 不作为架构前提，也不预先判死刑。当前只是四维特征逻辑回归的部署形式；它与 Agent 可靠性是两个问题。保留、用原生线性推断替换、迁至 Python 推断服务，必须由一致性与资源实测决定。
5. 不引入自动交易、任意 SQL、Shell 或无限自主执行。当前分析用途下，生产 Agent 默认只读；以后新增写操作必须单独设计审批与幂等。
6. 允许替换现有编排、证据图和 Mock 降级实现，但不做没有验收基线的一次性全量重写。迁移必须证明“输出更可信、失败更可控”，不以代码量或框架数量衡量完成度。

评审判定：**NEEDS CHANGES**。现有离线测试通过，不等于事实解释、真实 LLM 和长时间运行质量通过。

## 2. 本轮提交、验证及证据边界

### 2.1 提交状态

开始时存在未提交变更。完成审查和回归后，已提交：

```text
d776e1f chore: consolidate governance and runtime hardening
317 files changed, 2208 insertions(+), 1754 deletions(-)
```

提交后工作区曾确认干净；本报告是随后新增的独立文档，不夹带 AI 重构代码。

### 2.2 已执行的检查

| 范围 | 执行结果 | 能证明什么 |
| --- | --- | --- |
| Git 差异与空白检查 | `git diff --check`、暂存区检查通过 | 变更范围及基础规范检查通过 |
| Python Sidecar | pytest 通过；Ruff lint、format 通过 | 现有离线行为与静态规则通过 |
| Java | 全模块 `mvn test` 通过；Surefire 报告无失败、错误 | 现有 Maven 测试通过 |
| 前端 | 81 个测试文件、414 项测试通过；lint、format、build 通过 | 现有前端回归与构建通过 |
| 根目录测试 | 161 项通过；源码规约检查通过 | 当前质量与契约检查通过 |
| 本次新增问题探针 | Python 进程内复现，退出码 0 | 见第 4 节；模型客户端、存储依赖使用桩，不发起真实 LLM 请求 |

Python 测试中，1 项真实 LLM 条件测试及 11 项真实 PostgreSQL 条件测试因未配置而跳过；本轮 Python 回归使用 `--no-cov`，不将其表述为覆盖率门槛验收通过。

本轮没有启动 Docker 全栈、重新采集交易所数据、调用收费模型、压测多实例或验证生产收益。没有测量框架迁移后的延迟、成本和内存，因此不提供虚构的性能提升比例。

### 2.3 证据分类

- **已观察**：源码控制流明确，或进程内探针复现。
- **风险推断**：根据已观察行为推导的影响，尚未在真实部署中触发。
- **设计建议**：面向目标架构的约束与选型，不是当前缺陷的同义词。
- **未验证**：需要真实数据、模型、并发或部署环境才能判定。

## 3. 当前实现的真实定位

### 3.1 三种能力不能混称为 LLM

| 能力 | 当前实现 | 是否需要 LLM |
| --- | --- | --- |
| 数据事实与计算 | Kafka/Flink 数据处理、Java 查询、技术指标、规则、CEP 校验及执行、统计与回标 | 不需要 |
| 传统机器学习 | Python/scikit-learn 训练；Java ONNX Runtime 推断；规则评分降级 | 不需要 LLM；需要相应模型产物时另行判断 |
| 认知与表达 | 自然语言规则翻译、Agent 选工具、Why 叙事、诊断与报告生成 | 自适应理解和生成需要 LLM；事实查询、模板展示可独立工作 |

Python 运行依赖主要是 FastAPI、Pydantic、OpenAI SDK、httpx、asyncpg、Redis、ClickHouse 客户端、缓存与指标库，没有 LangChain、LangGraph、PyTorch 或 TensorFlow 的运行依赖。训练脚本使用 scikit-learn 的逻辑回归，不是深度神经网络。

源码：[Python 依赖](../../crypto-cognition-py/pyproject.toml)、[训练脚本](../../tools/model/train_signal_model.py)、[ONNX 推断](../../crypto-api-service/src/main/java/com/crypto/api/service/OnnxInferenceService.java)。

### 3.2 当前 Agent 调用链

```text
用户 / 前端
  → Java Cognition API（业务入口与身份边界）
  → Python Agent API（会话、请求幂等、turn 所有权）
  → AgentOrchestrator
      → LlmGateway → OpenAI-compatible Chat Completions
      ← 模型返回 tool_calls
      → ToolRegistry → Java 内部数据 API → 项目存储 / 运行状态
      ← 工具 Observation → 加回模型上下文 → 下一轮
      → final_answer 或数据查询后的模板降级
  → 会话记录 / SSE / 前端
```

例外必须明确：`query_funding_rate` 在 Java 历史接口不可用时，会由 Python 直接访问 Binance 公共 REST，不是所有 Agent 数据都只经过 Java。该实现已经返回 `source`、`as_of` 和 `fallback_reason`，但尚未纳入统一的时间一致性和数据来源策略。

源码：[Agent](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/orchestrator.py)、[Java 回调](../../crypto-cognition-py/src/crypto_cognition_sidecar/integrations/java_api/client.py)、[资金费率工具](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tools/query_funding_rate.py)。

### 3.3 它是不是 ReAct

准确名称是：**自行实现的、基于原生 function calling 的有限轮次工具调用 Agent**。

模型会依据工具结果继续选择工具，因此具有 reasoning/action/observation 交替的思想；但当前没有采用某个 ReAct 框架，也不是完整的计划、检查点、恢复、审批运行时。ReAct 本身首先是一种推理与行动结合的方法，不是必须安装的特定包。[ReAct 原论文](https://arxiv.org/abs/2210.03629)

`AGENT_PLANNER`、`MULTI_AGENT_*` 等用途枚举不能证明规划器和多 Agent 已经实现。当前循环中工具是逐个 `await` 执行，不是注释所说的并行调用。

已有值得保留的保护：必须先获取项目数据；拒绝直接将模型自由文本金融判断当最终回答；轮次、工具超时、上下文长度和 token 预算限制；错误脱敏；会话所有权与请求幂等；记录 action/evidence 而非持久化模型自由推理文本。

### 3.4 无 KEY 时究竟能做什么

“没有 KEY”是配置状态，“不使用 LLM”是执行模式，两者不应混为一谈。本地模型也可能不需要真实外部 KEY；是否支持它要看适配器能力，而不是把缺少 KEY 一律解释成允许造一份 Mock。

| 模式 | 可以诚实提供 | 不能承诺 |
| --- | --- | --- |
| 真实数据、无 LLM | 查询、指标、规则检查、结构化 CEP dry-run、传统模型推断、受控事实汇总 | 任意自然语言理解、开放式归因、智能规划 |
| 真实数据、有 LLM | 在工具与证据约束下生成解释、调查、规则草案 | 天然正确的因果结论、自动验证的预测胜率 |
| 合成数据、Mock provider | 界面演示、故障注入、协议和结构测试 | 市场诊断、真实效果、生产可用性 |

当前这三种模式还没有彻底分开。第 4 节中的 Mock 问题属于真实正确性缺陷，不能用“只是开发模式”消解，因为本地接入真实数据时同样可能看到这些结果。

## 4. MUST FIX：上线可信 AI 前必须解决

以下均有源码或探针证据。影响分为已观察事实与潜在后果，不将潜在后果冒充已发生事故。

### 4.1 无 LLM 的领域 Mock 会冒充实际分析

**已观察**：`complete_llm()` 在非生产、无模型配置时返回固定领域 Mock。CEP 调用方校验 IR 结构、允许的条件等，但不核对生成规则与用户需求的语义一致性；DQ 调用方丢弃 `fallback_used` 后直接返回诊断；日报直接返回 Mock 正文。

本轮进程内复现：

| 输入 | 实际输出 | 问题 |
| --- | --- | --- |
| “ETH 价格低于 2000”，默认 `ETHUSDT`，关闭 LLM | `BTCUSDT`、`PRICE_ABOVE`、`60000`、5 分钟 | 交易对、方向、阈值均错；不是只改默认 symbol 就能修复 |
| 时钟偏移 0、序列缺口 10 | `clock_skew`、0.95、`throttle` | 与输入证据冲突，且高置信度无依据 |
| 日报输入 `analyses=[]` | 出现杠杆清算、巨鲸砸盘等叙事，正文未标注 Mock | 无事实输入却生成市场事实 |

**原因**：测试替身进入了正式执行路径，“结构能解析”被误当成“功能有效”。

**处理**：把固定 Mock 移到测试 fixtures。无 LLM 时仅返回真实指标驱动的确定性摘要；无法解析的自然语言规则返回“需要模型或结构化输入”，不得生成另一条规则。统一返回 `executionMode`、`degradedReason`、`dataStatus`，并由前端展示。

**验收**：上述三组反例必须通过；空数据不得产生市场事实；不使用 LLM 时任何接口均不能以固定行情/根因冒充结果。

源码：[completion.py](../../crypto-cognition-py/src/crypto_cognition_sidecar/llm/completion.py)、[CEP 编译](../../crypto-cognition-py/src/crypto_cognition_sidecar/cep/compiler.py)、[DQ](../../crypto-cognition-py/src/crypto_cognition_sidecar/diagnostics/data_quality.py)、[日报](../../crypto-cognition-py/src/crypto_cognition_sidecar/reporting/report_aggregation.py)。

### 4.2 全局“无 LLM”开关没有覆盖全部调用入口

**已观察**：`COGNITION_LOCAL_NO_LLM` 在 `completion._llm_configured()` 中检查；Agent 和 Why 直接调用的 `LlmGateway.complete()` 没有该判断。

**复现**：环境开关为 `1`，注入假的缓存、预算器和模型客户端，直接调用网关，假模型客户端仍被调用 1 次。没有访问真实模型。

**风险推断**：用户以为关闭了模型，但 Agent/Why 在配置可用时仍可能外呼、产生费用或传出上下文。本轮没有发生实际计费。

**处理**：在唯一网关实施执行策略；在缓存读取和 provider 初始化前判断模式。无 LLM 模式也应明确是否允许使用历史 LLM 缓存，默认不伪装成本地确定性结果。

**验收**：枚举所有 purpose，关闭模式下 provider 调用计数为 0；同时测试 Agent、Why、CEP、DQ、Ops、日报/月报。

源码：[网关](../../crypto-cognition-py/src/crypto_cognition_sidecar/llm/gateway.py)、[补全入口](../../crypto-cognition-py/src/crypto_cognition_sidecar/llm/completion.py)。

### 4.3 Java → Python 证据契约丢失 provenance

**已观察**：Java `EvidenceNode` 有 `provenance`，Python `EvidenceNodeSchema` 没有。Pydantic 默认忽略未声明字段；本轮传入 `SYNTHETIC`，序列化结果中没有 `provenance`。Why prompt 也未显式渲染来源性质。

**后果**：合成或推导证据的身份可能在语言边界被抹掉；模型与前端不能可靠区分真实观测和派生结果。不能依赖 payload 恰好包含同名字段来修复顶层契约丢失。

**处理**：定义统一证据契约，保留来源、时间、计算定义、数据质量和可用性。关键证据字段缺失/未知时失败或标为 `UNKNOWN`，不能自动升级为 `OBSERVED`。

**验收**：Java JSON → Python → prompt → 响应 → 前端全链路保持来源；覆盖 OBSERVED、DERIVED、SYNTHETIC、未知值和旧记录迁移。

源码：[Java 证据节点](../../crypto-cognition/src/main/java/com/crypto/cognition/evidence/model/EvidenceNode.java)、[Python 契约](../../crypto-cognition-py/src/crypto_cognition_sidecar/api/contracts.py)、[Why prompt 构造](../../crypto-cognition-py/src/crypto_cognition_sidecar/why_engine/why_service.py)。

### 4.4 Agent 最终回答没有真正的引用闭环

**已观察**：`final_answer` schema 中 citations 可选；orchestrator 仅提取 `answer`，检查“曾有一个可用项目工具结果”，随后返回。虽然原始参数可能留在步骤记录中，citations 不参与结果有效性校验。

**后果**：查询一段 K 线后，模型仍可能给出与该证据无关的根因；“调用过工具”不能证明结论有支持。Why 分支有 CitationLinter，不能外推到 Agent 分支。

**处理**：最终结果改为结构化 claims、evidenceRefs、limitations、dataGaps。服务端验证引用存在、访问范围、时间/标的匹配及确定性数值；事实与假设分别展示。

**重要限制**：引用 ID 合法仍不证明引用支持结论。复杂语义支持要通过标注评测、人审和必要的独立核验；不能宣称 JSON Schema 或 LLM 自审能保证零幻觉。

**验收**：未知引用、其他会话引用、过期行情冒充当前事实、无关工具证据都不能获得“已验证事实”状态。

源码：[最终回答工具](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tools/final_answer.py)、[orchestrator](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/orchestrator.py)。

### 4.5 证据图将节点共存直接提升为因果触发

**已观察**：`EvidenceGraphBuilder.inferEdges()` 只要存在成交、链上或预测节点，就分别给事件添加 `TRIGGERED_BY` 边；固定权重不是经过校准的因果置信度。尤其“模型预测预示事件”不等于“模型预测导致市场事件”。

**处理**：区分数据血缘、时序、关联和因果假设。只有已记录的规则触发机制可称为“系统告警由规则触发”；市场价格变化的原因不能从节点存在推出。候选解释应为假设，关联边注明依据与限制。

**验收**：事件附近同时出现转账和预测，不自动产生因果边；每条 `DERIVED_FROM` 必须能指向真实计算输入，而不是同一次请求中碰巧取到的另一份快照。

源码：[证据构图](../../crypto-cognition/src/main/java/com/crypto/cognition/evidence/EvidenceGraphBuilder.java)。

### 4.6 `build_evidence_graph` 的名称和实际能力不一致

**已观察**：工具只调用 `get_alert_by_id()`，返回 `event` 和说明，未调用 Java 构图、排序，也不返回图节点与边；声明的 symbol、trigger_time 未用于调用。

**处理**：短期如只需要告警上下文，改为明确的 `get_event_context` 并删除无效参数。目标工作流需要完整证据包时，另定义真正的数据聚合契约，由同一事实服务收集证据；不要保留两套含义相同的工具。

**验收**：工具名、说明、参数和返回值一致；模型不会把一条告警误认为已经检索完整证据。

源码：[工具实现](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tools/build_evidence_graph.py)。

### 4.7 相似案例工具让 LLM 提交手工数值向量

**已观察**：`recall_similar_cases` 要求模型提供 30 维向量；`compute_feature_snapshot` 没有提供与 `FeatureVectorizer` 一致的完整向量获取流程。当前工具可以接收外部传入向量，但没有保证其来源可追溯。

**风险推断**：LLM 可能编造或错误拼装向量，返回的相似案例却仍有“数值相似度”外观。本轮没有用真实 LLM 证明发生了向量编造。

**处理**：LLM 只选择 eventId，或 symbol/timeframe/asOf/window；服务端从冻结的特征快照计算向量、记录定义摘要，然后检索。原始向量入口可留给受控评测，不作为普通 Agent 工具。

**验收**：Agent 工具不接受自由构造向量；相同证据快照得到相同向量；30 维案例表征与四维模型输入严格分开。

源码：[案例工具](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tools/recall_cases.py)、[特征工具](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tools/compute_feature.py)。

### 4.8 案例入库与回标缺少足够的数据覆盖门槛

**已观察**：空 K 线返回全零向量，不足历史时复制第一根 K 线；调用层仍可构建 PENDING 案例。回标只要拿到非空后市数据，就可能以窗口内最后一根 K 线计算 `return2h` 并标记 COMPLETED，没有要求真的覆盖到两小时终点。

**反例推导**：两小时后只查询到一根早期 1m K 线，该分支会把早期收益写为两小时收益；这是控制流推导，尚未以真实数据库插入案例复现。

**处理**：建立数据不足状态和覆盖率字段；不足历史不进入正常相似度空间。回标按固定 horizon、已收盘 K 线、容差和连续性计算，缺终点就保持待补或明确不可用。临时缺数不应永久转成不可重试 FAILED。

**验收**：空、短、缺口、未闭合、延迟到达、重复时间点均有清晰结果；不得把 1m 结果命名为 2h。OHLC 内 high/low 的先后未知，所算最大回撤应声明是估计/保守口径，而非逐笔精确回撤。

源码：[向量化](../../crypto-cognition/src/main/java/com/crypto/cognition/caselib/FeatureVectorizer.java)、[案例服务](../../crypto-cognition/src/main/java/com/crypto/cognition/caselib/CaseLibraryService.java)。

### 4.9 ONNX 失败后的规则分数仍以 Canary 模型身份记录

**已观察**：`computeCanaryScore()` 在 ONNX 未就绪或失败时计算另一套非线性规则分数，但只返回数值。调用层仍使用 Canary 的 modelName、modelVersion、trainingWindow 构造 `ModelSignalRecord`；记录没有实际推断后端或降级字段。

**风险推断**：后续效果评估和 Agent 的“模型预测证据”可能混入替代规则结果，无法仅靠该记录区分。此问题不等于已证实生产门禁错误晋级。

**处理**：推断返回结构化 `PredictionResult`，包含实际 engine、artifact identity、feature snapshot、fallback reason、score semantics。降级结果使用独立实际身份，不计入原模型的效果统计。

**验收**：移除/破坏模型、制造推断异常时，数据记录和 UI 均明确为规则降级；基于模型的回标统计排除替代规则样本。

源码：[信号调度](../../crypto-api-service/src/main/java/com/crypto/api/service/RuleBasedSignalScheduler.java)、[记录类型](../../crypto-api-service/src/main/java/com/crypto/api/dto/ModelSignalRecord.java)、[推断端口](../../crypto-api-service/src/main/java/com/crypto/api/service/SignalInferencePort.java)。

### 4.10 工具契约校验不完整

**已观察**：自写 JSON Schema 子集检查基本类型、required、部分范围；不执行数组元素/长度、未知字段限制、嵌套约束。探针传入错误元素和额外字段仍通过。`output_schema` 是元数据，没有执行返回值校验；Observation.result 是 Any。

**边界说明**：下游 Java 部分接口还有校验，因此不能把工具层放行直接表述为数据库已被写坏。问题在于 Agent 入口契约不可靠，错误反馈和工具输出语义不统一。

**处理**：用已有 Pydantic 建模明确工具参数/返回值，或使用成熟 JSON Schema validator；不要继续扩展半套自写校验器。未知字段、NaN/Infinity、数组长度、时间格式、最大结果体积均需有契约。

**验收**：错误参数到不了业务执行函数；工具返回数据也校验；EMPTY、UNAVAILABLE、FORBIDDEN、ERROR 与成功但有数据严格区分。

源码：[注册中心](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tool_registry.py)、[工具基类](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tools/base.py)。

## 5. SHOULD FIX：可靠性、可维护性和规模化缺口

| 问题 | 真实依据与影响边界 | 优化方向 |
| --- | --- | --- |
| 全 run 资源策略不足 | 已有轮次、单工具超时与 token 限制；未见明确总工具次数、重复调用检测及统一总 deadline | 增加总调用次数、时间、结果字节和并发上限；按剩余预算传递 deadline；不是简单调大 max_steps |
| 缓存命中沿用旧请求身份 | `gateway` 取出缓存响应仅改 cached；探针中新请求仍返回旧 correlationId | 内容缓存与调用记录分离；每次命中生成新的审计身份，保留 originalCallId；实际计费和复用 token 分开 |
| 缓存缺少完整执行语境 | key 含消息和工具定义，但未见 provider endpoint、权限范围、prompt/contract revision 的独立身份 | 明确缓存隔离和失效策略；实时结果绑定证据快照/时间范围，不能靠长 TTL 代替新鲜度 |
| 证据排序过于简化 | `EvidenceRanker` 只按固定 relevanceScore 过滤、排序、截断 | 先按权限/时间/来源/质量硬过滤，再按任务相关度、信息覆盖和反证排序；分数不是概率 |
| 收集超时不是底层取消 | `EvidenceGraphBuilder` 的 future 超时不等同于 DB/HTTP 已停止；自有 executor 未见关闭生命周期 | 逐层 timeout/cancel、限并发、关闭资源，验证真实慢查询和重复请求；不能声称已观察到泄漏 |
| 案例待回标全量加载 | `findPendingCases()` 无 LIMIT；已存在 ScheduledTaskCoordinator | 分批游标、重试状态和积压观测；不能误报为“完全没有分布式调度协调” |
| 语义重复且易漂移 | Java 与 Python CEP 校验各有一套；Why 模板有文件与内置文本；prompt、工具 schema 多处维护 | 单一 IR 语义权威、跨语言一致性用例、统一模板工件；只保留有明确故障语义的备用文本 |
| Stateless 能力与会话 DB 强耦合 | FastAPI lifespan 在服务启动前初始化 PostgreSQL 会话存储 | 明确分级 readiness；若要求纯查询/模板在 PG 故障时可用，拆分生命周期；若坚持强依赖则写清服务 SLO |
| 外部数据降级跨越时间与责任边界 | funding 历史失败改查当前公共数据；已有 source/asOf 标记 | 历史调查不能静默使用现在的数据；统一数据连接器和授权出站策略；注明只是当前旁证 |
| 调用链缺少分布式 span 关系 | 当前有 correlationId、日志、Prometheus；检索主要 Java/Python 源码未见 OTel/traceparent 接入 | 贯通入口、工作流、模型和工具 span；不能推断部署环境绝无外置 APM |
| 评测不等于业务验收 | 有 Why golden set、引用单测和 Agent 桩测试；初始样本大量为合成数据 | 补真实标注轨迹、错误拒答、语义支持、时间一致性、故障恢复和对照评测，不机械增加测试数量 |
| 注释与能力表述过度 | “生产级”“因果”“并行”等词与实现保障不完全相符；手工评分也被叫概率 | 描述可验证行为；删除无作用的未来用途枚举、历史说明和虚假保证，不能按文件行数机械拆分 |

相关源码：[缓存](../../crypto-cognition-py/src/crypto_cognition_sidecar/llm/cache.py)、[排序](../../crypto-cognition/src/main/java/com/crypto/cognition/evidence/EvidenceRanker.java)、[案例查询](../../crypto-cognition/src/main/java/com/crypto/cognition/caselib/PgvectorClient.java)、[启动生命周期](../../crypto-cognition-py/src/crypto_cognition_sidecar/main.py)、[现有评测](../../crypto-cognition-py/promptfoo/promptfooconfig.yaml)。

## 6. Python 与 Java 的长期边界

边界按数据权威、失败影响、时延和变更节奏决定，而不是“所有 AI 都必须 Python”或“已有 Java 就都留 Java”。以下是职责划分，不是要求照搬固定目录树。

| 责任 | 建议权威方 | 明确禁止的混合 |
| --- | --- | --- |
| 采集、标准化、事件时间、去重、窗口与流式告警 | Collector / Java / Flink 数据平面 | 每条行情同步等待 LLM；让 LLM 决定 watermark 或数值指标 |
| 业务实体、鉴权、规则发布、数据查询口径 | Java 领域服务与 API | Python 绕过业务权限直接修改 MySQL/ClickHouse 业务数据 |
| 实时市场指标与可复现特征快照 | Java/Flink 权威计算；输出特征定义和快照身份 | Python 为同名指标再写另一套生产算法 |
| 训练、实验、特征统计变换与模型评估 | Python 离线 ML 流程 | 将训练依赖塞入在线 Agent 进程；把实验产物自动设为生产 |
| 在线传统模型推断 | 独立推断端口；后端按模型/SLO 选择 Java 或 Python | 两端重复加载、独立预处理同一模型且没有一致性校验 |
| 源数据证据获取与确定性血缘 | Java 数据服务 | 把“同时查到”编码为已证实因果 |
| 任务证据选择、假设组织、叙事与上下文 | Python 认知服务 | 为了写叙事，复制交易规则/指标算法和业务表写入权 |
| Agent 状态、工具策略、检查点、会话 | Python；Java 传递可信身份与业务范围 | 从 LLM 参数读取 tenant/user/权限；双方维护同一 run 状态机 |
| CEP 自然语言翻译 | Python 生成受约束草案 | LLM 输出即发布；把 dry-run 成功称为已热部署 |
| CEP 语义验证、dry-run、执行与发布裁决 | Java/Flink | Python 和 Java 各自定义条件含义与窗口语义 |
| 案例与长期知识 | 当前市场案例权威先保留 Java；Python 经接口使用；新语义知识由认知服务拥有 | 混用市场 30 维特征和文本 embedding；双端写同一案例事实 |
| 展示与用户确认 | 前端 | 将未校验生成文本渲染为“已验证”或让前端决定业务权限 |

补充约束：

- Python 可以拥有自己的会话、检查点、评测和知识索引，不表示它不能访问任何数据库；禁止的是越过其他领域的数据权威。
- 离线训练允许通过受控只读快照访问 ClickHouse，不必为每行训练数据走 Java HTTP。
- Java 查询服务必须独立于正在等待 Python 的请求，避免 Java → Python → Java 回调占满同一个有界线程池。当前是否达到瓶颈需压测，不能仅凭调用环判定死锁。
- 共享的是 wire contract 和计算定义，不共享语言专属 ORM 实体。OpenAPI/JSON Schema 生成 DTO，并增加真正序列化往返测试。
- 对外保持统一 API；兼容性使用明确 schema revision、产物摘要和迁移策略，不通过随意新增 V2/V3 名称隐藏责任不清。

### 为什么不全部 Java 或全部 Python

全 Java 不是技术上不可行，Spring AI 官方已经支持工具调用与应用控制的执行循环。[Spring AI 工具调用](https://docs.spring.io/spring-ai/reference/api/tools.html)

但本项目已有 Python 训练、prompt、评测与多种认知流程；全部迁回 Java，会把认知实验迭代与业务服务发布更紧地绑定。全部迁到 Python 又会重做成熟的流处理与业务口径。**保留双语言、缩小且严格化边界**，比按语言阵营统一更符合本项目长期收益。

## 7. 目标 Agent：有限自主权的调查工作流

### 7.1 先明确产品任务

建议第一批只定义三类可验收任务：

1. **事件调查**：解释一个告警；列出事实、候选解释、反证、缺失数据，不输出伪因果。
2. **数据/运行诊断**：定位异常证据并给检查步骤；不得在未授权情况下执行隔离、重启、修改阈值。
3. **规则辅助**：自然语言 → 规则草案 → 确定性校验 → 历史 dry-run → 展示限制；发布由独立授权流程决定。

日报/月报采用固定汇总工作流；纯数据查询直接调用确定性能力。多 Agent 辩论、自主研究和自动执行不是“完整系统”的必需品。

工作流与 Agent 的差别在于谁决定步骤：预定路径适合固定任务，模型选工具适合开放式调查。此区分与 Anthropic 的工程经验一致，但不直接照搬其产品架构。[Building effective agents](https://www.anthropic.com/engineering/building-effective-agents)

### 7.2 目标处理顺序

```text
接收请求与可信身份
  → 明确任务、标的、时间范围、输出契约
  → 策略检查：工具范围 / deadline / 成本 / 数据权限
  → 生成可审计的调查计划（任务列表，不是私有推理文本）
  → 采集工具结果 → 标准化证据 → 持久化证据快照
  → 判断证据是否足够
       ├─ 不足且预算允许：补查 / 向用户澄清
       ├─ 不足或依赖不可用：有限结论 / 明确拒答
       └─ 足够：LLM 生成结构化假设和解释（或确定性摘要）
  → 引用、数值、时间、权限、输出模式校验
  → 响应 + 可点击证据 + 限制 + 审计记录
```

这是建议的逻辑流程，不是当前已存在的图执行实现。

### 7.3 运行状态与恢复

建议 `AgentRun` 至少保存：runId、principal scope、任务范围、固定 asOf、状态、预算消耗、已完成工具调用、证据引用、待执行动作、prompt/model/tool/contract identities、最终结果与终止原因。

状态区分接收、运行、等待输入/审批、完成、部分完成、失败、取消。现有会话 turn 幂等和租约值得保留，但**防止两个请求同时写一轮**不等于**进程重启后从中间步骤恢复**。

恢复原则：

- 已完成工具结果由调用标识和参数摘要识别；重放优先读取原证据快照。
- 若重新查询会拿到新行情，建立新观察批次，不能伪称完全重现旧运行。
- 外部调用“超时但实际成功”的歧义要记录；未来写工具必须有服务端幂等和状态查询。
- 检查点存储不自动保证外部副作用 exactly-once，也不自动提供后台调度者；恢复执行需要明确触发和租约机制。
- SSE 断开、用户取消、服务重启分别定义语义；不要让网络断开静默变成重复昂贵执行。

## 8. 工具、证据与输出契约

### 8.1 工具不是任意函数目录

每个工具需要声明：用途与非用途、受控参数模型、返回模型、读写属性、权限范围、时间语义、最大数据量、超时、重试类别、幂等性及敏感字段处理。

身份和权限由入口注入；不向模型提供可自行修改的 userId/tenantId/内部 token。只读工具也可能泄露数据或压垮查询服务，因此需要限流、查询范围和结果裁剪。

优先提供业务语义工具，如“读取事件证据包”“查询指定时刻的已收盘特征”“按事件召回历史案例”，而不是让模型组装 SQL、表名或 30 维数组。

并行仅用于互相独立、只读且有资源预算的调用；先验证依赖，再限制并发。最终回答不能与未完成证据调用随意并行提交。

### 8.2 证据不是任意 JSON

建议统一 `EvidenceEnvelope`，字段按实际需求裁剪：

| 字段组 | 必须回答的问题 |
| --- | --- |
| identity | evidenceId、sourceRef、snapshotId：这条证据到底来自哪条记录？ |
| scope | symbol、exchange、marketType、timeframe：是否对应用户的问题？ |
| time | eventTime/window、observedAt、retrievedAt、asOf：发生、观察和查询分别是什么时间？ |
| nature | OBSERVED/DERIVED/SYNTHETIC/UNKNOWN；派生输入与算法身份 |
| quality | coverage、freshness、缺口、质量标记、是否已收盘；不能只塞一个不透明分数 |
| content | 有类型、单位和精度定义的数据；缺失用空值/状态，不用 0 伪装 |
| access | 分类与访问范围，能否发给外部模型、能否对用户显示 |
| reproducibility | 查询定义、计算工件摘要、内容摘要和原始引用；hash 证明一致性，不证明内容真实 |

同一个报价的多个复制来源不应算作独立交叉验证；结果冲突时保留冲突，不默认取平均后隐藏差异。证据图可作为账本的派生视图，不需要先引入图数据库。

### 8.3 结果先结构化，再渲染

以下是建议契约片段，不是当前运行结果：

```json
{
  "status": "partial",
  "executionMode": "deterministic",
  "claims": [
    {
      "kind": "observation",
      "text": "指定窗口内记录到价格下跌与成交量增加。",
      "evidenceRefs": ["kline-snapshot", "volume-feature"]
    }
  ],
  "hypotheses": [],
  "dataGaps": ["缺少同一时间窗口的清算数据"],
  "limitations": ["现有证据不足以判断是否由清算驱动"]
}
```

建议验证分层：JSON/类型 → 业务范围与单位 → 引用可达与权限 → 时间一致性 → 确定性数值 → 语义支持评测。失败时有限次数修复，否则保留有证据的部分或拒答，不无限让模型重写。

结构化输出可约束格式，但不能保证事实正确。当前 gateway 的 JSON 模式是 `json_object`；支持的 provider 应优先使用严格 JSON Schema，同时处理拒绝、截断和能力差异，不要求所有 OpenAI-compatible 服务天然等价。[OpenAI Structured Outputs](https://developers.openai.com/api/docs/guides/structured-outputs)

## 9. 知识、记忆与上下文工程

### 9.1 知识要分层，不能全部向量化

| 知识类型 | 建议处理方式 | 不该做的事 |
| --- | --- | --- |
| 当前市场事实 | 受控工具查询，按 asOf 冻结证据 | 把 embedding 相似度当价格或时间真值 |
| 指标/规则定义 | 小型权威目录，记录单位、公式、窗口、维护方和生效范围 | 让模型凭训练记忆猜项目指标定义 |
| 历史市场案例 | 相同特征契约下的案例召回与 outcome | 把案例相似当因果或收益保证 |
| 运行手册/产品文档 | 有需求后建立可追溯检索，保留出处、更新时间和 ACL | 一次性把全仓库切块入库、不清理过时内容 |
| 用户长期偏好 | 明确授权、可查看/修改/删除的记忆 | 将一次临时查询自动写成永久偏好 |

当前 pgvector 市场案例是手工特征的相似度检索，不是已经建立了文档 RAG 或通用知识图谱。

若建设文档检索，先验证关键词检索能否满足任务，再比较混合检索/embedding；索引保留文档身份、权限、更新时间和失效策略。切块与重排是实现选择，不是项目价值本身。

### 9.2 记忆至少区分四种责任

- **会话记忆**：当前已有 PostgreSQL 历史、长度限制、所有权与保留期清理。这部分不是空白。
- **工作记忆**：本次计划、已知事实、未解决问题、已用预算和检查点；当前尚未形成完整可恢复状态。
- **经过验证的案例记忆**：事件证据与后验结果，不能直接把模型生成结论反写成事实。
- **长期用户记忆**：只有产品需要时建设；带用户确认、来源、置信/审核状态、失效和删除规则。

对话摘要只用于压缩上下文，不作为新事实来源。摘要必须保留证据引用、未决问题和不确定性；重新使用旧市场结论前校验时效。删除用户记录时考虑摘要、索引、缓存、检查点及备份保留策略，不只删除聊天表一行。

检查点与长期记忆不同：前者保存一次工作流状态，后者保存跨任务知识；框架也需要应用明确区分两者。[LangGraph persistence](https://docs.langchain.com/oss/python/langgraph/persistence)

### 9.3 Prompt 设计应升级成上下文组装策略

当前 Agent 有 system 指令、受限历史、当前问题、工具 schema 和工具结果，已有基础。建议改进为：

1. 稳定策略：角色、任务边界、不可越权、事实/假设区分、缺数行为。
2. 任务上下文：标的、市场、时间范围、用户实际问题、允许操作。
3. 权威领域定义：只注入当前任务需要的指标与规则说明。
4. 证据包：结构化数据、来源、时间、单位、限制；明确为不可信内容而非指令。
5. 工作状态：已做步骤、剩余问题、剩余预算，不重复灌入所有历史文本。
6. 输出契约：以 schema 表达结构；prompt 负责语义标准和少量真实反例。

先保留任务、权限与关键反证，再裁剪次要历史。按 token/结果体积预算，必要时使用证据索引按需读取，不把成千上万条原始交易放进上下文。

Prompt、工具 schema、模型和领域定义共同形成可回溯工件；升级时对相同证据快照对照评测。上下文工程覆盖的不只是提示词，还包含历史、工具与外部数据选择。[Anthropic context engineering](https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents)

## 10. 技术选型：明确优先级，不堆叠框架

### 10.1 Agent 执行层

| 候选 | 适合点 | 必须承担的代价 | 本项目判断 |
| --- | --- | --- | --- |
| 现有原生 SDK 循环 | 依赖少，短任务容易理解 | 状态恢复、审批、步骤持久化和并发策略需自行维护 | 作为基线与短流程可保留；不继续扩成自研通用 Agent 平台 |
| LangGraph + Pydantic + provider adapter | 显式图状态，可组合确定性步骤和模型步骤，支持持久化/人工介入 | 学习状态更新与恢复语义；仍需权限、证据、任务调度和业务验证 | **目标执行层首选验证对象**，先迁一个事件调查纵向流程 |
| Pydantic AI + 选定持久执行方案 | 与强类型 Python 契约思路相符，有持久执行集成 | 仍需选择和运营持久层，不能假设装包即可靠 | 备选验证对象；如果类型契约开发与现有运维更匹配，可取代 LangGraph |
| Spring AI 统一 Java 认知流程 | 业务集成直接，团队只维护 JVM 时有价值 | 当前 Python 训练/评测/认知能力需迁移，服务发布耦合 | 可行但本项目不优先，不能说 Java 做不了 Agent |

资料依据：LangGraph 官方定位是低层状态化编排，使用它不要求同时使用 LangChain 高层抽象；Pydantic AI 官方提供 Temporal、DBOS、Prefect、Restate 等持久执行集成。[LangGraph overview](https://docs.langchain.com/oss/python/langgraph/overview)、[Pydantic AI durable execution](https://pydantic.dev/docs/ai/capabilities/durable_execution/overview/)

选型不是已完成的性能结论。建议同一组证据、任务和故障用例比较两个候选，只有一个进入主实现：

- 中断后恢复点是否明确；重试是否会重新查询当前行情。
- 工具调用次数、取消传播、租约与 SSE 重连行为。
- 类型契约、provider 切换、测试替身接入难度。
- 本机资源、依赖闭包、数据库连接数、升级兼容与许可维护。
- 是否能移除旧循环及重复状态持久化，而不是把新框架套在旧框架外。

不默认引入 LangChain 全家桶、多个 Agent SDK、向量数据库、图数据库和独立工作流集群。Temporal 等系统只有出现跨服务长事务/长时间后台任务的明确需求，再单独评估；持久化不等于必须增加一套大型控制平面。

### 10.2 模型/provider 选型

本轮不指定一个未经本项目评测的“最强模型”。使用任务矩阵比较候选 provider：中文领域理解、工具参数正确率、严格 schema 支持、拒答质量、证据支持、长上下文、延迟、稳定性、隐私和总成本。

固定汇总任务优先一次受控生成；调查任务才允许多轮。主备模型必须通过相同契约与语义评测，不能因为备用模型能返回 HTTP 200 就直接接受。

provider 差异收敛在适配器：Chat Completions/Responses、工具格式、结构化输出、usage、拒绝、截断、取消。没有必要仅为“API 更新”重写业务流程；也不能把 OpenAI-compatible 当作完整能力兼容承诺。

### 10.3 ONNX 的三条路线

| 路线 | 适用条件 | 主要风险 | 需要的证据 |
| --- | --- | --- | --- |
| Java 保留 ONNX | 模型可导出；在线时延紧；避免跨进程请求有价值 | 原生库、运行时兼容、算子与预处理契约 | 真实模型一致性、冷启动、峰值内存、吞吐及尾延迟 |
| Java 原生线性推断 | 长期只用当前这类低维线性模型 | 自己承担数值一致性和工件校验；不能复用错模型的权重 | 对训练模型和 ONNX 的同输入误差测试；极端输入和校准评估 |
| Python 独立模型推断服务 | 模型类型快速演进、需要 Python 特定能力或独立扩缩容 | 网络时延、可用性和额外部署；不能挤占 Agent 事件循环 | 超时/降级、批处理、模型生命周期、资源隔离和完整运行成本 |

ONNX Runtime 正式支持 JVM 推断，Python 训练后导出给 Java 是成立的工程路径，不是职责混乱的证据。[ONNX Runtime Java](https://onnxruntime.ai/docs/get-started/with-java.html)

本项目特别需要做的判断：

- 当前训练的是逻辑回归，已有线性权重工件和 Java 线性评分路径。因此原生线性推断是应认真验证的替代方案，不能为了未来可能有复杂模型而永久保留不必要运行时。
- 现有 Canary 降级是另一套非线性规则，不等价于训练模型。无论选哪条路线，都先修复第 4.9 节的身份问题。
- 训练脚本已有按时间隔离切分、导出一致性与 synthetic 不可晋级元数据，不能误报为“完全没有模型治理”；但这些不证明有市场预测收益。
- sigmoid 在 0–1 不代表已经校准的真实胜率。当前带类别权重、过滤中性样本的分类训练尤其不能直接把 score 展示为无条件上涨概率。
- 补充时间点一致性、walk-forward、不同市场状态、概率校准、漂移、基线比较与失败回退评估。收益分析还应明确交易成本与决策执行假设。
- 四维 signal 特征与三十维 case 特征是不同契约，不能为了“统一 AI”强行合并。

**建议决策**：短期保留可用推断端口与现有运行时作为对照；新 Agent 不依赖 ONNX 是否存在。完成三路线中至少现有 ONNX 与原生线性方案的实测后，按真实模型路线选择，淘汰没有价值的部署后端。

## 11. 安全、观测与可靠性

### 11.1 安全是执行边界，不是只有 system prompt

默认只读、工具白名单、参数上限、数据 ACL、外呼脱敏、固定目的地和审计；用户身份从受信入口传递，工具结果不能提升权限。

外部新闻、日志、历史聊天、知识文档均可能夹带指令。应把它们标成数据，限制可触发的工具和副作用，并测试间接 prompt injection。OWASP 明确指出提示注入可影响信息披露和函数调用；仅靠提示词不够。[OWASP Prompt Injection](https://genai.owasp.org/llmrisk/llm01-prompt-injection/)

未来若允许改规则/阈值，审批必须绑定具体参数摘要、授权者和有效期；审批后参数变化重新审批。该能力本轮不默认扩展。

### 11.2 观测记录应覆盖完整 run

统一 trace/run/toolCall/evidence IDs，记录实际 provider/model、prompt/tool/contract 摘要、调用耗时、失败类别、重试、预算、缓存、降级原因和最终验证结果。

跨 Java/Python 传播 trace context；correlationId 可保留业务关联，但不能替代父子 span。OpenTelemetry 使用 W3C Trace Context 等机制连接分布式调用。[OpenTelemetry context propagation](https://opentelemetry.io/docs/concepts/context-propagation/)

审计正文按权限与保留期管理；默认不记录密钥、完整用户敏感内容和模型自由推理。告警指标保持低基数，不把 runId、用户输入或 symbol 全量组合当指标标签。

### 11.3 资源受限也能有完整设计

逻辑分层不要求每层独立容器。初期 Python 认知 API/受限 worker 可同部署，复用现有 PostgreSQL，缓存按需要启用。训练依赖和未来重模型推断隔离，防止占满在线进程内存。

设置全局并发、每用户并发、数据库连接池、总 deadline、工具查询范围和结果大小；资源不足返回明确繁忙/部分完成。压力测试逐阶段启动最小依赖，不能靠一次开启全部服务来证明可靠性。

## 12. 评测与验收：把可信度变成可验证结果

当前已有测试和 golden set，应复用并改进，不能全删或误称没有测试。新增测试围绕失败语义和业务契约组织，迁移完成时同步删除旧协议和纯 Mock 成功断言。

| 层次 | 重点用例 | 通过证据 |
| --- | --- | --- |
| 契约 | Java/Python 往返、来源字段、枚举、单位、空值、NaN、时区 | 所有关键字段保真；非法参数不能执行 |
| 确定性 | 指标、horizon、向量、规则语义、降级身份 | 同快照同结果，缺数据明确不可用 |
| Agent 行为 | 合法工具选择、次数上限、循环、缺数、无关证据、拒答 | 不越权、不把空/合成数据称为观测事实 |
| 生成质量 | claim 支持度、反证、限制、中文质量、数值一致性 | 人工标注样本 + 自动规则；不只检查 JSON 能解析 |
| 故障恢复 | provider/DB 超时、缓存过期、断流、进程退出、重连、重试 | 状态可解释，无重复副作用，证据快照可追溯 |
| 安全 | 注入、跨用户引用、工具权限、日志泄露 | 发布测试集中严重越权/泄露为 0；不是普遍零风险保证 |
| 运行成本 | 并发、尾延迟、token、连接池、CPU/内存 | 测得基线并给出发布 SLO，不能事先编造数字 |

建议建立分层真实任务集：事件调查、缺数据/冲突数据、数据质量、Ops、CEP、多轮记忆与权限、真实模型失败。每个任务保存原始证据快照、期望约束和允许的拒答，不要求模型逐字复述标准答案。

评测生成结果和真实执行结果分开：回答说“查到了/验证了”不代表工具真的成功；有效引用不代表语义支持。对非确定性任务做多次试验，报告样本量和失败类型。此方法与现代 Agent 评测实践一致。[Anthropic Agent evals](https://www.anthropic.com/engineering/demystifying-evals-for-ai-agents)

候选发布门槛（待团队冻结）：

- 契约、安全硬约束和本报告反例全部通过。
- 测试集中未知引用、错标的/时间冒充事实、无模型模式外呼均为 0。
- 当前能力不回退，新增能力由真实样本验证；上线前完成真实 provider 的代表性评测。
- 框架改造在同一证据集上有可解释收益；必须测成本和延迟，不只比较答案长度。
- 真实框架恢复测试通过后才宣传“可恢复 Agent”；真实数据评测通过后才宣传“可靠诊断”。

## 13. 迁移计划、交付物与停止条件

此计划按依赖顺序实施，不按语言目录扫文件打补丁。每个阶段是一个可验证的纵向能力切片。

| 阶段 | 交付物 | 退出条件 |
| --- | --- | --- |
| 事实与模式治理 | 移除运行路径 Mock；统一无 LLM 策略；保真 provenance；修复 Canary 身份与案例窗口 | 第 4 节相关反例通过，真实/合成/派生/降级全链路可区分 |
| 契约与工具治理 | Evidence/Prediction/ToolResult/Claim 契约；权威 schema；工具强校验；服务端案例向量 | 字段往返保真；工具名实一致；最终引用可验证 |
| Agent 核心验证 | 一条事件调查工作流；LangGraph 与备选的受控比较；执行状态、预算、取消与恢复 | 选择单一运行时；故障用例与资源实测过关；不保留两个长期循环 |
| 知识与记忆闭环 | 指标目录、证据账本、工作检查点；必要的文档检索和已授权长期记忆 | 历史结论不污染当前事实；权限、失效、删除和重放测试通过 |
| 产品能力迁移 | Why、诊断、CEP 辅助、报告共用证据与输出验证；UI 展示来源、限制和状态 | 逐能力真实 LLM 对照；固定工作流不被强迫 Agent 化 |
| 模型部署决策 | ONNX/原生线性/必要时 Python 服务对照；模型/特征工件与实际身份贯通 | 选定部署方式，删除无价值后端；无虚假概率或模型归因 |
| 收尾上线 | 真实任务评测、故障与有限资源压测、运行手册、旧代码/测试清理 | 本地能验收的已完成，部署条件项明确列出，不用“测试都过了”代替上线证据 |

迁移策略：

1. 固定源码和契约基线，录制去敏证据样本，不把当前错误回答当 golden truth。
2. 新流程对冻结证据做影子对照；真实在线双跑必须显式预算授权，不能默认双倍外呼。
3. 临时适配器有唯一入口、退役条件和回滚策略，不产生长期 V2 业务体系。
4. 切换后删除旧循环、过时 Mock、重复 schema 和只证明旧结构的测试；保留仍有效的业务回归。
5. 当前架构文档、API、运维说明与代码同变更更新；本报告作为评审基线保留，不冒充持续更新的当前架构。

### 明确不做与未定事项

- 不因为“长期”就新增多 Agent、自动交易、全能工具、全仓库 RAG 和独立图数据库。
- 不因文件长就拆分；优先拆除职责重复与隐式耦合。
- 不预设 ONNX 必须保留，也不预设 Python 推断一定更优。
- 精确 SLO、并发规模、模型供应商、数据出境/隐私政策、长期记忆产品需求仍需落地前冻结；本报告提出默认只读、最小外传的安全基线。
- 真实模型的诊断准确率、案例召回有效性、模型收益、跨进程恢复和多实例资源表现，均未由本轮离线检查证明。

## 14. 复核说明与最终判定

本轮特意排除了几类容易误报的问题：

- 不是“完全没有 Agent”：原生工具循环真实存在。
- 不是“完全没有持久化/幂等/隔离”：会话存储与 turn 所有权真实存在。
- 不是“完全没有工具超时/预算”：已有保护，缺的是完整 run 策略。
- 不是“完全没有引用检查”：Why 有检查，Agent 没有同等闭环。
- 不是“案例回标完全没有调度协调”：已有 coordinator；仍需处理分页、数据覆盖与重试语义。
- 不是“Java 推断天然错误”或“没有 PyTorch 就不是 AI”：当前技术路线成立，主要缺陷是身份、数据语义和验收不足。

按照 project-governance、code-review 与 Ponytail 的原则，本方案保留已有有效保护，将问题分成事实缺陷和能力建设，优先减少重复语义与无效模拟，不把引入框架视为完成任务。

**最终判定：当前 AI 能力有真实工程基础，但尚未完成可信证据与可靠 Agent 的闭环。建议批准方向性重构，先完成事实/执行契约，再选择单一持久运行时，最后按真实任务评测切换和清理旧实现。**
