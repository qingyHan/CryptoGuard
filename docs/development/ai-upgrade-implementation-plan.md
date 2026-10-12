# AI 模块研究与升级实施方案

制定日期：2026-08-28；最近研究复核：2026-09-12；实施状态更新：2026-09-16。代码基线：当前工作区。状态：**研究与实施设计，不是发布验收报告。**

本文维护 AI 专项的证据、合同设计与取舍；唯一执行优先级见 [roadmap](../plans/roadmap.md)，已执行验证见 [实施证据台账](../plans/implementation-evidence-ledger.md)。不再保留“LangGraph 或其他框架”“ONNX 保留或移除”等并列候选。原选型依据见 [结论复核与选型验证](../reviews/ai-architecture-verification-2026-08-28.md)；历史结论不覆盖下面的新复核。

阅读约定：本文中的“当前/已观察”仅指源码或隔离探针已经证明的事实；“目标/必须”是待实施的
设计与验收要求；“待验证”明确依赖真实 PostgreSQL、LLM、数据或部署环境，不能当作已经完成。

## 当前研究：证据质量、Agent 能力与下一步投入

### 研究结论与范围

AI 的下一步不是增加 Agent 数量，而是把“有数据可引用”升级为“每个结论知道来源、时点、推导和限制”。
现有单 Agent、事实工具、固定 Why 工作流、预算与会话隔离值得保留；证据协议、时点语义、主张验证和实际任务评测应先补齐。
产品目标是辅助调查，不是生成保证收益的判断，也不是让 LLM 控制交易或基础设施。

本次通读主编排路径、抽查领域工具/事实源、对照 Java/Python/前端字段、检查评测夹具，并执行两条不调用外部模型的本地探针。
未执行真实 LLM benchmark、PostgreSQL kill/recovery、ClickHouse 历史时点查询或完整 Agent→浏览器集成；未逐行审计所有诊断/报告支线。
下文“已确认”指源码/探针事实；“风险”说明可能影响；“目标”不表示已实现。

### 当前四条 AI 链路

| 链路 | 实际处理 | 证据与输出 | 当前边界 |
| --- | --- | --- | --- |
| Agent 调查 | Java CognitionController → Python agent route → session claim → LangGraph → LLM 工具选择 → ToolRegistry → Java internal facts → final_answer | steps、answer、grounded、evidenceCount、viewSpec、correlationId | 有界单 Agent；只读业务工具；有状态 chat 与无状态 run 不可混称同一恢复保证 |
| 单告警 Why | Java 授权读取告警 → MarketEvent → EvidenceGraphBuilder → EvidenceRanker → Python Why → 引用 linter → Java 二次合同校验 | summary、drivers、counterEvidence、analogies、nodes | 固定工作流，Java 构图；Python 生成叙事；任一不可用有确定性模板，不经过通用 Agent |
| 数值模型 | Java 特征/工件治理 → Python JSON 线性模型 → 分数 → 下游信号与后验 | artifact/feature/snapshot digest、quality、scoreSemantics | 不是 LLM 的预测；当前正式输入 120 根连续已闭合 1m bar、4 个命名特征；分数未校准，不是胜率 |
| 知识、案例与复盘 | 批准知识目录检索；Java 案例向量/pgvector；决策账本与后验回标 | KNOWLEDGE、案例相似度、成熟/待数据 outcome | 知识不是市场证据；案例不是训练模型；反馈不自动晋升模型 |

```mermaid
sequenceDiagram
    participant UI as Vue 调查入口
    participant API as Java 鉴权与业务
    participant PY as Python 会话与状态图
    participant DB as PostgreSQL 会话账本
    participant LLM as LLM Gateway
    participant FACT as Java 事实源
    UI->>API: sessionId/requestId/symbol/query
    API->>PY: 已认证主体上下文 + 受限请求
    PY->>DB: 归属检查、claim、租约
    PY->>LLM: 问题 + 有界历史 + 领域工具
    LLM-->>PY: 工具调用或 final_answer
    PY->>FACT: 参数校验后的只读查询
    FACT-->>PY: 事实/空/失败
    PY->>PY: 当前证据存在性与领域匹配门禁
    PY->>DB: checkpoint / 最终响应账本
    PY-->>API: 阶段事件与最终响应
    API-->>UI: 认证 SSE / JSON
```

SSE（Server-Sent Events，服务器发送事件）用于阶段和结果传输，不意味着所有文本 token 都实时流出。
服务端结构化步骤不是模型私有思维链；前端应显示“查询了什么/得到什么/还缺什么”，不展示未经审查的模型内部思考。

主要源码：
[Python 路由](../../crypto-cognition-py/src/crypto_cognition_sidecar/api/routes/agent.py)、
[状态图](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/state_graph.py)、
[Orchestrator](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/orchestrator.py)、
[Java Why](../../crypto-cognition/src/main/java/com/crypto/cognition/why/WhyEngineService.java)、
[Python Why](../../crypto-cognition-py/src/crypto_cognition_sidecar/why_engine/why_service.py)。

### 已确认缺口与根因

| 问题 | 代码/实验依据 | 根因与可能影响 | 优先级、责任边界与根治方案 |
| --- | --- | --- | --- |
| grounded 资格（来源/结构切片已修复，质量/时点待完成） | Java 内部集合接口声明 source/provenance；客户端和工具透传信封；agent/evidence.py 统一校验来源、真实记录、数量和嵌套标的，回答/流式/图表/简报共用 | 已拒绝 SYNTHETIC/UNKNOWN、元数据空壳、count 不符、跨标的及非有限数；不再按工具名补造来源。仍不能把通过结构门槛等同当前有效或当时可知 | **高**；继续落地 quality、时间与分析模式；不能只改 prompt |
| Agent 最终主张无逐项绑定 | state_graph.dispatch_tools 的 final_answer 只要求证据门禁、非空文本及长度 | 检查“用过相关工具”，不检查“这句话由哪个值支持” | **高**；结构化 claims/evidenceRefs、确定性数字/单位校验、缺口声明；answer 由已验证结构渲染 |
| Why 引用合法不等于解释正确 | CitationLinter.verify 只接收 response 与 valid_node_ids；无支撑断言带合法 ID 的探针通过 | 没有证据内容就无法校验支持关系；还可能把仅有来源标签的未知内容当强依据 | **高**；引用格式检查保留，另做资格、字段支持与矛盾检查；无法验证的解释标为假设 |
| 证据图强关系来自节点存在（生成规则已修复） | EvidenceGraphBuilder.linkCollectedEvidence 只生成 RELATED_TO 与有实际有限分数的案例 SIMILAR_TO；未知 weight=null | 删除由节点存在推定的因果、共现、先后和输入血缘；调查关联不代表同时发生或结论支持 | 未来任何强关系必须有规则审计、事件区间或真实输入摘要；当前 Why 只接收节点，本修复不等同叙事支持已完成 |
| 历史“当时可知”与事后解释混用 | buildFor 请求 K 线前 60 分钟/后 30 分钟；KlineSourceImpl 实际查询该窗；EvidenceNode 仅有 createdAt | 历史复盘可看到事后数据，但当前合同没有统一模式区分，可能造成前视偏差 | **高**；明确 AS_OF 与 RETROSPECTIVE，前者强制 availableAt≤cutoff，后者标注事后证据；不把 createdAt 当事件时间 |
| 跨层模型证据协议（首切片已修复） | Why 与 InternalDataController 复用 ModelPredictionSourceImpl；Python 与 Vue 使用同一 Java 序列化 fixture | 移除伪模型名、默认方向/概率/收益；旧 active 表没有评分语义字段，返回 UNKNOWN，不按模型名推断 | A1 仍为 PARTIAL；后续从生产/持久化边界保存 score semantics 与输入溯源，旧记录保持未知，不补造历史 |
| 图构建吞掉来源失败分类 | collect 与多个 source adapter 将超时/异常降为 empty；Ranker 仅按固定 relevanceScore 排序 | 用户无法区分本来无事件、源未启用、超时与故障；“少证据”原因丢失 | **高**；按源返回 status/reason/time/budget，在健康子图中保留 sourceStatus；不要求一源失败拖垮全部 |
| 关键词路由与列表截断约束调查 | QUERY_EVIDENCE_REQUIREMENTS 按字符串匹配；单次工具暴露上限 8；observation 超长只保留列表前两项 | “深度诊断”可被误归类为盘口；长时间序列不能凭两根 K 线推断走势 | **中**；优先明确任务/实体/窗口，保留安全白名单；先提供窗口统计/覆盖/异常摘要与按 ID 下钻，再评估语义路由 |
| checkpoint 存在不等于中途续跑 | route 调用 orch.run；run_agent_graph 总是构造新 state 传给 ainvoke；未见从已有 checkpoint 用空输入续跑的此入口 | 重复已完成 request 可返账本，但中断请求重跑可能重新取事实和消费模型 | **高（恢复声明）**；先明确“已完成回放/中断重试/节点续跑”三级语义，冻结证据与版本；真实 kill 前后验证再开放续跑 |
| 评测偏结构与合成数据 | promptfoo 有 200 条合成输入；默认引用断言只检测引用 ID 非法，零引用也可满足该单项；另有 pytest linter 更严格 | promptfoo 与运行时校验不完全一致，合成模板分布不能代表真实调查任务 | **高**；复用同一合同判定并测完整 Agent；保留合成负例，增加脱敏真实任务和人工标签 |
| 证据展示仍会夸大确定性 | WhyDrawer 仍按 createdAt 排时间线，把 relevanceScore 叫余弦相似度；模型默认值已移除 | 用户仍可能误读时间先后与相似程度，不能因模型卡修复就关闭整项 | **高**；继续纳入前端 F1/F3，同一合同修生产者、转换器、消费者，不单独修标签 |
| 案例特征的缺失与量纲仍需治理 | FeatureVectorizer 将缺 trades 置 0、平均每笔量在 trades≤0 时除以 1；normalizeVector 索引 29（第 30 维）将成交量除以价格并称无量纲 | 未知笔数变成实数特征；成交量/价格并非自然无量纲，跨标的可比性缺少依据 | **中（研究质量）**；明确每维单位与必需字段，缺失不造笔数；以同表征的标注召回集比较缩放方案，变更必须重建向量，不直接修改摘要洗白历史 |

表中区分未关闭风险和已完成切片，实际修复/验收记录见实施台账；不得把部分合同修复视作完整 AI 可信度验收。
固定打分不是天然错误，但它应标为启发式排序权重，不应成为因果概率或模型置信度。

跨层核对入口：
[证据图构建](../../crypto-cognition/src/main/java/com/crypto/cognition/evidence/EvidenceGraphBuilder.java)、
[模型事实源](../../crypto-api-service/src/main/java/com/crypto/api/cognition/impl/ModelPredictionSourceImpl.java)、
[模型证据卡](../../crypto-frontend/src/features/copilot/components/EvidenceCard.vue)、
[WhyDrawer](../../crypto-frontend/src/features/copilot/components/WhyDrawer.vue)、
[案例向量](../../crypto-cognition/src/main/java/com/crypto/cognition/caselib/FeatureVectorizer.java)、
[距离与表征](../../crypto-cognition/src/main/java/com/crypto/cognition/caselib/PgvectorClient.java)、
[引用 linter](../../crypto-cognition-py/src/crypto_cognition_sidecar/why_engine/linter.py)。

#### 两条已执行的只读探针

在 crypto-cognition-py 的现有 Python 环境运行，未创建业务数据、未请求模型：

```python
from crypto_cognition_sidecar.agent.contracts import ChatStep
from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator as A

step = ChatStep(
    step_index=0, action_name="query_kline", action_input={"symbol": "BTC-USDT"},
    observation={"count": 1, "klines": [{"close": 100, "timestamp": "2020-01-01T00:00:00Z"}],
                 "provenance": "SYNTHETIC", "retrievedAt": "2020-01-01T00:00:00Z"})
print(A._has_project_evidence([step], "BTC-USDT", "BTC K线"))  # 9 月 12 日为 True；9 月 17 日修复后为 False
```

```python
from crypto_cognition_sidecar.api.contracts import WhyResponse, DriverSchema
from crypto_cognition_sidecar.why_engine.linter import CitationLinter

response = WhyResponse(
    summary="价格必然翻倍[kline-1]。",
    drivers=[DriverSchema(claim="价格必然翻倍[kline-1]", evidence_ids=["kline-1"], confidence=0.99)],
    counter_evidence=[], analogies=[])
print(CitationLinter().verify(response, {"kline-1"}))  # 实测 True
```

第一条直接测试发布资格方法，不表示当前 query_kline 工具会实际生成这份 synthetic payload；来源拒绝现已进入回归测试，时点/质量资格仍待实现。
第二条证明 linter 没有语义核验能力，不表示真实 provider 已输出上述句子。完整风险链路仍需负例集成测试。

### 目标证据合同：先规范已有数据，再扩大能力

2026-09-19 盘口来源专项已进入实现：采集协议的 E 缺失不能视作交易所事件时间；
Binance 官方 [Partial Book Depth Streams](https://github.com/binance/binance-spot-api-docs/blob/master/web-socket-streams.md#partial-book-depth-streams)
载荷以 lastUpdateId/bids/asks 为主（检索 2026-09-19）。新增时间来源、共享结构校验及明确不可用原因，
删除 AI 来源的随机合成盘口，Python 保留质量/时钟元信息；状态与运行证据见实施台账。
observedAt、receivedAt、retrievedAt 不能互换，未记录的 availableAt 保持 null。
本修复只验证本次最新盘口的结构和时钟，不代表全局 CURRENT/AS_OF/RETROSPECTIVE 已完成。
扩展追踪还发现 Flink 深度表的 max_event_lag_ms/latest_event_time 仍使用兼容窗口时钟，
且表内未保存时钟来源；目前没有 AI reader 使用这些列，但后续不得直接作为交易所滞后/事件时间证据。
需要在深度表合同升级时保留旧数据并增加可区分的真实交易所时钟/有效样本信息，而非给旧记录倒填来源。

目标沿用下文 §5 合同并补齐资格判定，不另起第二套证据标准。建议每份事实包含：

| 字段组 | 含义与所有者 | 关键不变量 |
| --- | --- | --- |
| identity | evidenceId、contentDigest、schemaVersion；Java 事实边界 | ID/摘要指向不可变内容，重新查询的修订必须区分身份 |
| scope | tenant/user scope、symbol、source、timeframe、window | 主体从认证派生，不由 LLM 覆盖；字段与当前任务匹配 |
| time | observedAt、availableAt、retrievedAt、knowledgeCutoff | 当时可知需 availableAt≤cutoff；读取新不等于事件新 |
| qualification | provenance、qualityStatus、availability、missingReason | UNKNOWN/SYNTHETIC 不进入当前事实支持集；历史旧数据是否可用由分析模式决定 |
| values | 带单位的数值、样本数、窗口范围、统计方法、覆盖率 | 百分比/比例/bps、报价币种、复合成交与单所口径不能混用 |
| derivation | inputEvidenceIds、公式/规则/模型版本、snapshotDigest | DERIVED 必须能回溯输入；显示权重、相似度、分数各自的语义 |

Java 继续拥有业务事实和权限；Python 保存“本次实际使用了哪份事实”的冻结引用/快照及执行记录，
不能变成第二个行情、告警或规则状态拥有者。必要持久化复用现有会话/决策存储，只有证明容量或查询隔离不足才加新组件。

目标回答为：结论摘要＋claims（事实/推断/假设）＋evidenceRefs＋counterEvidence＋missingEvidence＋限制。
先做确定性检查：证据资格、交易对/窗口、数值与单位、非法引用、相互矛盾的字段。
语义支持度可以加经人工校准的评审模型，但它不是安全保证，更不能让第二个 LLM 的“同意”覆盖确定性拒绝。
不能核验的因果陈述收缩为“同时发生/可能相关/尚不能确认”，而不是为句子随意加一个真实 ID。

```mermaid
flowchart LR
    A[已授权任务与时点] --> B[Java 事实与源状态]
    B --> C[证据资格与冻结快照]
    C --> D[字段统计与关联]
    D --> E[LLM 解释草案]
    E --> F[逐主张校验]
    F -->|支持充分| G[结论 / 引用 / 反证]
    F -->|不支持或缺数据| H[缩小回答 / 明确未知]
    G --> I[Vue 证据工作区与反馈]
    H --> I
    I --> J[决策审计与后验评测]
```

此图为**目标**；当前没有完整的逐主张验证器。研究路线不能写成已经具备的系统架构。

### Agent 能力如何发展

1. **固定任务先稳定**：告警解释、行情事实摘要、数据异常归因、历史时点复核各有明确输入/输出。重复、可预测任务继续用固定工作流。
2. **调查需要更会取证，而非更多角色**：支持澄清时间与币种、补查缺证、寻找反证、比较同一窗口的来源差异；工具只输出有界且可解释的结果。
3. **上下文工程**：保留完整原始结果于冻结快照，在模型上下文放统计摘要与 IDs；需要详情再读。列表前两项不是时序分析摘要。多轮历史带来源/时点与纠正标记，不能把旧 assistant 文本升为事实。
4. **记忆分层**：会话记录、用户显式偏好、知识条目和市场案例分别管理。先把取消、删除、TTL 和跨用户隔离验收好；不把未经批准的对话自动写成永久知识。
5. **恢复先讲清语义**：默认保证账本回放和明确中断；只有相同 workflow/prompt/tool/contract 版本、证据冻结且预算幂等时，才设计节点续跑。升级遇到不兼容图应显式中断后新请求，不自动热迁移。
6. **副作用保持受限**：现有业务工具只读。规则草案、回放是用户显式入口，不代表 Agent 获得发布/执行权。将来需要写动作，先做草案→人工确认→独立鉴权命令→审计，禁止授予任意 SQL/Shell/URL。
7. **多 Agent 准入条件**：同一任务集证明独立子调查可并行、收益显著超过额外 token/延迟/状态成本，才做小范围实验；当前不引入多 Agent 平台或更换 LangGraph。

Anthropic 的工作流/Agent 区分支持按任务复杂度选择编排方式，但其 2024 文章明确提示工具生态已有变化；
此处只借鉴设计原则，不照搬版本或推荐托管迁移。[^ai1]

### 评测体系与下一步工作包

当前合成 golden set 用于合同负例很有价值，但不能证明真实引用支持率、调查正确率或模型收益。
参考 ALCE（Automatic LLMs' Citation Evaluation，自动引用评测）区分回答正确性和引用质量；
该论文研究一般问答，不能把其结果直接当金融因果推断证明。[^ai2]
Agent 应同时评价最终任务结果与执行轨迹，混用程序、模型和人工评分，并记录重复试验波动。[^ai3]

| 顺序 | 工作包与主责 | 最小交付 | 退出条件 |
| --- | --- | --- | --- |
| A1 | 事实/呈现合同，Java＋Python＋Vue | 模型/案例真实 fixture，来源资格，时间模式，源失败分类 | 真实序列化链路不补默认模型/概率；合成、未知、越权、超期、跨 symbol 和未来事实不能绕过门禁 |
| A2 | 主张与关系验证，AI＋数据 | claims/evidenceRefs，确定性校验，共现/来源/推导边区分 | 空引用、错值、错单位、无时序的 PRECEDES、伪因果全部有拒绝/降级行为测试 |
| A3 | 任务评测，产品＋AI | 先整理高风险负例，再补足至少 100 个可复核项目任务，真实与合成分栏 | 与 facts-only/固定工作流基线对照；保留人工标签、冻结证据、provider/model/prompt/tool 摘要；不只给单一通过率 |
| A4 | 本地恢复与资源，后端＋平台 | PostgreSQL/SSE/代理/双请求/删除/取消/kill 演练 | 无跨用户泄露，无旧 owner 写入；已完成 request 不重复执行；中断重试是否重查/重计费明确记录 |
| A5 | 调查效率，AI＋前端 | 高信息摘要、按需证据下钻、澄清/反证、任务型开场 | 同一评测集质量不退，工具/模型调用成本与完成时间可解释；非授权动作保持为零 |
| A6 | 模型/案例价值，研究＋数据 | 时间切分与同窗口 baseline/candidate 比较、真实案例召回标签 | 未成熟 outcome 不进胜率；无前视污染；分数不当概率；晋升仍人工批准 |

2026-09-16：A1 的“模型信号读取与呈现合同”切片已实现，离线证据见台账。
复用现有 SPI 和 snake_case 载荷，未新增并行 DTO、框架或数据库迁移；内部旧别名由规范字段派生。
active 信号只证明门控选择的记录，不证明一定来自当前 Python 线性模型；评分语义统一 UNKNOWN。
单 reader 向调用方传播查询失败，内部接口可区分 404/503，但图构建器仍会吞并来源失败。
首切片不包含来源资格；9 月 17 日后续来源/结构切片已统一回答、进度、图表和简报边界，透传 Java 信封。
无依据图关系已在后续 A2 切片移除，案例边使用实际分数；AS_OF/RETROSPECTIVE、质量状态、claims 支持、前端案例时间/相似度与恢复演练仍未完成。

9 月 19 日补充滚动信任分消费资格：collector 从 Redis 原子读取评分与窗口时间，
过期/未来/非法/缺失/错误不作为当前评分；融合和行情 API 提供 `sourceRollingTrust` 状态元信息。
默认权重因子 1 是降级策略，不是满信任证据；`sourceTrust` 也只是实际权重因子。
同价推送随后改为随既有融合调度发布完整快照，避免资格变化被数值去重吞掉；
该切片不替代逐主张校验；前端已展示快照资格、有效分数及降级默认因子，最新 API 真实登录冒烟通过，完整 collector/Sidecar 数据链路仍待验收，证据见同一实施台账。

建议面板分开记录：证据资格拒绝率、合法引用率、经人工核验的主张支持率、应拒答时正确拒答率、
可回答时错误拒答率、完整任务成功率、P50/P95 用时、token/成本、模板降级率、工具失败率和取消后的新增调用数。
它们都应有分母、样本量和切片（模式、数据覆盖、来源、provider）；不能把“HTTP 200”或“有回答”计为成功。

发布前可将跨用户泄露/未授权动作/已知数值合同违例的固定回归集要求为零；这只是一组测试的阻断规则，
不是对现实世界的零风险承诺。语义质量目标先测基线再设，未取得真实标签前不写“幻觉率低于某百分比”。

OWASP 的提示注入、输出处理、过度代理权限和无界消耗风险适用于本链路；只读限制仍不能消除错误解释或敏感信息泄露。[^ai4]
LangGraph persistence 提供 checkpoint 机制，但应用是否正确回放、何时重执行、谁能续跑仍需本项目验证；
官方滚动文档不能替代仓库固定的 LangGraph 1.2.11 及 Postgres saver 行为测试。[^ai5]

### 来源与维护

[^ai1]: Anthropic，[Building effective agents](https://www.anthropic.com/engineering/building-effective-agents)，2024-12-19，当前页面带工具生态变化说明；检索 2026-09-12。
[^ai2]: Tianyu Gao 等，[Enabling Large Language Models to Generate Text with Citations](https://aclanthology.org/2023.emnlp-main.398/)，EMNLP 2023；原始研究，检索 2026-09-12。
[^ai3]: Anthropic，[Demystifying evals for AI agents](https://www.anthropic.com/engineering/demystifying-evals-for-ai-agents)，2026-01-09；工程经验，不是本项目质量证明，检索 2026-09-12。
[^ai4]: OWASP GenAI Security Project，[2025 Top 10 Risks](https://genai.owasp.org/llm-top-10/)，2025 版；检索 2026-09-12，不将非官方“2026 排名”当标准。
[^ai5]: LangChain，[Persistence](https://docs.langchain.com/oss/python/langgraph/persistence)，滚动官方文档；检索 2026-09-12。

本节是最新研究结论；以下 §1–12 保留详细设计约束，具体实现必须逐条回查源码与台账；
不因文字写有“必须”就视为已完成。旧九阶段顺序已撤销，实施使用 A1–A6 并服从 roadmap。
每完成 A1–A6 一个包回写本节状态和台账；不再新增平行 AI 路线图。

## 0. 保留的实现资产与方案调整

现有 StateGraph、Gateway、签名主体上下文、会话账本、checkpoint fencing、JSON 线性推断、
四维模型输入与三十维案例表征继续复用；保留批准知识目录与确定性降级。
这些是源码资产，不是整个 AI 系统通过验收的证明，具体缺口已列于当前研究。

本次撤销“案例整体迁到 Python”和“必须先完成九阶段迁移”的旧规划：案例向量、存储与回标继续由
Java 拥有；Python 通过已授权事实工具读取。独立训练 worker、持久事件队列与长期记忆属于有条件拓展，
不是修证据合同的前置条件。已退出的 ONNX/旧 Agent 循环不再作为新一轮待建/待删清单。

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
- AI 运行状态、会话、实际使用的证据快照、认知 claims、知识检索及用户确认的长期记忆。
- 案例通过 Java 授权事实工具读取；当前不迁移向量归一化、存储或 outcome 所有权。
- 解释、报告、运维/DQ 辅助分析和自然语言规则草案。它们是建议/解释，不自行执行业务写操作。

### 2.3 存储单写者

| 存储内容 | 写入责任 | Python 在线访问规则 |
| --- | --- | --- |
| Kafka/Flink、ClickHouse ODS/DWD/DWS 与市场 ADS | 现有 Java/Flink 作业 | Agent 只经 Java 事实 API；不直查任意 SQL |
| MySQL 用户、规则、业务审批、发布指针 | Java | 不直写，不共享业务数据库管理员凭据 |
| 预测记录与业务 outcome | Java | Python 返回结果，不直接修改业务事实表 |
| cog_chat_session/message/turn | Python | 延续现有表和所有权；Java 只转发 |
| Agent 检查点、执行证据、调用状态、知识 | Python / PostgreSQL | 独立 schema/授权；不依赖模型自己提供用户 ID |
| 案例向量、索引与业务 outcome | Java / PostgreSQL | 通过 Java 事实 API 读取，不建立 Python 平行写入者 |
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
完成对应工作流的合同与降级对照后，再删除重复叙事或自然语言编译实现；纯事实的 Java 安全降级可保留。
路由注册表、控制器、Python 路由和契约测试必须对应同一份路径清单；先用契约验证消除漂移，
只有机械生成确实降低维护成本才增加生成器。

## 3. 模型输入、推断与发布约束

### 3.1 必须先修正特征语义

`vol` 的历史含义是成交量，MACD 是价格单位 EMA 差；新命名输入已有实现，不再将本节列为从零迁移任务。
以下保留其数据不变量和发布目标；新增模型必须复核在线/训练公式及单位，不能沿用含糊字段。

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

Canary 不可用时可选用**同一快照上真正成功的已批准 baseline 预测**，记录实际模型和 selectionReason。若 baseline 也不可用，返回不可用；active 指针为空可按部署策略使用 baseline，但指向未知/未批准模型时必须拒绝并报警。对 `resolveActiveRecord` 的修改需先复核当前行为，不沿用历史审查直接判错。旧缓存分数只能作为“历史预测”展示，不能冒充当前预测。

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

下面的数据隔离、身份和评估约束适用于每次训练；其中工件迁入 PostgreSQL、独立 worker 与跨库注册握手
属于 A6 准入后的部署设计，不是当前已实现事实，也不是 A1/A2 的先决条件。先验证现有工件与本地训练链路，
只有在线资源隔离、任务恢复或发布需求证明确有必要才实施部署重组。

1. 保留 LogisticRegression 作为首个可解释基线，训练和离线评估在 Python；不为“AI 升级”强行换深度模型。
2. 初始预测任务固定：1m 特征 → 30 分钟后收盘价相对特征最后收盘价的方向；收益使用 bps，≥10 为 UP、≤−10 为 DOWN，中间为 NEUTRAL 且不进入二分类拟合。报告必须列出中性样本排除率；分数声明为筛选样本上的未校准方向分数。
3. 数据按时间 60/20/20 划分训练/验证/测试，训练/验证和验证/测试两个边界都 purge 至少一个标签 horizon。时间组不可拆散到不同集合；归一化参数、模型选择不使用测试集。完整性校验和双时态限制先于划分。
4. 新模型不继承 bootstrap 权重。工件 JSON 保存模型族、四维系数、截距、特征规范摘要、标签定义、训练窗口、数据集摘要、代码提交、依赖锁摘要和评估结果。禁止 pickle/joblib 等任意对象反序列化。
5. 工件最大 1 MiB，写入 PostgreSQL `cog_model_artifact` 的不可变 JSONB，键为规范化工件 SHA-256；同摘要不同内容拒绝。当前小模型无需新增对象存储服务。数据集本体不塞入此表，只保存查询/快照清单和摘要。
6. Java 保留管理员授权、训练请求审计和发布审批；实际执行改调 Python 训练任务 API。删除 Java ProcessBuilder 训练执行器；不要求 Java 镜像内安装 Python 或挂载源码仓库。
7. Python `cog_ai_job` 只持有 AI 离线任务执行状态，Java 保留审批审计及只读状态投影，不再同时主导同一执行租约。训练并发 1、默认关闭、每次显式启动训练 profile；不能占用 Agent 的在线事件循环。
8. 发布顺序固定为 TRAINED → VALIDATED → SHADOW → APPROVED → ACTIVE；SYNTHETIC/BOOTSTRAP 不能越过 VALIDATED。没有合格模型时，系统诚实地显示模型未就绪。

若历史库仍存在 `dl-v1`/`offline-xgboost-bootstrap` 等无法与真实工件核验的身份，
迁移时必须冻结并标记为 `LEGACY_UNVERIFIED`，不能通过改名、补写训练窗口或把 ONNX 文件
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
也不能把节点相关度直接充当置信度。Java 模板只有纯事实安全降级可保留；对应工作流对照通过后删除
无法被事实证明的自由叙事和默认数值。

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

此表保留原命名迁移的设计含义；get_feature_snapshot、get_event_evidence、search_knowledge 等已有实现，
不能再次创建同义工具。当前落地重点是统一结果与资格判定；final_answer 仍是现有控制工具，结构化 draft 属于 A2。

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
  symbol, timeframe, observedAt, availableAt, retrievedAt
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
`DERIVED_FROM` 必须引用真实输入摘要，`PRECEDES` 必须比较已知事件时间；两者分别通过派生拓扑和
时间校验。派生关系不能有环，时间相同/未知不能生成严格先后。`CO_OCCURRED_WITH`、`SIMILAR_TO`
可以成环但不能被渲染器改写为因果边，未知关系直接拒绝。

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

当前复用批准的本地 KnowledgeCatalog，不先建数据库知识平台。确有维护规模和检索需求后，可采用
PostgreSQL 标签/词项匹配 + pg_trgm 排序，先权限和有效性过滤，再取最多 5 段、每段最多 2,000 字符。
中文使用明确标签、词项和字符匹配，不能假设默认英文全文分析器等于中文语义搜索。[PostgreSQL pg_trgm](https://www.postgresql.org/docs/current/pgtrgm.html)

本轮不采用文本 embedding。知识集规模小且强调版本和可审查性，先验证检索命中与引用；将来只有实际标注查询显示词项检索不足，才增加单一 embedding 方案和独立评估。此项是明确排除的后续能力，不是本轮未决定的选型。

### 6.2 三类记忆分开

| 类型 | 内容 | 规则 |
| --- | --- | --- |
| 会话上下文 | 用户问题、已发布回答、已确认约束 | 现有 session/message 表；最近历史按 token 预算选取 |
| 运行状态 | 工具调用、冻结证据、检查点、预算、错误 | run 级持久化，不作为跨会话永久事实 |
| 长期偏好 | 用户明确确认的语言、关注标的、展示偏好 | 独立 user scope，可查看/修改/删除；不推断风险偏好或自动存储模型猜测 |

会话总结只是派生上下文，保存来源消息范围和摘要，不升级为市场事实。不得从失败 run 或未经验证的模型叙事自动写入长期记忆。

### 6.3 案例库

- Java FeatureVectorizer 构造并归一化 30 维案例向量，CaseLibraryService/PgvectorClient 负责索引、召回和回标；Python 只通过事实工具读取。它与四维预测输入严格分开。
- 30 项的顺序必须显式冻结为：`return_1m`、`return_3m`、`return_5m`、`return_10m`、`return_20m`、
  `volume_ratio_5`、`volume_ratio_10`、`volume_ratio_20`、`volume_ratio_30`、`trades_ratio_10`、
  `rsi_6`、`rsi_12`、`rsi_24`、`macd_dif_ratio`、`macd_dea_ratio`、`macd_hist_ratio`、
  `bollinger_percent_b`、`bollinger_bandwidth`、`bollinger_upper_ratio`、`bollinger_lower_ratio`、
  `kdj_k`、`kdj_d`、`kdj_j`、`realized_volatility_10`、`realized_volatility_20`、`atr14_ratio`、
  `candle_amplitude`、`vwap_ratio`、`obv_rate_5`、`average_trade_size`。每项必须带单位、窗口、
  null/质量语义和 `featureSpecDigest`；实现不能仅以数组下标或“30 维”文字作为契约。
- 当前 FeatureVectorizer 最少要求 35 根连续 1m K 线，不能与预测的 120 根窗口混称同一规范；完整性及闭合时点必须在事实边界验证。禁止复制数据或索引伪造全零向量。
- 当前使用固定 tanh/log/clamp 缩放并带 representationDigest。先审查各维量纲、缺失和召回质量；median/IQR 是可实验的替代，不是先验最优。若更换缩放或窗口，统计量只能来自 cutoff 之前，生成新摘要并重建索引，不能在旧索引上原位更换含义。
- pgvector 使用 L2 距离，同 representationDigest 内比较。先用精确扫描建立召回基线，再按真实
  基数/延迟/召回率选择 `vector_l2_ops` 的 HNSW 或 IVFFLAT；不能直接复用历史 cosine
  `lists=100` 的经验值。展示的相似分数是距离变换，不是胜率；不同定义或不同尺度的历史向量
  不得混查。[pgvector 官方距离说明](https://github.com/pgvector/pgvector)
- 启用 `vector` 扩展、schema 权限和索引能力是案例能力的就绪门槛；预检失败时只关闭案例召回
  并返回 `CASE_INDEX_UNAVAILABLE`，不自动改用零向量、关键词冒充或未标注的旧索引。
- Java 继续单独拥有案例索引与回标，Python 不接管既有表；召回端点不得回调 Agent/Why，避免递归。未来若实测需要迁移责任，另做 ADR 和数据迁移验证，不随 AI 升级捆绑迁移。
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
| cog_case_library | Java 继续拥有；按实际缺口补齐质量/覆盖、获知时间和重试，不新建同义表或 Python 写入路径 |
| cog_model_artifact / cog_ai_job | 不可变 JSON 工件及离线执行状态；不与 Java 业务审批表争夺同一写入责任 |

迁移由独立 migration 命令执行，不能每个 worker 启动时争相 DDL。PostgresSaver.setup 在迁移阶段运行；运行用户无 DDL 权限。Python 应用仍用现有 asyncpg 访问业务表，checkpointer 使用 psycopg_pool 独立小连接池，不为驱动统一而重写全部会话 SQL。官方 `AsyncPostgresSaver` 当前 SQL 使用未限定的 `checkpoints`、`checkpoint_blobs`、`checkpoint_writes` 和 `checkpoint_migrations` 表名；若采用专用 schema，必须在每条 checkpointer 连接的初始化阶段设置受控 `search_path=ai_checkpoint,public`，并对 `cog_ai_run` 等租约表使用完全限定名。不能仅在文档中声称“表名已限定”，也不能把随意继承的连接 search_path 当作隔离措施。

事件序号只能由 run 行锁内的持久化事务分配，并与状态/结果提交保持同一 owner 检查；SSE 按
`sequence` 升序查询 `after` 游标，客户端允许看到空洞前的历史但不能补造序号。提交失败不得先
发送事件，重放以唯一键和内容摘要去重。

### 8.2 恢复的准确语义

采用 `durability="sync"`。已提交的节点结果可复用；未提交节点可能重跑，工具 HTTP、模型调用不能保证 exactly-once。外部只读调用允许有界重复，返回与状态提交需要幂等；生产写工具不在本轮范围。[官方 durability](https://docs.langchain.com/oss/python/langgraph/checkpointers)

保留现有请求内执行与 DB-time 租约机制，先验已完成回放和中断重试。只有用户确需断开后持续执行且 A4
证明资源/恢复边界后，再实施持久 worker：建议租期 30 秒、每 10 秒续租、2 秒扫描、队列等待上限 30 秒，
均须实测调参。这是条件方案，不是当前配置；不依赖 FastAPI BackgroundTasks 保证任务存活。
执行 deadline 180 秒不得因重启续命，也不能为满足文档直接把现有 120 秒租期改为 30 秒。

**检查点也必须 fencing。** 只检查最终消息的 owner_token 不够，旧 worker 可能污染新检查点。实现薄的 FencedPostgresSaver 适配层：每次 aput/aput_writes 在同一 PostgreSQL 事务和连接内锁定 run 行，验证 owner_token、status、lease，再委托官方 saver 写入；过期 token 拒绝。不能“先查租约、另一个连接再写”。序列化和检查点格式不自行重写。

该适配器使用 autocommit=True、dict_row 的池连接，在显式 transaction 内创建绑定**当前连接**的 saver 再委托写入；不能把整个池传给委托对象导致另取连接。由于官方 saver 的 `aput/aput_writes` 会在内部使用 pipeline，必须用目标锁定版本的真实 PostgreSQL 测试证明外层 owner 检查、检查点写入和提交属于同一原子边界；若版本升级破坏这一点，构建立即失败，不能退化为“先查租约、再用另一个连接写入”。事务内设置 2 秒 statement_timeout 和 1 秒 lock_timeout，超时回滚；序列化/模型调用不占用 run 行锁。setup 单独由迁移用户运行。[官方连接要求](https://github.com/langchain-ai/langgraph/tree/main/libs/checkpoint-postgres)

工具结果、证据、SSE 事件和最终答复提交同样受 owner_token 约束。接管者可以恢复已提交检查点；旧 worker 即使收到晚到模型结果也不得写入。此事务适配必须经真实 PostgreSQL takeover 测试验证，SQLite 探针不覆盖它。

删除会话先建立 tombstone 并取消活动 run，再清理消息、证据、事件、检查点和偏好中的关联引用；扫描器不得恢复已删除会话。已完成 run 默认保留 30 天；清理不得删除活动 run，检查点与证据使用同一到期规则。

### 8.3 条件 worker 方案的资源目标（不是当前默认配置）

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
并在对应工作流合同验收后删除重复 Java 叙事实现。Python 内部路径不得被当成新公共版本；所有新增
`/internal/**` 端点使用服务鉴权和内部契约，不暴露给浏览器。

聊天请求增加受控 `mode`（`facts_only` 或 `agent`）时，Java 负责校验并覆盖部署默认值；
浏览器不能提交任意 provider、model、scope 或工件摘要。现有客户端未传 mode 时按服务端配置
兼容处理，且响应必须回显实际模式和降级原因。

先保留当前 chat/stream 合同并明确取消、中断与回放语义。若采用 §8 条件 worker 方案，再同批引入
25 秒受限等待、202/runId、`/api/cognition/runs/{runId}` 查询、`/events?after=sequence` 续接与 `/cancel`。
这些是候选新增端点，不是当前可调用接口；Java 和前端必须同批升级，不能只改 Python 而让旧前端把 202 当成功答案。

需要持久续接时，目标 SSE 事件为 accepted、stage、tool_status、evidence、completed、failed、cancelled；
先持久化再发送，客户端按 sequence 去重续接，不能因重连再次创建 run。当前阶段事件名称与可重放范围以
routes/agent.py 为准，不能先在 UI 宣称此候选协议已经可用。requestId 重用且内容相同返回原结果，
内容不同返回 409；其他用户请求统一拒绝，不接受模型提供的身份字段。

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
| Java 现有案例事实端点 | 复用已授权 eventId/snapshotId 查询，补齐 representationDigest、k、knowledgeCutoff；不新增 Python 平行召回端点 |

Java `/api/internal/**` 继续由现有 `InternalApiAuthInterceptor` fail-closed 保护；Python 调用只使用
独立的 Java→业务 API token。Python 新增的 `/internal/**` 由 Sidecar middleware 同样 fail-closed
保护，不能因为“只在内网”而省略认证；两条方向的 token、轮换和调用方 scope 分开记录。

每份合同由事实所有者定义：Java 定义市场/模型事实 DTO，Python Pydantic 定义 Agent 请求与回答；
导出 OpenAPI/JSON Schema 供对方和 TypeScript 使用，以跨语言 golden cases 验证运行时含义。
统一索引可落在 `docs/api/ai-contracts.openapi.json`，这是目标生成物，不让 Python 重新定义 Java 业务事实。

快照和工件摘要由其事实所有者计算并提供不可变规范化载荷：UTF-8、对象键排序、无无意义空白、UTC 时间、十进制数值字符串、禁止 NaN/Infinity；计数保留整数。对同一摘要收到不同载荷直接拒绝，跨语言用固定样本验证摘要一致。新字段、单位和语义变更使用内容摘要及保留期迁移，不修改既有历史含义。

所有时间字段必须是带时区的 RFC 3339 字符串，或显式命名为 `epochMillis`；现有 DQ `eventTime`
整数在迁移期只接受非负 epoch milliseconds，并由 Java/Python golden cases 验证，禁止把秒、毫秒
和本地 `LocalDateTime` 混在同一字段中。缺失触发时间不能用当前时间填补，必须返回
`POINT_IN_TIME_UNVERIFIABLE` 或拒绝进入历史证据链。

只有训练生命周期独立化进入 A6 时，`/internal/models/training-jobs` 才作为受控接收/查询方案，不在 HTTP 请求线程内执行训练，也
不由 Java `ProcessBuilder` 启动 Python。正式部署提供单独的 Python training-worker（按 jobId
启动或由已批准的作业 profile 调度），由它以 PostgreSQL lease 抢占 `cog_ai_job`、执行固定入口、
写入不可变工件并汇报状态；API 进程和 worker 均不能接受任意脚本、URL 或 shell 参数。没有 worker
profile 时，训练任务必须明确保持 `NOT_SCHEDULED`，不能返回“已完成”。当前本地训练路径的退出需要
独立行为对照，不作为 F1/A1 的前置任务，也不能未实施便从部署文档删除当前可用命令。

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

## 11. 实施与删除的准入规则

当前工作顺序只使用本文开头的 A1–A6，并由 roadmap 与前端 F1–F5、数据管线任务统一排序。
旧九阶段迁移清单已移除，避免把已落地 StateGraph/JSON 模型重新建设、把 Java 案例库误删或强制搬迁。
测试围绕完整行为修改现有模块，不为每次改动新增一套同义测试。

本次已复核、可以进入实施设计的替换项：

- EvidenceCard/WhyDrawer 中没有合同依据的模型名、方向、概率、收益默认值；必须先覆盖真实序列化与旧消息。
- EvidenceGraphBuilder 中“节点存在即因果/先后”的规则；以关联、真实触发记录、事件时间和派生摘要替代。
- Agent final_answer 的自由文本直接发布与存在性门禁；以分阶段资格、逐主张校验和明确降级替代，不另起平行 Agent。
- 将来源失败吞为正常空集的路径；先统一结果状态，再改适配器、摘要和 UI，不能通过新增一个错误标签掩盖空集语义。
- 只因合法 ID 就判解释可信的评测断言；保留格式 linter，新增独立支持度与反例，不删除有价值的结构检查。

有条件的清理：训练执行器只在独立训练方案真实验收后退出；schema 校验器只在输入/输出合同覆盖和行为等价后替换；
旧索引只在表征迁移、消费者切换、备份和保留期确认后清理。当前不删除 Java 案例索引与回标责任。
已移除依赖只维护防回归约束，不保留“每轮再次删除”的任务。

现有包名、公开 URL 和不可变历史身份保留。无调用代码可在调用图及动态注册复核后删除，
不能按文件名、V1/V2 字符串或代码行数批量裁剪；阶段性注释应改为中文不变量与失败语义。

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

固定安全/数值/无证据负例集必须全部通过，已知越权和伪来源输出阻断发布。人工支持度先建立
真实任务基线与标注一致性，再确定业务门槛；撤销未有基线依据的统一“≥95%”完成承诺。
公布样本量、区间与各任务切片，不用单一 LLM 评分替代人审；未达标时缩小可用任务范围。

模型影子至少覆盖 7 天及 1,000 个已成熟、质量有效的预测，核对来源/输入一致性、错误率、分布漂移与各标的结果。该门槛不证明收益，也不能在缺少真实数据时通过合成样本替代。

本地实测先使用固定负载：2 个并行调查、四个标的每分钟一批预测、训练关闭。观测峰值 RSS、CPU、数据库池等待、取消残留和错误率；内存不允许时降低并发并记录实测值，不直接启动全部 Docker 服务。

### 12.3 三种完成不能混称

- **方案完成**：责任、合同、取舍与验收方向明确；本轮是研究与规划，未实施新合同或运行真实 provider。
- **实现完成**：获准进入当前工作包的根因、上下游、异常、兼容与测试闭环，台账有证据。不能以条件拓展全部未做否定已完成工作，也不能以部分测试替代整体完成。
- **发布完成**：真实 LLM/影子数据/资源与部署验收通过，批准模型和 workflow 发布。当前尚未达到。

目前仍需当前研究列出的代码与合同修复、本地真实依赖验证、目标用户任务标签，以及实际 provider/数据/资源输入；
并非只差外部凭据。默认保留现有技术栈和边界；只有新证据支持才重开架构选型，不能把设计完成写成项目已升级完成。
