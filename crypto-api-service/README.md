# Crypto API Service Module (业务网关与推理服务)

`crypto-api-service` 是平台的**核心业务网关与数据消费中心**。基于 Spring Boot 3 开发，对外提供 RESTful 接口供前端看板交互，支持交易回测框架（Backtesting）、策略注册管理；内置高性能 WebSocket (STOMP) 管道，实时向订阅终端推送异常交易告警；同时搭载 **ONNX Runtime**，提供毫秒级在线量化模型推理能力。

---

## 📂 模块结构概览

```text
crypto-api-service
├── src/main/java/com/crypto/api
    ├── controller/     # 业务看板 REST 控制器及 Websocket 控制器
    ├── service/        # 核心服务层（ONNX 推理、回测引擎、Redis 调度协调、数据源监控）
    │   ├── strategy/   # 多种量化策略算法实现（MACD、RSI、KDJ、布林带）
    │   └── support/    # 调度器协调器（ScheduledJobCoordinator）及回测底层支撑
    ├── config/         # Spring Security 拦截器、CORS、Kafka 容错与 Websocket 授权
    ├── repository/     # ClickHouse JDBC 封装与 MyBatis Plus 关系型数据库持久层
    ├── security/       # JWT Token 生成、提取及黑名单吊销核心过滤器
    └── exception/      # 全局异常映射与 ClickHouse 专用 SQLState 异常捕获
```

---

## 🚀 核心架构设计与防范机制

### 1. ONNX 推理并发安全读写锁 (`OnnxInferenceService.java`) [C-03]
- **设计挑战**：ONNX Runtime 会话在多线程并发运行推理时，容易与后台的初始化或热更新/销毁（`shutdown`）周期重合，导致严重的并发 TOCTOU（空指针或段错误）。
- **解决方案**：引入 `ReentrantReadWriteLock` 进行安全隔离。
  - **读锁（Read Lock）**：允许多个推理线程高效并发执行 `session.run`，无锁竞争损耗。
  - **写锁（Write Lock）**：在执行模型初始化或热更新/销毁时，独占抢占写锁，彻底隔离推理，规避任何 NPE 与内存悬挂隐患。

### 2. Token 主动撤销与强效 JWT 校验 (`JwtRevocationService.java` / `SecurityConfigProperties.java`) [C-02/M-A6]
- **弱密钥 fail-fast**：在启动期利用 `@PostConstruct` 触发 `SecurityConfigProperties` 强验证。一旦检测到密钥缺省、短于 256 位或含有默认 dev 弱口令，强制停止 Spring 容器启动，消灭线上安全隐患。
- **动态注销黑名单**：新增 `JwtRevocationService`。用户登出或 token 吊销时，提取 JWT 唯一标识（`jti`），存入 Redis 黑名单，生存时间（TTL）精准设置为 Token 的剩余有效时间，确保状态零开销同步。

### 3. 表名转义防 SQL 注入机制 (`ClickHouseSchemaInitializer.java`) [H-A7]
- **动态 SQL 固防**：为防止通过修改数据库配置或动态表初始化传入恶意表名，在 `ClickHouseSchemaInitializer` 中引入严格的标识符净化过滤：
  - 必须完全匹配正则表达式 `^[A-Za-z_][A-Za-z0-9_]*$`。
  - 标识符长度严格限制在 96 个字符以内。
  - 强制采用双反引号包裹进行表名转义，杜绝任何 SQL 注入可能。

### 4. 毒丸防阻塞 Kafka 容错保障 (`KafkaConsumerConfig.java`) [H-A1/H-A2]
- **死信路由 (DLQ/DLT)**：在 `KafkaConsumerConfig` 中配置 `DefaultErrorHandler` 并结合 `DeadLetterPublishingRecoverer`。
- **业务零积压**：遇到无法解析的畸形“毒丸”消息或不可恢复的序列化异常时，自动拦截并将消息路由至死信主题（`crypto-alerts-dlt`），记录累积指标并打印堆栈，直接 ack 原消息，避免 partition 阻塞造成实时推送雪崩。

### 5. 分布式调度任务排他锁 (`RedisScheduledJobCoordinator.java`)
- **分布式协同**：在微服务多实例部署下，诸如 `FeatureSnapshotScheduler` 等高频调度任务通过注入 `ScheduledJobCoordinator` 实现全局锁争抢。
- **安全保障**：支持设定执行保护窗口，避免同一任务在不同节点上的短时重叠拉起，实现高弹性高可用调度。

---

## 🔧 运行与回归测试

1. **环境准备**：
   - 依赖 MySQL 8+（策略元数据与系统配置）。
   - 依赖 ClickHouse 0.7+（多维 Kline 及回测历史指标落库，采用 ReplacingMergeTree）。
   - 依赖 Redis 6+（用于 Token 吊销、限流统计及分布式调度锁）。
2. **测试回归命令**：
   ```bash
   mvn clean test -pl crypto-api-service -am
   ```
   该指令会自动加载测试配置，拉起 H2/内存数据库环境，并对 API 服务的 100+ 个单元测试进行全量覆盖校验。
