# 当前工作树 R1–R10 核验与补充审查

> 审查日期：2026-08-31  
> 目标：重新核验 `docs/reviews/2026-08-30-deep-code-review-findings.md` 中 R1–R10 对应的风险，不把静态检查、单元测试或历史记录误写成真实运行结论。  
> 结论原则：只有能由当前工作树源码、契约测试或可重复命令直接证明的内容才标记为已修复；需要 Kafka/Redis/ClickHouse/PostgreSQL/Flink 真实实例的内容保持未验证。

## 1. 审查范围与证据等级

本次使用的是当前工作树，而不是 2026-08-30 的提交快照。读取了 R1–R10 直接涉及的 Java、Python、前端、Compose、Windows 启动脚本和契约测试，并针对本轮改动重新执行了：

| 检查 | 结果 | 证据边界 |
|---|---|---|
| `mvn -q clean test` | 退出码 0；252 份 Surefire 报告、1469 个测试，0 failure、0 error、0 skipped | Java 单元/集成测试；外部中间件由测试替身或 Mock 提供，不等于真实部署验收；清理构建产物后执行 |
| `mvn -q -pl crypto-collector -am '-Dtest=TradeEventProcessorTest,LakehouseArchiveLifecycleTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` | 退出码 0 | 本轮新增无损入口、同步恢复、湖仓恢复队列测试 |
| `python -m pytest --no-cov -q tests/test_infra_config_contract.py tests/test_p4_production_config_contract.py tests/test_environment_template_contract.py` | 51 passed | 跨文件配置契约；不启动容器 |
| `python -m pytest --no-cov -q crypto-cognition-py/tests` | 300 passed, 12 skipped（收集总数 312） | 1 个在线 LLM、11 个 PostgreSQL 测试因环境条件跳过，不能视为在线验证 |
| `npm run lint:check`、`npm run build` | 通过 | 前端静态检查和构建，不是浏览器端到端验证 |
| `python tools/quality/source_conventions.py --check` | 通过 | 注释语言、命名和架构边界规则通过 |
| `python -m ruff check crypto-cognition-py/src crypto-cognition-py/tests` | 通过（本轮自动修复 8 项） | Python 导入排序与静态规范；不替代运行时测试 |
| `docker compose config --quiet` | 通过 | Compose 插值和语法有效，不代表容器已启动或鉴权链已连通 |
| 受限真实 Redis 探针：`docker compose up -d redis` → 认证 `PING/SET/GET/DEL` → `docker compose stop redis` | 通过；无凭据访问得到 `NOAUTH`，容器健康检查为 `healthy`，认证读写成功；已停止容器 | 仅证明 Redis 单服务认证、健康检查和基础读写；未启动 Kafka、Flink、ClickHouse、PostgreSQL 或业务服务 |

### 对历史审查文档本身的校验

历史文档标题声明“127 条（4/47/60/16）”，但正文可解析出 4 个 `BLK`、48 个 `MAJ`、97 个 `MIN` 和 16 个 `OBS`，合计 165 条。这个算术和正文/覆盖矩阵不一致，因此历史文档只能作为线索，不能当作完整性证明。本报告不继承其“全部已关闭”式结论。

## 2. R1–R10 逐项核验

状态含义：

- **已修复（代码层）**：当前实现已消除原始缺陷，且有针对性测试或静态证据。
- **部分修复/有条件**：原始缺陷已收敛，但仍有明确的策略边界、残余风险或未覆盖运行条件。
- **开放**：当前源码仍保留可触发问题，或缺少必须的可靠性机制。
- **未验证**：只能在真实中间件/部署环境中确认。

| 编号 | 当前证据 | 状态 | 结论 |
|---|---|---|---|
| R1 证据图 provenance 默认误标 | `DataProvenance.UNKNOWN`、`EvidenceNode` 默认 UNKNOWN；`EvidenceGraphBuilder` 对 trigger、盘口、特征、案例、模型和 suspect 显式赋值；非法来源降为 UNKNOWN。 | **已修复（代码层）** | “未声明即 OBSERVED”已不存在。Kline/trade/on-chain 节点当前按“来自交易记录/数仓实际记录”归为 OBSERVED，这是现行枚举语义选择，不是默认值泄漏；若以后引入合成或回填源，必须在源契约中显式声明。 |
| R2 模型预测读 raw 表与 active 表不一致 | `ModelPredictionSourceImpl` 与 `InternalDataController` 均查询 `ads_model_signal_active_1m`，并约束 `ts <= 触发时间`；返回体标记 DERIVED。 | **已修复（代码层）** | 当前两条 Java 链路语义一致。仍需真实 ClickHouse 数据验证 active 表是否由 gate 正确维护。 |
| R3 内部 API 只验证 sidecar token | `InternalApiAuthInterceptor` 对未知路径拒绝；`/alerts` 和 `/alert/{id}` 为 USER scope，要求签名 principal 并查询启用用户/租户/角色；市场、模型、盘口等明确为 SERVICE scope。 | **部分修复/有条件** | token-only 访问用户告警的缺口已修复。SERVICE scope 仍不绑定最终租户，这是当前“服务级只读事实”的设计；若产品要求所有内部数据按租户隔离，当前策略仍不足，需把 scope 改为 USER 或增加租户约束。 |
| R4 TrustScore 缺失 DQ fail-open | `TrustScoreRollingJob` 统计 `missingDqCount`，只有所有样本均有有效分数才发布；空窗口不发布。`DqScorePolicy.fallbackScore` 对 DWD 缺失值给出 0.85/0.65/0.40 的保守分。 | **部分修复/有条件** | 原先缺失值直接恢复 1.0 的问题已消除，但 DWD 会把 null 转成保守 fallback，因此“缺失即完全不可用”的严格 fail-closed 语义并未采用。若业务要求缺失时不更新信任分，应改为保留 unavailable 状态并让下游拒绝发布。 |
| R5 Collector/Flink DQ 评分重复 | `DqScorePolicy` 位于 `crypto-common`；Collector `TradeEventEnricher` 与 Flink `DwdEtlJob` 均委托该策略；对应单测通过。 | **已修复（代码层）** | 阈值和量化逻辑只有一个实现。仍应在发布前确认历史数据重新计算是否需要版本化。 |
| R6 DLQ 无 replay 链路 | `TradeDlqEnvelope` 保存原 topic/key/eventId/失败上下文；`DlqReplayJob` 手动消费 `crypto-trades-dlq`，成功发送原 topic 后再提交 offset，具备 at-least-once 重放。 | **部分修复/开放** | 已不再是“只有裸消息、完全没有 replay”；Kafka 主发送失败还会先同步写本地恢复文件。仍没有持续 replay worker、死信运维界面、毒丸隔离和端到端对账，故不能宣称完整运维闭环。 |
| R7 本地 PostgreSQL `trust`/空密码 | Compose 删除 `POSTGRES_HOST_AUTH_METHOD=trust`，要求 `POSTGRES_PASSWORD`；API Compose 环境、Windows `Start-LocalApiConstrained.ps1`、Sidecar 共用同一密码；契约测试和 `docker compose config --quiet` 通过。 | **已修复（代码/配置层）** | 本轮补出了此前漏掉的真实缺口：API 的 `COGNITION_CASELIB_DATASOURCE_PASSWORD` 曾为空，密码认证开启后会导致案例库认证失败，现已修复。尚未用真实 PostgreSQL 容器完成登录/迁移验证。 |
| R8 合成订单簿与可选能力边界模糊 | `OrderbookSourceImpl` 真实 Redis 快照优先；缺失/过期时返回 `synthetic=true`、`provenance=SYNTHETIC`；前端 Evidence/动态盘口显示来源和警告；depth 默认关闭。 | **部分修复/有条件** | 数据冒充观测事实的风险已通过字段和 UI 标识收敛。真实盘口采集、Redis 新鲜度、前端所有入口仍未做在线联调；产品必须继续明确“未启用/无数据/合成”三种状态。 |
| R9 文档与代码漂移 | Collector、KlineData、前端 README、架构文档已更新；源码规范检查通过。 | **部分修复/有条件** | 直接涉及的过期说明已清理，但历史审计文档、迁移名、模型版本和兼容性测试中的旧词是有意保留的事实，不能用全仓 `rg v2` 判断为 API 漂移。仍需将本报告作为当前状态入口。 |
| R10 真实运行时验证不足 | 本轮仅分阶段启动 Redis：无凭据访问被拒绝，容器健康检查通过，认证读写探针成功，随后已停止；仍未完成 Kafka/ClickHouse/PostgreSQL/Flink checkpoint/restart、真实 HMAC principal、K8s、多时区和在线 LLM 全链路。 | **开放/未验证** | Redis 单服务证据不能外推为全链路通过；仍需在资源受限条件下分阶段启动其余最小依赖并保存日志、数据和回放证据。 |

## 3. 本次新增且可由源码直接证明的问题

### N1（已修复）Compose 与 Windows API 的 PostgreSQL 密码断链

PostgreSQL 已切换为密码认证，但 `crypto-api` 的 `COGNITION_CASELIB_DATASOURCE_PASSWORD` 和 Windows API 启动脚本曾显式为空。这不是文档问题，而是必然导致 API 连接 pgvector 认证失败的配置矛盾。当前已统一从 `POSTGRES_PASSWORD` 注入，并加入 `test_postgres_password_is_shared_by_compose_and_local_api_runtime`。

### N2（已修复，P1）交易入口在压力态丢弃离散成交事实

旧版 `TradeEventProcessor.process` 在有界队列满时执行 `drop_oldest_and_keep_latest` 或 `drop_latest`，压力态 hot-key 还会按窗口和最小间隔直接 throttle；原测试曾明确断言 3 条交易只归档 1、3 两条。对 K 线成交量、CVD、巨鲸检测等不可覆盖的离散事实，这确实是数据丢失。

当前入口已改为有界队列上的阻塞背压：队列满时生产者等待 worker 消费，不再执行丢最旧、丢最新或热点限流；测试已改为验证 1、2、3 三条交易全部归档并发送。`load-shedding` 仍可在持续压力下减少订阅范围，这是连接器级容量策略，必须在运行手册和 UI 中明确其可能造成的时间段缺口；Release Gate 对历史或当前 `droppedEvents > 0` 继续以 `ingress_dropped_events` 阻断。

### N3（已修复，P1）Kafka 失败与 DLQ 失败仍没有持久化原子性

旧版主消息发送失败后才异步发送 DLQ；两次发送之间无事务或本地持久化屏障。当前失败回调先通过 `LakehouseArchiveService.persistDurableRecovery` 同步写入 `lakehouse/dlq/**/collector-recovery.jsonl`，调用返回前已完成文件追加，再尝试 Kafka DLQ；`DlqReplayJob` 继续负责已进入 Kafka DLQ 的消息重放。该方案把 broker 不可用和进程退出窗口收敛为本地磁盘故障，生产环境仍需监控恢复目录容量并演练恢复。

### N4（已修复）Binance 区域端点污染来源身份

采集配置、Compose 和 K8s 中的 `binance.us` 端点已移除/拒绝，统一使用全球端点；`DepthCollectorService` 对区域端点显式拒绝，测试覆盖。ExchangeInfo 同步中的区域备用端点是独立的符号同步逻辑，不能与交易 WebSocket 来源混同。

### N5（策略残余）DQ fallback 与严格可用性语义需要产品确认

当前 fallback 分数是保守的，不是满信任；但它仍会使 TrustScore 具备发布条件。需要在数据契约中明确：缺少 DQ 是“可估算质量”还是“质量未知不可发布”。这是语义决策，不应继续靠默认值猜测。

### N6（已修复）Release Gate 错误地把已丢弃事件视为压力保护

`ReleaseGateService` 的旧条件只有在压力态且没有其他保护、同时 `droppedEvents == 0` 时才加入 `pressure_without_guard`。因此一旦采集器已经丢弃事件，门禁反而可能放行，掩盖交易事实缺口。当前实现对任意 `droppedEvents > 0` 都记录 `ingress_dropped_events=<count>` 并判定采集入口未就绪，`ReleaseGateServiceTest` 已覆盖该回归场景。

### N7（已处理，P2）“coalesced” 指标没有对应实现

`TradeEventProcessor` 曾暴露 `coalescedEventCount` 和每个热点 key 的 `coalesced` 字段，但代码没有任何事件合并逻辑，也没有递增该计数器；这会让监控误以为存在合并。当前已移除热点 throttle/drop 实现，入口改为无损背压；配置注释改为“只用于状态诊断”，兼容字段明确固定为 0。后续 API 契约大版本可删除这两个历史字段。

### N8（已修复，P1）Agent 证据门禁只校验“有数据”，不校验问题所需数据面

修复前，`_project_evidence_count` 只要找到任意 symbol 一致的项目工具结果就会让 `final_answer` 通过；例如“当前资金费率是多少”可以仅凭 K 线结果被判定为已接地。现在对资金费率、盘口、链上、模型、特征、告警、套利、DQ 和历史案例等明确数据面建立查询意图约束：最终回答必须包含对应工具组的成功证据；降级取证也优先调用匹配工具。随后又补上了多意图查询的组合缺口：同时询问“资金费率和数据质量”或“模型预测和数据质量”时，工具白名单与降级采集会合并所有必需工具，并优先保留门禁所需 schema。该约束是确定性关键词规则，未覆盖的新业务术语仍需在新增工具时补充映射。

### N9（已修复，P2）湖仓恢复 payload 使用 `Map.of` 可能在空 DWD 快照时丢失整条恢复记录

`LakehouseArchiveService` 的 DWD JSON 序列化失败时会留下 `dwdJson=null`。旧的恢复代码用 `Map.of("raw", ..., "dwd", null)` 构造 payload，Java 会在进入 `LakehouseDlqWriter` 前直接抛出 `NullPointerException`，连 raw 快照也无法进入恢复队列。当前改为允许空值的 `LinkedHashMap`，并增加回归测试验证 raw 快照仍能写入 JSONL 恢复文件；恢复 writer 同时拒绝真正的空 payload，避免产生无效 `payload:null`。

### N10（策略残余，P2）DecisionJournal/反馈/运维诊断是有界异步 best-effort，失败会丢审计记录

`DecisionJournalService`、`FeedbackLogger` 和 `OpsCopilotService` 共享 2–4 线程、256 容量的有界执行器；数据库异常或 `RejectedExecutionException` 只记录日志，不进入持久化 outbox，也没有重试/补偿。代码注释明确其“不影响主交易流程”定位，因此这不是未经确认的交易正确性 bug；但如果决策日志属于合规审计或训练数据来源，则当前实现不能保证完整性，必须改为事务 outbox/Kafka/WAL，并对丢弃计数做可观测告警。

### N11（条件开放，P2）湖仓 ODS/DWD 双写失败恢复可能产生重复 ODS 行

`LakehouseArchiveService.runLoop` 先写 ODS，再写 DWD；若 ODS 已成功、DWD 写入或 flush 失败，异常处理会把 raw+dwd 整体放入恢复队列。人工重放时 ODS 可能再次追加同一条记录。当前文件归档没有 per-event 幂等键或 replay 去重协议；若该归档仅作审计快照可接受重复，但若下游把 ODS 当精确计数源，需要为恢复记录增加 eventId/side 状态并在重放端幂等处理。

### N12（已修复，P2）Python 规范门禁与实际 Ruff 配置不一致

自定义 `source_conventions` 检查通过并不能覆盖导入排序、注解写法等 Ruff 规则；本轮实际执行 Ruff 发现 8 项可自动修复问题，已按 `pyproject.toml` 配置修复并复跑通过。后续 CI 应保留该命令，避免只运行较窄的自定义脚本。

### N13（已修复，P2）延迟指标把平滑值和固定常数标成 P95

旧版 Collector 在每条交易上用 `sourceToFused + 900ms` 写入 `source_to_alert:p95`，同时用指数平滑值冒充 `source_to_fused:p95`。这两者都不是分位数观测，面板会把经验常数误读为真实链路延迟。当前由 `FusionPriceEngine` 在真正读取报价并生成融合结果的边界，基于最终参与融合的来源 `eventTime` 写入固定容量滚动 Source→Fused P95；同一来源快照的 `eventTime` 只计一次，指标设置 2 分钟 TTL，避免重复采样和停流后展示陈旧值。Source→Alert 改由 API 消费真实告警时记录最近 512 条触发到消费样本，没有样本明确返回 `null` 并附带作用域。Collector 和 API 均有针对性测试，旧的固定常数写入已删除。

### N14（已修复，P2）兼容 LLM provider 缺少 usage 时按零 token 结算

部分 OpenAI-compatible provider 合法返回 `usage=null`。旧客户端把这种响应的输入、输出 token 都设为 0，网关随后把预算预留全部释放，成本审计也显示为免费。当前客户端在 usage 缺失时按完整 messages 与响应文本/工具调用做保守 UTF-8 字节估算，并记录告警；provider 正常返回 usage 时仍使用其原始计数。新增单测验证缺失 usage 不会产生零计费。

### N15（策略残余，P1）JWT 撤销检查在 Redis 故障时 fail-open

`JwtRevocationService.isRevoked` 在黑名单查询异常时返回 `false`，因此已撤销 token 可能在 Redis 故障窗口内继续访问；代码同时记录 `jwt.revocation.check.failures` 并告警。这是可被真实触发的安全降级，不是测试假象。当前选择是优先保持用户主链路可用；若生产安全要求“撤销立即生效”，必须改为 fail-closed 或引入独立高可用撤销存储，并同步更新登录/登出体验和演练方案，不能仅删除日志。

### N16（已修复，P1）生产调度器 Redis 故障时默认退回单机锁

基础配置曾让 `RedisScheduledJobCoordinator` 在任何环境默认本地降级，多实例 Redis 故障时会同时执行同一逻辑任务。当前 `application-prod.yml` 明确将 `fallback-local-on-error` 默认设为 `false`，开发环境仍保留本地联调能力；生产若显式通过环境变量重新开启，必须由部署评审承担重复执行风险。配置契约测试已覆盖该默认值。

### N17（策略残余，P2）GENERAL 限流在 Redis 故障时跨实例退回本地计数

`RateLimitInterceptor` 仅对 AUTH/HEAVY 在 `fail-closed-on-redis-error=true` 时拒绝，GENERAL 始终使用进程内计数器。单实例可用性较好，但多 Pod 下每个实例都可放行一份额度，Redis 故障期间总请求量可能超过设计上限。当前属于有意的可用性取舍；若 GENERAL 端点也承载高成本或防滥用职责，应把它纳入 fail-closed，或部署独立网关限流，并增加跨实例故障演练。

## 4. 仍不能声称已完成的事项

- 仅有 Redis 单服务真实证据（认证、健康、基础读写）；仍不能声称端到端采集、Flink checkpoint/restart、ClickHouse/PostgreSQL 认证和数据落库无问题。
- 没有在线 LLM key 的真实调用证据；Python 模板降级路径可在无 key 时工作，但不等同于模型链路可用。
- 没有 K8s、多机器 leader fencing、真实 HMAC principal 跨进程验证证据。
- 没有证明 SERVICE scope 满足未来租户隔离要求；这取决于产品安全边界。
- JWT 撤销和 GENERAL 限流的 Redis 故障降级仍是明确的安全策略窗口，尚未完成生产级策略确认与故障演练。
- 连接器级 load-shedding 在持续压力下仍可能减少订阅范围；这属于明确的容量降级策略，尚未由本地真实交易流压测验证其缺口边界。

## 5. 后续优先级

| 优先级 | 事项 | 关闭条件 |
|---|---|---|
| P0 | 按资源上限启动最小 Compose 集合并做真实链路探针 | Kafka→Collector→Flink→Redis/ClickHouse/PostgreSQL 的日志、健康检查、样例数据和停止清理记录齐全 |
| P1 | 演练交易事实恢复与容量降级 | 入口已采用阻塞背压、Kafka 失败已落本地恢复文件；仍需真实 Kafka/连接器压测并演练 load-shedding 时间段的缺口告警与恢复 |
| P1 | 校验主 Kafka 失败的持久化屏障 | 本地同步恢复写已覆盖代码路径；仍需真实磁盘故障、重启和恢复演练证明 at-least-once，对账可发现缺口 |
| P1 | 确认 DQ 缺失策略 | 数据契约、TrustScore 发布条件、UI 标签三者一致 |
| P2 | 明确 SERVICE/USER scope 与租户模型 | 安全评审确认服务级数据是否允许跨租户；否则全部改为带 principal/tenant 的访问 |
| P2 | 完成盘口和前端来源状态联调 | 实时、过期、未启用、合成四种状态均可操作验证并有截图/日志 |
| P2 | 将 Ruff 纳入 CI 规范门禁 | CI 执行与本地相同的 `ruff check`，并禁止新增 I/F/B/UP/N/ASYNC 违规 |

本报告的当前总判断是：R1、R2、R5、R7、Binance 端点、N2、N3、N6、N8、N9、N12、N13、N14、N16 已在代码/配置层完成；R3、R4、R6、R8、R9 仍有明确条件或残余；R10 真实中间件验证仍开放，N7 已降为兼容字段清理项，N10/N11/N15/N17 取决于审计完整性、湖仓重放语义和安全降级策略。任何“所有问题已解决”的表述仍与当前运行证据边界不符。
