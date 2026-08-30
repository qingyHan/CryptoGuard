# 当前工程问题复核与修复结论

日期：2026-08-30

范围：当前工作树中的 Java、Flink、Python Sidecar、前端、数据库初始化、Nginx、CI、脚本、测试与权威文档。

排除：`document/其他` 未读取、未修改。

## 结论

本轮只把能够由当前源码、配置或可重复测试直接证明的问题列为已确认问题；没有把推测性的运行风险当作缺陷，也没有把离线测试冒充生产联调。已确认的本地问题已修复并通过回归门禁。当前仍需真实依赖或部署环境证明的事项单独列在文末。

## 已确认并已落地的修复

| 领域 | 真实问题 | 落地结果 |
| --- | --- | --- |
| 模型工件 | 健康检查只验证文件存在，可能把不可加载或未批准工件报告为就绪；运行资源还可能回到历史模型身份 | 增加严格加载/预测能力探测、唯一 baseline 约束、canonical 模型身份静态契约；门禁不满足时保持 HOLD，不自动晋升 |
| Java/Python 数据契约 | Java 内部数据接口把依赖错误包装为 200，Sidecar 无法区分事实不可用；部分查询未使用 canonical/去重语义 | 依赖失败返回 503，参数错误返回 400，Kline 走 canonical repository，套利/DQ 查询使用 `FINAL`，客户端识别 `available=false`/`error` |
| SSE | 代理缓冲和空闲连接超时会截断长 Agent 流 | Nginx 对精确流路径关闭缓冲/缓存并延长超时；Sidecar 在队列空闲期间发送 SSE heartbeat |
| 指标与分析 | 百分比单位、零值、相关性样本不足和时间顺序处理不一致，可能产生看似有效的错误结果 | 统一百分比点口径，区分 `UNKNOWN/INSUFFICIENT_DATA/UNAVAILABLE`，相关性按时间戳对齐且不再伪造固定相关系数，时间解析拒绝非法回退 |
| CEP | 不支持的自然语言规则可能被编译成虚假的默认规则 | 不支持时显式失败；仅对可解析语法生成确定性规则，超过 24 小时窗口拒绝 |
| ClickHouse 与迁移 | 重放/重复写入可能产生重复 DQ、源健康和套利事实；初始化表形态与仓储查询不一致 | 相关表改为可重放的 `ReplacingMergeTree`，补 canonical migration，读取使用 `FINAL`，保留唯一键语义 |
| PostgreSQL 会话 | 会话迁移会删除旧表并在重复执行时重复写入或破坏恢复 | 改为按 `stepIndex` 幂等合并，保留旧表供独立清理；Sidecar 启动检查采用有限次数指数退避 |
| 限流与认证 | refresh 路径未进入 AUTH 限流；refresh token 可被浏览器持久化；Redis 故障策略不区分保护等级 | refresh 纳入 AUTH；refresh token 改为 HttpOnly Cookie，访问令牌仅内存保存；AUTH/HEAVY 默认 Redis 故障关闭，GENERAL 才允许本地降级 |
| 前端数据状态 | 市场原始数据与列表接口共享缓存键，可能交叉返回错误响应；零值/失败态被渲染成“成功的 0” | 缓存键按接口命名空间隔离；前端保留 `UNKNOWN/EMPTY/UNAVAILABLE` 状态并使用零安全的数值格式化 |
| 工程治理 | CI 通过任意测试文件数量维持“覆盖率”；工具 schema、注释和文档状态可能与代码漂移 | 移除脆弱的文件数量门禁，收紧工具输出 schema，执行源码约定、模型工件、canonical 文档和差异门禁；实施方案和 API 文档同步当前事实 |

## 回归证据

- `mvn -q test`：249 个报告，1,441 项通过，失败 0、错误 0、跳过 0。
- Python Sidecar：163 项通过、13 项按条件跳过，覆盖率 81.57%；跳过项仅依赖真实 PostgreSQL 或实时 LLM。
- 前端：82 个测试文件、415 项单测通过；ESLint、Prettier 和 Vite 生产构建通过。
- 根目录契约：164 项通过。
- `python tools/quality/source_conventions.py --check`、模型严格校验、`tools/Test-CanonicalDocumentation.ps1` 和 `git diff --check` 均通过。

## 尚未宣称完成的运行验收

以下事项不是已确认的本地代码缺陷，当前没有足够的真实环境证据，因此保留为部署验收项：

1. Kafka → Flink → ClickHouse/Redis → Java API → Sidecar 的 Docker 端到端链路、真实交易所新鲜度和长时资源占用。
2. 真实 PostgreSQL 会话/checkpointer 迁移、崩溃接管、取消和 SSE 断线重连。
3. 真实 LLM provider 的超时、限流、脱敏、结构化输出和长期质量评测。
4. 多副本 Kubernetes 的 checkpoint 恢复、网络策略、Secret 轮换、告警送达与容量压测。

这些项目必须在资源允许时按最小拓扑逐阶段执行，并记录健康检查、样本、延迟、错误率、资源占用和清理结果；在此之前不得将 `RUNTIME_PENDING` 改写为运行通过。
