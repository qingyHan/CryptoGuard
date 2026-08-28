# AI 架构结论复核与选型验证

日期：2026-08-28。本文前半部分记录升级前源码基线 `a67e680` 的复核证据；文末追加实施后的复核结果。

最终设计见 [AI 升级实施方案](../development/ai-upgrade-implementation-plan.md)。此前 [长期架构评审](ai-architecture-review-2026-08-28.md) 保留为历史证据，其未决选型由实施方案取代。

> 历史段落中的 ONNX、旧权重和旧类名是升级前的证据，不代表当前有效实现。当前实现以实施方案和“实施后复核”小节为准。

## 1. 结论复核

判定：**NEEDS CHANGES**。此前的主要问题成立，但必须区分实际复现、源码可达路径和真实部署事故。

| 原结论 | 本轮验证 | 严谨结论 |
| --- | --- | --- |
| 无 LLM 时部分领域输出会编造事实 | 再次运行 CEP、DQ、日报入口，替换外部依赖 | 已复现，不是单纯提示词质量问题 |
| 强制无 LLM 开关没有覆盖网关直连 | 设置开关，直接调用网关，模型客户端使用 AsyncMock | 客户端仍被调用一次；未实际发起付费请求 |
| Java 证据来源在 Python 丢失 | 输入含 SYNTHETIC 的证据节点，再序列化 | provenance 不保留 |
| Agent 没有最终引用闭环 | 重读 final_answer 分支 | 引用参数可存入步骤，但不参与最终有效性判定；不能误报为完全没保存 |
| 图中节点存在即推导因果 | 重读 inferEdges | 成交、链上和预测节点存在即可产生 TRIGGERED_BY；没有相应市场因果证明 |
| build_evidence_graph 名实不符 | 重读工具实现和 Java 客户端 | 实际只获取告警，不获取完整图 |
| 案例向量由 LLM 提交 | 重读工具 schema、调用与特征实现 | 缺少服务端向量来源契约；未使用真实 LLM 证明发生过编造 |
| 案例短历史补齐、回标终点不足 | 重读 vectorize、backfill、findPendingCases | 控制流存在；本轮没有向真实数据库写入反例 |
| ONNX 失败仍记为 Canary | 重读调度器构造 ModelSignalRecord 的路径 | 降级只返回数值，模型身份不随实际执行改变；不是已证明门禁错误晋升 |
| 工具校验不完整 | 再次运行参数验证器 | 错误数组元素、长度和额外字段通过；不等于下游全部没有校验 |
| 缓存沿用旧 correlationId | 新请求读取旧响应缓存桩 | 实际返回旧 ID |
| 方案未明确 Java/Python 认知路由切换 | 重读 CognitionController、CognitionRouteOwnership 和 Python cognition routes | 当前是 Java 公共门面 + Sidecar 主路径/Java 降级；不能在迁移文档中称 Python 已独占，必须有逐路切换和删重标准 |
| 方案未覆盖新增 `/internal/**` 的鉴权边界 | 重读 Python `api/security.py` | 当前 middleware 只保护 `/api/cognition/**` 与 `/ready`；模型/案例内部接口若按目标路径新增会绕过现有前缀，必须显式保护 |
| 健康检查与启动生命周期描述不符 | 重读 Python `main.py`、`health.py` | 当前路径是 `/health`、`/ready`；lifespan 在服务绑定前初始化会话库，PG 故障会阻止进程启动；与“存活可探测、仅 Agent 未就绪”目标冲突 |
| 工件注册元数据与真实模型不一致 | 对照 MySQL baseline seed、Java 默认 ModelProperties、仓库 ONNX manifest | canary `dl-v1`/`offline-xgboost-bootstrap` 与实际四维线性 bootstrap 图、零样本清单不一致；这是可观察的身份/审计错误，不等于已激活生产模型 |
| 案例距离和旧索引口径未闭合 | 重读 Java `PgvectorClient` 与 pgvector DDL | 现有表/索引使用 cosine，方案目标写成 L2；迁移必须重算 representationDigest、索引和相似度展示，不能原位改名复用 |
| Java Why 模板把相关度/缺失结果写成置信度和收益 | 重读 `TemplateNarrative` | 驱动 `confidence` 直接填 relevanceScore；案例 outcome 缺失时固定写 `postOutcomePct=0.0`，可能被前端/统计误读为真实结果 |
| CEP/DQ 确定性输入仍可生成语义不对应的结果 | 重读 Java `CepRuleCompiler` 本地正则分支与 DQ DTO 校验 | CEP 无法识别文本时会构造默认 PRICE_SPIKE；DQ 各异常计数未约束 ≤ totalCount，`eventTime` 也缺少单位/非负约束 |
| facts-only 仍可能误入 LLM 决策循环 | 对照 Agent 编排路径与无 LLM 需求 | 目标图若只写“无模型时汇总”而没有显式分支，实施者可能先调用 `decide` 再返回空结果；必须从 `collect_seed` 直接进入确定性 `facts_assemble` |
| readiness 把能力不可用与进程未就绪混为一谈 | 对照当前 `/ready` 的 `llm_required` 判断 | 当前生产环境缺少 LLM key 会整体返回未就绪；若部署允许 facts-only，这会错误阻断事实能力，需由 `/capabilities` 单独报告 Agent 不可用 |
| 内部调用身份缺少系统主体语义 | 对照 Java 定时调度、Sidecar 请求体和现有 token | 定时预测没有终端用户，不能复用“用户 userId”或让 body 覆盖身份；签名上下文必须区分 USER/SERVICE/SYSTEM |
| provider 出站数据范围未形成门禁 | 对照现有 prompt 组装、日志与 Sidecar 调用边界 | 仅写“不要记录 prompt”不足以防止敏感事实发往 provider；需要字段级脱敏、provider 区域/保留策略 allowlist 和能力拒绝 |
| 模型质量门槛过弱 | 对照训练器当前只输出 accuracy/分类报告 | balanced accuracy 略高于 0.5 不能支持采用信号；至少需 baseline 非劣、校准/Brier、覆盖率/HOLD，产生采用信号时还要锁定成本后的净收益与回撤门禁 |
| active 模型指针未知时静默回退 baseline | 重读 `RuleBasedSignalScheduler.resolveActiveRecord` | 非空但未知的 selectedModel 最终仍返回 baseline；注册表不一致可能被掩盖，目标必须对未知/未批准指针返回不可用并报警 |

复现输出：

```text
provenance_preserved False
invalid_vector_validation_error None
no_llm_rule BTCUSDT PRICE_ABOVE 60000
dq_on_seq_gap_only clock_skew 0.95 throttle
empty_report_has_liquidation True
no_llm_gateway_provider_calls 1
cache_returned_correlation_id old
```

对应输入为：ETH 价格低于 2000；仅有 10 条 seq_gap、clock_skew=0 的 DQ 统计；空日报事件；含 SYNTHETIC 的证据节点；要求 30 维数字数组却传入单个字符串和未知字段。所有外部模型、缓存、预算及审计依赖使用进程内桩，进程退出码为 0。

按代码评审严重性归类：

- **MUST FIX（产生流量/写入前）**：无 LLM Mock 与网关绕过、证据 provenance/引用闭环、特征量纲与旧工件混用、注册表身份不一致、工具输入放行、CEP 默认规则、DQ 不变量、active 未知指针静默回退、内部主体身份与检查点 fencing。
- **SHOULD FIX（生产发布前）**：健康与启动生命周期、facts-only readiness 语义、provider 出站脱敏、模型校准/收益门禁、案例距离迁移、版本/注释和旧测试清理。
- **LOOKS GOOD（仅限已验证范围）**：Java 继续承担数据/业务核心、Python 承担 AI；当前每分钟批量调度没有强制 JVM 推断的证据；ONNX 与原生公式的随机样本数值接近；LangGraph SQLite 探针证明已提交节点可恢复且未提交外部调用会重跑。以上不等于真实 PostgreSQL、LLM 或生产负载验收通过。

源码入口：[completion.py](../../crypto-cognition-py/src/crypto_cognition_sidecar/llm/completion.py)、[gateway.py](../../crypto-cognition-py/src/crypto_cognition_sidecar/llm/gateway.py)、[契约](../../crypto-cognition-py/src/crypto_cognition_sidecar/api/contracts.py)、[工具注册](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/tool_registry.py)、[Agent](../../crypto-cognition-py/src/crypto_cognition_sidecar/agent/orchestrator.py)、[案例服务](../../crypto-cognition/src/main/java/com/crypto/cognition/caselib/CaseLibraryService.java)、[证据构图](../../crypto-cognition/src/main/java/com/crypto/cognition/evidence/EvidenceGraphBuilder.java)。

## 2. ONNX：新增的实际证据

### 2.1 当前仓库产物不是历史训练模型

读取实际二进制、权重 JSON 和注册清单，核对 SHA-256：

| 产物 | SHA-256 |
| --- | --- |
| signal_model.onnx | `8ca803046ec76d2e011383133941d4cd9c581e62d2bfb328b09656d7bf0b00d3` |
| baseline_weights.json | `0fb97253360ddab08de92c43cdf4851b6b0f4c768344de1c431843ed4bfbbe76` |

清单实际字段：`status=BOOTSTRAP`、`sampleCount=0`、`promotionEligible=false`、`trainingWindow=bootstrap-no-historical-data`。这说明仓库默认产物是规则权重初始化，不说明外部部署一定未加载其他产物。

ONNX 图只有 `MatMul → Add → Sigmoid`。四个权重对应 RSI、MACD、vol 和趋势的预处理值。特别注意：生产端的 vol 是成交量，不能沿用“波动率”的解释。数学形式为：

```text
score = sigmoid(0.6 × normalizedRsi
              + 0.9 × normalizedMacd
              - 0.3 × normalizedVol
              + 1.0 × trendBias)
```

权重在 ONNX 中为 float32，例如 0.6 实际存为约 0.60000002384。JSON 原生计算可以使用 double，因此不能承诺逐位相同。

现有训练器确实能训练 scikit-learn LogisticRegression，并导出上述形式；“支持训练”与“默认产物经过真实训练”必须分别说明。

来源：[实际清单](../../crypto-api-service/src/main/resources/models/model_registry_manifest.json)、[权重](../../crypto-api-service/src/main/resources/models/baseline_weights.json)、[训练器](../../tools/model/train_signal_model.py)。

### 2.2 在实际 JVM 中验证数值

使用本机 JDK 21.0.4、项目 Maven 缓存中的 ONNX Runtime 1.17.3、当前已编译的 SignalFeaturePreprocessor 和实际模型文件。JShell 执行，JVM 堆上限 128 MiB，ORT intra/inter-op 线程各 1。没有启动 API 服务或容器。

可重现参数：Java Random 种子 `20260828`；10,000 个原始样本；RSI 均匀分布于 [0,100)，MACD 于 [-0.05,0.05)，vol 于 [0,0.2)，趋势依次 UP/DOWN/FLAT。原生分数使用实际 JSON 权重、double 预处理与 sigmoid；ORT 使用同一预处理结果转成 float32。

| 检查 | 结果 |
| --- | --- |
| 最大绝对分数差 | `8.970391074392126e-8` |
| 平均绝对分数差 | `2.0138479966563817e-8` |
| 默认 0.35/0.65 阈值分类差异 | 0 / 10,000 |
| 四舍五入到 6 位后的值不一致 | 189 / 10,000 |
| 有效特征范围内、刻意贴近阈值的分类差异 | 6 / 14 |

边界构造：对 p=0.35 和 p=0.65，取 normalizedRsi=0.25、normalizedVol=trendBias=0，normalizedMacd=(logit(p)+ε−0.15)/0.9，再转 float32；ε 依次为 −1e−6、−1e−7、−1e−8、0、1e−8、1e−7、1e−6。所有构造特征在有效数值范围内。边界差异不是模型学到了不同规律，而是数值实现差异被离散阈值放大。

因此可以决定移除 ONNX，但必须明确新的评分精度和分类口径，保留迁移差异记录；不能写“无损替换、所有历史信号严格不变”。本试验也不是端到端延迟、吞吐或内存收益基准。

### 2.3 调度位置没有强制 JVM 推断的证据

当前默认 inferenceIntervalMs=60000，默认四个交易对；评分位于 API 调度器，不在逐笔 Flink 热路径。迁移为 Java 每分钟发送批量特征、Python 返回结构化结果，不需要把 LLM 放入行情热路径。

同时，当前 `FeatureSnapshot.isValid()` 只检查标的和时间，数字解析失败可变成 0，预处理也可将非有限数替成默认值。仓库查询通常提供非空数值列，因此这不是“已经观察到坏行情产生错误信号”；但它确实不足以充当未来跨服务模型输入的质量门槛。新契约必须拒绝缺失、非有限、周期不匹配和过期输入。

来源：[调度器](../../crypto-api-service/src/main/java/com/crypto/api/service/RuleBasedSignalScheduler.java)、[预处理](../../crypto-api-service/src/main/java/com/crypto/api/service/SignalFeaturePreprocessor.java)、[快照查询](../../crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java)。

### 2.4 必须补入方案的特征语义问题

**已观察**：API 的 FeatureSnapshotScheduler 读取 latest.getVolume()，写入 FeatureSnapshotRecord.vol；Flink 的 FeatureSnapshotJob 同样执行 `.vol(volume)`。训练器直接读取 f.vol，在线和离线都套用 `1−1/(1+vol/0.02)`。共享 calculateMacd 返回 EMA12−EMA26，单位是报价币价格，后续直接使用 `tanh(macd/0.005)`，没有先除以价格。

确定性数值检查：MACD=0.05 时归一化约 0.999999996，MACD=5 时为 1；成交量为 1 时归一化约 0.980392，100 时约 0.999800。它们不是行情回测，但足以证明固定尺度的敏感范围以及潜在跨标的量纲问题。

这不是“训练与在线公式不同”；两者可以一致地使用不合适的语义/尺度。也不能仅凭例子声称所有真实数据均饱和，饱和比例仍需真实分布统计。

**纠正与决策**：不能把 vol 称为波动率，也不能直接把现有数值权重迁入 Python 后宣告模型升级完成。目标特征显式采用 macdRatio 和 realizedVolatility20，定义见实施方案；旧 vol 继续表示旧成交量字段，严禁原位偷偷改变历史列含义。新特征契约、新模型工件和重训练是联合迁移门槛。

来源：[API 特征生产](../../crypto-api-service/src/main/java/com/crypto/api/service/FeatureSnapshotScheduler.java)、[Flink 特征生产](../../crypto-flink-jobs/src/main/java/com/crypto/flink/job/FeatureSnapshotJob.java)、[共享计算器](../../crypto-common/src/main/java/com/crypto/common/analytics/TechnicalFeatureSnapshotCalculator.java)、[训练预处理](../../tools/model/train_signal_model.py)。

### 2.5 注册表身份与运行工件不一致

**已观察**：MySQL 基线迁移把 canary 注册为 `dl-v1`、`dl-v1.onnx-v1`，训练窗口为
`offline-xgboost-bootstrap`；Java 默认配置也使用同名 canary。仓库实际 `signal_model.onnx`
只有 `MatMul → Add → Sigmoid` 四维线性图，注册清单却明确是 `BOOTSTRAP`、`sampleCount=0`、
`promotionEligible=false`，并没有 XGBoost 训练证据。`models/README.md` 还保留 PyTorch→ONNX
示例和“文件不存在时使用非线性规则回退”的说明，而当前 Python 运行依赖没有 PyTorch。

这不是“字符串版本写得不漂亮”，而是模型族、训练来源、可晋升状态和实际执行后端不一致；
未证明该种子已被生产激活，但任何效果统计或 Agent 引用都可能因此误解模型身份。迁移时必须
把旧注册记录标为 `LEGACY_UNVERIFIED`，由 Python 工件摘要与 Java 审批指针完成两阶段握手；
同时删除生成 bootstrap ONNX 的脚本、ONNX 专用校验/依赖和过时 README 示例，不能只删除运行时
依赖而留下可误用的文档入口。

来源：[MySQL 模型种子](../../docker/mysql/migrations/B20260810_99__baseline_schema.sql)、[Java 模型配置](../../crypto-api-service/src/main/java/com/crypto/api/config/ModelProperties.java)、[模型清单](../../crypto-api-service/src/main/resources/models/model_registry_manifest.json)、[过时模型说明](../../crypto-api-service/src/main/resources/models/README.md)。

### 2.6 案例距离口径必须重新迁移

**已观察**：现有 `cog_case_library.feature_vector` 使用 `vector_cosine_ops`，Java 查询以
`1 - (feature_vector <=> ?::vector)` 作为相似度；实施方案目标选择 L2 距离。两者不是同一个
分数语义，即使向量维度相同也不能把旧分数或 IVFFLAT 索引直接沿用。

目标迁移应先写入 `representationDigest` 和距离口径，重建相应索引并只在同一 digest 内召回；
旧向量/旧相似度保留为历史不可验证记录，完成重算与质量检查后才进入正常案例库。pgvector 扩展
缺失时案例能力必须显示不可用，不得退回零向量或把关键词命中伪装成数值相似。

来源：[Java pgvector 客户端](../../crypto-cognition/src/main/java/com/crypto/cognition/caselib/PgvectorClient.java)、[PostgreSQL 初始化](../../docker/postgres/init/case-library-schema.sql)。

## 4. 实施后复核（当前工作区）

本节只记录已经在当前工作区重新执行或由源码直接核对的结果：

| 项目 | 当前结论 | 证据 |
| --- | --- | --- |
| JVM 学习模型路径 | 已删除 ONNX Runtime、JVM 工件加载器和旧权重类；Java 候选预测只经 `ModelPredictionClient` 调用 Python | Maven 全量测试通过；仓库源码不存在正式 ONNX 推断类 |
| Python 模型工件 | JSON 工件 SHA-256、特征顺序、模型族和有限数值均校验；默认 bootstrap 工件明确不可晋升 | `tools/model/verify_signal_model.py --strict` 通过 |
| 特征输入 | 1m 模型快照要求 120 根连续已闭合 K 线、四个命名特征、UTC 双时态和摘要；Flink 与补偿调度器共享定义 | `FeatureSnapshotJobTest`、`RuleBasedSignalSchedulerTest` 通过 |
| 影子比较 | Java 不读取候选文件或计算候选分数；Python 返回绑定候选摘要且 Java 校验计数/比率边界 | `ReadOnlyShadowComparisonExecutor` 与 `tests/test_model_inference.py` |
| Agent | 单一 LangGraph StateGraph、JSON 可序列化状态、按 requestId 隔离 thread、可选 PostgreSQL saver/fencing；无 key 的 facts-only 不进入 decide | Python 全量测试通过（外部 PostgreSQL/LLM 用例按配置跳过） |
| 案例距离 | 新写入/召回采用带 `representationDigest` 的 L2 路径；旧 `feature_vector` 仅作为迁移兼容列，不参与新查询 | `PgvectorClientTest`、`InternalDataControllerTest` 通过 |
| Windows 启动 | 新增 `python -m crypto_cognition_sidecar` 入口，Windows 使用 SelectorEventLoop，固定单 worker、关闭 reload | `__main__.py`、Ruff/编译检查通过 |

仍不能由本地源码测试推出的发布条件：真实 PostgreSQL 检查点崩溃恢复、真实 ClickHouse/Flink 数据连续性、训练 worker 调度、真实 LLM provider、7 天影子样本和多机部署。这些是外部验收门槛，不应标记为已完成。

## 3. Agent 技术选型的隔离验证

### 3.1 依赖安装与导入

在系统临时目录建立独立 Python 3.12 虚拟环境，没有更改项目 pyproject、系统已安装包或项目环境。选择并安装：

```text
langgraph==1.2.11
langgraph-checkpoint-postgres==3.1.2
langgraph-checkpoint-sqlite==3.1.1  # 仅隔离验证
psycopg[binary]==3.3.3
```

此次解析出 `langgraph-checkpoint=4.2.0`、`langchain-core=1.6.1`、`pydantic=2.13.4`、`psycopg-pool=3.3.1`。`pip check` 通过；StateGraph 与 AsyncPostgresSaver 成功导入。

**不能据此宣称完整 Sidecar 升级兼容性已通过。** 此环境未安装、回归整套项目。正式实施需要生成包含现有服务依赖的锁文件并运行回归。

LangGraph 会引入 langchain-core、LangSmith 客户端等传递依赖。“不采用 LangChain 高层 Agent / 不启用 LangSmith 服务”不等于“依赖树中没有这些包”。不需要购买或部署 LangSmith，也不需要增加 Agent Server。[官方包说明](https://pypi.org/project/langgraph/1.2.11/)

### 3.2 跨进程恢复与重复调用边界

真实 StateGraph + SQLite 持久化，用确定性函数替代模型和数据工具：

1. collect 节点产出 frozen-evidence，`durability="sync"` 提交检查点。
2. analyze 节点调用 `os._exit(23)` 模拟进程突然退出。
3. 启动新 Python 进程，使用同一 checkpoint 数据库和 thread_id，以 `invoke(None, ...)` 恢复。
4. collect 若被重跑会直接断言失败；实际只执行 analyze，得到预期结果。
5. 再次恢复已完成图不执行节点；另一个 thread_id 查不到该状态。
6. 单独模拟“外部调用已发生、节点尚未成功提交”时抛错，恢复后外部调用计数变为 2。

输出：

```text
CALLED collect
CALLED analyze
Expected crash exit: 23
CALLED analyze
PASS restart_resume terminal_noop separate_run_state
PASS uncommitted_node_reexecuted external_calls=2
```

该验证支持采用 LangGraph 持久化状态图，但也明确证明：**checkpoint 不是外部调用 exactly-once 保证，也不是自动任务调度器或权限隔离器。** thread_id 隔离测试不等于多租户鉴权测试。

本轮没有连接 PostgreSQL 实例验证 saver 事务、网络分区和多 worker 接管。正式实现必须补齐这些验收，而不是以 SQLite 验证替代。[官方检查点与 durability 说明](https://docs.langchain.com/oss/python/langgraph/checkpointers)、[官方回放说明](https://docs.langchain.com/oss/python/langgraph/use-time-travel)

### 3.3 Windows 适配已验证

psycopg 3.3.3 异步连接在 Windows 默认 ProactorEventLoop 上立即报 InterfaceError。用 `asyncio.Runner(loop_factory=asyncio.SelectorEventLoop)` 后，不再报事件循环兼容错误；探针连接本机未开放端口，按预期连接超时。

这只证明循环适配，不证明数据库连接成功。正式 Windows 启动器采用 SelectorEventLoop、单 worker、无 reload；Linux 保留正常 asyncio 路径。[Psycopg 官方 Windows 限制](https://www.psycopg.org/psycopg3/docs/advanced/async.html)

### 3.4 检查点 schema 与 fencing 的实施风险

隔离环境之外还核对了 `langgraph-checkpoint-postgres` 的实际实现：当前
`AsyncPostgresSaver` 的 SQL 使用未限定表名，`aput/aput_writes` 通过内部 pipeline 写入。
因此“专用 schema + run 行锁 + 同一事务”不能仅凭类名推断成立。若连接池未逐连接设置受控
`search_path`，检查点可能落到默认 schema；若 fencing wrapper 把池传给 saver，检查点写入
可能换用另一条连接，形成先查租约再写状态的竞态。

实施前必须以锁定的 psycopg/LangGraph 版本连接真实 PostgreSQL，验证 owner 检查、检查点写入、
事件/结果提交和回滚的原子边界，以及旧 worker 晚到时不会污染新 owner 的检查点。SQLite 探针
只能证明图可恢复，不能覆盖 schema、pipeline、行锁或网络分区。若官方 saver 的公开 API 在
版本升级后无法维持该原子边界，应让构建失败并重新选择事务适配方式，不能悄悄降级为“最终消息
再检查 owner”。官方连接要求与 pipeline 语义见 [Postgres checkpointer README](https://raw.githubusercontent.com/langchain-ai/langgraph/main/libs/checkpoint-postgres/README.md) 和 [Psycopg pipeline 文档](https://www.psycopg.org/psycopg3/docs/advanced/pipeline.html)。

### 3.5 健康、身份和时间契约的当前缺口

- Python `main.py` 在 FastAPI 绑定前执行会话表初始化；PostgreSQL 不可用会令整个 Sidecar
  启动失败，当前并非方案所描述的“进程存活、Agent 单独未就绪”。
- `api/security.py` 的保护前缀历史上曾只有 `/api/cognition`；当前已覆盖 `/internal/**`，
  并增加独立主体上下文签名。内部 token 只证明 Java 服务，Python 对会话路由按签名的
  userId、scope、时钟和有效期校验，body/query 中同名字段不再作为生产身份来源。
- `CognitionController` 构造 Why 触发事件时，缺失 `triggerTime` 曾会用当前时间填补；这会
  把未知历史时间伪装成当前事实。该问题已改为直接拒绝并补充回归测试。

这些是源码可达的实现缺口，不是已经发生的数据泄露或生产事故；实施方案已增加对应的启动、
鉴权和时间验收门槛。

### 3.6 非 API 的版本标记仍会污染长期契约

此前源码中的 `signal-feature-preprocess-v2`、`signal_model_v2`、`enhanced-v2` 以及阶段性
`@since 2.x` 标签已从当前有效实现和告警 metadata 清除；规则示例改用日期语义，风险默认配置
不再带阶段后缀。历史迁移和回放数据仍按不可变 legacy metadata 原样保留，不能通过全局替换破坏
历史解释。后续 CI 应继续对新增非允许位置的 `v[0-9]+`/`V[0-9]+` 做静态检查，允许项仅限
指标名、表名、迁移文件名和既有外部 API/协议路径。

### 3.7 确定性模板也存在语义伪装

`TemplateNarrative` 虽然不调用 LLM，但仍把节点 `relevanceScore` 直接填入 Why 的
`Driver.confidence`，并在没有回标 outcome 时把 `postOutcomePct` 写成 `0.0`。这不是网络或
模型故障，而是字段语义被错误复用：相关性分数不等于置信度，缺失收益也不等于零收益。
因此“无 LLM 可提供确定性结果”必须建立在真实字段契约上；迁移后的 facts-only 响应应使用
`null`/`UNAVAILABLE`/`INSUFFICIENT_EVIDENCE`，并明确区分 relevance、confidence 和 outcome，
而不是仅删除 Python Mock。

### 3.8 固定输入契约仍需业务不变量

Java `CepRuleCompiler.compileWithLocalRegex()` 在没有识别出任何条件时会补造一个
`PRICE_SPIKE > 2.0` 步骤；这会把“无法理解的自然语言”变成一条看似成功的规则。目标无 LLM
路径应返回 `LLM_UNAVAILABLE`/结构化输入提示，只有明确解析出的条件才允许进入 IR。

Java/Python DQ 请求目前只检查各计数非负，未检查各异常计数之和与 `totalCount` 的关系，也未
固定 `eventTime` 的单位；这会让不可能的统计进入模型上下文。迁移契约需定义是否允许同一条数据
命中多个原因，并在允许时提供 `classifiedCount`/互斥规则；否则拒绝超过总量的输入，并统一为
非负 `epochMillis` 或 RFC 3339 时间。

### 3.9 状态图分支、就绪语义和模型门禁

这三项不是额外的框架偏好，而是前述事实在实施时容易被“默认流程”抵消的地方：

- **facts-only 分支**：Gateway 虽然可以阻止 provider 出站，但如果状态图仍先执行 `decide`，就会产生
  无意义的调用记录、预算错误或把空响应当成模型结论。目标图必须显式从 `collect_seed` 分流到
  `facts_assemble → validate → publish`；只有 `llm_assisted` 才允许 decide/draft/repair。
- **就绪与能力分开**：当前 `/ready` 在生产默认把 LLM key 当作硬依赖。对允许 facts-only 的部署，
  这会令有真实事实数据的 Sidecar 被错误摘流；迁移后 `/ready` 检查进程和启用能力的依赖，
  `/capabilities.agent` 单独给出 `LLM_NOT_CONFIGURED`，只有显式的 LLM-required 策略才改变 readiness。
  同时，当前 lifespan 在服务可处理请求前执行会话初始化；要实现 PG 故障仍可探测存活，必须先绑定、
  将迁移移出 worker 启动，并让受控后台初始化只更新能力状态，不能用内存队列假装接收持久任务。
- **主体身份**：模型预测和训练调度是 `SYSTEM`/`SERVICE` 主体，不具备浏览器 userId。Java 签名上下文
  需要携带 principalType、可为空的 userId、scope、时间和 requestId；Python 不能从请求体或模型输出
  接受同名身份字段。Java `/api/internal/**` 已有 token 拦截器，新增 Python `/internal/**` 必须保持同等
  fail-closed，并做轮换回归。
- **模型质量**：当前训练器的 accuracy/分类报告可以作为诊断，不足以作为发布门禁。新工件至少要记录
  时间块 bootstrap 置信区间、已批准 baseline 对照、Brier/校准、覆盖率和 HOLD 比例；若结果会影响
  BUY/SELL 采用，必须再有固定费用口径下的净收益、回撤和 buy-and-hold 对照，否则只能显示方向分数，
  不能宣称模型已具备交易价值。
- **active 指针**：当前 `resolveActiveRecord` 对非空但未知的 selectedModel 最终仍返回 baseline，
  可能掩盖 MySQL 注册表与工件不一致。迁移后只有空指针按部署策略选择 baseline；未知、未批准或摘要不匹配
  必须返回不可用并报警，不能静默替换模型身份。

## 4. 不成立或不能扩大的说法

- 当前不是“完全没有 Agent”，而是手写有限工具循环；不是安装了 ReAct 框架。
- 当前不是“没有持久化、超时、预算、租约或分布式调度”；已有保护应保留并补齐中间检查点。
- 当前不是“用了 ONNX 就等于用了深度学习”；默认产物甚至没有训练样本。
- 当前不能证明真实 LLM 生成质量通过，也不能证明任何模型有预测收益。
- 不把“能够导入框架”“依赖解析通过”“单进程复现”写成生产验收。
- 没有查看生产环境或正在运行的模型工件，不能用仓库默认产物推断所有部署的模型身份。

## 5. 验证范围与资源

开始检查时系统约 15.2 GiB 可见内存、2.44 GiB 可用；已有其他工作负载。本轮未启动任何容器、未停止无关工作负载、未启动前后端服务、未调用外部 LLM、未重新训练或覆盖模型。

只新增评审与实施文档；临时验证环境及 SQLite 数据库位于系统临时目录。正式代码、模型二进制、测试文件和 `document/其他` 保持不变。

本轮完成的是**问题真实性复核、ONNX 数值验证、Agent 框架机制验证和最终方案决策**。真实 PostgreSQL 故障恢复、真实 LLM 评估、迁移后的端到端性能和多机器部署验收属于实施门槛，仍未完成。

## 6. 本轮实现复核（2026-08-29）

本节覆盖 2026-08-29 继续落地后的源码与自动化测试复核，若与上文实施前的描述冲突，以本节为准。

### 6.1 已修复的真实问题

| 问题 | 修复 | 验证 |
| --- | --- | --- |
| 检查点迁移入口被错误嵌套在租约校验函数后，脚本调用 `manager.setup()` 会直接抛出 `AttributeError` | 将 `AgentCheckpointManager.setup()` 移回类本身；Windows 启动脚本使用 SelectorEventLoop 兼容 psycopg 异步连接 | `tests/test_agent_checkpoint.py` 定向测试 4 passed；Ruff 通过 |
| bootstrap/unknown 模型工件可被当作在线模型加载 | `LinearArtifactStore` 强制校验 `source`、`promotionEligible=true` 和完整 metadata；训练导出默认为 TRAINED/不可晋升 | `tests/test_model_inference.py` 覆盖拒绝 bootstrap 工件；严格工件校验通过 |
| Java→Python 预测响应的 `decisionScore` 可能与原始分数不一致却被接受 | Java 校验定点 6 位及 HALF_UP 结果一致，否则返回不可用 | `ModelPredictionClientTest` 定向 Maven 测试通过 |
| facts-only 健康状态错误依赖会话存储 | `/capabilities.factsOnly` 独立表示确定性事实能力；会话存储单独报告 | 健康路由源码与现有测试复核 |
| 确定性模板把缺失的历史 outcome 写成 0.0；前端把缺失值渲染为 0% | Java/Python 契约改为 `postOutcomePct=null` + `outcomeStatus`；前端未成熟时显示“待结算/不可用”，成熟值按比例转百分比 | Python/Java 契约编译检查；前端 Prettier 检查 |
| Java 网关把 body/query 中的 userId 直接交给 Python，无法证明终端主体 | 增加独立签名的 `X-Cognition-Principal` 上下文，生产配置要求独立密钥；Python 按 scope、时钟、有效期和轮换密钥 fail-closed，仅采信签名 userId | Java 客户端 HMAC 信封测试；Python middleware 401/503/篡改回归测试 |

上文 3.7 关于“模板默认写入 0.0”的描述是实施前事实，已由本节修复项替代；当前不得再将缺失收益解释为零收益。

### 6.2 仍然真实存在的发布门槛

以下项目不是本地单测可以替代的工作，也没有在本轮被标记为完成：

- 主体签名上下文的源码与隔离测试已落地；仍需在真实部署中验证 active/rotation 轮换、跨时钟偏差和密钥注入策略，不能把本地 HMAC 测试当作生产密钥验收。
- 受控批准知识目录和 `search_knowledge` 工具已完成离线实现，结果明确标记为知识而非市场证据；长期用户记忆写入/删除、数据库权限和 cutoff 端到端能力仍未实现，当前不能把知识目录当作持久记忆。
- 真实 PostgreSQL checkpointer 的 schema、事务原子性、租约 fencing、崩溃恢复和多 worker 接管尚未验收。
- Agent 目前只有无状态 `/run` 与会话 `/chat`/`chat/stream`；尚无面向持久 run 的查询、events 游标和 cancel API，SSE 事件也未形成可重放日志。StateGraph 本身不提供这些产品语义。
- 训练 worker、工件两阶段注册/审批、7 天影子样本和真实模型质量门禁仍依赖部署 profile 与真实数据。
- 真实 LLM provider、ClickHouse/Flink 数据连续性、Docker 镜像网络和多机部署均未在当前 Windows 资源环境中证明。
- 工具输出模型和统一 `ToolResult` 尚未覆盖全部工具；现有实现不能宣称所有工具均已完成输出契约治理。

因此当前结论是：本地可验证的阻断缺陷已继续收敛，但 AI 升级方案仍处于“源码与隔离测试可推进、外部依赖验收未完成”，不能写成生产发布完成。

### 6.3 2026-08-29 追加实现复核

| 范围 | 当前事实 | 证据 |
| --- | --- | --- |
| 受控知识检索 | 新增批准目录、内容摘要校验、scope/有效期/cutoff 过滤和 `search_knowledge` 工具；结果不进入项目事实证据计数 | `crypto-cognition-py/tests/test_knowledge_catalog.py`、`test_tools_and_registry.py`；Ruff 与定向 pytest 通过 |
| 工具输出边界 | 未完全描述字段的对象型工具显式声明 `additionalProperties=true`，避免通用输出校验把合法结果误判为非法；严格工具仍保留字段级 schema | Sidecar 工具注册回归与全量 pytest 通过 |
| Agent 工具作用域 | StateGraph 初始化按查询域筛选工具，最多暴露 8 个定义；运维、历史和知识查询分别收敛到允许集合，并移除不相关高成本工具 | `agent/orchestrator.py`、`agent/state_graph.py`；`test_agent_orchestrator.py` 与 Sidecar 全量 pytest 通过 |

### 6.4 2026-08-29 最终门禁补充

- 发现并修正工具输出契约的真实缺陷：K 线返回的 `count`、盘口返回的审计和流动性字段此前会被输出校验器误判为未知字段；现在两者均声明完整必填/可选字段，动态流动性对象只在边界内允许扩展，并由注册中心真实 dispatch 回归覆盖。
- 所有默认工具的输入 Schema 现在显式拒绝未知字段；带用户主体的 chat/stream 路由要求签名主体类型为 `USER`，且签名 `requestId` 必须与请求体一致；主体头部设有长度上限，防止未受控解析输入。
- 模型门控在 `PROMOTE_CANARY`/`KEEP_CURRENT` 前核验候选工件摘要和已知模型名；无可用或未知工件时固定保持基线并记录阻断原因，不能仅凭 outcome scorecard 宣称已切换。
- Agent 初始化现在按查询语义只向模型暴露相关工具，集合上限为 8；这降低了工具误选和提示上下文膨胀风险，但不替代逐工具输出模型与真实 provider 能力验收。
- Sidecar 已提交 `uv.lock`，CI 与 Docker 均使用 `uv sync --frozen`；`mvn -q clean install` 退出码为 0，Sidecar 静态检查及定向回归通过，root governance 定向 60 项通过。真实 PostgreSQL、LLM、ClickHouse/Flink、Docker 和多副本仍维持 `RUNTIME_PENDING`。
