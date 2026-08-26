# 分阶段 Docker 真实运行验证（2026-08-26）

## 范围与限制

- Windows 主机；Docker Desktop 报告 4 CPU、4,111,327,232 bytes（约 3.83 GiB）容器内存上限。
- 未启动整套 compose，始终按资源预算分阶段运行。Flink、前端和监控容器未在本轮启动；MySQL/PostgreSQL、Java API 与 Python sidecar 已分别以当前代码完成最小真实探针。
- 无关 `datafoundry-local-target-*` 容器已停止并清理；其数据卷未删除。
- 旧的 `crypto-*` 容器（包括历史 OOM/旧镜像实例）已全部删除；项目数据卷和镜像未删除。
- 删除旧容器后，从当前 `docker-compose.yml` 重新创建 Redis、ClickHouse、Kafka 和 topic 初始化器，并用当日构建的当前 JAR 创建采集容器复测。

## 实际步骤与结果

### 1. Redis

命令：`docker compose --env-file .env up -d redis`

- 健康状态：`healthy`
- `redis-cli ping`：`PONG`
- 运行时内存约 11–14 MiB

### 2. ClickHouse

命令：`docker compose --env-file .env up -d clickhouse`

- 健康状态：`healthy`
- HTTP `/ping`：`Ok.`
- 使用 `.env` 中的 default 用户密码执行 `SELECT version(), currentDatabase()` 成功（24.11.5.49/default）
- 启动后内存约 667 MiB，采集运行期间约 827 MiB
- `crypto_data` 分层表存在，包含 `dws_fused_ticker_1s`、`ods_trade_raw` 等采集链路表

### 3. Kafka

命令：`docker compose --env-file .env up -d kafka`，随后启动 `kafka-topic-init`

- broker 健康状态：`healthy`
- topic 初始化器退出码：`0`
- 业务 topic（包括 `crypto-trades`、`crypto-kline`、`crypto-alerts`、DQ 隔离 topic）均已存在
- 临时 `crypto-runtime-probe-20260826` topic 完成一次生产/消费闭环，随后删除
- 采集运行期间 `crypto-trades` offset 从 1,964,695 增至 1,966,625（+1,930）
- 运行时内存约 519–537 MiB

### 4. 真实交易所采集器

先执行 `mvn -pl crypto-collector -am -DskipTests package`，构建成功；再使用
`deploy/scripts/Start-LocalCollectorConstrained.ps1 -Action Start -Port 18082` 启动，参数为
`-Xms128m -Xmx384m`，并关闭符号映射、深度行情、领导选举和 lakehouse。

- OKX、Binance.US、Bybit WebSocket 均返回连接/订阅成功（3 个连接）
- `GET http://127.0.0.1:18082/collector/health` 返回 HTTP 200，`status=UP`、`connections=3`
- `messagesProcessed` 在观察窗口内达到 2,760
- Redis 出现 `market:price:*`、`market:dq:*`、`market:source:*` 和融合价键；例如 BTC-USDT 融合价可读取
- ClickHouse `crypto_data.dws_fused_ticker_1s` 行数由 351 增至 770，`max(ts)` 为当日当前时间；最新行包含 BTC/ETH/BNB/SOL 的价格和置信度

### 5. 当前 JAR 的容器内运行

由于 `crypto-collector` Dockerfile 的 `eclipse-temurin:21-jre-alpine` 基础镜像在本机未缓存、拉取过程受网络影响，未用旧的四个月前镜像冒充当前代码。改用本地已有的 `eclipse-temurin:21-jre`，将刚构建的当前 JAR 挂载进临时容器，并显式设置 `-Dserver.port=8081`、低堆内存和同样的最小配置。

- 容器 `crypto-collector-runtime` 启动成功，`OOMKilled=false`，health HTTP 200，`status=UP`、`connections=3`
- 容器内采集器产出 1,414 条消息；Kafka `crypto-trades` offset 继续增长至 1,968,902
- ClickHouse `dws_fused_ticker_1s` 增至 899 行，Redis 融合价可读
- 日志出现一次 `hot_key_window_limit`：Binance BTC 突发窗口丢弃 216 条消息；这是 ingress 保护阈值触发，不是容器崩溃，但应在后续容量压测中校准阈值和告警

后续审查确认该保护在 `pressureMode=false`、队列接近空闲时仍会触发，属于正常态错误丢弃真实成交。现已将窗口上限限定为仅在 ingress 压力态生效，并增加“正常态不丢、压力态仍限流”测试。6 个 `TradeEventProcessorTest` 全部通过；使用新 JAR 复测后未再出现 hot-key guard/queue drop 警告。

## 发现的真实运行问题

采集器启动早期 ClickHouse 日志出现 JDBC 连接失败，根因是 ClickHouse 全局 `MemoryTracking` 在当前 4 GiB Docker 环境中虚高到约 3.32 GiB，接近 3.45 GiB server limit；同一时刻进程实际 RSS 只有约 0.8–1.1 GiB。后台 `system.metric_log` merge 因而触发 `MEMORY_LIMIT_EXCEEDED`，轻量 JDBC 连接和融合行情写入也会受影响。停止无关容器能减轻压力，但不能消除根因。

已增加 `docker/clickhouse/config.d/local_memory.xml`，启用 ClickHouse 24.11 已提供但默认关闭的 memory worker，每秒将全局 tracker 与实际 RSS 重新对齐；没有提高或关闭 server memory limit。重建当前 ClickHouse 容器后：

- `memory_worker_correct_memory_tracker=1`
- `memory_worker_period_ms=1000`
- 清理仅用于诊断的历史 ClickHouse system log 表；未删除 `crypto_data` 业务表或数据卷
- 本地受限模式关闭持续高频写入的 metric/trace/text/profile system log，保留的 query/part/error log 使用 14 天 TTL
- ClickHouse RSS 从峰值约 3.4 GiB 降至约 618 MiB；`MemoryTracking` 降至约 345–359 MiB
- 采集器持续观察窗口内未再出现 JDBC、`MEMORY_LIMIT_EXCEEDED` 或异常日志
- ClickHouse 行数、Kafka offset 和 Redis 融合价继续增长

当前 4 GiB Docker 上限仍不足以安全承载全套服务并发运行；运行方式必须保持分阶段，并在启动前检查内存余量。

### 6. MySQL / PostgreSQL / Java API

- 当前 MySQL、PostgreSQL 容器均为 healthy；MySQL 专用 principal 初始化器以当前镜像执行成功并已删除一次性容器。
- `crypto_migration` 可连接，Flyway 历史记录中 `20260810.99` 与 `20260811` 均为 `success=1`。Flyway CLI 镜像本轮因 306 MB 镜像拉取持续受网络限制未完成，不将其误报为迁移失败。
- 当前 API JAR 由 Maven 构建成功，以 `-Xmx640m` 启动在 Windows 主机 `18080` 端口；readiness HTTP 200。
- 登录、`/api/auth/me`、`/api/market/overview`、`/api/market/symbols`、`/api/monitor/overview`、`/api/lineage/summary`、`/api/alerts/statistics` 均返回 HTTP 200；未携带 token 的 `/api/auth/me` 返回 401。
- API 日志中的 Flink REST/DQ freshness 告警与对应容器未启动的受控阶段一致，不是 API 进程崩溃；JWT development-secret 警告属于 `.env` 开发配置。

### 7. Python cognition sidecar

- 当前 `Start-LocalCognitionConstrained.ps1` 启动单 worker，保留 PostgreSQL/Redis/ClickHouse，停止 Kafka/MySQL/API 等互斥服务。
- `/health` HTTP 200；带内部 token 的 `/ready` HTTP 200，Redis/PostgreSQL/ClickHouse 三项探针均为 `true`。
- 发现并修复 Windows 真实问题：httpx 默认读取机器代理，访问本机 ClickHouse 时得到 502；本地 ClickHouse 探针改为 `trust_env=False`。
- 发现并修复受限脚本会从仓库 `.env` 意外继承 LLM key 的问题：增加 `COGNITION_LOCAL_NO_LLM=true` 强制 deterministic 模式；当前 `/ready` 明确返回 `inferenceMode=deterministic`、`llm_configured=false`，CEP 编译接口返回合法规则 JSON。
- sidecar 日志无 ERROR/Traceback；无外部 LLM 调用发生。

### 8. Windows 前端

- 以当前 `crypto-frontend` 工作树启动单个 Vite 进程（`127.0.0.1:5173`），不启动前端 Docker 容器。
- `/login` 返回 HTTP 200，Vite 日志无编译错误；Playwright CLI 在本机 npx 包下载阶段无输出，未将其误报为浏览器回归通过，接口级登录验证已由 Java API 阶段完成。

### 9. Flink 最小完整运行集

- 先构建当前 `crypto-flink-jobs-1.0.0-shaded.jar`，Maven 构建成功。
- JobManager（896 MiB 上限）与两个 TaskManager（各 1280 MiB 上限）均 healthy；REST `/overview` 返回 Flink 2.0.0、2 个 TaskManager、16 slots。
- Job Submitter 当前提交 7 个核心作业，最终均为 `RUNNING`：Trade Ingest、DWD ETL、Kline Aggregation、Feature Snapshot、DQ Diagnostic & Self-Healing、Trust Score Rolling、Cross Source Validator。
- 单 TaskManager（8 slots）时，Trust Score/Cross Source 确实出现 `NoResourceAvailableException`；启用 compose `scale` profile 的第二个 TaskManager 后，两个作业恢复 `RUNNING`，不再缺 slot。
- DWD 作业首次真实写入暴露了当前 ClickHouse 存量表缺少 `event_id` 的真实 schema 漂移；修正 `20260826-dwd-event-id-dedup.sql` 后完成迁移，`dwd_trade_norm` 已包含 `event_id`，当前行数已增长到 43,408 且空 `event_id` 为 0，作业无失败 task。
- Flink 运行期间 Docker 容器总内存约 2.5 GiB（不含 Windows API/Vite 进程），低于 3.83 GiB 上限；未启动 scale profile 之外的第二套服务。
- 进一步启用当前规则与 topic 配置中的 3 个可选作业进行真实验证：CEP Rule Runtime、Depth Liquidity Job、Cross-Exchange Arbitrage Job 均提交成功并保持 `RUNNING`，无失败 task。当前 `crypto-alerts` topic 已有 369 条消息；`crypto-depth` 无消息是因为采集器深度开关仍按当前配置关闭；套利 topic 当前为 0，属于无套利机会而非作业失败。

## 当前运行状态

- 最终保留运行（当前项目可在本机资源内运行的完整采集/API/Flink 集）：`crypto-redis`、`crypto-clickhouse`、`crypto-kafka`、`crypto-mysql`、`crypto-postgres`、`crypto-collector-runtime`、`crypto-flink-jobmanager`、`crypto-flink-taskmanager`、`crypto-flink-taskmanager-2`、`crypto-flink-job-submitter`，以及 Windows 主机上的 Java API（18080）和 Vite 前端（5173）。Python sidecar 已停止，避免与 Java API 同时占用资源。
- `crypto-kafka-topic-init` 已按设计成功执行并退出（exit 0），验证后删除该一次性容器；需要时 compose 会重新创建。
- 最新采集 health：HTTP 200、`UP`、3 个连接、20,293 条消息。
- 最新 `dws_fused_ticker_1s`：6,352 行、4 个交易对，时间持续推进。
- 最新 `crypto-trades` offset：2,100,074；Redis BTC-USDT 融合价可读取。
- 采集器阶段最终当前 JAR 的完整容器日志中没有 WARN、ERROR、Exception、JDBC 写入失败、内存错误或 ingress 丢弃；Flink 当前 7 个核心作业和 3 个可选作业均 RUNNING；API/Python 阶段分别按上文记录了受控依赖告警和修复后的零异常结果。
- 最终联合复核：采集器重启后 health 为 `UP`、3 个交易所连接、消息计数持续增长；Java API readiness 为 HTTP 200，登录及市场/监控接口返回成功；重启后的采集器最近 2 分钟无 Kafka/Redis/ClickHouse/内存错误。
- 当前运行容器均为本轮从当前配置/当前 JAR 创建的实例，无历史项目容器残留。
- 未执行 `down -v`、volume 删除或镜像清理。

## 尚未覆盖

本轮仍未完成前端浏览器交互回归、监控栈和完整跨服务 E2E。Playwright CLI 在 npx 包下载阶段受网络影响，未将其误报为通过；Flyway CLI 镜像拉取也受外部网络限制，但数据库迁移和当前 schema 已通过 ClickHouse/MySQL 实际检查。Flink 核心及当前配置可启用的可选作业已完成真实容器验证。

## 本轮追加复核（2026-08-26 18:50）

- 修复 API DQ 状态持久化的真实缺陷：`DqIncidentCurrentStateStore` 的 Jackson 显式注册 `JavaTimeModule`，此前包含 `Instant latestQuarantinedAt` 的快照会因 `IllegalStateException` 无法写入 Redis。新增 Instant 序列化回归测试；API 重启后观察窗口内不再出现 `Persist DQ incident current state failed`。
- Windows 本地 API 启动脚本不再将宿主机整盘已用字节套用 Docker-WSL 的 100GB 阈值，关闭仅限该启动模式的 WSL 字节阈值，仍保留比例阈值，避免产生失真的 CRITICAL 存储告警。Docker/生产部署不受该本地脚本设置影响。
- 依赖 reactor 方式复跑 Java 测试：`mvn -pl crypto-flink-jobs -am test` 共 299 个测试（common 126 + Flink 173）全部通过；`mvn -pl crypto-collector -am test` 共 290 个测试（common 126 + collector 164）全部通过，包含交易所 WebSocket 网络集成测试。
- 当前 API readiness HTTP 200；登录及监控接口成功，监控数据为 10 个活动 Flink 作业（7 核心 + CEP/Depth/Arbitrage），`hasDuplicateActiveJobs=false`、Kafka topic gate `PASS`、ClickHouse/Kafka/Redis 均 `RUNNING`。Flink REST 中额外的 1 个 `FAILED` 记录是 schema 修复前已结束的旧 DQ 作业，当前活动实例无失败 task，submitter 连续报告 `Running jobs healthy: 10/10`。
- 后续 Flink 历史作业清理后再次复核，REST 与 API 监控均为 `running=10, failed=0, restarting=0`，不再存在历史 FAILED 记录。
- 前端本地 Vitest 全量通过：81 个测试文件、414 个测试用例；Vite `/login` 仍返回 HTTP 200。浏览器级 Playwright 仍因本机 npx 下载受限未执行，不把单元测试等同于浏览器回归。
- 前端生产构建 `npm run build` 成功（Vite 8.0.9，2,517 个模块转换）；未发现编译错误。
- Python cognition sidecar 全量 `pytest -q --disable-warnings` 通过，覆盖率 81.07%（达到项目 80% 门槛）；仅跳过需要外部 LLM 或显式 PostgreSQL DSN 的环境测试，未把这些环境缺口算作本地失败。
- 前端 `npm run lint:check` 通过（`--max-warnings=0`），当前源码无 ESLint warning/error。
- 当前 ClickHouse 实际校验：`dwd_trade_norm` 393,400 行、空 `event_id` 为 0，`max(event_time)` 持续推进；`ads_dq_diagnosis` 463 行，已包含 `invalid_payload` 枚举值。采集器容器 `crypto-collector-runtime` health HTTP 200、`UP`、3 个连接、449,849 条消息且计数持续增长；前端 Vite `/login` HTTP 200。
- 本机 Docker Desktop 当前约 3.83 GiB 内存上限，运行集容器 RSS 约 2.16 GiB；未启动无关容器。可真实运行的本地链路已完成收尾，剩余仅是浏览器交互回归、监控栈/全链路 E2E 和真实多机部署验证等环境范围项目。
- 追加执行 DQ 相关 API 测试（66 项）全部通过。此前全量 API 测试中唯一失败项是本轮临时诊断日志暴露敏感异常消息；已加入脱敏后复跑相关测试通过，生产 API JAR 已重新打包并重启。随后 API reactor 全量 872 项测试全部通过。
- API 日志中仍可见 `dws_depth_liquidity_1m` 与 `dws_funding_rate_1h` 的 freshness `STALE`：前者因当前采集配置关闭深度输入，后者因 `FUNDING_HISTORY_ENABLED=false` 未启动采集，两个表的 1970-01-01 基线是“未启用/无数据”而非链路故障；核心监控总状态仍为 `HEALTHY`。这类可选管道的按开关跳过监控属于后续部署配置优化，不在当前可运行链路收尾范围内。

## 一键启动入口复核（2026-08-26）

- 新增 `scripts/start-local.sh` 作为唯一推荐的本地启动入口；它只委托 `scripts/local-minimal-up.sh`，不复制编排逻辑。Windows PowerShell 使用 `scripts/Start-LocalProject.ps1`，同样委托该入口。
- 默认启动 Docker Compose 基础设施、Kafka/MySQL 初始化、Flink、API、采集器、Python 认知侧车，并启动本机 Vite 前端；启动结束执行依赖健康、前端静态资源和默认管理员登录校验。
- `FRONTEND_MODE=docker` 可切换为 Docker/Nginx 前端；`check`、`ps`、`logs`、`down` 模式通过同一入口转发，`down` 仅停止服务并保留数据卷。
- Bash 语法检查、PowerShell `--help` 调用、70 项脚本/架构/基础设施契约测试均通过。README 与本交接文档已同步当前端口、资源受限策略和旧 Podman 入口的兼容定位。

## 2026-08-26 收尾命名与注释审查

- ClickHouse 初始化脚本改用 `schema-00-layered.sql`、`schema-02-ops-diagnosis.sql`、`schema-03-narrative-reports.sql`、`schema-04-monthly-reports.sql` 和 `schema-99-legacy-compatibility.sql`。描述性前缀避免文件名直接以数字开头，同时保留 Docker 按字典序执行的初始化顺序。
- MySQL principal 脚本改名为 `docker/mysql/init/reconcile-app-principal.sh`，PostgreSQL 唯一初始化脚本改名为 `docker/postgres/init/case-library-schema.sql`；Compose、Maven 资源、Java 初始化器、契约测试和架构文档均已同步。
- 删除 `docker/clickhouse/init/21-dq-diagnosis-schema.sql`：该文件只有“已迁移到分层 schema”的说明，没有任何 DDL，且无代码或配置引用，属于确认无效的占位文件。
- ClickHouse 日期版本迁移（`docker/clickhouse/migrations/202*.sql`）及 ADR 序号文件保留：它们分别是 Flyway/迁移工具和决策记录的版本标识，不属于初始化目录的可读性问题。
- 修正本轮新增的英文说明性注释，`python tools/quality/source_conventions.py` 通过；初始化路径契约测试 54 项通过，ClickHouse 初始化器测试 4/4 通过，`docker compose --env-file .env config --quiet` 通过。
- 执行 `mvn -pl crypto-api-service -am clean package -DskipTests` 后核验 JAR 仅包含 `BOOT-INF/classes/db/clickhouse/schema-00-layered.sql`，重启 Windows API 并确认 `/actuator/health` 返回 `UP`。清理构建目录避免旧资源因增量复制残留。

### 代码与测试删除边界

本轮仅删除已证明为空且无引用的 ClickHouse 占位 DDL；交易旧表兼容 schema、旧写入器和对应测试仍被 API/Flink/回测链路使用，不能在没有迁移完成证据的情况下删除。仓库未发现 `.bak`、`.old`、临时目录或零字节的其他受跟踪源码/测试文件；`target`、`bin`、`node_modules` 等均为忽略的构建产物，不作为项目源码提交。
