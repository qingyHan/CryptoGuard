# ADR-0005：Agent 对话使用认证 SSE 进度流

| 项 | 值 |
|---|---|
| 状态 | Accepted |
| 实施状态 | Implemented offline；运行时验证待完成 |
| 日期 | 2026-08-07 |

## 上下文

Agent 对话通常需要多步证据检索和推理。原有 JSON 请求会让已认证用户在等待期间只看到通用加载状态；浏览器原生 `EventSource` 又无法为内存中的 JWT 设置 `Authorization` header。更重要的是，流在网关或浏览器断开时可能尚未向浏览器确认持久化状态：盲目回退到 JSON 会重复写入用户消息，甚至重复执行同一 Agent turn。

Python Sidecar 是 Agent 编排、证据门禁、模板降级及会话持久化的唯一所有者。Java API 只承担已认证公共网关职责，Vue 只负责呈现，三者不得形成第二套 Agent 推理或 Java fallback。

## 决策

1. 公共端点为 `POST /api/cognition/chat/stream`，使用 `fetch` 读取 `text/event-stream`；JWT 只通过 `Authorization` header 发送，绝不进入 URL、query string 或 SSE event data。
2. Java 按 `CognitionRouteOwnership` 将该端点转发到 Python `/api/cognition/agent/chat/stream`，携带内部 token；Java 不执行 Agent 推理、不生成模板回答，也不提供 Agent fallback。
3. 流协议为 UTF-8 SSE，支持 `session`、`step`、`delta`、`final`、`error`、`done`。每帧 JSON envelope 固定为：

   ```json
   {"version":1,"sequence":1,"event":"session","payload":{}}
   ```

   `sequence` 对单次流严格递增，单帧序列化后上限 64 KiB。`done` 至多一次且为终态；`final` 携带与 JSON `/chat` 等价的 `AgentResponse`。当前 `delta` 在完整证据门禁和编排结束后发送最终答案文本，属于**进度事件流**，不是逐 token 模型流。
4. 新对话由浏览器先生成稳定 `sessionId` 和 `requestId`，两个 transport 都带同一 `requestId`。Sidecar 将 `(session_id, request_id)` 写入持久 turn ledger：第一个调用原子 claim；已完成调用返回不可变 response；仍运行的调用返回 `409 chat_turn_in_progress`。因此在首帧到达前 JSON fallback 不会重复执行或重复持久化。
5. 前端仅在尚未收到任何有效 SSE sequence 时尝试 JSON fallback；收到 `session`/`step` 后的断流不重放，而是保留已确认的 `sessionId`，提示用户从持久会话查看完成内容或重新提交。没有持久 event log，故不承诺任意 event-token 续传。
6. 浏览器取消使用 `AbortController`，Java 在响应输出关闭时关闭 upstream input stream，Python generator 取消 Agent task。取消后不将未完成 turn 标记为 completed；Sidecar 清理该 turn 的部分消息和 `RUNNING` claim，显式重试可重新 claim。

## 安全和失败语义

- Sidecar 会话归属继续以 gateway 传入的 `userId` 校验；拒绝其他用户 session 返回不泄露存在性的 `404 chat_session_not_found`。
- `requestId` 只用于幂等性，长度限制为 8–64；它不是鉴权凭据、不可替代 session ownership 验证。
- Sidecar stream 队列有界（32）；单帧超过 64 KiB 失败关闭。真实代理缓冲、连接上限、长链路超时与背压仍需运行时压测。
- 在 headers 提交前无法连接 Sidecar 时，Java 返回 HTTP 503；一旦已开始 SSE，则 Sidecar 尽力输出 `error` 后 `done`。客户端把有 `error` 的 stream 视为失败而非正常完成。
- 任何 evidence gate、工具调用、模型 fallback 与 JSON `/chat` 共享 `_run_persisted_chat` / `AgentOrchestrator.run` 路径；模板 fallback 不得被描述为模型 token 流成功。

## 被拒方案

1. **浏览器原生 `EventSource` 携带 JWT query 参数**：拒绝。`EventSource` 无法设置内存 `Authorization` header；
   把 bearer token 放进 URL 会进入浏览器历史、反向代理/访问日志和监控标签，扩大凭据暴露面。
2. **Java 重新实现 Agent、证据门禁或模板 fallback**：拒绝。会形成第二条推理/持久化语义，导致 JSON 和 SSE
   的证据、降级及会话结果漂移；Python Sidecar 必须独占 Agent turn。
3. **在首帧之后断流时无条件重试 JSON**：拒绝。已保存 user message 或仍运行的 Agent turn 可能被重复执行；
   没有 durable event log 时不能安全地推断断流前的进度。
4. **以 `delta` 宣称 token 级模型流**：拒绝。当前编排和 evidence gate 结束后才有完整答案，故只提供真实的
   progress event，不伪造逐 token 能力。

## 后果

- 已认证浏览器能显示真实的 session/step 进度、取消长请求，并在不重复执行的前提下兼容旧 JSON 端点。
- 新增 PostgreSQL `cog_chat_turn` 运行账本及 `request_id` 消息关联列；初始化采用 `CREATE TABLE IF NOT EXISTS` / `ADD COLUMN IF NOT EXISTS`，不删除历史会话。
- 前端消费者必须按 sequence 去重并等待 `final`；不能把 `delta` 当作可恢复的 token log。

## 迁移和回滚

- 迁移为加法：新增公开 `/chat/stream`，保留 JSON `/chat`；PostgreSQL 初始化仅创建 `cog_chat_turn`
  与向消息表添加可空 `request_id`，不删除旧会话、消息或路由。部署前必须先确认 Sidecar DDL 权限和备份/恢复
  演练已按环境变更流程完成。
- 若 SSE 网关、代理或客户端出现运行时问题，关闭该入口的前端调用并退回既有 JSON `/chat`；不得删除 turn ledger
  或回滚历史 `request_id`，以免中断中的请求重放。端点本身可在独立发布审批后下线，但 JSON 路径、会话读取和
  人工故障说明必须仍可用。
- 回滚不改变任何 Agent 安全边界：不引入 Java Agent fallback、不放松会话归属校验，也不把未完成 turn 标为完成。

## 复核触发器

以下任一情况必须复核本 ADR、协议版本与容量边界：

1. 需要逐 token 输出、会话级 resume 或持久 event replay；
2. 接入新的认证机制、跨域部署、反向代理/CDN，或将 JWT 从内存 header 改为其他凭据载体；
3. Sidecar 改为多副本、turn ledger 改为其他存储，或需要定义跨进程取消/并发语义；
4. 受控 runtime smoke 发现代理缓冲、慢客户端背压、取消传播、连接上限或 timeout 不满足可用性/SLO；
5. 事件 envelope 需要添加破坏性字段、修改终态语义，或 payload 上限与敏感信息脱敏规则发生变化。

## 运行时待验证

真实 LLM 输出质量、反向代理缓冲行为、取消传播、慢客户端背压、并发连接阈值和长链路超时仍为 `RUNTIME_PENDING`。这些不阻断离线实现，但未通过真实受控 smoke 前不得宣称线上流式能力已验证。
