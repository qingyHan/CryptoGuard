import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { ArbitrageQuery } from '../model/query'
import { fetchOpportunities } from './arbitrage-api'
import { OPPORTUNITIES_REFRESH_LIVE_MS, OPPORTUNITIES_REFRESH_POLLING_MS } from './refresh-policy'

const arbitrageKeys = {
  all: ['arbitrage'] as const,
  opportunities: (query: ArbitrageQuery) => [...arbitrageKeys.all, 'opportunities', query] as const,
}

/**
 * The opportunities of a query. A new query shows nothing of the previous one's rows; a failed refresh
 * of the same query keeps the last ones. Not read on a timer while `paused` (the account may not read
 * them); `live` says whether pushes are arriving, which sets how often to ask.
 */
const opportunitiesQuery = (platform: Platform, query: ArbitrageQuery, live: boolean, paused: boolean) =>
  queryOptions({
    queryKey: arbitrageKeys.opportunities(query),
    queryFn: ({ signal }) => fetchOpportunities(clientOf(platform.transport), query, signal),
    refetchInterval: paused ? false : live ? OPPORTUNITIES_REFRESH_LIVE_MS : OPPORTUNITIES_REFRESH_POLLING_MS,
    retry: false,
  })

export const arbitrageQueries = { opportunities: opportunitiesQuery }
