# ADR-0002：AI 能力迁移到 Python Sidecar

| 项 | 值 |
|---|---|
| 状态 | Accepted |
| 实施状态 | 静态迁移完成；真实流量观测与全栈退出验收待完成 |
| 决策日期 | 2026-05-23 |
| 最近源码复核 | 2026-07-30 |

## 上下文

Agent、RAG、评测、结构化输出和 Prompt 实验适合 Python 生态；用户、权限、交易数据、调度、
  主要业务持久化和 WebSocket 属于 Java 业务系统；多轮对话状态与 Agent 生命周期强耦合，归 Sidecar 独占。
  两端各自保留完整 LLM 栈、案例库和同名路由会形成双主实现，
使密钥、失败语义、数据所有权和线上真实路径不可判断。

## 决策

```text
Vue / Python SDK → Java API（认证、公共契约、业务与数据所有权）
                         │
                         ├── Java 确定性能力
                         └── CognitionSidecarGateway → Python Sidecar（AI 编排与 LLM）
                                                        │
                              Java /api/internal/** ◄────┘
```

- Python 拥有 Agent、Prompt、LLM Gateway、Why/CEP 生成、诊断叙事、案例召回编排和报告叙事。
- Java 拥有公共 API、安全、主要业务状态、案例库数据和运行态证据；Sidecar 只拥有
  `cog_chat_session/message` 对话状态，并且只能使用 Java 透传的服务端身份访问。
- Java → Python 只能依赖 `CognitionSidecarGateway`；基础地址、HTTP、超时、令牌和传输指标由
  `CognitionPyClient` 唯一实现。
- Python → Java 只能通过 `integrations/java_api` 的受控内部端口。两个方向分别使用
  `COGNITION_PY_INTERNAL_TOKEN` 与 `JAVA_API_INTERNAL_TOKEN`，不得互作兼容别名。轮换时发送方只使用
  active，接收方临时接受 active 与对应 `*_ROTATION`，并由生产 Secret 三阶段状态机约束 overlap 生命周期。
- Java 降级只允许出现在路由所有权表声明的能力中，且必须是无模型、确定性的保底实现。
- 公共 SDK 只访问 Java API，不得接触 Sidecar 内部令牌或 `/api/internal/**`。
- 新 AI 能力不得加入 Java；Java 确定性业务能力无需为“迁移完整”被强行改写为 Python。

## 2026-07-30 实施结果

| 范围 | 已落地事实 |
|---|---|
| Python 主路径 | Chat/session、Why、CEP compile、DQ/Ops diagnose、月度复盘、brief、叙事聚合 |
| Java 确定性降级 | Why 模板、CEP 受限解析、DQ/Ops 规则、月报模板；不持有模型客户端或 Prompt |
| Java-only | feedback/KPI、CEP dry-run、counterfactual replay/share、scaling |
| 数据所有权 | 案例库由 Java 唯一读写；Sidecar `recall_cases` 经 Java 内部端口读取；对话会话由 Sidecar 唯一读写 |
| 代码结构 | Sidecar 迁入 `src/crypto_cognition_sidecar`；删除重复 `caselib`、`data_access` 和散乱 `routers` 目录 |
| LLM 配置 | Java `LlmGateway`、模型客户端、Prompt、密钥配置和重复告警解释链已删除 |
| SDK | 迁入 `src/crypto_cognition_sdk`，改为 Java 公共 API 客户端，POST 默认不重试 |
| 可观测 | `cognition.sidecar.http.requests{method,route,outcome}` 记录低基数握手/普通请求结果；SSE body 由 `cognition.sidecar.stream.lifecycle{outcome}` 独立记录唯一终态与耗时；响应不再静态冒充已降级 |

## 后果

- 模型供应商、预算、缓存和调用审计只有 Python 一套实现；Java 服务可在不依赖模型 SDK 的情况下构建。
- 跨运行时依赖方向、内部令牌、案例库和对话会话所有权明确，SDK 不再绕过公共认证门面。
- 迁移期仍保留五类确定性降级，发布包体和测试成本尚未完全下降；它们不是第二套 LLM 实现。
- Sidecar 成为关键内部依赖，超时、错误率、混合版本兼容和容量必须进入运行验收。

## 迁移与回滚

迁移按单路由进行：先发布向后兼容的 Sidecar 契约，再发布 Java 调用方，最后删除重复 owner。
若 Sidecar 新版本回归，可回滚 Sidecar 镜像；声明了确定性降级的路由继续服务，无降级的 Chat 路由返回 503，
不得静默切回已删除的 Java Agent/LLM。若跨版本 DTO 不兼容，回滚 Java 与 Sidecar 到上一兼容组合，
不得恢复双写案例库或共用双向令牌。

## 退出条件与未完成项

- [x] 公共 cognition 路由有唯一 owner 和静态跨运行时契约测试。
- [x] Java LLM 客户端、模型密钥配置和重复案例库 owner 已删除。
- [x] Java → Python 收口为单一出站端口，并具备逐路由传输结果指标。
- [ ] 用真实混合流量区分传输失败、结构校验失败和实际 fallback，连续观察低于约定阈值。
- [ ] 在真实模型与数据环境验证超时、预算、缓存、数据缺失和错误响应。
- [ ] 基于观测结果另立删除降级实现的 ADR，包含混合版本、回滚和数据兼容方案。

后 3 项属于真实数据/全栈验收，本轮不作静态完成声明。

## 被拒方案

- 全量保留 Java AI：重复生态建设，迁移无法结束。
- 立即删除所有确定性降级：缺少真实流量和故障观测，风险不可控。
- 两端自由实现同名能力或共享一个内部令牌：无法证明 owner，扩大横向越权范围。
- SDK 直连 Sidecar：绕过 Java 认证、业务错误封装和公共契约治理。

## 复核触发器

- 新增或调整 `/api/cognition/**`、`/api/internal/**` 路由；
- 新增模型供应商、缓存、预算或 Prompt 执行位置；
- 删除任一 Java 确定性降级；
- 案例库、会话或运行态证据的数据所有权变化；
- fallback 连续观测达到删除门槛，或 Sidecar SLO 不满足公共 API 目标。
