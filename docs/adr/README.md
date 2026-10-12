# Architecture Decision Records

本目录保存会长期影响模块边界、数据所有权、部署或兼容策略的决策。ADR 是决策依据，
不是完成证明；实际完成度以源码、契约测试和 `../reviews/` 内带日期的工程审查为准。

每个 ADR 必须包含：状态、日期、上下文、决策、被拒方案、后果、迁移/回滚方式和复核触发器。
允许的状态为 `Proposed`、`Accepted`、`Superseded`、`Rejected`。处于迁移期的 Accepted ADR
必须列出未完成项和退出条件。

当前记录：

- [0002：AI 能力迁移到 Python Sidecar](0002-python-sidecar.md)
- [0003：认知 HTTP 适配层不拥有查询与诊断策略](0003-thin-cognition-http-adapter.md)
- [0004：智能研判采用全局工作台与业务上下文入口](0004-global-copilot-workspace.md)
- [0005：Agent 对话使用认证 SSE 进度流](0005-agent-authenticated-sse.md)
- [0006：市场告警归属、来源与流式解码边界](0006-market-alert-and-stream-boundaries.md)
