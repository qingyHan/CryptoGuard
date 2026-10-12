# 前端与真实运行链路复核（2026-09-03）

## 范围与判定原则

本轮优先处理用户提出的血缘、分析布局、行情更新、统一智能研判入口、套利卡片及存储治理问题，再追查真实运行中出现的故障。审查覆盖这些页面及其 Java、Python、数据库依赖；不是整个仓库逐行审查，也不承诺系统不存在其他问题。保留进入本轮前的工作树修改，不把全部差异归为本轮成果。

当前环境为 Windows、Docker Desktop / WSL2（VM 约 4.8 GiB）、主机约 16 GiB。前端只运行容器版本，Python 只运行 Windows sidecar。避免同时运行全量容器和高并发构建测试。

**核心链路已恢复，整体验收仍未全部完成。** 13:38 起按资源余量分阶段启动了最新 API、最新 Collector、Kafka 和单 TaskManager 的 Flink 核心作业；随后又以 Docker 方式启动最新 Python cognition sidecar 参与真实验收。Prometheus 只做短时试运行，随后因主机内存压力暂停，Grafana 未启动。不能把此前的发布拒绝或 API 未启动继续描述为当前状态，也不能把短时运行通过等同于全部功能长期稳定。最终状态以文末验收矩阵为准。

## 已证实问题与修复

| 问题 | 根因与处理 | 验证方式 |
| --- | --- | --- |
| 行情变化而顶部等待或显示旧时间 | 价格订阅没有发出全局 `priceUpdate` 事件；顶部缺少独立价格来源。补上事件及选中交易对订阅、3 秒 HTTP 兜底；区分服务端快照时间与浏览器收到时间 | 初版浏览器显示 0–1 秒，但后续发现后端时间替换问题，不能以此证明真实新鲜度；见下项 |
| 读取旧报价却显示刚更新 | `MarketDataServiceImpl` 的融合、逐源及列表读取用当前时间覆盖快照时间；控制器及降级快照也把缺失时间替换为当前时间 | 已保留融合时间/交易所事件时间/历史 K 线收盘时间；裸价格或损坏时间为未知。测试先复现 4 个错误时间断言，再修复通过；未修改运行库数据来制造通过 |
| 融合器重算旧报价仍可能制造“实时”观感 | `FusionPriceEngine` 每次调度都生成新的快照时间，即使输入事件未变化；此前只修正 API 读取时间，尚未闭环源数据年龄 | Redis 融合状态和推送都携带 `sourceEventTimes`（来源→Unix 毫秒）；API 保留并按所选来源过滤。顶部按参与来源最早事件计算年龄，时间缺失显示未知，超前超过 5 秒提示时钟异常；不再用快照生成时间代替源年龄 |
| 行情工具栏和入口不一致 | 删除独立实时/暂停/倒计时栏；全局添加更新按钮；预警入口复用 `CopilotLaunchButton`，统一“智能研判” | 页面交互、入口测试 |
| 行情快照倒退、比较面板新旧混用 | 后端融合价、来源及时间改为单次快照读取；前端从该快照计算价差，取消并行读取另一份价差快照。HTTP 与 WebSocket 都阻止旧值覆盖新值，通用短窗口涨幅不再冒充 `change24h` | 控制器验证只调用一次融合快照接口；前端乱序、无时间和跨窗口回归通过 |
| 行情总成交量单位错误、上涨数量虚增 | BTC、ETH 等基础币种的成交数量不能直接求和，删除该汇总及无用参数；上涨/下跌仅计入有限且严格为正/负的涨幅 | 最后补充的行情与摘要组件 8 项测试通过；平盘与未知均不计为上涨 |
| 24h 涨幅使用 5 分钟基准 | 行情列表、24h 明细、币种目录及统计优先读取 5 分钟前价格，覆盖了 24h 窗口开盘价 | 统一使用 canonical 24h 统计的 `open_24h`，删除额外 5 分钟基准查询；通用实时价格接口的短窗口语义独立保留，不再串入日涨幅 |
| 后端汇总成交额与平均涨幅不可靠 | 汇总基础币成交数量且均值用全部配置币种作分母，把缺失数据算作零变化 | 汇总实际 `quote_volume_24h` 并返回 `volumeQuoteCurrency`；币种不一致或采样不完整时总额为 null；均值只计有效涨幅样本 |
| 行情卡片估算成交额、伪历史曲线与单位误标 | 用数量乘最新价冒充历史成交额；把 open/high/low/last 按人为顺序连成曲线；所有交易对价格前加美元符号 | 使用接口实际成交额及交易对计价币；移除非时间序列的曲线与相关样条代码，保留真实 K 线图；未知涨幅显示 `--`，平盘使用中性色 |
| 离开行情页后重新创建定时器 | 异步 mounted 流程未在 await 后检查卸载状态 | 增加 disposed 检查并使请求代次失效 |
| 分析布局不一致 | pipeline 独占一行；DQ 与风控同排拉伸；报告与共振堆叠、右侧情绪；指标卡片统一最小高度 | 浏览器 DOM 测量：四个指标卡片均 228px、无溢出；分栏复核 |
| 分析报告更新时间差 8 小时 | 将无时区 UTC 字符串直接传给 `new Date`，被按浏览器本地时间解析 | 改用共享 `parseDateTime` |
| 血缘箭头、节点和桑基拥挤 | 拓扑节点与边改为共享 SVG 坐标，箭头落在边界；桑基按有向依赖深度而非物理存储层排列，节点 14px；增加缩放和适应宽度 | 布局单测、实际图像与尺寸检查 |
| 节点清单挤占图形 | 默认收起的 248px 侧栏、长名换行；风险节点保留图下方 | 浏览器展开/收起检查 |
| 桑基模式下侧栏选中无图形反馈 | 原选中状态仅接入 SVG，没有影响桑基图 | 选中节点和相邻链路共同聚焦、显示状态说明，支持清除；SVG 使用 group 语义保留内部按钮可访问性；组件回归通过 |
| 套利页重复实时链路卡片 | 顶部已有全局连接标识，页面第一张实时链路卡重复占位 | 已移除页面卡片，其他机会与护栏内容保留；全量前端回归覆盖套利页面 |
| 存储回收字节不可信 | SQL 行数被当成字节、运行前后磁盘差值被归因清理 | 只记录确认删除的文件字节；数据库空间异步回收不捏造；演练恒为 0 |
| 存储未知与零混淆 | 未挂载或采集失败以前显示零；整盘占用与库表空间混合 | 未知保留 null；区分库表、文件目录、整个文件系统；总量标记完整性 |
| 清理策略功能与实际动作不一致 | 编辑压缩、归档、窗口并不形成对应动作；跨库 TTL DDL 不能受 MySQL 事务保障 | UI 仅开放保留天数与任务启停；原生 TTL/压缩由部署 schema 管理，并明确说明两者边界 |
| 占用约 10% 却报高危 | 默认 100 GiB 绝对阈值适用于旧 WSL 容量假设，且界面只展示百分比阈值 | 默认只按占用率；绝对预算需显式配置并显示；不再直接建议盲目清理 |
| 资金费率和清理演练 SQL 失败 | 带小数秒/纳秒字符串与 ClickHouse `DateTime` 秒精度比较失败 | 边界参数统一秒格式；真实 query_log 已证实原错误，修复查询通过 |
| 清理失败摘要再次写库失败 | 多个完整 SQL 异常拼接超过 `VARCHAR(1000)` | 完整错误留日志；持久化摘要仅策略名和异常类型，明确长度上限 |
| 后验评估查询列不存在 | ClickHouse JOIN 投影的列名保留 `outcome.` 前缀 | 视图显式别名；原位替换仅此逻辑视图，不删除事实数据；5/15 分钟分组查询通过 |
| Windows sidecar 内部回调超时 | httpx 继承 Windows 系统代理，内部 localhost 请求进入代理 | Java 内部客户端 `trust_env=False`，外部 LLM 客户端不受影响；真实内部请求返回 200 |
| sidecar 启动脚本误报成功、停止依赖 | 启动未检查健康；还停止了回调所需的 API/数据链路；签名密钥未与 Java 统一 | 只停止重复 Python 容器，复用配置签名密钥并验证健康；本地 requests 对齐已有锁文件 |
| AI 已保存结果但页面报告中断 | Python 工具调用成功并持久化；Java `StreamingResponseBody` 完成派发时认证上下文丢失，二次鉴权拒绝 | 使用请求级 SecurityContextRepository；过滤链回归通过。13:41 新版真实浏览器请求完成 3 次工具调用，约 5 秒返回完整降级结论、恢复发送按钮，未再显示中断；在线 LLM 未验证 |
| AI 虚假进度 | 前端按时间推进阶段而非后端事件 | 阶段只跟随 accepted、step、tool_status 等真实事件；中断不再声称结果必然已保存 |
| 查询验收阶段无法显式关闭 Kafka 消费 | 自定义 Kafka 容器工厂未接入标准 `spring.kafka.listener.auto-startup` 属性，不能直接依赖该开关进行分阶段运行 | 工厂显式读取该标准配置，默认仍为 true；配置测试覆盖默认自动消费、显式关闭，均保持手动确认方式。关闭仅适用于当前查询/Agent 验收阶段，不能作为实时消费通过的证据 |
| 血缘清单重复显示带描述后缀的 Flink 作业 | 规范节点使用短名称（如 `DWD ETL Job`），Flink REST 可能返回带 `— ODS→DWD Trade Normalization` 的完整名称；原发现逻辑只做精确去重，导致同一作业同时出现规范节点和“自动发现”节点 | `RuntimeLineageService` 以规范名及安全的名称前缀匹配去重；重新打包并部署 API 后，节点从 40 降为 37，DWD 仅保留规范节点 |
| 空 ClickHouse 表被误报极大延迟 | ClickHouse 对空 `DateTime` 列的 `max()` 返回 Unix epoch（1970-01-01），仓储层直接转换后被延迟监控算成约 1.8e9 秒 STALE | `StorageStatsRepository.queryMaxTime` 将 epoch 哨兵转换为 `null`；新增单测覆盖。新版 API 实测空的深度/资金费率表不再进入血缘节点，不显示虚假几十年延迟 |

异步认证处理依据 [Spring Security 官方同类问题说明](https://github.com/spring-projects/spring-security/issues/12758)；使用请求属性存储认证只跨同一请求的派发恢复，不作为后续请求的认证缓存。

## 运行环境故障

验证中 Docker daemon 曾返回 500，随后重启被 Windows 残留的 AF_UNIX socket 阻断。日志分别指向 `Docker/run/sailor-ingest.sock` 与 `docker-secrets-engine/engine.sock`。只将运行时目录重命名留存，让 Desktop 重建；没有执行恢复出厂、删卷或清空数据库。该症状与 [Docker 官方问题库 #554](https://github.com/docker/desktop-feedback/issues/554) 相符。没有足够证据把最初的 daemon 故障断定为 OOM。

资源紧张时暂停 Grafana、Prometheus、Flink，以及构建期间的 API/Collector，分阶段验收。随后用单个 TaskManager、每个作业并行度 1 的本地运行配置验证了 7 个核心作业：Trade Ingest、DWD ETL、Kline Aggregation、Feature Snapshot、DQ Diagnostic、Trust Score、Cross Source Validator。03:48 左右 REST 检查全部为 RUNNING，每个完成 2 次 checkpoint、失败 0 次；没有修改生产并行度默认值。

JVM 预热后主机空闲内存降至约 428 MiB，因此结束此阶段并暂停 `crypto-flink-local-review`、`crypto-flink-taskmanager`、`crypto-flink-jobmanager`，没有删除容器或状态卷。随后空闲内存回升至约 1.25 GiB。前端、API、Collector、Kafka、MySQL、ClickHouse、Redis、PostgreSQL 保持运行；Windows Python sidecar 保留。Grafana、Prometheus、第二个 TaskManager 和原默认 submitter 未开启。不能据此声称所有容器长期并发稳定。

最后状态核对（约 12:58）：主机可用内存再次降至约 137 MiB，因而依次停止 `crypto-collector` 和 `crypto-kafka`，可用内存回升至约 659 MiB；这仍不足以安全增加构建和运行负载。前端、API 及上述四个数据库容器继续运行，前端/API 仍为旧版本；采集、Kafka、Flink 当前均已暂停，不处于完整实时采集状态。没有删除容器、镜像或数据卷。

续审核对（13:02）：API 的 `RestartCount=0`、`OOMKilled=false`，其最近启动来自前一阶段主动恢复，不能把启动时间短误判为崩溃重启。Kafka 的退出码虽为 137，`OOMKilled=false`，退出发生在主动停止期间，也不能单凭退出码断言 OOM。API 日志中的 Kafka DNS/连接告警与 Kafka 已停止一致。为给本次 Java 回归留出内存，13:06 再次停止旧 API；数据库保留，期间页面 API 不可用。

13:13 构建结束后尝试恢复原有 API，健康复验发现冷启动与运行中断连的差异：Kafka 已停止导致 Docker 服务名 `kafka` 无法解析，Kafka 消费者构造抛出 `No resolvable bootstrap urls given in bootstrap.servers`，Spring 启动失败并触发容器重启（13:15 核对 `RestartCount=4`、`OOMKilled=false`）。因此立即再次停止 API，未把重启中短暂可连接的 HTTP 端口当作健康。当前前端容器和四个数据库继续运行，API、Collector、Kafka、Flink 均暂停，页面 API 不可用。恢复该配置时必须先使 Kafka 健康，再启动 API；不能把原有容器按任意组合拼成“最小模式”。此次没有修改配置隐藏依赖失败，也没有删除数据。

13:18–13:27 续验取得实际发布进展：标准 `docker compose build crypto-frontend` 及其后 `up -d --no-deps --no-build crypto-frontend` 成功，API 镜像构建也成功。撤回“发布策略仍持续阻塞”的推断；此前没有及时重新验证该条件，不应要求用户处理一个未经重试确认的持续权限问题。

最新前端镜像为 `sha256:e04b4bcff7e9f341f6e1b17d4ab418a8a30c14f73b6c26601d3fd7047825b574`，容器健康，首页 HTTP 200 且响应 SHA-256 与本地最新 `dist/index.html` 一致。加入 Kafka 标准启停配置后的最新 API 镜像为 `sha256:13e9eca9c6cf0ea3f7a88ad55b59ab7097aaa4b8d35be1b1a4abec5eee75d411`；构建完成时主机可用内存约 711 MiB，启动前保护检查拒绝增加 API 负载，因此尚未创建运行新版本，不能把该退出误报为平台策略拒绝。

受控重启 ClickHouse 后已恢复 healthy，占用约从 654 MiB 降至 355 MiB，无数据卷删除。Windows 独立性能计数器也确认仅约 589 MiB 可用内存、已提交内存约 30 GiB；之后可用内存降至约 409 MiB。不能仅凭 Docker VM 内部仍有余量判断主机可继续加负载。已请用户释放至少约 2 GiB 主机可用内存；不擅自终止其它应用。当前仅新版前端、MySQL、ClickHouse、Redis、PostgreSQL 容器运行，API、Kafka、Collector、Flink 继续暂停。

## 本次恢复运行（13:38 起）

- 启动顺序：确认四个数据库健康 → Kafka → 最新 API → 最新 Collector → Flink JobManager / 单 TaskManager → 7 作业提交器。未再关闭 API 的 Kafka 消费，当前消费链路真实开启。没有启动第二个前端、第二个 Python 服务或第二个 TaskManager。
- API 容器使用最新镜像 `sha256:13e9eca9c6cf0ea3f7a88ad55b59ab7097aaa4b8d35be1b1a4abec5eee75d411`，Collector 新镜像为 `sha256:7f3bd1c833b8bdc837450d982778a47964a82e5cf8c8f0c8c2d86d1b51b75de7`。API 最大堆 384 MiB、Collector 256 MiB、Kafka 384 MiB；对应容器内存上限分别为 768、640、768 MiB。这里是本机运行参数，不是全局生产默认值。
- 主机可用内存在启动期间显著波动，曾低至约 16 MiB；因此不能宣称“全部常驻没有卡顿”。对 Docker 专用 WSL 执行一次 `sysctl -w vm.drop_caches=1`，释放可回收文件页缓存，未删除数据库、镜像、卷或业务文件。随后一度恢复约 1.6 GiB。Prometheus 试启时核心采集端点成功，但主机可用内存再次降至约 134 MiB，故停止 Prometheus，未启动 Grafana。13:48:45–13:48:56 三次独立性能计数器采样分别为 1468、1231、981 MiB，并仍有换页；这不是长期容量测试。
- Prometheus 的 API、Collector、JobManager、TaskManager 和自身端点抓取成功。本地 Python 运行在 Windows，默认容器地址 `crypto-cognition-py:8090` 不适用；第二个 TaskManager 也未启用。以后恢复本机监控前，需要按实际部署调整这两个目标，不能把默认静态目标配置直接算作验收通过。
- 13:48 核对 7 个作业均为 RUNNING，所有算子均运行；Kline、Feature、Trade Ingest、DWD 各完成 3 次 checkpoint，其余各完成 2 次，失败均为 0。核心 Java 容器本轮 `RestartCount=0`、`OOMKilled=false`。采集计数已增长至 40,261，连接数为 4（连接数不等于交易所数）。
- 收尾再次核对：上述四个作业各完成 5 次 checkpoint，其余各 4 次，仍均 RUNNING、失败 0；API readiness 为 UP，真实 `/api/cognition/chat/stream` 未认证请求返回 401。同期主机可用内存又出现约 33 MiB 的低值，不能只挑选 1 GiB 以上的样本声称资源稳定；目前保持用户要求的核心运行组合，但不追加监控和可选作业负载。
- 真实 DWD 查询最近 2 分钟有 9,753 条数据，最新事件为 UTC 05:45:03；分钟 K 线最近 3 分钟有 26 条，最新收盘为 UTC 05:45:59。查询发生时刻不同，不把这两组计数作吞吐率对比。
- Feature Snapshot 已实际收到 K 线：13:49 构建器所在算子链的 `numRecordsIn=83`。该链末端包含 sink，不把链级 `numRecordsOut` 误当成已生成的特征数量。源码对 1m 要求同一交易对连续 120 根有效 K 线，当前是冷启动并从 Kafka 最新位置消费，不能把作业 RUNNING 或成功 checkpoint 当作特征产出通过。最新特征和 active 模型表仍停留在之前的 UTC 2026-09-02 19:03，预热后的真实产出及模型链路仍待验证；不降低窗口、伪造输入或改写时间来制造通过。

## 数据与能力边界

- `LIVE` 只表示推送连接在线；秒级行情快照不能证明 Flink、模型或每个交易所都具备同样新鲜度。分析页仍按各自链路显示延迟和缺失。
- **撤回初版新鲜度的充分性判断**：旧 API 存在读取时间替代报价时间的问题；其页面“0–1 秒”不是有效的新鲜度验收。后续必须对比 Collector 写入的逐源事件时间、融合快照时间、API 返回时间、页面年龄，在输入事件未变而快照继续重算时确认年龄增长。源码已追溯逐源时间分别来自 Binance `E`、Bybit `T`、OKX `ts`，经过交易富化、Redis 状态、融合缓存及推送传递；不是浏览器最后一次请求时间。该契约还需要新版 Collector/API/前端联合运行验收。
- 无 LLM key 的真实验证使用工具和确定性降级回答，不能当作在线 LLM 推理质量验证。
- 本地 `dws_kline_1m` 中发现 2026-09-02 的 4 个来源待核实窗口：BTC-USDT 在 UTC 16:20、16:27 约为 92500–92522；ETH-USDT 在 UTC 16:32、16:35 为 92600–92603。后者直接造成页面夸大的 ETH 24h 跌幅；在已查询的 ODS / trade_details 中未找到对应 ETH 高价交易。没有证据把它们直接归为测试注入；未自动删除或改价。已询问用户是否允许先备份并隔离这 4 个窗口，尚未收到授权。该数据集不能用于宣称真实市场历史收益或模型效果。
- 存储实际删除、生产部署、多机恢复和在线 LLM 不属于已通过的本轮只读运行验收。

## 验收状态

### 已完成的代码检查

- 最新前端全量 Vitest：83 个测试文件、436 项测试通过（15:56–15:57，1 个 worker），覆盖逐源事件年龄、行情、血缘与共享推送合并修改。此前的 427 项全量结果及定向回归不重复累计。
- 最后版本前端 ESLint 零警告通过；Vite 生产构建通过。
- Java 本次续审回归：`MarketDataServiceImplTest` 20 项、`MarketRealtimeControllerIntegrationTest` 13 项、`JwtAsyncDispatchIntegrationTest` 3 项通过；随后行情基础控制器与 OpenAPI 契约通过，并完成最新 JAR 打包。此前的 JWT 2 项、资金费率 1 项、存储 8 项、管理契约 3 项已通过；不是整个 Java 工程全量测试结果。
- Python Java 回调客户端及 Agent orchestrator 相关 36 项测试通过。启动脚本 PowerShell 语法解析通过。
- 13:08 源时间续审回归：Collector `FusionPriceEngineTest` 9 项、API `MarketDataServiceImplTest` 20 项和 `MarketRealtimeControllerIntegrationTest` 13 项通过，共 42 项；使用单测试 fork、每个 Java 进程最大堆 384 MiB。前端对应 4 个测试文件、52 项定向回归通过。这些补充断言验证重复融合不改写源时间、HTTP/推送字段传递，以及缺失和未来时间的 UI 处理，不替代新版真实采集验收。
- 13:23 Kafka 配置 2 项、Kafka 事件处理 6 项测试通过，共 8 项；包含默认消费开启、显式关闭和原有确认方式。API 重新打包并构建镜像，前端已替换；Collector 当前只有最新 JAR，尚未构建新镜像。
- 14:26–14:30 API 仓储与血缘定向回归：`StorageStatsRepositoryTest` 12 项、`RuntimeLineageServiceTest` 1 项通过；执行 `mvn -pl crypto-api-service -am -DskipTests package` 重新打包后构建并重启 API，容器健康，节点去重和空表语义均在真实接口复核通过。
- `git diff --check` 退出码为 0；没有提交或覆盖进入本轮前的修改。

### 运行验收矩阵

| 内容 | 当前证据与结论 |
| --- | --- |
| 行情入口、旧工具栏移除、顶部行情年龄 | 13:42 API 和 Redis 都读到三家来源的 `sourceEventTimes`；例如 OKX 事件时间 1788414118036 没有被更新的融合时间替换。新页面显示最早参与来源的年龄，观测约 2–12 秒，并区分收到时间；旧工具栏已移除，顶部更新可点击。不是全部来源持续低延迟 SLA 的证明 |
| 分析布局 | 新版浏览器截图和 DOM 复验：pipeline 单独横排；DQ 与风控约 650px 等高；左侧报告 273px + 间隔 16px + 共振 273px，与右侧情绪 562px 对齐；四张指标卡均 228px，未观察到内部溢出。报告时间显示正确本地时区。其他分辨率和全页细节未全量验收 |
| 血缘 | 新版默认收起，展开侧栏实测 248px；拓扑及桑基切换、放大、适应宽度均响应，桑基适应宽度显示 70%，风险保留图下。已实际查看新截图；双图节点聚焦和所有复杂交叉边仍需补充验收 |
| 行情一致性及统计 | 新版页面价格实时变化，逐源事件元数据可读；24h 字段也暴露了既有异常历史窗口，未隐藏该问题。乱序、卸载竞态等仍以已有回归测试为证据，不能替代长时网络故障验收 |
| 套利卡片与统一入口 | 新版实际页面首卡为“24h 唯一机会”，重复“实时链路”卡已移除；行情、分析、套利和预警页均显示统一“智能研判”按钮，分析入口已真实触发完整会话 |
| 智能研判 | 13:41:16 从分析入口发送，13:41:21 返回完整降级结论；3 步、3 次工具调用，工作流可展开，反馈与发送按钮恢复，未出现流式中断。此次 LLM 不可用，属于无在线 LLM 的真实降级链路通过，不代表在线推理效果或所有异常路径通过 |
| 存储治理 | 新版真实 `dryRun=true` 返回 SUCCESS（任务 `LCJ-20260903054235-de9069f1`），`reclaimedBytes=0`，未执行删除。总量返回 `totalComplete=false` 说明缺失测量；磁盘占用约 10.37%、风险 HEALTHY、默认绝对阈值 0，与修复口径一致；真实删除路径未运行 |
| 评估视图 | 已对运行数据库原位替换逻辑视图，明确列别名；按 5/15 分钟 horizon 分组查询通过，未删除事实数据 |
| Flink | 本次恢复后单 TaskManager 下 7 核心作业及全部算子 RUNNING，收尾各 4–5 次成功 checkpoint，失败 0；目前保留运行，DWD/K 线有新写入。Feature 尚在连续窗口预热，不能宣称 ADS 已全线恢复。未覆盖故障注入、多机恢复、长时稳定性 |

### 14:30 续审运行态

- 依赖容器在 06:08 左右曾同时退出（Kafka、MySQL、ClickHouse、Redis、PostgreSQL 均为退出码 255，`OOMKilled=false`），造成 Flink Kafka producer 无法解析 `kafka:29092`、API 无法解析 `postgres`。逐个恢复并等待健康后，Kafka topic、数据库和 API 均恢复；这属于 Docker/WSL 运行时级联中断，不能归因于业务代码，也不能据此宣称长期稳定。
- 恢复后的 Flink REST 显示 7 个核心作业各有成功 checkpoint（后续采样 2 次及以上），运行 TaskManager 的元空间在预热后约 204 MiB/320 MiB、托管内存 0/64 MiB；此前 192 MiB 元空间上限导致的 `OutOfMemoryError: Metaspace` 未再次出现。配置修复见 `docker/flink/config.yaml`，总进程预算仍为 1152 MiB。
- API 真实 `/api/monitor/pipeline` 返回 `status=RUNNING`、7 个运行作业、`hasDuplicateActiveJobs=false`、Kafka `topicGateStatus=PASS`；ClickHouse `dwd_trade_norm` 和 `dws_kline_1m` 分别持续有最近 2 分钟/3 分钟数据。Flink REST 中历史 FAILED 条目仍保留，但当前活动作业无重复，失败计数是历史记录，不能把它们当作当前运行失败。
- API 更新后真实 `/api/lineage/nodes` 返回 37 个节点，规范 DWD 节点 `RUNNING` 且只出现一次；空的 `dws_depth_liquidity_1m`、`dws_funding_rate_1h` 不再产生 epoch 延迟节点。可选套利、链上和深度能力仍按未启用/无数据如实显示。
- 数据库复核显示 `dws_kline_1m` 在 06:03–06:18 UTC 存在真实断档，当前连续窗口只有约 37 根；这是 Kafka/依赖中断期间没有生成分钟桶的结果，正是 Feature Snapshot 连续 120 根校验未通过的直接原因。未用补值或放宽连续性规则掩盖该数据缺口，后续应通过受控历史回填恢复窗口后再验收模型链路。
- 重新执行测试时发现只运行 Maven `test` 不会刷新可执行 JAR；本次改用 `package` 后再构建镜像，避免“源码已修复但容器仍运行旧包”的假通过。后续任何 Java 容器验收都必须包含打包产物时间/摘要核对。
- API 最新镜像已更新为 `sha256:7d5b30c5d84df99f79309c61fb857218722ed5dec1f8ee35de324f52ceb262e7`；重启后容器健康，`/api/monitor/pipeline` 仍为 `HEALTHY`、7 个作业运行、无活动作业重复、Kafka topic gate 为 `PASS`。
- 随后连续 45 秒采样中，9 个核心容器均保持 `running`、`RestartCount=0`、`OOMKilled=false`、健康检查通过；Flink 7/7 作业仍为 RUNNING、无 RESTARTING，TaskManager 元空间稳定在约 204 MiB/320 MiB，主机可用内存约 3.1 GiB。该采样仍不是小时级容量或故障注入测试。

### 14:58 前端交互与布局续验

- 分析页报告卡此前被 `.report-stack > .el-card { flex: 1 }` 强制拉伸。报告卡只有三项指标，却被拉到与下方共振卡同一高度，造成指标下方大面积空白；移除该强制伸展并收紧指标卡内边距、字号和间距后，报告卡恢复内容驱动高度，共振卡不再出现由父级高度挤压产生的内部滚动。
- 多周期共振卡明确 `height: auto` 与 `overflow: visible`，四个周期单元保留统一最小高度，窄屏再按 2 列/1 列换行；未引入新的固定滚动容器。
- 行情页顺序调整为“行情列表 → K 线 → 资金费率与期现基差”，资金费率卡不再占据 K 线前的主要视线区域，空数据仍明确显示“等待采集器生成小时事实”。
- K 线叠加根因已在真实接口复核：`/api/analysis/model/signals` 当前返回的记录主要为 `HOLD`，且历史时间不在当前 K 线窗口；原界面却按所有记录显示“信号 (12)”，因此勾选后没有 BUY/SELL 标记。前端现按当前窗口内的 BUY/SELL 计数，兼容 `ts`、`signal_ts` 等后端字段，并按时间正序生成标记；支撑/压力窗口按 K 线周期调整（1m 使用 2h，5m 使用 8h，15m 使用 24h，1h 使用 120h），降低级别线全部落在当前图窗外的概率。真实当前数据没有可绘制的 BUY/SELL 时，控件显示“信号 (0)”并禁用，而不是制造虚假标记。
- 本轮定向前端测试 9 个文件、29 项通过；随后全量前端测试 83 个文件、436 项通过；ESLint 零警告；Vite 生产构建成功；只重建并重启 `crypto-frontend`，未增加其他容器负载。浏览器快照确认行情页 K 线在前、资金费率在后，信号控件根据真实数据显示 0；分析页报告/共振已按内容自然排列。完整可视化逐像素验收仍受浏览器会话重置限制，不能把快照当作所有分辨率的长期稳定证明。
- 清理了已停止且不在当前 Compose 定义中的 `crypto-flink-local-review` 孤儿容器；当前 Compose 状态不再出现该历史容器，核心服务仍保持运行。

### 15:20–16:20 智能研判真实链路续验

- 初次从浏览器提交智能研判时，前端收到“推理流已中断”。日志证明并非按钮或 Java 网关失效：Python Sidecar 的 `/api/cognition/agent/chat/stream` 已返回 200，三个 Java 证据工具也均返回 200；失败根因是完整 `viewSpec`/工具观测被放入单个 `final` SSE frame，超过 65,536 字节上限，Sidecar 抛出 `agent_stream_payload_too_large`。
- 修复方式不是放宽协议上限或截断答案：完整步骤继续由会话存储保留；流式终态只发送不含原始观测的步骤摘要，K 线视图超过窗口时保留首尾区间，极端超限降级为 `truncated=true` 元数据。新增回归覆盖超大终态元数据，确保 `final → completed → done` 顺序完整且每帧不超过 64 KiB。
- Sidecar 镜像此前还有两个可复现的运行问题：运行期健康检查依赖未安装的 `curl`，以及 `uv sync` 默认生成指向 `/build/src` 的 editable 安装，导致容器启动时报 `No module named crypto_cognition_sidecar`。已移除运行期 curl 依赖，健康检查改用 Python 标准库，并使用 `uv sync --no-editable` 安装可复制到运行镜像的包。重建后容器 `healthy`，`/health` 返回 200。
- 重建并启动最新 Sidecar 后，真实浏览器再次提交同一类问题：在没有可用在线 LLM（主 provider 返回 404）的情况下，链路自动降级为 facts-only，页面收到 3 步、3 次工具调用、2 项项目证据和 K 线动态视图，发送按钮恢复，无“流已中断”。这证明无 LLM 的确定性路径可用；在线 LLM 质量与外部 provider 配置仍未验收。
- 随后核对 `.env` 发现 Step Plan 的 Base URL 与 OpenAI 兼容协议不匹配（旧值指向 `platform.stepfun.com/step-plan`，实际请求返回 404）。按官方 OpenAI 兼容地址更新为 `https://api.stepfun.com/step_plan/v1`、模型 `step-3.5-flash` 并重启 Sidecar；真实日志随后显示多次 `200 OK` 的 LLM 调用。该次 Agent 最终因模型返回 `missing_project_tool_call` 触发安全降级，但工具调用、证据汇总和最终回答均完整返回，未再发生 SSE 断流。在线模型的长期稳定性、额度和内容质量仍需独立评估。
- 全量前端 E2E 在修复测试隔离后重新执行：48 项通过、1 项按设计跳过（真实运行 smoke 需要显式环境开关），退出码 0；此前唯一失败的 Dashboard T02 已由浅色基线修复并在 Dashboard 10/10 回归中通过。Vite 的 WebSocket `ECONNABORTED` 仅发生在测试结束时的 mock 连接回收，不对应断言失败。
- 当前仅启动 `crypto-cognition-py` 及其已有的 Redis/PostgreSQL/ClickHouse 依赖；未启动 Prometheus/Grafana 或额外 Flink TaskManager。运行时 `docker compose ps` 显示 Sidecar healthy，日志无新的 Agent stream exception。

### 下一步执行顺序

1. 在资源允许的条件下保持核心采集链路，等待同一交易对连续 120 根有效 1m K 线形成，再核对 Feature、active 模型信号的真实新产出；当前重启恢复逻辑没有证明可免预热恢复，不冒充已完成。
2. 补验智能研判在线 LLM、流式取消/超时/重连及双图聚焦；本次真实无 LLM 完整返回已经通过，不重复列为“尚未部署”。
3. 扩大响应式和逐页交互复核，并继续验证历史统计来源；核心容量尚未长时验证，不能启用所有可选作业和监控后直接宣布稳定。
4. 获得明确授权后，先核实并备份上述历史窗口，再设计隔离及派生数据处理；避免只改前端掩盖历史数据问题。

### 16:55–17:08 前端布局与叠加控件复核

- 存储治理的策略表与趋势/作业原先采用等宽列，且“最新作业”在整行下方，导致左侧 Layer 列过宽、右侧信息密度不足。已改为大屏 10/14 分栏：左侧只承载清理保留策略，右侧按“分层存储用量趋势 → 最新作业”纵向堆叠；Layer 列改为内容溢出省略并保留悬浮完整值。浏览器实际 DOM 宽度约 403px / 565px，右侧不再被左表挤压。
- 数据血缘拓扑原布局把跨列连线统一绕到画布顶部，运行节点虽分列但产生大面积交叉线。已重构为固定泳道（数据源、消息与原始层、流处理作业、明细与汇总层、应用数据层、服务接口），节点尺寸统一，连线改为从源到目标的曲线路径，列背景和标题明确边界，风险节点仍保留在图下方。真实页面复核 37 个节点、1736×1094 画布，节点清单默认收起，横向滚动和聚焦操作保持可用。
- K 线“信号”控件此前在当前窗口没有 BUY/SELL 时直接 `disabled`，因此用户无法点击改变显示状态。真实页面确认为 `信号 (0)` 且禁用；现在仅在提示中说明“当前窗口暂无可绘制信号”，控件保持可交互并能切换叠加状态。新增组件单测与 E2E 覆盖该场景；运行页面点击后复核勾选状态由 true 变为 false。
- 定向 Vitest（14 项）和 ESLint 通过；相关既有 E2E（血缘、存储主题、行情 K 线）16 项通过，新增信号交互用例单独通过。Vite 构建并重建 `crypto-frontend` 成功；首次 Docker Hub TLS 鉴权超时后重试成功，未涉及其他容器。
- 最新作业详情在右侧窄列中原先使用四列描述表，标签和时间字段发生换行。已改为两列描述布局，标签固定单行，长值以省略方式保持表格稳定；真实页面复核显示 4 行、无标签换行，左侧策略表与右侧信息层次清晰。
- 血缘拓扑中部分 Flink 作业类别未登记在颜色映射表，导致 `border-left: 4px solid var(--node-color)` 因变量为空而整条边框失效。节点样式现增加统一的 warning 色回退；真实页面对 FeatureSnapshotJob、Dq Diagnostic、Trust Score、Cross Source Validator 复核均为 4px 可见左边框。

此前因内存不足暂停推进的条件已重新验证：本次确实恢复了核心链路并完成多项新版真实验收，不能再说 API 无法启动。主机内存仍有明显压力，当前不保留次要监控服务；未完成项包括特征预热后的产出、在线 LLM、复杂交互、长期容量，以及需另行授权的历史窗口处理。保留全部原目标范围，不作“用户问题已全部解决”或“系统没有其他问题”的结论。

### 2026-09-04 全量 Compose 重启与长时基线

- 使用当前工作树执行 `docker compose up -d --force-recreate --remove-orphans`，随后按现有 `scale` 配置档启动第二个 TaskManager。当前 Compose 定义的服务均已启动；一次性迁移/初始化容器均以退出码 0 结束，已为 `flink-volume-init` 明确关闭无意义的存活健康检查，避免成功退出被显示为 `unhealthy`。
- 单 TaskManager 的 8 个 slot 无法同时承载全部核心作业：Trust Score Rolling 与 Cross Source Validator 曾持续 `RUNNING + scheduled=4`，JobManager 日志出现 `NoResourceAvailableException`，而提交器仍误报 `7/7 healthy`。第二个 TaskManager 启动后共 16 个 slot，7 个核心作业所有任务均为 `RUNNING`、`scheduled=0`。提交器已改为按任务级中间状态判定“fully deployed”，不再只按作业状态计数。
- 真实数据流连续验证：Kafka `crypto-trades-dwd` 分区 offset 在 12 秒内持续增长；ClickHouse `ods_trade_raw`、`dwd_trade_norm`、`dws_fused_ticker_1s`、`dws_kline_1m` 在 45 秒采样中均有新增，最新事件时间与当前 UTC 接近。Prometheus 的 API、Collector、Python、JobManager、两个 TaskManager 和自身 target 均为 `up`，Grafana `/api/health` 返回数据库 `ok`。
- 发现并修复采集器的真实白名单问题：符号映射表含 13 个静态候选，原 `resolveSymbols` 会覆盖显式 `OKX_SYMBOLS`，导致向 OKX 订阅不存在的交叉报价并周期性报错。现在显式配置优先；重建 JAR 与 Collector 镜像后，启动日志只显示 `BTC/ETH/BNB/SOL-USDT` 四个 OKX 订阅，未再出现 `wrong URL or channel`。Binance 曾出现一次远端握手关闭，随后连接恢复且采集器状态为 `UP/LEADER`，不再重复报错。
- Python Sidecar `/health`、API readiness、前端 `/health`、MySQL、PostgreSQL、ClickHouse、Redis 均实测可用。无 LLM key 的浏览器智能研判真实提交返回完整 facts-only 降级结论（13 steps、13 tools、K 线视图），发送状态恢复；这不等同于在线 LLM 质量验收。
- 运行 45 秒期间核心容器 `RestartCount=0`、`OOMKilled=false`；主机可用内存约 3 GiB，两个 TaskManager 分别约 0.64/0.12 GiB 初始占用，当前仍需关注长时运行增长。Collector 与 API 日志中出现的 `AsyncRequestNotUsableException` 属于页面切换/请求取消，手工未认证探测产生的 401/404 也不作为业务故障；已单独排除。
- 本次源代码修复通过 `mvn -pl crypto-collector -am test`（common 137 项、collector 173 项全部通过），并在打包后重建 Collector 镜像。当前仍未宣称多机故障恢复、小时级容量、可选 Flink 作业（深度/套利/CEP）或在线模型质量已验收。
