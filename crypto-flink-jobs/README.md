# Crypto Flink Jobs

## Job Responsibilities

| Job | Category | Primary Inputs | Primary Outputs | Notes |
| --- | --- | --- | --- | --- |
| `TradeIngestJob` | Streaming ingestion | `crypto-trades` | `ods_trade_raw`, `trade_details` | Main raw trade landing path. |
| `DwdEtlJob` | Streaming ETL | `crypto-trades` | `dwd_trade_norm`, `crypto-trades-dwd`, DQ quarantine outputs | Main ODS to DWD normalization and quarantine path. |
| `KlineAggregationJob` | Streaming aggregation | `crypto-trades-dwd` | `dws_kline_*`, `crypto-kline`, `crypto-alerts` | Main realtime DWD to DWS Kline and alert path. |
| `FeatureSnapshotJob` | Streaming feature build | `crypto-kline` | `ads_feature_snapshot_1m` | Main realtime ADS feature snapshot writer. |
| `CrossExchangeArbitrageJob` | Streaming analytics | `crypto-trades-dwd` | `crypto-arbitrage`, `ads_arbitrage_alerts` | Optional realtime arbitrage analytics. |
| `PriceCepAlertJob` | Streaming analytics | `crypto-kline` | `crypto-alerts` | CEP-style price alert generation. |
| `PriceAnomalyDetectionJob` | Streaming analytics | `crypto-kline` | `crypto-alerts` | Statistical price anomaly alert generation. |
| `VolumeAnalysisJob` | Streaming analytics | `crypto-trades` | `crypto-alerts` | Volume anomaly alert generation. |
| `HistoryBackfillJob` | Batch backfill | Historical market rows | `dws_kline_1m`, `ads_feature_snapshot_1m` | Historical replay/backfill path for DWS and ADS feature snapshots. |
| `DwdToKlineAggJob` | Batch repair | `dwd_trade_norm` | `dws_kline_1m` | Historical repair/compensation job; not part of the main realtime path. |

## Feature Snapshot Ownership

`ads_feature_snapshot_1m` currently has three explicit write paths:

- `FeatureSnapshotJob`, the primary Flink streaming path. It consumes `crypto-kline`, keeps a bounded per-symbol/timeframe feature window in Flink state, and writes the full ADS feature contract to ClickHouse.
- `FeatureSnapshotScheduler` in `crypto-api-service`, a lightweight Spring scheduler that reads ClickHouse DWS Kline rows and batch-writes ADS feature snapshots every configured interval.
- `HistoryBackfillJob`, a Flink batch backfill path for historical feature snapshot repair.

When `FeatureSnapshotJob` is deployed as part of the steady-state Flink topology, the Spring scheduler should be treated as a fallback/compensation path rather than the main realtime writer.
