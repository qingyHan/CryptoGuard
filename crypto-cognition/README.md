# Crypto 智能分析平台 v2 - 认知图谱层设计决策记录 (ADR)

本文件详尽记录了针对 **Crypto 智能分析平台 v2** 自然语言追因及推理引擎 `crypto-cognition` 模块部署形态的架构决策记录。

## 1. 背景 (Context)

在 Crypto 智能分析平台 v1 中，系统主要依赖流计算（Flink）和传统数据服务（API Service）进行指标监测与报警发布。而在 v2 版本中，我们全新引入了 **认知图谱追因引擎 (Why-Engine)**，它需要深度聚合以下数据以向用户提供实时、精确的智能追因与决策建议：
1. ClickHouse 的历史多层级 DWD / DWS 市场明细与聚合状态。
2. Redis 中缓存的高频市场指标与当前预算防线状态。
3. `pgvector` 中存储的高维手工量化特征 (30维) 以及历史黄金案例 (Case Library)。
4. 外部 LLM Gateway（降级降压链）提供的多轮自然语言分析。

在初期战略方案规划中，曾有建议将其部署为独立的、通过 RPC（如 gRPC / Dubbo）或 HTTP 互联的外部微服务。然而，基于极度严苛的时延指标和部署成本，这一方案被物理否决。

---

## 2. 决策决定 (Decision)

我们最终决定将 `crypto-cognition` 模块设计为 **内嵌式强隔离认知层 (Embedded Cognition Layer)**，作为高内聚的 **Lib 依赖包** 编译并嵌入到 `crypto-api-service` 中运行，排除任何跨微服务的外部 RPC 治理。

### 核心架构图

```
 +--------------------------------------------------------------------------+
 |                      crypto-api-service (JVM 进程)                        |
 |                                                                          |
 |  +--------------------+                   +---------------------------+  |
 |  |     API 路由层      |                   |    crypto-cognition (内嵌) |  |
 |  |  - Web Controllers |                   |                           |  |
 |  |  - Admin Services  | <=== (内存调用) == |  - WhyEngineService       |  |
 |  |  - WebSocket Push  |                   |  - LlmGateway / Fallback  |  |
 |  +----------+---------+                   |  - pgvector Cosine 召回   |  |
 |             |                             |  - CitationLinter 强校验  |  |
 |             |                             +-------------+-------------+  |
 +-------------+-------------------------------------------+---------------+
               |                                           |
               |                                           |
               v                                           v
       +-------+-------+                           +-------+-------+
       |   MySQL 库    |                           |  ClickHouse   |
       +---------------+                           +---------------+
```

---

## 3. 架构战略理由 (Rationale)

选择“内嵌式强隔离认知层”而非“独立微服务部署”的理由如下：

### 🚀 3.1 零 RPC 损耗与极速召回
* **现状分析**：智能追因操作要求 P95 响应时延严格小于 `150ms`（其中 pgvector 相似度计算与召回需要消耗绝大部分时间）。
* **内嵌优势**：如果设计为独立微服务，不仅面临 TCP 握手、TLS 协商与跨网络传输，还需承担大对象序列化与反序列化的 CPU 及延迟开销。内嵌模式采用 JVM 进程内内存直接方法调用，网络往返时延（RTT）为 **0 毫秒**。

### 🛡️ 3.2 强隔离物理装配与自愈
* **隔离设计**：`crypto-cognition` 模块内部设计了物理强隔离：
  * **独立配置绑定**：完全通过 `CognitionProperties` 绑定 `application-cognition.yml` 中独立的 `cognition` 前缀配置。
  * **高内聚 Bean 装装配**：在 `com.crypto.cognition.config` 包下拥有专属的组件扫描和装配入口，若配置中 `cognition.enabled=false`，则认知层的所有线程池、缓存及调度器实例根本不会初始化，不占用任何多余的系统内存。
  * **双层防线**：使用独立的 `BudgetController`（Redis 日/月原子锁）与 `ResponseCache`（6小时 TTL）作为外部大模型请求的防刷熔断防线，绝对不会因认知层的 LLM 波动影响到 API 主流业务的线程安全。

### 📦 3.3 交付极简化与出厂稳定性 (OOTB)
* **运维痛点**：作为一个开源或可由新人快速部署的系统，如果多出一个独立微服务，意味着需要多配置一个容器、一套 CI/CD 编译管道，并增加 Service Mesh 或 RPC 注册中心（如 Consul/Nacos）等高阶治理门槛，大幅度恶化冷启动体验。
* **出厂优势**：作为 `crypto-api-service` 的内嵌子模块，认知层随主服务一键打包。打包后的 `crypto-api-service.jar` 内置了完整的图谱推理、哈希校验与模板降级机制，做到了 **“30分钟冷启动”与“开箱即用 (Out of the Box)”**。

---

## 4. 影响与合规约束 (Consequences)

1. **编译链路依赖收敛**：`crypto-cognition` 必须作为 `crypto-api-service` 的 `<dependency>` 引入，确保在 `crypto-api-service` 编译打包时已静态并入。
2. **Javadoc 与开发契约**：所有新增或迭代的代码（包括 Entity、Service、Test）**必须 100% 采用中文 Javadoc**，遵守国内金融计算团队规范。
3. **单元测试 60% 门禁**：流式 Flink 作业及认知子模块的行覆盖率（Line Coverage）在出厂 verify 编译中强制约束 $\ge 60\%$。
