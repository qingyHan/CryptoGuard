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
| AI 专项研究与合同设计 | [`development/ai-upgrade-implementation-plan.md`](development/ai-upgrade-implementation-plan.md) | 证据资格、主张验证、Agent/模型边界与专项验收变化；执行顺序仍由 roadmap 决定 |
| 架构决策 | [`adr/`](adr/) | 长期模块边界、所有权、部署或兼容策略变化 |

## 文档分类与维护责任

| 类别 | 保留范围 | 负责人角色 | 维护规则 |
|---|---|---|---|
| 当前事实 | architecture、API.md、模块 README | 对应代码维护者 | 随代码一起更新，删除过时描述 |
| 工程规范 | development/standards、工程规约、前端设计系统 | 技术负责人 | 约束接口、注释、质量和依赖方向；不记录逐日进度 |
| 唯一执行规划 | plans/roadmap | 产品与技术负责人 | 所有专项优先级汇总于此，每个包有根因、验收和退出条件 |
| 实施证据 | plans/implementation-evidence-ledger | 工作包实施者 | 命令、版本、结果和未验证范围；不把历史通过当当前通过 |
| 设计决策 | adr、仍在实施的专项设计 | 模块负责人 | 写备选方案、后果、兼容与复核触发器 |
| 历史证据 | reviews、已结束的专项记录 | 原审查角色 | 只作检索；不再使用“当前最终报告”作为权威入口 |
| 教学材料 | document | 文档维护者 | 解释与学习，不维护第二份路线图或安全政策 |

`plans/frontend-design.md` 与 `development/ai-upgrade-implementation-plan.md` 是持续维护的专项研究设计，
不能维护第二套全局优先级。既有 `development/frontend-redesign-plan.md` 以及 `crypto-frontend/docs/`
中带日期的交付/复审记录属于历史证据，不能覆盖当前路线图。保留其中独有的设计和测量依据；新增工作回写现有权威文档，
不再追加重复的“最终、再次最终、当前验收”报告。只有信息完成迁移且入链引用更新后才删除旧文件。

每个工作包结束检查：事实是否回写、旧说法是否移除、链接是否有效、命令是否可执行、
失败与未验证范围是否明确。每月复核规划价值；数量统计等可生成内容不手工维护第二份副本。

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
