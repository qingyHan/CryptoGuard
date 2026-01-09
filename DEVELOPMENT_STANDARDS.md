# Crypto 项目核心开发规范 (V1.0)

本规范旨在确保 `crypto` 项目各微服务（API, Collector, Flink）及前端之间的数据一致性、接口规范性和系统健壮性。所有后续开发与重构**必须**严格遵守本规范。

---

## 1. 核心数据格式规范

### 1.1 交易对符号 (Symbol)
*   **标准格式**：`BASE-QUOTE` (中间带连字符，大写)
*   **示例**：`BTC-USDT`, `ETH-USDT`
*   **禁止格式**：`BTCUSDT` (Binance 风格), `btcusdt` (小写), `BTC_USDT` (下划线)
*   **适用范围**：
    *   MySQL (`symbol_config`, `strategy_config`)
    *   ClickHouse (`trade_details`, `kline_data`)
    *   Redis Keys
    *   Kafka Messages
    *   API 请求/响应参数
    *   前端显示与内部逻辑

### 1.2 时间与日期 (Time & Date)
*   **后端存储/传输**：统一使用 **Unix Timestamp (毫秒级 Long)** 或 **ISO-8601 字符串**。
    *   数据库存储：`DATETIME` 或 `TIMESTAMP` (MySQL), `DateTime` (ClickHouse)
    *   API JSON 响应：推荐使用 **Long (毫秒时间戳)**，避免时区解析歧义。
*   **前端展示**：由前端根据用户本地时区格式化。
*   **时区标准**：后端系统内部统一使用 `UTC+8` (Asia/Shanghai) 或 `UTC`，并在 `Dockerfile` 中显式设置。目前项目倾向于 `Asia/Shanghai`。

### 1.3 价格与数量 (Price & Amount)
*   **Java 类型**：`BigDecimal` (禁止使用 `Double`/`Float` 进行计算)。
*   **数据库类型**：`DECIMAL(18, 8)` (价格/数量), `DECIMAL(20, 8)` (金额/成交额)。
*   **精度处理**：计算时保留足够精度，展示时根据 `symbol_config` 表中的 `price_precision` 字段截断。

---

## 2. API 接口设计规范 (RESTful)

### 2.1 路径命名
*   **风格**：kebab-case (小写，连字符分隔)
*   **前缀**：`/api/{module}/{resource}`
*   **示例**：
    *   ✅ `/api/market/kline`
    *   ✅ `/api/alerts/statistics`
    *   ❌ `/api/market/getKline` (动词冗余)
    *   ❌ `/api/alertStats` (命名不层级化)

### 2.2 响应结构
所有 HTTP 接口必须返回统一的 JSON 结构：
```json
{
  "code": 200,          // 业务状态码：200成功，其他失败
  "message": "success", // 提示消息
  "data": { ... },      // 业务数据，失败时可为 null
  "timestamp": 1678888888000
}
```

### 2.3 分页规范
*   **请求参数**：`page` (页码，从1开始), `size` (每页条数)
*   **响应结构**：
```json
{
  "list": [ ... ],
  "total": 100,
  "page": 1,
  "size": 10,
  "totalPages": 10
}
```

---

## 3. 基础设施规范

### 3.1 Kafka Topic 命名
*   **风格**：`crypto-{business}-{type}`
*   **现有标准**：
    *   `crypto-trades`: 原始交易流
    *   `crypto-kline`: 聚合 K 线数据
    *   `crypto-alerts`: 预警消息

### 3.2 Redis Key 命名
*   **风格**：`{service}:{module}:{id/type}`
*   **示例**：
    *   `monitor:kafka:status`
    *   `market:kline:BTC-USDT:1m`
    *   `strategy:config:1001`

### 3.3 日志规范
*   **禁止**：`System.out.println`, `e.printStackTrace()`
*   **必须**：使用 `Slf4j` 日志框架。
    *   `log.info`: 关键业务流程（启动、定时任务、状态变更）
    *   `log.debug`: 调试信息（参数、中间结果）
    *   `log.error`: 异常捕获（**必须**包含堆栈信息 `log.error("msg", e)`）
*   **前端**：生产环境禁止 `console.log`，使用封装的 `Logger` 工具。

---

## 4. 异常处理
*   **后端**：
    *   Service 层抛出自定义异常 (e.g., `BusinessException`).
    *   Controller 层**不捕获**异常，由 `@RestControllerAdvice` 全局异常处理器统一处理并转换为标准 JSON 响应。
*   **前端**：
    *   使用 Axios 拦截器统一处理非 200 响应（如 Token 过期跳转登录，错误提示 Toast）。

