# Replay Idempotence Drill Report (20260502-000108)

- Success: True
- DryRun: True
- ClickHouse: http://localhost:18123
- Database: crypto_replay_probe

| Probe | Success | Expected | Actual |
| --- | --- | --- | --- |
| dws_kline_1m_replacing_key | True | 101.25000000 | <dry-run> |
| ads_active_signal_replacing_key | True | dl-v1:SELL | <dry-run> |
| ads_onchain_flow_replacing_key | True | EXCHANGE_OUTFLOW:0.9200 | <dry-run> |

## Raw Files
- json: tmp\replay-review\replay-idempotence-result-20260502-000108.json
