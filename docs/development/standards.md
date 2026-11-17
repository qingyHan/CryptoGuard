# CryptoGuard 统一开发规范

本文定义新增与修改代码必须遵守的仓库级约定。命名服务于跨语言可检索性，注释服务于业务语义；
不得用拼音、含糊缩写或无意义的 `utils/common/helper` 目录隐藏职责。

## 1. 语言与注释

- 说明性注释、文档字符串和 Javadoc 使用简体中文；类名、函数名、协议字段、标准技术名词保留英文。
- 标识符一律使用英文，不使用中文标识符或拼音。日志面向项目维护者时使用中文，稳定原因码使用英文枚举。
- 注释解释“为何如此、边界和失败语义”，不复述代码；阶段横幅、版本流水账和已失效迁移说明应删除。
- `noqa`、`type: ignore`、`nosec`、格式化指令等机器指令可保留英文，但必须缩小到具体规则。

## 2. 命名

| 对象 | 规则 | 示例 |
|---|---|---|
| Java 类型/文件 | `UpperCamelCase`，文件与主类型同名 | `DecisionQualityKpiQuery.java` |
| Java 方法/变量 | `lowerCamelCase`，动词开头，布尔值用 `is/has/can` | `querySourceBreakdown` |
| Java 包 | 全小写，按领域与适配层组织 | `service.kpi`、`cognition.outbound` |
| Python 模块/函数/变量 | `snake_case` | `report_aggregation.py`、`recall_cases` |
| Python 类型 | `CapWords` | `CognitionClient` |
| React 组件/文件 | `UpperCamelCase`（`.tsx`），领域/工具模块 `kebab-case.ts`（详见 `docs/frontend-rebuild/05-工程规范.md`） | `PriceChart.tsx`、`chart-model.ts` |
| 配置/环境变量 | 小写点分层 / `UPPER_SNAKE_CASE` | `cognition.py.base-url` / `COGNITION_PY_INTERNAL_TOKEN` |

缩写按普通单词参与命名：`HttpClient`、`DqDiagnosisService`，不使用 `HTTPClient` 或同一概念多种拼写。
公开 JSON 字段延续现有 `lowerCamelCase` 契约；Python 内部使用 `snake_case` 并在契约层转换。

## 3. 文件与目录

- Java 依赖方向为 `controller/adapter → application service → repository/outbound port`；控制器不持有 SQL。
- Python Sidecar 必须使用 `src/crypto_cognition_sidecar` 布局；`api`、`integrations`、领域能力和
 `observability` 分离，不恢复顶层 `app`、`data_access` 或 Python 自有 `caselib`。
- SDK 必须使用 `src/crypto_cognition_sdk` 布局，只访问 Java 公共 API，不发送内部令牌。
- 测试文件按被测行为命名；`test_legacy_*` 只能用于真实兼容契约，不得成为长期垃圾桶。
- 新文件应只有一个主要变更原因。超过 400–500 行或函数超过 40–60 行是评审信号，必须说明为何不能按职责拆分。

## 4. Java ↔ Python 边界

- Java → Sidecar 只依赖 `CognitionSidecarGateway`；HTTP、令牌、超时和传输指标由唯一适配器拥有。
- Sidecar → Java 只经 `integrations/java_api`；Java 是用户、权限、交易状态和案例库的数据所有者。
 Sidecar 只独占自己的对话会话表，且所有会话读写都必须使用 Java 透传的服务端用户身份校验归属。
- `COGNITION_PY_INTERNAL_TOKEN` 与 `JAVA_API_INTERNAL_TOKEN` 分别保护两个方向，不得以兼容别名互换。
- `COGNITION_PRINCIPAL_SIGNING_SECRET` 只用于 Java → Python 的短时主体上下文签名；它与两个方向的内部令牌必须使用不同随机值，轮换密钥通过对应的 `COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION` 接收。
- JWT、双向内部令牌和主体签名密钥轮换时，发送/签发只使用 active，接收/校验临时接受 active 与 `*_ROTATION`；overlap 必须通过生产 Secret materializer 的 prepare → activate → finalize 状态机管理，禁止单阶段替换。
- Sidecar 作为 Java 出站调用方不得持有 `JAVA_API_INTERNAL_TOKEN_ROTATION`；API 作为 Sidecar 出站调用方不得持有 `COGNITION_PY_INTERNAL_TOKEN_ROTATION`。Kubernetes 工作负载禁止通过 `envFrom.secretRef` 获取整包 Secret，必须按职责逐键引用，可能被退役删除的 overlap/通知键必须显式标记为 optional。
- 公共 SDK 和前端只调用 Java API。任何新增跨运行时路由必须同步路由所有权表、契约测试和 ADR。
- 非幂等 POST 默认不重试；降级必须确定、可观测，且不能把“具备降级能力”误报成“本次已降级”。

## 5. 自动门禁

```bash
python3 tools/quality/source_conventions.py
python3 -m pytest tests -q

cd crypto-cognition-py
python -m ruff check src tests promptfoo
python -m pytest

cd ../crypto-cognition-sdk
python -m ruff check src tests examples
python -m pytest tests -q
```

`source_conventions.py` 对 Python/SDK 的生产、测试、评测、示例、仓库工具与治理测试执行中文注释零容忍，并锁定
跨运行时目录与 SDK 权限边界。`comment-language-baseline.json` 对全部 Java 生产文件按文件设置英文说明
注释上限：新文件上限为 0，旧文件只能下降不能增加。历史注释按业务模块审查后迁移，禁止无语义机器
翻译；凡被修改的注释必须在同一变更中改为中文。
