# ADR-0003：认知 HTTP 适配层不拥有查询与诊断策略

| 项 | 值 |
|---|---|
| 状态 | Accepted |
| 实施状态 | Completed（离线架构与契约） |
| 日期 | 2026-07-30 |

## 上下文

`CognitionController` 曾达到 2,087 行，同时持有 HTTP 路由、ClickHouse SQL、KPI 口径归一化、
LLM DQ 响应解析和规则降级。第一次下沉虽然让控制器降到约 658 行，却产生了 1,380 行的
`CognitionKpiQueryService`：传输层问题消失了，但 feedback、agent、decision-quality、paper-trading
四类独立事实源仍在同一类中共同变化。

## 决策

1. `CognitionController` 只承担 HTTP 参数/响应、认证上下文和公共路由适配；
2. `CognitionKpiQueryService` 只组合四个指标族的投影，不持有 SQL、`JdbcTemplate` 或 scope 规则；
3. ClickHouse 查询按变更原因拆为 `FeedbackKpiQuery`、`AgentExperienceKpiQuery`、
   `DecisionQualityKpiQuery`、`PaperTradingKpiQuery`；
4. 每个 query provider 自己拥有 SQL、输入归一化、缺表/空结果和本指标族的就绪语义；
5. DQ 的跨运行时调用、结构化响应校验和确定性降级由 `DqDiagnosisService` 负责；
6. LLM 输出必须满足受控 cause/action 枚举、0–1 confidence 和非空 reason，否则不得进入公开响应；
7. 架构门禁禁止 SQL 回流控制器或聚合服务，并锁定四个 provider 的存在。

## 实施结果

| 组件 | 行数 | 单一职责 |
|---|---:|---|
| `CognitionController` | 639 | HTTP 门面与公开契约 |
| `CognitionKpiQueryService` | 162 | 聚合四类查询结果 |
| `FeedbackKpiQuery` | 73 | 决策反馈指标 |
| `AgentExperienceKpiQuery` | 157 | Agent 对话与告警简报质量 |
| `DecisionQualityKpiQuery` | 584 | 建议级闭环、范围与就绪判定 |
| `PaperTradingKpiQuery` | 489 | 累计快照与 fixed-horizon 指标 |
| `DqDiagnosisService` | 80 | DQ 响应约束与规则降级 |

行数是复核信号，不是拆分目标；两个较大的 provider 保留在一起，是因为 SQL 投影、scope 和 readiness
共同构成同一指标口径，继续按固定行数拆分会割裂可验证的不变量。

## 后果

- 修改模拟盘指标不会触碰决策质量 SQL，聚合服务也不再依赖数据库实现。
- provider 可独立做数据库契约与失败降级测试；控制器测试只验证公开投影。
- 当前响应 DTO 仍是跨指标族的宽对象，聚合 builder 较长；在公共 API 未版本化前保留它以避免破坏兼容。
- 新增第五类事实源时必须新增 provider，不得把 SQL 追加到聚合服务。

## 迁移与回滚

迁移不改变 `/api/cognition/kpi` 路径、查询参数或响应字段。回滚只能回滚四个 provider 与聚合装配的
完整变更，同时保留“控制器无 SQL”的门禁；不得把查询或诊断策略粘回控制器。若单个事实源故障，
该 provider 按原语义降级为空指标，其他指标族继续返回。

## 被拒方案

- 仅把私有方法移到 controller helper：隐藏代码量，没有应用服务边界。
- 把 1,380 行原样改名为 repository：依然是四个变化原因的巨型类。
- 按固定行数拆 SQL builder：破坏 scope、投影和 readiness 的原子语义。
- 保留任意 LLM JSON 给调用端判断：把不可信模型输出变成稳定 API 事实。

## 复核触发器

- 新增第五类独立 KPI 事实源或 provider 出现第二个消费者；
- 任一 provider 同时拥有两个可独立发布的指标口径；
- `CognitionKpiQueryService` 再次依赖 `JdbcTemplate`/SQL，或控制器超过 800 行；
- 公共 KPI DTO 需要版本化，或 DQ 诊断词汇/处置动作需要版本化。
