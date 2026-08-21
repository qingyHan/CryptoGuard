# 本地全栈运行时验证（2026-06-12）

验证时间：2026-06-12 22:33-22:52（Asia/Shanghai）

本文是带日期的历史运行证据，不代表当前环境仍保持相同状态；复验应重新执行现行脚本并保存新快照。

## 结论

- [x] depth 真实快照在 Redis 可见，`OrderbookSourceImpl.latestNear()` 命中 `OBSERVED`。
- [x] `query_funding_rate` 对真实 Binance API 返回资金费率与期现基差。
- [x] 本地最小栈可启动，前端/API/Python/ClickHouse/登录/Flink 核心作业通过脚本校验。

G0 最终通过。过程中发现并修复一个 P0-2 收尾问题：`docker-compose.yml` 未把 `COLLECTOR_DEPTH_*` 环境变量透传给 `crypto-collector` 容器，导致宿主机设置 `COLLECTOR_DEPTH_ENABLED=true` 后容器内仍关闭 depth。

## 启动命令

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
COLLECTOR_DEPTH_ENABLED=true COLLECTOR_DEPTH_SYMBOLS=BTC-USDT OPEN_BROWSER=false ./scripts/local-minimal-up.sh
```

复验时使用缓存构建：

```bash
COLLECTOR_DEPTH_ENABLED=true COLLECTOR_DEPTH_SYMBOLS=BTC-USDT SKIP_MAVEN_BUILD=true OPEN_BROWSER=false ./scripts/local-minimal-up.sh
```

脚本校验摘要：

```text
API 已就绪：http://127.0.0.1:18080/actuator/health
前端 已就绪：http://127.0.0.1:3000/
Python AI 已就绪：http://127.0.0.1:18090/health
ClickHouse 已就绪：http://127.0.0.1:18123/ping
默认管理员同源登录校验通过
Submit workflow completed. (7 core jobs + arbitrage=false)
```

## 失败根因与修复

首次专项验证：

```text
Depth collector disabled (crypto.collector.depth.enabled=false)
redis EXISTS market:depth:binance:BTC-USDT -> 0
```

根因：`crypto-collector` compose 环境未声明 `COLLECTOR_DEPTH_ENABLED` 等 depth 变量，宿主机变量不会自动进入容器。

修复：

- `docker-compose.yml` 为 `crypto-collector` 增加 `COLLECTOR_DEPTH_*` 运行时变量透传。
- 新增配置契约测试 `DockerComposeDepthEnvContractTest`，防止以后再次漏传。

测试：

```text
mvn -pl crypto-collector -Dtest=DockerComposeDepthEnvContractTest test
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0

mvn -pl crypto-collector test
Tests run: 132, Failures: 0, Errors: 0, Skipped: 0
```

P2 基线 collector 为 131，本次增加到 132，测试数只增不减。

## Depth 真实快照

容器环境确认：

```text
COLLECTOR_DEPTH_ENABLED=true
COLLECTOR_DEPTH_SYMBOLS=BTC-USDT
COLLECTOR_DEPTH_BINANCE_WS_BASE_URL=wss://stream.binance.us:9443
COLLECTOR_DEPTH_LEVELS=20
COLLECTOR_DEPTH_UPDATE_SPEED_MS=100
COLLECTOR_DEPTH_PUBLISH_KAFKA=true
COLLECTOR_DEPTH_SNAPSHOT_TTL_SECONDS=30
```

collector 日志：

```text
Depth connecting group of 1 symbols
Depth collector started: 1 symbols, 1 connection(s)
Depth WebSocket connected: BTCUSDT - Status: 101
```

处理计数增长：

```text
collector_depth_event_time_lag_ms_count before=650 after=690 delta=40
```

Redis 快照：

```text
redis TTL market:depth:binance:BTC-USDT -> 30
```

解析结果：

```json
{
  "symbol": "BTC-USDT",
  "exchange": "binance",
  "eventTime": 1781275884392,
  "ingestTime": 1781275884392,
  "bids": 20,
  "asks": 20,
  "stalenessMs": 57,
  "lastUpdateId": 3189045018
}
```

## OrderbookSource OBSERVED

用 JShell 连接本机 Redis `127.0.0.1:17379`，直接实例化 `OrderbookSourceImpl` 读取同一 key：

```text
provenance=OBSERVED
synthetic=false
exchange=binance
staleness=0
```

## Funding Rate 工具

在 `crypto-cognition-py` 容器内执行：

```bash
python - <<'PY'
import asyncio, json
from app.agent.tools.query_funding_rate import QueryFundingRateTool

async def main():
    result = await QueryFundingRateTool().invoke({"symbol": "BTC-USDT"})
    print(json.dumps(result, ensure_ascii=False, sort_keys=True))

asyncio.run(main())
PY
```

真实返回：

```json
{
  "as_of": 1781275841000,
  "basis": -10.287391300000309,
  "basis_pct": -0.016175935210010945,
  "exchange_symbol": "BTCUSDT",
  "funding_rate": 9.62e-06,
  "funding_rate_annualized_pct": 1.0533899999999998,
  "funding_rate_pct": 0.000962,
  "index_price": 63596.8873913,
  "mark_price": 63586.6,
  "next_funding_time": 1781280000000,
  "source": "binance-fapi/premiumIndex",
  "symbol": "BTC-USDT"
}
```

## 运行环境备注

Codex shell 中 `podman machine start` 的 VM 进程会随命令生命周期结束而退出；验证时用一个长驻 shell 托住 Podman machine 后，容器 API 与 compose 均正常。这是本机执行器运行态问题，不是项目代码问题。

## 2026-06-17 提交前复验

复验命令：

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
COLLECTOR_DEPTH_ENABLED=true ./scripts/local-minimal-up.sh
```

首次复验发现本地最小栈无法完成启动，MySQL 初始化在 `paper_trading_trade` 表失败：

```text
ERROR 1064 (42000) ... near 'signal VARCHAR(128)'
```

根因：`signal` 是 MySQL 保留/关键字语境下的高风险字段名，DDL 未转义导致初始化 SQL 解析失败。

修复：

- 当时的 MySQL 初始化 DDL 将 `paper_trading_trade.signal` 改为反引号转义字段；当前等价的全新安装 schema 已迁移至不可变基线 `docker/mysql/migrations/B20260810_99__baseline_schema.sql`。
- `PaperTradingTrade` 的 MyBatis `@TableField` 同步使用反引号映射。
- 新增 `MysqlInitSchemaContractTest`，固定初始化 DDL 与实体映射约束。

回归测试：

```text
mvn -pl crypto-api-service -Dtest=MysqlInitSchemaContractTest,PaperTradingPersistenceServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
```

复跑 `local-minimal-up.sh` 后脚本校验通过：

```text
API 已就绪：http://127.0.0.1:18080/actuator/health
前端 已就绪：http://127.0.0.1:3000/
Python AI 已就绪：http://127.0.0.1:18090/health
ClickHouse 已就绪：http://127.0.0.1:18123/ping
默认管理员同源登录校验通过
Submit workflow completed. (7 core jobs + arbitrage=false)
```

验收结论：本地最小运行命令在修复后可完成页面/API/Python/ClickHouse/登录/Flink 核心作业校验。复验后按用户要求停止 Podman machine、compose 服务与本地前端进程，避免占用内存。

## 2026-06-17 最终收尾复验

在 Podman machine 长驻会话下执行完整后端门禁：

```bash
./scripts/local-backend-quality-gate.sh
```

结果摘要：

```text
API contract gate: market / analysis / backtests / paper-trading / cognition / monitor breaking=0, risky=0
Prometheus config gate: prometheus.yml valid, pipeline-alerts.yml 7 rules found
Backend quality gate passed.
```

随后复跑本地最小栈：

```bash
COLLECTOR_DEPTH_ENABLED=true COLLECTOR_DEPTH_SYMBOLS=BTC-USDT OPEN_BROWSER=false ./scripts/local-minimal-up.sh
```

结果摘要：

```text
npm 前端 已就绪：http://127.0.0.1:3000/
API 已就绪：http://127.0.0.1:18080/actuator/health
Python AI 已就绪：http://127.0.0.1:18090/health
ClickHouse 已就绪：http://127.0.0.1:18123/ping
前端首页和静态资源校验通过：http://127.0.0.1:3000/
默认管理员同源登录校验通过：admin / <本地默认密码已脱敏>
Submit workflow completed. (7 core jobs + arbitrage=false)
```

收尾优化：前端已改为 `public/favicon.svg`，并移除 Element Plus 全量入口与全量 CSS；`npm run build` 不再出现 chunk/plugin/favicon 相关 warning，`chunkSizeWarningLimit: 800` 仍保留为真实体积门禁。复验后已执行 `./scripts/local-minimal-up.sh down` 与 `podman machine stop`，确认项目端口无监听。
