# Crypto API Service Module (业务网关与推理服务)

`crypto-api-service` 是平台的**核心业务网关与数据消费中心**。基于 Spring Boot 3 开发，对外提供 RESTful 接口供前端看板交互，支持交易回测框架（Backtesting）、策略注册管理；内置高性能 WebSocket (STOMP) 管道，实时向订阅终端推送异常交易告警；在线信号推理使用经过注册表校验的 JSON 线性模型，训练与候选评估在 Python 侧完成。

---

## 📂 模块结构概览

```text
crypto-api-service
├── src/main/java/com/crypto/api
    ├── controller/     # 业务看板 REST 控制器及 Websocket 控制器
    ├── service/        # 核心服务层（规则评分、Sidecar 模型适配、回测引擎、调度协调）
    │   ├── strategy/   # 多种量化策略算法实现（MACD、RSI、KDJ、布林带）
    │   └── support/    # 调度器协调器（ScheduledJobCoordinator）及回测底层支撑
    ├── config/         # Spring Security 拦截器、CORS、Kafka 容错与 Websocket 授权
    ├── repository/     # ClickHouse JDBC 封装与 MyBatis Plus 关系型数据库持久层
    ├── security/       # JWT Token 生成、提取及黑名单吊销核心过滤器
    └── exception/      # 全局异常映射与 ClickHouse 专用 SQLState 异常捕获
```

---

## 🚀 核心架构设计与防范机制

### 1. Python Sidecar 模型推理与工件校验 (`ModelPredictionClient.java`)
- Python 训练器输出包含特征顺序、预处理版本、线性权重、偏置和模型版本的 JSON 工件；Java 不加载或执行学习工件。
- `ModelPredictionClient` 只发送已冻结身份的特征快照，并核对请求 ID、快照摘要、特征摘要和工件 SHA-256。
- Sidecar 或工件不可用时只保留确定性规则基线，不伪造候选信号；工件目录使用内容寻址文件名。

### 2. Token 主动撤销与强效 JWT 校验 (`JwtRevocationService.java` / `SecurityConfigProperties.java`)
- **弱密钥 fail-fast**：在启动期利用 `@PostConstruct` 触发 `SecurityConfigProperties` 强验证。一旦检测到密钥缺省、短于 256 位或含有默认 dev 弱口令，强制停止 Spring 容器启动，消灭线上安全隐患。
- **动态注销黑名单**：新增 `JwtRevocationService`。用户登出或 token 吊销时，提取 JWT 唯一标识（`jti`），存入 Redis 黑名单，生存时间（TTL）精准设置为 Token 的剩余有效时间，确保状态零开销同步。

### 3. ClickHouse 启动校验

`ClickHouseSchemaInitializer` 只读取当前数据库的表、视图和列元数据。Compose 先执行模式初始化，直接启动 API 或在 Kubernetes 使用外部 ClickHouse 时，应先准备对应版本的模式。若存量表需要改引擎或键，按停写迁移流程操作。 [存量迁移说明](../docker/clickhouse/migrations/README.md)

### 4. 毒丸防阻塞 Kafka 容错保障 (`KafkaConsumerConfig.java`)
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
   python3 tools/quality/bootstrap_mybatis_backport.py
   mvn clean test -pl crypto-api-service -am
   ```
   在仓库根目录执行。准备步骤需要 Python 3.12、Git、Maven 和 JDK 21。Windows 可使用 `python`。
   构建使用固定的 MyBatis 维护提交与依赖摘要，并将核对过的制品安装到 Maven 当前使用的本地仓库。
   使用命令行指定 Maven 本地仓库时，向准备脚本传入同一路径的 `--local-repository`。
   该指令会自动加载测试配置，拉起 H2/内存数据库环境，并对 API 服务的 100+ 个单元测试进行全量覆盖校验。

### 案例召回连接回收

`cognition.caselib.datasource.deadline-read-transport-grace` 默认为 `250ms`，可通过 `COGNITION_CASELIB_DATASOURCE_DEADLINEREADTRANSPORTGRACE` 配置。HTTP 等待及 PostgreSQL 语句使用原请求期限。案例读取借出连接后，底层 TCP 入站读取受同一绝对期限加清理宽限约束，供服务端返回取消结果和事务收尾。期限到达时直接关闭本次连接的底层 socket，避免 TLS 关闭额外等待。健康连接保留原有的更短读超时和回池行为，后台案例写入沿用池的默认配置。
