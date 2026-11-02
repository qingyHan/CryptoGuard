import type { HttpClient } from '@/shared/lib/http'

import { requestParams, type ArbitrageQuery } from '../model/query'
import { snapshotFrom, type ArbitrageSnapshot } from '../model/snapshot'
import { arbitrageEndpoints } from './endpoints'

export function fetchOpportunities(
  http: HttpClient,
  query: ArbitrageQuery,
  signal: AbortSignal,
): Promise<ArbitrageSnapshot> {
  return http.send(arbitrageEndpoints.opportunities, { signal, query: requestParams(query), parse: snapshotFrom })
}
