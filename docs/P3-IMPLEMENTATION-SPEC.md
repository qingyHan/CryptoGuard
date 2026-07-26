# P3 实施规格（单一事实源 / Single Source of Truth）

> 本文件是 P3 阶段的唯一规划与验收入口。P3 不新增按子项拆分的 `P3-*.md`
> 文档；实施记录、当前状态、测试证据和剩余缺口统一收敛到本文。
>
> 当前基线：`17883eb feat: complete P2 alert intelligence and paper trading`。
> P2 事实源继续保留在 `docs/P2-IMPLEMENTATION-SPEC.md` 与
> `docs/P2-RUNTIME-VERIFICATION.md`。

---

## 0. P3 目标

P3 的目标不是继续堆新功能，而是把 P2 后已经可运行、可登录、可演示的平台，
治理成长期可维护、可测试、可审查、可演进的工程系统。

重点范围：

- 前端工程治理：复杂组件拆分、声明式角色守卫、console 收敛、未使用依赖清理。
- 数据契约治理：Kafka DTO round-trip、OpenAPI baseline 与 `API.md` 一致性。
- Flink 与数据质量：迟到数据计数、聚合对账、DQ/quality-gate 可见性。
- 后端职责边界：Repository/Service 先补 characterization tests，再逐步抽出稳定接口。
- Cognition 边界：Python-primary / Java-fallback / Java-only 路由清晰化；Python sidecar 入站鉴权。
- CI 与质量门禁：在现有门禁基础上补契约矩阵、核心 e2e 与数据质量 gate。

## 1. 不可突破红线

- JDK 必须 21：`export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`。
- TDD：行为变化、重构迁移、契约治理必须先补测试或守卫，再改实现。
- P2 成果不回退：前端可打开、可登录；本地最小运行命令仍可通过脚本校验。
- API 无版本号：新增或迁移后的 Java API 仍保持 `/api/{resource}`，禁止 `/api/v1`、`/api/v2`。
- Agent 推理只在 Python：Java 不复活 Agent 推理；Java 只做网关、只读数据服务或确定性 fallback。
- Agent 只建议、不执行：禁止下单、改参数、发消息、资金划转等副作用。
- 模拟盘不接真实下单。
- P3 文档收敛：本文是唯一 P3 入口。

## 2. 治理判定原则

治理不是为了让文件行数变少。行数只能作为定位复杂区域的信号，不能作为拆分是否成功的标准。

是否拆分或迁移，只看：

- 职责边界是否更清楚；
- 测试是否更可控；
- 变更风险是否降低；
- 复用价值是否真实存在；
- 认知负担是否下降；
- 后续演进是否更容易审查。

## 3. 当前事实基线

### 3.1 已确认的 P2 基线

- P2 提交：`17883eb`。
- P2 文档入口：`docs/P2-IMPLEMENTATION-SPEC.md`、`docs/P2-RUNTIME-VERIFICATION.md`。
- P2 收尾验证记录显示：API、前端、Python AI、ClickHouse、默认管理员登录、核心 Flink 作业、本地后端质量门禁均已通过。

### 3.2 当前 P3 高优先缺口

| 优先级 | 缺口 | 当前判断 |
| --- | --- | --- |
| P3-1 | Python sidecar 入站鉴权 | 已落地；`/api/cognition/**` 与 `/ready` 受 `X-Internal-Token` 保护。 |
| P3-1 | Cognition 路由所有权 | 已用 `CognitionRouteOwnership` 固化 Python-primary / Java-fallback / Java-only；Java-fallback 响应已统一暴露顶层 `source` / `fallbackReason`。 |
| P3-1 | Java 直接 LLM legacy | 已默认禁用；`LlmClient` 必须显式设置 `crypto.llm.legacy-java-enabled=true` 且配置 Java 专用凭据后才启用，并已标注为非 Agent legacy 告警归因路径。 |
| P3-2 | 前端低风险治理 | 已落地 `meta.roles` 声明式守卫、移除直接 `lodash-es`、收敛高频基础设施与 Market workspace console。 |
| P3-3 | 前端复杂组件拆分 | `DynamicViewRenderer` 注册表化、KLINE/ORDERBOOK/TRADE_BURST/ONCHAIN_FLOW/COUNTERFACTUAL 纯 helper 第一批已落地；`ChatPanel` 拆分前 characterization tests 已补，会话列表已抽为 `ChatSessionList`，输入区已抽为 `ChatComposer`，ReAct 步骤时间线已抽为 `ChatStepTimeline`，欢迎快捷命令区已抽为 `ChatWelcomePanel`，消息气泡已抽为 `ChatMessageBubble`，加载态气泡已抽为 `ChatLoadingBubble`，消息列表容器已抽为 `ChatMessageList`。 |
| P3-4 | Kafka/Flink 数据质量 gate | 核心 topic DTO round-trip、DWD quality gate 计数、dedup drop、late-event、release-gate 业务输出与聚合对账均已落地。 |
| P3-5 | 后端职责收敛 | `ClickHouseRepository` 的 Kline 查询、24h 统计、open-price、metadata/count、DQ metrics/quarantine、套利 summary/symbol/route/alerts、source health 查询均已迁入包内领域 facade；`ClickHouseRepository` 不再直接拼 SQL，只保留 public 兼容外观。 |
| P3-6 | CI 核心 e2e 门禁 | frontend CI 已加入 mock 化 Playwright 核心 e2e smoke；本地守卫测试固定 workflow 必须运行 `npm run test:e2e:core`，且所有 e2e spec 必须 mock refresh、当前用户与 realtime socket module，避免依赖后端/WS。 |
| P3-7 | API.md / OpenAPI baseline 一致性 | 已新增根目录治理测试，固定 API.md 必须覆盖 6 个 OpenAPI baseline 的精确路径，且 CI script-gates 必须运行根目录治理测试；前端 src/tests 也被守卫禁止出现 `/api/vN/` 路径。 |

## 4. P3 实施顺序

### P3-0：事实源与执行纪律

目标：

- 建立本文作为 P3 单一事实源。
- 将 `plandoc/02-当前问题与优化路线图.md` 的 P3 内容收敛为本文引用。
- 所有 P3 子项的验收记录统一追加到本文第 7 节。

验收：

- [x] 只新增本文一个 P3 入口，不新增分散子项文档。
- [x] 路线图不再保留与当前代码冲突的 P3 细节。

### P3-1：Cognition 边界与 sidecar 入站鉴权

目标：

- Python sidecar 对内部 API 入站请求执行 `X-Internal-Token` 校验。
- `/health` 保持公开，避免容器健康检查误伤。
- `/metrics` 保持公开，避免现有 Prometheus scrape 失效；生产环境仍应依赖网络策略限制可达性。
- `/ready` 与 `/api/cognition/**` 受保护。
- Java → Python 与 Python → Java token 在配置名上先分开；本地 compose 默认仍可共享 `JAVA_INTERNAL_TOKEN`，后续生产可拆为不同 secret。

当前实现：

- Python 入站 token：`COGNITION_PY_INTERNAL_TOKEN`。
- 兼容别名：`PY_SIDECAR_INTERNAL_TOKEN`、`JAVA_API_INTERNAL_TOKEN`。
- Java 回调 token：`JAVA_API_INTERNAL_TOKEN`。
- 请求头：`X-Internal-Token`。

验收：

- [x] 无 token 配置时，受保护路由 fail-closed。
- [x] 配置 token 后，缺失或错误 token 返回 401。
- [x] 正确 token 可访问 `/ready` 与 `/api/cognition/agent/tools`。
- [x] `/health` 与 `/metrics` 保持公开。
- [x] Java cognition 路由所有权表完成，并明确每类路由的迁移/保留策略。
- [x] Java contract test 固定 Agent/Chat 路由必须 Python-primary，且不允许 Java fallback。
- [x] Java-fallback legacy 路由显式暴露 `source=java-fallback` 与 registry 中的 `fallbackReason`，且不改变原 `data` 形态。
- [x] 相关 Python 测试全绿。

### P3-2：前端低风险治理

目标：

- `meta.roles` 声明式角色守卫替代硬编码路径判断。
- 移除未使用直接依赖 `lodash-es`。
- 高频模块 console 收敛到 `devLog` / `devWarn` / `devError`。

验收：

- [x] 路由角色测试覆盖 admin/ops/普通用户。
- [x] `npm run test:unit` 与 `npm run build` 通过。
- [x] 不引入 UI 行为回退。

### P3-3：前端复杂组件职责拆分

顺序：

1. `DynamicViewRenderer` 注册表化。
2. `ChatPanel` 拆会话列表、消息区、输入区、步骤时间线。

验收：

- [x] `DynamicViewRenderer` 注册表化前先补 characterization tests。
- [x] `DynamicViewRenderer` 注册表化后外部 props/data 兜底行为不变。
- [x] `ChatPanel` 拆分前先补 characterization tests。
- [x] `ChatPanel` 拆分后外部 props/events 行为不变。
- [x] 组件测试只增不减。

### P3-4：Kafka/Flink 数据质量契约

目标：

- 核心 topic 的 DTO round-trip 契约测试。
- 迟到数据计数与 DQ 可见性。
- 聚合对账进入本地 quality gate。

验收：

- [x] `crypto-trades`、`crypto-trades-dwd`、`crypto-depth`、`crypto-kline`、`crypto-alerts`、`crypto-arbitrage`、`crypto-trades-dq-quarantine` 均有 round-trip 覆盖。
- [x] late event/drop/quarantine 计数可观测。
- [x] quality gate 不只检查作业 RUNNING，还检查业务输出与聚合对账。

### P3-5：后端职责边界收敛

顺序：

1. `ClickHouseRepository` characterization tests。
2. 抽查询支持类与领域 repository facade。
3. 逐步迁移 `MarketDataServiceImpl`、`AnalysisService`、`DqIncidentMonitorService`。

验收：

- [x] 每次迁移保持旧 public 行为不变。
- [x] 不做一次性大爆炸拆分。
- [x] 每个拆分批次都有独立测试证据。

### P3-6：CI 与核心 e2e 门禁

目标：

- 前端核心 e2e 进入 CI，不再只依赖 unit/build。
- 核心 e2e 使用 mock API / mock WS，不要求后端、Podman 或全量栈启动。
- CI workflow 受本地守卫测试保护，避免后续误删 e2e 步骤。

验收：

- [x] `.github/workflows/ci.yml` 的 frontend job 运行 `npm run test:e2e:core`。
- [x] Playwright CI 前显式安装 Chromium 浏览器依赖。
- [x] core e2e 不保留 `/api/v2/*` mock，继续遵守 API 无版本号红线。
- [x] core e2e mock `/api/auth/refresh`，不依赖本地后端。
- [x] 本地 `npm run test:e2e:core` 通过。
- [x] 所有前端 e2e spec 均 mock `/api/auth/refresh` 与 `/api/auth/me`，避免无后端运行时走 Vite 代理。
- [x] 所有前端 e2e spec 均 mock `sockjs-client` / `stompjs` realtime module，避免无后端运行时触发 `/ws/*` 代理。

### P3-7：API.md 与 OpenAPI baseline 文档契约

目标：

- `crypto-api-service/API.md` 继续作为前后端联调的人类可读权威入口。
- `crypto-api-service/api-baseline/openapi-*-baseline.json` 继续作为 CI 契约门禁的机器基线。
- 用根目录治理测试把两者绑定起来，避免 API.md 与 OpenAPI baseline 漂移。

验收：

- [x] `tests/test_api_docs_contract.py` 校验 6 个 baseline 文件中的每条路径都在 `API.md` 显式出现。
- [x] `tests/test_api_docs_contract.py` 校验 API.md 不重新引入 `/api/v1/` 或 `/api/v2/` 文档路径。
- [x] `tests/test_api_docs_contract.py` 校验 `crypto-frontend/src` 与 `crypto-frontend/tests` 不再使用 `/api/vN/` 路径字面量。
- [x] `.github/workflows/ci.yml` 的 `script-gates` job 运行 `python -m pytest tests -q`。
- [x] `tests/test_ci_workflow_gates.py` 固定 CI 必须执行根目录治理测试，避免后续误删。
- [x] 不新增分散 P3 文档；实施记录继续追加到本文第 7 节。

## 5. Cognition 路由所有权（当前事实）

| Java API | Python sidecar | 当前所有权 | P3 策略 |
| --- | --- | --- | --- |
| `/api/cognition/chat` | `/api/cognition/agent/chat` | Python-primary | 保持 Java 网关转发，不在 Java 复活 Agent。 |
| `/api/cognition/chat/sessions*` | `/api/cognition/agent/sessions*` | Python-primary | 保持会话状态归 Python。 |
| `/api/cognition/why/{alertId}` | `/api/cognition/why/analyze` | Java-fallback legacy | 已统一顶层 `source` / `fallbackReason`；后续触及时可继续评估统一 router。 |
| `/api/cognition/cep/compile` | `/api/cognition/cep/compile` | Java-fallback legacy | 保留确定性 fallback，已显式标注 `source` / `fallbackReason`；不得引入 Java LLM 推理。 |
| `/api/cognition/cep/dryrun` | 无直接同名端点 | Java-only | Flink dry-run 属 Java/Flink 执行边界。 |
| `/api/cognition/sandbox/replay` | `/api/cognition/sandbox/replay` | Java-only legacy | 后续触及时评估迁移，不能混入 Agent 执行副作用。 |
| `/api/cognition/sandbox/share` | 无 | Java-only | 分享/画廊写入属 Java 业务控制面。 |
| `/api/cognition/sandbox/gallery` | 无 | Java-only | 公共画廊读取属 Java 业务控制面。 |
| `/api/cognition/sandbox/gallery/{id}/like` | 无 | Java-only | 点赞写入属 Java 业务控制面。 |
| `/api/cognition/diagnose` | 无 | Java-only legacy | DQ 诊断当前仍在 Java 侧，后续触及时再迁移或标注。 |
| `/api/cognition/ops/diagnose` | 无实际调用 | Java-only legacy | **2026-07-26 更正**：`OpsCopilotService` 只调用 Java `LlmGateway`，从不请求 Python sidecar；原先声明的 pythonPath 是从未发生的主路径，已在 `CognitionRouteOwnership` 中改判 `JAVA_ONLY`。 |
| `/api/cognition/report/monthly` | `/api/cognition/review/monthly` | Java-fallback legacy | 已统一顶层 `source` / `fallbackReason`；后续触及时可继续评估统一 route result。 |
| `/api/cognition/model/*` | 无 | Java-only | 模型治理/漂移属于 Java 业务控制面。 |
| `/api/cognition/dashboard/*` | 无 | Java-only | 用户看板 CRUD 属 Java 业务控制面。 |
| `/api/cognition/feedback`、`/api/cognition/kpi*` | 无 | Java-only | KPI/反馈入库属 Java 业务控制面。 |

代码守卫：

- `crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/CognitionRouteOwnership.java`
- `crypto-api-service/src/test/java/com/crypto/api/cognition/sidecar/CognitionRouteOwnershipTest.java`

## 6. 当前非目标

- 不接真实交易执行。
- 不复活多智能体。
- 不把 api-service 拆微服务。
- 不为 P3 新增大量并行文档。
- 不以文件行数作为治理成败指标。

## 7. 实施记录

### 2026-06-17：P3-0/P3-1 起步

变更：

- 新增本文作为 P3 唯一事实源。
- Python sidecar 新增入站鉴权 middleware。
- `docker-compose.yml` 为 `crypto-cognition-py` 注入 `COGNITION_PY_INTERNAL_TOKEN`。
- Java API 新增 `CognitionRouteOwnership` 路由所有权 registry，固化 Agent/Chat 为 Python-primary。
- `CognitionController` 的 Agent/Chat 转发路径改为从 `CognitionRouteOwnership` 解析，避免 Python sidecar 路径继续散落在 Controller 字符串里。
- `scripts/up.sh` 在全量启动前确保 `.env` 存在且 `JAVA_INTERNAL_TOKEN` 有值，避免 P3-1 入站鉴权导致新环境 compose 变量缺失。

测试：

- `cd crypto-cognition-py && python3 -m pytest tests/test_sidecar_auth.py -q`：6 passed。
- `cd crypto-cognition-py && python3 -m pytest`：89 passed, 1 skipped。
- `mvn -pl crypto-api-service -Dtest=CognitionRouteOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test`：6 passed。
- `mvn -pl crypto-api-service -Dtest=CognitionRouteOwnershipTest,CognitionControllerTest,CognitionOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`：24 passed。
- `mvn -pl crypto-api-service test`：503 passed。
- `python3 -m pytest tests/test_up_script_env_bootstrap.py -q`：1 passed。
- `bash -n scripts/up.sh`：passed。

剩余：

- 当时剩余：Java-fallback 路由响应 `source` / `fallbackReason` 尚未与 registry 一致；该项已在后续 “P3-1 Java fallback 响应来源标记” 小节补齐。

### 2026-06-18：P3-1 Java legacy LLM 默认禁用

变更：

- `LlmClient` 新增 `crypto.llm.legacy-java-enabled` 显式开关，默认 `false`。
- Java 侧即使配置 `crypto.llm.base-url` 与 `crypto.llm.api-key`，也不会默认直连 LLM；必须额外显式打开 legacy 开关。
- `LlmClient` 与 `AlertExplanationService` 注释明确该路径只属于非 Agent legacy 告警归因；Agent/Chat/Why-Engine 推理所有权仍在 Python sidecar。
- `application.yml` 新增 `crypto.llm.*` 配置入口，使用 `CRYPTO_LLM_*` 环境变量，与 Python sidecar 的 `LLM_PRIMARY_*` 分离。
- `.env.example` 标注 Python sidecar owns Agent/Why-Engine LLM reasoning，并新增 Java legacy alert explanation LLM 的独立禁用开关示例。

测试：

- `mvn -pl crypto-api-service -Dtest=LlmClientTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于默认凭据即可启用和缺少 `legacyJavaEnabled` 字段；实现后 3 passed。
- `mvn -pl crypto-api-service -Dtest=LlmClientTest,KafkaConsumerServiceTest,AlertServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`：9 passed。

剩余：

- 当时剩余：Java-fallback legacy 路由的 `source` / `fallbackReason` 仍需统一；该项已在后续 “P3-1 Java fallback 响应来源标记” 小节补齐，且不涉及恢复 Java Agent 推理。

### 2026-06-18：P3-1 Java fallback 响应来源标记

变更：

- `ApiResponse` 新增可选顶层 `source` / `fallbackReason` 字段，用于跨运行时边界审计；未改变既有 `data` 形态。
- `CognitionController` 新增 `javaFallbackSuccess` helper，从 `CognitionRouteOwnership` 读取 Java fallback 路由的 `fallbackReason`。
- `/api/cognition/why/{alertId}`、`/api/cognition/cep/compile`、`/api/cognition/report/monthly` 统一返回 `source=java-fallback` 与 registry 中的 `fallbackReason`。
  > **2026-07-26 更正**：`/api/cognition/ops/diagnose` 当时也在此列，但 `OpsCopilotService` 从不请求 Python，
  > 该路由已改判 `JAVA_ONLY` 并停止返回 fallback 元数据；`javaFallbackSuccess` 现在对非 fallback 路由 fail-fast。
- Agent/Chat Python-primary 转发路径仍由 `CognitionRouteOwnership` 解析；`cep/dryrun`、`sandbox/replay` 等 Java-only 路由不附加 Java fallback 标记。

测试：

- `mvn -pl crypto-api-service -Dtest=ApiResponseTest,CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `ApiResponse` 缺少 `source` / `fallbackReason` / `withFallbackMetadata`，实现后 20 passed。
- `mvn -q -pl crypto-api-service -Dtest=CognitionRouteOwnershipTest,CognitionOpenApiContractTest,ApiResponseTest,CognitionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`：passed。
- `mvn -pl crypto-api-service test`：沙箱内因 `WebSocketAuthIntegrationTest` 启动随机端口被拒绝失败；同一命令在非沙箱权限下重跑 524 passed。

剩余：

- P3-1 的 Java fallback 来源标记已完成；后续若继续统一 route result，需要单独小步并保持 API `data` 兼容。

### 2026-06-18：P3-2 前端低风险治理

变更：

- 路由新增 `meta.roles` 约定，`symbol-management` 声明为 `ROLE_ADMIN`，`storage-governance` 声明为 `ROLE_ADMIN` / `ROLE_OPS`。
- 新增 `canAccessRouteMeta` 纯函数，router 守卫与侧栏菜单共同使用该判定，移除 path 硬编码角色分支。
- 移除前端未使用的直接依赖 `lodash-es`；保留 Element Plus 传递依赖。
- 高频基础设施模块 `request` / `websocket` / `useWebSocket` / `market` 的字面 `console.*` 收敛到 `devLog` / `devWarn` / `devError`。
- 后续增补：`useMarketWorkspace` 也纳入高频日志治理边界，字面 `console.*` 收敛到 `devLog` / `devWarn` / `devError`；相关测试静默预期日志输出，保留行为断言。

测试：

- `npm run test:unit -- src/router/index.test.js`：3 passed。
- `npm run test:unit -- src/views/Layout.test.js`：3 passed。
- `npm run test:unit -- tests/unit/frontend-build-hygiene.test.js`：5 passed。
- `npm run test:unit`：196 passed。
- `npm run build`：passed。

### 2026-06-18：P3-3 DynamicViewRenderer 注册表化第一批

变更：

- 新增 `dynamicViewRegistry.js`，集中管理 Dynamic DSL 视图类型的名称、tag、class 与 chart-backed 标记。
- `DynamicViewRenderer.vue` 的 view type 名称、tag、pulse class 从 registry 读取，移除组件内重复映射。
- `DynamicViewRenderer.vue` 的 DSL JSON 解析异常日志收敛到 `devWarn`。
- 新增组件层 characterization tests，覆盖 `ORDERBOOK_SNAPSHOT` 注册类型渲染与未知类型 JSON 兜底。
- 新增 `dynamicViewKline.js`，将 KLINE 数据提取、summary 与 chart option 构建从组件中抽为纯函数。
- 新增 `dynamicViewOrderbook.js`，将 ORDERBOOK bids/asks 提取、盘口 summary 与深度 chart option 构建从组件中抽为纯函数。
- 新增 `dynamicViewTradeBurst.js`，将 TRADE_BURST 交易提取、时间倒序、主动买卖成交统计与饼图 option 构建从组件中抽为纯函数。
- 新增 `dynamicViewOnChainFlow.js`，将 ONCHAIN_FLOW 转账提取、地址压缩、节点去重、边权计算与 graph option 构建从组件中抽为纯函数。
- 新增 `dynamicViewCounterfactual.js`，将 COUNTERFACTUAL narrative markdown-lite 转换、双轨价格/RSI chart option 与事件剔除点标记从组件中抽为纯函数。
- 新增 `ChatPanel.test.js`，在拆分前钉住会话列表加载/选择、消息区 ReAct steps 与动态视图渲染、普通消息发送、新会话列表刷新、输入区斜杠建议等关键行为。
- 新增 `ChatSessionList.vue`，将会话列表展示、新建、选择、删除事件从 `ChatPanel` 中抽出；父组件继续持有异步状态、API 调用与会话选择副作用。
- 新增 `ChatSessionList.test.js`，覆盖会话元数据渲染、active 状态、空态以及 create/select/delete 事件契约；`ChatPanel.test.js` 改为验证父组件向会话列表传递 props 并响应 select 事件。
- 新增 `ChatComposer.vue`，将输入框、快捷斜杠建议、发送/中止按钮从 `ChatPanel` 中抽出；父组件继续持有草稿持久化、快捷指令选择、发送与中止副作用。
- 新增 `ChatComposer.test.js`，覆盖输入 `v-model`/`input` 事件、send/stop 命令事件、快捷建议展示与 `select-suggestion` 事件契约；`ChatPanel.test.js` 改为验证父组件响应 composer 事件后仍能发送消息和应用斜杠建议。
- 新增 `ChatStepTimeline.vue`，将 Agent ReAct steps/tools/fallback 证据条、步骤详情、Action/Observation 展示与 observation JSON 格式化从 `ChatPanel` 中抽出；父组件只负责把消息上的 steps/fallback 数据传入。
- 新增 `ChatStepTimeline.test.js`，覆盖 steps/tools/fallback 展示、Thought/Action/Observation 渲染、JSON observation 格式化和空 steps 不渲染；`ChatPanel.test.js` 改为验证父组件向 timeline 传递 steps/fallback props。
- 新增 `ChatWelcomePanel.vue`，将欢迎卡片与三类快捷命令入口从 `ChatPanel` 中抽出；父组件只传入命令配置并响应 `apply-command` 更新输入草稿。
- 新增 `ChatWelcomePanel.test.js`，覆盖欢迎文案、快捷命令列表渲染与命令点击事件契约；`ChatPanel.test.js` 增补父组件向 welcome panel 传递命令配置并应用命令的行为断言。
- 新增 `ChatMessageBubble.vue`，将单条消息的 sender 布局、头像、Markdown 渲染、ReAct timeline 组合、Dynamic DSL viewSpec 解析与时间展示从 `ChatPanel` 中抽出；父组件只负责传入 message 与当前 symbol。
- 新增 `ChatMessageBubble.test.js`，覆盖 agent/user 两类消息、Markdown 强调渲染、timeline props、DynamicViewRenderer props、无效/空 viewSpec 不渲染与时间格式化；`ChatPanel.test.js` 改为验证父组件向消息气泡透传 message/symbol。
- 新增 `ChatLoadingBubble.vue`，将长时 ReAct 推理等待态的头像、阶段文案、闪烁点、耗时徽标与动画样式从 `ChatPanel` 中抽出；父组件继续持有计时与阶段推进状态。
- 新增 `ChatLoadingBubble.test.js`，覆盖当前阶段文案、耗时秒数与加载态布局；`ChatPanel.test.js` 增补父组件在 pending 请求期间向 loading bubble 传递 stage/elapsed 的断言。
- 新增 `ChatMessageList.vue`，将消息滚动容器、空会话欢迎入口、消息气泡列表与加载气泡编排从 `ChatPanel` 中抽出；父组件继续持有会话状态、发送流程、快捷命令写入与 loading 计时。
- 新增 `ChatMessageList.test.js`，覆盖空会话 welcome 渲染与命令转发、消息列表透传 symbol、loading stage/elapsed 透传以及面向父组件的 `scrollToBottom` 暴露契约；`ChatPanel.test.js` 改为验证父组件向 `ChatMessageList` 传递 props 并响应 `apply-command`。

测试：

- `npm run test:unit -- src/features/copilot/components/dynamicViewRegistry.test.js`：3 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewRegistry.test.js src/features/copilot/components/DynamicViewRenderer.test.js`：5 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：8 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewOrderbook.test.js`：3 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：11 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewTradeBurst.test.js`：4 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：15 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewOnChainFlow.test.js`：4 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：19 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewCounterfactual.test.js`：3 passed。
- `npm run test:unit -- src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：22 passed。
- `npm run test:unit -- src/features/copilot/components/ChatPanel.test.js`：3 passed。
- `npm run test:unit -- src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：28 passed。
- `npm run test:unit -- src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js`：6 passed。
- `npm run test:unit -- src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：31 passed。
- `npm run test:unit -- src/features/copilot/components/ChatComposer.test.js`：3 passed。
- `npm run test:unit -- src/features/copilot/components/ChatComposer.test.js src/features/copilot/components/ChatPanel.test.js`：6 passed。
- `npm run test:unit -- src/features/copilot/components/ChatComposer.test.js src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：34 passed。
- `npm run test:unit -- src/features/copilot/components/ChatStepTimeline.test.js`：2 passed。
- `npm run test:unit -- src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatPanel.test.js`：5 passed。
- `npm run test:unit -- src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatComposer.test.js src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：36 passed。
- `npm run test:unit -- src/features/copilot/components/ChatWelcomePanel.test.js`：2 passed。
- `npm run test:unit -- src/features/copilot/components/ChatWelcomePanel.test.js src/features/copilot/components/ChatPanel.test.js`：6 passed。
- `npm run test:unit -- src/features/copilot/components/ChatWelcomePanel.test.js src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatComposer.test.js src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：39 passed。
- `npm run test:unit -- src/features/copilot/components/ChatMessageBubble.test.js`：2 passed。
- `npm run test:unit -- src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatPanel.test.js`：6 passed。
- `npm run test:unit -- src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatWelcomePanel.test.js src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatComposer.test.js src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：41 passed。
- `npm run test:unit -- src/features/copilot/components/ChatLoadingBubble.test.js`：1 passed。
- `npm run test:unit -- src/features/copilot/components/ChatLoadingBubble.test.js src/features/copilot/components/ChatPanel.test.js`：6 passed。
- `npm run test:unit -- src/features/copilot/components/ChatLoadingBubble.test.js src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatWelcomePanel.test.js src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatComposer.test.js src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：43 passed。
- `npm run test:unit -- src/features/copilot/components/ChatMessageList.test.js`：4 passed。
- `npm run test:unit -- src/features/copilot/components/ChatMessageList.test.js src/features/copilot/components/ChatPanel.test.js`：9 passed。
- `npm run test:unit -- src/features/copilot/components/ChatMessageList.test.js src/features/copilot/components/ChatLoadingBubble.test.js src/features/copilot/components/ChatMessageBubble.test.js src/features/copilot/components/ChatWelcomePanel.test.js src/features/copilot/components/ChatStepTimeline.test.js src/features/copilot/components/ChatComposer.test.js src/features/copilot/components/ChatSessionList.test.js src/features/copilot/components/ChatPanel.test.js src/features/copilot/components/DynamicViewRenderer.test.js src/features/copilot/components/EvidenceCard.test.js src/features/copilot/components/dynamicViewCounterfactual.test.js src/features/copilot/components/dynamicViewOnChainFlow.test.js src/features/copilot/components/dynamicViewTradeBurst.test.js src/features/copilot/components/dynamicViewKline.test.js src/features/copilot/components/dynamicViewOrderbook.test.js src/features/copilot/components/dynamicViewRegistry.test.js`：47 passed。
- `npm run test:unit -- tests/unit/frontend-build-hygiene.test.js`：5 passed。
- `npm run test:unit -- src/views/Market.test.js src/utils/websocket.test.js src/utils/errorReporter.test.js`：12 passed。
- `npm run test:unit`：221 passed。
- `npm run test:unit`：224 passed。
- `npm run test:unit`：227 passed。
- `npm run test:unit`：229 passed。
- `npm run test:unit`：232 passed。
- `npm run test:unit`：234 passed。
- `npm run test:unit`：236 passed。
- `npm run test:unit`：240 passed。
- `npm run build`：passed。
- `CI=1 npm run build`：passed。

剩余：

- `DynamicViewRenderer` 第一批 DSL 数据适配拆分已覆盖 KLINE、ORDERBOOK、TRADE_BURST、ONCHAIN_FLOW、COUNTERFACTUAL；后续触及时可继续拆模板子组件，但应先补组件级 characterization tests。
- `ChatPanel` 第一阶段拆分已完成：会话列表、输入区、ReAct 步骤时间线、欢迎快捷命令区、消息气泡、加载气泡、消息列表容器已拆出；后续触及时继续以行为边界和测试可控性为准，不以文件行数作为目标。

### 2026-06-18：P3-4 Kafka topic payload contract 第一批

变更：

- `KafkaTopics.TopicContract` 新增 `payloadClass`，让 topic 契约从纯文本 payload 描述升级为可被测试、Release Gate、运行血缘等模块复用的机器可校验契约。
- `crypto-trades`、`crypto-trades-dwd` 绑定 `TradeEvent.class`。
- `crypto-trades-dq-quarantine` 绑定 `DqRejectedTradeEvent.class`。
- `crypto-kline` 绑定 `KlineData.class`。
- `crypto-alerts` 绑定 `AlertRecord.class`。
- `crypto-arbitrage` 绑定 `ArbitrageAlertEvent.class`。
- `crypto-depth` 绑定 `DepthEvent.class`。
- 保持 `crypto-onchain-transfers` 绑定 `OnChainTransferEvent.class`，`crypto-market-stats` 绑定 `Map.class`；未改变现有 lifecycle 语义。
- 新增 `KafkaTopicPayloadContractTest`，先红灯证明 `payloadClass()` 缺失，再验证 7 个 P3-4 核心 topic 的 `payloadClass` 与 `JsonUtil` round-trip。

测试：

- `mvn -pl crypto-common -Dtest=KafkaTopicPayloadContractTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `payloadClass()` 缺失；实现后 2 passed。
- `mvn -pl crypto-common test`：119 passed。
- `mvn -pl crypto-api-service -am -Dtest=ReleaseGateServiceTest,RuntimeLineageServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`：10 passed。

剩余：

- DQ quarantine、dedup duplicate-drop 与 late event 计数已进入可观测指标与测试。
- 本地 quality gate 已从“作业 RUNNING”推进到业务输出与聚合对账；当前仍可继续扩展更多表级对账，但 P3-4 最小验收已覆盖 DWD trade 与 1m Kline。

### 2026-06-18：P3-4 DWD quality gate 计数第一批

变更：

- `DwdEtlJob` 新增 `DqQualityGateMetrics`，集中定义 DWD 清洗入口的可观测计数。
- `TradeQualityGate` 在 Flink runtime metric group 下注册 `dwd_quality_gate` 指标组：
  - `input_total`
  - `passed_total`
  - `quarantined_total`
  - `null_dropped_total`
  - `quarantine_reason.<REASON_CODE>`
- `TradeQualityGate.processElement` 对真实路由结果计数：非空输入计入 input，通过计入 passed，进入隔离 side output 计入 quarantined 与 reason，空事件计入 null dropped。
- `DwdEtlJobTest` 新增计数快照契约，先红灯证明 `DqQualityGateMetrics` 缺失，再验证 accepted/quarantined/null-dropped/reason 计数。

测试：

- `mvn -pl crypto-flink-jobs -Dtest=DwdEtlJobTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `DqQualityGateMetrics` 缺失；实现后 5 passed。
- `mvn -pl crypto-flink-jobs -am test`：common 119 passed；flink 130 passed。

剩余：

- P3-4 最小验收已完成；后续可继续扩展更多表级对账，但不作为 P3-4 阻断项。

### 2026-06-18：P3-4 DWD dedup drop 计数

变更：

- `DwdEtlJob` 新增 `DeduplicationMetrics`，集中定义去重阶段的可观测计数。
- `TradeDeduplicator` 在 Flink runtime metric group 下注册 `dwd_deduplicator` 指标组：
  - `input_total`
  - `passed_total`
  - `duplicate_dropped_total`
- `TradeDeduplicator.processElement` 对真实 keyed state 去重结果计数：非空输入计入 input，首次通过计入 passed，同 key 重复事件计入 duplicate dropped。
- `DwdEtlJobTest` 新增 Flink `KeyedOneInputStreamOperatorTestHarness` 级测试，先红灯证明 `DeduplicationMetrics` 与可测试构造器缺失，再验证同 key 两条交易只输出一条，并记录 input/pass/duplicate-drop 计数。

测试：

- `mvn -pl crypto-flink-jobs -Dtest=DwdEtlJobTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `DeduplicationMetrics` 缺失与 `TradeDeduplicator` 不可测试；实现后 6 passed。
- `mvn -pl crypto-flink-jobs -am test`：common 119 passed；flink 131 passed。

剩余：

- P3-4 最小验收已完成；后续可继续扩展更多表级对账，但不作为 P3-4 阻断项。

### 2026-06-18：P3-4 DWD late event 计数

变更：

- `DwdEtlJob` 的 `DqQualityGateMetrics` 新增 `late_event_total`，计入 `dwd_quality_gate` 指标组。
- late event 语义明确为 Flink event-time 语义：当前 operator watermark 已推进，且 `eventTime < currentWatermark` 时计数。
- late event 只做可观测计数，不改变 DQ quarantine/pass 路由，不额外丢弃数据。
- `TradeQualityGate` 新增测试可注入 metrics 构造器，保持生产路径默认注册 Flink runtime metrics。
- `DwdEtlJobTest` 新增 `ProcessOperator` + `OneInputStreamOperatorTestHarness` 测试，先红灯证明 `lateEventTotal()` 与可注入 `TradeQualityGate` 缺失，再通过推进 watermark 验证晚到事件仍输出且 `late_event_total=1`。

测试：

- `mvn -pl crypto-flink-jobs -Dtest=DwdEtlJobTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `lateEventTotal()` 缺失、metrics 构造器缺 late counter、`TradeQualityGate` 私有不可注入；实现后 7 passed。
- `mvn -pl crypto-flink-jobs -am test`：common 119 passed；flink 132 passed。

剩余：

- P3-4 最小验收已完成；后续可继续扩展更多表级对账，但不作为 P3-4 阻断项。

### 2026-06-18：P3-4 Release Gate 业务输出与聚合对账

变更：

- `ReleaseGateService` 新增 `PipelineOutputCheck`，使 `/api/monitor/release-gate` 不再只依赖 Flink RUNNING/checkpoint。
- 新 gate 检查最近窗口内 `dwd_trade_norm.event_time` 与 `dws_kline_1m.close_time` 均有业务输出。
- 新 gate 使用 `dwd_trade_norm` 最新 `event_time` 与 `dws_kline_1m` 最新 `close_time` 计算 `aggregationLagSeconds`；默认最大允许滞后为 180 秒。
- 当 1m Kline 无近期输出或聚合滞后过大时，release gate 返回 `FAIL`，并在 `failures` 中加入 `pipeline.output`。
- `/api/monitor/release-gate` 响应新增 `pipelineOutput` 字段；已同步 `crypto-api-service/api-baseline/openapi-monitor-baseline.json`。
- `MonitorControllerIntegrationTest` 增补接口 JSON 断言，覆盖 `pipelineOutput.status` 与 `aggregationLagSeconds`。

测试：

- `mvn -pl crypto-api-service -Dtest=ReleaseGateServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `pipelineOutput()` 缺失；实现后纳入后续组合测试。
- `mvn -pl crypto-api-service -Dtest=ReleaseGateServiceTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`：21 passed。
- `mvn -pl crypto-api-service -Dtest=MonitorOpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false test`：1 passed。
- `mvn -pl crypto-api-service test`：沙箱内因 `WebSocketAuthIntegrationTest` 启动随机端口被拒绝（`Operation not permitted`）失败；同一命令在非沙箱权限下重跑 504 passed。

剩余：

- P3-4 验收项已全部完成。

### 2026-06-18：P3-5 ClickHouseRepository characterization 第一批

变更：

- `ClickHouseRepositoryTest` 增补 Kline 查询路径 characterization tests；本批只固定现有行为，不改生产实现。
- 固定 `queryKlineData` 缺省 limit 为 10,000、超大 limit 上限为 50,000。
- 固定 `queryCanonicalKlineData("5m")` 读取 `dws_kline_5m`。
- 固定 unsupported interval 的 `queryLatestCanonicalKline` 回退 legacy `kline_data`，空结果返回 `null`。

测试：

- `mvn -pl crypto-api-service -Dtest=ClickHouseRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`：5 passed。

剩余：

- 继续补齐 `ClickHouseRepository` 其他 public 查询行为 characterization tests。
- characterization 覆盖足够后，再抽查询支持类与领域 repository facade；不得一次性大爆炸拆分。

### 2026-06-18：P3-5 Kline repository facade 第一刀

变更：

- 新增包内 `ClickHouseKlineRepository`，承接 Kline 单条查询、canonical 查询、最新 Kline 批量查询、指定时间偏移查询等 Kline 领域 SQL。
- `ClickHouseRepository` 保持原 public API 不变，对上述 Kline 方法改为薄委托；`MarketDataServiceImpl`、`AnalysisService`、`DqIncidentMonitorService` 等调用方无需跟随改动。
- 删除旧 `ClickHouseRepository` 中已迁出的 Kline row mapper、canonical spec resolver 与 limit helper 残留，避免 facade 与旧实现双轨维护。
- 新增 `ClickHouseKlineRepositoryTest`，先红灯证明 facade 缺失，再固定 canonical 批量最新 Kline 查询使用 `dws_kline_1m`、保留请求顺序，并在 canonical 查询失败时回退 legacy `kline_data`。

测试：

- `mvn -pl crypto-api-service -Dtest=ClickHouseKlineRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `ClickHouseKlineRepository` 缺失。
- `mvn -pl crypto-api-service -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`：7 passed。
- `mvn -pl crypto-api-service -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,MarketDataServiceImplTest,AnalysisServiceTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`：33 passed。
- `mvn -pl crypto-api-service test`：510 passed。

剩余：

- 当时剩余：24h 统计、监控 trend、DQ quarantine、套利查询等仍留在 `ClickHouseRepository`，需继续按 characterization-first 小步迁移；其中 24h/open-price、DQ quarantine、套利查询已在后续小节迁出。

### 2026-06-18：P3-5 Kline 衍生统计迁移

变更：

- `ClickHouseKlineRepository` 继续承接 `query24hStatistics`、`query24hStatisticsBatch`、`queryCanonical24hStatisticsBatch`、`getOpenPriceBefore`、`getOpenPriceBeforeBatch`、`getCanonicalOpenPriceBefore`、`getCanonicalOpenPriceBeforeBatch`。
- `ClickHouseRepository` 保持上述 public 方法签名不变，改为委托 `ClickHouseKlineRepository`。
- 新增 characterization tests：canonical 24h 统计查询失败时回退 legacy `kline_data`；canonical open-price 批量查询失败时回退 legacy `kline_data`。
- 收敛 fallback 日志：open-price fallback 不再打印完整异常栈，避免测试通过但输出像失败。

测试：

- `mvn -pl crypto-api-service -Dtest=ClickHouseKlineRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `queryCanonical24hStatisticsBatch` 与 `getCanonicalOpenPriceBeforeBatch` 缺失；实现后 4 passed。
- `mvn -pl crypto-api-service -Dtest=ClickHouseKlineRepositoryTest,ClickHouseRepositoryTest,MarketDataServiceImplTest,AnalysisServiceTest,DqIncidentMonitorServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`：35 passed。
- `mvn -pl crypto-api-service test`：512 passed。

剩余：

- 当时剩余：监控 trend、DQ quarantine、套利查询、symbol/count 查询等仍留在 `ClickHouseRepository`，需继续按 characterization-first 小步迁移；其中 DQ quarantine、套利查询已在后续小节迁出。

### 2026-06-18：P3 事实复核与 DQ repository facade

复核：

- 重新读取 `docs/P2-IMPLEMENTATION-SPEC.md`、`docs/P2-RUNTIME-VERIFICATION.md`、`document/architecture/crypto-deep-review-2026-06-10.md`、`plandoc/02-当前问题与优化路线图.md` 与 `17883eb`，确认 P3 当前目标仍是工程治理而非新增功能。
- `docs/P2-RUNTIME-VERIFICATION.md` 记录 P2 G0、本地最小栈、登录、API/Python/ClickHouse/Flink 核心作业与本地 backend quality gate 已通过；P3 必须保持这些成果不回退。
- `plandoc/02-当前问题与优化路线图.md` 已明确 P3 细节收敛到本文，且治理不以文件行数为标准。

变更：

- 新增包内 `ClickHouseDqRepository`，承接 DQ 指标趋势、DQ quarantine 摘要、原因/交易所/交易对聚合与隔离事件明细查询。
- `ClickHouseRepository` 保持原 public API 不变，对 DQ public 方法改为薄委托。
- 迁出 DQ aggregate sanitize helper，避免 DQ 空聚合/NaN/Infinity 处理逻辑继续留在大 repository。
- 新增 `ClickHouseDqRepositoryTest`，先红灯证明 DQ facade 缺失，再固定：
  - recent quarantine 摘要在 0 事件时清空 latest/avg/min；
  - quarantine event 查询会归一化 symbol 并将 limit cap 到 500。

测试：

- `mvn -pl crypto-api-service -Dtest=ClickHouseDqRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `ClickHouseDqRepository` 缺失；实现后 2 passed。
- `mvn -pl crypto-api-service -Dtest=ClickHouseDqRepositoryTest,ClickHouseRepositoryTest,DqIncidentMonitorServiceTest,AnalysisServiceTest,AnalysisAdvancedControllerTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`：46 passed。
- `mvn -pl crypto-api-service test`：514 passed。

剩余：

- 当时剩余：监控 source health、套利查询、symbol/count 查询等仍留在 `ClickHouseRepository`，需继续按 characterization-first 小步迁移；其中套利查询已在下一节迁出。

### 2026-06-18：P3-5 Arbitrage repository facade

变更：

- 新增包内 `ClickHouseArbitrageRepository`，承接 `ads_arbitrage_alerts` 相关的 summary、symbol summary、route summary 与 alerts 明细四类查询。
- `ClickHouseRepository` 保持原 public API 不变，对套利 public 方法改为薄委托；`AnalysisService` 与 `ArbitrageController` 调用面无需跟随改动。
- 迁出套利查询里的时间窗口封顶、ClickHouse DateTime 秒级格式化、symbol 归一化、交易所过滤、最小价差百分比换算与 limit cap 逻辑，避免这些领域细节继续留在大 repository。
- 新增 `ClickHouseArbitrageRepositoryTest`，先红灯证明 facade 缺失，再固定：
  - alerts 明细查询会归一化 symbol、保留交易所双边过滤、将 `minSpreadPct` 从百分比换算为比例，并将 limit cap 到 500；
  - symbol summary 查询会将 TopN limit cap 到 20。

测试：

- `mvn -pl crypto-api-service -Dtest=ClickHouseArbitrageRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于 `ClickHouseArbitrageRepository` 缺失；实现后 2 passed。
- `mvn -pl crypto-api-service -Dtest=ClickHouseArbitrageRepositoryTest,ClickHouseRepositoryTest,ArbitrageControllerTest,AnalysisServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`：20 passed。
- `mvn -pl crypto-api-service test`：516 passed。

剩余：

- 当时剩余：监控 source health、symbol/count 查询等仍留在 `ClickHouseRepository`，需继续按 characterization-first 小步迁移；这些查询已在下一节迁出。

### 2026-06-18：P3-5 Metadata 与 Source Health repository facade

变更：

- 新增包内 `ClickHouseMetadataRepository`，承接交易对列表、Kline 总量统计、按交易对 Kline 数量统计。
- 新增包内 `ClickHouseSourceHealthRepository`，承接 `ads_source_health_1m` 趋势查询。
- `ClickHouseRepository` 保持原 public API 不变，对 metadata/count/source-health public 方法改为薄委托。
- `ClickHouseRepository` 不再直接持有 `JdbcTemplate` 字段，不再直接拼 SQL 或调用 `queryForList` / `queryForObject`；当前职责收敛为兼容外观层。
- 新增 `ClickHouseMetadataRepositoryTest` 与 `ClickHouseSourceHealthRepositoryTest`，先红灯证明 facade 缺失，再固定：
  - symbol list 从 `kline_data` 读取；
  - `countKlineBySymbol` 继续使用 `SymbolUtils` 归一化 symbol；
  - source health 查询继续使用调用方传入的 limit。

测试：

- `mvn -pl crypto-api-service -Dtest=ClickHouseMetadataRepositoryTest,ClickHouseSourceHealthRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false test`：先失败于两个 facade 缺失；实现后 3 passed。
- `mvn -pl crypto-api-service -Dtest=ClickHouseMetadataRepositoryTest,ClickHouseSourceHealthRepositoryTest,ClickHouseRepositoryTest,AnalysisAdvancedControllerTest,MonitorControllerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`：34 passed。
- `mvn -pl crypto-api-service test`：519 passed。

剩余：

- P3-5 的 repository 内部职责拆分已完成；`MarketDataServiceImpl`、`AnalysisService`、`DqIncidentMonitorService` 当前仍通过 `ClickHouseRepository` 稳定 public 外观访问 ClickHouse。若后续要让服务层直接依赖领域接口，应单独开小步并先补服务层 characterization tests，不能为了文件行数继续拆。

### 2026-06-18：P3-6 CI 核心 e2e 门禁

变更：

- `.github/workflows/ci.yml` 的 frontend job 新增 `Install Playwright browser` 与 `Core Playwright e2e smoke` 步骤，在 unit/build 后运行 `npm run test:e2e:core`。
- 新增 `tests/test_ci_workflow_gates.py`，固定 CI workflow 必须运行 core e2e、core e2e spec 必须 mock `/api/auth/refresh`，且不得保留 `/api/v2/*` mock。
- `dashboard.spec.js` 与 `market-kline.spec.js` 补齐无后端运行所需的 `/api/auth/refresh` mock，并把旧 `/api/v2/*` mock 收敛为无版本 `/api/*`。
- `market-kline.spec.js` 的 Kline 选择用例改为点击 ETH 卡片内真实的 “查看K线图” action，避免点击默认已选中的 symbol 文本导致没有新请求。
- `market price display` 用例复用现有 realtime socket module mock，避免把预期外的 `/ws/info` 代理 502 误判为业务 JS 错误。
- 后续补强：`auth-and-preference.spec.js`、`backtest-run.spec.js`、`data-lineage.spec.js` 也补齐 `/api/auth/refresh`、`/api/auth/me` 与 `sockjs-client` / `stompjs` mock，使全部 5 个 e2e spec 都能后端无关运行。

测试：

- `python3 -m pytest tests/test_ci_workflow_gates.py -q`：先失败于 workflow 缺少 e2e、core spec 缺少 refresh mock 且残留 `/api/v2/*`；实现后 3 passed。
- `npx playwright test tests/e2e/market-kline.spec.js -g "clicking a symbol row triggers kline API request"`：修正选择器后 1 passed。
- `npm run test:e2e:core`：沙箱内因 Vite 监听 `127.0.0.1:38075` 被拒绝失败；非沙箱权限下重跑 18 passed。
- `python3 -m pytest tests/test_ci_workflow_gates.py -q`：后续补强先失败于 3 个非 core e2e 缺 refresh/current-user/realtime mock；实现后纳入根目录治理测试通过。
- `npx playwright test tests/e2e/auth-and-preference.spec.js tests/e2e/backtest-run.spec.js tests/e2e/data-lineage.spec.js`：14 passed。

剩余：

- P3-6 最小验收已完成；若后续要加入全栈 e2e，应单独作为夜间/手动任务，避免把常规 CI 绑定到 Podman 资源。

### 2026-06-18：P3-7 API.md 与 OpenAPI baseline 一致性守卫

变更：

- 新增 `tests/test_api_docs_contract.py`，读取 `crypto-api-service/api-baseline/openapi-*-baseline.json`，要求每条 baseline 路径都在 `crypto-api-service/API.md` 中显式出现。
- `tests/test_api_docs_contract.py` 同时固定 API.md 不得记录 `/api/v1/` 或 `/api/v2/` 文档路径，延续 API 无版本号红线。
- `tests/test_api_docs_contract.py` 后续补强：扫描 `crypto-frontend/src` 与 `crypto-frontend/tests`，禁止任何 `/api/vN/` 字面量；先红灯命中 3 个非 core e2e 旧 mock，随后改为无版本路径。
- `.github/workflows/ci.yml` 的 `script-gates` job 新增 `Repository governance tests`，运行根目录 `python -m pytest tests -q`。
- `tests/test_ci_workflow_gates.py` 增补 CI workflow 守卫，避免根目录治理测试被后续误删。
- `API.md` 的 OpenAPI 章节新增 baseline 精确路径清单，并补充 `ApiResponse` 可选 `source` / `fallbackReason` 字段说明。

测试：

- `python3 -m pytest tests/test_ci_workflow_gates.py tests/test_api_docs_contract.py -q`：先失败于 CI 未运行根目录治理测试、API.md 缺少 baseline 精确路径。
- `python3 -m pytest tests/test_ci_workflow_gates.py tests/test_api_docs_contract.py -q`：实现后 6 passed。
- `python3 -m pytest tests -q`：7 passed。
- `python3 -m pytest tests/test_ci_workflow_gates.py tests/test_api_docs_contract.py -q`：后续补强后 10 passed。
- `git diff --check`：exit 0；仅提示两个既有前端 e2e 文件 CRLF 将按 Git 规则转换为 LF。
- `find docs -maxdepth 1 -name 'P3*.md' -print`：仅 `docs/P3-IMPLEMENTATION-SPEC.md`。

剩余：

- P3-7 后续验收以根目录治理测试与全文档收敛检查为准；不得为该项新增分散 P3 文档。

### 2026-06-18：P3 收束验证矩阵与 P3-0/P3-1 复核

复核：

- P3-0 文档收敛仍成立：`find docs -maxdepth 1 -name 'P3*.md' -print` 仅输出 `docs/P3-IMPLEMENTATION-SPEC.md`。
- P3-0 API 无版本号前端守卫仍成立：`rg -n "/api/v[0-9]+/" crypto-frontend/src crypto-frontend/tests` 无匹配。
- P3-1 边界仍成立：Python sidecar 入站鉴权、Cognition route ownership、Java legacy LLM 默认禁用、Java fallback 来源标记均已被单元/契约测试和 Java reactor 覆盖。
- `git diff --check` exit 0；仅提示部分 e2e 文件 CRLF 会按 Git 规则转换为 LF，不是空白错误。

最终验证：

- `python3 -m pytest tests -q`：11 passed。
- `cd crypto-frontend && npm run test:unit`：240 passed。
- `cd crypto-frontend && npm run build`：passed。
- `cd crypto-frontend && npx playwright test tests/e2e/auth-and-preference.spec.js tests/e2e/backtest-run.spec.js tests/e2e/data-lineage.spec.js`：14 passed。
- `cd crypto-frontend && npm run test:e2e`：32 passed。
- `cd crypto-cognition-py && python3 -m pytest`：89 passed, 1 skipped。
- `cd crypto-cognition-sdk && python3 -m pytest tests/ -q`：7 passed。
- `export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home && mvn -pl crypto-common test`：119 passed。
- `export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home && mvn -pl crypto-api-service,crypto-collector,crypto-flink-jobs,crypto-cognition -am test`：524 passed，reactor BUILD SUCCESS。

结论：

- P3-0/P3-1 已完成并通过回归；P3 后续子项也已按本文验收矩阵收束。
- 本轮未启动 Podman；前端 e2e 全部使用 mock API / mock realtime module 运行。
- 本轮未提交 Git；提交前仍需按最终工作区状态重新查看 diff 与 staged 范围。
