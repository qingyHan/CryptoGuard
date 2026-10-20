import type { HttpClient } from '@/shared/lib/http'

import { pivotLevelsFrom, type PivotLevels } from '../model/levels'
import { modelSignalsFrom, type ModelSignals } from '../model/signals'
import { levelFieldsOf, signalListOf } from './dto'
import { analysisEndpoints } from './endpoints'
import { SIGNAL_LIMIT } from './refresh-policy'

/** The signals of the model in force for `symbol` at `timeframe` (no model named: the gate decides). */
export function fetchModelSignals(
  http: HttpClient,
  symbol: string,
  timeframe: string,
  signal: AbortSignal,
): Promise<ModelSignals> {
  return http.send(analysisEndpoints.signals, {
    query: { symbol, timeframe, limit: String(SIGNAL_LIMIT) },
    signal,
    parse: (data) => modelSignalsFrom(signalListOf(data)),
  })
}

/** Pivot levels of `symbol` over the last `hours`. */
export function fetchPivotLevels(
  http: HttpClient,
  symbol: string,
  hours: number,
  signal: AbortSignal,
): Promise<PivotLevels> {
  return http.send(analysisEndpoints.levels, {
    params: { symbol },
    query: { hours: String(hours) },
    signal,
    parse: (data) => pivotLevelsFrom(levelFieldsOf(data)),
  })
}
