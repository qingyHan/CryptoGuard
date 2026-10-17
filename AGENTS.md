# AGENTS.md · CryptoGuard 协作者须知

本文件面向接手本仓库的所有人与 AI Agent。它只做两件事：指出真理源，指出必须遵守的规范。细节一律以链接文档为准。

## 真理源

1. **代码优先**：任何文档与当前源码冲突时，以源码为准。
2. **前端业务真理源**：Vue 3 基线，Git 提交 `b45fea30`（与 `.migration-backup/vue-baseline/` 一致）。
3. **前端重建方案**：`docs/frontend-rebuild/`（下文）。
4. 其他历史文档（`docs/` 其余部分、`document/`、`crypto-frontend/docs/`）只作检索线索。

## 前端重建（进行中）

`crypto-frontend/` 正在从 Vue 3 整体**重新设计并重建**为 React 19 + TypeScript 7。动手前必须读完：

| 文档 | 内容 |
|---|---|
| `docs/frontend-rebuild/01-目标与原则.md` | 最高约束：重建而非翻译、质量底线、有意变更规则 |
| `docs/frontend-rebuild/02-前端架构设计.md` | 分层、依赖规则、防腐层、实时 Hub、会话、状态归宿、性能预算 |
| `docs/frontend-rebuild/03-技术选型.md` | 每个依赖的理由与放弃方案；新增依赖须登记 |
| `docs/frontend-rebuild/04-视觉语言与设计系统.md` | 「校准」视觉语言、令牌、组件清单 |
| `docs/frontend-rebuild/05-工程规范.md` | 代码、测试（含“迎合”红线）、无障碍、性能、安全、评审清单 |
| `docs/frontend-rebuild/06-交付计划与协作流程.md` | 批次、门禁、单页交付闭环、子 Agent 分工 |
| `docs/frontend-rebuild/domains/` | 由 Vue 基线逐行梳理的领域契约清单（实现与测试的依据） |
| `docs/frontend-rebuild/08-交接文档.md` | 当前进度、已做决定、未完成事项（接手时先读） |

## 不可违反的红线（摘录，完整见 05）

- 不逐文件翻译 Vue；不保留 `el-*` 类名或 Element Plus 兼容层。
- 生产代码不得感知测试环境；不得删减、跳过、弱化测试；快照基线更新需人工批准。
- access token 只在内存，refresh 只走 HttpOnly Cookie；禁止 `dangerouslySetInnerHTML`。
- 不留 TODO、空实现、假数据、`any`、`as unknown as`。
- 只修改任务范围内的文件；“完成”须附门禁输出与截图证据。

## 后端与其他模块

`crypto-collector`（多交易所采集）→ Kafka → `crypto-flink-jobs`（11 个 Flink 作业：`crypto-flink-jobs/src/main/java/com/crypto/flink/job/` 下带 `main` 的类，含 10 个 `*Job` 与 `CrossSourceValidator`）→ ClickHouse / MySQL / Redis / PostgreSQL → `crypto-api-service`（Spring Boot，REST + STOMP）↔ `crypto-cognition-py`（FastAPI 认知侧车）。前端重建期间不修改后端接口；需要后端配合的事项单独记录。
