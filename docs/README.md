# CryptoGuard 文档导航与治理规则

本目录只保留能长期帮助开发、审查、运行和接手的文档。源码与可执行契约优先于文字；历史阶段日志、
重复状态表和一次性验收输出不得继续充当当前事实源。

## 权威入口

| 主题 | 权威文档 | 维护时机 |
|---|---|---|
| 当前系统结构与数据流 | [`architecture/system-overview.md`](architecture/system-overview.md) | 模块、数据所有权、部署拓扑或主链路变化 |
| 开发、验证与人工接手 | [`development/setup-and-handoff.md`](development/setup-and-handoff.md) | 工具链、启动方式、交付流程变化 |
| AI 全景接手与代码重建 | [`development/ai-codebase-handoff.md`](development/ai-codebase-handoff.md) | 模块边界、事实源、AI 启动协议、状态词汇、部署/安全规则或验证矩阵变化 |
| 命名与代码规范 | [`development/standards.md`](development/standards.md) | 仓库级开发规则变化 |
| 跨项目工程规约 | [`standards/project-engineering-charter.md`](standards/project-engineering-charter.md) | 适用于个人、团队和多语言项目的架构、代码、API、数据、测试、安全与 AI 协作基线 |
| 当前可执行规划 | [`plans/roadmap.md`](plans/roadmap.md) | 需求准入、优先级、状态或验收口径变化 |
| 当前规划—实现证据 | [`plans/implementation-evidence-ledger.md`](plans/implementation-evidence-ledger.md) | 实施状态、离线证据、扩展审查或运行时边界变化 |
| 前端专项规划 | [`plans/frontend-design.md`](plans/frontend-design.md) | 前端专项落地或范围调整 |
| 架构决策 | [`adr/`](adr/) | 长期模块边界、所有权、部署或兼容策略变化 |
| 历史规划审查快照 | [`reviews/planning-implementation-review-2026-07-30.md`](reviews/planning-implementation-review-2026-07-30.md) | 仅追加同轮历史证据；当前状态回写 roadmap/ledger |
| 工程审查快照 | [`reviews/engineering-review-2026-07-30.md`](reviews/engineering-review-2026-07-30.md) | 同一轮连续复核追加章节；跨日期新建快照，不覆写旧日证据 |
| 当前工程综合复审 | [`reviews/engineering-review-2026-08-27.md`](reviews/engineering-review-2026-08-27.md) | 当前工作树问题证据、修复结果与仍需真实环境验收的边界 |
| 本轮最终工程复核 | [`reviews/engineering-review-2026-08-30.md`](reviews/engineering-review-2026-08-30.md) | 2026-08-30 源码、契约与回归结果；运行时边界单独列出 |
| Windows 受限资源运行审查 | [`reviews/local-constrained-runtime-review-2026-08-21.md`](reviews/local-constrained-runtime-review-2026-08-21.md) | 仅作 2026-08-21 真实运行证据；当前环境必须重新验证 |
| 历史运行证据 | [`reviews/runtime-verification-2026-06-12.md`](reviews/runtime-verification-2026-06-12.md) | 仅作历史证据；当前环境必须重新验证 |

## 目录责任

- `architecture/` 只写当前系统事实，不记录阶段任务流水账。
- `development/` 写可重复执行的开发、质量和接手规则。
- `plans/` 只保留尚有现实价值的规划，并明确已完成、待实现和依赖真实环境的部分。
- `reviews/` 保存带日期的审查快照；快照不是当前状态入口。
- `adr/` 保存决策、被拒方案、后果与复核触发器；ADR 不替代实现证明。

仓库根 `tests/` 负责跨模块架构、部署和文档治理契约；各模块自己的 `tests/` 或 `src/test/`
负责该模块行为。根目录不得自动收集 Sidecar/SDK 测试，避免依赖环境和配置串扰。

## 删除规则

以下内容不进入 `docs/`：聊天过程、逐日完成记录、重复代码清单、可由命令重建的统计、临时截图、
构建输出和真实环境凭据。阶段文档在有效事实已进入架构、ADR、审查或路线图后直接删除，不保留“归档垃圾场”。
