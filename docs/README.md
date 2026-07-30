# CryptoGuard 文档导航与治理规则

本目录只保留能长期帮助开发、审查、运行和接手的文档。源码与可执行契约优先于文字；历史阶段日志、
重复状态表和一次性验收输出不得继续充当当前事实源。

## 权威入口

| 主题 | 权威文档 | 维护时机 |
|---|---|---|
| 当前系统结构与数据流 | [`architecture/system-overview.md`](architecture/system-overview.md) | 模块、数据所有权、部署拓扑或主链路变化 |
| 开发、验证与接手 | [`development/setup-and-handoff.md`](development/setup-and-handoff.md) | 工具链、启动方式、交付流程变化 |
| 命名与代码规范 | [`development/standards.md`](development/standards.md) | 仓库级开发规则变化 |
| 当前可执行规划 | [`plans/roadmap.md`](plans/roadmap.md) | 需求准入、优先级、状态或验收口径变化 |
| 前端专项规划 | [`plans/frontend-design.md`](plans/frontend-design.md) | 前端专项落地或范围调整 |
| 架构决策 | [`adr/`](adr/) | 长期模块边界、所有权、部署或兼容策略变化 |
| 审查快照 | [`reviews/engineering-review-2026-07-30.md`](reviews/engineering-review-2026-07-30.md) | 只追加新的带日期审查，不覆盖历史测量 |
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
