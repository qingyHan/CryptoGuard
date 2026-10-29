import { endpoint } from '@/shared/lib/http'

/**
 * The data-quality workbench (backend AnalysisAdvancedController, MonitorController). Reads need a
 * signed-in account; the three writes need ADMIN or OPS.
 */
export const dqEndpoints = {
  /** Quarantined rows under the conditions, with the 24-hour summary, the control plane and its audit trails. */
  quarantine: endpoint('GET', '/analysis/dq/quarantine'),
  /** Whether the collector carried out the remediation plan. */
  autonomy: endpoint('GET', '/monitor/dq/autonomy'),
  /** Prices one exchange reported far from the others' consensus. */
  suspects: endpoint('GET', '/monitor/dq/suspect'),
  /** Takes the remediation over by hand. */
  override: endpoint('POST', '/monitor/dq/remediation/manual'),
  /** Releases a manual takeover. */
  release: endpoint('POST', '/monitor/dq/remediation/manual/release'),
  /** Acknowledges the open incident. */
  acknowledge: endpoint('POST', '/monitor/dq/incident/ack'),
}
