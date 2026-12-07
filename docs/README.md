# CryptoGuard 文档导航与治理规则

本目录提供架构入口、工程规范、关键决策和审查证据。**源码优先于文字说明，测试结论须核对其输入和实际断言**。历史审查保留当时的失败与判断，不能把文档标题或历史通过记录当作当前验收结果。

## 文档入口

| 主题 | 权威文档 | 内容与职责 |
|---|---|---|
| 协作者与 Agent 总纲 | [`../AGENTS.md`](../AGENTS.md) | 真理源优先级、不可违反的工程红线与模块边界 |
| Git 协作规范 | [`git-workflow.md`](git-workflow.md) | 分支命名、Conventional Commits 中文提交与验收规范 |
| 系统全景架构与数据流 | [`architecture/system-overview.md`](architecture/system-overview.md) | 模块职责、端到端数据流、存储所有权、安全边界与门禁矩阵 |
| 跨语言开发规范 | [`development/standards.md`](development/standards.md) | Java / Python / TypeScript 命名、中文注释与时区规范 |
| 领域专题契约 | [`development/`](development/) | CEP 规则语义、模拟盘顺序恢复、回测输入与提交、实时报价资格、执行成本、成交身份与回放校验 |
| 前端重建架构与契约 | [`frontend-rebuild/`](frontend-rebuild/) | `01–10` 架构/设计系统/工程规范/决策记录，以及 `domains/A–E` 领域行为契约清单 |
| 后端全面审查与可靠性推进 | [`backend-review/`](backend-review/) | `06–09` 历史审查与整改；`10-整改后全面复审.md` 为复核矩阵，`11-新增问题整改推进.md` 与 `12-项目整体收尾.md` 记录后续处理和当前验收边界 |
| 前端驱动的后端需求记录 | [`backend-audit/03-前端驱动的后端需求清单.md`](backend-audit/03-前端驱动的后端需求清单.md) | 前端重建期间登记的后端接口与口径对齐事项 |
| 通用工程规约 | [`standards/project-engineering-charter.md`](standards/project-engineering-charter.md) | 跨语言架构、代码、API、数据、测试与安全基线 |

## 维护与治理原则

- `architecture/` 与 `development/` 只写当前系统事实与可执行规则，随代码变更同步更新。
- 仓库根 `tests/` 负责跨模块架构、部署配置和契约治理门禁；各模块内部的 `src/test/` 或 `tests/` 负责本模块单元与集成行为验证。
- 已替代的草稿和设计样张按审查范围清理；历史失败证据和仍有效的决策保留，不能通过删除材料掩盖未解决项。
