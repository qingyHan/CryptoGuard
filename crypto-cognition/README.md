# crypto-cognition 历史 ADR

本文件保留 `crypto-cognition` Java 模块早期设计的历史上下文。它不再代表当前 P4 阶段的 Agent/LLM 推理主路径。

## 当前事实

- 当前 Agent/LLM 推理主路径是 `crypto-cognition-py`。
- Java API 通过 `crypto-api-service` 暴露 `/api/cognition/**` 门面，并将 chat/session 类请求转发到 Python sidecar。
- Java 侧只保留网关、确定性业务控制面、非 Agent legacy fallback 与数据服务边界。
- 路由所有权以 `crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/CognitionRouteOwnership.java` 为准。
- P4 优化入口以 `docs/P4-CORE-OPTIMIZATION-REPORT.md` 为准。

## 历史背景

早期方案曾考虑将自然语言追因与图谱推理作为 Java 内嵌模块随 `crypto-api-service` 一起发布，以降低部署复杂度并减少跨服务调用成本。该方案解释了本模块中部分 Java Why-Engine、预算控制、缓存和引用校验代码的来源。

P3 之后，项目已明确收敛到 Python-primary cognition 架构：Agent 推理、LLM 调用、工具编排和会话能力归 Python sidecar；Java 侧不复活 Agent 推理。

## 保留价值

本模块仍可作为以下内容的历史参考：

- Java 侧 deterministic fallback 或 legacy 归因能力的来源说明。
- 早期 Why-Engine 设计约束。
- 迁移到 Python sidecar 之前的架构取舍记录。

## 维护约束

- 不在本模块新增 Agent 推理能力。
- 不把本文件作为当前架构事实源。
- 修改 cognition 路由时同步检查 `crypto-api-service/API.md`、`CognitionRouteOwnership.java` 与 `docs/P4-CORE-OPTIMIZATION-REPORT.md`。
