# Windows 受限资源真实运行审查（2026-08-21）

> 环境：Windows 11、Docker Desktop 约 3.8 GiB 内存上限、宿主机约 15.2 GiB 内存
> 原则：同一阶段只运行一个应用实现；数据服务按依赖分组启动，验证后立即停止；业务数据卷保留。
> 结论：前端、API、采集、Kafka/Flink/CEP、MySQL/ClickHouse/Redis/PostgreSQL 与 Python AI Sidecar 均完成了真实运行验证。

本文记录的是本次实际命令、进程、HTTP 响应、Kafka offset、Flink REST 状态和测试结果，不把配置存在或容器曾创建当成“运行成功”。

## 1. 最终结论

| 范围 | 真实验证结果 | 资源策略 |
| --- | --- | --- |
| 前端 | Windows Vite 5173；亮/暗主题、侧栏展开/收起、菜单、提示、退出弹窗、移动导航与 WCAG 自动审计通过 | 只保留 Windows Vite，Docker 前端不运行 |
| Java API | Windows 当前 JAR 启动；readiness `UP`；真实管理员登录以及 `auth/me`、market、alerts、lineage 均返回 200 | `-Xmx640m`，验证后停止 |
| Collector | 3 个交易所连接，25 秒内处理 1,687 条消息；`crypto-trades` offset 增加 1,694 | `-Xmx384m`，关闭 depth/leadership/lakehouse，验证后停止 |
| Kafka | 迁移到持久卷后原 offset 保留；堆由默认高占用收敛到 `-Xms256m -Xmx512m` | 仅采集/Flink 阶段运行 |
| Flink | 7 个核心作业和 1 个真实 CEP 作业全部 RUNNING；全部 operator task RUNNING；每个作业至少 1 次成功 checkpoint、0 次失败 | 1 JM + 1 TM、8 slots；第二 TM 改为 `scale` profile |
| MySQL | 旧无版本库经备份、受控 adoption、Flyway baseline `20260810.99` 和 V20260811 后可被当前 API 使用 | 仅 API/Flink 阶段运行 |
| ClickHouse | 24.11 真实执行 20–24 号 schema 和 init 成功 | 仅相应阶段运行 |
| Python AI | Windows Python 3.12 venv 启动 FastAPI；PG 会话迁移、health、metrics、鉴权与无 LLM 降级诊断通过 | 单 worker，约 93 MiB 工作集，验证后停止 |

## 2. 前端审查证据

本次不是只看截图。自动化真实点击了菜单、主题切换、侧栏收起、提示入口、退出确认与取消、移动导航、回测提交、交易对偏好、行情选择和血缘 Graph/Sankey 切换。

- ESLint：通过，0 warning。
- Prettier：通过。
- Vitest：83 个文件、417 条用例全部通过。
- Vite production build：2,535 个模块成功构建。
- Playwright：48 条场景；默认回归 47 通过，真实 API 专项 1 条按开关跳过；真实 API 冒烟已另行通过。
- Axe：登录、注册、Dashboard 和数据血缘亮/暗代表态未发现 WCAG A/AA 自动规则违规。
- 视觉基线：数据血缘页统一 PageShell 顶部间距后重新审查实际/期望/差异图，确认新布局与其他工作台一致后更新基线并复测。
- 视觉稳定性：定位到 Axe/Playwright 会滚动 `el-main` 内部容器 49 px；产品路由现复位内部滚动，截图 helper 也显式归一化到页首，专项连续 3 次和完整套件均稳定通过。

侧栏在亮/暗模式下保持固定深色是有意的 B2B 导航 rail 设计：主题切换作用于主工作面与语义表面，不要求导航 rail 反转为浅色。实际缺陷是收起态菜单触发区没有占满 rail，导致图标视觉偏移；现已用完整宽度触发区和统一 active marker 修复，浏览器测得中心偏差不超过 1 px。

关键截图位于 `crypto-frontend/output/playwright/frontend-shell-audit-2026-08-21/`。

## 3. 数据与流处理真实链路

### 3.1 Collector → Kafka

Windows 当前 Collector JAR 在独立阶段启动，健康状态为 `UP`，角色为 `STANDALONE`，连接数为 3。25 秒观察窗口内：

```text
messagesProcessed: 0 -> 1687
crypto-trades end offset: 1,961,610 -> 1,963,304
delta: 1,694
```

因此可以确认不是仅建立 WebSocket，而是有真实事件进入 Kafka。

### 3.2 Kafka → Flink → ClickHouse/Redis

在一个 TaskManager、8 个 slot、默认并行度 1 的受限配置下，以下作业真实运行：

1. Trade Ingest
2. DWD ETL
3. Kline Aggregation
4. Feature Snapshot
5. DQ Diagnostic
6. Trust Score Rolling
7. Cross Source Validator
8. CEP Rule Runtime `btc-drop-volume@v1`

7 个核心作业先占用 7 个 slot，CEP 使用最后 1 个 slot。Flink REST 返回全部 job/operator 为 RUNNING，每个作业至少完成一次 checkpoint 且失败数为 0。CEP 因此不是“项目里有类或规则文件”，而是规则已提交并在 Flink 2.0 runtime 中执行。

修复的运行问题包括：

- 命名 checkpoint/savepoint 卷归属 root，Flink 无法写入；新增一次性 root init 将目录交给 `flink-user`。
- 挂载 `config.yaml` 覆盖镜像默认配置，Java 21 module opens 丢失并遮蔽原始异常；现完整保留所需 opens。
- 默认第二个 TaskManager 会额外启动 JVM；现放入显式 `scale` profile。
- Kline 作业并行度未独立透传；现由 Compose → submitter → CLI 单链路配置。

## 4. 数据库兼容与迁移

### 4.1 ClickHouse 24.11

`evaluated_at` 是 `DateTime`，原脚本却调用只适用于 `DateTime64` 的 `toUnixTimestamp64Milli`，真实 migrator 会失败。现改为：

```sql
toInt64(toUnixTimestamp(evaluated_at) * 1000)
```

20–24 号 schema 与 init 在 ClickHouse 24.11 上重新执行成功，并加入仓库级回归契约。

### 4.2 MySQL 旧库 adoption

现有卷含 17 张旧表但没有 Flyway history，既不能假装是全新库，也不能直接把当前 migration 从头重放。处理过程：

1. 先生成并校验备份 `deploy/reports/crypto-analysis-pre-flyway-baseline-20260821.sql`。
2. 两次不匹配的 baseline 尝试都立即停止，并从同一备份完整恢复，未保留半迁移状态。
3. 新增显式、带备份前置条件的 adoption 工具。
4. 以累积基线 `B20260810_99__baseline_schema.sql` 对齐真实结构，记录 baseline `20260810.99`。
5. 应用 V20260811，当前 API schema health 通过。

备份 SHA-256：`CCC7B0ED0F6F46D51F15DD9AEA76189A2E527EB245F2E7F8AC1166A019ED10D9`。恢复后关键表行数与备份前一致。

## 5. API 与 Spring 真实启动问题

当前 JAR 首次启动暴露了多个 Spring bean 同时存在生产构造器和测试构造器、却没有标注注入构造器的问题。Spring 因而尝试寻找不存在的无参构造器。已为以下生产构造器增加 `@Autowired`，并新增扫描全部 Spring stereotype 的架构契约：

- `FundingRateHistoryService`
- `BinanceFundingRateSource`
- `CorsConfig`
- `AlertNotificationDigestService`
- `ModelTrainingGovernanceService`

MySQL adoption 完成后，readiness 从依赖未就绪的 503 转为 200/UP，真实登录和 4 组核心读接口通过。

API Docker 镜像最初无条件安装模型训练 Python/NVIDIA 运行时，即使 `CRYPTO_MODEL_TRAINING_ENABLED=false`；真实构建下载数百 MiB 后还遇到依赖 hash 不一致。现已拆为两个明确 target：Compose 默认使用最终的 `api-runtime` 纯 Java 镜像，只有显式选择 `model-training-runtime` 才安装训练工具链。默认镜像真实构建和容器 smoke 通过，大小约 300 MB，且已确认镜像中不存在 `python3`、当前 JAR 可读。可选训练 target 仍应在具备稳定大文件依赖源的 CI 中独立构建，不再阻塞在线 API 镜像。

## 6. Python AI Sidecar 的 Windows 兼容与真实结果

仓库内原 `.venv` 是 macOS 结构（只有 `bin/`），不能在 Windows 复用。为此使用根目录 gitignored 的 `.venv/cognition-win`，并新增 `Start-LocalCognitionConstrained.ps1`：

- 只启动一个 Uvicorn worker；
- 只暴露本地 PG/Redis/ClickHouse 主机端口；
- 不继承 LLM provider/key，避免真实调试误调用外部模型；
- Java、Kafka、MySQL、Flink 和 Docker 前端保持停止。

真实结果：`/health` 200/UP、`/metrics` 200、无内部令牌访问 `/ready` 返回 401；携带正确内部令牌时 readiness 明确报告 LLM 未配置；DQ 诊断走开发态受控降级并输出合法枚举。

进一步运行 PostgreSQL 并发集成测试时发现并修复：

1. 阻塞式 `pg_advisory_lock` 与 `CREATE INDEX CONCURRENTLY` 形成真实死锁；改为 `pg_try_advisory_lock` 有界轮询。
2. asyncpg 未为 JSON/JSONB 注册 codec，旧步骤迁移后读回字符串；现为每个池连接注册 JSON codec。
3. 建表事务依赖连接池 reset 隐式回滚，不利于理解和异常清理；现用 `AsyncExitStack` 显式管理事务生命周期。

修复后在独立 PostgreSQL 测试库执行 Sidecar 全量回归：238 条通过、1 条跳过；唯一跳过项是必须显式提供外部 LLM 凭据的 live golden set。事务生命周期重构后又单独复跑 PostgreSQL 并发/租约集成用例，11 条全部通过。临时数据库 `crypto_analysis_test_runtime` 随后已删除。

## 7. 资源与最终运行态

验证按阶段切换，没有同时运行全栈：

```text
Frontend: Windows Vite only
API stage: MySQL + ClickHouse + Redis + PostgreSQL + Kafka + Windows API
Flink stage: Kafka + MySQL + ClickHouse + Redis + 1 JM + 1 TM
Collector stage: Kafka + ClickHouse + Redis + Windows Collector
AI stage: PostgreSQL + ClickHouse + Redis + Windows Python Sidecar
```

最终交付态只保留 Windows Vite 5173 这一项应用进程。所有 Docker 项目容器停止，项目镜像和持久数据卷保留；需要真实后端时再按阶段启动，不使用无差别 `docker compose up`。

Windows IP Helper 中还存在三条历史 WSL `portproxy`（`6123`、`8081`、`9092`，目标 `172.29.245.84`）；对应目标已离线且没有 Docker 容器在运行，但规则仍会显示为系统监听。当前非管理员会话无法删除，已确认 `netsh interface portproxy delete ...` 返回“需要提升权限”，没有绕过权限强行修改系统配置。

## 8. 可复验入口

- `deploy/scripts/Start-LocalApiConstrained.ps1`
- `deploy/scripts/Start-LocalCollectorConstrained.ps1`
- `deploy/scripts/Start-LocalCognitionConstrained.ps1`
- `deploy/scripts/Invoke-LegacyMysqlFlywayAdoption.ps1`
- `crypto-frontend/tests/e2e/frontend-shell-audit.spec.js`
- `crypto-frontend/tests/e2e/real-runtime-smoke.spec.js`
- `tests/test_architecture_contract.py`
- `tests/test_infra_config_contract.py`

自动化通过不等于生产就绪。仍需在目标 macOS/Windows 设备完成人工读屏、长连接与长数据压力测试，并在稳定依赖源中单独验证可选的 `model-training-runtime` 大型镜像。

仓库级 CI 同口径门禁（排除两个单独执行的 PowerShell 行为文件）为 128 条全部通过；两组 PowerShell 行为用例已在同轮完整仓库运行中通过。源码命名、中文注释与跨运行时边界检查通过。

## 9. 2026-08-22 最终合并审查

### 9.1 前端真实浏览器验收

最终审查保持 Docker 项目容器全部停止，只使用 Windows Vite `http://127.0.0.1:5173`，避免同一前端在宿主机和容器中重复运行。审查覆盖以下连续用户链路：

1. 登录页进入本地演示模式，并抵达仪表盘。
2. 浅色主题、展开侧栏下检查导航、信息层级、数据质量状态和主内容布局。
3. 收起侧栏，检查图标水平居中、悬浮提示和内容区自适应。
4. 切换深色主题，检查侧栏、弹层、卡片、图表和文本对比度。
5. 逐页验证市场、告警、分析、数据血缘、回测、模拟交易、策略、套利、数据治理与币种管理的核心交互和反馈状态。
6. 打开退出确认框，检查遮罩、键盘焦点、取消和确认行为。

本轮修复了数据质量面板直接显示内部状态码和 `releaseGateDqQuarantine=missing` 的问题，统一映射为用户可理解的中文状态、原因和托管动作；同时让主题菜单完全退出后再进行截图断言，排除了动画残影造成的伪视觉缺陷。当前运行截图保存在 `crypto-frontend/output/playwright/frontend-shell-audit-2026-08-21/`，该运行产物已由 `.gitignore` 排除。

前端最终门禁结果：

- ESLint、Prettier、生产构建全部通过，构建共转换 2,517 个模块。
- Vitest 共 81 个测试文件、413 条用例全部通过。
- Playwright 共发现 48 条用例，47 条通过、1 条按设计跳过。跳过项为需要真实 API 密码的 `real-runtime-smoke`；同一真实链路已在本报告前述分阶段运行中通过。

### 9.2 代码与测试精简

以静态引用扫描、构建和全量测试作为删除前提，完成以下仓库卫生处理：

- 删除已被正式 API 契约测试取代的 `contract.template.js`，以及无生产引用的 `risk.js`、`useSymbols.js`、旧断点样式、时间范围选择器和统计展示组件。
- 同步删除仅验证上述废弃实现的过时测试，并更新前端构建/设计卫生测试清单。
- 删除 13 个仅透传单个组件的 `*Page.vue` 包装层和冗余布局包装层，路由视图直接使用对应 Workspace，降低无行为抽象层级。
- 删除无调用方的兼容导出，保留仍代表有效后端能力、但暂未暴露到界面的 API，避免把“当前未用”误判为“业务过时”。
- 删除误入工作区的 `dist-check` 构建目录和 4 个 Maven `dependency:list` 生成文件，并加入精确忽略规则；这些内容均可由构建工具重建，不属于源码。

### 9.3 最终跨栈门禁

最终提交前的真实结果为：

| 范围 | 结果 |
| --- | --- |
| 前端单元测试 | 413/413 通过 |
| 前端浏览器测试 | 47 通过、1 按设计跳过 |
| 根目录 Python 契约测试 | 161/161 通过 |
| Maven 多模块测试 | 1,386/1,386 通过，0 failure、0 error |
| AI Sidecar | 227 通过、12 跳过；覆盖率 81% |
| AI PostgreSQL 集成测试 | 本轮前置真实环境已复跑，11/11 通过 |

AI Sidecar 的 12 条跳过由运行条件决定：1 条需要显式外部 LLM 凭据，11 条需要 PostgreSQL 集成 DSN；后 11 条已经在本轮前置的独立真实数据库阶段全部通过并完成临时库清理。因此这里没有把条件性跳过伪装成已在当前无容器阶段执行。

最终自动化证据不能替代人工读屏、不同 GPU/缩放比例下的长期视觉观察，也不能证明可选大型模型训练镜像在所有网络环境均可构建；这些边界已明确保留，不影响当前源码、默认运行链路和受限资源调试结论。
