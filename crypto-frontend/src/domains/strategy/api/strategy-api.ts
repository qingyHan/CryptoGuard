import { ApiError } from '@/shared/lib/errors'
import { isRecord } from '@/shared/lib/fields'
import type { HttpClient } from '@/shared/lib/http'

import { strategyBody, type StrategyDraft } from '../model/draft'
import { savedStrategyOf, strategiesFrom, StrategyRefused, type Strategy } from '../model/strategy'
import { strategyEndpoints } from './endpoints'

/** A write that answers with no data (`ApiResponse<Void>`). */
function emptyOf(data: unknown): undefined {
  if (data !== null && data !== undefined) throw new TypeError('The write answered with unexpected data.')
  return undefined
}

function validOf(data: unknown): true {
  if (!isRecord(data) || data['valid'] !== true)
    throw new TypeError('The validation did not say the strategy is valid.')
  return true
}

export function fetchStrategies(http: HttpClient, signal: AbortSignal): Promise<Strategy[]> {
  return http.send(strategyEndpoints.list, { signal, parse: strategiesFrom })
}

/**
 * Checks the strategy with the backend, then creates or updates it. A refusal of the check is a
 * `StrategyRefused`; `stored` keeps the parameters of a type that is not edited here.
 */
export async function saveStrategy(
  http: HttpClient,
  draft: StrategyDraft,
  stored: Readonly<Record<string, unknown>>,
): Promise<Strategy> {
  const body = strategyBody(draft, stored)
  try {
    await http.send(strategyEndpoints.validate, { body, parse: validOf })
  } catch (error) {
    if (error instanceof ApiError && error.kind === 'business') throw new StrategyRefused({ cause: error })
    throw error
  }
  return draft.id === undefined
    ? http.send(strategyEndpoints.create, { body, parse: savedStrategyOf })
    : http.send(strategyEndpoints.update, { params: { id: draft.id }, body, parse: savedStrategyOf })
}

export function removeStrategy(http: HttpClient, id: number): Promise<undefined> {
  return http.send(strategyEndpoints.remove, { params: { id }, parse: emptyOf })
}

export function toggleStrategy(http: HttpClient, id: number, enabled: boolean): Promise<undefined> {
  return http.send(strategyEndpoints.toggle, { params: { id }, query: { enabled: String(enabled) }, parse: emptyOf })
}
