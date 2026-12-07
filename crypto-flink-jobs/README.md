# Crypto Flink 作业

## 作业职责

| 作业 | 类别 | 主要输入 | 主要输出 | 说明 |
| --- | --- | --- | --- | --- |
| `TradeIngestJob` | 流式采集 | `crypto-trades` | `ods_trade_raw`、`trade_details` | 原始成交主落盘路径 |
| `DwdEtlJob` | 流式 ETL | `crypto-trades` | `dwd_trade_norm`、`crypto-trades-dwd`、DQ 隔离输出 | ODS 到 DWD 的规范化与质量隔离主路径 |
| `KlineAggregationJob` | 流式聚合 | `crypto-trades-dwd` | `dws_kline_*`、`crypto-kline`、`crypto-alerts` | 实时 K 线和常规告警主路径 |
| `FeatureSnapshotJob` | 流式特征 | `crypto-kline` | `ads_feature_snapshot_1m` | ADS 实时特征快照唯一主写入方 |
| `DqDiagnosticJob` | 流式质量 | DQ 事件 | `ads_dq_diagnosis` | 质量归因与处置证据 |
| `TrustScoreRollingJob` | 流式质量 | 标准成交与 DQ 分 | Redis 信任分 | 来源信任分滚动投影 |
| `CrossSourceValidator` | 流式质量 | 多来源标准成交 | `crypto-trades-suspect`、`ads_dq_suspect_events` | 跨来源分歧证据 |
| `DepthLiquidityJob` | 流式分析（可选） | `crypto-depth` | `dws_depth_liquidity_1m`、`crypto-alerts` | top-N 盘口一分钟流动性指标；与采集共用统一开关 |
| `CrossExchangeArbitrageJob` | 流式分析（可选） | `crypto-trades-dwd` | `crypto-arbitrage`、`ads_arbitrage_alerts` | 跨交易所套利分析 |
| `CepRuleRuntimeJob` | 流式规则（可选） | `crypto-kline` | `crypto-alerts`、迟到隔离主题 | 按已发布规则执行事件时间 CEP |

价格突破、波动率和量能告警的唯一实现责任方是 `KlineAggregationJob` 内的
`EnhancedAlertEngine`。未部署且重复的 `PriceCepAlertJob`、`PriceAnomalyDetectionJob`、
`VolumeAnalysisJob` 和过时的 `DwdToKlineAggJob` 已删除。
开发期修改存储或处理合同后，清理受影响数据并从当前重新采集，不提供旧合同回填入口。

跨交易所套利的唯一计算责任方是可选的 `CrossExchangeArbitrageJob`；
`KlineAggregationJob` 不再重复计算或输出套利告警。启用与否由
`FLINK_INCLUDE_ARBITRAGE_JOB` 单一开关控制。

成交事件身份及 DWD keyed state 的升级边界见 [成交事件身份与消费边界](../docs/development/trade-event-identity.md)。

## 特征快照责任边界

`ads_feature_snapshot_1m` 有一个实时主写入方和一个当前窗口补偿入口：

- `FeatureSnapshotJob` 是实时主路径，消费 `crypto-kline`，维护有界的标的/周期特征窗口并写入完整 ADS 契约。
- `crypto-api-service` 的 `FeatureSnapshotScheduler` 是补偿写入方，先按
  当前胜出 K 线计算完整快照，再按事实身份检查发布确认，只补齐未确认的当前快照。

两个入口复用公共特征工厂、来源修订与事实身份合同。事实同步写入成功后才追加发布确认；
读取端按来源修订收敛已确认事实，不以落盘先后决定新旧。补偿入口不维护另一套指标定义。

## 盘口流动性边界

`DepthLiquidityJob` 只分析 collector 发出的 top-N 完整快照，不重建交易所增量订单簿。事件时间窗口为一分钟，
允许三秒乱序并在水位线关闭后只输出一次；迟于水位线的快照直接丢弃，避免同一窗口的重复更新污染环比状态。
ClickHouse JDBC sink 是 at-least-once，`dws_depth_liquidity_1m` 使用
`ReplacingMergeTree(processed_at)` 和 `(exchange,std_symbol,window_start)` 自然键收敛 checkpoint 重放。
