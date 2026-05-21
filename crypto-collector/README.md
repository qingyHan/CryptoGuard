# Crypto Collector Module (高频数据采集服务)

`crypto-collector` 是平台最前端的**高并发、低时延数据接入层**。它通过高性能 WebSocket 长连接并行接入 **Binance**、**OKX** 和 **Bybit** 的实时高频交易数据，在内存中进行轻量级清洗、时钟校准与质量标记后，以高吞吐模式将标准化事件流式推入下游的 Apache Kafka。

---

## 📂 模块结构概览

```text
crypto-collector
├── src/main/java/com/crypto/collector
    ├── client/         # 交易所原生 WebSocket 客户端及心跳线程池封装
    │   └── spi/        # 统一交易所连接适配器接口（ExchangeConnector）
    ├── config/         # 线程池、连接池、数据源及限流降级配置
    ├── controller/     # 采集器健康状态及存活监控端点
    ├── service/        # 采集核心业务逻辑（双活租赁、数据质量、限流熔断、Lakehouse 归档）
    └── tools/          # Lakehouse 离线重放与补数分析命令行工具
```

---

## 🚀 核心架构设计与关键技术

### 1. Active-Passive 领导力租赁选举模型 (`CollectorLeadershipLease.java`)
- **设计初衷**：为避免多实例部署下重复建立 WebSocket 链接造成带宽浪费与数据双写，采用主从动态协调。
- **机制原理**：利用 Redis 分布式锁争抢机制（带自续约看门狗线程）。
  - **Leader 实例**：激活网络层，保持与三家交易所的 WebSocket 连接，拉取数据。
  - **Passive 实例**：保持热备状态，定期探测锁状态。一旦 Leader 崩溃，在 `lock-ttl-ms` 时间内自动接管数据采集，保障采集高可用。

### 2. 多合一心跳线程池 (`WebSocketHeartbeatExecutor.java`) [H-C6]
- **内存优化**：移除了各个交易所客户端独立创建 `ScheduledExecutor` 的低效设计，收归为全局单例守护线程池。
- **资源回收**：在采集客户端重连或关闭时，仅撤销（cancel）对应心跳任务，彻底杜绝了因频繁重连导致的系统线程泄露。

### 3. 数据质量赋能与时钟对齐 (`TradeEventProcessor.java`) [H-C5/H-C4]
- **有符号时钟漂移 (`clockSkewMs`)**：在事件流入口同时记录交易所事件时间与本地 NTP 校准时间，精准捕获因交易所引擎过载或本地网络延迟产生的有符号时延偏差（可为负值），不作粗暴的归零夹断。
- **配置一致性**：通过 `TradeEventEnricher` 归一化币对映射，删除重复的冗余清洗代码，确保 DQ 评分体系完全一致。

### 4. 压力主动降载降级 (`CollectorLoadSheddingPolicy.java`)
- **缓冲队列监控**：Ingress 缓冲队列采用环形非阻塞结构。当高频网络风暴导致队列占比超过 `pressure-threshold-ratio` (默认 80%) 时，自动触发**限流与主动降载机制**。
- **核心保留**：优先释放次要交易对的数据订阅，仅保留 `core-symbols` (如 `BTC-USDT`、`ETH-USDT`)。当系统处理水位回落并持续稳定后，自动重新订阅全量交易对，具备强大的自愈能力。

### 5. 极速重连与防抖管理 (`BinanceEndpointManager.java` / `BybitWebSocketClient.java`) [H-C7]
- **快速自重连**：当 Bybit 或 Binance 链接因网络波动被远端关闭（`onClose`）时，立即激活指数退避（Exponential Backoff）重连监听器。
- **端点惩罚机制**：Binance 适配器动态计算各端点延迟。遇到限频（418/429）或链接错误时，触发 `endpoint-penalty-ms` 惩罚逻辑，自动拉黑故障端点并无缝切换至备用 API 节点，确保高可用采集。

---

## 🔧 启动与环境依赖

1. **必要依赖**：
   - **Kafka**：持久化标准化交易流。
   - **Redis**：领导力协调与高频状态统计缓存。
2. **核心环境变量**：
   - `COLLECTOR_LEADERSHIP_ENABLED`：是否启用主备选举（多副本部署必须设为 `true`）。
   - `OKX_SYMBOLS` / `BINANCE_SYMBOLS` / `BYBIT_SYMBOLS`：配置订阅的交易对列表。
