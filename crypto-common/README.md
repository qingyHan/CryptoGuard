# Crypto Common Module (公共基底模块)

`crypto-common` 是整个**加密货币异常交易实时预警系统**的底层公共核心依赖模块。它不包含具体的应用容器（无 Spring Boot App 入口或 Flink Job 拓扑），专注于为下游的所有子系统（Collector 采集器、Flink 实时流作业、API 业务服务）提供统一的类型契约、常量体系、异常模型以及高性能的基础工具方法。

---

## 📂 模块结构概览

```text
crypto-common
└── src/main/java/com/crypto/common
    ├── entity/         # 跨系统序列化数据实体（POJO & 事件契约）
    ├── constants/      # 全链路核心配置常量（Kafka 主题、Redis 键空间命名）
    ├── enums/          # 警报评级、数据源及生命周期的核心枚举
    ├── utils/          # 纯静态、无状态高性能工具集（JsonUtil、DateTimeUtil）
    ├── exception/      # 全链路受检/非受检核心业务异常定义
    └── analytics/      # 数据清洗与量化技术指标计算核心算法
```

---

## 🛠 核心组件设计与工程规约

### 1. 核心实体契约 (`entity/`)
- **`TradeEvent.java`**：全链路流转的最核心数据载体。涵盖交易哈希/ID、有符号的毫秒级时钟时延偏移度 (`clockSkewMs`)、多交易所标化币对，并通过双精度浮点数对齐金融级 DQ 规范。
- **`AlertRecord.java`**：连接 Flink CEP 生成警报与 API 持久化警报的数据库实体。
  - > [!IMPORTANT]
    > **防御性拷贝约束 [H-X2]**：为防范流处理及并发读取中的内存泄露与共享数据破坏，`AlertRecord` 在 `setMetadata` 方法中进行了显式的深覆盖（采用 `Map.copyOf`），避免 Lombok 直接暴露内部非只读集合。
- **`KlineData.java` / `DqRejectedTradeEvent.java`**：为聚合流及被数据质量规则引擎拦截的毒丸（Quarantine）事件提供清晰的强类型协议。

### 2. 单事实源配置定义 (`constants/`)
- **`KafkaTopics.java` [M-X3]**：**全平台 Kafka 主题的 Single Source of Truth (SSOT)**。
  - 不再在任何子模块的 YAML 中定义魔数主题。
  - 所有生产、消费以及死信队列（`DLQ`）主题名称均在此静态收归，支持全编译期类型安全保障。
- **`RedisKeys.java`**：定义包括指标临时缓存、分布式协调锁前缀（Scheduler coordinator）以及 JWT 吊销黑名单键在内的严格命名空间体系，采用标准的 `:` 符号分级。

### 3. 高性能工具类 (`utils/`)
- **`JsonUtil.java` [H-X1/M-X5]**：
  - **Jackson 全局对齐**：静态构建了高度优化的 `ObjectMapper`，全局对齐 `NON_NULL` 排除、`yyyy-MM-dd HH:mm:ss` UTC 统一格式、以及 `BigDecimal` 强转平铺字符串（防范科学计数法精度丢失）。
  - **只读隔离**：将原 `getObjectMapper()` 标记为废弃，强制使用 `getReader()` 或 `getWriter()` 暴露不可变的 Jackson 读写器，规避运行期动态配置污染。
- **`DateTimeUtil.java`**：统一处理多数据源的 ISO-8601 与本地时间转换，强制对齐零时区（UTC）。

---

## ⚠️ 开发与拓展规约

1. **零状态原则**：`crypto-common` 下的所有类必须是**线程安全的且无外部持久化状态依赖**。
2. **三方库引入限制**：禁止引入任何非必要的底层框架依赖。子模块引入依赖时，必须严格确保不破坏 `crypto-common` 的纯净度。
3. **版本对齐**：所有新增实体若涉及流式计算（Flink 序列化），必须实现 `Serializable` 接口，并建议显式声明 `serialVersionUID` 以保证 RocksDB 状态后端演进的平滑性。
