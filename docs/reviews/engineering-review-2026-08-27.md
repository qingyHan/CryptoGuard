# 工程综合复审与修复记录

日期：2026-08-27
范围：当前工作树（Java、Python Sidecar、Flink、前端、脚本、Compose 与测试）
排除：`document/其他` 未读取、未修改。

## 结论

本轮采用“先复现或静态证明，再修改，再回归”的方式。上一轮提出的可在本地验证的问题已逐项确认并完成修复；没有把“搜索不到问题”当作通过，也没有把未连接真实外部依赖的测试当作运行验收。

当前代码通过 Java、Python、前端和根目录契约回归。真实 PostgreSQL、实时 LLM、交易所、长时运行、Docker 全栈和多节点部署仍属于运行环境验收边界，不能由本地离线测试推导为已完成。

## 已确认并已修复的问题

| 问题与证据 | 根因及影响 | 修复与验证 |
| --- | --- | --- |
| 前端设计卫生测试重复递归扫描源码，运行时间随文件数增长，容易触发测试超时 | 每个断言重新遍历同一目录；失败时难以区分代码问题与扫描器成本 | 在 `crypto-frontend/tests/unit/design-hygiene.test.js` 缓存生产源码和样式清单；前端 81 个测试文件、414 项测试通过 |
| Agent、简报、Sidecar 合同和 LLM 请求体没有统一边界 | 大历史、超长消息、工具定义或 metadata 可放大内存、请求体和 token 成本 | API、编排器、LLM schema、Brief/AI contracts 增加长度、数量、序列化大小和数值约束；Python 全量测试通过，覆盖率 81.31% |
| Agent 会话历史无限增长，过期会话没有自动清理 | 历史查询和数据库账本会持续放大，长期运行后影响延迟与存储 | 历史、会话列表、消息列表均有上限；新增事务性 `purge_expired_sessions`，Sidecar 启动后执行并保留活动 turn；相关单测通过 |
| 生产预算 Redis 故障时原逻辑允许继续调用模型 | 预算存储不可用会绕过硬上限，产生不可控费用 | 生产环境预算读取、检查和预留改为 fail-closed；开发环境保留可诊断的 fail-open；预算故障测试通过 |
| Redis/PostgreSQL URL 遇到保留字符时连接串被错误解析 | 密码、用户名或数据库名含 `/`、`?`、`#` 等字符会连接失败或指向错误目标 | 配置层统一 URL 编码并增加保留字符测试；通过 |
| 内部数据接口把非法时间静默改成当前时间 | 调用方传错时间会查询“现在”，造成错误的证据而不是明确失败 | `parseTs` 严格抛出参数错误，各查询 catch 分支重新抛出非法参数；时间负例返回 400；通过 |
| 案例召回向量可注入 `NaN`/`Infinity`，且格式化依赖主机 Locale | PostgreSQL vector SQL 可能收到非法数值；不同 Locale 生成不同小数格式 | 校验 30 维有限数字、数值 `k` 并限制范围，使用 `Locale.ROOT`；通过 |
| 模型命中率输出可能超界或包含非有限浮点数 | `hit_count > sample_count` 或数据库返回 NaN 会产生错误比例和不可序列化 JSON | 命中数限制在样本数范围，平均收益非有限时归零；通过 |
| Flink 扩缩容建议在 Slot 数不能整除上限时可能错误缩容 | 原算法先封顶再向上取整，可得到超过上限；简单向下取整又可能把过载建议从当前并行度降到更小值 | 并行度和 Slot 输入限制为 1–64；整倍数可行时对齐，否则保留硬上限 64。新增 `slots=48` 过载反例，验证结果为 64；全 Maven 测试通过 |
| `redeploy.sh` 默认无条件启动第二个 TaskManager | 低资源本地重部署会超出内存预算，与最小拓扑策略冲突 | 默认只启动 JobManager + 一个 TaskManager；`FLINK_SCALE_WORKER=true` 才显式启用第二个；启动脚本契约通过 |
| 本地 Sidecar 默认资源与 Windows 临时目录假设不稳定 | 多 worker 和固定 Unix 缓存路径会在受限设备或 Windows 下放大资源/路径问题 | 本地最小入口固定单 worker、JVM 低内存参数；磁盘缓存改用系统临时目录；Compose 配置校验通过 |
| 生产 API DTO、KPI、DQ、反馈和简报 metadata 缺少边界 | 未限制的字段可造成日志、数据库、JSON 或下游模型的资源放大 | Java Bean Validation、metadata 序列化上限、计数/比例范围和分页上限已补齐；全 Maven 测试通过 |
| 临时审查标记和无用依赖进入长期源码 | 阶段标签会误导维护者；未使用依赖增加供应链和构建噪声 | 删除临时优先级标记、过期注释和无用历史 HTTP 客户端依赖；标记扫描、源码约定检查和 Python lint 通过 |
| Secret materializer 的失败信息在 PowerShell 输出中无法稳定被自动化识别 | 长消息被 PowerShell 格式化换行，契约测试和运维脚本不能可靠匹配 | 将关键信息前置并保留普通 reconcile、ownership takeover、rollout 等稳定短语；根目录 161 项契约测试通过 |

## 复审时发现并处理的新增真实问题

第一次根目录全量回归只失败 1 项：接管场景要求错误输出包含 `ownership takeover`，但前一版修复消息只保留了普通 reconcile 语义。该失败是真实的接口契约不完整，不是测试误报。最终消息同时表达普通 Secret reconcile 的不可变更边界和显式接管/轮换边界，定向测试及随后完整 161 项测试均通过。

扩缩容测试复核还发现了一个更深的算法反例：`slotsPerTaskManager=48`、当前并行度接近 64 且负载过载时，单纯选择最大整倍数 48 会产生错误缩容。修复为在无法整倍数对齐时保留 64；Flink 并行度不要求是单个 TaskManager Slot 数的整倍数，调度可由多个 TaskManager 承载。

## 尚未宣称完成的事项

以下不是本轮遗漏，而是当前证据不足以声称“已完成”的运行边界：

1. 未启动当前 Compose 全栈。真实 PostgreSQL、ClickHouse、Redis、Kafka、Flink、交易所 WebSocket 和 Sidecar 联调需要设备资源与凭据，当前仅验证 Compose 配置以及离线/模拟依赖路径。
2. Python 全量测试跳过 1 个实时 LLM golden 场景和 11 个需要 `TEST_POSTGRES_DSN` 的真实 PostgreSQL 场景；这些跳过项已由测试输出明确标注。
3. 尚未完成多机器部署、checkpoint 恢复、长时吞吐/延迟、告警送达和真实数据新鲜度验收。
4. `LEGACY_KLINE_SINK_ENABLED` 的双写迁移与 `FLINK_INCLUDE_CEP_JOB` 的可选 CEP 作业保持原有产品策略，没有在缺少数据一致性证据时强行切换或删除。
5. 个别大服务类、历史 reader/双写迁移和宽泛异常降级仍是结构性债务；本轮没有为“看起来复杂”而做无证据的大规模重构，后续应以运行指标和调用关系为依据拆分。

## 验证证据

以下命令均在当前工作树执行：

- `python -m pytest -q`（`crypto-cognition-py`）：通过，覆盖率 81.31%；实时 LLM 1 项、真实 PostgreSQL 11 项按条件跳过。
- `mvn -q test`：通过（全模块）。
- `npm run test:unit -- --run`：81 个测试文件、414 项测试通过。
- `npm run test:e2e:core`：20 项 Dashboard/Market 交互与降级场景通过；后端未启动时确认 WebSocket 失败会回退轮询。
- `npm run test:e2e:journeys`：6 项告警/Copilot 主题与回测/模拟盘旅程通过。
- `npx playwright test tests/e2e/accessibility.spec.js`：4 项登录、注册和数据血缘页面的 WCAG A/AA 自动审计通过。
- `npm run lint:check`：通过。
- `npm run format:check`：全部文件格式匹配。
- `npm run build`：Vite 生产构建通过。
- `python -m ruff check src tests promptfoo` 与 `ruff format --check`：通过，98 个文件已格式化。
- `python tools/quality/source_conventions.py`：通过。
- `python -m pytest tests -q`：161 项根目录契约测试通过。
- `docker compose config --quiet`：通过。
- `git diff --check`：通过。
- 临时标记、已删除的旧事件版本标识、无用历史 HTTP 客户端依赖和 `document/其他` 差异扫描均无命中。

## 后续运行验收顺序

资源允许时应按最小拓扑逐步启动：先 PostgreSQL/Redis/ClickHouse，再 Kafka 与单 TaskManager，随后 API、Sidecar、Collector，最后按需启用第二个 TaskManager、监控和实时 LLM。每一步都应记录健康检查、数据样本、延迟、错误率、资源占用和停止清理结果；在此之前不要把离线绿色测试改写成真实部署通过。
