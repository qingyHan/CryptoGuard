import type { HttpClient } from '@/shared/lib/http'

import { strategyBody, type StrategyDraft } from '../model/draft'
import { previewOf, type StrategyPreview } from '../model/preview'
import { problemsOf, savedStrategyOf, strategiesFrom, StrategyRefused, type Strategy } from '../model/strategy'
import { strategyEndpoints } from './endpoints'

/** A write that answers with no data (`ApiResponse<Void>`). */
function emptyOf(data: unknown): undefined {
  if (data !== null && data !== undefined) throw new TypeError('The write answered with unexpected data.')
  return undefined
}

export function fetchStrategies(http: HttpClient, signal: AbortSignal): Promise<Strategy[]> {
  return http.send(strategyEndpoints.list, { signal, parse: strategiesFrom })
}

/**
 * Checks the strategy with the backend, then creates or updates it. Problems the check found are a
 * `StrategyRefused` carrying them; `stored` keeps the parameters of a type that is not edited here.
 */
export async function saveStrategy(
  http: HttpClient,
  draft: StrategyDraft,
  stored: Readonly<Record<string, unknown>>,
): Promise<Strategy> {
  const body = strategyBody(draft, stored)
  const problems = await http.send(strategyEndpoints.validate, { body, parse: problemsOf })
  if (problems.length > 0) throw new StrategyRefused(problems)
  return draft.id === undefined
    ? http.send(strategyEndpoints.create, { body, parse: savedStrategyOf })
    : http.send(strategyEndpoints.update, { params: { id: draft.id }, body, parse: savedStrategyOf })
}

/** Replays the draft's type and parameters on one pair over the last `hours` (FR-42). */
export function previewStrategy(
  http: HttpClient,
  draft: StrategyDraft,
  symbol: string,
  hours: number,
): Promise<StrategyPreview> {
  const { strategyType, parameters } = strategyBody(draft)
  return http.send(strategyEndpoints.preview, { body: { strategyType, symbol, parameters, hours }, parse: previewOf })
}

export function removeStrategy(http: HttpClient, id: number): Promise<undefined> {
  return http.send(strategyEndpoints.remove, { params: { id }, parse: emptyOf })
}

export function toggleStrategy(http: HttpClient, id: number, enabled: boolean): Promise<undefined> {
  return http.send(strategyEndpoints.toggle, { params: { id }, query: { enabled: String(enabled) }, parse: emptyOf })
}
