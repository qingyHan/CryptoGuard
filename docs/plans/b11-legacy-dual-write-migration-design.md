#：遗留双写 Reader 迁移准入设计

> 状态：`PARTIAL + RUNTIME_PENDING`
> 更新日期：2026-08-07
> 对应路线图：(roadmap.md)；实施状态与运行时边界见[实施证据台账](implementation-evidence-ledger.md)。

## 1. 范围和非目标

本实施包只建立 **reader 迁移前** 的可审计清单和机器门禁：

1. 找出生产源码中对 `kline_data`、`trade_details` 的直接读写或治理依赖；
2. 明确每个依赖的业务语义、canonical 候选和进入迁移批次的前置条件；
3. 固化 K 线和逐笔成交的 dual-read characterization 合同；
4. 用 `tests/test_legacy_dual_write_contract.py` 阻止未登记的 legacy 引用、错误的 canonical 替代和写路径收敛回潮。

本轮**不做**任何实际 reader 切换，且绝不：停止双写、删除/归档 legacy 数据、变更 legacy TTL、以 DWS bar 替代 tick、建立自动迁移、或把静态扫描写成真实数据一致性结论。`HistoryBackfillJob` 不得在任何迁移阶段回写 `kline_data`。

## 2. 当前事实与取舍

### 2.1 写路径和物理语义

| Legacy 表 | 直接 writer / 关联写路径 | Canonical 目标 | 已确认差异 | 当前结论 |
|---|---|---|---|---|
| `kline_data` | `crypto-flink-jobs/.../sink/ClickHouseSink.java`；由 `crypto-flink-jobs/.../job/KlineAggregationJob.java` 对同一 1m 聚合流挂接 | `dws_kline_1m`，以及 5m/15m/1h 的 `dws_kline_*` | legacy 带 `interval` 和 `insert_time`；canonical 由表名表达 timeframe，使用 `std_symbol` 和 `updated_at` | 继续双写；只允许经过每个 interval 合同验证的 reader 使用 canonical-first。
| `trade_details` | `crypto-flink-jobs/.../sink/TradeClickHouseSink.java` | `ods_trade_raw`（raw 审计）与 `dwd_trade_norm`（去重指标） | legacy 无 exchange/source/trade side 字段，`trade_id` 是 `UInt64`；ODS 的 `trade_id` 为字符串且允许 at-least-once 重放；DWD 以 `(std_symbol,event_time,exchange,trade_id)` 和 `ingest_time` 去重 | 逐笔回测的等价来源必须先单独验证；绝不可用 `dws_kline_*` 代替逐笔成交。
| `docker/clickhouse/init/init.sql` | 兼容初始化入口 | legacy ClickHouse schema | 仅作为历史兼容入口；canonical schema 由 `schema-00-layered.sql` 管理 | 不得新增业务表或 reader。

`TradeClickHouseSink` 先落 `ods_trade_raw`，随后写 `trade_details`；legacy 写失败会让批次失败并由 Flink 重试，不能据此宣称两个表逐行相等。`KlineAggregationJob` 目前同时连接 `ClickHouseSink` 和 `DwsKlineClickHouseSink`，因此本包不会移除或条件化任一 sink。

### 2.2 为什么先做清单和合同，而非立即切换

`kline_data` 是 `ReplacingMergeTree(insert_time)`，而 canonical `dws_kline_*` 是 `ReplacingMergeTree(updated_at)`；未完成后台 merge 时，两者都可能呈现物理重复。因此迁移判断不能仅比较裸 `count(*)`。`ods_trade_raw` 刻意保留重放事实，只有 `dwd_trade_norm` 才提供去重语义；因此 raw 回测要先决定“回放所有采集事实”还是“去重后的市场成交”这一产品语义，不能在 SQL 中静默改变。

现有 `ClickHouseKlineRepository` 已提供 `queryCanonicalKlineData` / latest / batch / 24h / open-price canonical-first 接缝，并在 canonical 不可用时保留 legacy fallback。这是后续低风险 K 线 reader 的唯一可复用接缝；本轮不扩大 fallback 的范围，也不把 fallback 当作一致性证据。

## 3. 生产引用清单

下列路径由 `tests/test_legacy_dual_write_contract.py` 的精确 source scan 覆盖。路径相对仓库根目录；“测试”只指直接 legacy 依赖的测试类，不把日志脱敏用的 SQL 字符串误报为业务 reader。

| 类别 | 路径 | 表 / 语义 | canonical 候选与迁移准入 |
|---|---|---|---|
| writer | `crypto-flink-jobs/src/main/java/com/crypto/flink/sink/ClickHouseSink.java` | 写入 `kline_data` | 保留；`dws_kline_*` 已由独立 sink 双写，writer 停用须另立运行时实施包。 |
| writer | `crypto-flink-jobs/src/main/java/com/crypto/flink/sink/TradeClickHouseSink.java` | `trade_details` At-Least-Once 双写；次级投影失败使任务恢复 | 保留；ODS 可能已成功落盘并在恢复后重复，任何 reader 切换须明确选择 ODS raw 或 DWD dedup 语义。 |
| writer | `crypto-flink-jobs/src/main/java/com/crypto/flink/job/KlineAggregationJob.java` | 同一 1m stream 同时连接 legacy / canonical sink | 保留；不得移除任一 sink 或修改 checkpoint/replay 语义。 |
| schema / writer dependency | `docker/clickhouse/init/schema-99-legacy-compatibility.sql` | legacy DDL、legacy trade materialized view | 保留；不得通过本包修改 TTL、删除表或替换 MV。 |
| reader | `crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseKlineRepository.java` | K线区间、latest、batch、24h、open-price legacy query；已有 canonical-first 同构方法 | 按 interval、开闭边界、排序、OHLCV/trades 和 fallback 原因的 dual-read 通过后，逐方法切换。 |
| reader facade | `crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseRepository.java` | 将 K线 reader 暴露给 API / 回测 | 不直接改；只随底层已通过 characterization 的 reader 演进。 |
| reader | `crypto-api-service/src/main/java/com/crypto/api/repository/ClickHouseMetadataRepository.java` | symbols、总行数、按 symbol 计数 | `dws_kline_1m` 只能覆盖 1m；需先定义多 interval 计数和去重口径，不能直接替换。 |
| reader | `crypto-api-service/src/main/java/com/crypto/api/cognition/sidecar/InternalDataController.java` | Sidecar grounding 的 K线窗口 | 先复用 `ClickHouseRepository` 的 canonical reader，保持受控参数、响应字段和失败空态；不得复制新的裸 SQL。 |
| reader | `crypto-api-service/src/main/java/com/crypto/api/service/support/BacktestDataService.java` | K线回测已 canonical-first；TRADE/tick 回测仍读 legacy `trade_details` | K线仅需运行时 parity；tick 需先由 `ods_trade_raw` 或 DWD 的明确等价查询替换并作回测一致性验证。 |
| reader | `crypto-api-service/src/main/java/com/crypto/api/tools/ReplayValidationTool.java` | 固定 1m legacy 窗口回放校验 | 先覆盖 range 边界、排序、空窗和 duplicate merge；之后才可使用 `dws_kline_1m`。 |
| backfill / repair | `crypto-flink-jobs/src/main/java/com/crypto/flink/job/HistoryBackfillJob.java` | 从 `kline_data` 读取历史 K线并写下游分层结果 | 先设计 canonical 历史覆盖及 checkpoint/restart characterization；迁移后仍只向 canonical 下游写，绝不可反写 legacy。 |
| metadata / monitor | `crypto-api-service/src/main/java/com/crypto/api/repository/StorageStatsRepository.java` | allowlist 中保留 legacy 表统计 | 新鲜度和存储面板必须同时显示 legacy/canonical，直到 writer 停用被独立批准。 |
| metadata / monitor | `crypto-api-service/src/main/java/com/crypto/api/service/DataFlowMonitorService.java` | legacy 写入速度/最后写入作为系统健康输入 | 不能删除；须先建立 canonical 指标并运行期确认其可替代相同健康含义。 |
| metadata / monitor | `crypto-api-service/src/main/java/com/crypto/api/service/LatencyMonitorService.java` | `trade_details` / `kline_data` 新鲜度 | 继续并列观测 canonical；监控移除要在真实 writer 收敛之后。 |
| metadata / monitor | `crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java` | 发布门禁 schema/freshness 表集合 | 任何 gate 改动必须先有真实表 schema、新鲜度、replay 和回滚证据。 |
| metadata / monitor | `crypto-api-service/src/main/java/com/crypto/api/service/RuntimeLineageService.java` | runtime data-lineage 节点和边 | 先展示 legacy/canonical 并存，不可提前改图掩盖双写。 |
| metadata / monitor | `crypto-api-service/src/main/java/com/crypto/api/service/StorageGovernanceService.java` | storage layer 映射与治理策略 | 禁止从本包触发 retention、archive 或 destructive action。 |

### 3.1 直接依赖测试清单

| 测试类别 | 路径 | 作用 |
|---|---|---|
| K线 repository | `crypto-api-service/src/test/java/com/crypto/api/repository/ClickHouseKlineRepositoryTest.java`、`ClickHouseRepositoryTest.java`、`ClickHouseRepositoryIntegrationTest.java` | 现有 legacy/canonical SQL、fallback、排序和 ClickHouse 映射基线。 |
| metadata | `crypto-api-service/src/test/java/com/crypto/api/repository/ClickHouseMetadataRepositoryTest.java` | metadata query 和敏感 SQL 日志脱敏。 |
| tick 回测 | `crypto-api-service/src/test/java/com/crypto/api/service/support/BacktestDataServiceTest.java`（若变更） | 未来必须加入 legacy/ODS 或 DWD fixture parity；bar 不得替代 tick fixture。 |
| replay / monitoring | `crypto-api-service/src/test/java/com/crypto/api/service/LatencyMonitorServiceTest.java`、`ReleaseGateServiceTest.java`、`RuntimeLineageServiceTest.java`、`crypto-api-service/src/test/java/com/crypto/api/controller/MonitorControllerIntegrationTest.java` | 迁移时保证观测面不把双写误判为中断。 |
| static inventory | `tests/test_legacy_dual_write_contract.py` | 本实施包新增：直接 legacy 引用、canonical schema、sink pairing、迁移禁止项和文档清单同步。 |

## 4. K线 dual-read characterization 合同

每个 K线 reader 在代码切换前都必须使用同一 `symbol + interval + [start,end] + limit` fixture，分别执行 legacy 和 canonical 查询，并报告以下字段：

1. **输入规范化**：调用 `SymbolUtils.normalizeSymbol`；canonical table 必须由 allowlisted interval 决定（仅 `1m`、`5m`、`15m`、`1h`），不得插入未验证表名。
2. **时间边界**：当前 repository 的公共语义是 `open_time >= start` 与 `open_time <= end`，且为秒级 UTC；迁移测试必须覆盖 start/end 正好命中 bar、空窗口、null 边界和 limit。
3. **逻辑唯一键和版本**：以 `(std_symbol, interval, open_time)` 对齐，不以物理行数判断；查询窗口内比较 `argMax(..., insert_time/updated_at)` 的最终逻辑行，或在受控 fixture 上完成 merge 后读取。若存在重复键，比较必须报出而非静默选一行。
4. **值字段**：每个对齐 key 比较 `close_time, open, high, low, close, volume, quote_volume, trades`。`insert_time` 与 canonical 以 `close_time` 映射的兼容字段不作为经济值等价条件。
5. **输出顺序和空值**：公共查询当前为 `open_time DESC`，回测调用显式改为 ASC；测试必须断言 reader 所需顺序、空集合及任何 null/零值处理。
6. **延迟和 fallback**：记录两边耗时和 canonical fallback 原因；canonical 查询异常才允许 legacy fallback，结果差异、空结果或未支持 interval 不得被包装成“canonical 一致”。

### K线 reader 批次

- **批次 0（本包）**：只建立清单、静态门禁和 fixture 合同，零行为切换。
- **批次 1（低风险）**：`ClickHouseKlineRepository` 已具备同构 canonical 接缝的方法，逐个完善 characterization 后再让单个 API reader 显式选择 canonical-first。
- **批次 2（中风险）**：`InternalDataController` 与 `ReplayValidationTool` 复用 repository 接缝，禁止继续手写 legacy SQL。
- **批次 3（高风险）**：`HistoryBackfillJob` 只在完整历史覆盖、replay/checkpoint 和恢复演练通过后评估。

## 5. 逐笔成交 dual-read characterization 合同

`trade_details` 和 `ods_trade_raw` 不具备天然的逐行同构关系，不能使用 K线合同：

1. **时间与身份**：legacy 使用 `(symbol,event_time,trade_id)`；ODS 使用 `(std_symbol,event_time,trade_id,exchange)`。窗口必须使用 UTC、明确端点，并在相同 source/exchange 筛选条件下执行。
2. **字段映射**：`price → price`，`quantity → qty`，`amount → quote_qty`；`is_buyer_maker=1` 对应 ODS `side='SELL'`，`0` 对应 `BUY`。legacy 缺少 exchange/source symbol/latency/DQ/raw payload，不能强造这些字段。
3. **重复语义**：ODS raw 的重复是审计事实；若回测要消除 Flink 重放，候选应为 `dwd_trade_norm`，必须显式以 `FINAL` 或 group-by 去重读取，不能对 `ods_trade_raw` 使用裸行数来证明等价。
4. **次序**：两表的 `event_time` 均为秒级，缺少确定的次秒序列键。tick matching 在同秒多笔交易时必须先定义稳定 tie-breaker（至少 exchange + trade_id；无 ID 的源须失败关闭/降级），否则不得宣称逐 tick 回放一致。
5. **空窗、迟到与失败**：测试需覆盖空窗口、同秒多笔、延迟/乱序、相同 trade ID 重放和 source 缺失 trade ID。若任何条件不可表达，保持 legacy reader，记录 `RUNTIME_PENDING`，而不是退化为 bars。
6. **回测批准门槛**：同一固定窗口上，tick sequence、聚合 bars、fills/fees/slippage/equity 都须与既有基线在预先声明阈值内；差异须可定位到数据语义，不能只比较最终收益。

## 6. 失败模式、权限和回滚

- canonical 查询不可用时，既有 K线 repository 的 legacy fallback 保证服务可用；future migrated reader 必须公开 fallback 指标/原因，不得吞掉差异。
- 路径未登记、canonical schema 不再包含必要字段、sink 不再成对连接、或 DDL 出现 destructive legacy 变更时，静态合同必须失败。
- 任何 dual-read 比较发生异常、duplicate key、未知 interval、source 不可复现、或 tick tie-breaker 不明确，都失败关闭为“不得切换”。
- writer、TTL、legacy DDL、数据删除和归档属于不可逆运维变更：需要与本设计分离的人工批准、可恢复演练和真实运行证据。

## 7. 离线证据与运行时后续

### 本包离线证据

```bash
python3 -m pytest tests/test_legacy_dual_write_contract.py -q
```

该测试只证明 source inventory、关键 schema、sink 双写连接和禁止项仍符合本设计。相关 K线 repository、backtest/replay、Flink 和监控测试应在每个实际 reader 迁移批次中重新选择并运行；本包不会把当前 mock/static evidence 描述成实际 ClickHouse parity。

### `RUNTIME_PENDING`

当前开发阶段先使用本地 Docker ClickHouse 和固定样本完成逐 reader 对照、乱序/重放/回灌验证；
不等待生产环境或 30 天样本才开始修复。以下长期窗口仅用于后续统计观察，不替代本地数据契约测试。

在至少 30 天真实窗口内，需要分别观测：legacy/canonical 逻辑键覆盖率、OHLCV/trades 差异、查询延迟和 fallback 原因、Flink 重放/late-event 行为、backfill 恢复，以及 tick 回测的真实 fills/equity 差异。仅在无意外 legacy reads、差异阈值达标、恢复演练完成并获得单独批准后，才可设计 writer 收敛、归档或 TTL 变更；那些行动不属于本实施包。
