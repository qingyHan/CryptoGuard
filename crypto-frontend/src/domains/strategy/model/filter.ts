/**
 * Which strategies the list shows, as the address holds it. The backend returns every strategy the
 * account may see at once (up to 1000), so the conditions narrow what was read; nothing is asked again.
 */
import type { Strategy } from './strategy'
import { typeOf } from './registry'

export type StateFilter = 'enabled' | 'disabled'

export interface StrategyFilter {
  /** Words looked for in the name and the description. */
  search: string
  type: string | undefined
  state: StateFilter | undefined
}

/** The address as the route keeps it: text, read here. */
export interface StrategySearch {
  q?: string | undefined
  type?: string | undefined
  state?: string | undefined
}

export function strategyFilterOf(search: StrategySearch): StrategyFilter {
  const type = search.type?.trim().toUpperCase()
  return {
    search: (search.q ?? '').trim().slice(0, 100),
    type: type !== undefined && /^[A-Z_]{2,40}$/.test(type) ? type : undefined,
    state: search.state === 'enabled' || search.state === 'disabled' ? search.state : undefined,
  }
}

export function strategySearchOf(filter: StrategyFilter): StrategySearch {
  return {
    q: filter.search === '' ? undefined : filter.search,
    type: filter.type,
    state: filter.state,
  }
}

export const hasFilter = (filter: StrategyFilter): boolean =>
  filter.search !== '' || filter.type !== undefined || filter.state !== undefined

/** Whether a strategy meets the conditions; the search ignores case and also matches the type's name. */
export function matchesFilter(strategy: Strategy, filter: StrategyFilter): boolean {
  if (filter.type !== undefined && strategy.type !== filter.type) return false
  if (filter.state !== undefined && strategy.enabled !== (filter.state === 'enabled')) return false
  const words = filter.search.toLowerCase()
  if (words === '') return true
  return [strategy.name, strategy.description ?? '', typeOf(strategy.type).label].some((text) =>
    text.toLowerCase().includes(words),
  )
}
