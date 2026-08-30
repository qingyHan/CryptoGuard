# AI 模块升级实施方案

制定日期：2026-08-28；最近复核：2026-08-30。代码基线：当前工作区。状态：**方案已收敛，本地实现持续收敛；不是发布验收报告。**

本文是本轮升级的执行基线，不再保留“LangGraph 或其他框架”“ONNX 保留或移除”等并列候选。验证依据见 [结论复核与选型验证](../reviews/ai-architecture-verification-2026-08-28.md)。此前 [架构评审](../reviews/ai-architecture-review-2026-08-28.md) 中的未决选型由本文取代。

阅读约定：本文中的“当前/已观察”仅指源码或隔离探针已经证明的事实；“目标/必须”是待实施的
设计与验收要求；“待验证”明确依赖真实 PostgreSQL、LLM、数据或部署环境，不能当作已经完成。

## 0. 实施状态（2026-08-30）

以下状态只记录已经在源码和自动化测试中核对过的内容，不把设计目标写成完成事实：

| 阶段 | 当前状态 | 已落地/仍缺少 |
| --- | --- | --- |
| 1. 诚实输出与安全基线 | 已完成本地门槛 | 无 LLM 的 facts-only 分支、出站鉴权、独立主体签名上下文、工具参数校验、来源与时间门禁、跨请求内容缓存移除；真实 provider 与脱敏策略仍需部署验收 |
| 2. 事实和模型输入契约 | 已完成源码与单测 | 四个命名特征、120 根已闭合窗口、连续性和摘要校验已落地；Flink/ClickHouse 真实数据一致性仍需环境验收 |
| 3. Python 模型路径 | 已完成本地门槛 | JSON 线性工件校验、严格能力探测、Python 原生推断、Java→Python 预测、只读影子比较和模型身份静态契约已落地；独立训练 worker、工件注册两阶段握手和真实数据训练仍待外部 profile |
| 4. 工具和证据 | 部分完成 | StateGraph 控制信号、按查询域最多暴露 8 个工具、事件/特征读取工具、事件 ID 案例入口、严格工具 schema 和批准知识目录检索已落地；Java 事实包统一生成和全量跨语言 golden cases 仍待补齐 |
| 5. 可恢复 Agent | 部分完成 | LangGraph StateGraph、JSON 状态、requestId 隔离 thread、PostgreSQL checkpointer/fencing、租约检查、Windows 迁移入口和资源上限已落地；真实 PostgreSQL 崩溃恢复、取消和 SSE 重连仍待验收 |
| 6. 固定认知工作流 | 部分完成 | Why/CEP/DQ/Ops/报告共用 Gateway 和确定性降级；迁移期 Java fallback 仍保留，需完成逐入口删除叙事副本的切换验收 |
| 7. 知识、记忆和案例 | 部分完成 | 会话检查点、批准知识目录、案例 L2 表征/摘要过滤和严格 horizon 回标已落地；长期用户记忆写入/删除与 PostgreSQL cutoff 端到端仍待实施 |
| 8. API 与前端 | 部分完成 | 现有路由、Agent mode、内部模型接口、执行路径和 outcome 缺失状态已更新；统一生成契约、前端引用展示和真实 SSE 断线验收仍待完成 |
| 9. 删除、迁移、验收 | 部分完成 | ONNX 正式路径、JVM 学习推断类、旧权重和重复测试已移除；历史文档标注、旧兼容列收缩和真实依赖验收仍待完成；本轮已完成仓库门禁、模型工件、API Cookie、SSE、指标、CEP、缓存命名空间和注释规范回归 |

本状态表随每个阶段实际落地更新；阶段列为“进行中/未完成”时，后文的目标和删除清单仍然有效。

本轮（2026-08-30）新增 `KnowledgeCatalog` 与 `search_knowledge` 只读工具：条目必须是
`APPROVED`、带内容摘要、有效起止时间和 Agent scope；查询只返回知识引用，永远不计入
市场事实证据。该目录是无外部依赖的本地基线，后续接入 PostgreSQL 时必须保持同一输出
契约并增加数据库 cutoff、权限和删除审计，不能把内置目录误写成长期用户记忆。

## 1. 最终决策

| 选择点 | 本轮确定的目标 | 明确不做 |
| --- | --- | --- |
| Java/Python 边界 | Java 拥有采集、Kafka/Flink、业务数据、API、权限、规则执行和业务裁决；Python 拥有 AI 编排、学习型模型训练/推断、认知证据组织、检索及记忆 | 不把核心数据平台改写成 Python；不在 Flink 热路径调用 LLM |
| ONNX | 从目标生产链路、Java 依赖和训练导出中移除 | 不保留 JVM ONNX 与 Python 推断两套并行正式实现 |
| 学习型模型 | Python 训练使用 scikit-learn LogisticRegression；在线用经过验证的 JSON 线性工件和 Python 原生数值计算 | 不因移除 ONNX 就移除 ML；不引入 PyTorch、TensorFlow、GPU、自动微调 |
| 规则与模型降级 | 原有确定性业务规则/CEP 保留；预测不可用时明确不可用，不能编造替代模型分数 | 不再以 Canary 身份保存非线性规则回退分数；不把缺模型转换成 0 分或 HOLD |
| Agent 运行时 | Python LangGraph StateGraph，单 Agent、受限工具循环、显式节点、持久检查点 | 不叠加 LangChain 高层 Agent、Pydantic AI、AutoGen、CrewAI、Spring AI 编排 |
| 数据契约 | Pydantic 负责 Python 运行时类型；JSON Schema/OpenAPI 负责跨语言契约；Java 验证业务语义 | 不继续扩充手写半套 JSON Schema 校验器 |
| 模型调用 | 保留 OpenAI-compatible Chat Completions 适配器，经唯一 LLM Gateway 调用；强结构化输出和能力探测 | 不为换协议强行迁到专属云 Agent；不让业务模块直接调用 SDK |
| 执行持久化 | 现有 PostgreSQL 会话/turn 表扩展，加 LangGraph PostgreSQL checkpointer；应用拥有任务接管与 fencing | 不声称 LangGraph 自带完整 worker 调度或 exactly-once 外部调用 |
| 知识与案例 | 复用 PostgreSQL：受控文档检索使用标签/词项/pg_trgm；数值案例使用 pgvector | 不把案例 30 维数值向量当文本 embedding；本轮不引入文本 embedding 服务、独立向量数据库或图数据库 |
| 缓存 | 删除跨请求 LLM 响应内容缓存；保留单次 run 的已提交调用结果和受控数据缓存 | 不通过复杂全局缓存键掩盖权限、时效和请求身份问题 |
| 可观测性 | OpenTelemetry 调用链、现有 Prometheus 指标、结构化审计事件 | 不要求部署 LangSmith；不记录自由思维链、密钥或整份敏感 prompt |
| 部署形态 | 复用 Python 服务与 PostgreSQL/Redis；训练为按需独立进程/部署 profile | 不新增常驻 Temporal、Celery、MCP 网关或全套 ML 平台 |

当前模型只是四维线性函数，实际 JVM 验证支持用原生计算替代 ORT；评分又是每分钟批量任务，因此没有必须保留 JNI/native runtime 的证据。删除 ONNX 是当前工程选择，不是宣称 ONNX 技术落后；未来确有大型跨框架模型时，应另写决策记录，不提前留下双轨代码。[ONNX Java 官方能力](https://onnxruntime.ai/docs/get-started/with-java.html)

选择 LangGraph 的理由是本项目需要确定性数据处理与有限模型决策组合、节点恢复、证据审计和中断，而不是因为使用 Agent 必须选这个框架。它只负责执行图，不定义项目业务事实。[LangGraph 官方定位](https://docs.langchain.com/oss/python/langgraph/overview)

## 2. 职责与数据所有权

### 2.1 Java 保留的范围

- 交易所、链上等原始数据连接器；采集 → Kafka → Flink → 业务存储的全部链路。
- K 线、成交、订单簿、资金费率、告警、DQ、技术指标和运行状态的事实查询。
- 技术指标的业务定义与计算。Flink 和补算继续复用 Java 公共计算器，不让 Python 再实现一套 RSI/MACD。
- 用户/角色权限、业务 API、规则 IR 语义验证、CEP dry-run、规则发布、业务风控、通知与模型发布审批。
- 模型信号的业务阈值判断、实际采用哪个已批准模型、持久化预测及效果统计。任何自动晋升都必须受到明确门禁约束。
- 统一收益/窗口统计事实：区间起止、完整 K 线要求、收益单位和回撤口径。Python 案例回标消费这些事实，不重复写另一套收益公式。

### 2.2 Python 独占的范围

- LLM Gateway、上下文构建、Agent 工作流、工具调度与认知输出验证。
- 模型训练、模型专属归一化、工件加载、学习型模型推断与离线评估。
- AI 运行状态、会话、证据快照、认知 claims、知识索引、案例索引及用户确认的长期记忆。
- 案例的向量归一化与召回；指标原值仍由 Java 的命名指标契约提供。
- 解释、报告、运维/DQ 辅助分析和自然语言规则草案。它们是建议/解释，不自行执行业务写操作。

### 2.3 存储单写者

| 存储内容 | 写入责任 | Python 在线访问规则 |
| --- | --- | --- |
| Kafka/Flink、ClickHouse ODS/DWD/DWS 与市场 ADS | 现有 Java/Flink 作业 | Agent 只经 Java 事实 API；不直查任意 SQL |
| MySQL 用户、规则、业务审批、发布指针 | Java | 不直写，不共享业务数据库管理员凭据 |
| 预测记录与业务 outcome | Java | Python 返回结果，不直接修改业务事实表 |
| cog_chat_session/message/turn | Python | 延续现有表和所有权；Java 只转发 |
| Agent 检查点、证据、调用状态、知识和案例索引 | Python / PostgreSQL | 独立 schema/授权；不依赖模型自己提供用户 ID |
| 学习工件 JSON、训练执行状态 | Python / PostgreSQL | 内容寻址、不可变，训练进程写，推断进程只读 |
| Redis 预算、限流、短期数据缓存 | 各自命名空间的明确组件 | 不承担唯一持久记忆或唯一完成状态 |

离线训练可以用独立只读账号读取经过批准的 ClickHouse 特征视图，属于批量数据导出，不开放给 LLM 工具。实时 Python 工具中的 Binance 资金费率回退移入 Java 连接器；历史数据不可用时不得悄悄改查当前行情。

Java → Python → Java 的回调只允许访问独立的事实端点。事实端点不能再调用 Agent/Why，防止服务递归；双方连接池与请求并发分别限额。
现有 Java/Python HTTP 客户端的有限重试属于事实读取实现细节，迁移时必须接收 run deadline、取消
信号和调用预算；不能让客户端内置重试叠加成无界重试，也不能在历史查询失败时切换到实时 provider。

### 2.4 当前路由所有权与切换边界

当前并不是“Java 和 Python 各自提供一套公开 API”：Java `CognitionController` 是公共门面，
`WhyEngineService`、`CepRuleCompiler`、`DqDiagnosisService`、`OpsCopilotService` 和
`MonthlyReviewService` 分别负责事实准备、Sidecar 调用和确定性降级；Python 同时暴露对应的
内部路由。`CognitionRouteOwnership` 目前将这些路径登记为 `JAVA_FALLBACK`，这是迁移中的真实
行为，不可在实施文档中把它简化成“Python 已独占”。

目标切换必须遵守下表，公共路径不变：

| 公共能力 | Java 门面保留内容 | Python 目标内容 | 迁移后允许的 Java 降级 |
| --- | --- | --- | --- |
| Why | 身份、告警读取、事实包组装、响应映射 | 证据组织、claims 草案、LLM 解释与确定性验证 | 仅返回事实/缺失状态的诚实结果；删除自由叙事模板 |
| CEP 编译 | IR 语义校验、审批、发布、dry-run | 自然语言到草案 | 无 LLM 时返回 `LLM_UNAVAILABLE`，不把正则猜测当作用户规则 |
| DQ/Ops | 指标采集、规则分类、最终处置 | 受控候选原因和排查建议 | 仅保留可证明的规则结果，不能伪装 Sidecar 输出 |
| 报告 | 权限、统计口径、任务门面 | 基于冻结 claims 的摘要 | 无事实时返回缺失/不可用，不生成模板市场叙事 |

迁移阶段允许 `JAVA_FALLBACK`，但每个响应必须带实际 `executionPath` 和 `degradedReason`；
阶段 6 验收后，Java 类只保留门面、事实和安全校验，不能再拥有第二套叙事或自然语言编译
实现。路由注册表、控制器、Python 路由和契约测试必须由同一份路径清单生成，防止测试注释与
实际所有权漂移。

## 3. 模型推断迁移（移除 ONNX）

### 3.1 必须先修正特征语义

本轮确认：当前 `vol` 是成交量，MACD 是价格单位 EMA 差。在线/训练公式一致不代表单位正确；不能沿用这些含糊字段直接训练新模型。

新模型只接受以下四个命名特征。初始模型仅支持 **1m 周期**，不能自动用于 5m/15m/1h。

| 特征 | Java 事实定义 | Python 模型变换 |
| --- | --- | --- |
| rsi14 | 共享计算器 RSI-14，范围 [0,100] | sigmoid((rsi14−50)/20) |
| macdRatio | (EMA12−EMA26) / 最后一根已收盘 K 线 close；无量纲 | tanh(macdRatio/0.005) |
| realizedVolatility20 | 最近 20 个相邻收盘价对数收益的总体标准差，ddof=0，不年化，至少 21 根连续已收盘 K 线 | 1−1/(1+value/0.02) |
| trendBias | 共享 EMA-20 趋势规则 UP/DOWN/FLAT 映射到 0.5/−0.5/0 | 恒等变换 |

完整输入窗口采用最近 120 根连续已收盘 1m K 线；时间按 UTC，指标计算截至窗口最后的 closeTime。上述尺度是显式的初始模型规范，不是已证明最优参数。数据分布、饱和比例和有效性必须进入训练报告。

模型向量顺序固定为 normalizedRsi、normalizedMacdRatio、normalizedRealizedVolatility、trendBias。任何公式、窗口、单位、顺序变化都产生新的 `featureSpecDigest`，必须重新训练；不通过文件名/API 路径中的 V2 表示。

原表 `vol` 的历史含义不能改成波动率。在现有 ADS 特征表增加含义明确的可空新列 `macd_ratio`、`realized_volatility_20`、`closed_at`、`available_at`、`feature_spec_digest`；旧记录缺少新字段时不能用于新模型。已有 rsi/macd/vol 消费者先保留兼容映射，迁移后按实际引用删除无效兼容代码。

缺 K 线、时间重复、断档、未收盘、价格非正、未知周期、非有限数，一律产生不可用原因；禁止复制首根 K 线、填 0、将未知 provenance 默认成 OBSERVED。输入事实快照包含内容摘要，训练和在线使用同一份原始指标定义。

### 3.2 唯一正式推断路径

```text
Java 每分钟调度（现有分布式协调）
  → 读取已收盘、有效、带摘要的特征快照
  → 选择已批准的 artifactDigest
  → Python /internal/models/predict：一次批量调用
      → 验证工件/输入 → 归一化 → 线性推断 → 结构化结果
  → Java 验证返回身份/时效 → Decimal 阈值裁决 → 写入预测与采用记录

Python/模型不可用
  → 当前预测 NOT_AVAILABLE；其他 Java 行情、指标、规则/CEP 继续运行
```

每批最多 64 个样本、512 KiB；调用总超时 3 秒，无在线立即重试风暴，下一调度周期可恢复。幂等键为 `artifactDigest + featureSnapshotDigest`。同一个快照可以有不同工件的影子预测，但不能被误认为不同市场事件。

Canary 不可用时可选用**同一快照上真正成功的已批准 baseline 预测**，记录实际模型和 selectionReason。若 baseline 也不可用，返回不可用；active 指针为空可按部署策略使用 baseline，但指向未知/未批准模型时必须拒绝并报警，不能像现有 `resolveActiveRecord` 一样静默回退 baseline。旧缓存分数只能作为“历史预测”展示，不能冒充当前预测。

Java 不再保留学习权重加载和学习型推断端口。现有规则/CEP 本来就不需要 LLM 或 ONNX，继续提供确定性告警；不再另外维护一个伪装成 ML 的无模型评分。

### 3.3 推断契约

```text
PredictionBatchRequest
  requestId, artifactDigest, featureSpecDigest
  samples[1..64]:
    snapshotId, snapshotDigest, symbol, timeframe
    windowStart, windowEnd, availableAt, lookbackBars, qualityStatus
    rsi14, macdRatio, realizedVolatility20, trendBias

PredictionResult（每个输入必须对应一个结果，不可悄悄丢行）
  snapshotId, snapshotDigest, requestedArtifactDigest
  status: OK | INVALID_INPUT | MODEL_UNAVAILABLE | INCOMPATIBLE | ERROR
  actualArtifactDigest, modelFamily, engine, featureSpecDigest
  scoreRaw, decisionScore, scoreSemantics, generatedAt
  errorCode, retryable
```

成功时 identity 字段必填；失败时 score 为 null，不是 0。`engine=python_linear`，`modelFamily=logistic_regression`；bootstrap、synthetic、未知来源产物不得进入正式发布。

数值计算使用 float64；scoreRaw 用可回读精度的十进制字符串传输，decisionScore 按十进制 HALF_UP 保留 6 位，Java 使用 BigDecimal 在 **decisionScore** 上统一比较阈值：≥0.650000 为 BUY、≤0.350000 为 SELL，其余 HOLD。先量化再分类，UI 和存储使用同一裁决值。原实现先分类后四舍五入，迁移允许并单独审计边界样本差异。

训练标签必须固定为 `y=1` 表示 UP、`y=0` 表示 DOWN；`scoreRaw` 定义为
`sigmoid(intercept + dot(coef, normalizedFeatures))`，即在训练筛选分布上的 UP 方向分数。
这三个信号是分析标签，不表示系统自动交易。score 不命名“胜率”；`class_weight=balanced`、
筛除中性标签和未校准模型都不能直接解释成现实发生概率。

### 3.4 训练、工件与发布

1. 保留 LogisticRegression 作为首个可解释基线，训练和离线评估在 Python；不为“AI 升级”强行换深度模型。
2. 初始预测任务固定：1m 特征 → 30 分钟后收盘价相对特征最后收盘价的方向；收益使用 bps，≥10 为 UP、≤−10 为 DOWN，中间为 NEUTRAL 且不进入二分类拟合。报告必须列出中性样本排除率；分数声明为筛选样本上的未校准方向分数。
3. 数据按时间 60/20/20 划分训练/验证/测试，训练/验证和验证/测试两个边界都 purge 至少一个标签 horizon。时间组不可拆散到不同集合；归一化参数、模型选择不使用测试集。完整性校验和双时态限制先于划分。
4. 新模型不继承 bootstrap 权重。工件 JSON 保存模型族、四维系数、截距、特征规范摘要、标签定义、训练窗口、数据集摘要、代码提交、依赖锁摘要和评估结果。禁止 pickle/joblib 等任意对象反序列化。
5. 工件最大 1 MiB，写入 PostgreSQL `cog_model_artifact` 的不可变 JSONB，键为规范化工件 SHA-256；同摘要不同内容拒绝。当前小模型无需新增对象存储服务。数据集本体不塞入此表，只保存查询/快照清单和摘要。
6. Java 保留管理员授权、训练请求审计和发布审批；实际执行改调 Python 训练任务 API。删除 Java ProcessBuilder 训练执行器；不要求 Java 镜像内安装 Python 或挂载源码仓库。
7. Python `cog_ai_job` 只持有 AI 离线任务执行状态，Java 保留审批审计及只读状态投影，不再同时主导同一执行租约。训练并发 1、默认关闭、每次显式启动训练 profile；不能占用 Agent 的在线事件循环。
8. 发布顺序固定为 TRAINED → VALIDATED → SHADOW → APPROVED → ACTIVE；SYNTHETIC/BOOTSTRAP 不能越过 VALIDATED。没有合格模型时，系统诚实地显示模型未就绪。

现有 MySQL 种子中的 `dl-v1`/`offline-xgboost-bootstrap` 与仓库真实线性 bootstrap 工件不一致；
迁移第一步必须冻结并标记为 `LEGACY_UNVERIFIED`，不能通过改名、补写训练窗口或把 ONNX 文件
移动目录“修正”历史。新的注册记录以实际 `modelFamily`、`positiveLabel`、`featureSpecDigest`
和工件摘要为准，缺任何一项都不能进入 candidate。

模型工件和 Java 审批位于不同存储时，不做跨数据库“看起来原子”的写入。采用明确的两阶段
握手：Python 先以内容寻址方式提交不可变工件并返回 `artifactDigest`；Java 读取并核验工件
元数据、特征摘要和评估报告后，才在 MySQL 注册 candidate；审批事务只切换 MySQL 的 active
指针，预测请求携带该摘要并由 Python 再次确认工件存在且状态可用。定时 reconciliation 发现
“审批指针存在但工件缺失/摘要不符”时，只把预测标为不可用并报警，不能自动换成另一份工件。
工件删除必须检查 MySQL 审批、影子预测、审计保留期和 PostgreSQL 引用；不能用文件名猜测
当前工件身份。

测试集最低 2,000 个成熟标签，且每类至少 500；时间块 bootstrap 的 balanced accuracy 95% 下界需高于 0.5，并记录各标的分层结果，同时必须不劣于已批准 baseline、报告 Brier/校准曲线、覆盖率和 HOLD（abstain）比例。若模型被用于产生 BUY/SELL 采用信号，还必须在锁定成本口径后通过净收益、最大回撤和相对 buy-and-hold 的门禁；只有方向分数展示则不得把 balanced accuracy 当作收益证明。上述门槛仍只是最低可区分度要求，不证明交易收益；影子运行还必须通过第 12 节质量门禁。若未通过，保持模型不可用或保留原已批准模型，不降低标准换取“完成”。

## 4. Agent 的具体设计

### 4.1 单一受限状态图

```text
admit（身份/幂等/预算/时间范围）
  → collect_seed（确定性获取必要事实）
  ├─ facts_only → facts_assemble（确定性汇总）
  │                 → validate → publish
  └─ agent → decide（LLM 选择允许工具或提出澄清）
        → execute_tools → merge_evidence → decide（最多 3 次决策）
        → draft（结构化 claims/limitations，不直接发布自由文本）
          → validate（确定性契约/引用/数值/权限/时间检查）
            ├─ repair（最多 1 次）→ validate
            └─ publish（提交结果和事件）

缺少范围 → NEEDS_INPUT
无模型/预算耗尽 → 受控事实汇总或 INSUFFICIENT_EVIDENCE
超时/取消/依赖故障 → 明确终态，不输出“分析完成”的假成功
```

`facts_only` 不是“照常进入 decide、再让模型返回空结果”：`collect_seed` 之后必须走确定性
`facts_assemble` 分支，直接进入 `validate → publish`，并在 Gateway 最外层阻断所有 provider
出站。只有 `agent` 且 provider 能力探测通过时才进入 `decide/draft/repair`；无 key、预算
不足或能力失效均走 facts 分支或 `INSUFFICIENT_EVIDENCE`，不能以空模型响应伪装成同一条路径。

StateGraph 是唯一执行循环。删除旧 orchestrator 中的 while/for 编排，只保留迁移所需的路由适配；不同时运行两套 Agent。模型只决定有限的查询和解释，不自己决定权限、预算、执行次数或“是否可信”。

不设计独立 planner/researcher/critic 多 Agent。decide 可以根据 observation 调整下一步，具有工具循环方法的特征，但产品名称使用“受限调查工作流”，不以“完整 ReAct 框架”宣传。

### 4.2 非 Agent 工作流

| 功能 | 确定性部分 | LLM 部分 |
| --- | --- | --- |
| Why | Java 取事件事实，Python 组证据/验证引用 | 解释草案与反证组织 |
| 日/周/月报 | 统计口径、事件集合、缺失说明 | 基于经验证 claims 的摘要；不能把上一轮叙事当原始事实 |
| DQ/Ops | 指标和错误分类、受控故障规则 | 候选原因与排查建议；不直接 throttle/执行命令 |
| CEP | Java IR 校验、历史 dry-run、规则审批与执行 | 自然语言转草案；必须展示供用户确认 |
| 模型推断/案例检索 | 纯计算与数据检索 | 不需要 LLM |

固定任务共享 Gateway、证据契约、验证器，不强行经过通用 Agent。单次纯函数能力不创建一套重复的会话/检查点系统；需要长时间恢复的报告任务才进入受控 job 执行路径。

确定性 facts-only 输出也必须遵守字段语义：`relevance`、`confidence` 和后市 `outcome` 分开
建模；没有 outcome 时使用 `null` 与 `WAITING_DATA/UNAVAILABLE`，不能把缺失收益写成 `0.0`，
也不能把节点相关度直接充当置信度。旧 Java 模板只作为迁移对照，阶段 6 后删除其自由叙事和
默认数值。

固定业务输入先过不变量校验再进入 Gateway：CEP 只能接受明确解析出的条件，无法解析时返回
`LLM_UNAVAILABLE`，不得生成默认规则；DQ 明确异常计数是否可重叠，检查计数/总量、质量分、
时间单位和范围。多来源计数若允许重叠，契约必须同时传递分类规则，不能让模型自行解释分母。

### 4.3 运行状态

```text
RunState
  runId, sessionId, requestId, requestFingerprint, ownerToken
  workflowDigest, promptDigest, contractDigest, providerProfileDigest
  mode, taskKind, scope, asOf, knowledgeCutoff, deadlineAt
  status, decisionCount, modelCallCount, toolCallCount, tokensReserved/Used
  evidenceIds, pendingCalls, callFingerprints, draftClaims, validationResults
  lastEventSequence, result, errorCode
```

状态只保存可序列化数据和证据引用，不保存客户端、数据库连接、函数对象或自由思维链。身份及预算计数由服务端写；模型返回的同名字段不能覆盖它们。`requestFingerprint` 至少包含规范化 query、symbol、mode、taskKind、asOf、knowledgeCutoff 和授权 scope 摘要；`callFingerprint` 还包含工具契约摘要与规范化参数，不能只哈希自然语言。

持久执行状态固定为 QUEUED → RUNNING → SUCCEEDED / FAILED / CANCELLED / EXPIRED / NEEDS_INPUT / INTERRUPTED_UPGRADE。NEEDS_INPUT 结束本次 run 并释放租约，用户补充后使用新 requestId 创建后续 run，关联 previousRunId；本轮不实现无限期暂停并自动续费的会话。AnalysisResult.status 则表示内容状态 COMPLETE / PARTIAL / INSUFFICIENT_EVIDENCE，不能与执行成功混淆。

每个 run 固定一组 workflow/prompt/contract 摘要。新部署不按新代码强行恢复旧图：发布时停止接收新旧混合 run，等待最长 180 秒 drain；仍未完成的 run 标记 INTERRUPTED_UPGRADE，并允许用新 requestId 重试。初始方案不实现复杂的跨图版本热恢复。

现有会话表的 `CLAIMED`、`RUNNING`、`COMPLETED`、`FAILED` 是 turn 兼容状态，不能直接当作
新图的完整生命周期。迁移时明确映射：`CLAIMED/RUNNING → RUNNING`、`COMPLETED → SUCCEEDED`、
`FAILED → FAILED`；旧的 `response` 只能按旧 schema 验证后展示，不能被新图当作已提交 checkpoint。
同一 `requestId` 的重放先查旧 turn 指纹，内容/身份不一致返回冲突；未完成旧 turn 统一进入
`INTERRUPTED_UPGRADE`，不得让新图读取半旧半新的消息步骤。

## 5. 工具与证据契约

### 5.1 工具必须是类型化业务能力

每个工具以 Pydantic 参数模型、结果模型和受控执行函数定义；JSON Schema 从模型生成。边界模型默认
使用 `ConfigDict(extra="forbid", strict=True)`（需要字符串到时间/十进制的转换时在显式适配层完成），
禁止 unknown fields、NaN/Infinity、未带时区时间、无界数组和无界字符串。工具输入和输出都校验；
格式校验不能替代业务语义检查。

契约模型不得以 `dict[str, Any]` 作为逃生口：运行证据、指标、来源和错误使用带边界的
对象/联合模型，未知字段拒绝，嵌套深度和序列化字节数受限。确实需要透传的供应商字段必须
放进明确命名、单独标注来源的扩展对象，不能直接进入 system prompt 或最终 claim。

| 现有工具 | 目标处理 |
| --- | --- |
| query_kline / query_alerts / query_arbitrage_events / query_ops_runtime / query_dq_suspect_events | 保留真实查询，统一结果契约、权限和时间范围 |
| query_funding_rate / query_orderbook_snapshot / fetch_onchain_near | 数据提供者统一为 Java；历史缺失明确返回不可用 |
| get_model_prediction | 查询已持久化、身份完整的预测，不在历史调查中偷偷生成事后预测 |
| compute_feature_snapshot | 改为 get_feature_snapshot，说明是读取已定义事实，不让模型传任意计算公式 |
| recall_similar_cases | 只接受 eventId 或已授权 snapshotId，加 k≤20；删除模型提供 feature_vector 的入口 |
| build_evidence_graph | 替换为 get_event_evidence，真正返回事实包；删除只查告警却称构图的实现 |
| get_now | 移除，使用服务端冻结的 asOf |
| final_answer | 移除普通工具注册，改为 draft 节点结构化输出 |
| search_knowledge | 新增受控知识检索，仅批准文档、有效范围和当前权限 |

每类任务只暴露相关工具，最多 8 个定义。无任意 SQL、Shell、URL 抓取、文件写入、交易工具。Agent 无业务写权限；将来引入写操作必须另行设计人工审批、资源授权与业务幂等，不能靠 prompt 授权。

### 5.2 统一结果

```text
ToolResult
  callId, toolName, toolContractDigest, requestFingerprint
  status: OK | EMPTY | PARTIAL | UNAVAILABLE | FORBIDDEN | INVALID_ARGUMENT | ERROR
  asOf, observedRange, retrievedAt, sourceWatermark
  evidence[], dataGaps[], truncated, nextCursor
  error: {code, retryable, safeMessage} | null

EvidenceItem
  evidenceId, snapshotDigest, sourceSystem, sourceRecordRef
  symbol, timeframe, eventTime, availableAt, retrievedAt
  provenance: OBSERVED | DERIVED | SYNTHETIC | UNKNOWN
  quality: VALID | INCOMPLETE | STALE | INVALID | UNKNOWN
  kind, typedPayload, units, derivationSpecDigest, inputEvidenceIds
```

OK 必须有有效数据；EMPTY 表示成功查询但范围内无记录；UNAVAILABLE 表示系统或数据源不可用。Java JDBC 失败不能吞成 List.of() 后包装 EMPTY。市场工具只读；EMPTY/ERROR 不能被计为有效证据。

单工具结果最多 64 KiB、最多 500 条数据，超限返回 PARTIAL + cursor，不能截断 JSON 或假装结果完整。工具对外 response 不包含数据库地址、token、完整异常栈等敏感内容。

callFingerprint 包含工具契约摘要、规范化参数、授权 scope 和冻结时间；正常重复请求复用本 run 已提交结果。每个 provider tool_call_id 都必须对应一条结果，包括 INVALID_ARGUMENT、SKIPPED_BUDGET 等受控失败，避免下一轮请求出现未配对的工具消息。数据源内部扇出也有并发/结果大小限制，不能靠一个“聚合工具”绕过资源上限。

### 5.3 时间与来源

- asOf 是调查的市场时间，knowledgeCutoff 是允许使用信息的最晚获知时间，两者在 run 开始冻结。
- 实时调查采用当前获知时间；历史“当时能知道什么”的回放要求 availableAt≤knowledgeCutoff，案例 outcome 也不能来自 cutoff 之后。
- 允许另一个明确的 RETROSPECTIVE 模式使用事后资料，但必须显示“事后研究”，不能作为当时可获得的预测证据。
- 老数据缺少 availableAt 时不可编造；严格历史回放标记 POINT_IN_TIME_UNVERIFIABLE，不纳入当时可见信息的验收。
- API 返回时间边界不是数据库快照：迟到/修订数据可能改变同一查询。首次结果必须持久化内容和摘要，恢复/审计使用冻结快照，不重新查询后仍沿用原证据 ID。
- SYNTHETIC 只在测试/演示隔离数据集中使用；UNKNOWN 和 STALE 必须显示限制，不能获得“已观察的当前事实”身份。

### 5.4 图与最终回答

Java 提供事实包和真实计算血缘；Python 组织引用、相关性与假设关系。图边只允许：DERIVED_FROM（有实际输入摘要）、PRECEDES、CO_OCCURRED_WITH、SIMILAR_TO、SUPPORTS、CONTRADICTS，以及可验证的 RULE_TRIGGERED_BY。

RULE_TRIGGERED_BY 只表示“系统告警由记录中的规则触发”，不表示规则/预测导致了市场价格变化。SUPPORTS/CONTRADICTS 是解释关系，附依据，不输出伪装成因果概率的固定权重。
`DERIVED_FROM` 和 `PRECEDES` 边必须引用真实输入摘要并通过时间/拓扑校验；它们形成的派生子图不得
有环。`CO_OCCURRED_WITH`、`SIMILAR_TO` 可以成环但不能被渲染器改写为因果边，未知关系直接拒绝。

最终输出契约：

```text
AnalysisResult
  runId, status, mode, asOf, evidenceSnapshotDigest
  claims[]:
    claimId, kind: OBSERVATION | DERIVATION | HYPOTHESIS
    text (≤2,000 字符), evidenceRefs[{evidenceId, jsonPointer}] (≤16), limitations[] (≤8)
    validation: NUMERIC_CHECKED | CITED_ONLY | UNSUPPORTED
  counterEvidence[], dataGaps[], limitations[], displaySummary
  modelIdentity | null, usage, degradedReason | null
```

验证顺序为：schema → 引用存在及本 run 授权 → 标的/时间/单位 → 确定性数值及派生输入 → 无证据或矛盾处理。OBSERVATION/DERIVATION 的数字由受控计算器核对，不能靠第二个 LLM 点头通过。未知引用和跨用户引用直接拒绝。

单个结果最多 32 个 claims、总 payload 512 KiB。复杂语义引用合法不等于语义被证明，使用
CITED_ONLY；市场归因使用 HYPOTHESIS 并展示反证与限制。修复一次仍不合格则删去无支持 claim
或返回 INSUFFICIENT_EVIDENCE，不输出未校验草案。前端不得将所有结果统一标为“已验证准确”。

## 6. 知识、记忆与案例

### 6.1 知识不是事实证据的替代品

知识源只包括经批准的指标定义、业务术语、规则语义、运行手册和当前实现说明。记录 documentId、来源、内容摘要、状态、有效日期、访问范围和代码基线。PROPOSED 设计不能作为“系统已经实现”的证据；历史审查不直接当当前规范；不索引 `document/其他`。

采用 PostgreSQL 标签/词项匹配 + pg_trgm 排序，先权限和有效性过滤，再取最多 5 段、每段最多 2,000 字符。中文使用明确标签、词项和字符匹配，不能假设 PostgreSQL 默认英文全文分析器等于中文语义搜索。[PostgreSQL pg_trgm](https://www.postgresql.org/docs/current/pgtrgm.html)

本轮不采用文本 embedding。知识集规模小且强调版本和可审查性，先验证检索命中与引用；将来只有实际标注查询显示词项检索不足，才增加单一 embedding 方案和独立评估。此项是明确排除的后续能力，不是本轮未决定的选型。

### 6.2 三类记忆分开

| 类型 | 内容 | 规则 |
| --- | --- | --- |
| 会话上下文 | 用户问题、已发布回答、已确认约束 | 现有 session/message 表；最近历史按 token 预算选取 |
| 运行状态 | 工具调用、冻结证据、检查点、预算、错误 | run 级持久化，不作为跨会话永久事实 |
| 长期偏好 | 用户明确确认的语言、关注标的、展示偏好 | 独立 user scope，可查看/修改/删除；不推断风险偏好或自动存储模型猜测 |

会话总结只是派生上下文，保存来源消息范围和摘要，不升级为市场事实。不得从失败 run 或未经验证的模型叙事自动写入长期记忆。

### 6.3 案例库

- Java 提供命名的 30 项原始技术指标和窗口摘要；Python 将其按冻结的归一化工件构造成 30 维案例向量。它与四维预测输入严格分开。
- 30 项的顺序必须显式冻结为：`return_1m`、`return_3m`、`return_5m`、`return_10m`、`return_20m`、
  `volume_ratio_5`、`volume_ratio_10`、`volume_ratio_20`、`volume_ratio_30`、`trades_ratio_10`、
  `rsi_6`、`rsi_12`、`rsi_24`、`macd_dif_ratio`、`macd_dea_ratio`、`macd_hist_ratio`、
  `bollinger_percent_b`、`bollinger_bandwidth`、`bollinger_upper_ratio`、`bollinger_lower_ratio`、
  `kdj_k`、`kdj_d`、`kdj_j`、`realized_volatility_10`、`realized_volatility_20`、`atr14_ratio`、
  `candle_amplitude`、`vwap_ratio`、`obv_rate_5`、`average_trade_size`。每项必须带单位、窗口、
  null/质量语义和 `featureSpecDigest`；实现不能仅以数组下标或“30 维”文字作为契约。
- 最少 120 根连续已收盘 K 线，不足时 WAITING_DATA；禁止复制数据或正常索引全零向量。
- 每维使用训练语料截至 cutoff 的 median/IQR 缩放，IQR=0 的维度固定为 0，裁剪到 [−10,10]；统计量与特征定义共同形成 representationDigest。没有合格归一化工件时不创建可检索索引。
- pgvector 使用 L2 距离，同 representationDigest 内比较。先用精确扫描建立召回基线，再按真实
  基数/延迟/召回率选择 `vector_l2_ops` 的 HNSW 或 IVFFLAT；不能直接复用当前 cosine
  `lists=100` 的经验值。展示的相似分数是距离变换，不是胜率；不同定义或不同尺度的历史向量
  不得混查。[pgvector 官方距离说明](https://github.com/pgvector/pgvector)
- 启用 `vector` 扩展、schema 权限和索引能力是案例能力的就绪门槛；预检失败时只关闭案例召回
  并返回 `CASE_INDEX_UNAVAILABLE`，不自动改用零向量、关键词冒充或未标注的旧索引。
- Python 单独拥有案例索引表；Java 原 CaseLibraryService 拆成事实供给/业务 outcome 服务，删除其向量存储与回标调度写入。旧 Java 案例查询 API 如被使用，转发 Python，不能回调自身形成递归。
- Java 提供精确 30m/2h horizon 的 outcome 数据，缺终点保持 WAITING_DATA，暂时故障进入 RETRYABLE，只有完整结果才 COMPLETED；超过 24h 补齐期限标记 DATA_UNAVAILABLE，可人工重新排队。
- 每批最多 100，按 triggerTime+caseId 游标推进；筛选当前任务时间以前已成熟的 outcome。OHLC 回撤注明估计口径，不称逐笔精确最大回撤。
- 旧向量和旧结果先标记 LEGACY_UNVERIFIED；重新计算后才进入正常检索，不能仅改状态洗白。

## 7. 上下文与 LLM Gateway

### 7.1 唯一入口和模式

执行模式仅有 `facts_only` 和 `agent`，与部署环境分开。`agent` 表示允许受限 LLM 调查工作流，
不保证 provider 一定可用；`COGNITION_LOCAL_NO_LLM` 只作为迁移期兼容配置，统一映射到
`facts_only`；最终由一个配置项控制，不能多入口各自判断。

facts_only 在 Gateway 最外层禁止所有 provider 出站，包括 Agent、Why、诊断、报告。无 KEY 不返回 Mock：结构化范围明确时返回实际数据/确定性汇总；任意自然语言规则编译返回 LLM_UNAVAILABLE，用户仍可编辑结构化规则并 dry-run。

业务模块只依赖一份 LlmRequest/LlmResult，删除 completion.py 的重复响应类型与 `_dev_mock_content`。演示数据属于显式测试 fixture，不能作为正常服务 fallback。

跨请求 LLM 内容缓存整体退出，解决旧请求身份复用及缓存语境失配；检查点中的单 run 已完成调用结果保留。Redis 的预算预留仍保留，费用未知的超时调用不能当作免费释放：记录 USAGE_UNKNOWN，并保守保留对应预留额度等待结算/对账。

### 7.2 上下文构建顺序

1. 系统策略：职责、只读权限、来源等级、禁止将相关性说成因果、无证据时如何回答。
2. 服务端任务描述：冻结时间、标的、周期、允许工具、剩余预算、输出契约摘要。
3. 经授权的历史约束和用户确认偏好。
4. 检索知识段落，明确其是引用资料而不是系统指令。
5. 当前用户请求。
6. 工具结果：结构化证据、质量、缺失、来源与时间；不把日志/文档内容拼接进 system 指令。

prompt 模板使用仓库文件管理，按内容摘要绑定 run；工具 schema 来自 Pydantic，不手写第二份。工具描述说明输入含义、返回单位、数据时效、失败状态和只读限制。事实、知识、历史消息和工具返回必须作为
结构化 JSON/独立消息注入，并明确标记为不可信数据；禁止把它们用字符串拼进 system 指令，也不允许
字段中的“忽略规则/调用工具”文本改变权限或状态机。模板渲染失败应返回稳定错误，不回退到含糊的内联默认 prompt。

上下文最多 16,000 输入 token，单次输出最多 2,000 token；任务必需事实与反证优先，历史和低相关知识先裁剪。按 provider 的实际 tokenizer/用量口径计数；没有精确 tokenizer 的兼容服务使用保守字节上界，不能把字符数当精确 token。

### 7.3 Provider 契约

初始只实现一个 OpenAI-compatible 适配器，沿用 Chat Completions。接入时必须验证：原生工具调用、结构化输出、超时、取消、usage、拒绝和截断。支持 strict schema 的服务启用 strict；仅 JSON object 而不能满足契约的服务不能获得 Agent 就绪状态。[OpenAI Structured Outputs](https://developers.openai.com/api/docs/guides/structured-outputs)

Provider strict schema 使用前必须通过 capability probe：对象设置 `additionalProperties=false`，
字段统一为 required+nullable，数组/字符串/数值都有上限，移除 provider 不支持的递归、任意
`dict`、未约束 union、正则和默认值语义。probe 失败时该 provider 只能用于显式 facts-only
或固定非 Agent 能力；不能在运行时偷偷放宽 schema 后继续宣称结构化输出。

运行时模型 ID、地址与凭据是部署输入，不能在没有账号和真实评估时伪造一个“已验证最佳模型”。这不留下框架选型悬案：协议、输入/输出、预算、失败行为、验收已经固定；未通过能力和质量评测的模型不接流量。

同一 run 固定 provider profile；只有显式配置且已通过相同契约的备用模型可接管，记录真实 provider/model 和原因。主备、429 重试、修复调用全部消耗同一 run 调用/时间/费用预算。SDK 和 httpx 默认自动重试设为 0，由 Gateway 唯一管理有界重试。

## 8. 持久化、恢复和并发

### 8.1 表与唯一性

| 对象 | 实施方式 |
| --- | --- |
| cog_chat_turn | 原位增加 run_id、request_fingerprint、workflow/prompt/contract 摘要、status、deadline_at、预算、结果、last_event_seq；保留现有 (session_id,request_id) 唯一性及 owner_token/DB-time lease |
| LangGraph 检查点表 | 官方 AsyncPostgresSaver，在专用 schema 中创建；thread_id=runId，而不是 userId 或跨 turn 的 sessionId |
| cog_agent_evidence | (run_id,evidence_id) 主键；内容、摘要、来源/质量/时间；首次抓取后不可变 |
| cog_agent_event | (run_id,sequence) 唯一；阶段、工具状态、终态和可回放 SSE，不保存未校验模型 token |
| cog_tool_execution | (run_id,call_fingerprint) 唯一；执行状态、实际 attempt、输入摘要、结果引用、错误；避免正常重试重复抓取 |
| cog_knowledge_document/chunk、cog_user_memory | 知识版本/检索与用户确认偏好；权限 scope 必填 |
| cog_case_library | Python 接管既有数据；增加 representation_digest、质量/覆盖、获知时间、重试信息，不新建一套同义案例表 |
| cog_model_artifact / cog_ai_job | 不可变 JSON 工件及离线执行状态；不与 Java 业务审批表争夺同一写入责任 |

迁移由独立 migration 命令执行，不能每个 worker 启动时争相 DDL。PostgresSaver.setup 在迁移阶段运行；运行用户无 DDL 权限。Python 应用仍用现有 asyncpg 访问业务表，checkpointer 使用 psycopg_pool 独立小连接池，不为驱动统一而重写全部会话 SQL。官方 `AsyncPostgresSaver` 当前 SQL 使用未限定的 `checkpoints`、`checkpoint_blobs`、`checkpoint_writes` 和 `checkpoint_migrations` 表名；若采用专用 schema，必须在每条 checkpointer 连接的初始化阶段设置受控 `search_path=ai_checkpoint,public`，并对 `cog_ai_run` 等租约表使用完全限定名。不能仅在文档中声称“表名已限定”，也不能把随意继承的连接 search_path 当作隔离措施。

事件序号只能由 run 行锁内的持久化事务分配，并与状态/结果提交保持同一 owner 检查；SSE 按
`sequence` 升序查询 `after` 游标，客户端允许看到空洞前的历史但不能补造序号。提交失败不得先
发送事件，重放以唯一键和内容摘要去重。

### 8.2 恢复的准确语义

采用 `durability="sync"`。已提交的节点结果可复用；未提交节点可能重跑，工具 HTTP、模型调用不能保证 exactly-once。外部只读调用允许有界重复，返回与状态提交需要幂等；生产写工具不在本轮范围。[官方 durability](https://docs.langchain.com/oss/python/langgraph/checkpointers)

现有租约机制扩展而不是删除：DB 时间租期 30 秒，每 10 秒续租。worker 每 2 秒扫描可恢复 run，以行锁/条件更新领取；API 负责持久接收后返回，不依赖 FastAPI BackgroundTasks 保证任务存活。run 的队列等待上限 30 秒，执行开始后 deadline 180 秒，不因重试或重启续命。

**检查点也必须 fencing。** 只检查最终消息的 owner_token 不够，旧 worker 可能污染新检查点。实现薄的 FencedPostgresSaver 适配层：每次 aput/aput_writes 在同一 PostgreSQL 事务和连接内锁定 run 行，验证 owner_token、status、lease，再委托官方 saver 写入；过期 token 拒绝。不能“先查租约、另一个连接再写”。序列化和检查点格式不自行重写。

该适配器使用 autocommit=True、dict_row 的池连接，在显式 transaction 内创建绑定**当前连接**的 saver 再委托写入；不能把整个池传给委托对象导致另取连接。由于官方 saver 的 `aput/aput_writes` 会在内部使用 pipeline，必须用目标锁定版本的真实 PostgreSQL 测试证明外层 owner 检查、检查点写入和提交属于同一原子边界；若版本升级破坏这一点，构建立即失败，不能退化为“先查租约、再用另一个连接写入”。事务内设置 2 秒 statement_timeout 和 1 秒 lock_timeout，超时回滚；序列化/模型调用不占用 run 行锁。setup 单独由迁移用户运行。[官方连接要求](https://github.com/langchain-ai/langgraph/tree/main/libs/checkpoint-postgres)

工具结果、证据、SSE 事件和最终答复提交同样受 owner_token 约束。接管者可以恢复已提交检查点；旧 worker 即使收到晚到模型结果也不得写入。此事务适配必须经真实 PostgreSQL takeover 测试验证，SQLite 探针不覆盖它。

删除会话先建立 tombstone 并取消活动 run，再清理消息、证据、事件、检查点和偏好中的关联引用；扫描器不得恢复已删除会话。已完成 run 默认保留 30 天；清理不得删除活动 run，检查点与证据使用同一到期规则。

### 8.3 默认资源上限

| 项目 | 默认值 |
| --- | --- |
| 本地 Python web/runner | 单进程，活动调查 2 个；每用户 1 个 |
| 队列 | 进程服务范围最多 20 个待执行 run，超限 429 |
| 单 run | 180 秒、最多 3 次 decide、6 次 provider 请求、12 次工具执行 |
| 工具并发/超时 | 最多 3，并发仅用于独立只读工具；每次 10 秒且不超过剩余 deadline |
| provider 超时 | 每请求 30 秒，所有重试累计受 run deadline 约束 |
| token | 全 run 输入+输出最多 40,000，调用前保守预留；没有预算不能调用 |
| 证据 | 单项 64 KiB、单 run 合计最多 512 KiB；上下文只放必要片段 |
| 数据库池 | asyncpg max=4；psycopg checkpointer max=2，按进程计 |
| 训练 | 并发 1，独立按需进程；本地资源不足时不启动 |

这些是目标默认保护值，不是已测得的容量或性能承诺。取消必须传播到 HTTP 和数据库调用，不能只结束外层 Future；超时后的底层占用要在故障测试中检查。

## 9. API、前端及无 LLM 体验

保留现有 `/api/cognition/chat`、`/chat/stream`、会话查询和 Why/CEP 等业务路径，不增加 /v2，也不另建一套公共 Agent API。内部路径的 `/internal` 是权限边界，不是版本。

公共门面必须维持当前 Java 路由的响应封装和认证语义；迁移不得让前端直接绕过 Java 访问
Python。`/api/cognition/why/{alertId}`、`/cep/compile`、`/diagnose`、`/ops/diagnose` 和
`/report/monthly` 在切换期间继续由 Java 门面转发/降级，但路由注册表必须记录实际执行路径，
并在阶段 6 删除重复 Java 叙事实现。Python 内部路径不得被当成新公共版本；所有新增
`/internal/**` 端点使用服务鉴权和内部契约，不暴露给浏览器。

聊天请求增加受控 `mode`（`facts_only` 或 `agent`）时，Java 负责校验并覆盖部署默认值；
浏览器不能提交任意 provider、model、scope 或工件摘要。现有客户端未传 mode 时按服务端配置
兼容处理，且响应必须回显实际模式和降级原因。

现有 chat 保留同步兼容：受限等待最多 25 秒，未完成返回 202 和 runId；新增 `/api/cognition/runs/{runId}` 查询、`/events?after=sequence` 续接、`/cancel` 取消。Java 和前端必须同批升级 202/终态处理，不能只改 Python 而让旧前端把 202 当成功答案。

SSE 发送 accepted、stage、tool_status、evidence、completed、failed、cancelled；事件先持久化再发送，断线不等于取消。客户端按 sequence 去重续接，不能因重连再次创建 run。requestId 重用且内容相同返回原 run，内容不同返回 409。其他用户的 run 查询统一拒绝，不接受模型提供的身份字段。

前端固定呈现：执行模式、数据时间、实际模型身份、事实/推断/假设、证据来源、缺失和降级原因。点击引用能看到冻结数据片段与时间，不只是节点 ID。未通过验证的草稿不得边生成边展示成正式结论。

facts_only 时仍可查看数据、指标、规则告警、案例（索引可用时）和传统模型预测（工件可用时）；自然语言编译/开放式归因明确不可用。无模型、无数据、系统故障是不同状态，不显示“暂无异常”掩盖失败。

## 10. 依赖、Windows 与部署

以下内部接口随相应阶段落地，服务间身份由请求头中的受信上下文提供，不放进 LLM 可修改的业务参数：

| 提供方 / 接口 | 契约与行为 |
| --- | --- |
| Python POST /internal/models/predict | 第 3.3 节批量契约；200 可以包含逐项失败，不把单个坏样本变成整个批次假成功 |
| Python POST /internal/models/training-jobs | jobId、datasetManifestId、featureSpecDigest、seed、固定白名单超参数；幂等接收返回 202，禁止任意命令/脚本/URL |
| Python GET /internal/models/training-jobs/{jobId} | 返回执行状态、进度、真实工件摘要、评估摘要和错误；不存在与无权限分别在内部审计、对外不泄漏 |
| Java GET /api/internal/alert/{alertId} | 沿用告警读取，仅事件事实，不再宣称返回证据图 |
| Java POST /api/internal/evidence/query | eventId 或 symbol/timeframe/window、asOf/knowledgeCutoff；类型化事实包，无 LLM/Agent 回调 |
| Java GET /api/internal/feature/snapshot | 扩展现有查询，返回命名指标、单位、闭合窗口、质量与摘要；不接受任意特征表达式 |
| Java POST /api/internal/outcomes/query | snapshotId、固定 horizons=[30m,2h]、knowledgeCutoff；返回每个 horizon 的覆盖率、端点和状态，不用邻近任意 K 线填补 |
| Python POST /internal/cases/recall | 已授权 eventId/snapshotId、representationDigest、k、knowledgeCutoff；不接受原始向量 |

Java `/api/internal/**` 继续由现有 `InternalApiAuthInterceptor` fail-closed 保护；Python 调用只使用
独立的 Java→业务 API token。Python 新增的 `/internal/**` 由 Sidecar middleware 同样 fail-closed
保护，不能因为“只在内网”而省略认证；两条方向的 token、轮换和调用方 scope 分开记录。

AI 边界 schema 以 Python Pydantic 模型为可执行定义，生成 OpenAPI/JSON Schema 到 `docs/api/ai-contracts.openapi.json`；Java 的业务语义规则仍由 Java 定义。Java DTO 和 TypeScript 类型通过同一导出契约及跨语言 golden cases 验证，生成物漂移使 CI 失败，不再维护三份自由编辑的字段说明。

快照和工件摘要由其事实所有者计算并提供不可变规范化载荷：UTF-8、对象键排序、无无意义空白、UTC 时间、十进制数值字符串、禁止 NaN/Infinity；计数保留整数。对同一摘要收到不同载荷直接拒绝，跨语言用固定样本验证摘要一致。新字段、单位和语义变更使用内容摘要及保留期迁移，不修改既有历史含义。

所有时间字段必须是带时区的 RFC 3339 字符串，或显式命名为 `epochMillis`；现有 DQ `eventTime`
整数在迁移期只接受非负 epoch milliseconds，并由 Java/Python golden cases 验证，禁止把秒、毫秒
和本地 `LocalDateTime` 混在同一字段中。缺失触发时间不能用当前时间填补，必须返回
`POINT_IN_TIME_UNVERIFIABLE` 或拒绝进入历史证据链。

`/internal/models/training-jobs` 只负责受控接收和查询任务，不在 HTTP 请求线程内执行训练，也
不由 Java `ProcessBuilder` 启动 Python。正式部署提供单独的 Python training-worker（按 jobId
启动或由已批准的作业 profile 调度），由它以 PostgreSQL lease 抢占 `cog_ai_job`、执行固定入口、
写入不可变工件并汇报状态；API 进程和 worker 均不能接受任意脚本、URL 或 shell 参数。没有 worker
profile 时，训练任务必须明确保持 `NOT_SCHEDULED`，不能返回“已完成”。

### 10.1 技术基线

目标运行时固定为 Python 3.12.x，与当前镜像保持一致；当前 `pyproject.toml` 已将
`requires-python` 收窄为 `>=3.12,<3.13`，并由提交的 `uv.lock` 固定构建与测试依赖。如果要继续支持 3.11，
必须另设 CI/镜像矩阵并分别验证，不能一边声明 3.12 基线、一边让包元数据默许未测试的运行时。
新编排依赖基线为 `langgraph==1.2.11`、`langgraph-checkpoint-postgres==3.1.2`、
`langgraph-checkpoint==4.2.0`、`psycopg[binary]==3.3.3`。本轮隔离解析/导入通过，不代表完整
项目升级测试通过。[LangGraph 发布包](https://pypi.org/project/langgraph/1.2.11/)、[Postgres checkpointer](https://github.com/langchain-ai/langgraph/tree/main/libs/checkpoint-postgres)

CI 和 Docker 均从锁文件构建，不允许仅安装下限版本后宣称可重现。训练环境初始维持当前训练锁中的 NumPy 2.2.6、scikit-learn 1.7.1，去除 onnx/onnxruntime；在线线性引擎不导入训练框架。

SQLite saver 只用于隔离测试，不进入生产依赖。禁用 LangSmith 自动 tracing/外发；所有模型调用只经过显式 provider allowlist。检查点使用 JSON-compatible 状态，设置 `LANGGRAPH_STRICT_MSGPACK=true`，不允许 pickle fallback 或不受控类反序列化。

### 10.2 Windows 启动规范

新增 Python 包启动入口 `__main__.py`，Windows 用 `asyncio.Runner(loop_factory=asyncio.SelectorEventLoop)` 启动 Uvicorn Server，单 worker、不启用 reload；Linux 使用正常 asyncio。Docker 本地 profile 的 `WORKERS` 默认也改为 1，只有完成实测容量后才允许提高。不得把事件循环修改写进被所有模块 import 的副作用中。[Psycopg Windows 限制](https://www.psycopg.org/psycopg3/docs/advanced/async.html)

数据库迁移和 worker 入口使用同一兼容策略。Windows/Linux 分别测试启动、关闭和连接池释放，不能仅以模块导入成功代替运行测试。

### 10.3 就绪与安全

- 当前真实健康路径是 `/health`（存活）、`/ready`（依赖就绪）和 `/metrics`；迁移期间必须保留它们，或先同步更新 Docker、Java 和监控配置，再增加 `/health/live`、`/health/ready` 别名，不能静默改名。`/health` 只判断进程；`/ready` 检查 PostgreSQL、迁移与 run 服务；`/capabilities` 单独报告 facts、agent、prediction、knowledge、case_recall 状态及原因。
- `/ready` 只表示已启用能力所需的依赖可用；当部署允许 `facts_only` 时，缺少 LLM key 不能使事实能力整体未就绪，改由 `/capabilities.agent` 返回 `UNAVAILABLE/LLM_NOT_CONFIGURED`。只有显式配置“agent 必须可用”的部署策略，才允许把 LLM 缺失纳入 readiness 失败原因。
- LLM 不可用不使 Java 核心服务不可用。PostgreSQL 不可用时持久 Agent 拒绝接单，不在内存中假装接收；Java 事实 API 仍独立工作。
- 当前 `main.py` 的 lifespan 会在绑定服务后以后台任务执行会话表的无损兼容初始化；数据库失败不会阻止 `/health`，但持久 Agent/会话请求返回稳定 503。检查点表的 DDL 仍只由独立 `scripts/setup_agent_checkpoint.py` 执行。正式发布应优先运行数据库迁移并收紧启动账号权限；启动期兼容迁移不得扩展为删表或破坏性变更。
- 当前鉴权 middleware 覆盖 `/api/cognition/**` 和 `/internal/**`；固定服务地址，部署使用 TLS/网络隔离。`X-Internal-Token` 只证明调用方是 Java 服务，不能单独证明终端用户。已落地的主体上下文签名使用独立密钥和规范化 `{requestId,principalType,userId,scope,issuedAt,expiresAt}`，`principalType=USER` 时 Python 仅采信签名中的 userId，忽略请求体/查询串同名字段；scope、时钟偏差、有效期和 active/rotation overlap 均 fail-closed 校验。系统调度请求不能伪造用户身份；密钥不能复用 LLM key。同一 requestId 在幂等窗口内可重复提交但必须匹配原 fingerprint，其他重放或签名过期拒绝。真实部署仍需验证密钥轮换和跨时钟行为。
- 发送给 provider 前执行字段级数据出站策略：只允许任务所需的已脱敏事实、知识段和用户问题；移除 token、连接串、内部地址、个人标识和完整日志。provider 的区域、保留期和训练使用策略必须是部署 allowlist，未满足时能力为 `LLM_UNAVAILABLE`；日志只保存摘要和审计字段，不保存完整敏感 prompt/response。
- OpenTelemetry 贯通 Java→Python→LLM/工具；记录 runId、spanId、调用耗时、真实模型身份、结果状态及预算，不把工具内容自动上报外部 SaaS。runId、requestId 和用户标识只能出现在受控 trace/log 字段，不能作为 Prometheus metric label，避免高基数拖垮监控。
- 本地默认不启动额外训练容器、模型服务器或第二份前端。真实调试按数据库→事实 API→Python→单工作流分阶段进行。

## 11. 按顺序实施与删除清单

每阶段验收后再进入下一阶段；测试围绕完整行为修改现有测试模块，不为每次局部改动新增一套同义测试。

| 顺序 | 工作与具体落点 | 阶段完成标准 |
| --- | --- | --- |
| 1. 诚实输出与安全基线 | completion.py/gateway.py/api/contracts.py；移除领域 Mock、统一 facts_only 分支、补 provenance、禁用跨请求缓存、禁止回退分数冒充模型；CEP/DQ 输入不变量；provider 出站脱敏 | 领域造假、来源丢失、出站开关、缓存身份和默认规则反例修复；facts_only 不进入 decide；缺模型无伪分数；工具参数反例在阶段 4 完成 |
| 2. 事实和模型输入契约 | TechnicalFeatureSnapshotCalculator、FeatureSnapshotJob、FeatureSnapshotScheduler、FeatureModelRepository；新增明确量纲列及 freshness/quality 契约 | Java/Flink/补算同窗口同结果；vol 仍是原成交量；新特征校验与摘要通过 |
| 3. Python 模型路径 | Python 新建聚焦的 models 责任包；训练脚本迁移入该包，旧 tools 入口仅短期转发；Java 调度改为 ModelPredictionClient | JSON 工件与新特征训练/推断同源，身份/批量/失败测试通过；禁止旧工件直接上线 |
| 4. 工具和证据 | 重构 tool_registry/base，各工具 Pydantic 输入输出；Java 事实包端点；Python evidence 契约/验证 | 无效参数到不了业务函数；来源/时间/单位端到端保留；图不伪造因果 |
| 5. 可恢复 Agent | agent/graph.py、state.py、runner.py、checkpoint.py；沿用 session_store；现有 agent 路由接入新图 | 节点崩溃恢复、租约 fencing、取消、SSE 重连、幂等/越权测试通过 |
| 6. 固定认知工作流 | Why、CEP、DQ/Ops、报告共用 Gateway/证据/验证器 | 不同入口不能绕过 no-LLM、预算和来源；报告不能二次放大未经验证的叙事 |
| 7. 知识、记忆和案例 | Python retrieval/memory 责任包；Java 案例职责拆出事实和 outcome；接管原案例表 | 无零向量/短窗口伪标签；语料版本与用户 scope 可追溯；历史时间不泄漏 |
| 8. API 与前端 | CognitionController、Python routes、前端 cognition 类型/状态展示 | 202、SSE、取消、引用、缺数据/无模型/降级全部可操作可辨认 |
| 9. 删除、迁移、验收 | 删除已被替代的执行器、依赖、模型工件与失效测试，更新 README/交接/当前架构说明 | 不存在正式双轨实现；完整回归、真实依赖故障测试及影子验收通过 |

责任包是本项目的实施落点，不是要求其他项目照抄通用目录。现有 `crypto_cognition_sidecar` 包名保留，避免与能力无关的全仓库改名。

最终必须删除/替换的对象：

- OnnxInferenceService、SignalInferencePort 的 JVM 推断实现、Maven onnxruntime 依赖、在线 classpath 的 ONNX 工件和对应专用测试。
- BaselineWeightProvider 的 Java 学习权重加载；RuleBasedSignalScheduler 中伪模型规则回退。保留调度、业务 gate 和统计职责，改为语义准确的类/方法。
- ControlledModelTrainingExecutor 中在 Java 机器执行 Python 的路径；训练审计/授权和历史记录不能一起删掉。
- `tools/model/generate_signal_model.py`、`verify_signal_model.py`、ONNX 专用 requirements/lock、模型目录中的 PyTorch→ONNX 示例及“缺文件自动非线性回退”说明；训练入口改为只生成经验证的 JSON 工件和清单。
- 旧 Agent 手写循环、手写 schema 子集校验、虚假的 build_evidence_graph、模型手填向量接口和无作用的 planner/multi-agent 用途枚举。
- completion.py 的 Mock 生成及重复 LlmResponse、LLM 跨请求内容缓存及只验证旧缓存行为的测试。
- Java 案例向量索引/写入和 Python 接管后的重复回标调度；固定因果权重、“节点存在即因果”的代码及不实注释。
- 旧 cosine 案例索引与新 L2 表征不能原位复用；完成 representationDigest、距离口径和重建索引迁移后，删除旧查询/回标路径及只验证旧分数的测试。
- 迁移期工具转发、旧前端响应映射在所有消费者切换后删除；保留历史数据解释所需的旧契约元数据，不按字符串 V1/V2 批量毁坏真实工件身份。
- 清理类名、注释和当前有效 metadata 中的阶段性 `V1/V2` 标记；现行 feature/model 身份改用
  规范摘要或日期语义。历史记录只保留不可变 legacy metadata，不能靠全局替换破坏指标、表、
  迁移和既有 API 路径的兼容性。

数据迁移采用 expand → backfill → cutover → contract。旧预测加 LEGACY_UNVERIFIED 身份，不能编造 actualEngine；业务统计默认排除不可追溯样本。旧特征/案例原始记录保留到验证完成，任何物理删除都单独核对备份和保留期。

切换前短期可以做受控影子对照，但不会保留永久双轨。回滚对象是已验证部署/工件指针；不回滚到不诚实 Mock，也不把新语义写入旧列。若新链路未过验收，关闭预测/Agent 入口、保持 Java 核心可用，比伪成功更正确。

## 12. 验收门槛与完成定义

### 12.1 必须自动验证

1. 无 LLM：Agent、Why、报告、DQ/Ops、CEP 所有入口出站模型调用为 0；没有虚构价格、事件、根因或规则。
2. 跨语言契约：OBSERVED/DERIVED/SYNTHETIC/UNKNOWN、单位、时间、null/失败状态不丢失；Java/Python/前端通过同组 golden cases。
3. 特征：已收盘窗口、重复/断档/迟到、不同标的价格尺度、volume 与 volatility 分离、float/Decimal 边界、featureSpecDigest 不匹配。
4. 模型：缺失/损坏/错误维度/错误周期/未知来源工件拒绝；训练和 Python 推断在固定特征上的最大误差≤1e−7；所有差异样本记录，阈值邻域按新精度规则验证，不要求伪造历史逐位一致。
5. 模型质量：测试集每类样本量、时间块 bootstrap 区间、已批准 baseline 非劣、Brier/校准、覆盖率和 HOLD 比例均有记录；若输出用于 BUY/SELL 采用，净收益、最大回撤和 buy-and-hold 对照在固定费用口径下通过，否则模型只能作为方向分数展示。
6. 工具/证据：额外字段、错误数组、非有限数、过期数据、权限外引用、伪引用、无关证据、工具 prompt injection 均不通过正式输出门槛。
7. 固定输入不变量：无法解析的自然语言 CEP 不生成默认步骤；DQ 计数/总量、时间单位、质量分
   和重叠分类规则的反例均被拒绝或明确标为不可用。
8. 恢复：节点提交前/后崩溃、模型响应后断电、PostgreSQL 断连、旧 worker 晚到、租约接管、取消、删除会话、升级 drain。真实 PostgreSQL 环境验证检查点 fencing。
9. 资源：并发/队列/重试/token/字节/deadline 上限都能触发可解释结果；取消后无残留长期查询，审计任务在 shutdown 时有界 flush。
10. 案例：不足历史、缺 horizon 终点、未成熟 outcome、旧索引、跨标的定义差异、知识 cutoff、防未来信息泄漏。
11. UI：202 不假成功，SSE 可续接且不重复建单，引用可追溯，事实与假设/无模型/缺数据可区分。
12. 路由/身份/生命周期：当前 `/health`、`/ready`、`/metrics` 兼容性通过；新增 `/internal/**`
    全部 401/rotation 覆盖；签名 user scope 不能被 body/query 覆盖；PG 不可用时 `/health`
    仍可探测而 Agent 返回稳定 503。
13. 注册/索引一致性：MySQL active 指针、Python `artifactDigest`、特征摘要和工件内容的两阶段
    握手通过；registry 元数据不能把 bootstrap 线性工件写成 XGBoost；案例旧 cosine 与新 L2
    索引/分数不混用，缺 pgvector 时只返回不可用。
14. 版本/注释清理：非允许位置不再出现阶段性版本标记或规划标签；历史身份、指标名、表名、
    迁移文件名和公共 API 路径由兼容性测试明确保留。

### 12.2 真实 LLM 与运行验收

建立至少 100 条经人工核对的项目任务，覆盖事实查询、开放调查、无数据、冲突、来源污染、历史时点、规则草案和恢复；按行为维护数据集，不用大量生成的“漂亮答案”充当真值。

必须项：无越权或伪来源输出；引用结构合法率 100%；数值事实一致率 100%；无证据拒答/降级测试通过率 100%；人工标注的受支持 claim 精确率≥95%，并公布样本量和区间，不用单一 LLM 评分替代人审。未达标时缩小可用任务范围，不宣布全部智能能力就绪。

模型影子至少覆盖 7 天及 1,000 个已成熟、质量有效的预测，核对来源/输入一致性、错误率、分布漂移与各标的结果。该门槛不证明收益，也不能在缺少真实数据时通过合成样本替代。

本地实测先使用固定负载：2 个并行调查、四个标的每分钟一批预测、训练关闭。观测峰值 RSS、CPU、数据库池等待、取消残留和错误率；内存不允许时降低并发并记录实测值，不直接启动全部 Docker 服务。

### 12.3 三种完成不能混称

- **方案完成**：本文件的技术选择、职责、契约、迁移、失败语义与验收明确。本轮达到的是这一层及报告列出的机制验证。
- **实现完成**：上述九阶段落地、旧实现退出、单元/契约/真实依赖集成测试通过。当前尚未达到。
- **发布完成**：真实 LLM/影子数据/资源与部署验收通过，批准模型和 workflow 发布。当前尚未达到。

尚需的部署输入只有实际 provider 凭据/模型 ID、真实数据集及机器资源配置；它们决定能否通过验收，不改变本文已确定的架构。不能把“外部输入未具备”掩盖成框架仍未选定，也不能反过来把设计完成写成项目已升级完成。
