import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchModelSignals, fetchPivotLevels } from './analysis-api'
import { ANALYSIS_REFRESH_MS } from './refresh-policy'

const analysisKeys = {
  all: ['analysis'] as const,
  signals: (symbol: string, timeframe: string) => [...analysisKeys.all, 'signals', symbol, timeframe] as const,
  levels: (symbol: string, hours: number) => [...analysisKeys.all, 'levels', symbol, hours] as const,
}

/** The model signals of `symbol` at `timeframe`, read again every minute. */
const signalsQuery = (platform: Platform, symbol: string, timeframe: string) =>
  queryOptions({
    queryKey: analysisKeys.signals(symbol, timeframe),
    queryFn: ({ signal }) => fetchModelSignals(clientOf(platform.transport), symbol, timeframe, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

/** The pivot levels of `symbol` over `hours`, read again every minute. */
const levelsQuery = (platform: Platform, symbol: string, hours: number) =>
  queryOptions({
    queryKey: analysisKeys.levels(symbol, hours),
    queryFn: ({ signal }) => fetchPivotLevels(clientOf(platform.transport), symbol, hours, signal),
    refetchInterval: ANALYSIS_REFRESH_MS,
    retry: false,
  })

export const analysisQueries = { signals: signalsQuery, levels: levelsQuery }
