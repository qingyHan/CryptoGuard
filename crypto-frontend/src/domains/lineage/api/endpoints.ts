import { endpoint } from '@/shared/lib/http'

/** The runtime lineage (backend DataLineageController): any signed-in account. */
export const lineageEndpoints = {
  /** Every registered node with the state observed now. */
  nodes: endpoint('GET', '/lineage/nodes'),
  /** Every link between two nodes, by their names, with its protocol. */
  links: endpoint('GET', '/lineage/links'),
  /** The backend's counts: nodes, running, at risk, and each status. */
  summary: endpoint('GET', '/lineage/summary'),
}
