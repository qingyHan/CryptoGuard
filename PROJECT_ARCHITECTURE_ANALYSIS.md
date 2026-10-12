# CryptoGuard 项目深度架构分析报告

> 分析日期：2026-09-10 | 分析范围：全仓库源码、配置、文档、部署脚本
> 分析方法：代码调用关系追踪 + 配置交叉验证 + 文档与代码一致性比对

---

## 1. 项目一句话定位

**CryptoGuard 是一个面向加密货币市场的实时异常交易预警与智能分析平台**，以"证据可信、运行可信、决策可复盘"为核心原则，整合多交易所实时行情采集、Flink 流计算、AI 认知推理和可视化工作台，实现从原始成交到告警推送的端到端实时链路。

---

## 2. 30 秒项目介绍

CryptoGuard 从 OKX、Binance、Bybit 等交易所通过 WebSocket 实时采集逐笔成交数据，经 Kafka 进入 Flink 流计算集群完成 DQ 质量门禁、K 线聚合、跨交易所套利检测和 CEP 复杂事件匹配，产生的告警通过 API 服务写入 MySQL 并经 WebSocket 实时推送到 Vue3 前端工作台。Python AI Sidecar 独立承担 Agent/LLM 推理、告警归因解释（Why-Engine）和自然语言→CEP 规则编译，通过内部 HTTP 接口与 Java API 网关协作。系统采用 MySQL（业务）+ ClickHouse（数仓分层）+ Redis（热状态）+ PostgreSQL/pgvector（Agent 会话与案例库）的多存储架构，配套 Prometheus + Grafana 可观测体系。

---

## 3. 项目解决的问题和使用场景

### 3.1 核心问题

| 问题 | 系统应对 |
|------|----------|
| 加密货币市场 7×24 高波动，人工盯盘不可行 | 实时流计算 + 自动告警 |
| 多交易所数据质量参差不齐、来源不可信 | DQ（Data Quality）信任体系 + 跨源证伪 |
| 告警触发后缺乏可解释的归因 | Why-Engine + Agent 证据研判 |
| 策略效果无法量化评估 | 决策质量 KPI + 回测 + 模拟盘 |
| 数据链路复杂、故障难定位 | 数据血缘 + 全链路延迟监控 + DQ 事件生命周期 |

### 3.2 目标用户与场景

- **量化交易员/研究员**：实时监控套利机会、异常波动，回测策略
- **风控/合规人员**：异常交易预警、DQ 事件处置、数据质量审计
- **平台运维**：数据流监控、Flink 作业管理、存储治理
- **AI 助手用户**：通过自然语言查询市场状态、获取告警解释

### 3.3 项目成熟度判断

**事实（代码可确认）**：
- 完整的多模块 Maven 工程，JaCoCo 覆盖率门禁（30% 行/分支）
- 12 个 Flink 作业、24 个 API 控制器、80+ 服务类
- Docker Compose 全栈编排，含健康检查和迁移初始化
- 完善的 DQ 体系、告警生命周期、多租户/角色权限
- 生产级密钥轮换协议（三阶段 prepare→activate→finalize）

**推断**：
- 项目处于**生产就绪/早期生产阶段**，而非原型。代码中有大量生产治理逻辑（密钥轮换、存储治理、发布门禁、影子模型对比）
- 部分功能为特性开关默认关闭（盘口深度、资金费率历史、CEP 规则运行时、模型训练），说明这些是进阶能力

**未知**：
- 实际生产部署规模和 SLA 数据
- 真实用户量和告警量

---

## 4. 技术栈与运行环境

### 4.1 语言与框架

| 层 | 技术 | 版本 | 用途 |
|----|------|------|------|
| 后端 API | Java + Spring Boot | 21 / 3.5.11 | HTTP/WebSocket 网关、业务逻辑 |
| 流计算 | Java + Apache Flink | 2.0.0 | 实时 ETL、聚合、CEP、套利 |
| AI 侧车 | Python + FastAPI | 3.12 / 最新 | Agent、LLM、Why-Engine |
| 前端 | Vue3 + Vite + Element Plus + ECharts | - | 工作台可视化 |
| 消息队列 | Apache Kafka | 3.9.0 | 异步解耦、流缓冲 |
| 业务数据库 | MySQL | 8.4.0 | 告警、用户、策略、模拟盘 |
| 分析数据库 | ClickHouse | 0.7.1 JDBC | ODS/DWD/DWS/ADS 分层 |
| 缓存/热状态 | Redis | Jedis 5.2.0 | 实时价格、深度快照、信任信号 |
| Agent 存储 | PostgreSQL + pgvector | - | 会话持久化、案例库向量检索 |
| 可观测 | Prometheus + Grafana | - | 指标采集与可视化 |
| 构建 | Maven + Shade | - | Java 多模块构建 |
| ORM | MyBatis-Plus + Druid | 3.5.5 / 1.2.23 | 数据访问与连接池 |

### 4.2 关键依赖在代码中的实际作用

- **Flink CEP**：`CepRuleRuntimeJob` 运行时动态加载 CEP 规则匹配 K 线模式
- **Flink RocksDB StateBackend**：大状态 K 线窗口聚合
- **LangGraph**（Python）：Agent 有状态多轮对话编排 + PostgreSQL checkpointer
- **OpenAI SDK**（Python）：LLM 网关，支持主备双模型 + 五步降级
- **STOMP over WebSocket**（Java）：`WebSocketPushService` 实时推送告警到前端
- **Micrometer**：全链路延迟指标（`ws.push.event.time.lag.ms` 等）

---

## 5. 项目目录与模块地图

### 5.1 顶层目录

```
crypto/
├── crypto-common/          # 共享契约：实体、常量、DQ、工具
├── crypto-collector/       # 交易所数据采集与融合
├── crypto-flink-jobs/      # Flink 流计算作业（12个）
├── crypto-api-service/     # HTTP/WebSocket 网关 + 业务服务
├── crypto-cognition/       # Java 确定性认知（证据、Why、案例库）
├── crypto-cognition-py/    # Python AI Sidecar（Agent/LLM）
├── crypto-cognition-sdk/   # Python SDK
├── crypto-frontend/        # Vue3 前端工作台
├── docker/                 # 数据库迁移、初始化脚本
├── deploy/                 # 生产部署配置（K8s/Argo）
├── docs/                   # 架构决策(ADR)、评审、开发规范
├── document/               # 面向学习者的完整技术文档体系
├── scripts/                # 本地启动、构建、运维脚本
├── tests/                  # 集成测试、契约测试
└── tools/                  # 辅助工具
```

### 5.2 模块清单

| 模块 | 目录位置 | 核心职责 | 输入 | 输出 | 上游依赖 | 下游调用者 | 重要程度 |
|------|----------|----------|------|------|----------|------------|----------|
| **common** | `crypto-common/` | 共享数据契约、Kafka Topic 常量、DQ 工具、枚举 | - | TradeEvent、AlertRecord 等实体类 | 无 | 所有 Java 模块 | ★★★★★ |
| **collector** | `crypto-collector/` | 多交易所 WebSocket 采集、行情融合、湖仓归档、Leader 选举 | 交易所 WS 流 | Kafka(crypto-trades)、ClickHouse 融合行情、Parquet 归档 | common | Flink Jobs | ★★★★★ |
| **flink-jobs** | `crypto-flink-jobs/` | 实时 ETL、DQ 过滤、K 线聚合、套利检测、CEP、特征快照 | Kafka 流 | Kafka(alerts/kline/dwd)、ClickHouse | common | API Service | ★★★★★ |
| **api-service** | `crypto-api-service/` | HTTP REST + WebSocket 网关、告警生命周期、用户/权限、回测、模拟盘、存储治理 | Kafka alerts、HTTP 请求、Python Sidecar | MySQL、WebSocket 推送、前端响应 | common, cognition | Frontend, Python Sidecar | ★★★★★ |
| **cognition(Java)** | `crypto-cognition/` | 确定性认知：证据图、Why-Engine 规则、案例库模型、沙箱执行 | 告警数据、市场数据 | 证据链、解释报告 | common | api-service | ★★★★ |
| **cognition-py** | `crypto-cognition-py/` | AI Sidecar：Agent 编排、LLM 网关、Why-Engine、NL→CEP 编译、叙事报告 | HTTP 请求（来自 API）、Java API 数据 | SSE 流、Agent 响应、解释 | Java API (内部) | api-service (网关转发) | ★★★★★ |
| **frontend** | `crypto-frontend/` | Vue3 工作台：行情、套利、告警、DQ、Agent、模拟盘 | HTTP API + WebSocket | 用户界面 | api-service | 最终用户 | ★★★★ |
| **cognition-sdk** | `crypto-cognition-sdk/` | Python SDK，封装 Sidecar 调用 | - | SDK 接口 | - | 外部 Python 项目 | ★★ |

### 5.3 已废弃/实验性模块

- **`crypto-cognition`（Java 端 Agent 实现）**：已全面退役，Java 不再持有 LLM 客户端，仅保留确定性能力和迁移期降级。代码中 `cognition/` 包仍存在但作为库被 API 引用
- **`document/old/`**：旧版本文档，保留作检索线索，不能覆盖当前源码事实
- **FastJSON**：已从依赖中移除，POM 中保留版本号占位仅为避免历史子 POM 解析失败

---

## 6. 系统整体架构

### 6.1 架构图

```mermaid
graph TB
    subgraph 数据采集层
        EX[OKX / Binance / Bybit WebSocket]
        COL[Collector Service<br/>DataCollectorService / FusionPriceEngine]
        LAKE[Lakehouse Parquet Archive]
    end

    subgraph 消息队列层
        KAFKA[Kafka<br/>crypto-trades / crypto-trades-dwd<br/>crypto-alerts / crypto-arbitrage / crypto-kline]
    end

    subgraph 流计算层
        FLINK[Flink Cluster<br/>JobManager + 2 TaskManagers]
        J1[TradeIngestJob<br/>ODS 写入]
        J2[DwdEtlJob<br/>DQ 过滤/去重]
        J3[KlineAggregationJob<br/>K线聚合+告警]
        J4[CrossExchangeArbitrageJob<br/>跨所套利]
        J5[CepRuleRuntimeJob<br/>CEP 规则匹配]
        J6[DqDiagnosticJob<br/>DQ 诊断]
    end

    subgraph 存储层
        CH[(ClickHouse<br/>ODS/DWD/DWS/ADS)]
        MYSQL[(MySQL<br/>业务数据)]
        REDIS[(Redis<br/>热状态/价格/深度)]
        PG[(PostgreSQL+pgvector<br/>Agent会话/案例库)]
    end

    subgraph API网关层
        API[API Service<br/>Spring Boot 3.5]
        WS[WebSocket STOMP<br/>/topic/alerts]
        KCONS[KafkaConsumerService]
    end

    subgraph AI认知层
        PY[Python Sidecar<br/>FastAPI + LangGraph]
        AGENT[Agent Orchestrator]
        WHY[Why-Engine]
        LLM[LLM Gateway<br/>主备+五步降级]
    end

    subgraph 前端层
        FE[Vue3 Workbench<br/>行情/套利/告警/DQ/Agent/模拟盘]
    end

    subgraph 可观测层
        PROM[Prometheus]
        GRAF[Grafana]
    end

    EX -->|WS 逐笔成交| COL
    COL -->|TradeEvent JSON| KAFKA
    COL -->|融合行情| CH
    COL -->|归档| LAKE

    KAFKA -->|crypto-trades| J1
    KAFKA -->|crypto-trades| J2
    J1 --> CH
    J2 -->|crypto-trades-dwd| KAFKA
    KAFKA -->|crypto-trades-dwd| J3
    KAFKA -->|crypto-trades-dwd| J4
    KAFKA -->|crypto-kline| J5
    J3 -->|crypto-alerts| KAFKA
    J3 -->|crypto-kline| KAFKA
    J4 -->|crypto-arbitrage| KAFKA
    J5 -->|crypto-alerts| KAFKA
    J2 -->|DQ隔离| KAFKA

    KAFKA -->|crypto-alerts / crypto-arbitrage| KCONS
    KCONS -->|持久化| MYSQL
    KCONS -->|实时推送| WS
    API --> MYSQL
    API --> CH
    API --> REDIS
    API -->|内部HTTP| PY
    PY -->|查询数据| API
    PY --> PG
    PY --> LLM

    WS -->|STOMP| FE
    API -->|REST| FE

    API -.->|metrics| PROM
    COL -.->|metrics| PROM
    FLINK -.->|metrics| PROM
    PROM --> GRAF
```

### 6.2 架构风格判定

**事实（代码可确认）**：
- **分层架构**：采集层 → 消息层 → 流计算层 → API 网关层 → 前端层，层间通过 Kafka/HTTP 解耦
- **事件驱动架构**：核心链路完全基于 Kafka 事件流，告警产生后异步消费
- **流水线架构**：Flink 作业构成 DWD→K线→告警的处理流水线
- **Sidecar 模式**：Python AI 能力以独立 Sidecar 进程运行，Java API 通过内部 HTTP 调用

**推断**：
- 非微服务架构：Java 侧为模块化单体（common + collector + flink + api + cognition 共享 Maven 模块），但部署时各服务独立容器化
- 无插件架构：Flink CEP 规则运行时是最接近"插件"的机制，但整体不是插件化设计

### 6.3 系统启动顺序

```mermaid
sequenceDiagram
    participant Infra as 基础设施
    participant Kafka as Kafka+TopicInit
    participant DB as MySQL/PG/CH/Redis
    participant Flink as Flink集群
    participant Collector as Collector
    participant API as API Service
    participant Py as Python Sidecar
    participant FE as Frontend

    Note over Infra: docker-compose up
    Infra->>DB: 启动 MySQL/PostgreSQL/ClickHouse/Redis
    Infra->>Kafka: 启动 Kafka + Topic 初始化容器
    Kafka->>Kafka: 创建所有 Topic + 分区
    DB->>DB: Flyway 迁移 + 管理员初始化
    Infra->>Flink: 启动 JobManager + TaskManager
    Flink->>Flink: 等待 JobManager ready
    Infra->>Flink: flink-job-submitter 提交作业
    Flink->>Kafka: 消费 crypto-trades
    Infra->>Collector: 启动采集服务
    Collector->>Kafka: 生产 TradeEvent
    Infra->>API: 启动 API 服务
    API->>DB: 初始化数据源
    API->>Kafka: 注册消费者
    Infra->>Py: 启动 Python Sidecar
    Py->>PG: 初始化会话表
    Py->>API: 健康检查
    Infra->>FE: 启动 Vite (本地) / Nginx (Docker)
    FE->>API: 代理 API 请求
```

---

## 7. 核心组件及协作关系

### 7.1 组件角色矩阵

| 角色 | 组件 | 关键类/文件 |
|------|------|-------------|
| **系统入口（数据）** | Collector | `DataCollectorService`、`TradeEventProcessor` |
| **系统入口（用户）** | API Service | `ApiApplication`、24 个 Controller |
| **任务调度/流程控制** | Flink JobManager | `TradeIngestJob`、`DwdEtlJob`、`KlineAggregationJob` |
| **核心计算** | Flink TaskManagers | 窗口聚合、CEP 匹配、套利计算 |
| **数据转换** | Collector + Flink | `TradeEventEnricher`、DwdEtlJob 的 DQ 过滤 |
| **持久化** | API Service + Flink Sink | `AlertService.ingestAlert()`、`TradeClickHouseSink` |
| **对外展示** | Frontend + WebSocket | `WebSocketPushService`、Vue3 视图 |
| **AI 推理** | Python Sidecar | `agent.py`、`why_engine/`、`llm/` |

### 7.2 核心协作：告警从产生到推送

```mermaid
sequenceDiagram
    participant EX as 交易所
    participant COL as Collector
    participant K as Kafka
    participant FL as Flink KlineJob
    participant API as API KafkaConsumer
    participant DB as MySQL
    participant WS as WebSocket
    participant FE as Frontend
    participant NOTIFY as 通知路由

    EX->>COL: WS 逐笔成交
    COL->>COL: TradeEventEnricher 富化+DQ初检
    COL->>K: crypto-trades (TradeEvent JSON)
    K->>FL: 消费 DWD 流
    FL->>FL: 窗口聚合 K线 + 异常检测
    alt 触发告警条件
        FL->>K: crypto-alerts (AlertRecord JSON)
    end
    K->>API: consumeAlert (手动ACK)
    API->>API: objectMapper 解析 AlertRecord
    API->>DB: alertService.ingestAlert()<br/>去重/降噪/生命周期
    DB-->>API: AlertIngestionResult
    alt 新告警 CREATED
        API->>API: matchAndUpdateStrategy 匹配策略
        API->>WS: pushAlert /topic/alerts
        WS->>FE: STOMP 消息
        API->>NOTIFY: AlertNotificationRoutingService<br/>Webhook/Email/Telegram
    end
    API->>K: ack.acknowledge()
```

### 7.3 隐式依赖与关键节点

**单点风险（事实）**：
- **Kafka** 是整个实时链路的中枢，所有异步数据流经过 Kafka
- **API Service** 同时承担 HTTP 网关、Kafka 消费者、WebSocket 推送者三重角色，是用户面的单点
- **Python Sidecar** 的 LLM 网关是 AI 能力的单点，但有主备模型 + 五步降级 + facts_only 降级模式

**隐式依赖（推断）**：
- `KafkaTopics.contracts()` 定义了 Topic 契约，但运行时是否强制校验取决于 `ReleaseGateService`
- Collector 的 Leader 选举（`CollectorLeadershipCoordinator`）依赖 Redis，多实例部署时需确认
- Flink 作业的 exactly-once 语义依赖 Kafka 事务和 Checkpoint 配置

---

## 8. 核心业务流程

### 8.1 流程一：实时交易→K线→告警（主业务链路）

**触发条件**：交易所产生新的逐笔成交

**调用链**：
```
交易所 WS → DataCollectorService.onMessage()
  → TradeEventEnricher.enrich()  // 富化：符号映射、时间归一、来源标记
  → TradeEventProcessor.process()  // DQ 初检、序列化
  → KafkaTemplate.send(crypto-trades)
  → Flink DwdEtlJob  // DQ 过滤、去重、信任评分
  → Kafka(crypto-trades-dwd)
  → Flink KlineAggregationJob  // 1m/5m/15m 窗口聚合
  → 异常检测逻辑（价格波动、成交量异常）
  → Kafka(crypto-alerts) + Kafka(crypto-kline)
  → API KafkaConsumerService.consumeAlert()
  → AlertService.ingestAlert()  // MySQL 持久化 + 去重降噪
  → WebSocketPushService.pushAlert()  // 前端实时推送
  → AlertNotificationRoutingService  // 外部通知（可选）
```

**关键判断**：
- `TradeEvent.isValid()`：schema 校验，非法数据进 DLQ
- `DwdEtlJob` DQ 规则：价格范围、时间戳合理性、来源信任度
- `KlineAggregationJob` 告警阈值：价格变动率、成交量 Z-Score
- `AlertService.ingestAlert()` 去重：相同 symbol+type+时间窗口内合并

**失败分支**：
- Kafka 生产失败 → `TradeDlqEnvelope` 写入 `crypto-trades-dlq`
- Flink 解码失败 → `crypto-ingest-malformed`
- API 消费失败 → 不提交 offset，容器重试，最终进 DLT
- WebSocket 推送失败 → 不影响持久化，告警已在 MySQL 中

**相关文件**：
- `crypto-collector/.../DataCollectorService.java`
- `crypto-flink-jobs/.../DwdEtlJob.java`
- `crypto-flink-jobs/.../KlineAggregationJob.java`
- `crypto-api-service/.../KafkaConsumerService.java`
- `crypto-api-service/.../service/impl/AlertServiceImpl.java`

---

### 8.2 流程二：AI Agent 对话与告警解释

**触发条件**：用户在前端 Agent 工作台发送消息，或点击告警的"解释"按钮

**调用链**：
```
前端 → POST /api/cognition/agent/chat (SSE)
  → API CognitionController  // 网关转发 + 准入控制
  → CognitionStreamAdmissionGuard  // 并发/预算门禁
  → HTTP 转发到 Python Sidecar /api/cognition/agent/chat
  → Python agent.py chat_endpoint()
  → SessionStore 加载/创建会话 (PostgreSQL)
  → AgentOrchestrator.run()  // LangGraph 编排
    → ToolRegistry 调用工具（查询行情/告警/K线）
      → HTTP 回调 Java API /api/internal/*
    → LLM Gateway.chat()  // 主模型，失败降级
    → Why-Engine 归因分析（如请求解释）
  → SSE 流式返回 token
  → API 透传 SSE 到前端
  → SessionStore 持久化消息/步骤 (PostgreSQL)
```

**关键判断**：
- `mode: agent vs facts_only`：facts_only 跳过 LLM 推理，仅返回事实数据
- `CognitionStreamAdmissionGuard`：控制并发 SSE 连接数，防止资源耗尽
- LLM 网关五步降级：主模型 → 备用模型 → 缩短上下文 → facts_only → 错误提示

**失败分支**：
- PostgreSQL 不可达 → chat 返回 503，run（无状态）仍可用
- LLM 全部失败 → 降级到 facts_only 模式
- Java API 内部调用失败 → Agent 工具调用返回错误，LLM 可感知并调整

**相关文件**：
- `crypto-cognition-py/src/.../api/routes/agent.py`
- `crypto-cognition-py/src/.../agent/`（orchestrator, tools, session_store, checkpoint）
- `crypto-api-service/.../controller/CognitionController.java`
- `crypto-api-service/.../service/CognitionStreamAdmissionGuard.java`

---

### 8.3 流程三：跨交易所套利检测

**触发条件**：DWD 流中同一交易对在不同交易所出现价格差异

**调用链**：
```
Kafka(crypto-trades-dwd) → Flink CrossExchangeArbitrageJob
  → keyBy(symbol) 分区
  → 维护各交易所最新价格状态 (RocksDB)
  → 计算价差率 = (max_price - min_price) / min_price
  → 扣除手续费后判断是否有套利空间
  → Kafka(crypto-arbitrage) (ArbitrageAlertEvent)
  → API KafkaConsumerService.consumeArbitrage()
  → 直接 WebSocket 推送 /topic/arbitrage
  → 前端套利工作台实时展示
```

**关键判断**：
- 价差阈值配置（环境变量或策略配置）
- 手续费扣除逻辑
- 最小样本数要求（避免单条异常触发）

**相关文件**：
- `crypto-flink-jobs/.../CrossExchangeArbitrageJob.java`
- `crypto-common/.../entity/ArbitrageAlertEvent.java`

---

### 8.4 流程四：DQ（数据质量）事件生命周期

**触发条件**：Flink DwdEtlJob 检测到低质量数据

**调用链**：
```
DwdEtlJob → DQ 规则引擎检测异常
  → Kafka(crypto-trades-dq-quarantine) (DqRejectedTradeEvent)
  → API KafkaConsumerService 消费 DQ 事件
  → WebSocket 推送到 DQ 工作台
  → DqIncidentMonitorService 创建/更新 DQ 事件
  → DqIncidentLifecycleTransitions 状态机
    (DETECTED → CONFIRMED → REMEDIATING → RESOLVED / SUPPRESSED)
  → DqIncidentAutoRemediationPlans 生成处置建议
  → MySQL 持久化事件 + 审计历史
  → DqDiagnosticJob (Flink) 深度诊断
```

**相关文件**：
- `crypto-api-service/.../service/DqIncident*.java`（10+ 个类）
- `crypto-flink-jobs/.../DqDiagnosticJob.java`
- `crypto-common/.../dq/`

---

## 9. 核心数据模型

### 9.1 TradeEvent（原子数据单元）

**位置**：`crypto-common/.../entity/TradeEvent.java`

这是整个系统最核心的数据结构，从采集到归档全程使用。

| 字段 | JSON Key | 类型 | 含义 |
|------|----------|------|------|
| schemaVersion | sv | String | 契约版本，如 "trade-event" |
| eventId | id | String | 跨链路稳定事件标识（UUID） |
| eventType | e | String | 事件类型（trade 等） |
| eventTime | E | Long | 事件时间（毫秒时间戳） |
| symbol | s | String | 规范化交易对（BTC-USDT） |
| sourceExchange | x | String | 来源交易所（okx/binance/bybit） |
| sourceSymbol | ss | String | 交易所原始 symbol |
| tradeId | t | Long | 交易 ID（数字型） |
| sourceTradeId | tid | String | 原始成交 ID（保留非数字） |
| price | p | BigDecimal | 成交价格 |
| quantity | q | BigDecimal | 成交数量 |
| buyerOrderId | b | Long | 买方订单 ID |
| sellerOrderId | a | Long | 卖方订单 ID |
| tradeSide | m | Boolean | 主动方（true=买方主动） |

**校验方法**：`isValid()` — 检查必填字段、时间戳范围（2000-2999）、价格数量非负

### 9.2 AlertRecord（告警记录）

**位置**：`crypto-common/.../entity/AlertRecord.java`

| 字段 | 含义 |
|------|------|
| id | 自增主键 |
| externalAlertId | 外部告警标识（跨系统追踪） |
| symbol | 交易对 |
| alertType | 告警类型（枚举：PRICE_VOLATILITY, VOLUME_SPIKE, ARBITRAGE, DQ, CEP 等） |
| severity | 严重级别（INFO/WARNING/CRITICAL） |
| triggerTime | 触发时间 |
| strategyId | 关联策略 ID |
| status | 生命周期状态（NEW/ACKNOWLEDGED/RESOLVED/SUPPRESSED） |
| payload | 告警详情 JSON |
| evidenceRefs | 证据引用列表 |

### 9.3 KlineData（K线数据）

**位置**：`crypto-common/.../entity/KlineData.java`

标准 OHLCV 结构：open/high/low/close/volume，附加 symbol、interval、eventTime、sourceExchange、trustScore。

### 9.4 API 业务实体（MySQL）

**位置**：`crypto-api-service/.../entity/`（25 个实体类）

关键实体：
- `User` / `Role` / `UserRole` / `Tenant` / `RefreshToken`：多租户权限体系
- `AlertRecordPO`：告警持久化对象（与 common 的 AlertRecord 对应）
- `StrategyConfig`：策略配置
- `SymbolConfig` / `InstrumentDim`：交易对维度表
- `PaperTradingPosition` / `PaperTradingTrade`：模拟盘
- `BacktestRun` / `BacktestRunTag`：回测
- `ModelRegistryEntryEntity` / `ModelTrainingRunEntity`：模型注册与训练
- `AlertNotificationRule` / `AlertNotificationDelivery`：告警通知
- `ApiAuditLog`：API 审计日志

### 9.5 Python Sidecar 数据模型

**位置**：`crypto-cognition-py/src/.../`

- `ChatSession` / `ChatMessage` / `ChatStep`：Agent 会话模型（PostgreSQL 持久化）
- `AgentResponse`：Agent 响应结构
- Pydantic `BaseModel` + `to_camel` 别名生成器，与 Java 侧 JSON 契约对齐

---

## 10. 数据流动全过程

### 10.1 数据流一：主业务数据流（逐笔成交→告警→前端）

```mermaid
graph LR
    A[交易所 WS<br/>原始JSON] --> B[Collector<br/>TradeEventEnricher]
    B -->|富化: symbol映射/<br/>时间归一/eventId生成| C[TradeEvent<br/>完整契约]
    C -->|JSON序列化| D[Kafka<br/>crypto-trades]
    D --> E[Flink TradeIngestJob]
    E -->|valid+persistable| F[ClickHouse<br/>ods_trades]
    E -->|invalid| G[Kafka<br/>crypto-trades-dlq]
    D --> H[Flink DwdEtlJob]
    H -->|DQ通过+去重| I[Kafka<br/>crypto-trades-dwd]
    H -->|DQ拒绝| J[Kafka<br/>crypto-trades-dq-quarantine]
    I --> K[Flink KlineAggregationJob]
    K -->|K线| L[Kafka<br/>crypto-kline]
    K -->|异常告警| M[Kafka<br/>crypto-alerts]
    M --> N[API KafkaConsumerService]
    N -->|ingestAlert| O[(MySQL<br/>alert_records)]
    N -->|pushAlert| P[WebSocket<br/>/topic/alerts]
    P --> Q[前端告警工作台]
```

**逐步说明**：

| 步骤 | 位置 | 模块/函数 | 数据结构变化 |
|------|------|-----------|-------------|
| 1 | 交易所 | WS 推送 | 原始 JSON（各交易所格式不同） |
| 2 | Collector | `DataCollectorService` → `TradeEventEnricher.enrich()` | 原始 JSON → `TradeEvent`（统一契约，补全 eventId/schemaVersion/symbol 映射） |
| 3 | Collector | `TradeEventProcessor` → KafkaTemplate | `TradeEvent` → JSON String → Kafka `crypto-trades` |
| 4 | Flink | `TradeIngestJob` | JSON → `DecodedKafkaRecord<TradeEvent>` → 过滤 valid → ClickHouse ODS |
| 5 | Flink | `DwdEtlJob` | `TradeEvent` → DQ 规则校验 → 去重 → `crypto-trades-dwd`；拒绝的进 `crypto-trades-dq-quarantine` |
| 6 | Flink | `KlineAggregationJob` | DWD `TradeEvent` → 窗口聚合 → `KlineData` → `crypto-kline`；异常检测 → `AlertRecord` → `crypto-alerts` |
| 7 | API | `KafkaConsumerService.consumeAlert()` | JSON → `AlertRecord` → `AlertService.ingestAlert()` → MySQL `AlertRecordPO` |
| 8 | API | `WebSocketPushService.pushAlert()` | `AlertRecord` → `AlertRealtimeView` DTO → STOMP 帧 → 前端 |

**字段变化追踪**：
- 采集阶段新增：`eventId`（UUID）、`schemaVersion`、`sourceExchange`、`sourceSymbol`
- DWD 阶段可能修改：`trustScore`（新增/更新）、过滤掉不满足 DQ 的事件
- K线阶段：从 `TradeEvent` 聚合为 `KlineData`，字段完全转换（OHLCV）
- 告警阶段：`AlertRecord` 新增 `triggerTime`、`severity`、`payload`（包含触发原因的 JSON）
- API 持久化：`AlertRecord`（common）→ `AlertRecordPO`（JPA 实体），新增 `id`、`createdAt`、`updatedAt`

**异常处理**：
- 采集失败 → DLQ（`crypto-trades-dlq`），保留 `TradeDlqEnvelope`
- 解码失败 → `crypto-ingest-malformed`，保留原始证据
- DQ 拒绝 → `crypto-trades-dq-quarantine`，不丢弃，可审计
- 消费失败 → 手动 ACK 模式，不提交 offset → 重试 → DLT

---

### 10.2 数据流二：用户请求触发的数据流（Agent 对话）

```mermaid
graph LR
    A[前端用户输入] -->|POST SSE| B[API CognitionController]
    B -->|准入检查| C[CognitionStreamAdmissionGuard]
    C -->|内部HTTP+Token| D[Python Sidecar<br/>/agent/chat]
    D -->|加载会话| E[(PostgreSQL<br/>agent_sessions)]
    D -->|LangGraph编排| F[AgentOrchestrator]
    F -->|工具调用| G[Java API<br/>/api/internal/*]
    G -->|查询| H[(MySQL/ClickHouse/Redis)]
    H -->|数据| G
    G -->|JSON| F
    F -->|LLM推理| I[LLM Gateway]
    I -->|主模型| J[OpenAI兼容API]
    I -->|降级| K[备用模型]
    F -->|SSE token流| D
    D -->|透传| B
    B -->|透传| A
    D -->|异步持久化| E
```

**关键特征**：
- 双向通信：Python Sidecar 调用 Java API 获取数据，Java API 调用 Python Sidecar 做推理
- 内部鉴权：双向使用不同的 internal token（`JAVA_API_INTERNAL_TOKEN` vs `COGNITION_PY_INTERNAL_TOKEN`）
- SSE 流式：Agent 响应通过 Server-Sent Events 逐 token 返回
- 会话状态：PostgreSQL 持久化，LangGraph checkpointer 支持中断恢复

---

### 10.3 数据流三：模型/算法/数据库之间的数据流（特征→模型→预测）

```mermaid
graph LR
    A[Kafka crypto-kline] --> B[Flink FeatureSnapshotJob]
    B -->|特征工程| C[FeatureSnapshot<br/>多维特征向量]
    C -->|写入| D[(ClickHouse<br/>dws_feature_snapshots)]
    C -->|写入| E[(Redis<br/>热特征)]
    D -->|训练数据| F[ControlledModelTrainingExecutor<br/>Python侧训练]
    F -->|ONNX模型| G[模型注册<br/>ModelVersionRegistry]
    G -->|发布| H[ModelPredictionClient<br/>API侧推理]
    E -->|实时特征| H
    H -->|预测信号| I[SignalOutcomeEvaluationScheduler]
    I -->|效果评估| J[(MySQL<br/>model_outcomes)]
    J -->|影子对比| K[ReadOnlyShadowComparisonExecutor]
```

**说明**：
- 此链路中 `CRYPTO_MODEL_TRAINING_ENABLED=false`（默认关闭），训练是受控的可选能力
- 模型推理在 Java API 侧通过 ONNX Runtime 执行（`ModelPredictionClient`）
- 影子模式（Shadow Comparison）：新模型与当前模型并行预测，只对比不生效
- 预测信号的效果通过 `SignalOutcomeEvaluationScheduler` 定时回评

---

## 11. 系统启动与运行过程

### 11.1 API Service 启动过程

1. **`ApiApplication.main()`** → Spring Boot 启动
2. 扫描 `com.crypto.api`、`com.crypto.common`、`com.crypto.cognition` 包
3. 加载 `application.yml` + `application-cognition.yml` + `application-monitor.yml`
4. 初始化 Druid 数据源（MySQL）、ClickHouse 连接、Redis（Jedis）
5. `AuthBootstrapInitializer`：创建默认管理员（密码来自环境变量）
6. `InstrumentSeedBootstrapInitializer`：初始化交易对维度数据
7. `ClickHouseSchemaInitializer`：确保 ClickHouse 表存在
8. `KafkaConsumerService`：注册 Kafka 消费者（alerts, arbitrage, dq-quarantine）
9. WebSocket（STOMP）启动，监听 `/ws` 端点
10. 定时任务启动：`StrategyMonitorService`（10s）、`DqMetricsScheduler`、`StorageGovernanceScheduler` 等
11. Tomcat 监听 8080 端口（容器内映射为 18080）

### 11.2 Collector 启动过程

1. **`CollectorApplication.main()`** → Spring Boot 启动
2. `DataCollectorService.init()`（`@PostConstruct`）：
   - 读取配置的交易对列表和来源配置
   - 为 OKX/Binance/Bybit 创建 WebSocket 客户端
   - 建立连接、订阅交易频道
   - `CollectorLeadershipCoordinator`：Leader 选举（Redis 锁）
   - 启动 `CollectorMonitorDaemon`：定期检查连接状态
3. `FusedMarketScheduler`：定时计算融合行情并写入 ClickHouse
4. `LakehouseParquetArchiveService`：归档到 Parquet（可选）

### 11.3 Python Sidecar 启动过程

1. **`main.py`** → FastAPI `lifespan` 上下文
2. 先绑定 HTTP/健康探针（不阻塞）
3. 后台异步初始化：
   - `SessionStore.initialize()`：PostgreSQL 会话表迁移（5 次指数退避重试）
   - `AgentCheckpointManager.initialize()`：LangGraph checkpointer
   - 清理过期会话（`AGENT_SESSION_RETENTION_DAYS`）
4. 注册路由：health, models, agent, brief, cognition
5. 安装内部鉴权中间件
6. Uvicorn 监听（默认 8000 端口）

### 11.4 Flink 作业提交

通过 `flink-job-submitter` 容器在启动时批量提交，作业包括：
- `TradeIngestJob`（必需）
- `DwdEtlJob`（必需）
- `KlineAggregationJob`（必需）
- `CrossExchangeArbitrageJob`（可选）
- `CepRuleRuntimeJob`（`FLINK_INCLUDE_CEP_JOB=false` 默认关闭）
- `DqDiagnosticJob`（必需）
- `DepthLiquidityJob`（`COLLECTOR_DEPTH_ENABLED=false` 默认关闭）
- `FeatureSnapshotJob`、`TrustScoreRollingJob`、`CrossSourceValidator`、`HistoryBackfillJob`

---

## 12. 外部接口、数据库和第三方依赖

### 12.1 API 接口概览

24 个 Controller，主要接口组：

| 接口组 | Controller | 路径前缀 | 用途 |
|--------|-----------|----------|------|
| 认证 | `AuthController` | `/api/auth` | 登录/刷新/登出 |
| 行情 | `MarketRealtimeController` | `/api/market` | 实时价格/深度 |
| 行情历史 | `MarketDataController` | `/api/market-data` | K线/历史数据 |
| 告警 | `AlertController` | `/api/alerts` | 告警 CRUD/统计 |
| 套利 | `ArbitrageController` | `/api/arbitrage` | 套利机会 |
| 策略 | `StrategyController` | `/api/strategies` | 策略配置 |
| 回测 | `BacktestController` / `BacktestRunController` | `/api/backtest` | 回测执行/结果 |
| 模拟盘 | `PaperTradingController` | `/api/paper-trading` | 模拟交易 |
| AI认知 | `CognitionController` | `/api/cognition` | Agent/Why/简报（转发到 Python） |
| DQ | `MonitorController` / `DataFlowMonitorController` | `/api/monitor` | DQ 事件/数据流监控 |
| 数据血缘 | `DataLineageController` | `/api/data-lineage` | 血缘追踪 |
| 管理 | `AdminSymbolController` / `AdminStorageController` | `/api/admin` | 管理后台 |
| 资金费率 | `FundingRateController` | `/api/funding-rate` | 资金费率（默认关闭） |
| 通知 | `AlertNotificationController` | `/api/alert-notifications` | 通知规则/投递 |
| 风险 | `RiskConfigController` | `/api/risk-config` | 风险配置 |

### 12.2 数据库

**MySQL**（`crypto_analysis` 库）：
- 业务表：users, roles, user_roles, tenants, refresh_tokens, api_audit_logs
- 告警表：alert_records, alert_notification_rules, alert_notification_deliveries
- 策略表：strategy_configs, symbol_configs, instrument_dim
- 模拟盘：paper_trading_positions, paper_trading_trades
- 回测：backtest_runs, backtest_run_tags
- 模型：model_registry_entries, model_training_runs, model_shadow_comparisons
- 存储治理：storage_usage_snapshots, data_retention_policies, lifecycle_job_runs

**ClickHouse**（`crypto_data` 库）：
- ODS 层：`ods_trades`（原始逐笔成交）
- DWD 层：`dwd_trades`（清洗后成交）
- DWS 层：`dws_klines`、`dws_feature_snapshots`、`dws_fused_tickers`
- ADS 层：`ads_dq_suspect_events`、`ads_alert_aggregates`
- 迁移文件位于 `docker/clickhouse/migrations/`

**Redis**：
- 实时价格缓存（`price:{symbol}`）
- 盘口深度快照（`depth:{symbol}`）
- 来源信任信号（`trust:{source}:{symbol}`）
- Collector Leader 选举锁
- DQ 短期偏离信号

**PostgreSQL**（+ pgvector）：
- `agent_sessions`、`agent_messages`、`agent_steps`：Agent 会话
- `case_library`：案例库（向量检索）
- LangGraph checkpointer 表

### 12.3 第三方依赖

| 依赖 | 用途 | 必需性 |
|------|------|--------|
| OKX/Binance/Bybit WebSocket API | 行情数据采集 | 必需（无数据则系统空转） |
| OpenAI 兼容 LLM API | AI 推理 | 可选（facts_only 模式不需要） |
| Telegram/Webhook/Email SMTP | 告警外送 | 可选（默认关闭） |
| Binance REST API | 资金费率历史 | 可选（默认关闭） |

---

## 13. 配置文件与环境变量

### 13.1 配置文件体系

| 文件 | 位置 | 用途 |
|------|------|------|
| `.env` | 根目录 | 本地运行时配置（不提交 git） |
| `.env.example` | 根目录 | 配置模板，生产配置清单 |
| `application.yml` | api-service/resources | Spring Boot 主配置 |
| `application-cognition.yml` | api-service/resources | 认知侧车集成配置 |
| `application-monitor.yml` | api-service/resources | 监控/指标配置 |
| `docker-compose.yml` | 根目录 | 全栈容器编排（37KB） |
| `crypto-cognition-py/.env.example` | sidecar | Sidecar 独立配置模板 |

### 13.2 关键环境变量

**运行时控制**：
- `COGNITION_PY_ENV=dev/prod`：Sidecar 环境
- `SPRING_PROFILES_ACTIVE=dev/prod`：Spring profile
- `FRONTEND_MODE=local/docker`：前端运行模式

**特性开关**（默认关闭的进阶能力）：
- `COLLECTOR_DEPTH_ENABLED=false`：盘口深度链路
- `FLINK_INCLUDE_CEP_JOB=false`：CEP 规则运行时
- `FUNDING_HISTORY_ENABLED=false`：资金费率历史
- `CRYPTO_MODEL_TRAINING_ENABLED=false`：受控模型训练
- `LEGACY_KLINE_SINK_ENABLED=true`：旧 K线双写迁移期（保持 true 直到迁移完成）

**安全密钥**（生产必须注入真实值）：
- `JWT_SECRET`：JWT 签名密钥
- `COGNITION_PY_INTERNAL_TOKEN`：Java→Python 内部令牌
- `JAVA_API_INTERNAL_TOKEN`：Python→Java 内部令牌（不得与上面复用）
- `COGNITION_PRINCIPAL_SIGNING_SECRET`：主体签名密钥（独立）
- `MYSQL_*_PASSWORD`、`POSTGRES_PASSWORD`、`CLICKHOUSE_PASSWORD`
- `LLM_PRIMARY_BASE_URL/MODEL/API_KEY`、`LLM_SECONDARY_*`
- 四组 `*_ROTATION` 值：平时为空，仅三阶段轮换时临时使用

**告警通知**（默认关闭）：
- `ALERT_WEBHOOK_ENABLED`、`ALERT_EMAIL_ENABLED`、`ALERT_TELEGRAM_ENABLED`
- `ALERT_NOTIFICATION_RETRY_ENABLED`、`ALERT_NOTIFICATION_DIGEST_ENABLED`

### 13.3 环境差异

- **开发环境**：`.env` 本地默认值，`POSTGRES_HOST_AUTH_METHOD=trust`，前端 Vite 热更新
- **生产环境**：必须通过密钥管理注入所有密钥，`COGNITION_PY_ENV=prod`，禁止复用本地默认值，前端运行在 Nginx 容器中

---

## 14. 异常处理和失败分支

### 14.1 数据链路异常处理

| 异常点 | 处理机制 | 代码位置 |
|--------|----------|----------|
| 交易所 WS 断连 | 自动重连 + 指数退避 + Leader 切换 | `BybitReconnectDispatcher`、健康协调器 |
| Kafka 生产失败 | 写入 DLQ `crypto-trades-dlq`（`TradeDlqEnvelope`） | `TradeEventProcessor` |
| Flink 解码失败 | 写入 `crypto-ingest-malformed`，保留原始证据 | `JsonKafkaRecordDeserializationSchema` |
| DQ 校验失败 | 写入 `crypto-trades-dq-quarantine`，不丢弃 | `DwdEtlJob` |
| 窗口迟到数据 | 写入 `crypto-trades-late` / `crypto-kline-late`，供补偿重放 | 各 Flink 作业 |
| API 消费失败 | 手动 ACK，不提交 offset → 重试 → DLT | `KafkaConsumerService` |
| WebSocket 推送失败 | 不影响持久化，告警已在 MySQL | `WebSocketPushService` |

### 14.2 AI 链路异常处理

| 异常点 | 处理机制 |
|--------|----------|
| PostgreSQL 不可达 | chat 返回 503，run（无状态）仍可用；后台 30s 重试 |
| LLM 主模型失败 | 五步降级：主→备→缩短上下文→facts_only→错误 |
| Java API 内部调用失败 | Agent 工具返回错误，LLM 可感知并调整策略 |
| SSE 连接超时 | `SPRING_MVC_ASYNC_REQUEST_TIMEOUT_MS=240000`（4分钟） |
| 并发超限 | `CognitionStreamAdmissionGuard` 拒绝新连接 |

### 14.3 全局异常处理

- Java：`@ControllerAdvice` + 自定义异常体系（`com.crypto.api.exception`）
- Python：FastAPI `global_exception_handler` 返回 500 + 通用错误信息
- 告警通知失败：重试调度器（`AlertNotificationRetryScheduler`）+ 死信记录

---

## 15. 当前实现的主要风险

### 15.1 高严重度

| # | 问题 | 位置 | 影响 | 依据 |
|---|------|------|------|------|
| 1 | **API Service 角色过重** | `crypto-api-service` | 同时是 HTTP 网关 + Kafka 消费者 + WebSocket 推送者 + 定时任务调度者，单点故障影响面大 | 代码事实：80+ service 类，24 controller，KafkaConsumerService，多个 @Scheduled |
| 2 | **Kafka 中枢单点** | 全链路 | Kafka 不可用则整个实时链路中断 | 架构事实：所有异步数据流经过 Kafka |
| 3 | **默认密钥/弱口令** | `.env.example` | 若生产未正确替换，存在严重安全风险 | 代码事实：`admin123456`、`changeme*`、`POSTGRES_HOST_AUTH_METHOD=trust` 在文档中被明确禁止但模板中存在 |

### 15.2 中严重度

| # | 问题 | 位置 | 影响 | 依据 |
|---|------|------|------|------|
| 4 | **双写迁移期遗留** | `LEGACY_KLINE_SINK_ENABLED=true` | 旧 K线 sink 与新 sink 并行写入，可能导致数据不一致或存储膨胀 | 配置事实：注释说明"保持 true 直到重复对账完成" |
| 5 | **特性开关碎片化** | 10+ 个 `*_ENABLED=false` | 大量默认关闭的能力增加了配置复杂度和测试矩阵 | 配置事实：depth, CEP, funding, training, notification 等 |
| 6 | **Java cognition 模块定位模糊** | `crypto-cognition/` | 已退役但仍作为库被引用，可能包含未清理的死代码 | 推断：README 明确"Java 不再持有 LLM 客户端"，但 cognition 包仍在 scanBasePackages 中 |
| 7 | **Collector 多实例 Leader 选举依赖 Redis** | `CollectorLeadershipCoordinator` | Redis 故障可能导致采集中断或双主 | 代码事实：基于 Redis 锁的 Leader 选举 |

### 15.3 低严重度/观察项

| # | 问题 | 位置 | 影响 |
|---|------|------|------|
| 8 | **文档体量大但可能与代码漂移** | `document/`（100+ 文件） | 旧文档（`document/old/`）保留作检索线索，新成员可能误读 |
| 9 | **测试覆盖率门禁仅 30%** | `pom.xml` JaCoCo 配置 | 核心链路可能缺乏充分测试 |
| 10 | **硬编码魔法数字** | 多处 | 如 `_MAX_QUERY_CHARS=8000`、`_MAX_HISTORY_MESSAGES=16` 等，部分可配置化 |
| 11 | **SpotBugs 不阻断构建** | `pom.xml` `failOnError=false` | 静态分析问题不会被强制修复 |
| 12 | **OWASP 依赖扫描默认跳过** | `pom.xml` `<skip>true</skip>` | 依赖漏洞不会在常规构建中被发现 |

---

## 16. 推荐的代码阅读顺序

### 第一步：建立全局认知（30 分钟）

1. `Readme.md` — 项目定位和运行形态
2. `pom.xml` — 技术栈和模块关系
3. `docker-compose.yml` — 服务拓扑和依赖关系
4. `.env.example` — 配置项和特性开关

### 第二步：理解核心数据契约（30 分钟）

5. `crypto-common/.../entity/TradeEvent.java` — 系统原子数据单元
6. `crypto-common/.../entity/AlertRecord.java` — 告警数据结构
7. `crypto-common/.../constants/KafkaTopics.java` — Topic 契约和数据流全景

### 第三步：追踪主数据链路（1 小时）

8. `crypto-collector/.../service/DataCollectorService.java` — 数据采集入口
9. `crypto-collector/.../service/TradeEventEnricher.java` — 数据富化
10. `crypto-flink-jobs/.../job/TradeIngestJob.java` — ODS 写入
11. `crypto-flink-jobs/.../job/DwdEtlJob.java` — DQ 过滤和清洗
12. `crypto-flink-jobs/.../job/KlineAggregationJob.java` — K线聚合和告警产生
13. `crypto-api-service/.../service/KafkaConsumerService.java` — 告警消费和推送

### 第四步：理解 API 层（45 分钟）

14. `crypto-api-service/.../ApiApplication.java` — 启动入口
15. `crypto-api-service/.../websocket/WebSocketPushService.java` — 实时推送
16. `crypto-api-service/.../controller/AlertController.java` — 告警 API
17. `crypto-api-service/.../service/impl/AlertServiceImpl.java` — 告警生命周期

### 第五步：理解 AI 认知层（45 分钟）

18. `crypto-cognition-py/src/.../main.py` — Sidecar 入口
19. `crypto-cognition-py/src/.../api/routes/agent.py` — Agent 路由
20. `crypto-cognition-py/src/.../agent/` — Agent 编排和工具
21. `crypto-api-service/.../controller/CognitionController.java` — Java 侧网关转发

### 第六步：深入专项（按需）

22. DQ 体系：`crypto-api-service/.../service/DqIncident*.java`
23. 套利：`crypto-flink-jobs/.../CrossExchangeArbitrageJob.java`
24. 模拟盘/回测：`PaperTradingService.java`、`BacktestService.java`
25. 存储治理：`StorageGovernanceService.java`

---

## 17. 新成员快速上手路线

### 第一天：跑起来 + 看全景

1. 阅读 `Readme.md` 和 `document/01-快速入门/01-项目是什么.md`
2. 运行 `.\scripts\Start-LocalProject.ps1`（Windows）启动全栈
3. 打开前端 `http://127.0.0.1:5173`，用默认管理员登录
4. 查看行情工作台、告警工作台，观察实时数据流动
5. 打开 Grafana `http://localhost:3000` 查看监控指标

### 第二天：理解数据链路

1. 阅读 `TradeEvent.java`，理解系统原子数据单元
2. 阅读 `KafkaTopics.java`，在纸上画出 Topic 之间的数据流
3. 用 `kafka-console-consumer` 观察 `crypto-trades` 和 `crypto-alerts` 主题
4. 跟踪一条告警从 Flink 到前端的完整路径（在 `KafkaConsumerService.consumeAlert()` 打断点）

### 第三天：修改一个低风险模块

**推荐小任务**：在告警列表页增加一个"按严重级别筛选"的功能
1. 前端：修改 `crypto-frontend/src/views/` 下告警列表组件，增加筛选下拉框
2. API：确认 `AlertController.queryAlerts()` 已支持 severity 参数（大概率已支持）
3. 测试：手动验证筛选功能
4. 这个任务涉及前端→API→MySQL 的完整查询链路，但不修改核心实时链路

### 必须记住的 10 个概念

1. **TradeEvent**：系统原子数据单元，全程使用的统一契约
2. **DQ（Data Quality）**：数据质量信任体系，低质数据不丢弃而是隔离
3. **DWD（Data Warehouse Detail）**：清洗后的标准事实流，是下游计算的统一输入
4. **Sidecar 模式**：Python AI 能力独立部署，Java API 通过内部 HTTP 调用
5. **手动 ACK**：Kafka 消费成功后才提交 offset，失败自动重试
6. **DLQ（Dead Letter Queue）**：死信队列，处理失败的消息不丢失
7. **Why-Engine**：告警归因解释引擎，回答"为什么触发这个告警"
8. **影子模式（Shadow）**：新模型与当前模型并行预测，只对比不生效
9. **三阶段密钥轮换**：prepare→activate→finalize，禁止原地单阶段替换
10. **特性开关**：大量进阶能力默认关闭，通过环境变量控制

### 必须理解的调用链

1. **主链路**：交易所 WS → Collector → Kafka → Flink(DWD→K线→告警) → API → MySQL + WebSocket → 前端
2. **AI 链路**：前端 → API(网关) → Python Sidecar(Agent+LLM) → Java API(工具回调) → 数据库
3. **DQ 链路**：Flink DwdEtlJob → DQ 隔离 → API DqIncident 状态机 → 处置/恢复

### 容易产生误解的地方

1. **crypto-cognition（Java）不是 AI 推理层**：它只保留确定性能力，LLM 推理已全部迁移到 Python Sidecar
2. **告警不是在 API 层产生的**：告警由 Flink 作业产生，API 只负责消费、持久化和推送
3. **ClickHouse 不是业务数据库**：它是分析数仓，业务数据在 MySQL
4. **前端不是直接连 Kafka**：所有实时数据通过 API 的 WebSocket（STOMP）推送
5. **`crypto-trades-dwd` 不是原始数据**：它是经过 DQ 过滤和去重后的清洗数据

---

## 18. 待确认问题

以下问题在代码中无法直接确认，需要与项目维护者沟通：

| # | 问题 | 影响范围 |
|---|------|----------|
| 1 | 生产环境实际部署的 Flink 作业并行度和 TaskManager 数量 | 性能容量评估 |
| 2 | `LEGACY_KLINE_SINK_ENABLED` 双写迁移的预计完成时间 | 存储成本和数据一致性 |
| 3 | Java `crypto-cognition` 模块中哪些类仍是活代码，哪些是已退役的死代码 | 代码清理和维护成本 |
| 4 | 生产环境的告警量（每天多少条）和 Kafka 消息吞吐量 | 性能瓶颈判断 |
| 5 | Python Sidecar 的 LLM 实际使用的模型和 token 消耗量 | 成本评估 |
| 6 | 多租户功能是否在生产中实际使用，还是单租户运行 | 权限模型复杂度 |
| 7 | 回测和模拟盘功能的实际使用频率 | 功能优先级判断 |
| 8 | `crypto-cognition-sdk` 的外部使用者 | SDK 维护优先级 |
| 9 | 盘口深度（Depth）链路是否有计划启用 | 架构演进方向 |
| 10 | 团队是否有计划将 API Service 拆分为更细粒度的微服务 | 架构演进方向 |

---

## 19. 项目知识地图总结

### 19.1 一句话总结

**CryptoGuard 是一个以 Kafka 为中枢、Flink 为计算引擎、Python Sidecar 为 AI 大脑、Java API 为统一网关的加密货币实时预警平台，核心价值在于"证据可信的实时告警 + 可解释的 AI 归因 + 可复盘的决策质量"。**

### 19.2 核心能力矩阵

| 能力 | 实现方式 | 成熟度 |
|------|----------|--------|
| 多交易所实时采集 | Collector WebSocket + Leader 选举 | 高 |
| 数据质量信任体系 | DQ 规则 + 跨源证伪 + 隔离而非丢弃 | 高 |
| 实时流计算 | Flink 12 作业 + CEP + RocksDB | 高 |
| 告警生命周期管理 | 去重/降噪/状态机/通知路由 | 高 |
| AI Agent 对话 | Python LangGraph + PostgreSQL 会话 | 中高 |
| 告警归因解释 | Why-Engine + 证据图 | 中 |
| 回测与模拟盘 | API 服务 + MySQL | 中 |
| 模型训练与推理 | 受控训练 + ONNX 推理 + 影子对比 | 中低（默认关闭） |
| 跨交易所套利 | Flink 实时价差计算 | 中 |
| 存储治理与血缘 | 生命周期管理 + 数据血缘追踪 | 中 |

### 19.3 架构核心原则

1. **事件驱动**：所有核心异步流程基于 Kafka 事件
2. **数据不丢弃**：DLQ、隔离区、迟到数据主题，确保所有数据可追溯
3. **Sidecar 隔离**：AI 推理与业务逻辑分离，独立扩缩容和降级
4. **特性开关**：进阶能力默认关闭，降低核心链路复杂度
5. **契约优先**：`KafkaTopics.contracts()` 定义 Topic 契约，`TradeEvent` 定义数据契约
6. **可观测性**：Micrometer 全链路指标 + Prometheus + Grafana

### 19.4 最值得投入理解的 5 个文件

1. **`KafkaTopics.java`** — 一张图看懂整个数据流
2. **`TradeEvent.java`** — 系统原子数据单元的完整定义
3. **`KafkaConsumerService.java`** — 告警从产生到推送的关键枢纽
4. **`main.py`（Python Sidecar）** — AI 能力的装配入口和生命周期
5. **`docker-compose.yml`** — 完整的服务拓扑和依赖关系

---

> **报告说明**：本报告基于 2026-09-10 的仓库快照分析。所有标注为"事实"的结论均有对应代码依据；标注为"推断"的结论基于代码结构和文档的合理推理；标注为"未知"的问题需要与项目维护者确认。建议将本报告作为项目入门的起点，结合 `document/01-快速入门/` 下的文档和实际运行体验来深化理解。
