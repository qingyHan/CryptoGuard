import { endpoint } from '@/shared/lib/http'

/** Monitoring endpoints (backend DataFlowMonitorController, MonitorController). */
export const monitorEndpoints = {
  /** The data pipeline at a glance: Kafka, Flink, ClickHouse and an overall status. A bare object. */
  overview: endpoint('GET', '/monitor/overview', { envelope: 'bare' }),
  /** How the exchanges stand: connectivity per source and how many symbols each one covers. */
  sources: endpoint('GET', '/monitor/sources'),
  /** Data quality now: average score, missing and outlier rates. */
  quality: endpoint('GET', '/monitor/dq'),
  /** Data quality by minute, newest first. */
  qualityTrend: endpoint('GET', '/monitor/dq/trend'),
  /** Source coverage by minute, newest first. */
  sourcesTrend: endpoint('GET', '/monitor/sources/trend'),
  /** The data-quality incident: its state, lifecycle and whether someone has to act. */
  incident: endpoint('GET', '/monitor/dq/incident'),
  /** How long a trade takes from the exchange to the fused price and to an alert (95th percentile). */
  latency: endpoint('GET', '/monitor/latency'),
  /** The automatic remediation in force, if any. */
  remediation: endpoint('GET', '/monitor/dq/remediation'),
}
