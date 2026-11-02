# 后端深度审查与待办（backend-audit）

> 目的：在前端 Vue3 → React19+TS 重建完成之前，把后端（Java + Python + SDK）的缺失能力、设计问题与全部待办一次性记录清楚，作为“前端迁移收口后进入后端实现阶段”的输入。
>
> 审查基线：`HEAD = 62eacc51`（B4-04 回测提交）+ 工作区未提交的 B4-05 模拟盘文件。审查方式为**只读**：本目录之外未修改任何代码或配置。

## 1. 结论速览（先看这里）

1. **项目当前阶段 = 前端重建中期**：B0–B4-04 已完成，B4-05（模拟盘）进行中，B5（质量隔离台/交易对/存储治理/数据血缘）与 B6（收口、契约 139/139、docker 联调）未开始。AGENTS.md 规定“重建期间不修改后端接口，后端需求单独记录”——本目录就是这份记录。详见 [01](01-项目阶段与前端迁移现状.md)。
2. **“前端调用不存在的脚本”不是后端缺接口**：重建前端声明的 81 个端点全部能在 Java 194 个映射中找到；真正失效的是仍指向 Vue 时代的 CI/门禁/仓库测试（`npm run lint:check`、`test:e2e:core`、读取 `.vue` 文件的 pytest 等）。CI 前端 job 目前必失败。详见 [06](06-工具链与CI失效项.md)。
3. **已确认会导致 500 的后端缺陷**：`CepRuleDryRunService` 与 `CounterfactualReplayService` 对 ClickHouse 直接绑定 `Timestamp`（其余仓储统一用 `toDateTime(?)`）。前端 B3 已登记 CEP 试运行 500。
4. **数据“假值”问题**：后验接口 `syntheticExposure` 写死 0、无样本时命中率/覆盖率返回 0、ClickHouse 写入时间缺失时填“当前时间”、回测权益曲线为空时初始资金回落 10000 —— 都会让前端把“无数据”展示成“有数据”。
5. **模拟盘/回测能力缺口**（阻塞 B4-05 体验）：无账户列表/停止/删除接口；模拟盘引擎本身不计算策略信号（信号由请求体带入，缺省即 HOLD）；回测同步执行、无任务化，大区间超时 500；最近运行列表吞异常返回空。
6. **认知层“双实现”**：Java `crypto-cognition` 与 Python sidecar 在模板叙事、引用校验、证据采集三处重复；CEP 规则可由 Python 编译、却只由 Java 试运行；Java 模块名为“库”，实际依赖 web/jdbc/redis/mail/ClickHouse/PostgreSQL 并带定时任务。详见 [04](04-宏观架构问题.md)。
7. **SDK 无仓库内使用方**：`crypto-cognition-sdk` 只是 Java 公共认知 API 的第四份契约拷贝；它是若干“前端未使用端点”的唯一消费者，SDK 去留直接决定这些端点去留。
8. **Python 侧存在桩接口/无调用方接口**：`/internal/models/training-jobs` 为桩（POST 返回未调度、GET 恒 404），`/api/cognition/agent/run`、`/agent/tools` 在 Java 中无调用方。
9. **API 层结构性问题**：194 个映射分布在 29 个控制器，同一前缀被多个控制器分摊；67 处返回 `Map<String,Object>`；`CognitionController` 注入 16 个依赖；`GET /why/{alertId}` 有同步写库副作用。
10. **代码卫生**：生产代码 142 个文件中有 447 处 `catch (Exception|Throwable|RuntimeException)`；默认初始资金 `10000` 在 8 处重复；调度守护窗口默认值与 `application.yml` 两份清单不一致；Kafka 主题名在 `crypto-common` 与 collector 双源定义。

## 2. 文件索引

| 文件 | 内容 | 对应原始报告章节 |
|---|---|---|
| [01-项目阶段与前端迁移现状.md](01-项目阶段与前端迁移现状.md) | 阶段判定、迁移规则、端点迁移进度、“不存在的脚本”真相 | 项目成熟度/阶段 |
| [02-系统架构与知识地图.md](02-系统架构与知识地图.md) | 一句话定位、30 秒介绍、场景、技术栈、模块地图表、Mermaid 架构/数据流/时序图、核心流程、数据模型、启动、接口、配置、异常、阅读顺序、上手路线、知识地图 | 第 1–12、16–17、19 节 |
| [03-前端驱动的后端需求清单.md](03-前端驱动的后端需求清单.md) | 前端各批次登记的【后端需求】逐条复核；60 个未迁移端点；40 个无前端调用端点的去留建议 | 接口/待办 |
| [04-宏观架构问题.md](04-宏观架构问题.md) | Java↔Python 认知边界、SDK 必要性、API 分层、回测/模拟盘架构、实时推送、数据链路、配置双源、模型治理、文档蔓延 | 风险（宏观） |
| [05-代码级问题清单.md](05-代码级问题清单.md) | 逐条：位置 / 代码依据 / 影响 / 严重度 / 是否优先 | 风险（细节） |
| [06-工具链与CI失效项.md](06-工具链与CI失效项.md) | 仍指向 Vue 时代的 CI、门禁脚本、仓库级测试、文档 | 启动/质量门禁 |
| [07-待办总表.md](07-待办总表.md) | 全部待办：编号、优先级、执行时机（与前端批次的依赖）、验收标准 | 待办 |
| [08-待确认问题.md](08-待确认问题.md) | 需要项目负责人拍板或需运行环境验证的问题 | 第 18 节 |

## 3. 标注约定

- 【事实】：本次直接读到代码/配置/脚本，给出了 `文件:行号`。
- 【推断】：基于代码结构、命名或多处证据推出，未运行验证。
- 【未知】：仓库内无法确认，需运行环境或负责人确认（集中在 [08](08-待确认问题.md)）。
- 【文档来源·未复核】：来自 `docs/frontend-rebuild/**` 的前端登记，本次未在后端代码中逐行复核。
- 严重度：**P0** 阻断（CI 必失败、接口 500、错误数据直接展示）；**P1** 高（错误口径、审计/安全缺口、阻塞某个前端批次）；**P2** 中（一致性、可维护性、体验）；**P3** 低（清理、命名、文档）。

## 4. 审查覆盖度声明（重要）

**全量机器扫描（结论可信）**
- Java 全部 `@*Mapping`（194 个，29 个控制器）↔ Vue 基线 139 个端点 ↔ 重建前端已声明 81 个端点的三方对账。
- STOMP 发布主题（`convertAndSend*`）与前后端订阅白名单。
- 生产代码宽泛 `catch`、`@Deprecated`/`TODO`/`FIXME`、`Map<String,Object>` 返回值、`main` 入口、ClickHouse 时间绑定写法、魔法数 `10000`。
- `git ls-files` 顶层分布与构建产物是否被跟踪（结论：`target/`、`.venv/`、`effective-pom.xml`、日志等**均未被跟踪**，只是本地杂物）。

**片段精读（给出行号的部分）**
- `CognitionRouteOwnership`、`CognitionController`（构造器与路由部分）、`WhyEngineService`、`CepRuleDryRunService:100-144`、`CounterfactualReplayService:110-144`、`AnalysisAdvancedController:425-455,665-692`、`DataFlowMonitorService:190-227`、`PaperTradingEngine`、`PaperTradingRealtimeFeedSource:40-132`、`PaperTradingController`、`BacktestRunController:85-206`、`BacktestRunPersistenceService:148-188`、`BacktestRunStore`、`BacktestParams`、`WebSocketPushService:60-169`、`WebSocketConfig:160-220`、`InternalApiAuthInterceptor`、`SecurityConfig:62-68`、SDK `resources/chat.py`/`contracts.py`、Python `api/routes/models.py` 与 `agent/` 模块结构、`crypto-cognition/pom.xml`。

**未逐行阅读（结论仅到结构层，需后续补审）**
- Flink 11 个作业内部算子逻辑与状态/水位线设计；collector 采集、融合价格（`FusionPriceEngine`）、领导者选举实现。
- 超大类主体：`DqIncidentMonitorService`(1345 行)、`AnalysisService`(1303)、`ReleaseGateService`(1059)、`AlertServiceImpl`(1035)、`MarketDataServiceImpl`(1020) 等（行数引自 `docs/architecture/AUDIT_2026-10-23.md`）。
- Python `orchestrator.py`(≥782 行)、`state_graph.py`(≥542)、`session_store.py`(≥1093) 的业务主体；LLM 网关与预算实现。
- 数据库迁移脚本/表结构、`deploy/` 下 k8s 与 compose 细节、前端源码（只看了 `shared/lib/realtime/topics.ts`、`domains/market/api/endpoints.ts` 与重建文档）。

## 5. 与既有文档的关系

- `docs/architecture/AUDIT_2026-10-23.md`（R1–R15、模块矩阵、超 500 行类清单）是最近一次全量审计。本目录**不重复**其内容，只做：①复核仍成立的条目并补行号；②补充其未覆盖的“前端重建视角”和“认知边界/SDK”深挖；③把结论落成可执行待办。
- 根目录 `PROJECT_ARCHITECTURE_ANALYSIS.md`（2026-09-10）与 `Readme.md` 仍把前端写成 Vue3，已过时（见 [06](06-工具链与CI失效项.md) T-08）。
- `docs/reviews/` 下已有 10+ 份历史审查；其中 SDK 的 `sessionId: null`、`post_outcome_pct` 默认 0.0 等问题本次复核**已修复**，不再列入待办。
