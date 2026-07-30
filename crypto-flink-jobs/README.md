# Crypto Flink Jobs

## Job Responsibilities

| Job | Category | Primary Inputs | Primary Outputs | Notes |
| --- | --- | --- | --- | --- |
| `TradeIngestJob` | Streaming ingestion | `crypto-trades` | `ods_trade_raw`, `trade_details` | Main raw trade landing path. |
| `DwdEtlJob` | Streaming ETL | `crypto-trades` | `dwd_trade_norm`, `crypto-trades-dwd`, DQ quarantine outputs | Main ODS to DWD normalization and quarantine path. |
| `KlineAggregationJob` | Streaming aggregation | `crypto-trades-dwd` | `dws_kline_*`, `crypto-kline`, `crypto-alerts` | Main realtime DWD to DWS Kline and alert path. |
| `FeatureSnapshotJob` | Streaming feature build | `crypto-kline` | `ads_feature_snapshot_1m` | Main realtime ADS feature snapshot writer. |
| `DqDiagnosticJob` | Streaming data quality | DQ metrics/events | `ads_dq_diagnosis` | DQ diagnosis and remediation evidence. |
| `TrustScoreRollingJob` | Streaming data quality | source-health/DQ evidence | Redis trust score | Rolling source trust projection. |
| `CrossSourceValidator` | Streaming data quality | normalized multi-source trades | `crypto-trades-suspect`, `ads_dq_suspect_events` | Cross-source disagreement evidence. |
| `CrossExchangeArbitrageJob` | Streaming analytics | `crypto-trades-dwd` | `crypto-arbitrage`, `ads_arbitrage_alerts` | Optional realtime arbitrage analytics. |
| `HistoryBackfillJob` | Batch backfill | Historical market rows | `dws_kline_1m`, `ads_feature_snapshot_1m` | Historical replay/backfill path for DWS and ADS feature snapshots. |
| `DwdToKlineAggJob` | Batch repair | `dwd_trade_norm` | `dws_kline_1m` | Historical repair/compensation job; not part of the main realtime path. |

Price breakout, volatility and volume alerts have one implementation owner:
`KlineAggregationJob`'s `EnhancedAlertEngine`. The former standalone
`PriceCepAlertJob`, `PriceAnomalyDetectionJob` and `VolumeAnalysisJob` were not deployed and were
removed on 2026-07-29 rather than retained as misleading alternatives.

## Feature Snapshot Ownership

`ads_feature_snapshot_1m` has one realtime owner plus two repair paths:

- `FeatureSnapshotJob`, the primary Flink streaming path. It consumes `crypto-kline`, keeps a bounded per-symbol/timeframe feature window in Flink state, and writes the full ADS feature contract to ClickHouse.
- `FeatureSnapshotScheduler` in `crypto-api-service`, a compensating writer that first checks the
  canonical `(symbol,timeframe,ts,featureVersion)` identity and only fills missing snapshots from
  ClickHouse DWS Kline rows.
- `HistoryBackfillJob`, a Flink batch backfill path for historical feature snapshot repair.

The Flink path owns normal realtime publication. The Spring scheduler and history job must preserve
the same feature calculator, version and hash contract; they are repair mechanisms, not independent
feature definitions.
